package com.mominc.lbf

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES20.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs one material's pass chain (docs/MATERIALS_CONTRACT.md). GL-THREAD ONLY (all calls come from MiniatureFilter.draw / init / release).
 * Shaders compile once per material; per-pass FBOs are allocated on first use / size change, never per frame.
 * Any compile / link / FBO failure throws [MaterialException]; the caller disables the material and falls back to Original.
 */
class MaterialRenderer(private val assets: AssetManager) {
  class MaterialException(msg: String) : Exception(msg)
  companion object {
    const val PASS_UNIT0 = 1; const val TEX_UNIT0 = 5 // 0 = uSrc; MaterialTest guards overlap + the GLES2 8-unit floor
    /** uDepth (Phase 4 surface inputs): past every pass unit (1..4) and texture unit (5..8) so it can never collide (the 0.11.0 grey-noise bug was uTex0 sharing uPass3's unit). */
    const val DEPTH_UNIT = 9
    /** Dual / surface shaders need units 0..[DEPTH_UNIT]; GLES2 only guarantees 8, every phone GPU reports 16. Fewer = surface mapping off, legacy runs. */
    const val SURFACE_UNITS = DEPTH_UNIT + 1
    /** Every texture unit a material may bind, for the uniqueness assert. */
    fun unitsUsed(passes: Int, textures: Int): List<Int> =
      listOf(0) + (0 until minOf(passes - 1, 4)).map { PASS_UNIT0 + it } + (0 until minOf(textures, 4)).map { TEX_UNIT0 + it }
  }

  private class Pass(val prog: Int, val scale: Float, val grid: Boolean = false) {
    val loc = HashMap<String, Int>()
    fun u(n: String) = loc.getOrPut(n) { glGetUniformLocation(prog, n) }
    var fbo = 0; var tex = 0; var w = 0; var h = 0
  }

