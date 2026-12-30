package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthMathTest {
  @Test fun missingObservationNeverAdvancesAgeAndUnknownStampIsSingleUse() {
    val d = DepthEvidence()
    assertTrue(d.age(1L,null,true).isNaN())
    assertEquals(0f,d.age(2L,0L,true),0f)
    assertTrue(d.age(3L,null,true).isNaN())
    assertTrue(d.age(4L,-1L,true).isNaN())
    val ms = 1_000_000L
    assertEquals(0f,d.age(10*ms,10*ms,true),0f)
    assertEquals(200f,d.age(210*ms,null,true),0f)
    assertTrue(DepthStaleness.isStale(d.age(211*ms,null,true)))
    assertTrue(d.age(212*ms,212*ms,false).isNaN())
    assertTrue(d.age(213*ms,null,true).isNaN())
    assertTrue(d.age(211*ms,211*ms,true).isNaN())
    d.reset()
    assertEquals(0f,d.age(1L,1L,true),0f)
  }

  @Test fun maskAndMedianReuseScratchAcrossChangingFocusWidths() {
    val band = BooleanArray(768)
    val scratch = FloatArray(768)
    val codes = IntArray(768) { it%254 }
    repeat(100) { i ->
      val width = .2f + (i%7)*.09f
      val current = FocusBand.mask(24,32,.4f,width,.24f,.56f,band)
      assertTrue(current === band)
      val expected = FocusBand.mask(24,32,.4f,width,.24f,.56f)
      assertTrue(expected.contentEquals(band))
      assertEquals(FocusTracker.medianInv(codes,expected,.15f), FocusTracker.medianInv(codes,band,.15f,scratch),0f)
    }
  }

  private val p = DepthParams()
  private val ts = (0..1200 step 10).map { it.toFloat() }

  @Test fun easeOutCubicEndpointsAndMonotone() {
    assertEquals(0f, DepthMath.easeOutCubic(0f), 1e-6f); assertEquals(1f, DepthMath.easeOutCubic(1f), 1e-6f)
    assertEquals(0.875f, DepthMath.easeOutCubic(0.5f), 1e-6f)
    assertEquals(0f, DepthMath.easeOutCubic(-3f), 0f); assertEquals(1f, DepthMath.easeOutCubic(9f), 0f)
    var last = -1f; for (i in 0..100) { val v = DepthMath.easeOutCubic(i / 100f); assertTrue(v >= last); last = v }
  }

  @Test fun layerTableHoldsStartThenEndAtDelayPlusDuration() {
    // 1.3 table: rim 1.10->1.00 0/480, wall 1.16->1.00 30/570, camera 1.45->1.00 100/850, blur 34->0 180/750
    for ((l, s) in listOf(p.rim to 1.10f, p.wall to 1.16f, p.cam to 1.45f, p.blur to 34f)) {
      assertEquals(s, DepthMath.value(l, 0f), 1e-5f); assertEquals(s, DepthMath.value(l, l.delayMs), 1e-5f)
      assertEquals(l.end, DepthMath.value(l, l.delayMs + l.durMs), 1e-5f); assertEquals(l.end, DepthMath.value(l, 1e6f), 0f)
    }
    assertEquals(950f, DepthMath.totalMs(p), 0f)
    assertEquals(1.45f / 1.10f, DepthMath.value(p.cam, 0f) / DepthMath.value(p.rim, 0f), 1e-4f)   // ~1.318 camera:rim at the start
  }

  @Test fun layersNeverGrowAndAreStaggered() {
    for (l in listOf(p.rim, p.wall, p.cam, p.blur)) { var last = Float.MAX_VALUE; for (t in ts) { val v = DepthMath.value(l, t); assertTrue(v <= last + 1e-6f); last = v } }
    // camera zoom starts after the rim and finishes after it (the old bug: both moved together)
    assertTrue(DepthMath.progress(p.cam, 90f) == 0f && DepthMath.progress(p.rim, 90f) > 0f)
    assertTrue(DepthMath.progress(p.rim, 480f) == 1f && DepthMath.progress(p.cam, 480f) < 1f)
    assertTrue(DepthMath.value(p.cam, 300f) / DepthMath.value(p.rim, 300f) > 1.05f)
  }

  @Test fun wallOuterEdgeAlwaysUnderRim() {
    for (rs in listOf(1f, 1.1f, 1.25f)) { val q = p.copy(rimStart = rs); for (t in ts) assertTrue("rs=$rs t=$t", DepthMath.value(q.wall, t) >= DepthMath.value(q.rim, t) - 1e-6f) }
  }

  @Test fun cameraNeverBelowCoverAndFinalIsExactlyCover() {
    val tr = DepthMath.camTravel(0.8f)
    val cover = DepthMath.cameraCover(tr)
    assertTrue(cover > 1f && cover < 1.02f)
    for (t in ts) assertTrue(cover * DepthMath.value(p.cam, t) >= cover)
    assertEquals(cover, cover * DepthMath.value(p.cam, 5000f), 1e-6f)
    assertTrue(0.5f / cover + tr <= 0.5f + 1e-5f)      // sample window half-size + max travel stays inside the picture
    assertEquals(1f, DepthMath.cameraCover(0f), 0f)
  }

  @Test fun anchorZoomKeepsAnchorFixedAndIsIdentityAtOne() {
    for (a in listOf(0.3f, 0.5f, 0.62f)) for (m in listOf(1f, 1.1f, 1.45f)) {
      val cz = DepthMath.anchorCentre(m, a)
      assertEquals(a, cz + (a - 0.5f) / m, 1e-5f)               // output point at the anchor samples the anchor
      assertEquals(0.37f, DepthMath.anchorCentre(1f, a) + (0.37f - 0.5f) / 1f, 1e-5f)
    }
  }

  @Test fun parallaxIsBoundedAndWallStaysAttachedToRim() {
    val cap = 0.02f
    for (s in listOf(-1f, -0.2f, -0.01f, 0f, 0.01f, 0.2f, 1f)) {
      val w = DepthMath.wallShift(s, cap)
      assertTrue(Math.abs(s - w) <= cap + 1e-6f)                // wall never lags the rim by more than the hidden margin
      assertTrue(Math.abs(w) <= Math.abs(s) + 1e-6f)            // and never moves more than the rim
    }
    assertEquals(0.6f * 0.01f, DepthMath.wallShift(0.01f, 1f), 1e-6f)   // small motion: exactly the 0.60 response
    val tr = DepthMath.camTravel(0.8f)
    for (d in listOf(-9f, -0.1f, 0f, 0.1f, 9f)) assertTrue(Math.abs(DepthMath.camShift(d, tr)) < tr + 1e-6f)
    assertEquals(0.2f * 0.001f, DepthMath.camShift(0.001f, tr), 1e-5f)
  }

  @Test fun shadowMathMatchesTheHandoffFormulae() {
    assertEquals(0.5f, DepthMath.contactShadow(0f, 0.5f, 0.045f), 1e-6f)
    assertEquals(0.5f * Math.exp(-1.0).toFloat(), DepthMath.contactShadow(0.045f, 0.5f, 0.045f), 1e-6f)
    assertEquals(0.5f, DepthMath.contactShadow(-0.3f, 0.5f, 0.045f), 1e-6f)    // outside: no growth
    assertEquals(0.4f, DepthMath.vignette(0f, 0.4f, 0.2f), 1e-6f); assertEquals(0f, DepthMath.vignette(0.2f, 0.4f, 0.2f), 1e-6f)
    assertEquals(1f, DepthMath.edgeWeight(0f, 0.1f), 1e-6f); assertEquals(0f, DepthMath.edgeWeight(0.1f, 0.1f), 1e-6f)
    assertEquals(0.5f * 0.6f, DepthMath.transmission(0f, p), 1e-5f)            // (1-0.5)*(1-0.4)
    var last = -1f
    for (i in 0..60) { val t = DepthMath.transmission(i / 100f, p); assertTrue(t in 0f..1f && t >= last - 1e-6f); last = t }
    assertTrue(DepthMath.transmission(0.5f, p) > 0.99f)                         // deep inside: untouched
    assertTrue(DepthMath.transmission(0f, p, DepthMath.revealMul(0f)) > DepthMath.transmission(0f, p))   // wall not yet revealed: lighter
    assertEquals(0.8f, DepthMath.revealMul(0f), 1e-6f); assertEquals(1f, DepthMath.revealMul(1f), 1e-6f)
  }

  @Test fun edgeBlurScalesWithRenderSizeAndFallsOffInside() {
    assertEquals(9f, DepthMath.edgeSigmaPx(0f, p, 1f), 1e-4f); assertEquals(18f, DepthMath.edgeSigmaPx(0f, p, 2f), 1e-4f)
    assertEquals(0f, DepthMath.edgeSigmaPx(0.2f, p, 1f), 1e-6f)
    assertEquals(0f, DepthMath.sigmaToF(0f), 0f); assertEquals(1f, DepthMath.sigmaToF(6.4f), 1e-5f); assertEquals(4f, DepthMath.sigmaToF(1e6f), 0f)
    assertEquals(DepthMath.sigmaToF(6.399f), DepthMath.sigmaToF(6.401f), 1e-3f)   // continuous at the knee
    assertEquals(0.41f, DepthMath.rimBlend(6f, 0.79f), 0.01f)
  }

  @Test fun paramsRoundTripAndClamp() {
    val m = HashMap<String, Float>(); p.copy(camStart = 1.3f).saveTo { k, v -> m[k] = v }
    assertEquals(1.3f, DepthParams.loadFrom { k, d -> m[k] ?: d }.camStart, 0f)
    assertEquals(1.8f, DepthParams.loadFrom { _, _ -> 99f }.camStart, 0f)
    assertEquals(DepthParams().rimStart, DepthParams.loadFrom { _, _ -> Float.NaN }.rimStart, 0f)
  }
}
