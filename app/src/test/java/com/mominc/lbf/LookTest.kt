package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
  private val lb = Look.BUILT_IN[Look.CLASSIC]!!

  @Test fun presetsMatchParamCountAndRanges() {
    for ((name, v) in Look.BUILT_IN) {
      assertEquals(name, Look.N, v.size)
      Look.PARAMS.forEachIndexed { i, p -> assertTrue("$name ${p.key}", v[i] in p.min..p.max) }
    }
  }

  @Test fun zeroIntensityIsNeutralButKeepsGeometry() {
    val e = Look.effective(lb, 0f)
    assertTrue(Look.isNeutral(e))
    assertEquals(lb[Look.idx("focusY")], e[Look.idx("focusY")])
    assertEquals(15f, e[Look.idx("cadence")]) // motion is independent of look intensity
  }

  @Test fun fullIntensityIsPreset() {
    assertTrue(lb.contentEquals(Look.effective(lb, 1f)))
    assertFalse(Look.isNeutral(lb))
  }

  @Test fun halfIntensityInterpolates() {
    val e = Look.effective(lb, .5f)
    assertEquals(1f + (1.25f - 1f) * .5f, e[Look.idx("saturation")], 1e-6f)
    assertEquals(24f, e[Look.idx("radius")], 1e-6f)
  }

  @Test fun jsonRoundTrip() {
    val (n, v) = Look.fromJson(Look.toJson("Mine", lb))
    assertEquals("Mine", n)
    assertTrue(lb.contentEquals(v))
  }

  @Test fun malformedPresetsRejected() {
    val good = Look.toJson("X", lb)
    for (bad in listOf(
      "{}",
      "not json",
      good.replace("\"schema\": 2", "\"schema\": 99"),
      good.replace("\"radius\": 48", "\"radius\": 999"),
      good.replace("\"radius\": 48", "\"radius\": \"NaN\""),
      good.replace(Regex("\"cadence\": [0-9.]+,?"), ""),
    )) {
      assertNull(bad, runCatching { Look.fromJson(bad) }.getOrNull())
    }
  }

  @Test fun schema1PresetLoadsUnchangedWithNeutralNewFields() {
    // Exactly what v0.2.0 wrote for "Little Boyfriend".
    val old = """{"schema":1,"name":"Mine","values":{"focusY":0.5,"focusWidth":0.4,"feather":0.25,"top":0.75,"bottom":0.85,
      "radius":48,"angle":0,"saturation":1.25,"contrast":1.15,"gamma":1,"exposure":0,"sharpness":0.1,"cadence":15}}"""
    val (n, v) = Look.fromJson(old)
    assertEquals("Mine", n)
    for (i in 0 until 13) assertEquals(Look.PARAMS[i].key, lb[i], v[i], 1e-6f)
    assertEquals(0f, v[Look.idx("grain")]); assertEquals(0f, v[Look.idx("temperature")])
    assertEquals(1f, v[Look.idx("speed")]); assertTrue(Look.isColorNeutral(Look.effective(v, 0f)))
    // schema 1 must still be strict about its own keys
    assertNull(runCatching { Look.fromJson(old.replace("\"cadence\":15", "\"x\":1")) }.getOrNull())
    // schema 2 needs the new keys
    assertNull(runCatching { Look.fromJson(old.replace("\"schema\":1", "\"schema\":2")) }.getOrNull())
  }

  @Test fun strongerMiniatureIsDistinctFromClassic() {
    val s = Look.BUILT_IN[Look.DEFAULT]!!
    assertEquals(10f, s[Look.idx("cadence")]); assertEquals(1.5f, s[Look.idx("speed")])
    assertEquals(15f, lb[Look.idx("cadence")]); assertEquals(1f, lb[Look.idx("speed")])
    assertEquals(Look.N, s.size)
  }

  @Test fun strongMiniatureReferenceMatchesTable() {
    val r = Look.BUILT_IN["Strong Miniature — Reference"]!!
    val want = mapOf("focusY" to .80f, "focusWidth" to .40f, "feather" to .38f, "top" to .75f, "bottom" to .85f, "radius" to 41.3f,
      "angle" to -.36f, "sharpness" to .18f, "temperature" to -.12f, "tint" to -.09f, "vibrance" to .52f, "rolloff" to .44f, "grain" to 1f, "grainSize" to 4f)
    for ((k, x) in want) assertEquals(k, x, r[Look.idx(k)], 1e-6f)
    // not in the table: carried over from the previous default, unchanged
    val old = Look.BUILT_IN[Look.LEGACY_STRONGER]!!
    for (k in listOf("saturation", "contrast", "gamma", "exposure", "cadence", "speed")) assertEquals(k, old[Look.idx(k)], r[Look.idx(k)], 0f)
    val s = Look.BUILT_IN["Strong Miniature"]!!
    assertEquals(1.75f, s[Look.idx("grain")]); assertEquals(Look.STRONG, "Strong Miniature"); assertEquals("Natural", Look.DEFAULT)   // 0.16.0: factory default moved to Natural
    for (i in 0 until Look.N) if (Look.PARAMS[i].key != "grain") assertEquals(r[i], s[i], 0f)
  }

  @Test fun savedPresetsUntouchedAndRangesExtendedAdditively() {
    // legacy built-ins keep their exact values
    assertEquals(.85f, Look.BUILT_IN[Look.LEGACY_STRONGER]!![3]); assertEquals(1f, Look.BUILT_IN[Look.CLASSIC]!![Look.idx("speed")])
    // a schema-2 preset saved with grain 1 / size 4 (old maximums) still loads identically; new maxima are accepted
    val old = Look.toJson("Mine", lb.copyOf().also { it[Look.idx("grain")] = 1f; it[Look.idx("grainSize")] = 4f })
    assertEquals(1f, Look.fromJson(old).second[Look.idx("grain")])
    assertEquals(3f, Look.fromJson(old.replace("\"grain\": 1", "\"grain\": 3")).second[Look.idx("grain")])
    assertNull(runCatching { Look.fromJson(old.replace("\"grain\": 1", "\"grain\": 3.5")) }.getOrNull())
    assertEquals(8f, Look.fromJson(old.replace("\"grainSize\": 4", "\"grainSize\": 8")).second[Look.idx("grainSize")])
  }

  @Test fun grainAmplitudeLegacyUpToOneThenRises() {
    for (g in listOf(0f, .25f, .5f, 1f)) assertEquals(g, Look.grainAmp(g), 0f)
    assertTrue(Look.grainAmp(1.75f) > 1.5f); assertTrue(Look.grainAmp(2f) > Look.grainAmp(1.75f)); assertTrue(Look.grainAmp(3f) > Look.grainAmp(2f))
    assertTrue(Look.grainAmp(3f) * FinishFilter.GRAIN_AMP * 2f < .5f) // bounded: peak +-0.5 grain value stays well under full scale
  }

  @Test fun rec709Luma() {
    assertEquals(1f, Look.luma709(1f, 1f, 1f), 1e-6f); assertEquals(0f, Look.luma709(0f, 0f, 0f), 0f)
    assertEquals(.7152f, Look.luma709(0f, 1f, 0f), 1e-6f); assertEquals(.2126f, Look.luma709(1f, 0f, 0f), 1e-6f)
    // grey is a fixed point, so B&W never shifts neutral tones
    assertEquals(.37f, Look.luma709(.37f, .37f, .37f), 1e-6f)
  }

  @Test fun streamTargetValidatesAndRedacts() {
    val t = StreamTarget.parse(" rtmps://live.example.com:443/rtmp/ ", " abc123 ")
    assertEquals("rtmps://live.example.com:443/rtmp/abc123", t.full)
    assertFalse(t.toString().contains("abc123"))
    assertFalse(t.redacted.contains("abc123"))
    for ((u, k) in listOf("http://x/app" to "k", "rtmps://x/app" to "", "rtmps://x/app" to "a b", "nonsense" to "k")) {
      val e = runCatching { StreamTarget.parse(u, k) }.exceptionOrNull()
      assertNotNull("$u", e)
      assertFalse(e!!.message!!.contains(k.ifEmpty { "\u0000" }))
    }
  }

  @Test fun backoffIsBounded() {
    assertEquals(1000L, StreamTarget.backoffMs(0, 0.0))
    assertEquals(18000L, StreamTarget.backoffMs(4, 1.0))
    assertNull(StreamTarget.backoffMs(5, 0.0))
  }
}