  private var material: Material? = null
  private var passes: List<Pass> = emptyList()
  private var mix: Pass? = null // built-in strength pass for materials whose last shader has no uAmt
  private var texIds = IntArray(0)
  private var dir0 = ""; private var highp0 = true
  private var common0 = ""; private var lib0: String? = null; private var main0 = ""
  private var surfPass: Pass? = null // surface variant of the last pass, compiled lazily on first live-depth frame
  private var surfFailed = false
  private var surfUnitsOk = false
  private var srcW = 0; private var srcH = 0
  private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }

  val activeId get() = material?.id ?: MaterialRegistry.ORIGINAL

  /** Compile everything for [m]; throws on any failure and leaves the renderer on Original. */
  fun load(m: Material, dir: String) {
    unload()
    try {
      val r = IntArray(2); val pr = IntArray(1)
      glGetShaderPrecisionFormat(GL_FRAGMENT_SHADER, GL_HIGH_FLOAT, r, 0, pr, 0)
      val highp = r[0] != 0 || r[1] != 0
      val common = runCatching { text("$dir/common.glsl") }.getOrDefault("")
      dir0 = dir; highp0 = highp; common0 = common; lib0 = null; surfFailed = false
      val un = IntArray(1); glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, un, 0); surfUnitsOk = un[0] >= SURFACE_UNITS
      val ps = ArrayList<Pass>()
      for (p in m.passes) {
        val src = text("$dir/${p.frag}")
        val fs = if (p.surf) MaterialShaderSource.surfaceFragment(common, surfLib(), src, surfMain(), false, highp) else MaterialShaderSource.fragment(common, src, highp)
        ps.add(Pass(program(fs, p.frag), p.scale, p.grid))
      }
      passes = ps
      mix = Pass(program(MaterialShaderSource.fragment("", MaterialAmt.MIX_FRAG, highp), "mix"), ps.last().scale)
      texIds = IntArray(m.textures.size) { texture("$dir/${m.textures[it]}") }
      material = m
    } catch (e: Exception) { unload(); throw if (e is MaterialException) e else MaterialException("${m.id}: ${e.message}") }
  }

  private fun surfLib() = lib0 ?: text("$dir0/surface.glsl").also { lib0 = it; main0 = text("$dir0/surface_main.glsl") }
  private fun surfMain() = main0

  /** True when [m] has a surface variant that compiled (or can still be tried). Never throws: a failed surface compile keeps the look on its legacy shader. */
  fun surfaceAvailable() = material?.surface != null && surfUnitsOk && !surfFailed

  private fun surfaceChain(): List<Pass>? {
    val m = material ?: return null
    val f = m.surface ?: return null
    var sp = surfPass
    if (sp == null) {
      try {
        val src = text("$dir0/$f")
        sp = Pass(program(MaterialShaderSource.surfaceFragment(common0, surfLib(), src, surfMain(), true, highp0), f), passes.last().scale, passes.last().grid)
        surfPass = sp
      } catch (e: Exception) { surfFailed = true; android.util.Log.w("LBF", "surface variant ${m.id} unavailable: ${e.message}"); return null }
    }
    return passes.dropLast(1) + sp
  }

  fun unload() {
    for (p in passes + listOfNotNull(mix, surfPass)) { glDeleteProgram(p.prog); freeTarget(p) }
    mix = null
    if (texIds.isNotEmpty()) glDeleteTextures(texIds.size, texIds, 0)
    passes = emptyList(); texIds = IntArray(0); material = null; surfPass = null; lib0 = null
  }

  /** GL context or output size changed: old objects are gone / wrong size; recompile happens via the next [load]. */
  fun contextLost() { mix = null; passes = emptyList(); texIds = IntArray(0); material = null; surfPass = null; lib0 = null }

  /** Run the chain on the held pose [src] (w x h); returns the final pass texture (the held material texture). */
  fun render(src: Int, w: Int, h: Int, seed: Float, amt: Float = MaterialAmt.DEFAULT, surf: SurfaceInput? = null, size: Float = MaterialSize.DEFAULT): Int {
    val m = material ?: throw MaterialException("no material loaded")
    // Surface variant only when the caller has live depth AND this look has one that compiled; otherwise today's shaders, untouched.
    val chain = if (surf != null) surfaceChain() ?: passes else passes
    val useSurf = chain !== passes
    srcW = w; srcH = h
    glDisable(GL_BLEND) // pass outputs are plain RGBA8 (alpha may carry a feature layer): never blend / premultiply
    val sz = MaterialSize.clamp(size)
    val cell = m.cell?.let { MaterialGrid.cellPx(it.first, minOf(w, h), sz) to MaterialGrid.cellPx(it.second, minOf(w, h), sz) }
    val gridW = cell?.let { MaterialGrid.count(w, it.first) } ?: 0
    val gridH = cell?.let { MaterialGrid.count(h, it.second) } ?: 0
    for ((i, p) in chain.withIndex()) {
      if (cell != null && p.grid) ensureTarget(p, gridW, gridH)
      else ensureTarget(p, maxOf(1, (w * p.scale).toInt()), maxOf(1, (h * p.scale).toInt()))
      glBindFramebuffer(GL_FRAMEBUFFER, p.fbo)
      glViewport(0, 0, p.w, p.h)
      glUseProgram(p.prog)
      val aPos = glGetAttribLocation(p.prog, "aPos")
      glVertexAttribPointer(aPos, 2, GL_FLOAT, false, 0, quad)
      glEnableVertexAttribArray(aPos)
      bind(p, "uSrc", 0, src)
      for (k in 0 until i.coerceAtMost(4)) bind(p, "uPass$k", PASS_UNIT0 + k, chain[k].tex)
      // uTex0 used unit 4 before 0.11.1 and clobbered uPass3: clay/felt/watercolor rendered their grain texture, not the camera
      for (k in texIds.indices.take(4)) bind(p, "uTex$k", TEX_UNIT0 + k, texIds[k])
      glUniform2f(p.u("uTexel"), 1f / w, 1f / h)
      glUniform2f(p.u("uSize"), p.w.toFloat(), p.h.toFloat())
      glUniform1f(p.u("uRef"), minOf(p.w, p.h) / 1080f)
      glUniform1f(p.u("uSeed"), seed)
      glUniform1f(p.u("uMatSize"), sz) // uniform only: a slider move never recompiles (loc -1 = unused by this pass)
      if (cell != null) { glUniform2f(p.u("uCell"), cell.first.toFloat(), cell.second.toFloat()); glUniform2f(p.u("uGrid"), gridW.toFloat(), gridH.toFloat()) }
      glUniform1f(p.u("uAmt"), amt) // no-op (loc -1) unless the shader handles strength itself
      if (useSurf && i == chain.size - 1 && surf != null) bindSurface(p, surf)
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
      glDisableVertexAttribArray(aPos)
    }
    val last = chain.last()
    var out = last.tex
    val x = mix
    if (x != null && MaterialAmt.needsGenericPass(amt, last.u("uAmt") >= 0)) {
      ensureTarget(x, last.w, last.h)
      glBindFramebuffer(GL_FRAMEBUFFER, x.fbo)
      glViewport(0, 0, x.w, x.h)
      glUseProgram(x.prog)
      val aPos = glGetAttribLocation(x.prog, "aPos")
      glVertexAttribPointer(aPos, 2, GL_FLOAT, false, 0, quad)
      glEnableVertexAttribArray(aPos)
      bind(x, "uSrc", 0, src); bind(x, "uMat", 1, last.tex)
      glUniform1f(x.u("uAmt"), amt)
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
      glDisableVertexAttribArray(aPos)
      out = x.tex
    }
    glActiveTexture(GL_TEXTURE0)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    val e = glGetError()
    if (e != GL_NO_ERROR) throw MaterialException("${m.id}: GL error 0x${Integer.toHexString(e)}")
    return out
  }

  /** Phase 4 inputs (docs/MATERIALS_CONTRACT.md section 5). uDepth sits on [DEPTH_UNIT], which no pass or texture ever uses. */
  private fun bindSurface(p: Pass, s: SurfaceInput) {
    bind(p, "uDepth", DEPTH_UNIT, s.depthTex)
    glUniform4f(p.u("uK"), s.fx, s.fy, s.cx, s.cy)
    glUniform2f(p.u("uDepthSize"), s.w.toFloat(), s.h.toFloat())
    glUniform3f(p.u("uUp"), s.up[0], s.up[1], s.up[2])
    glUniform1f(p.u("uZf"), s.focusM)
  }

  private fun bind(p: Pass, name: String, unit: Int, tex: Int) {
    val loc = p.u(name); if (loc < 0) return // uniform unused by this pass
    glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(GL_TEXTURE_2D, tex); glUniform1i(loc, unit)
  }

  private fun ensureTarget(p: Pass, w: Int, h: Int) {
    if (p.fbo != 0 && p.w == w && p.h == h) return
    freeTarget(p)
    val t = IntArray(1); glGenTextures(1, t, 0)
    glBindTexture(GL_TEXTURE_2D, t[0])
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    val f = IntArray(1); glGenFramebuffers(1, f, 0)
    glBindFramebuffer(GL_FRAMEBUFFER, f[0])
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t[0], 0)
    val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
    p.fbo = f[0]; p.tex = t[0]; p.w = w; p.h = h
    if (st != GL_FRAMEBUFFER_COMPLETE) throw MaterialException("FBO incomplete 0x${Integer.toHexString(st)} at ${w}x$h")
  }

  private fun freeTarget(p: Pass) {
    if (p.fbo != 0) { glDeleteFramebuffers(1, intArrayOf(p.fbo), 0); glDeleteTextures(1, intArrayOf(p.tex), 0) }
    p.fbo = 0; p.tex = 0; p.w = 0; p.h = 0
  }

  private fun program(frag: String, name: String): Int {
    val vs = shader(GL_VERTEX_SHADER, MaterialShaderSource.VERT, "vertex")
    val fs = try { shader(GL_FRAGMENT_SHADER, frag, name) } catch (e: Exception) { glDeleteShader(vs); throw e }
    val p = glCreateProgram()
    glAttachShader(p, vs); glAttachShader(p, fs); glLinkProgram(p)
    glDeleteShader(vs); glDeleteShader(fs)
    val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
    if (ok[0] == 0) { val log = glGetProgramInfoLog(p); glDeleteProgram(p); throw MaterialException("link $name: ${log.take(200)}") }
    return p
  }

  private fun shader(type: Int, src: String, name: String): Int {
    val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s)
    val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
    if (ok[0] == 0) { val log = glGetShaderInfoLog(s); glDeleteShader(s); throw MaterialException("compile $name: ${log.take(200)}") }
    return s
  }

  private fun text(path: String) = assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) }

  /** POT REPEAT texture (contract); non-POT is rejected because GLES 2.0 cannot REPEAT it. */
  private fun texture(path: String): Int {
    val bmp = assets.open(path).use { BitmapFactory.decodeStream(it) } ?: throw MaterialException("texture $path unreadable")
    val pot = { v: Int -> v > 0 && (v and (v - 1)) == 0 }
    if (!pot(bmp.width) || !pot(bmp.height)) { bmp.recycle(); throw MaterialException("texture $path not power-of-two") }
    val t = IntArray(1); glGenTextures(1, t, 0)
    glBindTexture(GL_TEXTURE_2D, t[0])
    GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0); bmp.recycle()
    // atlas_* (glyph sheets): no mips (LOD spikes at cell seams draw a grid) and clamped, so a sample never wraps into the opposite glyph
    val atlas = MaterialGrid.isAtlas(path)
    if (!atlas) glGenerateMipmap(GL_TEXTURE_2D)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, if (atlas) GL_LINEAR else GL_LINEAR_MIPMAP_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    val wrap = if (atlas) GL_CLAMP_TO_EDGE else GL_REPEAT
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap)
    return t[0]
  }
}
