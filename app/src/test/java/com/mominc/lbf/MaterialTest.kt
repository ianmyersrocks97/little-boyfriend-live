package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

class MaterialTest {
  @Test fun shippedFilesPrepareBothPrecisionPathsAndFavoritesNeverExposeTheLab() {
    val root = java.io.File("src/main/assets")
    val reg = MaterialRegistry.parse(java.io.File(root,"shaders/material/materials.json").readText())
    val visible = reg.selectable(false)
    assertEquals(22,visible.size)
    assertEquals(11,reg.materials.count { it.surface != null })
    assertEquals(10,visible.count { it.surface != null })
    assertEquals(listOf("mosaic_tiles"),reg.materials.filter { it.surface != null && it !in visible }.map { it.id })
    val pick = visible.last()
    val saved = setOf(pick.id,"original","unknown","../../outside") + reg.materials.filter { it.status != "ship" }.map { it.id }
    assertEquals(setOf(pick.id),reg.favorites(saved))
    assertEquals(listOf("original",pick.id),reg.choices(saved,false).take(2).map { it.id })
    assertTrue(reg.choices(saved,false).all { it.status == "ship" })
    for (m in visible) {
      if (m.isOriginal) { assertTrue(m.passes.isEmpty()); continue }
      val files = MaterialFiles.read(m) { java.io.File(root,it).readText() }
      assertEquals(m.passes.size,files.fragments.size)
      assertEquals(m.id,m.surface != null,files.surface != null)
      for (pass in files.fragments + listOfNotNull(files.surface)) {
        assertTrue(pass.high.contains("void main"))
        assertFalse(pass.normal.contains("precision highp float;"))
      }
    }
  }

  @Test fun coalescesRapidSelectionsAndNeverPublishesAfterRelease() {
    val first = java.util.concurrent.CountDownLatch(1)
    val resume = java.util.concurrent.CountDownLatch(1)
    val background = java.util.concurrent.Executors.newSingleThreadExecutor()
    val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
    val inbox = MaterialInbox({ path ->
      paths.add(path)
      if (path.endsWith("/0.glsl")) { first.countDown(); check(resume.await(10,java.util.concurrent.TimeUnit.SECONDS)) }
      "void main(){}"
    }, background)
    fun item(i: Int) = Material("$i","$i","ship",listOf(MaterialPass("$i.glsl",1f)),emptyList())
    try {
      assertNull(inbox.request(item(0)))
      assertTrue(first.await(10,java.util.concurrent.TimeUnit.SECONDS))
      repeat(50) { assertNull(inbox.request(item(it+1))) }
      resume.countDown()
      background.submit { }.get(10,java.util.concurrent.TimeUnit.SECONDS)
      val linked = inbox.request(item(50))!!.getOrThrow()
      assertEquals("50",linked.material.id)
      assertEquals(2,paths.count { !it.endsWith("common.glsl") })
      repeat(100) { assertSame(linked,inbox.request(item(50))!!.getOrThrow()) }
    } finally { resume.countDown(); inbox.close() }
    assertNull(inbox.request(item(50)))
  }

  private val json = """{ "schema": 1, "version": "m1", "materials": [
    { "id": "original", "name": "Original", "status": "ship", "passes": [] },
    { "id": "anime_cel", "name": "Anime", "status": "ship", "passes": [ {"frag": "a.glsl", "scale": 0.5}, {"frag": "b.glsl"} ], "textures": ["paper.png", {"file": "x.png"}] },
    { "id": "cand", "name": "Cand", "status": "candidate", "passes": [ {"frag": "c.glsl"} ] },
    { "id": "bad", "name": "Rejected", "status": "rejected", "passes": [ {"frag": "d.glsl"} ] },
    { "id": "anime_cel", "name": "Dup", "status": "ship", "passes": [ {"frag": "z.glsl"} ] },
    { "id": "nopass", "name": "NoPass", "status": "ship", "passes": [] } ] }"""

  @Test fun parsesPassesTexturesAndScale() {
    val m = MaterialRegistry.parse(json).materials.first { it.id == "anime_cel" }
    assertEquals("Anime", m.name)
    assertEquals(listOf(MaterialPass("a.glsl", 0.5f), MaterialPass("b.glsl", 1f)), m.passes)
    assertEquals(listOf("paper.png", "x.png"), m.textures)
  }

  // 0.11.1 regression: 5-pass looks (clay, felt, watercolor) sampled their grain texture as the camera when uTex0 shared uPass3's unit
  @Test fun shippedLibraryTextureUnitsNeverOverlapPassUnits() {
    val lib = MaterialRegistry.parse(java.io.File("src/main/assets/shaders/material/materials.json").readText()).materials
    assertTrue(lib.any { it.passes.size == 5 })
    for (m in lib) {
      assertTrue(m.id, MaterialRenderer.PASS_UNIT0 + m.passes.size - 2 < MaterialRenderer.TEX_UNIT0) // last pass reads uPass0..n-2
      assertTrue(m.id, MaterialRenderer.TEX_UNIT0 + m.textures.size - 1 <= 7)                       // GLES2 guarantees units 0..7
    }
  }

