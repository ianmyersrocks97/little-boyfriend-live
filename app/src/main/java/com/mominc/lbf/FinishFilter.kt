package com.mominc.lbf

import android.content.Context
import android.opengl.GLES20.*
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * STAGE 2 of the look (output-cadence finish; plan v2 §3, §6, §7): runs on EVERY output tick,
 * never held, so grain (and any later zoom/glass pass) keep moving while [MiniatureFilter] holds a pose.
 * One pass: exposure -> white balance (warmth/tint) -> contrast -> highlight roll-off -> saturation
 * -> vibrance -> gamma -> whole-frame luma film grain. Display-referred, like stage 1.
 *
 * Grain is applied once, here, in final output coordinates (cell size scales with output width so it
 * looks the same at 540/720/1080) after all blur/grade, over the whole picture.
 */
class FinishFilter : BaseFilterRender() {

  @Volatile var params: FloatArray = Look.effective(Look.BUILT_IN[Look.DEFAULT]!!, 1f)
  /** Raw image (A/B): finish is skipped too. */
  @Volatile var bypass = false
  /** Black & White (Look settings): Rec.709 luma after the grade, before grain. Never touches saved colour values. */
  @Volatile var mono = false
  /** Optional grain seed key (e.g. the selected held-frame id from the temporal worker). null = per output tick (legacy). */
  @Volatile var seedKey: (() -> Long)? = null
  /** Output-tick counter; also the grain seed, so a photo's grain is reproducible from [seed]. GL-thread write. */
  @Volatile var tickId = 0L
    private set
  val seed get() = seedOf(seedKey?.invoke() ?: tickId)

  private var prog = 0
  private var aPos = 0
  private var aTex = 0
  private val loc = HashMap<String, Int>()
  private fun u(n: String) = loc.getOrPut(n) { glGetUniformLocation(prog, n) }

  init {
    val quad = floatArrayOf(-1f, -1f, 0f, 0f, 0f, 1f, -1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f, 1f, 1f)
    squareVertex = ByteBuffer.allocateDirect(quad.size * FLOAT_SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    squareVertex.put(quad).position(0)
  }

  override fun initGlFilter(context: Context) {
    prog = GlUtil.createProgram(VERT, FRAG)
    aPos = glGetAttribLocation(prog, "aPosition")
    aTex = glGetAttribLocation(prog, "aTextureCoord")
    loc.clear()
  }

  override fun drawFilter() {}
  override fun disableResources() {}

  override fun draw() {
    tickId++
    val p = params
    val out = getRenderHandler().fboId[0]
    val neutral = bypass || Look.isColorNeutral(p)
    glBindFramebuffer(GL_FRAMEBUFFER, out)
    glViewport(0, 0, width, height)
    glUseProgram(prog)
    squareVertex.position(SQUARE_VERTEX_DATA_POS_OFFSET)
    glVertexAttribPointer(aPos, 3, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(aPos)
    squareVertex.position(SQUARE_VERTEX_DATA_UV_OFFSET)
    glVertexAttribPointer(aTex, 2, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(aTex)
    glActiveTexture(GL_TEXTURE0)
    glBindTexture(GL_TEXTURE_2D, previousTexId)
    glUniform1i(u("uTex"), 0)
    // neutral => identity uniforms (still one cheap pass; keeps the FBO chain simple).
    val n = if (neutral) NEUTRAL else p
    glUniform1f(u("uExpo"), n[Look.idx("exposure")])
    glUniform1f(u("uTemp"), n[Look.idx("temperature")])
    glUniform1f(u("uTint"), n[Look.idx("tint")])
    glUniform1f(u("uCon"), n[Look.idx("contrast")])
    glUniform1f(u("uRoll"), n[Look.idx("rolloff")])
    glUniform1f(u("uSat"), n[Look.idx("saturation")])
    glUniform1f(u("uVib"), n[Look.idx("vibrance")])
    glUniform1f(u("uGamma"), n[Look.idx("gamma")])
    glUniform1f(u("uGrain"), Look.grainAmp(n[Look.idx("grain")]) * GRAIN_AMP)
    // size is in 720-wide reference px, scaled to this output width, never below 1 px
    glUniform1f(u("uGrainPx"), maxOf(1f, n[Look.idx("grainSize")] * width / 720f))
    glUniform1f(u("uSeed"), seed)
    glUniform1f(u("uMono"), if (mono && !bypass) 1f else 0f)
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    glDisableVertexAttribArray(aPos)
    glDisableVertexAttribArray(aTex)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  override fun release() {
    if (prog != 0) glDeleteProgram(prog)
    prog = 0
  }

  companion object {
    /** Grain slider 1.0 = this normalised amplitude (plan §7 shader-tuning range 0.004-0.012 sits at slider 0.35-1). */
    const val GRAIN_AMP = 0.012f
    private val NEUTRAL = FloatArray(Look.N) { i -> Look.PARAMS[i].neutral ?: Look.PARAMS[i].def }
    /** Seed varies per output tick; wrap keeps the float exactly representable on the GPU. */
    fun seedOf(tick: Long) = ((tick % 997) * 0.6180339f)

    private const val VERT = """
attribute vec4 aPosition;
attribute vec2 aTextureCoord;
varying vec2 v;
void main() { gl_Position = aPosition; v = aTextureCoord; }
"""
    private const val FRAG = """
precision highp float;
uniform sampler2D uTex;
uniform float uExpo, uTemp, uTint, uCon, uRoll, uSat, uVib, uGamma, uGrain, uGrainPx, uSeed, uMono;
varying vec2 v;
const vec3 W = vec3(0.2126, 0.7152, 0.0722);
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233)) + uSeed) * 43758.5453); }
void main() {
  vec3 c = texture2D(uTex, v).rgb;
  c *= exp2(uExpo);
  // white balance: + warmth lifts red / drops blue; + tint pushes magenta (drops green)
  c *= vec3(1.0 + 0.20 * uTemp + 0.05 * uTint, 1.0 - 0.10 * uTint, 1.0 - 0.20 * uTemp + 0.05 * uTint);
  c = (c - 0.5) * uCon + 0.5;
  float l = dot(c, W);
  if (uRoll > 0.0 && l > 0.72) {              // hue-preserving soft shoulder above the knee
    float x = (l - 0.72) / 0.28;
    float l1 = 0.72 + 0.28 * x / (1.0 + 0.6 * uRoll * x);
    c *= l1 / l;
  }
  c = clamp(c, 0.0, 1.0);
  l = dot(c, W);
  c = mix(vec3(l), c, uSat);
  float chroma = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
  // vibrance rolls off on already-vivid colours and fades in the shadows (no chroma-noise boost)
  c = mix(vec3(l), c, 1.0 + uVib * (1.0 - chroma) * smoothstep(0.04, 0.25, l));
  c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / uGamma));
  if (uMono > 0.5) c = vec3(dot(c, W));                                     // Rec.709 luma, after grade, before (grayscale) grain
  if (uGrain > 0.0) {
    float g = hash(floor(gl_FragCoord.xy / uGrainPx)) - 0.5;
    float lum = dot(c, W);
    c += vec3(g * 2.0 * uGrain * (0.55 + 0.45 * 4.0 * lum * (1.0 - lum)));   // luma grain, strongest in midtones
  }
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
  }
}
