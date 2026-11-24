package com.mominc.lbf

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Simple in-activity album overlay (plan v2 §4.2): editable album name, thumbnail grid, photo viewer,
 * video playback, share, delete. Add it to any FrameLayout; call [show]/[hide]. Camera session is untouched.
 * [canRename] lets the host refuse a rename while recording/exporting.
 */
class GalleryOverlay(
  private val act: Activity,
  private val repo: AlbumRepository,
  private val canRename: () -> Boolean,
) : FrameLayout(act) {
  private val main = Handler(Looper.getMainLooper())
  private val io = Executors.newSingleThreadExecutor()
  private val thumbIo = Executors.newFixedThreadPool(2)
  private val cache = LruCache<Long, Bitmap>(48)
  private var items: List<AlbumRepository.Item> = emptyList()
  private val name = EditText(act)
  private val count = TextView(act)
  private val grid = GridView(act)
  private val viewer = FrameLayout(act)
  private var all: List<AlbumRepository.Item> = emptyList()
  private var sortAsc = false
  private lateinit var sortBtn: Button
  private fun applySort() {
    sortBtn.text = if (sortAsc) "Sort: Oldest first" else "Sort: Newest first"
    sortBtn.contentDescription = "Sort order, ${if (sortAsc) "oldest" else "newest"} first, tap to reverse"
    items = if (sortAsc) all.sortedBy { it.addedS } else all.sortedByDescending { it.addedS }
    adapter.notifyDataSetChanged()
  }
  private var viewing: AlbumRepository.Item? = null
  private var pendingDelete: AlbumRepository.Item? = null
  /** True while the viewer is shown for one item without the grid (Memory Universe). */
  private var single = false
  /** Single-item viewer closed; deleted = the item was removed. */
  var onSingleClosed: ((deleted: Boolean) -> Unit)? = null

  private val adapter = object : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(i: Int) = items[i]
    override fun getItemId(i: Int) = items[i].id
    override fun getView(i: Int, v: View?, p: ViewGroup): View {
      val cell = (v as? FrameLayout) ?: FrameLayout(act).apply {
        addView(ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF222222.toInt()) }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(TextView(act).apply { text = "▶"; setTextColor(Color.WHITE); textSize = 22f; visibility = View.GONE }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
      }
      val it = items[i]
      val img = cell.getChildAt(0) as ImageView
      cell.getChildAt(1).visibility = if (it.video) View.VISIBLE else View.GONE
      val side = maxOf(grid.width / 3 - 2, 1)
      cell.layoutParams = AbsListView.LayoutParams(side, side)
      img.tag = it.id
      val hit = cache.get(it.id)
      if (hit != null) img.setImageBitmap(hit) else {
        img.setImageBitmap(null)
        thumbIo.execute {
          val b = runCatching { act.contentResolver.loadThumbnail(it.uri, Size(256, 256), null) }.getOrNull() ?: return@execute
          cache.put(it.id, b)
          main.post { if (img.tag == it.id) img.setImageBitmap(b) }
        }
      }
      return cell
    }
  }

  init {
    setBackgroundColor(0xF2000000.toInt())
    isClickable = true
    val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    SafeInsets.pad(this)
    // Row 1: Close | album name + count (ellipsize) | Rename.  Row 2: sort.  (This grid gallery has no Home; Rename takes that slot.)
    val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(4)) }
    name.apply {
      setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Color.WHITE); textSize = 20f; hint = "Album name"; setHintTextColor(Color.GRAY)
      imeOptions = EditorInfo.IME_ACTION_DONE
      setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { rename(); true } else false }
    }
    head.addView(btn("✕") { hide() }.apply { contentDescription = "Close gallery" })
    count.apply { setTextColor(Color.LTGRAY); textSize = 12f; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }
    head.addView(LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(count) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(dp(8), 0, dp(8), 0) })
    head.addView(btn("Rename") { rename() })
    col.addView(head)
    val sortRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(dp(8), 0, dp(8), dp(4)) }
    sortBtn = btn("") { sortAsc = !sortAsc; applySort() }
    sortRow.addView(sortBtn)
    col.addView(sortRow)
    grid.apply {
      numColumns = 3; horizontalSpacing = 2; verticalSpacing = 2; adapter = this@GalleryOverlay.adapter
      setOnItemClickListener { _, _, i, _ -> open(items[i]) }
    }
    col.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    viewer.apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }
    addView(viewer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    visibility = View.GONE
  }

  /** Host hook (e.g. register/unregister a back callback). */
  var onVisibility: ((Boolean) -> Unit)? = null
  fun show() { visibility = View.VISIBLE; bringToFront(); reload(); onVisibility?.invoke(true) }
  /** Show the photo/video viewer for one item, without the grid or an album reload. */
  fun showSingle(item: AlbumRepository.Item) { single = true; visibility = View.VISIBLE; bringToFront(); open(item); onVisibility?.invoke(true) }
  fun hide() { closeViewer(); visibility = View.GONE; onVisibility?.invoke(false) }
  val isOpen get() = visibility == View.VISIBLE
  /** Host back handling: true = consumed. */
  fun onBack(): Boolean = when {
    !isOpen -> false
    viewer.visibility == View.VISIBLE -> { closeViewer(); true }
    else -> { hide(); true }
  }

  fun reload() {
    name.setText(repo.albumName)
    io.execute {
      val l = runCatching { repo.list() }.getOrDefault(emptyList())
      main.post {
        all = l; applySort()
        count.text = "${l.count { !it.video }} photos · ${l.count { it.video }} videos" + if (repo.renamePending) " · rename unfinished (will resume)" else ""
      }
    }
  }

  private fun rename() {
    if (!canRename()) return toast("Can't rename while recording, streaming or exporting")
    val want = name.text.toString()
    io.execute {
      val msg = try { "Album: " + repo.rename(want) } catch (e: IllegalArgumentException) { e.message ?: "Invalid name" }
      catch (e: Exception) { "Rename incomplete: ${e.message}" }
      main.post { toast(msg); reload() }
    }
  }

  private fun open(it: AlbumRepository.Item) {
    viewing = it
    viewer.removeAllViews()
    if (it.video) {
      val vv = VideoView(act)
      val mc = MediaController(act).apply { setAnchorView(vv) }
      vv.setMediaController(mc); vv.setVideoURI(it.uri); vv.setOnPreparedListener { vv.start() }
      viewer.addView(vv, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    } else {
      val iv = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
      viewer.addView(iv, LayoutParams(MATCH_PARENT, MATCH_PARENT))
      io.execute {
        val b = runCatching {
          ImageDecoder.decodeBitmap(ImageDecoder.createSource(act.contentResolver, it.uri)) { d, info, _ ->
            val s = maxOf(info.size.width, info.size.height) / 2048
            if (s > 1) d.setTargetSampleSize(s)
          }
        }.getOrNull()
        main.post { if (viewing == it) iv.setImageBitmap(b) }
      }
    }
    val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0x99000000.toInt()) }
    bar.addView(btn("← Back") { closeViewer() })
    bar.addView(btn("Share") { share(it) })
    bar.addView(btn("Delete") { confirmDelete(it) })
    viewer.addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    viewer.visibility = View.VISIBLE
  }

  private fun closeViewer(deleted: Boolean = false) {
    (viewer.getChildAt(0) as? VideoView)?.stopPlayback()
    viewer.removeAllViews(); viewer.visibility = View.GONE; viewing = null
    if (single) { single = false; visibility = View.GONE; onVisibility?.invoke(false); onSingleClosed?.invoke(deleted) }
  }

  private fun afterDelete() { val wasSingle = single; closeViewer(true); if (!wasSingle) reload() }

  private fun share(it: AlbumRepository.Item) {
    val send = Intent(Intent.ACTION_SEND).apply {
      type = if (it.video) "video/mp4" else "image/jpeg"
      putExtra(Intent.EXTRA_STREAM, it.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    act.startActivity(Intent.createChooser(send, "Share"))
  }

  private fun confirmDelete(it: AlbumRepository.Item) {
    AlertDialog.Builder(act).setTitle("Delete ${it.name}?").setNegativeButton("Cancel", null)
      .setPositiveButton("Delete") { _, _ -> doDelete(it) }.show()
  }

  private fun doDelete(it: AlbumRepository.Item) {
    io.execute {
      try {
        val ok = repo.delete(it)
        main.post { if (ok) afterDelete() else toast("Couldn't delete") }
      } catch (e: SecurityException) {
        // Not ours any more (e.g. after reinstall): let the system ask the user.
        main.post {
          try {
            if (e is RecoverableSecurityException) {
              pendingDelete = it
              act.startIntentSenderForResult(e.userAction.actionIntent.intentSender, REQ_DELETE, null, 0, 0, 0)
            } else if (Build.VERSION.SDK_INT >= 30) {
              pendingDelete = it
              act.startIntentSenderForResult(MediaStore.createDeleteRequest(act.contentResolver, listOf(it.uri)).intentSender, REQ_DELETE, null, 0, 0, 0)
            } else toast("Not allowed to delete this item")
          } catch (x: Exception) { toast("Couldn't delete") }
        }
      }
    }
  }

  /** Host forwards Activity.onActivityResult here. */
  fun onActivityResult(requestCode: Int, resultCode: Int) {
    if (requestCode != REQ_DELETE) return
    val it = pendingDelete ?: return; pendingDelete = null
    if (resultCode == Activity.RESULT_OK) {
      // API 29 recoverable action grants write access (delete must be re-issued); on 30+ the request already deleted it.
      io.execute { runCatching { repo.delete(it) }; main.post { afterDelete() } }
    }
  }

  private fun btn(t: String, click: () -> Unit) = Button(act).apply { text = t; isAllCaps = false; minHeight = dp(48); minimumHeight = dp(48); setOnClickListener { click() } }
  private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
  private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_SHORT).show()

  companion object { const val REQ_DELETE = 4107 }
}