  @Test fun duplicateIdFirstWins() = assertEquals("Anime", MaterialRegistry.parse(json).materials.first { it.id == "anime_cel" }.name)

  @Test fun selectableHidesCandidatesInReleaseAndRejectedAlways() {
    val r = MaterialRegistry.parse(json)
    assertEquals(listOf("original", "anime_cel"), r.selectable(false).map { it.id })
    assertEquals(listOf("original", "anime_cel", "cand"), r.selectable(true).map { it.id })
  }

  @Test fun unknownOrMissingFallsBackToOriginal() {
    val r = MaterialRegistry.parse(json)
    for (id in listOf(null, "", "nope", "bad", "cand", "nopass")) assertEquals(id, "original", r.resolve(id, false).id)
    assertEquals("anime_cel", r.resolve("anime_cel", false).id)
    assertEquals("cand", r.resolve("cand", true).id)
  }

  @Test fun badJsonOrSchemaIsOriginalOnly() {
    for (j in listOf(null, "", "not json", """{"schema":2,"materials":[]}""", """{"schema":1}""")) {
      val r = MaterialRegistry.parse(j)
      assertEquals(listOf("original"), r.selectable(true).map { it.id })
    }
  }

  @Test fun mergeKeepsFirstOnIdClash() {
    val a = MaterialRegistry.parse(json); val b = MaterialRegistry.parse("""{"schema":1,"materials":[{"id":"anime_cel","name":"X","status":"ship","passes":[{"frag":"q"}]},{"id":"t","name":"T","status":"candidate","passes":[{"frag":"t"}]}]}""", "shaders/material_test")
    val m = (a + b).materials
    assertEquals("Anime", m.first { it.id == "anime_cel" }.name)
    assertEquals("shaders/material_test", m.first { it.id == "t" }.dir)
  }

  @Test fun shaderAssemblyOrderIsPrecisionCommonPass() {
    val s = MaterialShaderSource.fragment("float luma(vec3 c){return 0.;}", "void main(){}")
    assertTrue(s.startsWith("precision mediump float;"))
    assertTrue(s.indexOf("float luma") < s.indexOf("void main"))
    assertTrue(MaterialShaderSource.VERT.contains("vUv = aPos*0.5+0.5"))
  }

  /** 8 poses/s for 10 s at 30 output ticks/s with switches mid-stream: executions == poses while active + switch re-renders while active. */
  @Test fun executionsFollowPosesNotOutputTicks() {
    val g = MaterialGate()
    val cad = Cadence().apply { uniqueFps = 8f }
    var active = false; var switchPending = false
    var expected = 0L; var switchOnlyTicks = 0L
    for (n in 0 until 300) {
      val now = 1_000_000_000L + n * 33_333_333L
      if (n == 61) { active = true; switchPending = true; g.onSwitch() }
      if (n == 200) { active = false; switchPending = true; g.onSwitch() }
      val pose = cad.tick(now)
      val sw = switchPending && !pose
      switchPending = false
      if (sw) switchOnlyTicks++
      if ((pose || sw) && active) expected++
      g.tick(pose, sw, active)
    }
    assertEquals(300L, g.presented)
    assertEquals(expected, g.executions)
    assertTrue("~8 poses/s, got ${g.poseAccepted}", g.poseAccepted in 79..81)
    assertTrue("executions (${g.executions}) far below output ticks", g.executions < 100)
    assertEquals(300L - g.poseAccepted - switchOnlyTicks, g.cacheReuse)
  }

  @Test fun originalNeverExecutes() {
    val g = MaterialGate()
    repeat(100) { assertFalse(g.tick(it % 4 == 0, false, false)) }
    assertEquals(0L, g.executions); assertEquals(25L, g.poseAccepted); assertEquals(75L, g.cacheReuse)
  }

  @Test fun switchRerenderIsNotAPose() {
    val g = MaterialGate()
    g.onSwitch()
    assertTrue(g.tick(false, true, true))
    assertEquals(0L, g.poseAccepted); assertEquals(1L, g.executions); assertEquals(0L, g.cacheReuse); assertEquals(1L, g.switches)
  }

  @Test fun highpOverrideDowngradedWhenUnsupported() {
    val pass = "precision highp float;" + '\n' + "void main(){}"
    assertTrue(MaterialShaderSource.fragment("", pass, true).contains("precision highp float;"))
    val lo = MaterialShaderSource.fragment("", pass, false)
    assertFalse(lo.contains("highp")); assertTrue(lo.contains("precision mediump float;" + '\n' + "void main"))
  }
}
