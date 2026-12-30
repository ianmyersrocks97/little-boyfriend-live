package com.mominc.lbf

import org.json.JSONObject

/** One shader pass of a material (docs/MATERIALS_CONTRACT.md section 3). [scale] = output size relative to the held pose. */
data class MaterialPass(val frag: String, val scale: Float, /** Renders at the material's character-cell grid (see [MaterialGrid]) instead of [scale]. */ val grid: Boolean = false,
  /** Dual shader (Phase 4 new looks): assembled with surface.glsl + surface_main.glsl and `LBF_SURFACE 0` in legacy mode, so it also runs without depth. */
  val surf: Boolean = false)

data class Material(
  val id: String, val name: String, val status: String,
  val passes: List<MaterialPass>, val textures: List<String>,
  /** Asset folder the material's shaders / textures live in. */
  val dir: String = MaterialRegistry.DIR,
  /** Optional character cell (w, h) in px at a 1080 short edge; gives every pass uCell / uGrid and lets `grid` passes run at cell resolution. */
  val cell: Pair<Int, Int>? = null,
  /** Phase 4: fragment that replaces the LAST pass when surface inputs are live (flag + depth). null = no surface variant, legacy always. */
  val surface: String? = null,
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

  /** No lab IDs or asset paths from preferences. Preserve the catalogue's ordering. */
  fun favorites(ids: Set<String>): Set<String> = selectable(false)
    .filter { !it.isOriginal && it.id in ids }.mapTo(linkedSetOf()) { it.id }

  fun choices(ids: Set<String>, debug: Boolean): List<Material> {
    val all = selectable(debug)
    val pinned = favorites(ids)
    return all.sortedBy { when { it.isOriginal -> 0; it.id in pinned -> 1; else -> 2 } }
  }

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
          if (frag.isNotEmpty()) passes.add(MaterialPass(frag, p.optDouble("scale", 1.0).toFloat().coerceIn(0.125f, 1f), p.optBoolean("grid", false), p.optBoolean("surf", false)))
        }
        val tex = ArrayList<String>()
        val ta = m.optJSONArray("textures")
        for (j in 0 until (ta?.length() ?: 0)) {
          val e = ta!!.opt(j)
          val f = if (e is JSONObject) e.optString("file", e.optString("src", "")) else e?.toString().orEmpty()
          if (f.isNotEmpty()) tex.add(f)
        }
        val ce = m.optJSONArray("cell")
        val cell = if (ce != null && ce.length() == 2 && ce.optInt(0) > 0 && ce.optInt(1) > 0) ce.getInt(0) to ce.getInt(1) else null
        out.add(Material(id, m.optString("name", id), m.optString("status", "candidate"), passes, tex, dir, cell, m.optString("surface", "").ifEmpty { null }))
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

/** Material Size (LB 0.16.0): one global multiplier 0.25..4.0 (1 = authored look), log slider. Pure so it is unit-tested. */
object MaterialSize {
  const val MIN = 0.25f; const val MAX = 4f; const val DEFAULT = 1f
  const val PREF = "matSize"
  fun clamp(s: Float) = if (s.isNaN()) DEFAULT else s.coerceIn(MIN, MAX)
  /** Slider position t in 0..1 -> size = 2^(4t - 2). */
  fun fromT(t: Float) = clamp(Math.pow(2.0, 4.0 * t.coerceIn(0f, 1f) - 2.0).toFloat())
  fun toT(size: Float) = ((Math.log(clamp(size).toDouble()) / Math.log(2.0) + 2.0) / 4.0).toFloat().coerceIn(0f, 1f)
  fun label(size: Float) = "Material Size: ${"%.2f".format(java.util.Locale.US, clamp(size))}x"
  /** Original is a true bypass: Size is hidden and never applied. */
  fun applies(materialId: String) = materialId != MaterialRegistry.ORIGINAL
}

/** Character-cell grid maths for cell materials (Digital Mosaic). Pure so it is unit-tested; MaterialRenderer and the web harness use the same rules. */
object MaterialGrid {
  /** Cell px in the held pose: the registry's 1080-short-edge cell scaled to this pose, never below 4 px. */
  fun cellPx(cell: Int, shortEdge: Int) = maxOf(4, Math.round(cell * shortEdge / 1080f))
  /** Same with Material Size: scales both axes (glyph aspect kept), floor 4 px, cap 2/15 of the short edge (96 px at 720). Size 1 == the plain overload. */
  fun cellPx(cell: Int, shortEdge: Int, size: Float) = if (size == 1f) cellPx(cell, shortEdge) else maxOf(4, minOf(Math.round(cell * shortEdge / 1080f * size), maxOf(4, Math.round(shortEdge * 2 / 15f))))
  /** Cells needed to cover [px] (partial last cell is cropped). */
  fun count(px: Int, cellPx: Int) = (px + cellPx - 1) / cellPx
  // ponytail: name-based flag; atlas_* textures (glyph sheets) must not use mips or REPEAT. A registry field if a second kind of texture needs special loading.
  fun isAtlas(path: String) = path.substringAfterLast('/').startsWith("atlas_")
}

