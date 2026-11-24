package com.mominc.lbf

import org.json.JSONObject

/** One tunable. neutral == null means geometry: kept as-is by the intensity master. */
data class Param(
  val key: String, val label: String, val min: Float, val max: Float, val neutral: Float?,
  /** Schema that introduced this key; older JSON gets [def] for it. */
  val since: Int = 1,
  val def: Float = neutral ?: 0f,
)

object Look {
  val PARAMS = listOf(
    Param("focusY", "Focus Y", 0f, 1f, null),
    Param("focusWidth", "Band width", .05f, 1f, null),
    Param("feather", "Feather", .02f, .5f, null),
    Param("top", "Top blur", 0f, 1f, 0f),
    Param("bottom", "Bottom blur", 0f, 1f, 0f),
    Param("radius", "Blur radius px", 0f, 100f, 0f),
    Param("angle", "Angle °", -90f, 90f, null),
    Param("saturation", "Saturation", .5f, 1.6f, 1f),
    Param("contrast", "Contrast", .7f, 1.4f, 1f),
    Param("gamma", "Gamma", .7f, 1.4f, 1f),
    Param("exposure", "Exposure EV", -2f, 2f, 0f),
    Param("sharpness", "Sharpness", 0f, .3f, 0f),
    Param("cadence", "Motion cadence, unique fps (0=Natural)", 0f, 30f, null),
    // ---- schema 2 (appended: column order of presets never changes) ----
    Param("temperature", "Warmth (− cooler, + warmer)", -1f, 1f, 0f, since = 2),
    Param("tint", "Tint (− green, + magenta)", -1f, 1f, 0f, since = 2),
    Param("vibrance", "Vibrance", 0f, 1f, 0f, since = 2),
    Param("rolloff", "Highlight roll-off", 0f, 1f, 0f, since = 2),
    Param("grain", "Film grain", 0f, 1f, 0f, since = 2),
    Param("grainSize", "Grain size px", 1f, 4f, null, since = 2, def = 1.5f),
    Param("speed", "Saved speed ×", 1f, 2f, null, since = 2, def = 1f),
  )
  val N = PARAMS.size
  fun idx(key: String) = PARAMS.indexOfFirst { it.key == key }.also { require(it >= 0) { key } }

  const val SCHEMA = 2
  /** Saved-video speeds offered in the UI (plan v2 §5.1). */
  val SPEEDS = floatArrayOf(1f, 1.25f, 1.5f, 2f)
  private val COLOR_KEYS = setOf("saturation", "contrast", "gamma", "exposure", "temperature", "tint", "vibrance", "rolloff", "grain")
  private val BLUR_KEYS = setOf("top", "bottom", "radius", "sharpness")

  // Columns follow PARAMS order; first 13 are the schema-1 columns. Starting values, not calibrated.
  private fun v1(vararg v: Float) = v + floatArrayOf(0f, 0f, 0f, 0f, 0f, 1.5f, 1f) // schema-2 tail = neutral colour, no grain, 1x
  val BUILT_IN: LinkedHashMap<String, FloatArray> = linkedMapOf(
    // Stronger miniature (plan v2 §5/§6/§7): 10 Hz poses, 1.5x saved speed, indoor colour (cool the warm room,
    // vibrance, highlight roll-off), Low grain. Distinct from Classic; never overwrites a saved preset.
    "Stronger miniature" to floatArrayOf(.50f, .36f, .25f, .85f, .95f, 56f, 0f, 1.12f, 1.12f, 1f, .10f, .08f, 10f,
      -.30f, .05f, .45f, .35f, .35f, 1.5f, 1.5f),
    "Classic" to v1(.50f, .40f, .25f, .75f, .85f, 48f, 0f, 1.25f, 1.15f, 1f, 0f, .10f, 15f),
    "Subtle" to v1(.50f, .55f, .22f, .45f, .55f, 24f, 0f, 1.12f, 1.08f, 1f, 0f, .06f, 20f),
    "Extreme" to v1(.52f, .22f, .25f, .95f, 1f, 80f, 0f, 1.40f, 1.20f, 1f, 0f, .12f, 10f),
    "Ocular natural" to v1(.50f, .65f, .25f, .20f, .30f, 18f, 0f, 1.03f, 1.04f, 1f, 0f, .03f, 0f),
  )
  /** Name used before schema 2 for the 15 Hz look; stored prefs map it to [CLASSIC]. */
  const val LEGACY_DEFAULT = "Little Boyfriend"
  const val CLASSIC = "Classic"
  const val DEFAULT = "Stronger miniature"

  /** Intensity master: 0 = neutral look, 1 = preset. Geometry and motion cadence are not interpolated
   *  (motion has its own one-tap Natural bypass, plan v2 §5.5). */
  fun effective(values: FloatArray, intensity: Float): FloatArray {
    val t = intensity.coerceIn(0f, 1f)
    return FloatArray(N) { i ->
      val n = PARAMS[i].neutral ?: return@FloatArray values[i]
      n + (values[i] - n) * t
    }
  }

  /** True when the effective look is a no-op, so the renderer can bypass entirely. */
  fun isNeutral(eff: FloatArray) = PARAMS.indices.all { i -> PARAMS[i].neutral?.let { eff[i] == it } ?: true }
  private fun neutralOn(eff: FloatArray, keys: Set<String>) = PARAMS.indices.all { i -> PARAMS[i].key !in keys || eff[i] == PARAMS[i].neutral }
  /** Stage 1 (held live texture: blur + unsharp) is a no-op. */
  fun isBlurNeutral(eff: FloatArray) = neutralOn(eff, BLUR_KEYS)
  /** Stage 2 (output-cadence finish: grade + grain) is a no-op. */
  fun isColorNeutral(eff: FloatArray) = neutralOn(eff, COLOR_KEYS)

  fun toJson(name: String, values: FloatArray): String = JSONObject().apply {
    put("schema", SCHEMA); put("name", name)
    put("values", JSONObject().apply { PARAMS.forEachIndexed { i, p -> put(p.key, values[i].toDouble()) } })
  }.toString(2)

  /** Strict import. Schema 1 (13 keys) is migrated: every schema-1 key must be present, newer keys take defaults.
   *  Schema 2 needs every key. Finite and in range, else throws. */
  fun fromJson(text: String): Pair<String, FloatArray> {
    val o = JSONObject(text)
    val schema = o.optInt("schema", -1)
    require(schema in 1..SCHEMA) { "unsupported schema" }
    val name = o.getString("name").trim().take(40)
    require(name.isNotEmpty()) { "empty name" }
    val v = o.getJSONObject("values")
    return name to FloatArray(N) { i ->
      val p = PARAMS[i]
      val x = if (p.since > schema) p.def else v.getDouble(p.key).toFloat()
      require(x.isFinite() && x >= p.min && x <= p.max) { "${p.key} out of range" }
      x
    }
  }
}
