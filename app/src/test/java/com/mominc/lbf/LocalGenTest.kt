package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

class LocalGenMathTest {
  private val w = 72; private val h = 128; private val scale = 0.6f

  @Test fun maskKeepsExactlyTheAperture() {
    val hole = LocalGenMath.holePx(w, h, scale)
    val m = LocalGenMath.buildMask(w, h, hole)
    var keep = 0
    for (y in 0 until h) for (x in 0 until w) {
      val k = m[y * w + x] == 0xFF.toByte()
      assertEquals("($x,$y)", hole.contains(x, y), k)
      if (k) keep++
    }
    assertEquals(hole.w * hole.h, keep)
    // rounded outward from the float geometry the shader uses
    val cy = SceneGeometry.centerY(scale)
    assertTrue(hole.t <= (h * (cy - scale / 2)).toInt() && hole.b >= (h * (cy + scale / 2)).toInt())
    assertTrue(hole.l <= (w * 0.2f).toInt() + 1 && hole.r >= (w * 0.8f).toInt())
  }

  @Test fun canvasHasReferenceInsideAndNeutralOutside() {
    val hole = LocalGenMath.holePx(w, h, scale)
    val ref = IntArray(hole.w * hole.h) { 0xFF000000.toInt() or it }
    val c = LocalGenMath.buildCanvas(w, h, hole, ref)
    assertEquals(ref[0], c[hole.t * w + hole.l])
    assertEquals(ref.last(), c[(hole.b - 1) * w + hole.r - 1])
    assertEquals(LocalGenMath.GREY, c[0]); assertEquals(LocalGenMath.GREY, c[w * h - 1])
  }

  @Test fun apertureNeverComesFromTheModel() {
    val hole = LocalGenMath.holePx(w, h, scale)
    val rnd = Random(7)
    val model = IntArray(w * h) { rnd.nextInt() }                    // adversarial "model output", arbitrary alpha too
    val plate = model.copyOf(); LocalGenMath.punchHole(plate, w, hole)
    val live = IntArray(w * h) { 0xFF000000.toInt() or rnd.nextInt(0xFFFFFF) }
    val composed = LocalGenMath.overLive(plate, live)
    for (y in 0 until h) for (x in 0 until w) {
      val i = y * w + x
      if (hole.contains(x, y)) { assertEquals(0, plate[i]); assertEquals("live pixel kept at ($x,$y)", live[i], composed[i]) }
      else assertEquals(0xFF, plate[i] ushr 24)
    }
  }

  @Test fun restoreKnownPutsReferenceBackExactly() {
    val hole = LocalGenMath.holePx(w, h, scale)
    val ref = IntArray(hole.w * hole.h) { 0xFF112233.toInt() + it }
    val canvas = LocalGenMath.buildCanvas(w, h, hole, ref)
    val mask = LocalGenMath.buildMask(w, h, hole)
    val drifted = IntArray(w * h) { 0xFF445566.toInt() }              // model "re-encoded" everything
    LocalGenMath.restoreKnown(drifted, canvas, mask)
    for (y in hole.t until hole.b) for (x in hole.l until hole.r) assertEquals(canvas[y * w + x], drifted[y * w + x])
    assertEquals(0xFF445566.toInt(), drifted[0])
  }

  @Test fun nchwRoundTrip() {
    val px = IntArray(12) { 0xFF000000.toInt() or ((it * 20) shl 16) or ((it * 10) shl 8) or it }
    assertArrayEquals(px, LocalGenMath.fromNchw(LocalGenMath.toNchw(px, 4, 3), 4, 3))
  }

  @Test fun resizeAndBlurKeepSizeAndFlatColour() {
    val flat = IntArray(8 * 8) { 0xFF336699.toInt() }
    val r = LocalGenMath.resize(flat, 8, 8, 20, 30)
    assertEquals(600, r.size); assertTrue(r.all { it == 0xFF336699.toInt() })
    assertTrue(LocalGenMath.blur(r, 20, 30, 3).all { it == 0xFF336699.toInt() })
  }

  @Test fun fullSizeHoleCoversSceneGeometry() {
    val hole = LocalGenMath.holePx(ProceduralSceneSource.W, ProceduralSceneSource.H, 0.6f)
    assertTrue(hole.w >= (ProceduralSceneSource.W * 0.6f).toInt() && hole.h >= (ProceduralSceneSource.H * 0.6f).toInt())
  }
}

