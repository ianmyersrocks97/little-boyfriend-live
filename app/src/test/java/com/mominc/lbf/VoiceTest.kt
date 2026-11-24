package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceTest {
  /** Fake DSP: pure delay of L samples (what a perfect transposer at ratio 1 would do). */
  private class DelayT(override val latency: Int) : Transposer {
    val line = ArrayDeque<Float>().apply { repeat(latency) { add(0f) } }
    var lastRatio = 0f
    var fail = false
    override fun setRatio(r: Float) { lastRatio = r }
    override fun process(input: FloatArray, out: FloatArray, n: Int): Boolean {
      if (fail) return false
      for (i in 0 until n) { line.addLast(input[i]); out[i] = line.removeFirst() }
      return true
    }
    override fun release() {}
  }

  private fun pcm(xs: FloatArray) = ByteArray(xs.size * 2).also { b ->
    xs.forEachIndexed { i, x -> val s = (x * 32767).toInt(); b[2 * i] = (s and 0xFF).toByte(); b[2 * i + 1] = (s shr 8).toByte() }
  }
  private fun samples(b: ByteArray) = FloatArray(b.size / 2) {
    ((b[2 * it].toInt() and 0xFF) or (b[2 * it + 1].toInt() shl 8)).toShort() / 32768f
  }
  private fun sine(n: Int, off: Int = 0) = FloatArray(n) { (0.5 * sin(2 * PI * 440 * (it + off) / 48000)).toFloat() }

  @Test fun octaveMathIsExactAndNeverSemitones() {
    assertEquals(8f, VoiceMath.ratio(false, 3f), 1e-4f)
    assertEquals(16f, VoiceMath.ratio(false, 4f), 1e-4f)
    assertEquals(64f, VoiceMath.ratio(false, 6f), 1e-3f)
    assertEquals(2f.pow(4.25f), VoiceMath.ratio(false, 4.25f), 1e-3f)
    assertEquals(1.2599f, VoiceMath.ratio(true, 4f), 1e-3f) // speech mode: semitones
    assertEquals(4.25f, VoiceMath.snap(4.2f, 3f, 6f))
    assertEquals(6f, VoiceMath.snap(9f, 3f, 6f))
    assertTrue(VoiceMath.label(false, 4f).startsWith("+4.00 oct = +48 st"))
  }
  private fun Float.pow(p: Float) = Math.pow(toDouble(), p.toDouble()).toFloat()

  /** Toggle ON/OFF mid-stream with a timing-faithful wet path: output must stay a clean delayed copy. */
  @Test fun bypassPreservesTimingAndLevel() {
    val L = 2000
    val v = VoiceChain(48000, DelayT(L))
    val n = 960
    val inAll = ArrayList<Float>(); val outAll = ArrayList<Float>()
    for (b in 0 until 60) {
      if (b == 20) v.enabled = true
      if (b == 40) v.enabled = false
      val x = sine(n, b * n)
      inAll += x.toList()
      outAll += samples(v.process(pcm(x))).toList()
    }
    for (i in L until inAll.size) assertEquals("i=$i", inAll[i - L], outAll[i], 2e-4f)
    assertEquals(L * 1000f / 48000, v.latencyMs, 1e-3f)
  }

  @Test fun limiterHoldsMinus1dBFS() {
    val v = VoiceChain(48000, DelayT(0))
    val loud = FloatArray(4800) { if ((it / 24) % 2 == 0) 0.999f else -0.999f }
    val out = samples(v.process(pcm(loud)))
    assertTrue(out.all { abs(it) <= 0.8915f })
  }

  @Test fun dspFailureMutesUntilUserTurnsVoiceOff() {
    val t = DelayT(0)
    val v = VoiceChain(48000, t)
    v.enabled = true
    v.process(pcm(sine(4800)))
    t.fail = true
    val muted = samples(v.process(pcm(sine(4800))))
    assertTrue(v.failed)
    assertTrue(muted.all { it == 0f })
    v.enabled = false
    val back = samples(v.process(pcm(sine(4800))))
    assertTrue(back.any { abs(it) > 0.1f })
  }

  @Test fun noNativeLibMeansDryWhenOffAndSilentWhenOn() {
    val v = VoiceChain(48000, null)
    assertTrue(samples(v.process(pcm(sine(960)))).any { abs(it) > 0.1f })
    v.enabled = true
    assertTrue(samples(v.process(pcm(sine(960)))).all { it == 0f })
  }

  @Test fun pitchGlidesToTargetWithinAboutHalfASecond() {
    val t = DelayT(0)
    val v = VoiceChain(48000, t).apply { targetRatio = 16f; enabled = true }
    var prev = 0f
    repeat(25) { // 25 × 20 ms = 0.5 s
      v.process(pcm(FloatArray(960)))
      assertTrue(t.lastRatio >= prev); prev = t.lastRatio
    }
    assertEquals(16f, t.lastRatio, 0.01f)
  }

  @Test fun fftFindsTonePeak() {
    val sr = 48000
    for (hz in listOf(100.0, 800.0, 1600.0, 6400.0)) {
      val x = FloatArray(20000) { sin(2 * PI * hz * it / sr).toFloat() }
      assertEquals(hz, Spectrum.peakHz(x, sr), hz * 0.005)
    }
  }
}
