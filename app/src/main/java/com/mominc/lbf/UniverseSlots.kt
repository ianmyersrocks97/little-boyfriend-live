package com.mominc.lbf

/**
 * Memory Universe slots: MediaStore _ID -> stable slot number (1-based). Pure, no Android.
 * New ids get next++ in (DATE_ADDED, id) order; a deleted id keeps its slot reserved forever, so nothing ever reflows.
 * _ID survives a rename, so slots do too. Only slot numbers ever reach the web page.
 */
class UniverseSlots(serialized: String? = null) {
  private val byId = HashMap<Long, Int>()
  var next = 1; private set
  val maxSlot get() = next - 1

  init {
    serialized?.split(';')?.takeIf { it.size == 2 }?.let { (n, body) ->
      next = n.toIntOrNull() ?: 1
      for (p in body.split(',')) {
        val (id, slot) = p.split(':').takeIf { it.size == 2 } ?: continue
        val s = slot.toIntOrNull() ?: continue
        id.toLongOrNull()?.let { byId[it] = s; if (s >= next) next = s + 1 }
      }
    }
  }

  fun slotOf(id: Long): Int? = byId[id]

  /** items = (id, dateAddedSeconds) of everything currently in the album. Returns true if new slots were handed out. */
  fun assign(items: List<Pair<Long, Long>>): Boolean {
    val fresh = items.filter { it.first !in byId }.sortedWith(compareBy({ it.second }, { it.first }))
    for (f in fresh) byId[f.first] = next++
    return fresh.isNotEmpty()
  }

  fun serialize(): String = "$next;" + byId.entries.sortedBy { it.value }.joinToString(",") { "${it.key}:${it.value}" }
}

/** /catalog.json builder. Opaque slots only: no uri, filename or path keys exist. */
object UniverseCatalog {
  data class Entry(val slot: Int, val video: Boolean, val w: Int, val h: Int, val durMs: Long, val t: Long)

  fun json(album: String, maxSlot: Int, items: List<Entry>): String {
    val sb = StringBuilder("{\"album\":\"").append(esc(album)).append("\",\"maxSlot\":").append(maxSlot).append(",\"items\":[")
    items.sortedBy { it.slot }.forEachIndexed { i, e ->
      if (i > 0) sb.append(',')
      sb.append("{\"slot\":").append(e.slot).append(",\"type\":\"").append(if (e.video) "video" else "photo")
        .append("\",\"w\":").append(e.w).append(",\"h\":").append(e.h).append(",\"durMs\":").append(e.durMs).append(",\"t\":").append(e.t).append('}')
    }
    return sb.append("]}").toString()
  }

  private fun esc(s: String) = buildString {
    for (c in s) when (c) {
      '"' -> append("\\\"")
      '\\' -> append("\\\\")
      else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
    }
  }
}
