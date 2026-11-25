package com.mominc.lbf

import org.json.JSONObject

/** One shader pass of a material (docs/MATERIALS_CONTRACT.md section 3). [scale] = output size relative to the held pose. */
data class MaterialPass(val frag: String, val scale: Float)

data class Material(
  val id: String, val name: String, val status: String,
  val passes: List<MaterialPass>, val textures: List<String>,
  /** Asset folder the material's shaders / textures live in. */
  val dir: String = MaterialRegistry.DIR,
) {
  val isOriginal get() = id == MaterialRegistry.ORIGINAL
}

/**
 * Material registry parsed from materials.json (schema 1, shared byte-identical with the web app).
 * Pure Kotlin so it is unit-tested. Unknown / missing / non-selectable ids resolve to Original.
 */
class MaterialRegistry(val materials: List<Material>) {
  /** Registry with [other]'s materials appended (ids already present win). */
  operator fun plus(other: MaterialRegistry) = MaterialRegistry(materials + other.materials.filter { o -> materials.none { it.id == o.id } })

  private val byId = materials.associateBy { it.id }

  /** Materials the user may pick: ship always, candidate only in debug builds; Original is always first. */
  fun selectable(debug: Boolean): List<Material> =
    listOf(ORIGINAL_MATERIAL) + materials.filter { !it.isOriginal && (it.status == "ship" || (debug && it.status == "candidate")) && it.passes.isNotEmpty() }

  /** Never null: anything unknown, rejected or hidden falls back to Original. */
  fun resolve(id: String?, debug: Boolean): Material =
    selectable(debug).firstOrNull { it.id == id } ?: ORIGINAL_MATERIAL

  companion object {
    const val ORIGINAL = "original"
    const val DIR = "shaders/material"
    val ORIGINAL_MATERIAL = Material(ORIGINAL, "Original", "ship", emptyList(), emptyList())
    val EMPTY = MaterialRegistry(emptyList())

    /** Bad JSON / wrong schema gives an empty registry (Original only), never an exception. Duplicate ids: first wins. */
    fun parse(json: String?, dir: String = DIR): MaterialRegistry = runCatching {
      val root = JSONObject(json ?: return EMPTY)
      if (root.optInt("schema", 0) != 1) return EMPTY
      val arr = root.getJSONArray("materials")
      val out = ArrayList<Material>()
      for (i in 0 until arr.length()) {
        val m = arr.optJSONObject(i) ?: continue
        val id = m.optString("id", "")
        if (id.isEmpty() || out.any { it.id == id }) continue
        val passes = ArrayList<MaterialPass>()
        val pa = m.optJSONArray("passes")
        for (j in 0 until (pa?.length() ?: 0)) {
          val p = pa!!.optJSONObject(j) ?: continue
          val frag = p.optString("frag", "")
          if (frag.isNotEmpty()) passes.add(MaterialPass(frag, p.optDouble("scale", 1.0).toFloat().coerceIn(0.125f, 1f)))
        }
        val tex = ArrayList<String>()
        val ta = m.optJSONArray("textures")
        for (j in 0 until (ta?.length() ?: 0)) {
          val e = ta!!.opt(j)
          val f = if (e is JSONObject) e.optString("file", e.optString("src", "")) else e?.toString().orEmpty()
          if (f.isNotEmpty()) tex.add(f)
        }
        out.add(Material(id, m.optString("name", id), m.optString("status", "candidate"), passes, tex, dir))
      }
      MaterialRegistry(out)
    }.getOrDefault(EMPTY)
  }
}

/** Fragment source assembly: `precision line + common.glsl + pass.glsl` (no #include), plus the shared full-screen vertex shader. */
/** Look strength: 0..2, 1.0 = the tuned look. Pure so it is unit-tested. */
object MaterialAmt {
  const val DEFAULT = 1f
  fun clamp(a: Float) = if (a.isNaN()) DEFAULT else a.coerceIn(0f, 2f)
  fun prefKey(id: String) = "matAmt.$id"
  /** Shaders that declare uAmt in their last pass handle strength themselves; the rest get the built-in src/material mix pass. */
  fun needsGenericPass(amt: Float, lastPassDeclaresAmt: Boolean) = !lastPassDeclaresAmt && amt != DEFAULT
  const val MIX_FRAG = "uniform sampler2D uSrc; uniform sampler2D uMat; uniform float uAmt; varying vec2 vUv;\n" +
    "void main(){ vec4 m = texture2D(uMat, vUv); gl_FragColor = vec4(clamp(mix(texture2D(uSrc, vUv).rgb, m.rgb, uAmt), 0.0, 1.0), m.a); }\n"
}

object MaterialShaderSource {
  const val VERT = "attribute vec2 aPos;\nvarying vec2 vUv;\nvoid main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.,1.); }\n"
  const val PRECISION = "precision mediump float;\n"
  /** [highp] = fragment highp supported; passes opening with `precision highp float;` are downgraded to mediump otherwise (contract fallback). */
  fun fragment(common: String, pass: String, highp: Boolean = true) =
    PRECISION + common + '\n' + if (highp) pass else pass.replace("precision highp float;", "precision mediump float;")
}

/**
 * Pose-gated execution accounting (pure; MiniatureFilter drives it on the GL thread).
 * A material pass chain runs only on an accepted pose or a material switch; every other output tick reuses the held result.
 * Handoff section 8 counters: pose_accepted, material_executions, cache_reuse, presented_output.
 */
class MaterialGate {
  var poseAccepted = 0L; private set
  var executions = 0L; private set
  var cacheReuse = 0L; private set
  var presented = 0L; private set
  var switches = 0L; private set

  /** Material switch requested (counted once; the held pose is re-rendered on the next tick). */
  fun onSwitch() { switches++ }

  /**
   * One non-duplicate output tick. [pose] = a new pose was accepted; [switchRerender] = a pending switch forces a re-render of the held pose.
   * Returns true when the material chain must execute now ([active] = a non-Original material is on).
   */
  fun tick(pose: Boolean, switchRerender: Boolean, active: Boolean): Boolean {
    presented++
    if (pose) poseAccepted++
    val render = pose || switchRerender
    if (!render) cacheReuse++
    val run = render && active
    if (run) executions++
    return run
  }
}
