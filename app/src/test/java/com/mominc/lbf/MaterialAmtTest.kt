package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

class MaterialAmtTest {
  @Test fun repeatedCompareDoesNotAdvancePoseOrRunTheOriginalMaterial() {
    val gate = MaterialGate()
    assertTrue(gate.tick(true,false,true))
    repeat(50) {
      assertFalse(gate.tick(false,true,false))
      assertTrue(gate.tick(false,true,true))
    }
    assertEquals(1L,gate.poseAccepted)
    assertEquals(51L,gate.executions)
  }

  @Test fun clampKeepsRangeAndDefaultsNaN() {
    assertEquals(0f, MaterialAmt.clamp(-3f), 0f); assertEquals(2f, MaterialAmt.clamp(9f), 0f)
    assertEquals(1.3f, MaterialAmt.clamp(1.3f), 0f); assertEquals(1f, MaterialAmt.clamp(Float.NaN), 0f)
  }
  @Test fun prefKeyIsPerMaterial() { assertEquals("matAmt.clay", MaterialAmt.prefKey("clay")); assertNotEquals(MaterialAmt.prefKey("a"), MaterialAmt.prefKey("b")) }
  @Test fun genericPassOnlyWhenShaderLacksUAmtAndNotDefault() {
    assertFalse(MaterialAmt.needsGenericPass(1f, false))   // bit-identical to today
    assertTrue(MaterialAmt.needsGenericPass(0.5f, false)); assertTrue(MaterialAmt.needsGenericPass(2f, false))
    assertFalse(MaterialAmt.needsGenericPass(0.5f, true))  // shader handles it
  }
}
