package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

/** LB 0.16.0 plan section 2: approved Natural defaults, serialization, migration. */
class LookDefaultsTest {
  private fun v(k: String) = Look.BUILT_IN[Look.NATURAL]!![Look.idx(k)]

  @Test fun naturalMatchesApprovedTables() {
    assertEquals(Look.NATURAL, Look.DEFAULT)
    val want = mapOf("focusY" to .54f, "focusWidth" to .27f, "feather" to .20f, "top" to .75f, "bottom" to .85f, "radius" to 48f, "angle" to 2.70f,
      "saturation" to 1.34f, "contrast" to 1.21f, "gamma" to .99f, "exposure" to -.09f, "sharpness" to .23f, "temperature" to -.13f,
      "tint" to .14f, "vibrance" to .25f, "rolloff" to .06f, "grain" to 1.16f, "grainSize" to 1.5f)
    for ((k, x) in want) assertEquals(k, x, v(k), 1e-6f)
    // factory motion unchanged
    assertEquals(10f, v("cadence")); assertEquals(1.5f, v("speed"))
    assertEquals(Look.N, Look.BUILT_IN[Look.NATURAL]!!.size)
    Look.PARAMS.forEachIndexed { i, p -> assertTrue(p.key, Look.BUILT_IN[Look.NATURAL]!![i] in p.min..p.max) }
  }

  @Test fun naturalSerializationRoundTrips() {
    val (n, x) = Look.fromJson(Look.toJson("Natural", LookDefaults.naturalValues()))
    assertEquals("Natural", n); assertTrue(LookDefaults.naturalValues().contentEquals(x))
    assertTrue(Look.BUILT_IN[Look.NATURAL]!!.contentEquals(x))
  }

  @Test fun oldFactoryPresetStillExistsUnchanged() {
    val s = Look.BUILT_IN[LookDefaults.OLD_FACTORY]!!
    assertEquals(.80f, s[Look.idx("focusY")]); assertEquals(41.3f, s[Look.idx("radius")], 1e-6f)
  }

  @Test fun freshInstallGetsNaturalAndVoice() {
    val ed = LookDefaults.migrate(emptyMap())
    assertEquals(Look.NATURAL, ed["preset"]); assertEquals(5f, ed["voiceSemi"]); assertEquals(LookDefaults.VERSION, ed[LookDefaults.PREF_VERSION])
  }

  @Test fun untouchedOldDefaultMigratesButKeepsVoice() {
    val ed = LookDefaults.migrate(mapOf("preset" to "Strong Miniature", "tempoLive" to true, "voiceSemi" to 3.5f))
    assertEquals(Look.NATURAL, ed["preset"]); assertFalse(ed.containsKey("voiceSemi"))
  }

  @Test fun customisedUserIsNeverOverwritten() {
    val base = mapOf<String, Any?>("preset" to "Strong Miniature", "voiceSemi" to 3.5f, "bw" to true)
    for (saved in listOf(
      base + ("intensity" to 0.7f),                                  // touched intensity
      base + ("custom" to """{"Strong Miniature":"{}"}"""),         // user overrode the name
      base + ("preset" to "Classic"), base + ("preset" to "Mine"),   // another look
      base + ("custom" to "not json"),                               // unparseable custom: assume touched
    )) {
      val ed = LookDefaults.migrate(saved)
      assertFalse(saved.toString(), ed.containsKey("preset")); assertFalse(ed.containsKey("voiceSemi")); assertFalse(ed.containsKey("bw"))
      assertEquals(LookDefaults.VERSION, ed[LookDefaults.PREF_VERSION])
    }
  }

  @Test fun migrationRunsOnlyOnce() {
    assertTrue(LookDefaults.migrate(mapOf("preset" to "Strong Miniature", LookDefaults.PREF_VERSION to LookDefaults.VERSION)).isEmpty())
  }
}
