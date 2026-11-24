package com.mominc.lbf

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/** Album name rules (plan v2 §4.3). Pure, unit-tested. */
object AlbumNames {
  const val DEFAULT = "My Album"
  const val MAX = 40
  private val BAD = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

  /** Returns the cleaned name or throws IllegalArgumentException with a user-facing reason. */
  fun validate(raw: String): String {
    val n = raw.trim().replace(Regex("\\s+"), " ")
    require(n.isNotEmpty()) { "Name can't be empty" }
    require(n.length <= MAX) { "Max $MAX characters" }
    require(!BAD.containsMatchIn(n)) { "No / \\ : * ? \" < > | in the name" }
    require(!n.startsWith(".") && !n.contains("..")) { "Name can't start with a dot or contain .." }
    return n
  }
  fun photoDir(name: String) = "Pictures/LittleBoyfriend/$name/"
  fun videoDir(name: String) = "Movies/LittleBoyfriend/$name/"
  /** Videos saved by v0.1/v0.2 live here; they show in the default album and are only moved by an explicit rename. */
  const val LEGACY_VIDEO_DIR = "Movies/LittleBoyfriend/"
}

/**
 * One app album over MediaStore (own media only, no storage permission). UI-agnostic: any button/screen can call it.
 * Photos -> Pictures/LittleBoyfriend/<Album>/, videos -> Movies/LittleBoyfriend/<Album>/.
 * Rename = per-item RELATIVE_PATH update with a journal in prefs (multi-file moves aren't atomic; resume on launch).
 * Publish and rename share a lock, so a save never lands half-way through a rename.
 */
class AlbumRepository(context: Context) {
  private val ctx = context.applicationContext
  private val cr = ctx.contentResolver
  private val prefs = ctx.getSharedPreferences("lbf_album", Context.MODE_PRIVATE)
  private val lock = Any()

  data class Item(val id: Long, val uri: Uri, val video: Boolean, val name: String, val addedS: Long, val path: String, val w: Int = 0, val h: Int = 0, val durMs: Long = 0)

  val albumName: String get() = prefs.getString("name", AlbumNames.DEFAULT)!!
  val renamePending: Boolean get() = prefs.contains("journal")

  private val imgCol: Uri get() = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
  private val vidCol: Uri get() = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

  // ------------------------------------------------------------------ list

  fun list(): List<Item> = synchronized(lock) {
    val name = albumName
    val out = ArrayList<Item>()
    query(imgCol, false, listOf(AlbumNames.photoDir(name)), out)
    // Legacy root videos belong to the default album until a rename moves them.
    val vdirs = listOf(AlbumNames.videoDir(name)) + if (name == AlbumNames.DEFAULT || prefs.getBoolean("legacyClaimed", false)) listOf(AlbumNames.LEGACY_VIDEO_DIR) else emptyList()
    query(vidCol, true, vdirs, out)
    out.sortedByDescending { it.addedS }
  }

