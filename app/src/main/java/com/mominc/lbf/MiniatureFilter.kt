package com.mominc.lbf

import android.content.Context
import android.opengl.GLES20.*
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Tilt-shift miniature look as ONE RootEncoder filter, so preview, recording and stream
 * all receive the identical frame (filters run once on RootEncoder's GL thread).
 *
 * Passes: 4-level blur pyramid (1/2..1/16 res, separable 9-tap Gaussian each, cumulative)
 * -> composite (band mask, pyramid interpolation, unsharp, colour) into our output FBO.
 * Toy cadence = skip rendering: the output FBO keeps the last image, encoder keeps 30 fps PTS.
 * Shaders work display-referred (no linearisation); documented in docs/DECISIONS.md.
 */
class MiniatureFilter : BaseFilterRender() {

  /** Effective (intensity-applied) params in Look.PARAMS order. Swapped atomically from UI. */
  @Volatile var params: FloatArray = Look.effective(Look.BUILT_IN[Look.DEFAULT]!!, 1f)
  /** Look A/B: raw image (motion cadence still applies). */
  @Volatile var bypass = false
  /** One-tap Natural motion: every camera frame is shown. */
  @Volatile var motionBypass = false
  /** Last full render CPU-submit time, ms (rough; GPU timer queries are a later step). */
  @Volatile var renderMs = 0f
    private set
  /** Per-second diagnostics, published from the GL thread. */
  @Volatile var stats = Stats(0f, 0f, 0f, 0L)
    private set
  /** ticks = output frames/s (one per camera frame); unique = fresh images/s; held = intentional repeats/s; misses = cadence slots with no camera frame (accidental). */
  data class Stats(val ticksPerSec: Float, val uniquePerSec: Float, val heldPerSec: Float, val misses: Long)

  private class Prog(val id: Int) {
    val aPos = glGetAttribLocation(id, "aPosition")
    val aTex = glGetAttribLocation(id, "aTextureCoord")
    private val cache = HashMap<String, Int>()
    fun u(name: String) = cache.getOrPut(name) { glGetUniformLocation(id, name) }
  }

  private lateinit var blur: Prog
  private lateinit var composite: Prog
  private lateinit var copy: Prog

  private val levels = 4
  private val lvW = IntArray(levels); private val lvH = IntArray(levels)
  // initFBO fills 1-element int[]s: tmp = horizontal-pass target, o = level result.
  private val tfA = Array(levels) { IntArray(1) }; private val trA = Array(levels) { IntArray(1) }; private val ttA = Array(levels) { IntArray(1) }
  private val ofA = Array(levels) { IntArray(1) }; private val orA = Array(levels) { IntArray(1) }; private val otA = Array(levels) { IntArray(1) }

  private val cadence = Cadence()
  private var windowStart = 0L
  private var needsRender = true

  init {
    val quad = floatArrayOf(
      -1f, -1f, 0f, 0f, 0f,
      1f, -1f, 0f, 1f, 0f,
      -1f, 1f, 0f, 0f, 1f,
      1f, 1f, 0f, 1f, 1f,
    )
    squareVertex = ByteBuffer.allocateDirect(quad.size * FLOAT_SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    squareVertex.put(quad).position(0)
  }

  override fun initGlFilter(context: Context) {
    blur = Prog(GlUtil.createProgram(VERT, BLUR_FRAG))
    composite = Prog(GlUtil.createProgram(VERT, COMPOSITE_FRAG))
    copy = Prog(GlUtil.createProgram(VERT, COPY_FRAG))
    var w = width; var h = height
    for (i in 0 until levels) {
      w = max(1, w / 2); h = max(1, h / 2)
      lvW[i] = w; lvH[i] = h
      // ponytail: initFBO also allocates a depth RBO we don't need; small, revisit if VRAM matters.
      initFBO(w, h, tfA[i], trA[i], ttA[i])
      initFBO(w, h, ofA[i], orA[i], otA[i])
    }
    needsRender = true // fresh output FBO: never show an empty held frame
  }

  override fun drawFilter() {}
  override fun disableResources() {}

  override fun draw() {
    val now = System.nanoTime()
    // RootEncoder draws filters twice per camera frame while encoding (encoder + preview):
    // the 2nd call must not count as a tick or re-render. Output FBO already holds the image.
    if (cadence.isDuplicate(now)) return
    val p = params
    cadence.uniqueFps = if (motionBypass) 0f else p[I_CADENCE]
    val fresh = cadence.tick(now) || needsRender
    publishStats(now)
    // Hold = don't touch our output texture; encoder still gets a frame with a fresh PTS this tick.
    if (!fresh) return
    needsRender = false

    val out = getRenderHandler().fboId[0]
    if (bypass || Look.isNeutral(p)) {
      pass(copy, out, width, height) { bindTex(copy, "uTex", 0, previousTexId) }
    } else {
      var src = previousTexId
      for (i in 0 until levels) {
        val w = lvW[i]; val h = lvH[i]
        pass(blur, tfA[i][0], w, h) {
          bindTex(blur, "uTex", 0, src)
          glUniform2f(blur.u("uDir"), STEP / w, 0f)
        }
        pass(blur, ofA[i][0], w, h) {
          bindTex(blur, "uTex", 0, ttA[i][0])
          glUniform2f(blur.u("uDir"), 0f, STEP / h)
        }
        src = otA[i][0]
      }
      pass(composite, out, width, height) {
        val c = composite
        bindTex(c, "s0", 0, previousTexId)
        for (i in 0 until levels) bindTex(c, "s${i + 1}", i + 1, otA[i][0])
        glUniform1f(c.u("uFocusY"), p[Look.idx("focusY")])
        glUniform1f(c.u("uWidth"), p[Look.idx("focusWidth")])
        glUniform1f(c.u("uFeather"), p[Look.idx("feather")])
        glUniform1f(c.u("uTop"), p[Look.idx("top")])
        glUniform1f(c.u("uBottom"), p[Look.idx("bottom")])
        // radius is in 1080-wide reference px; scale to this output width
        glUniform1f(c.u("uRadiusPx"), p[Look.idx("radius")] * width / 1080f)
        glUniform1f(c.u("uAngle"), Math.toRadians(p[Look.idx("angle")].toDouble()).toFloat())
        glUniform1f(c.u("uAspect"), width.toFloat() / height)
        glUniform1f(c.u("uSat"), p[Look.idx("saturation")])
        glUniform1f(c.u("uCon"), p[Look.idx("contrast")])
        glUniform1f(c.u("uGamma"), p[Look.idx("gamma")])
        glUniform1f(c.u("uExpo"), p[Look.idx("exposure")])
        glUniform1f(c.u("uSharp"), p[Look.idx("sharpness")])
      }
    }
    glActiveTexture(GL_TEXTURE0)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    renderMs = (System.nanoTime() - now) / 1e6f
  }

  private fun publishStats(now: Long) {
    if (windowStart == 0L) windowStart = now
    val dt = now - windowStart
    if (dt < 1_000_000_000L) return
    val k = 1e9f / dt
    stats = Stats(cadence.ticks * k, cadence.refreshes * k, (cadence.ticks - cadence.refreshes) * k, cadence.misses)
    cadence.resetWindow(); windowStart = now
  }

  private inline fun pass(prog: Prog, fbo: Int, w: Int, h: Int, uniforms: () -> Unit) {
    glBindFramebuffer(GL_FRAMEBUFFER, fbo)
    glViewport(0, 0, w, h)
    glUseProgram(prog.id)
    squareVertex.position(SQUARE_VERTEX_DATA_POS_OFFSET)
    glVertexAttribPointer(prog.aPos, 3, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(prog.aPos)
    squareVertex.position(SQUARE_VERTEX_DATA_UV_OFFSET)
    glVertexAttribPointer(prog.aTex, 2, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(prog.aTex)
    uniforms()
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    glDisableVertexAttribArray(prog.aPos)
    glDisableVertexAttribArray(prog.aTex)
  }

  private fun bindTex(prog: Prog, name: String, unit: Int, tex: Int) {
    glActiveTexture(GL_TEXTURE0 + unit)
    glBindTexture(GL_TEXTURE_2D, tex)
    glUniform1i(prog.u(name), unit)
  }

  override fun release() {
    if (::blur.isInitialized) {
      glDeleteProgram(blur.id); glDeleteProgram(composite.id); glDeleteProgram(copy.id)
    }
    for (i in 0 until levels) {
      glDeleteFramebuffers(1, tfA[i], 0); glDeleteRenderbuffers(1, trA[i], 0); glDeleteTextures(1, ttA[i], 0)
      glDeleteFramebuffers(1, ofA[i], 0); glDeleteRenderbuffers(1, orA[i], 0); glDeleteTextures(1, otA[i], 0)
    }
  }

  companion object {
    private val I_CADENCE = Look.idx("cadence")
    /** Tap spacing in level texels. 2.0 keeps a 9-tap kernel gap-free with bilinear taps. */
    private const val STEP = 2f

    private const val VERT = """
attribute vec4 aPosition;
attribute vec2 aTextureCoord;
varying vec2 v;
void main() { gl_Position = aPosition; v = aTextureCoord; }
"""
    private const val COPY_FRAG = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 v;
void main() { gl_FragColor = texture2D(uTex, v); }
"""
    // 9-tap Gaussian via 5 bilinear fetches. Sigma ~1.6 taps * STEP texels per level.
    private const val BLUR_FRAG = """
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uDir;
varying vec2 v;
void main() {
  vec4 c = texture2D(uTex, v) * 0.2270270270;
  vec2 o1 = uDir * 1.3846153846;
  vec2 o2 = uDir * 3.2307692308;
  c += (texture2D(uTex, v + o1) + texture2D(uTex, v - o1)) * 0.3162162162;
  c += (texture2D(uTex, v + o2) + texture2D(uTex, v - o2)) * 0.0702702703;
  gl_FragColor = c;
}
"""
    // uv.y = 0 at TOP of the upright output (FBO v.y = 0 is bottom).
    // Pyramid sigmas in output px are roughly 6.4, 12.8, 25.6, 51.2 -> blend by log2.
    private const val COMPOSITE_FRAG = """
precision highp float;
uniform sampler2D s0; uniform sampler2D s1; uniform sampler2D s2; uniform sampler2D s3; uniform sampler2D s4;
uniform float uFocusY, uWidth, uFeather, uTop, uBottom, uRadiusPx, uAngle, uAspect;
uniform float uSat, uCon, uGamma, uExpo, uSharp;
varying vec2 v;
void main() {
  vec2 uv = vec2(v.x, 1.0 - v.y);
  vec2 p = (uv - vec2(0.5, uFocusY)) * vec2(uAspect, 1.0);
  float d = dot(p, vec2(-sin(uAngle), cos(uAngle)));
  float outside = max(abs(d) - uWidth * 0.5, 0.0);
  float m = smoothstep(0.0, max(uFeather, 0.001), outside);
  float strength = d < 0.0 ? uTop : uBottom;
  float sigma = m * strength * uRadiusPx * 0.5;
  float f = sigma < 6.4 ? sigma / 6.4 : min(4.0, 1.0 + log2(sigma / 6.4));

  vec3 c0 = texture2D(s0, v).rgb;
  vec3 c1 = texture2D(s1, v).rgb;
  c0 = clamp(c0 + uSharp * (c0 - c1), 0.0, 1.0);   // limited-overshoot unsharp
  vec3 c;
  if (f < 1.0) c = mix(c0, c1, f);
  else if (f < 2.0) c = mix(c1, texture2D(s2, v).rgb, f - 1.0);
  else if (f < 3.0) c = mix(texture2D(s2, v).rgb, texture2D(s3, v).rgb, f - 2.0);
  else c = mix(texture2D(s3, v).rgb, texture2D(s4, v).rgb, f - 3.0);

  c *= exp2(uExpo);
  c = (c - 0.5) * uCon + 0.5;
  float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
  c = mix(vec3(l), c, uSat);
  c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / uGamma));
  gl_FragColor = vec4(c, 1.0);
}
"""
  }
}
