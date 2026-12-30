package com.mominc.lbf

import android.os.PowerManager
import org.junit.Assert.*
import org.junit.Test

class CaptureLifecycleTest {
  private val owners = CameraOwners()
  private val opens = mutableListOf<Long>()
  private val teardowns = mutableListOf<() -> Unit>()
  private fun owner() = CaptureLifecycle(owners, { opens += it }, { teardowns += it })

  @Test fun coldLaunchThirtyPausesAndRetainedSurfaceHaveOneOwner() {
    val camera = owner()
    camera.update(true, false, true) // denied
    camera.update(false, true, true) // late grant
    camera.update(true, true, false)
    assertTrue(opens.isEmpty())
    camera.update(true, true, true)
    repeat(30) { cycle ->
      val previous = camera.epoch
      assertEquals(cycle + 1, opens.size)
      camera.update(true, true, true)
      camera.update(false, true, true)
      camera.update(false, true, false)
      assertFalse(camera.accepts(previous))
      camera.update(true, true, true)
      camera.update(true, true, true)
      assertFalse(camera.active)
      assertEquals(cycle + 1, opens.size)
      // A release is an explicit signal. There is no elapsed-time escape hatch.
      val done = teardowns.single()
      teardowns.clear()
      done()
      done()
      assertEquals(cycle + 2, opens.size)
      assertFalse(camera.accepts(previous))
      assertTrue(camera.accepts(camera.epoch))
    }
    assertEquals(opens.size,opens.toSet().size)
  }

  @Test fun rotationSurfaceLossAndWaitingActivityDestroyed() {
    val first = owner()
    first.update(true, true, true)
    first.update(true, true, false, output = true)
    assertTrue(first.active)
    first.update(true, true, false)
    val gone = owner()
    gone.update(true,true,true)
    gone.update(false,true,true)
    val second = owner()
    second.update(true,true,true)
    assertFalse(second.active)
    teardowns.single()()
    assertFalse(gone.active)
    assertTrue(second.active)
    assertEquals(2, opens.size)
    second.update(true,false,true)
    assertFalse(second.active)
  }

  @Test fun arFailureAndLateNetworkPhotoVoiceOrSensorCallbacks() {
    val camera = owner()
    camera.update(true,true,true)
    val old = camera.epoch
    var deliveries = 0
    val callbacks = List(4) { { if (camera.accepts(old)) deliveries++ } }
    camera.restart()
    callbacks.forEach { it() }
    camera.update(false,true,true)
    teardowns.single()()
    callbacks.forEach { it() }
    assertFalse(camera.active)
    camera.update(true,true,true)
    callbacks.forEach { it() }
    assertEquals(0,deliveries)
    assertTrue(camera.active)
    assertEquals(2,opens.size)
  }

  @Test fun fifteenMinutesOfSimulatedHeatNoAutomaticRestart() {
    val camera = owner()
    camera.update(true,true,true)
    var output = true
    var stops = 0
    var warm = 0
    var severe = 0
    repeat(9000) { tick ->
      val state = CaptureHeat(when (tick) {
        in 0..2999 -> PowerManager.THERMAL_STATUS_MODERATE
        in 3000..5999 -> PowerManager.THERMAL_STATUS_SEVERE
        in 6000..7499 -> PowerManager.THERMAL_STATUS_CRITICAL
        else -> PowerManager.THERMAL_STATUS_NONE
      })
      if (state.warm) warm++
      if (state.severe) severe++
      if (state.critical && output) { output = false; stops++ }
      camera.update(true,true,true,output)
    }
    assertEquals(7500,warm)
    assertEquals(4500,severe)
    assertEquals(1,stops)
    assertFalse(output)
    assertEquals(1,opens.size)
  }
}