class ModelDownloaderTest {
  @get:Rule val tmp = TemporaryFolder()
  private val data = Random(3).nextBytes(200_000)
  private val spec = ModelSpec("t", "test", "http://x/t.onnx", ModelDownloader.sha256(data), data.size.toLong(), false)

  /** Serves [data]; honours Range when [ranges]; once, dies after [dieAt] bytes of the body. */
  private class Fake(val data: ByteArray, val ranges: Boolean = true, var dieAt: Int = -1) : Transport {
    val froms = ArrayList<Long>()
    override fun open(url: String, from: Long): HttpResponse {
      froms += from
      val start = if (ranges) from.toInt() else 0
      val bytes = data.copyOfRange(start, data.size)
      val flaky = dieAt >= 0
      val limit = if (flaky) minOf(dieAt, bytes.size) else bytes.size
      dieAt = -1
      val code = if (ranges && from > 0) 206 else 200
      val inner = ByteArrayInputStream(bytes, 0, limit)
      val s = object : InputStream() {
        override fun read() = inner.read()
        override fun read(b: ByteArray, o: Int, l: Int): Int { val n = inner.read(b, o, l); if (n < 0 && flaky) throw IOException("reset"); return n }
      }
      return HttpResponse(code, s)
    }
  }

  @Test fun freshDownloadVerifiesAndInstalls() {
    val d = ModelDownloader(tmp.newFolder(), Fake(data))
    assertEquals(DownloadResult.Done, d.download(spec))
    assertTrue(d.isInstalled(spec)); assertTrue(d.verify(spec))
    assertFalse(File(d.file(spec).path + ".part").exists())
    assertArrayEquals(data, d.file(spec).readBytes())
  }

  @Test fun resumesFromPartialWithRange() {
    val f = Fake(data, dieAt = 70_000)
    val d = ModelDownloader(tmp.newFolder(), f)
    val r1 = d.download(spec)
    assertTrue(r1 is DownloadResult.Failed && r1.retryable)
    assertEquals(70_000L, d.partialBytes(spec)); assertFalse(d.isInstalled(spec))
    assertEquals(DownloadResult.Done, d.download(spec))
    assertEquals(listOf(0L, 70_000L), f.froms)                         // second request resumed at the byte offset
    assertArrayEquals(data, d.file(spec).readBytes())
  }

  @Test fun serverIgnoringRangeRestartsCleanly() {
    val dir = tmp.newFolder(); File(dir, spec.fileName + ".part").writeBytes(data.copyOf(50_000))
    val d = ModelDownloader(dir, Fake(data, ranges = false))
    assertEquals(DownloadResult.Done, d.download(spec))
    assertArrayEquals(data, d.file(spec).readBytes())
  }

  @Test fun corruptDownloadIsRejectedAndDiscarded() {
    val bad = data.copyOf().also { it[1234] = (it[1234] + 1).toByte() }
    val d = ModelDownloader(tmp.newFolder(), Fake(bad))
    val r = d.download(spec)
    assertTrue(r is DownloadResult.Failed && "checksum" in r.reason)
    assertFalse(d.isInstalled(spec)); assertEquals(0L, d.partialBytes(spec))
  }

  @Test fun cancelKeepsPartForResume() {
    val d = ModelDownloader(tmp.newFolder(), Fake(data))
    val r = d.download(spec) { done, _ -> if (done > 10_000) d.cancel() }
    assertEquals(DownloadResult.Cancelled, r)
    assertTrue(d.partialBytes(spec) in 1 until data.size.toLong())
  }

  @Test fun unpinnedSpecRefuses() {
    val d = ModelDownloader(tmp.newFolder(), Fake(data))
    assertTrue(d.download(Models.LARGE) is DownloadResult.Failed)
  }

  @Test fun alreadyInstalledSkipsNetwork() {
    val f = Fake(data); val d = ModelDownloader(tmp.newFolder(), f)
    d.download(spec); f.froms.clear()
    assertEquals(DownloadResult.Done, d.download(spec)); assertTrue(f.froms.isEmpty())
  }

  @Test fun pinnedSmallSpecIsSane() {
    assertEquals(64, Models.SMALL.sha256.length); assertTrue(Models.SMALL.url!!.contains("406830d0fa60666da0071c342ad2fbc8f30c5c64"))
  }
}
