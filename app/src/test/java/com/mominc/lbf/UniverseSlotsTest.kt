package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniverseSlotsTest {
  @Test fun newIdsGetSlotsOldestFirst() {
    val s = UniverseSlots()
    assertTrue(s.assign(listOf(30L to 300L, 10L to 100L, 20L to 200L)))
    assertEquals(1, s.slotOf(10)); assertEquals(2, s.slotOf(20)); assertEquals(3, s.slotOf(30))
    assertEquals(3, s.maxSlot)
  }

  @Test fun deletionKeepsOthersAndReservesSlot() {
    val s = UniverseSlots()
    s.assign(listOf(1L to 1L, 2L to 2L, 3L to 3L))
    assertFalse(s.assign(listOf(1L to 1L, 3L to 3L))) // id 2 deleted
    assertEquals(1, s.slotOf(1)); assertEquals(3, s.slotOf(3))
    s.assign(listOf(1L to 1L, 3L to 3L, 9L to 9L))    // new photo never reuses slot 2
    assertEquals(4, s.slotOf(9))
    assertEquals(2, s.slotOf(2))                       // still reserved
  }

  @Test fun deletingNewestStillReservesIt() {
    val s = UniverseSlots(); s.assign(listOf(1L to 1L, 2L to 2L))
    s.assign(listOf(1L to 1L)); s.assign(listOf(1L to 1L, 5L to 5L))
    assertEquals(3, s.slotOf(5))
  }

  @Test fun renameStable() {
    // a rename moves RELATIVE_PATH only: same _ID, same list -> identical slots
    val s = UniverseSlots(); val items = listOf(7L to 70L, 8L to 80L)
    s.assign(items); val before = listOf(s.slotOf(7), s.slotOf(8))
    s.assign(items.reversed())
    assertEquals(before, listOf(s.slotOf(7), s.slotOf(8)))
  }

  @Test fun deterministicAndPersistent() {
    val items = listOf(5L to 50L, 6L to 50L, 4L to 49L) // tie on time -> id order
    val a = UniverseSlots().also { it.assign(items) }; val b = UniverseSlots().also { it.assign(items.reversed()) }
    assertEquals(a.serialize(), b.serialize())
    assertEquals(1, a.slotOf(4)); assertEquals(2, a.slotOf(5)); assertEquals(3, a.slotOf(6))
    val c = UniverseSlots(a.serialize())
    assertEquals(a.serialize(), c.serialize()); assertEquals(3, c.maxSlot)
    c.assign(items + (9L to 99L)); assertEquals(4, c.slotOf(9))
    assertNull(UniverseSlots("garbage").slotOf(1))
  }

  @Test fun catalogJsonHasOnlyOpaqueKeys() {
    val j = UniverseCatalog.json("My \"Album\"\\", 4, listOf(
      UniverseCatalog.Entry(3, true, 1080, 1920, 12_000, 1700000000), UniverseCatalog.Entry(1, false, 1080, 1440, 0, 1690000000)))
    assertEquals("{\"album\":\"My \\\"Album\\\"\\\\\",\"maxSlot\":4,\"items\":[" +
      "{\"slot\":1,\"type\":\"photo\",\"w\":1080,\"h\":1440,\"durMs\":0,\"t\":1690000000}," +
      "{\"slot\":3,\"type\":\"video\",\"w\":1080,\"h\":1920,\"durMs\":12000,\"t\":1700000000}]}", j)
    for (bad in listOf("uri", "name", "path", "content:", "file", "display")) assertFalse(bad, j.lowercase().contains(bad))
  }
}
