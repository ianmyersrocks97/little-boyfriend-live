package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

// The preview is a crop/letterbox of the final portrait picture. The chart is
// asymmetric so that a double rotation or a single reflection fails the assertions.
class FrameMappingTest {
  private val points = listOf(.18f to .29f, .72f to .33f, .21f to .71f, .78f to .66f, .5f to .5f)

  @Test fun actualCompositionConstantsAgreeWithIndependentShaderReference() {
    val bound = FloatArray(2)
    val image = FloatArray(2)
    for (w in listOf(540,720,1080)) {
      val h = w * 16 / 9
      val aspect = w.toDouble()/h
      for ((zoom,cx,cy) in listOf(Triple(1f,.5f,.5f), Triple(1.24f,.505f,.495f), Triple(1.83f,.57f,.468f))) {
        val warp = FrameMapping(w,h,cx,cy,zoom,.1f)
        for ((x,y) in points) {
          val f = 1.0 + .1*((x-.5).pow(2)*aspect*aspect + (y-.5).pow(2) - .25*aspect*aspect-.25)
          val u = cx + (x-.5)*f/zoom
          val v = cy + (y-.5)*f/zoom
          assertTrue(warp.toLive(x,y,image))
          assertEquals(u,image[0].toDouble(),1e-6)
          assertEquals(v,image[1].toDouble(),1e-6)
          assertTrue(warp.toOutput(u.toFloat(),v.toFloat(),bound))
          assertTrue(hypot((x-bound[0])*w,(y-bound[1])*h) <= 2)
        }
      }
    }
  }

  @Test fun cornerIdentitiesSurviveFitCropAndAUniformMirrorAtAllRotations() {
    val p = FloatArray(2)
    val frame = FrameMapping(720,1280)
    for (turn in 0..3) for (mirror in listOf(false,true)) {
      val src = FrameMapping.Sensor(1280,960,turn*90,mirror)
      assertTrue(src.intoFrame(.5f,.5f,frame,p))
      assertEquals(.5f,p[0],.00001f)
      assertEquals(.5f,p[1],.00001f)
      val quadrants = mutableSetOf<Int>()
      for ((dx,dy) in points.take(4)) {
        assertTrue(src.intoFrame(.5f+(dx-.5f)*.4f,.5f+(dy-.5f)*.4f,frame,p))
        val quadrant=(if (p[0]>.5f) 1 else 0)+(if (p[1]>.5f) 2 else 0)
        if (quadrants.isEmpty()) assertEquals(listOf(0,1,3,2)[turn] xor if (mirror) 1 else 0,quadrant)
        quadrants += quadrant
      }
      assertEquals(4,quadrants.size)
    }
    for (fill in listOf(false,true)) for (size in listOf(390 to 844,640 to 480,540 to 960,720 to 1280,1080 to 1920)) {
      val vp = frame.window(size.first,size.second,fill)
      for ((u,v) in points) {
        assertTrue(vp.toOutput(vp.left+u*vp.width,vp.top+v*vp.height,p))
        assertEquals(u,p[0],.00001f)
        assertEquals(v,p[1],.00001f)
      }
    }
    assertFalse(frame.window(390,844).toOutput(195f,5f,p))
    assertFalse(frame.window(640,480).toOutput(2f,240f,p))
  }

  @Test fun guideAndFeatherTrackHeldBandAcrossTheReveal() {
    val p = FloatArray(2)
    val image = FloatArray(2)
    var checks=0
    for (width in listOf(540,720,1080)) {
      val height=width*16/9
      for (scale in listOf(.60f,.78f,1f,1.24f,1.83f)) {
        val warp = if (scale < 1f) FrameMapping.surround(width,height,scale,.46f,.10f)
          else FrameMapping(width,height,.52f,.475f,scale,.10f)
        for (deg in listOf(-90.0,-15.0,0.0,2.7,89.9)) {
          val angle=Math.toRadians(deg).toFloat()
          for (offset in listOf(-.335f,-.135f,.135f,.335f)) {
            for (step in -96..96) {
              val along=step/96f
              val u=.5f+(along*cos(angle)-offset*sin(angle))/warp.aspect
              val v=.54f+along*sin(angle)+offset*cos(angle)
              if (!warp.toOutput(u,v,p)) continue
              assertTrue(warp.toLive(p[0],p[1],image))
              val d=(image[1]-.54f)*cos(angle)-(image[0]-.5f)*warp.aspect*sin(angle)
              assertTrue(abs(d-offset)*height <= .01f*width)
              checks++
            }
          }
        }
      }
    }
    assertTrue(checks>10000)
  }

  @Test fun blockedAndUnstableInverseRegionsNeverTakeFocus() {
    val p=FloatArray(2)
    val photo = FrameMapping(720,1280,.5f,.5f,1.24f,.1f) { u,v -> u in .12f.. .85f && v in .1f.. .75f }
    assertFalse(photo.toLive(.2f,.9f,p))
    assertFalse(photo.toOutput(.2f,.9f,p))
    assertNotNull(photo.focusAt(.5f,.3f,.2f,p))
    assertNull(photo.focusAt(.5f,.3f,(PI/2).toFloat(),p))
    assertFalse(FrameMapping.surround(720,1280,.6f,.46f,.1f).toLive(.03f,.55f,p))
    for (bad in listOf(photo.copy(zoom=0f),photo.copy(width=0),photo.copy(centerX=Float.NaN),photo.copy(radial=5f))) {
      assertFalse(bad.toOutput(.45f,.55f,p))
      assertFalse(bad.toLive(.5f,.5f,p))
    }
  }
}
