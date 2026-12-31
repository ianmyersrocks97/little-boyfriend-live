package com.mominc.lbf

import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ReleaseUpdaterTest {
  private val PKG = "com.mominc.littleboyfriend"
  private val H = "a".repeat(64)
  private fun entry(pkg: String = PKG, code: Int = 17, minSdk: Int = 26, platform: String = "android") =
    """{"id":"x","platform":"$platform","package":"$pkg","versionCode":$code,"versionName":"0.$code.0","minSdk":$minSdk,"url":"https://mominc.online/a.apk","sha256":"$H","signerSha256":"$H","size":10,"notes":"n"}"""
  private fun manifest(vararg e: String) = """{"schema":1,"apps":[${e.joinToString(",")}]}""".toByteArray()

  private fun keys() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
  private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
  private fun sign(k: java.security.PrivateKey, d: ByteArray) = b64(Signature.getInstance("SHA256withECDSA").run { initSign(k); update(d); sign() })

  @Test fun signatureValidTamperedWrongKey() {
    val kp = keys(); val pub = b64(kp.public.encoded); val m = manifest(entry()); val sig = sign(kp.private, m)
    assertTrue(ReleaseLogic.verify(m, sig, pub))
    val t = m.copyOf(); t[10] = (t[10] + 1).toByte()
    assertFalse(ReleaseLogic.verify(t, sig, pub))
    assertFalse(ReleaseLogic.verify(m, sig, b64(keys().public.encoded)))
    assertFalse(ReleaseLogic.verify(m, "not base64!!", pub))
    assertFalse(ReleaseLogic.verify(m, sig)) // embedded production key never matches a test signature
  }

  @Test fun selection() {
    assertEquals(17L, ReleaseLogic.select(manifest(entry(code = 17)), PKG, 16, 34)!!.versionCode)
    assertNull(ReleaseLogic.select(manifest(entry(code = 16)), PKG, 16, 34)) // same
    assertNull(ReleaseLogic.select(manifest(entry(code = 15)), PKG, 16, 34)) // older
    assertNull(ReleaseLogic.select(manifest(entry(pkg = "com.other", code = 99)), PKG, 16, 34))
    assertNull(ReleaseLogic.select(manifest(entry(code = 17, minSdk = 35)), PKG, 16, 34))
    assertNull(ReleaseLogic.select(manifest(entry(code = 17, platform = "pwa")), PKG, 16, 34))
    assertEquals(19L, ReleaseLogic.select(manifest(entry(code = 17), entry(code = 19), entry(code = 18, minSdk = 40)), PKG, 16, 34)!!.versionCode)
    assertNull(ReleaseLogic.select("garbage".toByteArray(), PKG, 1, 34))
  }

  @Test fun publicChannelKeepsUniversalIdentityAndSigner() {
    assertEquals("https://mominc.online/apps/releases.json", ReleaseLogic.MANIFEST_URL)
    assertEquals(ReleaseLogic.MANIFEST_URL + ".sig", ReleaseLogic.SIG_URL)
    val universal = entry(code = 18, minSdk = 29)
      .replace("a.apk", "littleboyfriend-universal.apk")
      .replace("signerSha256\":\"$H", "signerSha256\":\"" + "B".repeat(64))
    val malformed = entry(code = 19).replace("signerSha256\":\"$H", "signerSha256\":\"short")
    val feed = manifest(entry(code = 17), universal, malformed, entry(pkg = "$PKG.test", code = 20))
    for (sdk in listOf(29, 35, 37)) {
      val selected = requireNotNull(ReleaseLogic.select(feed, PKG, 17, sdk))
      assertEquals("https://mominc.online/littleboyfriend-universal.apk", selected.url)
      assertEquals("b".repeat(64), selected.signerSha256)
      assertEquals(18L, selected.versionCode)
      assertNull(ReleaseLogic.select(feed, PKG, selected.versionCode, sdk))
    }
    assertNull(ReleaseLogic.select(feed, PKG, 17, 28))
  }

  @Test fun shaAndSizeMismatchRejects() {
    val f = File.createTempFile("upd", ".apk").apply { writeBytes("hello".toByteArray()); deleteOnExit() }
    val good = ReleaseLogic.Entry(17, "0.17.0", "https://x", ReleaseLogic.sha256("hello".toByteArray()), H, 5, "")
    assertTrue(ReleaseLogic.fileMatches(f, good))
    assertFalse(ReleaseLogic.fileMatches(f, good.copy(sha256 = H)))
    assertFalse(ReleaseLogic.fileMatches(f, good.copy(size = 6)))
  }

  @Test fun backoffSchedule() {
    assertEquals(0L, ReleaseLogic.backoffMs(0))
    assertEquals(60_000L, ReleaseLogic.backoffMs(1))
    assertEquals(120_000L, ReleaseLogic.backoffMs(2))
    assertEquals(240_000L, ReleaseLogic.backoffMs(3))
    assertEquals(6 * 3_600_000L, ReleaseLogic.backoffMs(12))
    assertEquals(6 * 3_600_000L, ReleaseLogic.backoffMs(500))
  }

  @Test fun singleFlight() {
    val s = SingleFlight()
    assertTrue(s.tryStart()); assertFalse(s.tryStart()); assertTrue(s.running)
    s.finish(); assertTrue(s.tryStart())
  }
}