object MaterialShaderSource {
  const val VERT = "attribute vec2 aPos;\nvarying vec2 vUv;\nvoid main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.,1.); }\n"
  const val PRECISION = "precision mediump float;\n"
  /** [highp] = fragment highp supported; passes opening with `precision highp float;` are downgraded to mediump otherwise (contract fallback). */
  fun fragment(common: String, pass: String, highp: Boolean = true) =
    PRECISION + common + '\n' + if (highp) pass else pass.replace("precision highp float;", "precision mediump float;")

  /**
   * Phase 4 assembly: `precision + #define LBF_SURFACE n + common + surface.glsl + pass + surface_main.glsl`. Only surface variants and dual (`surf`) passes use it;
   * every legacy pass keeps [fragment] byte-for-byte. [surfaceOn] = depth inputs are bound (uDepth, uK, ...); off = the same look in screen space.
   */
  fun surfaceFragment(common: String, lib: String, pass: String, main: String, surfaceOn: Boolean, highp: Boolean = true) =
    PRECISION + "#define LBF_SURFACE ${if (surfaceOn) 1 else 0}\n" + common + '\n' + lib + '\n' +
      (if (highp) pass else pass.replace("precision highp float;", "precision mediump float;")) + '\n' + main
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

/** Immutable text for a single selected look. Only the worker reads shader assets. */
internal data class ShaderText(val high: String, val normal: String) {
  operator fun get(highp: Boolean) = if (highp) high else normal
}

internal data class MaterialFiles(
  val material: Material,
  val fragments: List<ShaderText>,
  val surface: ShaderText?,
  val mix: ShaderText,
) {
  companion object {
    fun read(m: Material, read: (String) -> String): MaterialFiles {
      fun text(name: String) = read("${m.dir}/$name")
      // Include the precision directive inside the shared surface library as well as each pass.
      fun both(assemble: (Boolean) -> String) = ShaderText(assemble(true),
        assemble(false).replace("precision highp float;", "precision mediump float;"))
      val common = try { text("common.glsl") } catch (_: java.io.FileNotFoundException) { "" }
      val lib by lazy { text("surface.glsl") }
      val main by lazy { text("surface_main.glsl") }
      val passes = m.passes.map { pass ->
        val body = text(pass.frag)
        if (pass.surf) both { MaterialShaderSource.surfaceFragment(common,lib,body,main,false,it) }
        else both { MaterialShaderSource.fragment(common,body,it) }
      }
      val surface = m.surface?.let { name ->
        runCatching {
          val body = text(name)
          both { MaterialShaderSource.surfaceFragment(common,lib,body,main,true,it) }
        }.getOrNull()
      }
      return MaterialFiles(m, passes, surface, both { MaterialShaderSource.fragment("",MaterialAmt.MIX_FRAG,it) })
    }
  }
}

/** One reader and one replaceable request. Slow IO cannot publish a cancelled selection. */
internal class MaterialInbox(
  private val read: (String) -> String,
  private val worker: java.util.concurrent.ExecutorService =
    java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "MaterialFiles").apply { isDaemon = true } },
) {
  private var wanted: Material? = null
  private var running = false
  private var ready: Result<MaterialFiles>? = null
  private var revision = 0
  private var closed = false

  @Synchronized fun request(m: Material): Result<MaterialFiles>? {
    if (closed) return null
    if (m != wanted) {
      revision++
      wanted = m
      ready = null
    }
    if (!running && ready == null) {
      running = true
      worker.execute(::drain)
    }
    return ready
  }

  private fun drain() {
    while (true) {
      val m: Material
      val stamp: Int
      synchronized(this) {
        m = wanted ?: run { running = false; return }
        stamp = revision
      }
      val result = runCatching { MaterialFiles.read(m, read) }
      synchronized(this) {
        if (stamp == revision) {
          ready = result
          running = false
          return
        }
      }
    }
  }

  @Synchronized fun cancel() {
    revision++
    wanted = null
    ready = null
  }
  @Synchronized fun close() {
    closed = true
    cancel()
    worker.shutdownNow()
  }
}