  private fun query(col: Uri, video: Boolean, dirs: List<String>, out: MutableList<Item>) {
    val sel = dirs.joinToString(" OR ") { "${MediaStore.MediaColumns.RELATIVE_PATH} = ?" }
    val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH,
      MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT) + if (video) arrayOf(MediaStore.MediaColumns.DURATION) else emptyArray()
    cr.query(col, cols, sel, dirs.toTypedArray(), null)?.use { c ->
      while (c.moveToNext()) {
        val id = c.getLong(0)
        out += Item(id, ContentUris.withAppendedId(col, id), video, c.getString(1) ?: "?", c.getLong(2), c.getString(3) ?: "",
          c.getInt(4), c.getInt(5), if (video) c.getLong(6) else 0L)
      }
    }
  }

  // ------------------------------------------------------------------ publish (IS_PENDING pattern)

  fun publishPhoto(jpeg: ByteArray, displayName: String, description: String? = null): Uri =
    publish(imgCol, displayName, "image/jpeg", AlbumNames::photoDir, description) { it.write(jpeg) }

  fun publishVideo(file: File, displayName: String = file.name): Uri =
    publish(vidCol, displayName, "video/mp4", AlbumNames::videoDir, null) { out -> file.inputStream().use { it.copyTo(out) } }

  private fun publish(col: Uri, displayName: String, mime: String, dir: (String) -> String, desc: String?, write: (OutputStream) -> Unit): Uri =
    synchronized(lock) {
      val cv = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, dir(albumName))
        put(MediaStore.MediaColumns.IS_PENDING, 1)
        if (desc != null && col == imgCol) put(MediaStore.Images.Media.DESCRIPTION, desc)
      }
      val uri = cr.insert(col, cv) ?: error("MediaStore refused")
      try {
        cr.openOutputStream(uri)!!.use(write)
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        uri
      } catch (e: Exception) {
        runCatching { cr.delete(uri, null, null) } // never leave a pending/broken row
        throw e
      }
    }

  // ------------------------------------------------------------------ delete

  /** True = deleted. Throws [RecoverableSecurityException]/SecurityException when the item isn't ours (caller may ask the user). */
  fun delete(item: Item): Boolean = cr.delete(item.uri, null, null) > 0

  // ------------------------------------------------------------------ rename (journaled)

  /**
   * Blocking: call off the UI thread, and not while recording/exporting (caller checks). Returns the new name.
   * Throws IllegalArgumentException (bad name) or IllegalStateException (a rename is already unfinished / item failed; resumable).
   */
  fun rename(raw: String): String = synchronized(lock) {
    val to = AlbumNames.validate(raw)
    check(!renamePending) { "A rename is unfinished; it will resume" }
    val from = albumName
    if (to == from) return to
    val pending = JSONArray()
    list().forEach { pending.put(JSONArray().put(if (it.video) "v" else "i").put(it.id)) }
    // Journal first: if we die mid-way, resumeRename() finishes the job.
    prefs.edit().putString("journal", JSONObject().put("from", from).put("to", to).put("pending", pending).toString()).apply()
    runResume()
    to
  }

  /** Call once at launch (off the UI thread). Finishes an interrupted rename. */
  fun resumeRename() = synchronized(lock) { if (renamePending) runResume() }

  private fun runResume() {
    val j = JSONObject(prefs.getString("journal", null) ?: return)
    val to = j.getString("to")
    val pending = j.getJSONArray("pending")
    var failed = 0
    val left = JSONArray()
    for (k in 0 until pending.length()) {
      val e = pending.getJSONArray(k)
      val video = e.getString(0) == "v"; val id = e.getLong(1)
      if (!moveOne(video, id, to)) { failed++; left.put(e) }
      // persist progress after each item so a crash never redoes or loses work
      j.put("pending", JSONArray().apply { for (m in k + 1 until pending.length()) put(pending.getJSONArray(m)); for (m in 0 until left.length()) put(left.getJSONArray(m)) })
      prefs.edit().putString("journal", j.toString()).apply()
    }
    if (failed == 0) {
      // coordinated switch point: only now do new saves target the new folder
      prefs.edit().putString("name", to).putBoolean("legacyClaimed", true).remove("journal").apply()
    } else {
      j.put("pending", left); prefs.edit().putString("journal", j.toString()).apply()
      error("$failed item(s) couldn't be moved; will retry")
    }
  }

  /** Move one item to the target album folder, verifying the new path. Item already gone = done. */
  private fun moveOne(video: Boolean, id: Long, to: String): Boolean {
    val col = if (video) vidCol else imgCol
    val uri = ContentUris.withAppendedId(col, id)
    val want = if (video) AlbumNames.videoDir(to) else AlbumNames.photoDir(to)
    val have = cr.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst()) c.getString(0) to c.getString(1) else null
    } ?: return true
    if (have.first == want) return true
    fun attempt(name: String?): Boolean = try {
      val cv = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, want); if (name != null) put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
      cr.update(uri, cv, null, null) > 0 && cr.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { it.moveToFirst() && it.getString(0) == want } == true
    } catch (e: Exception) { false }
    if (attempt(null)) return true
    // Name collision in the destination: never replace, just give this file a unique name.
    val base = have.second.substringBeforeLast('.'); val ext = have.second.substringAfterLast('.', "")
    return attempt("${base}_$id${if (ext.isEmpty()) "" else ".$ext"}")
  }
}
