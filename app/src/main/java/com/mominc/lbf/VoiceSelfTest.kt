package com.mominc.lbf

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Minimal radix-2 FFT + peak finder for the on-device tone self-test. */
object Spectrum {
  /** Dominant frequency (Hz) of the last 2^k samples, Hann window + parabolic interpolation. */
  fun peakHz(x: FloatArray, sampleRate: Int, size: Int = 16384): Double {
    val n = size
    val re = DoubleArray(n); val im = DoubleArray(n)
    val off = x.size - n
    for (i in 0 until n) re[i] = x[off + i] * (0.5 - 0.5 * cos(2 * PI * i / (n - 1)))
    fft(re, im)
    var best = 1; var bestM = 0.0
    val mag = DoubleArray(n / 2) { hypot(re[it], im[it]) }
    for (k in 1 until n / 2 - 1) if (mag[k] > bestM) { bestM = mag[k]; best = k }
    val a = mag[best - 1]; val b = mag[best]; val c = mag[best + 1]
    val d = 0.5 * (a - c) / (a - 2 * b + c)
    return (best + d) * sampleRate / n
  }

  fun rmsDb(x: FloatArray, from: Int): Double {
    var s = 0.0
    for (i in from until x.size) s += x[i].toDouble() * x[i]
    return 10 * log10(s / (x.size - from) + 1e-20)
  }

  private fun fft(re: DoubleArray, im: DoubleArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
      var bit = n shr 1
      while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
      j = j xor bit
      if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
    }
    var len = 2
    while (len <= n) {
      val ang = -2 * PI / len
      for (i in 0 until n step len) for (k in 0 until len / 2) {
        val wr = cos(ang * k); val wi = sin(ang * k)
        val ur = re[i + k]; val ui = im[i + k]
        val vr = re[i + k + len / 2] * wr - im[i + k + len / 2] * wi
        val vi = re[i + k + len / 2] * wi + im[i + k + len / 2] * wr
        re[i + k] = ur + vr; im[i + k] = ui + vi
        re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
      }
      len = len shl 1
    }
  }
}

/** Plan §4 tone checks on the real native DSP. Run from the Voice tab on the phone. */
object VoiceSelfTest {
  private fun tone(hz: Double, sr: Int, seconds: Double) =
    FloatArray((sr * seconds).toInt()) { (0.3 * sin(2 * PI * hz * it / sr)).toFloat() }

  private fun runThrough(ratio: Float, input: FloatArray, sr: Int): Pair<FloatArray, Double> {
    val chunk = 1024
    val t = NativeTransposer.forVoice(sr, chunk)
    t.setRatio(ratio)
    val out = FloatArray(input.size)
    val a = FloatArray(chunk); val b = FloatArray(chunk)
    val t0 = System.nanoTime()
    var i = 0
    while (i + chunk <= input.size) {
      System.arraycopy(input, i, a, 0, chunk)
      t.process(a, b, chunk)
      System.arraycopy(b, 0, out, i, chunk)
      i += chunk
    }
    val cost = (System.nanoTime() - t0) / 1e9 / (input.size.toDouble() / sr)
    t.release()
    return out to cost
  }

  fun run(sr: Int = 48000): String = buildString {
    NativeTransposer.loadError?.let { return "FAIL: native DSP did not load: ${it.message}" }
    val lat = NativeTransposer.forVoice(sr, 1024).let { val l = it.latency; it.release(); l }
    appendLine("DSP latency: $lat samples = ${"%.1f".format(lat * 1000.0 / sr)} ms (target ≤ 80)")
    val src = tone(100.0, sr, 1.5)
    var allOk = true
    var maxCost = 0.0
    var oct = VoiceMath.OCT_MIN
    while (oct <= VoiceMath.OCT_MAX + 1e-3) {
      val r = VoiceMath.ratio(false, oct)
      val (out, cost) = runThrough(r, src, sr)
      maxCost = maxOf(maxCost, cost)
      val want = 100.0 * r
      val got = Spectrum.peakHz(out, sr)
      val err = (got - want) / want * 100
      val ok = kotlin.math.abs(err) <= 2.0
      allOk = allOk && ok
      appendLine("+${"%.2f".format(oct)} oct: want ${"%.0f".format(want)} Hz, got ${"%.1f".format(got)} (${"%+.2f".format(err)}%) ${if (ok) "OK" else "FAIL"}")
      oct += VoiceMath.STEP
    }
    // speech-friendly sanity
    run {
      val (out, _) = runThrough(VoiceMath.ratio(true, 4f), src, sr)
      val want = 100.0 * VoiceMath.ratio(true, 4f)
      val got = Spectrum.peakHz(out, sr)
      val ok = kotlin.math.abs(got - want) / want <= 0.02
      allOk = allOk && ok
      appendLine("Speech +4 st: want ${"%.1f".format(want)} Hz, got ${"%.1f".format(got)} ${if (ok) "OK" else "FAIL"}")
    }
    // alias: 2 kHz at +4 oct would land at 32 kHz (> Nyquist) → must vanish, not fold back
    run {
      val inp = tone(2000.0, sr, 1.5)
      val (out, _) = runThrough(16f, inp, sr)
      val skip = sr / 2
      val rel = Spectrum.rmsDb(out, skip) - Spectrum.rmsDb(inp, skip)
      val ok = rel < -30
      allOk = allOk && ok
      appendLine("Alias check 2 kHz @+4 oct: output ${"%.1f".format(rel)} dB vs input ${if (ok) "OK" else "FAIL (folding?)"}")
    }
    appendLine("Worst DSP cost: ${"%.1f".format(maxCost * 100)}% of real time ${if (maxCost < 0.5) "OK" else "HIGH"}")
    insert(0, if (allOk) "VOICE SELF-TEST PASS\n" else "VOICE SELF-TEST FAIL\n")
  }
}
