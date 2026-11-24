package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PoseMathTest {
  private val id = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
  private fun rad(d: Float) = Math.toRadians(d.toDouble()).toFloat()

  @Test fun sameAimIsZero() {
    val p = PoseMath.relative(id, id)
    assertEquals(0f, p[0], 1e-3f); assertEquals(0f, p[1], 1e-3f); assertEquals(0f, p[2], 1e-2f)
  }

  @Test fun turnLeftAndTiltUp() {
    val c = cos(rad(10f)); val s = sin(rad(10f))
    // +10 deg about device Y swings the lens (-Z) to the left
    val yaw = PoseMath.relative(id, floatArrayOf(c, 0f, s, 0f, 1f, 0f, -s, 0f, c))
    assertEquals(-10f, yaw[0], 1e-2f); assertEquals(0f, yaw[1], 1e-2f); assertEquals(10f, yaw[2], 1e-2f)
    // +10 deg about device X lifts the lens up
    val up = PoseMath.relative(id, floatArrayOf(1f, 0f, 0f, 0f, c, -s, 0f, s, c))
    assertEquals(10f, up[1], 1e-2f); assertEquals(10f, up[2], 1e-2f)
  }
}
