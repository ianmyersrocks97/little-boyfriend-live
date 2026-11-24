package com.mominc.lbf

import com.pedro.encoder.input.audio.CustomAudioEffect
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pitch settings. Octave mode is exact (ratio 2^oct); speech mode is semitones. Never auto-swapped. */
object VoiceMath {
  const val OCT_MIN = 3f; const val OCT_MAX = 6f; const val OCT_DEFAULT = 4f
  const val SEMI_MIN = 3f; const val SEMI_MAX = 6f; const val SEMI_DEFAULT = 4f
  const val STEP = 0.25f

  fun snap(x: Float, min: Float, max: Float) = ((x.coerceIn(min, max) / STEP).roundToInt() * STEP)
  fun ratio(speechMode: Boolean, value: Float): Float =
    if (speechMode) 2f.pow(value / 12f) else 2f.pow(value)

  fun label(speechMode: Boolean, value: Float): String =
    if (speechMode) "Speech-friendly +${"%.2f".format(value)} st (×${"%.3f".format(ratio(true, value))})"
    else "+${"%.2f".format(value)} oct = +${"%.0f".format(value * 12)} st (×${"%.1f".format(ratio(false, value))})"
}

/** Same-length mono transposer. Fakeable for JVM tests. */
interface Transposer {
  val latency: Int
  fun setRatio(r: Float)
  /** Fills [out] with n samples. Returns false on failure. */
  fun process(input: FloatArray, out: FloatArray, n: Int): Boolean
  fun release()
}

class NativeTransposer(sampleRate: Int, block: Int, interval: Int, maxFrames: Int) : Transposer {
  private var h = nCreate(sampleRate, block, interval, maxFrames)
  override val latency = nLatency(h)
  override fun setRatio(r: Float) = nSetRatio(h, r)
  override fun process(input: FloatArray, out: FloatArray, n: Int) = h != 0L && nProcess(h, input, out, n)
  override fun release() { if (h != 0L) nDestroy(h); h = 0L }

  companion object {
    /** null when the .so can't load (then the voice path mutes, never leaks raw mic). */
    val loadError: Throwable? = runCatching { System.loadLibrary("minivoice") }.exceptionOrNull()
    @JvmStatic external fun nCreate(sampleRate: Int, block: Int, interval: Int, maxFrames: Int): Long
    @JvmStatic external fun nDestroy(h: Long)
    @JvmStatic external fun nLatency(h: Long): Int
    @JvmStatic external fun nSetRatio(h: Long, r: Float)
    @JvmStatic external fun nProcess(h: Long, input: FloatArray, out: FloatArray, n: Int): Boolean

    /** 3072/768 @48 kHz = 64 ms latency (target ≤ 80). 2048 read 100 Hz tones 1.5–1.8% flat; 3072 ≤ 0.3%. */
    fun forVoice(sampleRate: Int, maxFrames: Int) =
      NativeTransposer(sampleRate, (sampleRate * 3072L / 48000).toInt(), (sampleRate * 768L / 48000).toInt(), maxFrames)
  }
}

/**
 * Mic PCM (16-bit LE mono) → transposer → wet/dry crossfade → −1 dBFS peak limiter → back to PCM.
 * Dry path is delayed by the transposer latency, so toggling never shifts timing.
 * Pitch glides in log-ratio (~70 ms), wet/dry ramps over 50 ms. All buffers preallocated
 * (grown once if the mic hands a bigger buffer). On DSP failure: silence + [failed], until the user
 * turns the voice OFF (then the delayed dry mic passes).
 */
class VoiceChain(private val sampleRate: Int, private val t: Transposer?, maxFrames: Int = 8192) : CustomAudioEffect() {
  @Volatile var enabled = false
  @Volatile var targetRatio = 16f
  @Volatile var failed = t == null
    private set
  /** Rolling cost: DSP seconds per audio second. */
  @Volatile var load = 0f
    private set

  val latencySamples = t?.latency ?: 0
  val latencyMs get() = latencySamples * 1000f / sampleRate

  private var x = FloatArray(maxFrames)
  private var wet = FloatArray(maxFrames)
  private val dryLine = FloatArray(latencySamples + 1)
  private var dryPos = 0
  private var mix = 0f
  private var ratio = 1f
  private var sentRatio = 0f
  private var gain = 1f
  private val mixStep = 1f / (0.050f * sampleRate)
  private val release = 1f - exp(-1f / (0.100f * sampleRate))

  override fun process(pcmBuffer: ByteArray): ByteArray {
    val n = pcmBuffer.size / 2
    if (n > x.size) { x = FloatArray(n); wet = FloatArray(n) } // one-time growth, not per buffer
    for (i in 0 until n) x[i] = ((pcmBuffer[2 * i].toInt() and 0xFF) or (pcmBuffer[2 * i + 1].toInt() shl 8)).toShort() / 32768f

    // glide pitch in log domain, ~70 ms time constant, per buffer
    val want = if (enabled) targetRatio else ratio
    val a = 1f - exp(-n / (0.070f * sampleRate))
    ratio = exp(ln(ratio) + (ln(want) - ln(ratio)) * a)
    if (abs(want - ratio) < want * 3e-3f) ratio = want // within ~5 cents: land exactly

    var ok = !failed && t != null
    if (ok) {
      val t0 = System.nanoTime()
      try {
        if (abs(ratio - sentRatio) > 1e-4f) { t!!.setRatio(ratio); sentRatio = ratio }
        ok = t!!.process(x, wet, n)
      } catch (e: Throwable) { ok = false }
      load = 0.9f * load + 0.1f * ((System.nanoTime() - t0) / 1e9f) / (n.toFloat() / sampleRate)
      if (!ok) failed = true
    }

    val ceiling = 0.891f // −1 dBFS
    for (i in 0 until n) {
      dryLine[dryPos] = x[i]
      dryPos = if (dryPos + 1 == dryLine.size) 0 else dryPos + 1
      val dry = dryLine[dryPos] // oldest sample = input delayed by latencySamples

      val target = if (enabled) 1f else 0f
      mix = if (mix < target) minOf(target, mix + mixStep) else maxOf(target, mix - mixStep)
      var y = when {
        !ok && enabled -> 0f                 // DSP failed while ON: mute, never leak raw voice
        !ok -> dry                           // user chose OFF after failure: plain (delayed) mic
        else -> mix * wet[i] + (1f - mix) * dry
      }
      val p = abs(y) * gain
      gain = if (p > ceiling) ceiling / abs(y) else gain + (1f - gain) * release
      y *= gain
      val s = (y * 32767f).roundToInt().coerceIn(-32768, 32767)
      pcmBuffer[2 * i] = (s and 0xFF).toByte(); pcmBuffer[2 * i + 1] = (s shr 8).toByte()
    }
    return pcmBuffer
  }

  fun release() { t?.release() }
}
