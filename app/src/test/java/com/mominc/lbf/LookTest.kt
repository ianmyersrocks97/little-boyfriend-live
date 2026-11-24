package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
  private val lb = Look.BUILT_IN[Look.DEFAULT]!!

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
      good.replace("\"schema\": 1", "\"schema\": 99"),
      good.replace("\"radius\": 48", "\"radius\": 999"),
      good.replace("\"radius\": 48", "\"radius\": \"NaN\""),
      good.replace(Regex("\"cadence\": [0-9.]+,?"), ""),
    )) {
      assertNull(bad, runCatching { Look.fromJson(bad) }.getOrNull())
    }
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
