package com.mominc.lbf

import org.json.JSONObject

/** One tunable. neutral == null means geometry: kept as-is by the intensity master. */
data class Param(val key: String, val label: String, val min: Float, val max: Float, val neutral: Float?)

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
  )
  val N = PARAMS.size
  fun idx(key: String) = PARAMS.indexOfFirst { it.key == key }.also { require(it >= 0) { key } }

  const val SCHEMA = 1

  // Columns follow PARAMS order. Starting values from the build plan v2 §5.3, not calibrated.
  val BUILT_IN: LinkedHashMap<String, FloatArray> = linkedMapOf(
    "Subtle" to floatArrayOf(.50f, .55f, .22f, .45f, .55f, 24f, 0f, 1.12f, 1.08f, 1f, 0f, .06f, 20f),
    "Little Boyfriend" to floatArrayOf(.50f, .40f, .25f, .75f, .85f, 48f, 0f, 1.25f, 1.15f, 1f, 0f, .10f, 15f),
    "Extreme" to floatArrayOf(.52f, .22f, .25f, .95f, 1f, 80f, 0f, 1.40f, 1.20f, 1f, 0f, .12f, 10f),
    "Ocular natural" to floatArrayOf(.50f, .65f, .25f, .20f, .30f, 18f, 0f, 1.03f, 1.04f, 1f, 0f, .03f, 0f),
  )
  const val DEFAULT = "Little Boyfriend"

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

  fun toJson(name: String, values: FloatArray): String = JSONObject().apply {
    put("schema", SCHEMA); put("name", name)
    put("values", JSONObject().apply { PARAMS.forEachIndexed { i, p -> put(p.key, values[i].toDouble()) } })
  }.toString(2)

  /** Strict import: right schema, every key present, finite and in range. Throws on anything else. */
  fun fromJson(text: String): Pair<String, FloatArray> {
    val o = JSONObject(text)
    require(o.optInt("schema", -1) == SCHEMA) { "unsupported schema" }
    val name = o.getString("name").trim().take(40)
    require(name.isNotEmpty()) { "empty name" }
    val v = o.getJSONObject("values")
    return name to FloatArray(N) { i ->
      val p = PARAMS[i]
      val x = v.getDouble(p.key).toFloat()
      require(x.isFinite() && x >= p.min && x <= p.max) { "${p.key} out of range" }
      x
    }
  }
}
