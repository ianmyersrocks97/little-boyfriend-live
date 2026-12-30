package com.mominc.lbf

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.library.generic.GenericStream
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class MainActivity : Activity() {
  private companion object { val owners = CameraOwners() }

  private val permissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
  private fun permitted() = permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
  private var foreground = false
  private var surfaceReady = false
  private var session = 0L
  private var arUnavailable = false
  private var front = false
  private data class CameraChoice(val profile: Int, val front: Boolean, val perspective: Boolean, val lens: String?)
  private var directLens: String? = null
  private var lastReady: CameraChoice? = null
  private var waitingFrames = false
  private var requestedLens = false
  private var openDeadline = 0L
  private var afterFrame = 0L
  private fun selection() = CameraChoice(profileIdx, front, PerspectiveFlags.enabled, directLens)

  private fun selectCamera(next: CameraChoice) {
    if (outputActive()) { toast("End recording or streaming before changing the camera"); return }
    if (waitingFrames) { toast("Wait for the current camera to open"); return }
    if (next == selection() && !arUnavailable && capture.active) return
    profileIdx = next.profile
    front = next.front
    directLens = next.lens
    PerspectiveFlags.enabled = next.perspective
    arUnavailable = false
    if (capture.active) capture.restart() else refreshSurface(surface.holder)
  }

  private fun openLens(id: String) {
    val manager = getSystemService(android.hardware.camera2.CameraManager::class.java)
    val facing = runCatching {
      manager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
    }.getOrNull() ?: return toast("Lens unavailable")
    selectCamera(selection().copy(front = facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT,
      perspective = false, lens = id))
  }

  private fun openingFailed() {
    waitingFrames = false
    val fallback = lastReady
    if (fallback != null && fallback != selection() && foreground && !outputActive()) {
      toast("Camera unavailable. Returning to the previous source.")
      selectCamera(fallback)
    } else {
      status.text = "Camera unavailable. Return to the app to try again."
      capture.update(false, false, false)
    }
  }

  private fun checkReadiness() {
    if (!waitingFrames) return
    val s = stream ?: return
    val camera = cam
    val id = directLens
    val live = s.videoSource.isRunning() && glass.frames > afterFrame
    if (live && camera != null && id != null && id != camera.getCurrentCameraId()) {
      if (!requestedLens) {
        requestedLens = true
        afterFrame = glass.frames
        runCatching { camera.openCameraId(id) }.onFailure { openingFailed() }
        return
      }
    } else if (live) {
      waitingFrames = false
      lastReady = selection()
      prefs.edit().putInt("profile",profileIdx).putBoolean("miniaturePerspective",PerspectiveFlags.enabled).apply()
      if (currentTab == "Camera" && panel.isAttachedToWindow) showTab("Camera")
      return
    }
    // A deadline can reject a failed opening. It never counts as a release.
    if (SystemClock.elapsedRealtime() > openDeadline) openingFailed()
  }

  private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
  private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
  private val releaseWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
  private val completion = Handler(Looper.getMainLooper())
  private val capture = CaptureLifecycle(owners, ::openCamera, ::releaseCamera)
  private val statusTick = object : Runnable {
    override fun run() {
      if (!foreground || !capture.active) return
      val owner = capture.epoch
      tick()
      // A failed lens switch can replace the owner while tick() checks readiness.
      if (capture.accepts(owner)) main.postDelayed(this, 500)
    }
  }
  private val depthTick = object : Runnable {
    override fun run() {
      if (!foreground || !capture.active) return
      topDown.setEngine(PerspectiveFlags.enabled && arOn)
      frameUi.topDownBtn.render(topDown.state, topDown.progress, topDown.reason)
      if (PerspectiveFlags.debugLog && System.currentTimeMillis() - lastTdLog >= 2000) {
        lastTdLog = System.currentTimeMillis()
        android.util.Log.i("LBF-TD", perspectiveLine().replace('\n', ' '))
      }
      main.postDelayed(this, 100)
    }
  }
  private val preview = object : SurfaceHolder.Callback {
    override fun surfaceCreated(holder: SurfaceHolder) = refreshSurface(holder)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      refreshSurface(holder)
      if (capture.active && surfaceReady) {
        stream?.getGlInterface()?.setPreviewResolution(width, height)
        basis = basis?.copy(window = frameUi.previewWindow(FrameMapping(profiles[profileIdx].shortSide, profiles[profileIdx].longSide)),
          displayRotation = surface.display?.rotation)
      }
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
      surfaceReady = false
      synchronizeCapture()
    }
  }

  private var basis: FrameMapping.Basis? = null
  private fun collectBasis(epoch: Long, mapping: FrameMapping, matrix: FloatArray) {
    val lens = cam?.getCurrentCameraId()
    val sensor = lens?.let { id ->
      runCatching {
        getSystemService(android.hardware.camera2.CameraManager::class.java).getCameraCharacteristics(id)
          .get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION)
      }.getOrNull()
    }
    val profile = profiles[profileIdx]
    basis = FrameMapping.Basis(epoch, if (arOn) "rear AR" else if (front) "front" else "rear",
      sensor, surface.display?.rotation, profile.longSide, profile.shortSide, FrameMath.PORTRAIT_ENCODER_DEGREES, false, matrix.toList(),
      frameUi.previewWindow(mapping))
  }

  private fun refreshSurface(holder: SurfaceHolder) {
    surfaceReady = foreground && holder.surface.isValid && holder.surfaceFrame.width() > 0 && holder.surfaceFrame.height() > 0
    synchronizeCapture()
  }

  private fun outputActive() = stream?.let { it.isStreaming || it.isRecording } == true ||
    net == Net.RECONNECTING || net == Net.CONNECTING

  private fun synchronizeCapture() {
    val granted = foreground && permitted()
    capture.update(foreground, granted, surfaceReady, outputActive())
    if (capture.active) {
      val s = stream ?: return
      if (surfaceReady && !s.isOnPreview) attachPreview(s)
      else if (!surfaceReady && s.isOnPreview) s.stopPreview()
    }
  }

  private fun attachPreview(s: GenericStream) {
    val holder = surface.holder
    // Use the raw Surface overload. RootEncoder's SurfaceView overload installs a
    // second, automatic lifecycle callback that can restart preview after pause.
    s.startPreview(holder.surface, holder.surfaceFrame.width(), holder.surfaceFrame.height())
  }

  private fun openCamera(epoch: Long) {
    if (!foreground || !permitted() || !surfaceReady || !surface.holder.surface.isValid) {
      capture.update(false, false, false)
      return
    }
    try {
      waitingFrames = true
      requestedLens = false
      afterFrame = 0
      frost.animate().cancel()
      frost.alpha = 1f
      frost.visibility = View.VISIBLE
      if (!setupStream(epoch)) {
        openingFailed()
        return
      }
      vf.start()
      topDown.onFirstReady = { main.post { if (capture.accepts(epoch)) frameUi.topDownBtn.buzz() } }
      attachPreview(checkNotNull(stream))
      openDeadline = SystemClock.elapsedRealtime() + 5000
      main.post(statusTick)
      main.post(depthTick)
    } catch (_: Exception) {
      openingFailed()
    }
  }

  private fun releaseCamera(done: () -> Unit) {
    waitingFrames = false
    basis = null
    main.removeCallbacks(statusTick)
    main.removeCallbacks(depthTick)
    if (voiceTestResult == "Running…") voiceTestResult = ""
    topDown.onFirstReady = null
    topDown.setEngine(false)
    vf.stop()
    filter.presentationNs = null
    glass.guideFrame = null
    glass.heldBand = null
    guides.update(null, null)
    photo?.close()
    photo = null
    val old = stream
    val microphone = voice
    val depth = arSrc
    stream = null
    voice = null
    arSrc = null
    arOn = false
    releaseWorker.execute {
      try {
        // Stop and await the session on this worker before RootEncoder releases
        // its SurfaceTexture. ARCore and EGL cleanup stay on the source thread.
        if (depth != null) ArCoreGate.stopAndAwait(depth)
        old?.release()
        microphone?.release()
        completion.post { done() }
      } catch (_: Exception) {
        // A failed teardown is not a lease handoff. Keep the next source closed.
        completion.post { if (foreground && !isDestroyed) status.text = "Camera did not close. Restart the app." }
      }
    }
  }

  private fun onModelReady() {
    if (foreground && capture.active) vf.useSource(sourceFor(sceneModel), vfConfig())
  }


  private enum class Net { IDLE, CONNECTING, SENDING, RECONNECTING, ERROR }
  private data class Profile(val name: String, val longSide: Int, val shortSide: Int, val bitrate: Int)
  private val profiles = listOf(
    Profile("Low 540×960", 960, 540, 1_500_000),
    Profile("Balanced 720×1280", 1280, 720, 2_500_000),
    Profile("Quality 1080×1920", 1920, 1080, 3_800_000),
  )

  private val main = Handler(Looper.getMainLooper())
  private val prefs by lazy { getSharedPreferences("lbf", MODE_PRIVATE) }
  private val filter = MiniatureFilter()
  /** Phase 2/3 depth mesh + lift (PerspectiveStage). Pass-through unless Perspective + depthMesh are on. GL only inside process(). */
  private val stage by lazy { PerspectiveStage(assets) }
  /** LB 0.16.0 top-down view: intent + readiness state machine (pure Kotlin). The stage feeds it, the button on frameUi shows it. */
  private val topDown = TopDownController()
  private val finish = FinishFilter().also { it.seedKey = { filter.frameId } } // grain holds with the held pose
  private val glass = GlassFilter()
  private var sceneStyle = SceneStyle.PHOTO_DOLLHOUSE
  private var tune = FrameTune()
  private var revealSec = 8f
  private var stabSec = 2f
  private var holdDeg = 15f
  private var depthAmt = 0.6f
  private var sceneScale = 0.60f
  private var sceneModel = SceneModel.SMALL
  private val models by lazy { ModelManager(this) }
  private val procedural = ProceduralSceneSource()
  private var migan: OrtMiganEngine? = null
  private val genSources = HashMap<SceneModel, SceneSource>()
  /** Small = MI-GAN at 288x512, Large = SD1.5 (stub engine) at 360x640; both fail over to [procedural]. */
  private fun sourceFor(m: SceneModel): SceneSource = when (m) {
    SceneModel.PROCEDURAL -> procedural
    SceneModel.SMALL -> genSources.getOrPut(m) {
      LocalGenSceneSource({ models.readyFile(Models.SMALL)?.let { f -> migan ?: OrtMiganEngine(f).also { migan = it } } }, glass::captureReference, procedural, 288, 512)
    }
    SceneModel.LARGE -> genSources.getOrPut(m) {
      LocalGenSceneSource({ models.readyFile(Models.LARGE)?.let { Sd15InpaintEngine() } }, glass::captureReference, procedural, 360, 640)
    }
  }
  private val vf by lazy { ViewfinderRuntime(this, glass, sourceFor(sceneModel), vfConfig(), sceneStyle) }
  private lateinit var frost: View
  private val repo by lazy { AlbumRepository(this) }
  private val export by lazy { PlaybackExportWorker(this, repo) }
  private var photo: PhotoCaptureController? = null
  private lateinit var gallery: GalleryOverlay
  private lateinit var universe: MemoryUniverseOverlay
  private lateinit var speedBtn: Button
  private var stream: GenericStream? = null
  private lateinit var surface: SurfaceView
  private lateinit var guides: GuideView
  private lateinit var status: TextView
  private lateinit var chrome: List<View>
  private lateinit var panel: LinearLayout
  private lateinit var frameUi: CoachFrameAdapter
  private lateinit var sheet: View
  private var sheetBack: Any? = null
  private var frameIdx = 0
  private var stripMode = StripMode.COACH
  private var mono = false
  private lateinit var liveBtn: Button
  private lateinit var abBtn: Button
  private lateinit var presetBtn: Button
  private lateinit var motionBtn: Button
  private lateinit var voiceBtn: Button
  private var voice: VoiceChain? = null
  private var voiceOn = false
  private var voiceSpeech = false
  private var voiceOct = VoiceMath.OCT_DEFAULT
  private var voiceSemi = VoiceMath.SEMI_DEFAULT
  private var voiceTestResult = ""

  // ---- look state (UI thread owns it; filter gets an immutable copy) ----
  private var presetName = Look.DEFAULT
  /** Extreme 8 Live (TempoModel) + its anticipation switch. Prefs "tempoLive"/"anticipate"; factory ON only for a brand-new install. */
  private var tempoLive = false
  private var anticipate = true
  /** Slow preset rate (0 = off, 0.75, 0.50). Pref "slowRate"; factory off. Master retime rate is frozen at record start in [recSlow]. */
  private var slowRate = 0f
  private var recSlow = 0f
  private var values = Look.BUILT_IN[Look.DEFAULT]!!.copyOf()
  private var intensity = 1f
  private var locked = false
  private var profileIdx = 1

  // ---- output state ----
  private var net = Net.IDLE
  private var netDetail = ""
  private var target: StreamTarget? = null
  private var userStopped = true
  private var attempt = 0
  private var bitrate = 0L
  private var recFile: File? = null
  private var recStart = 0L
  private var thermal = PowerManager.THERMAL_STATUS_NONE
  private var heat = CaptureHeat(thermal)
  private var clean = false
  private var backCb: Any? = null
  private var galBack: Any? = null
  private var uniBack: Any? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // New installs (nothing saved yet) get the new factory default; anyone with saved state keeps what they had.
    // Versioned Natural defaults: fresh install -> Natural (+5.00 st voice); only the untouched old factory look migrates; saved choices survive.
    LookDefaults.migrate(prefs.all).let { ed -> if (ed.isNotEmpty()) prefs.edit().also { e -> ed.forEach { (k, v) -> when (v) { is String -> e.putString(k, v); is Int -> e.putInt(k, v); is Float -> e.putFloat(k, v); else -> {} } } }.apply() }
    if (!prefs.contains("preset")) prefs.edit().putString("preset", Look.LEGACY_STRONGER).apply()
    presetName = prefs.getString("preset", Look.DEFAULT)!!
    mono = prefs.getBoolean("bw", false); finish.mono = mono
    // v0.2.0 stored the 15 Hz look as "Little Boyfriend"; it is now "Classic" (unless the user saved a custom preset by that name).
    if (presetName == Look.LEGACY_DEFAULT && !allPresets().containsKey(presetName)) presetName = Look.CLASSIC
    values = allPresets()[presetName]?.copyOf() ?: Look.BUILT_IN[Look.DEFAULT]!!.copyOf().also { presetName = Look.DEFAULT }
    intensity = prefs.getFloat("intensity", 1f)
    // Factory default (new install only): Extreme 8 Live. Existing users keep their saved motion; nothing saved is overwritten.
    if (!prefs.contains("tempoLive")) prefs.edit().putBoolean("tempoLive", prefs.all.isEmpty()).apply()
    tempoLive = prefs.getBoolean("tempoLive", false); anticipate = prefs.getBoolean("anticipate", true); slowRate = prefs.getFloat("slowRate", 0f)
    profileIdx = prefs.getInt("profile", 1).coerceIn(0, profiles.lastIndex)
    frameIdx = FramePalette.clamp(prefs.getInt("frameIdx", 0))
    stripMode = runCatching { StripMode.valueOf(prefs.getString("stripMode", null) ?: "") }.getOrDefault(StripMode.COACH)
    sceneStyle = runCatching { SceneStyle.valueOf(prefs.getString("sceneStyle", null) ?: "") }.getOrDefault(SceneStyle.PHOTO_DOLLHOUSE)
    loadMaterials()
    loadTune()
    SceneStyle.values().mapNotNull { it.frameId }.forEach { vf.photoSource.colors[it] = MaterialColor.clamp(it, prefs.getInt(MaterialColor.prefKey(it), 0)) }
    sceneModel = runCatching { SceneModel.valueOf(prefs.getString("sceneModel", null) ?: "") }.getOrDefault(SceneModel.SMALL)
    if (sceneModel == SceneModel.SMALL && !models.installed(Models.SMALL) && models.unmetered()) models.download(Models.SMALL) { onModelReady() }
    revealSec = prefs.getFloat("revealSec", 8f); stabSec = prefs.getFloat("stabSec", 2f); sceneScale = prefs.getFloat("sceneScale", 0.60f)
    holdDeg = prefs.getFloat("holdDeg", 15f); depthAmt = prefs.getFloat("depthAmt", 0.6f); glass.depth = depthAmt
    glass.depthOn = prefs.getBoolean("depthLayers", true); glass.dp = DepthParams.loadFrom { k, d -> prefs.getFloat(k, d) }
    // Miniature Perspective: kill switch default OFF (= the original Camera2 path, no ARCore work at all).
    PerspectiveFlags.enabled = prefs.getBoolean("miniaturePerspective", false)
    PerspectiveFlags.depthFocus = prefs.getBoolean("mpDepthFocus", true)
    PerspectiveFlags.depthMesh = prefs.getBoolean("mpDepthMesh", false)
    PerspectiveFlags.virtualLift = prefs.getBoolean("mpVirtualLift", false)
    PerspectiveFlags.surfaceMaterials = prefs.getBoolean("mpSurfaceMaterials", false)
    PerspectiveFlags.surfaceCache = prefs.getBoolean("mpSurfaceCache", false)
    PerspectiveFlags.debugLog = prefs.getBoolean("mpDebugLog", false)
    PerspectiveFlags.topDown = topDown
    voiceOn = prefs.getBoolean("voiceOn", false)
    voiceSpeech = prefs.getBoolean("voiceSpeech", false)
    voiceOct = VoiceMath.snap(prefs.getFloat("voiceOct", VoiceMath.OCT_DEFAULT), VoiceMath.OCT_MIN, VoiceMath.OCT_MAX)
    voiceSemi = VoiceMath.snap(prefs.getFloat("voiceSemi", VoiceMath.SEMI_DEFAULT), VoiceMath.SEMI_MIN, VoiceMath.SEMI_MAX)
    vf.stability.let { st -> filter.phoneMotion = { st.motion } } // vf is lazy: needs sceneModel/style above
    buildUi()
    pushLook()
    Thread { runCatching { repo.resumeRename() } }.start()
    export.recover(getExternalFilesDir("rec")!!.apply { mkdirs() })
    if (!permitted()) requestPermissions(permissions, 1)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != 1 || isDestroyed || isFinishing) return
    if (!permitted()) status.text = "Camera + microphone permission needed. Grant in Settings › Apps › MOM's: Little Boyfriend LIVE."
    if (foreground) refreshSurface(surface.holder)
  }

  // ------------------------------------------------------------------ stream / camera

  private fun setupStream(epoch: Long): Boolean {
    val callbacks = networkCallbacks(epoch)
    FrameMetaBox.verifyFrames = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
      intent?.getBooleanExtra("verifyDepthFrames", false) == true
    // Perspective on at start-up: ARCore camera if it checks out (no install prompt here; only the toggle tap may start one).
    var pre: GenericStream? = null
    if (PerspectiveFlags.enabled && !front && !arUnavailable) {
      val chk = ArCoreGate.check(this, false)
      if (chk.ok) {
        val src = ArCoreGate.create(this) { reason -> onArFailed(epoch, reason) }
        arSrc = src
        pre = GenericStream(this, callbacks, src, MicrophoneSource())
        arOn = true
      }
      else arReason = chk.reason
    }
    val s = pre ?: GenericStream(this, callbacks, Camera2Source(this).also {
      // RootEncoder 2.8.1 changes facing without opening a stopped source.
      if (front) it.switchCamera()
    }, MicrophoneSource())
    s.getGlInterface().forceOrientation(OrientationForced.PORTRAIT)
    stream = s
    if (!prepare()) return false
    // The camera has already been oriented by RootEncoder. Guides start in
    // the portrait FBO and use the same non-reflected final transform as photos.
    val gl = s.getGlInterface()
    // RootEncoder 2.8.1 updates this exact texture before drawing any filter.
    filter.presentationNs = if (FrameMetaBox.verifyFrames && arOn)
      ({ gl.getSurfaceTexture().timestamp }) else null
    gl.setIsPreviewHorizontalFlip(false)
    gl.setIsStreamHorizontalFlip(false)
    gl.setIsPreviewVerticalFlip(false)
    gl.setIsStreamVerticalFlip(false)
    var textureBasis: FloatArray? = null
    glass.heldBand = { filter.displayedBand }
    glass.guideFrame = { mapping, params ->
      if (textureBasis == null) textureBasis = runCatching {
        FloatArray(16).also { gl.getSurfaceTexture().getTransformMatrix(it) }
      }.getOrNull()
      val matrix = textureBasis
      main.post {
        if (capture.accepts(epoch)) {
          if (basis == null && matrix != null) collectBasis(epoch, mapping, matrix)
          guides.update(mapping, params)
        }
      }
    }
    filter.sceneStage = stage                 // ponytail: aperture = full frame (stricter than the container interior); feed GlassFilter's hole box if lift is too shy
    s.getGlInterface().setFilter(filter)      // stage 1: held pose (blur)
    s.getGlInterface().addFilter(glass)       // stage 1.5: scene composition, zoom, curved glass, frosted defocus (output cadence)
    s.getGlInterface().addFilter(finish)      // stage 2: output-cadence grade + grain (always last)
    photo = PhotoCaptureController({ cb -> s.getGlInterface().takePhoto(cb) }, filter, finish, repo, readiness = { vf.photoNotReadyReason() })
    // Miniature Voice: on the existing mic PCM, before AAC → reaches MP4 and RTMP. No second mic.
    val chain = VoiceChain(48000, runCatching { NativeTransposer.forVoice(48000, 32768) }.getOrNull())
    (s.audioSource as? MicrophoneSource)?.setAudioEffect(chain)
    voice = chain
    pushVoice()
    s.getStreamClient().setReTries(StreamTarget.BACKOFF_S.size)
    return true
  }

  private fun prepare(): Boolean {
    val s = stream ?: return false
    val p = profiles[profileIdx]
    val ok = try {
      s.prepareVideo(p.longSide, p.shortSide, p.bitrate, fps = 30, iFrameInterval = 2, rotation = FrameMath.PORTRAIT_ENCODER_DEGREES) &&
        s.prepareAudio(48000, false, 128_000)
    } catch (e: IllegalArgumentException) { false }
    if (!ok) toast("Camera/encoder can't do ${p.name} on this phone. Try another profile in Output.")
    return ok
  }

  private fun changeProfile(i: Int) = selectCamera(selection().copy(profile = i))

  private val cam get() = stream?.videoSource as? Camera2Source

  // ---- Miniature Perspective: camera ownership swap. One camera owner at a time: changeVideoSource stops/releases the old source first.
  /** True while the ARCore source is the active video source (a plain flag so the OFF path never even instance-checks ARCore classes). */
  private var arOn = false
  private var arSrc: com.pedro.encoder.input.sources.video.VideoSource? = null
  private var arReason = ""

  private fun onArFailed(epoch: Long, reason: String) {
    main.post {
      if (!foreground || !capture.accepts(epoch) || !arOn) return@post
      waitingFrames = false
      arUnavailable = true
      arReason = "ARCore stopped: $reason"
      if (!outputActive()) capture.restart()
      else {
        // The AR worker has already released its camera. Keep the encoder and
        // microphone on the same session for an unexpected source failure.
        val s = stream ?: return@post
        val replacement = Camera2Source(this)
        runCatching {
          s.changeVideoSource(replacement)
          if (!replacement.isRunning()) replacement.start(s.getGlInterface().getSurfaceTexture())
          arOn = false
          arSrc = null
        }.onFailure { toast("Camera unavailable. End output before retrying."); return@post }
      }
      toast("Perspective camera stopped, back to normal camera")
    }
  }

  /** Toggle tap (Diag tab). Refuses while recording/streaming, like the gallery. */
  private fun setPerspective(on: Boolean) {
    if (outputActive()) { toast("Stop recording/stream first"); return }
    if (on) {
      val chk = ArCoreGate.check(this, true)
      arReason = if (chk.ok) "" else chk.reason
      if (!chk.ok) { toast(chk.reason); return }
    }
    selectCamera(selection().copy(front = if (on) false else front, perspective = on, lens = null))
  }

  private fun flipCamera() {
    selectCamera(selection().copy(front = !front, lens = null))
  }

  private var lastTdLog = 0L
  private fun onTopDownTap() {
    val st = topDown.state
    when {
      st == TdState.UNSUPPORTED -> toast("Top-down unavailable: ${topDown.reason.ifEmpty { "this phone" }}")
      PerspectiveFlags.virtualLift -> toast("Turn off Diag > Virtual lift first")
      !PerspectiveFlags.enabled || !arOn -> {
        arReason = ""
        setPerspective(true)                                   // existing switch: ARCore check, camera swap, refused while recording/streaming
        if (!PerspectiveFlags.enabled && arReason.isNotEmpty()) topDown.setSupport(false, arReason) else if (PerspectiveFlags.enabled) toast("Depth camera starting: hold the phone still")
      }
      topDown.tap() -> {}
      st == TdState.ACTIVE || st == TdState.REACQUIRING -> {}
      else -> toast(if (st == TdState.STABILIZING) "Hold still for 1.5 seconds" else "Scanning: move the phone slowly over the scene, then hold still")
    }
  }

  private fun perspectiveLine(): String {
    if (!PerspectiveFlags.enabled) return "Perspective: off" + if (arReason.isNotEmpty()) " ($arReason)" else ""
    val q = filter.qualityTier.name + if (FrameMetaBox.verifyFrames) " · " + filter.joinStatus else ""
    val fps = "%.0f".format(filter.stats.ticksPerSec)
    val a = arSrc?.let { ArCoreGate.status(it) }
    val ar = if (arOn && a != null) "AR ${a.state} · tracking ${if (a.tracking) "yes" else "no"} · depth ${if (a.depthLive) "live" else "no"} ${if (a.depthAgeMs >= 0) "${a.depthAgeMs.toInt()} ms" else "-"} ${a.depthSize} · cam ${"%.0f".format(a.fps)} fps"
      else "Camera2 (no AR)${if (arReason.isNotEmpty()) ": $arReason" else ""}"
    val focus = filter.focusMeters.let { if (it.isNaN()) "" else " · focus ${"%.1f".format(it)} m" }
    return "Perspective: on · $ar · tier $q · out $fps fps$focus · ${filter.depthNote}"
  }

  private fun voiceValue() = if (voiceSpeech) voiceSemi else voiceOct
  private fun pushVoice() {
    voice?.apply { targetRatio = VoiceMath.ratio(voiceSpeech, voiceValue()); enabled = voiceOn }
    prefs.edit().putBoolean("voiceOn", voiceOn).putBoolean("voiceSpeech", voiceSpeech)
      .putFloat("voiceOct", voiceOct).putFloat("voiceSemi", voiceSemi).apply()
    if (::voiceBtn.isInitialized) voiceBtn.text = if (!voiceOn) "Voice: off"
      else if (voiceSpeech) "Voice: +${"%.2f".format(voiceSemi)} st" else "Voice: +${"%.2f".format(voiceOct)} oct"
  }

  // ------------------------------------------------------------------ record

  private fun toggleRecord() {
    val s = stream ?: return
    if (s.isRecording) {
      s.stopRecord()
      frameUi.setRecording(false, 0)
      filter.recording = false
      val speed = SlowMotion.exportSpeed(recSlow, values[Look.idx("speed")])
      recFile?.let { f ->
        val stamp = session
        export.enqueue(f, speed, profiles[profileIdx].bitrate) { r ->
          if (!foreground || stamp != session) return@enqueue
          toast(r.message)
          if (::gallery.isInitialized && gallery.isOpen) gallery.reload()
        }
        if (speed != 1f) toast("Saving ${SpeedMap.label(speed)} version…")
      }
      recFile = null
      if (foreground && !surfaceReady) synchronizeCapture()
      return
    }
    if (filter.compareOriginal) return toast("End the material comparison before recording")
    if (!foreground || !capture.active || !surfaceReady || waitingFrames || heat.critical) {
      toast("Wait for the camera to be ready and cool before recording")
      return
    }
    val dir = getExternalFilesDir("rec")!!.apply { mkdirs() }
    val f = File(dir, "LBF_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
    recFile = f; recStart = SystemClock.elapsedRealtime()
    recSlow = if (slowRate > 0f && !filter.motionBypass) slowRate else 0f // master is recorded at 8/s source images, export retimes by s (PlaybackExportWorker)
    filter.recording = true
    frameUi.setRecording(true, 0)
    s.startRecord(f.absolutePath) { }
  }

  private fun takePhoto() {
    if (waitingFrames) return toast("Camera still opening")
    val p = photo ?: return toast("Camera not ready")
    val epoch = capture.epoch
    p.capture { r ->
      if (foreground && capture.accepts(epoch)) {
        toast(r.message)
        if (r.ok && gallery.isOpen) gallery.reload()
      }
    }
  }

  private fun openGallery() {
    val s = stream
    if (s != null && (s.isRecording || s.isStreaming || net == Net.RECONNECTING)) return toast("Gallery opens after you stop recording/streaming")
    android.app.AlertDialog.Builder(this).setTitle("Gallery")
      .setItems(arrayOf("Album", "Memory Universe")) { _, which -> if (which == 0) gallery.show() else universe.show() }
      .show()
  }

  private fun cycleSpeed() {
    val i = Look.idx("speed")
    val cur = values[i]
    val next = Look.SPEEDS.firstOrNull { it > cur + 1e-3f } ?: Look.SPEEDS.first()
    values = values.copyOf().also { it[i] = next }
    pushLook()
  }

  override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (::gallery.isInitialized) gallery.onActivityResult(requestCode, resultCode)
  }

  // ------------------------------------------------------------------ live

  private fun toggleLive() {
    val s = stream ?: return
    if (s.isStreaming || net == Net.RECONNECTING) { stopLive("Stopped"); return }
    if (filter.compareOriginal) return toast("End the material comparison before streaming")
    val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
    val url = EditText(this).apply { hint = "rtmps://server/app"; inputType = InputType.TYPE_TEXT_VARIATION_URI; setSingleLine() }
    val key = EditText(this).apply {
      hint = "Stream key"; setSingleLine()
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    ll.addView(TextView(this).apply {
      text = "Only an endpoint your account is authorized for. Key stays in memory for this session only."
    })
    ll.addView(url); ll.addView(key)
    AlertDialog.Builder(this).setTitle("Go LIVE (${profiles[profileIdx].name})").setView(ll)
      .setNegativeButton("Cancel", null)
      .setPositiveButton("Start") { _, _ ->
        val t = try { StreamTarget.parse(url.text.toString(), key.text.toString()) }
        catch (e: IllegalArgumentException) { toast(e.message ?: "Invalid"); return@setPositiveButton }
        key.text.clear()
        if (!foreground || !capture.active || stream !== s || !surfaceReady || waitingFrames || heat.critical) {
          toast("Wait for the camera to be ready and cool before streaming")
          return@setPositiveButton
        }
        networkEpoch++
        target = t; userStopped = false; attempt = 0
        setNet(Net.CONNECTING, t.redacted)
        s.startStream(t.full)
      }.show()
  }

  private fun stopLive(why: String) {
    networkEpoch++
    userStopped = true
    stream?.let { if (it.isStreaming) it.stopStream() }
    target = null
    setNet(Net.IDLE, why)
    if (foreground && !surfaceReady) synchronizeCapture()
  }

  private fun setNet(n: Net, detail: String = "") {
    net = n; netDetail = detail
    liveBtn.text = if (n == Net.IDLE || n == Net.ERROR) "◉ LIVE" else "■ END"
  }

  @Volatile private var networkEpoch = 0L

  private fun networkCallbacks(owner: Long) = object : ConnectChecker {
    private fun reply(action: () -> Unit) {
      val stamp = networkEpoch
      main.post {
        if (foreground && capture.accepts(owner) && stamp == networkEpoch && !userStopped && target != null) action()
      }
    }
    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() = reply { attempt = 0; setNet(Net.SENDING, target?.redacted ?: "") }
    override fun onConnectionFailed(reason: String) = reply {
      val s = stream ?: return@reply
      val delay = StreamTarget.backoffMs(attempt, Random.nextDouble())
      if (delay != null && s.getStreamClient().reTry(delay, reason, null)) {
        attempt++
        setNet(Net.RECONNECTING, "try $attempt/${StreamTarget.BACKOFF_S.size} in ${delay / 1000}s")
      } else {
        stopLive("Stopped")
        setNet(Net.ERROR, "Failed: ${redact(reason)} — tap LIVE to retry")
      }
    }
    override fun onDisconnect() = reply { if (net == Net.SENDING) setNet(Net.IDLE, "Disconnected") }
    override fun onAuthError() = reply { stopLive("Auth error — check key"); setNet(Net.ERROR, "Auth error") }
    override fun onAuthSuccess() {}
    override fun onNewBitrate(bitrate: Long) = reply { this@MainActivity.bitrate = bitrate }
  }

  /** Errors may echo the URL; strip anything after the host. */
  private fun redact(s: String) = s.replace(Regex("rtmps?://\\S+"), "rtmp…")

  // ------------------------------------------------------------------ look

  private fun pushLook() {
    val eff = Look.effective(values, intensity)
    filter.params = eff; finish.params = eff
    filter.tempo = tempoLive; filter.anticipate = anticipate
    filter.slowRate = slowRate; filter.savedSpeed = values[Look.idx("speed")]
    guides.invalidate()
    presetBtn.text = presetName
    if (::motionBtn.isInitialized) motionBtn.text = motionLabel()
    if (::speedBtn.isInitialized) speedBtn.text = "Saved ${SpeedMap.label(values[Look.idx("speed")])}"
  }

  private fun motionLabel(): String {
    val f = values[Look.idx("cadence")]
    if (slowRate > 0f && !filter.motionBypass) return "Motion: Slow ${(slowRate * 100).roundToInt()}%"
    return if (filter.motionBypass || (!tempoLive && (f <= 0f || f >= 30f))) "Motion: Natural" else if (tempoLive) "Motion: 8 Live" else "Motion: ${f.roundToInt()}"
  }

  /** Slow preset = Extreme 8 cadence (8 unique per playback second) at [rate]x. Not changeable mid-recording: the master cadence would no longer match the retime. */
  private fun setSlow(rate: Float) {
    if (stream?.isRecording == true) return toast("Stop recording before changing slow motion")
    slowRate = rate; prefs.edit().putFloat("slowRate", rate).apply()
    setCadence(8f, false, keepSlow = true)
  }

  private fun setCadence(fps: Float, live: Boolean = false, keepSlow: Boolean = false) {
    if (!keepSlow && (slowRate > 0f) && stream?.isRecording == true) return toast("Stop recording before changing motion")
    if (!keepSlow) { slowRate = 0f; prefs.edit().putFloat("slowRate", 0f).apply() }
    tempoLive = live; prefs.edit().putBoolean("tempoLive", live).apply()
    values = values.copyOf().also { it[Look.idx("cadence")] = fps }
    filter.motionBypass = false
    pushLook()
  }

  private fun allPresets(): LinkedHashMap<String, FloatArray> {
    val out = LinkedHashMap(Look.BUILT_IN.mapValues { it.value.copyOf() })
    val custom = JSONObject(prefs.getString("custom", "{}")!!)
    for (k in custom.keys()) runCatching { Look.fromJson(custom.getString(k)) }.getOrNull()?.let { out[it.first] = it.second }
    return out
  }

  private fun saveCustom(name: String, v: FloatArray) {
    val custom = JSONObject(prefs.getString("custom", "{}")!!)
    custom.put(name, Look.toJson(name, v))
    prefs.edit().putString("custom", custom.toString()).apply()
  }

  private fun selectPreset(name: String) {
    val v = allPresets()[name] ?: return
    presetName = name; values = v.copyOf()
    prefs.edit().putString("preset", name).apply()
    pushLook(); showTab(currentTab)
  }

  // ------------------------------------------------------------------ UI

  private var currentTab = "Look"

  private fun buildUi() {
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
    frameUi = CoachFrameAdapter(this)
    surface = SurfaceView(this)
    guides = GuideView(this)
    frameUi.window.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    // Opaque frosted placeholder until the compositor produces its first (already frosted) frame: no sharp or black flash on cold start.
    frost = View(this).apply {
      background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF3B3441.toInt(), 0xFF57495A.toInt(), 0xFF3B3441.toInt()))
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    frameUi.window.addView(frost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    frameUi.window.addView(guides, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    status = TextView(this).apply {
      setTextColor(Color.WHITE); textSize = 10f; setBackgroundColor(0x66000000); setPadding(dp(8), dp(3), dp(8), dp(3))
    }
    frameUi.window.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    root.addView(frameUi, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    applyFrame()

    // ---- bottom rail: five independent actions (plan v2 §4.0) + gear for the secondary panel
    frameUi.colorBtn.setOnClickListener { frameIdx = FramePalette.next(frameIdx); prefs.edit().putInt("frameIdx", frameIdx).apply(); applyFrame() }
    frameUi.colorBtn.setOnLongClickListener { showFramePicker(); true }
    // Color: cycles the current photo frame's material colour (saved per frame); classic surround (no photo frame) keeps the old strip cycle.
    frameUi.stripBtn.setOnLongClickListener { chooseMaterial(); true }
    frameUi.stripBtn.setOnClickListener {
      val id = sceneStyle.frameId
      if (id == null) cycleStrip()
      else { val i = MaterialColor.next(id, matIdx(id)); prefs.edit().putInt(MaterialColor.prefKey(id), i).apply(); vf.setMaterial(id, i); applyFrame() }
    }
    frameUi.photoBtn.setOnClickListener { takePhoto() }
    frameUi.recBtn.setOnClickListener { toggleRecord() }
    frameUi.galleryBtn.setOnClickListener { openGallery() }
    frameUi.gearBtn.setOnClickListener { setSheet(sheet.visibility != View.VISIBLE) }
    // ---- Top-down view button (LB 0.16.0, plan 5.3). Camera default stays ARCore OFF: while the depth engine is off the button is "armed" and a tap turns it on.
    frameUi.topDownBtn.setOnClickListener { onTopDownTap() }

    // ---- secondary panel: Look, Motion, Voice, Scene, saved speed, stream ... (hidden until the gear is tapped)
    val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xF0000000.toInt()); visibility = View.GONE }
    sheet = bottom
    panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 0, 16, 0) }
    val panelScroll = ScrollView(this).apply { addView(panel); visibility = View.GONE }
    bottom.addView(panelScroll, LinearLayout.LayoutParams(MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.38).toInt()))

    val tabs = row()
    listOf("Look", "Motion", "Voice", "Scene", "Camera", "Presets", "Output", "Diag").forEach { t ->
      tabs.addView(btn(t) {
        if (panelScroll.visibility == View.VISIBLE && currentTab == t) panelScroll.visibility = View.GONE
        else { panelScroll.visibility = View.VISIBLE; showTab(t) }
      })
    }
    // Close stays pinned outside the scrolling tabs, so it is always reachable; the tabs scroll with a fading edge as the cue.
    val tabBar = row()
    tabBar.addView(btn("✕ Close") { setSheet(false) }.apply { contentDescription = "Close settings" })
    tabBar.addView(HorizontalScrollView(this).apply { addView(tabs); isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)); isHorizontalScrollBarEnabled = false }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    bottom.addView(tabBar)

    val actions = row()
    abBtn = btn("A/B: FX") { filter.bypass = !filter.bypass; finish.bypass = filter.bypass; abBtn.text = if (filter.bypass) "A/B: RAW" else "A/B: FX" }
    presetBtn = btn(presetName) { pickPreset() }
    liveBtn = btn("◉ LIVE") { toggleLive() }
    motionBtn = btn(motionLabel()) { if (stream?.isRecording == true && slowRate > 0f) return@btn toast("Stop recording before changing motion"); filter.motionBypass = !filter.motionBypass; pushLook(); if (currentTab == "Motion") showTab("Motion") }
    voiceBtn = btn("Voice: off") { voiceOn = !voiceOn; pushVoice(); if (currentTab == "Voice") showTab("Voice") }
    actions.addView(abBtn); actions.addView(motionBtn); actions.addView(voiceBtn); actions.addView(presetBtn); actions.addView(liveBtn)
    speedBtn = btn("Saved 1x") { cycleSpeed() }
    actions.addView(speedBtn)
    actions.addView(btn("⟲ Cam") { flipCamera() })
    actions.addView(btn("Guides") { guides.show = !guides.show; guides.invalidate() })
    actions.addView(btn("Clean") { setClean(true) })
    bottom.addView(HorizontalScrollView(this).apply { addView(actions) })
    root.addView(bottom, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

    gallery = GalleryOverlay(this, repo) { stream?.let { !it.isRecording && !it.isStreaming } != false && !export.busy }
    root.addView(gallery, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    gallery.onVisibility = { open ->
      // targetSdk 37 + enableOnBackInvokedCallback: onBackPressed is not called, so register a callback while the gallery is open.
      if (Build.VERSION.SDK_INT >= 33) {
        if (open && galBack == null) {
          val cb = OnBackInvokedCallback { gallery.onBack() }
          onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT + 1, cb); galBack = cb
        } else if (!open) (galBack as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it); galBack = null }
      }
    }
    universe = MemoryUniverseOverlay(this, repo) { item -> universe.pauseWeb(); gallery.showSingle(item) }
    root.addView(universe, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    gallery.onSingleClosed = { deleted -> universe.resumeWeb(deleted) }
    universe.onVisibility = { open ->
      if (Build.VERSION.SDK_INT >= 33) {
        if (open && uniBack == null) {
          val cb = OnBackInvokedCallback { universe.onBack() }
          onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT + 1, cb); uniBack = cb
        } else if (!open) (uniBack as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it); uniBack = null }
      }
    }
    chrome = listOf(status, bottom)
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, wi ->
      val bars = SafeInsets.union(wi)
      frameUi.setInsets(bars.top, bars.bottom); bottom.setPadding(bars.left, 0, bars.right, bars.bottom)
      wi
    }
    setContentView(root)

    // MOM's suite self-update: non-blocking banner; download/install only after the user taps it; never while recording/streaming/exporting.
    val banner = TextView(this).apply {
      setTextColor(Color.WHITE); textSize = 13f; setBackgroundColor(0xE6573F6B.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10)); gravity = Gravity.CENTER
      visibility = View.GONE
    }
    root.addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply { topMargin = dp(48) })
    updater = ReleaseUpdater(this, isBusy = ::updateBlocked,
      onOffer = { e -> banner.text = "Update available (v${e.versionName}) - tap to update"; banner.visibility = View.VISIBLE; banner.setOnClickListener { updater.install() } },
      onMessage = { m -> banner.text = m; banner.visibility = View.VISIBLE })
  }

  private lateinit var updater: ReleaseUpdater
  /** True while recording, live (incl. connecting/reconnecting) or exporting: the updater must not prompt or install. */
  private fun updateBlocked() = stream?.let { it.isRecording || it.isStreaming } == true || (net != Net.IDLE && net != Net.ERROR) || export.busy

  private fun matIdx(id: String) = MaterialColor.clamp(id, prefs.getInt(MaterialColor.prefKey(id), 0))
  // ---- Material Worlds: one Material item (Scene tab) -> list. Only the chosen id is persisted; default Original.
  private fun assetText(path: String) = runCatching { assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()

  private fun loadMaterials() {
    // The public download is a debuggable build, so candidates need an explicit lab launch: adb shell am start -n com.mominc.littleboyfriend/com.mominc.lbf.MainActivity --ez lab true
    val debug = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && intent?.getBooleanExtra("lab", false) == true
    val reg = MaterialRegistry.parse(assetText("${MaterialRegistry.DIR}/materials.json")) +
      (if (debug) MaterialRegistry.parse(assetText("shaders/material_test/materials.json"), "shaders/material_test") else MaterialRegistry.EMPTY)
    filter.materialRegistry = reg; filter.materialDebug = debug
    filter.surfaceDetail = prefs.getBoolean("verifiedSurfaceDetail", false)
    filter.materialId = reg.resolve(prefs.getString("materialId", null), debug).id // old prefs / unknown id -> original
    filter.materialAmt = MaterialAmt.clamp(prefs.getFloat(MaterialAmt.prefKey(filter.materialId), MaterialAmt.DEFAULT))
    filter.materialSize = MaterialSize.clamp(prefs.getFloat(MaterialSize.PREF, MaterialSize.DEFAULT)) // one global value, kept across look changes
  }

  private fun materialName(id: String) = filter.materialRegistry.resolve(id, filter.materialDebug).name

  private fun setMaterial(id: String) {
    filter.materialAmt = MaterialAmt.clamp(prefs.getFloat(MaterialAmt.prefKey(id), MaterialAmt.DEFAULT))
    filter.compareOriginal = false
    filter.materialId = id; prefs.edit().putString("materialId", id).apply()
  }

  private var materialDialog: android.app.Dialog? = null

  /** A held pointer or key temporarily bypasses material only. Click and TalkBack latch independently. */
  private fun addComparison(box: LinearLayout) {
    if (outputActive()) {
      box.addView(label("Compare original is available after recording or streaming stops."))
      return
    }
    var latched = filter.compareOriginal
    var held = false
    val latch = btn("") {}
    fun show() {
      filter.compareOriginal = !outputActive() && (latched || held)
      latch.text = if (latched) "Return to chosen material" else "Compare original"
      latch.isSelected = latched
    }
    fun change() { latched = !latched; show() }
    val hold = btn("Hold for original", ::change).apply {
      setOnTouchListener { v,event ->
        when (event.actionMasked) {
          MotionEvent.ACTION_DOWN -> { held = true; v.isPressed = true; show() }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = false; v.isPressed = false; show() }
        }
        true
      }
      setOnKeyListener { _,key,event ->
        if (key != android.view.KeyEvent.KEYCODE_SPACE && key != android.view.KeyEvent.KEYCODE_ENTER &&
            key != android.view.KeyEvent.KEYCODE_DPAD_CENTER) false
        else { held = event.action == android.view.KeyEvent.ACTION_DOWN; show(); true }
      }
      onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
        if (!focused && held) { held = false; show() }
      }
    }
    latch.setOnClickListener { change() }
    show()
    val line = row()
    for (button in listOf(hold,latch)) line.addView(button,LinearLayout.LayoutParams(0,WRAP_CONTENT,1f))
    box.addView(line)
  }

  /** Look picker (rail Color long-press, Scene tab): pick a look, then tune its strength 0..2 (1 = tuned). Back / outside tap closes. */
  private fun chooseMaterial() {
    materialDialog?.dismiss()
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xF0000000.toInt()); setPadding(16, 8, 16, 8) }
    val dlg = android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar).apply {
      setContentView(ScrollView(this@MainActivity).apply { addView(box) })
      setCanceledOnTouchOutside(true)
      setOnDismissListener {
        if (materialDialog === this) {
          filter.compareOriginal = false; materialDialog = null
          if (foreground && currentTab == "Scene" && sheet.visibility == View.VISIBLE) showTab("Scene")
        }
      }
      window?.apply { setGravity(Gravity.BOTTOM); clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setLayout(MATCH_PARENT, WRAP_CONTENT) }
    }
    fun fill() {
      box.removeAllViews()
      val reg = filter.materialRegistry
      val pinned = reg.favorites(prefs.getStringSet("favoriteMaterials",emptySet()).orEmpty())
      val list = reg.choices(pinned,filter.materialDebug)
      val cur = list.firstOrNull { it.id == filter.materialId }?.id ?: MaterialRegistry.ORIGINAL
      val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
      list.chunked(3).forEach { r ->
        val line = row()
        r.forEach { m ->
          val title = (if (m.id == cur) "● " else "") + (if (m.id in pinned) "★ " else "") + m.name
          line.addView(btn(title) { setMaterial(m.id); fill() }.apply {
            isSelected = m.id == cur
            contentDescription = m.name + if (m.id in pinned) ", favorite" else ""
          },LinearLayout.LayoutParams(0,WRAP_CONTENT,1f))
        }
        repeat(3 - r.size) { line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        grid.addView(line)
      }
      box.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.25).toInt()))
      if (cur != MaterialRegistry.ORIGINAL) {
        val look = reg.resolve(cur,filter.materialDebug)
        addComparison(box)
        if (look.status == "ship") {
          box.addView(btn(if (cur in pinned) "Remove ${look.name} from favorites" else "Favorite ${look.name}") {
            val updated = if (cur in pinned) pinned - cur else pinned + cur
            prefs.edit().putStringSet("favoriteMaterials",reg.favorites(updated)).apply()
            fill()
          })
        }
        if (look.surface != null) {
          val canChange = FrameMetaBox.verifyFrames && arOn && !outputActive()
          box.addView(toggle("Surface detail",filter.surfaceDetail) {
            filter.surfaceDetail = it
            prefs.edit().putBoolean("verifiedSurfaceDetail",it).apply()
          }.apply { isEnabled = canChange })
          val note = label("")
          val refresh = object : Runnable {
            override fun run() {
              if (materialDialog !== dlg || !note.isAttachedToWindow) return
              note.text = when {
                outputActive() -> "Detail settings are locked during recording or streaming."
                !arOn -> "Screen detail · use rear Perspective for depth."
                !FrameMetaBox.verifyFrames -> "Screen detail · camera timestamp verification pending."
                filter.materialStatus.isNotEmpty() -> filter.materialStatus
                else -> filter.detailStatus
              }
              note.postDelayed(this,500)
            }
          }
          box.addView(note)
          note.post(refresh)
        }
        box.addView(slider("Strength (1.00 = tuned)", 0f, 2f, filter.materialAmt) { a ->
          filter.materialAmt = MaterialAmt.clamp(a); prefs.edit().putFloat(MaterialAmt.prefKey(cur), filter.materialAmt).apply()
        })
        val ends = row()
        ends.addView(label("Subtle"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        ends.addView(label("Tuned").apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        ends.addView(label("Extreme").apply { gravity = Gravity.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(ends)
        box.addView(btn("Reset strength to 1.00") { filter.materialAmt = MaterialAmt.DEFAULT; prefs.edit().remove(MaterialAmt.prefKey(cur)).apply(); fill() })
        // Material Size: one global log slider (0.25x..4x) right under Strength; hidden for Original (the whole block is inside the non-Original branch)
        box.addView(sizeSlider())
        val sizeEnds = row()
        sizeEnds.addView(label("Tiny"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        sizeEnds.addView(label("Default").apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        sizeEnds.addView(label("Huge").apply { gravity = Gravity.END }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(sizeEnds)
        box.addView(btn("Reset size to 1.00x") { filter.materialSize = MaterialSize.DEFAULT; prefs.edit().remove(MaterialSize.PREF).apply(); fill() })
      }
      box.addView(btn("✕ Close") { dlg.dismiss() })
    }
    materialDialog = dlg
    fill(); dlg.show()
    // Keep the camera visible while comparing. The controls scroll independently below it.
    dlg.window?.setLayout(MATCH_PARENT,(resources.displayMetrics.heightPixels * .56f).toInt())
  }

  /** Material Size slider: position t 0..1 maps to size = 2^(4t - 2). Moving it only updates a uniform (no recompile) and persists the global value. */
  private fun sizeSlider(): View {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 6, 0, 6) }
    val l = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; text = MaterialSize.label(filter.materialSize) }
    val sb = SeekBar(this).apply {
      max = 1000; progress = (MaterialSize.toT(filter.materialSize) * 1000).roundToInt(); minimumHeight = dp(40)
      setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
          if (!fromUser) return
          val v = MaterialSize.fromT(p / 1000f).let { if (kotlin.math.abs(it - 1f) < 0.02f) 1f else it } // snap to the authored 1.00x
          filter.materialSize = v; l.text = MaterialSize.label(v); prefs.edit().putFloat(MaterialSize.PREF, v).apply()
        }
        override fun onStartTrackingTouch(s: SeekBar?) {}
        override fun onStopTrackingTouch(s: SeekBar?) {}
      })
    }
    box.addView(l); box.addView(sb)
    return box
  }

  private fun cycleStrip() { stripMode = FramePalette.nextStrip(stripMode); prefs.edit().putString("stripMode", stripMode.name).apply(); applyFrame() }

  private fun applyFrame() {
    frameUi.setLook(frameIdx, stripMode)
    val id = sceneStyle.frameId ?: return
    val i = matIdx(id)
    frameUi.stripBtn.label = "Color"
    frameUi.stripBtn.stripColor = if (i == 0) 0xFFF4E8DD.toInt() else MaterialColor.PALETTES.getValue(id)[i] or (0xFF shl 24)
    frameUi.stripBtn.contentDescription = "Material color: ${MaterialColor.label(id, i)}, tap for next, long-press for looks"
    frameUi.stripBtn.invalidate()
  }

  private fun vfConfig() = VConfig(stabilityMs = (stabSec * 1000).toLong(), revealMs = (revealSec * 1000).toLong(), finalScale = sceneScale, safeDeg = holdDeg, limitDeg = holdDeg + 10f, primaryIsLocal = sceneModel == SceneModel.PROCEDURAL || sceneStyle.frameId != null)
  private fun applyVf() = vf.setConfig(vfConfig(), sceneStyle)

  /** Load this style's saved frame tuning (defaults if none) and push it to the compositor. Photo styles only. */
  private fun loadTune() {
    val id = sceneStyle.frameId ?: return
    tune = FrameTune.loadFrom(id) { k, d -> prefs.getFloat(k, d) }
    pushTune()
  }
  private fun pushTune() {
    glass.frameOuterBlur = tune.outerBlur; glass.frameEdgeBlur = tune.edgeBlur; glass.hue = tune.hue; glass.sat = tune.sat
    glass.light = tune.light; glass.tintStrength = tune.tint; glass.moveStrength = tune.move
  }
  /** Slider moved: applies to the live compositor immediately (no rescan) and persists per frame id. */
  private fun tuneChanged(t: FrameTune) {
    tune = t; pushTune()
    sceneStyle.frameId?.let { id -> prefs.edit().also { e -> t.saveTo(id) { k, v -> e.putFloat(k, v) } }.apply() }
  }
  private fun resetTune() {
    sceneStyle.frameId?.let { id -> prefs.edit().also { e -> FrameTune.keys(id).forEach { e.remove(it) } }.apply() }
    tune = FrameTune(); pushTune()
  }

  /** Switch the surround style (rail long-press or Scene tab). Never touches the camera or recording; photo to photo is immediate. */
  private fun chooseStyle(st: SceneStyle) {
    sceneStyle = st; prefs.edit().putString("sceneStyle", st.name).apply()
    loadTune(); applyVf(); applyFrame()
    if (sheet.visibility == View.VISIBLE && currentTab == "Scene") showTab("Scene")
  }

  private fun showFramePicker() {
    val styles = SceneStyle.PICKER
    AlertDialog.Builder(this).setTitle("Frame")
      .setSingleChoiceItems(styles.map { it.label }.toTypedArray(), styles.indexOf(sceneStyle)) { d, i -> chooseStyle(styles[i]); d.dismiss() }
      .setNegativeButton("Cancel", null).show()
  }

  /** Secondary panel. Opening it never touches the camera session. */
  private fun setSheet(open: Boolean) {
    sheet.visibility = if (open) View.VISIBLE else View.GONE
    if (open) showTab(currentTab)
    if (Build.VERSION.SDK_INT >= 33) {
      if (open && sheetBack == null) {
        val cb = OnBackInvokedCallback { setSheet(false) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb); sheetBack = cb
      } else if (!open) (sheetBack as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it); sheetBack = null }
    }
  }

  private fun showTab(t: String) {
    currentTab = t
    panel.removeAllViews()
    when (t) {
      "Look" -> {
        panel.addView(slider("Intensity (0 = bypass)", 0f, 1f, intensity) { intensity = it; prefs.edit().putFloat("intensity", it).apply(); pushLook() })
        Look.PARAMS.forEachIndexed { i, p ->
          if (p.key == "cadence" || p.key == "speed") return@forEachIndexed // Motion tab / Saved-speed button
          panel.addView(slider(p.label, p.min, p.max, values[i]) { x ->
            values = values.copyOf().also { it[i] = x }; pushLook()
          })
        }
        panel.addView(btn("Reset to Natural") { selectPreset(Look.NATURAL); intensity = 1f; prefs.edit().putFloat("intensity", 1f).apply(); pushLook(); showTab("Look") })
        panel.addView(toggle("Black & White (picture + frame; colours stay saved)", mono) { mono = it; finish.mono = it; prefs.edit().putBoolean("bw", it).apply() })
        panel.addView(TextView(this).apply {
          setTextColor(Color.LTGRAY); textSize = 11f
          text = "Drag on the picture to move the focus band."
        })
      }
      "Motion" -> {
        val cur = if (filter.motionBypass) 0f else values[Look.idx("cadence")]
        val r = row()
        Cadence.PRESETS.forEach { (name, fps) ->
          val live = name == Cadence.LIVE
          val on = slowRate <= 0f && (if (live) tempoLive && !filter.motionBypass else !tempoLive && (cur == fps || (fps == 0f && cur >= 30f)))
          r.addView(btn((if (on) "✓ " else "") + name) { setCadence(fps, live); showTab("Motion") })
        }
        SlowMotion.PRESETS.forEach { (name, rate) ->
          val on = slowRate == rate && !filter.motionBypass
          r.addView(btn((if (on) "✓ " else "") + name) { setSlow(rate); showTab("Motion") })
        }
        panel.addView(HorizontalScrollView(this).apply { addView(r) })
        panel.addView(toggle("Anticipation hold + 1.5x catch-up (Extreme 8 Live; off = plain 8 fps)", anticipate) {
          anticipate = it; prefs.edit().putBoolean("anticipate", it).apply(); pushLook(); showTab("Motion")
        })
        if (tempoLive && anticipate) panel.addView(label("Extreme 8 Live shows the picture ~150 ms late (frozen 250 ms before a movement, then 1.5x catch-up); " +
          "the microphone stays live, so audio runs ahead of the picture."))
        if (slowRate > 0f) {
          panel.addView(btn("Slow now (start a buffered burst)") { filter.slowForce = true })
          panel.addView(label("Slow ${(slowRate * 100).roundToInt()}% = people slowed down, 8 new images per playback second (hold/repeat, no smoothing). " +
            "SAVED VIDEO: recorded at ${"%.1f".format(SlowMotion.recordFps(slowRate))} source images/s, then retimed: a 6 s clip saves as ${"%.0f".format(6 / slowRate)} s, " +
            "voice stretched without pitch change (voice setting applied once). Photo stays an instant still. Don't change motion while recording. " +
            "LIVE PREVIEW / STREAM = BUFFERED EFFECT, not real time: on detected movement (or Slow now) the picture runs up to 2 s behind, then cuts back to now at rest " +
            "(or skips ahead if there is no rest). The microphone stays live, so audio runs ahead of the picture during a burst. Camera, motion sensors and depth keep native speed."))
          if (filter.slowStatus.isNotEmpty()) panel.addView(label(filter.slowStatus))
        }
        panel.addView(label("Motion cadence = how many NEW images per second you see. Output stays 30 fps with fresh timestamps; " +
          "held images repeat. Real time and your voice are never sped up or delayed. 15 and 10 give the most even rhythm; " +
          "20/12/8 alternate hold lengths on a 30 fps stream. Move quickly and use bright light — a short shutter makes it crisper " +
          "(shutter control not wired yet; the phone's auto exposure is in charge)."))
        panel.addView(label(motionDiag()))
        panel.addView(btn("Refresh counters") { showTab("Motion") })
      }
      "Voice" -> {
        val v = voice
        panel.addView(btn(if (voiceOn) "✓ Miniature Voice ON (tap = bypass)" else "Miniature Voice OFF (tap to enable)") {
          voiceOn = !voiceOn; pushVoice(); showTab("Voice")
        })
        val mr = row()
        mr.addView(btn((if (!voiceSpeech) "✓ " else "") + "Miniature (octaves)") { voiceSpeech = false; pushVoice(); showTab("Voice") })
        mr.addView(btn((if (voiceSpeech) "✓ " else "") + "Speech-friendly (semitones)") { voiceSpeech = true; pushVoice(); showTab("Voice") })
        panel.addView(mr)
        val (mn, mx) = if (voiceSpeech) VoiceMath.SEMI_MIN to VoiceMath.SEMI_MAX else VoiceMath.OCT_MIN to VoiceMath.OCT_MAX
        val lbl = label(VoiceMath.label(voiceSpeech, voiceValue())).apply { setTextColor(Color.WHITE); textSize = 15f }
        panel.addView(lbl)
        val sb = SeekBar(this).apply {
          max = ((mx - mn) / VoiceMath.STEP).roundToInt()
          progress = ((voiceValue() - mn) / VoiceMath.STEP).roundToInt()
          minimumHeight = dp(40)
          setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
              if (!fromUser) return
              val x = mn + p * VoiceMath.STEP
              if (voiceSpeech) voiceSemi = x else voiceOct = x
              lbl.text = VoiceMath.label(voiceSpeech, x); pushVoice()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
          })
        }
        panel.addView(sb)
        panel.addView(label(
          "⚠ Extreme pitch. +4 oct makes every frequency ×16 (150 Hz voice → 2.4 kHz); at +6 only sound below ~375 Hz survives. " +
          "Speech may be shrill or unintelligible. No speaker monitoring — check with headphones at LOW volume. " +
          "Affects recording and LIVE audio; video and motion cadence are independent.\n" +
          "Bench test (PC, same DSP): a speech recognizer understood 0 words at +3…+6 oct and 100% at Speech-friendly +4 st."))
        panel.addView(label(when {
          v == null -> "Voice DSP: not ready (camera/mic not started)"
          v.failed && voiceOn -> "⛔ Voice DSP FAILED — audio is MUTED. Turn Miniature Voice OFF to send your normal mic."
          v.failed -> "Voice DSP unavailable (${NativeTransposer.loadError?.message ?: "error"}); normal mic in use."
          else -> "DSP latency ${"%.0f".format(v.latencyMs)} ms (always applied, so bypass never jumps) · load ${"%.0f".format(v.load * 100)}% of real time"
        }))
        panel.addView(btn("Run tone self-test (~10 s)") {
          val epoch = capture.epoch
          voiceTestResult = "Running…"; showTab("Voice")
          Thread {
            val r = runCatching { VoiceSelfTest.run() }.getOrElse { "FAIL: ${it.message}" }
            android.util.Log.i("LBFVoiceTest", r)
            main.post {
              if (capture.accepts(epoch)) {
                voiceTestResult = r
                if (currentTab == "Voice") showTab("Voice")
              }
            }
          }.start()
        })
        if (voiceTestResult.isNotEmpty()) panel.addView(label(voiceTestResult))
      }
      "Scene" -> {
        panel.addView(toggle("Normal camera (bypass viewfinder, no frosted reveal)", vf.bypass) { vf.setBypass(it); if (it) toast("Viewfinder bypassed: photo works immediately") })
        panel.addView(label("Surround model (runs on this phone; falls back to Procedural if it fails or takes > 30 s)"))
        val mr = row()
        SceneModel.values().forEach { m ->
          mr.addView(btn((if (m == sceneModel) "✓ " else "") + m.label) {
            sceneModel = m; prefs.edit().putString("sceneModel", m.name).apply()
            vf.useSource(sourceFor(m), vfConfig()); showTab("Scene")
          })
        }
        panel.addView(HorizontalScrollView(this).apply { addView(mr) })
        val spec = when (sceneModel) { SceneModel.SMALL -> Models.SMALL; SceneModel.LARGE -> Models.LARGE; else -> null }
        if (spec != null) {
          val st = label("${spec.label}: ${models.status(spec)}")
          panel.addView(st)
          val stamp = session
          fun tick() { if (foreground && stamp == session && models.downloading) main.postDelayed({ if (foreground && stamp == session && st.isAttachedToWindow) { st.text = "${spec.label}: ${models.status(spec)}"; tick() } }, 1000) }
          tick()
          if (!models.installed(spec)) {
            panel.addView(btn(if (models.downloading) "Cancel download" else "Download / resume" + if (spec.wifiOnly) " (Wi-Fi only)" else "") {
              if (models.downloading) models.cancel()
              else models.download(spec) { if (foreground && stamp == session && currentTab == "Scene") showTab("Scene"); onModelReady() }
              showTab("Scene")
            })
          }
          if (sceneModel == SceneModel.LARGE) panel.addView(label("Large is download-only in 0.5.0: the SD 1.5 pipeline is not wired yet, so it uses Procedural."))
        }
        panel.addView(btn("Material: ${materialName(filter.materialId)}  (tap for looks + strength)") { chooseMaterial() })
        if (filter.materialStatus.isNotEmpty()) panel.addView(label(filter.materialStatus))
        panel.addView(btn("Light strip: ${stripMode.name.lowercase()}  (tap to change)") { cycleStrip(); showTab("Scene") })
        if (sceneStyle.frameId != null) panel.addView(btn("Material color: reset to original") { val id = sceneStyle.frameId!!; prefs.edit().putInt(MaterialColor.prefKey(id), 0).apply(); vf.setMaterial(id, 0); applyFrame() })
        val sr = row()
        SceneStyle.PICKER.forEach { st ->
          sr.addView(btn((if (st == sceneStyle) "✓ " else "") + st.label) { chooseStyle(st) })
        }
        panel.addView(HorizontalScrollView(this).apply { addView(sr) })
        if (sceneStyle.frameId != null) {
          panel.addView(label("Frame: ${sceneStyle.label} (live, saved per frame)"))
          panel.addView(slider("Outer blur", 0f, 1f, tune.outerBlur) { tuneChanged(tune.copy(outerBlur = it)) })
          panel.addView(slider("Aperture-edge blur", 0f, 1f, tune.edgeBlur) { tuneChanged(tune.copy(edgeBlur = it)) })
          panel.addView(slider("Hue °", -180f, 180f, tune.hue) { tuneChanged(tune.copy(hue = it)) })
          panel.addView(slider("Saturation", 0f, 2f, tune.sat) { tuneChanged(tune.copy(sat = it)) })
          panel.addView(slider("Lightness", -0.5f, 0.5f, tune.light) { tuneChanged(tune.copy(light = it)) })
          panel.addView(slider("Tint strength", 0f, 1f, tune.tint) { tuneChanged(tune.copy(tint = it)) })
          panel.addView(slider("Movement strength", 0f, 1.5f, tune.move) { tuneChanged(tune.copy(move = it)) })
          val fr = row()
          fr.addView(btn("Recenter") { glass.recenter() })
          fr.addView(btn("Reset this frame") { resetTune(); showTab("Scene") })
          panel.addView(HorizontalScrollView(this).apply { addView(fr) })
          panel.addView(toggle("Frame blur (debug)", glass.frameBlurOn) { glass.frameBlurOn = it })
          panel.addView(toggle("Tilt-shift (debug)", !filter.bypass) { filter.bypass = !it })
          panel.addView(label("Depth (layer zoom, wall, shadow)"))
          panel.addView(toggle("Depth layers (off = old rigid zoom)", glass.depthOn) { glass.depthOn = it; prefs.edit().putBoolean("depthLayers", it).apply() })
          fun dpSet(n: DepthParams) { glass.dp = n; prefs.edit().also { e -> n.saveTo { k, v -> e.putFloat(k, v) } }.apply() }
          panel.addView(slider("Camera start scale", 1f, 1.8f, glass.dp.camStart) { dpSet(glass.dp.copy(camStart = it)) })
          panel.addView(slider("Rim start scale", 1f, 1.25f, glass.dp.rimStart) { dpSet(glass.dp.copy(rimStart = it)) })
          panel.addView(slider("Camera delay ms", 0f, 300f, glass.dp.camDelayMs) { dpSet(glass.dp.copy(camDelayMs = it)) })
          panel.addView(slider("Camera zoom ms", 300f, 1600f, glass.dp.camDurMs) { dpSet(glass.dp.copy(camDurMs = it)) })
          panel.addView(slider("Inner wall depth", 0f, 0.15f, glass.dp.wallDepth) { dpSet(glass.dp.copy(wallDepth = it)) })
          panel.addView(slider("Contact shadow", 0f, 0.85f, glass.dp.contact) { dpSet(glass.dp.copy(contact = it)) })
          panel.addView(slider("Aperture vignette", 0f, 0.75f, glass.dp.vignette) { dpSet(glass.dp.copy(vignette = it)) })
          panel.addView(slider("Camera edge blur px", 0f, 48f, glass.dp.edgeBlurPx) { dpSet(glass.dp.copy(edgeBlurPx = it)) })
          panel.addView(slider("Rim defocus px", 0f, 24f, glass.dp.rimDefocusPx) { dpSet(glass.dp.copy(rimDefocusPx = it)) })
        }
        panel.addView(slider("Reveal duration s", 3f, 12f, revealSec) { revealSec = it; prefs.edit().putFloat("revealSec", it).apply(); applyVf() })
        panel.addView(slider("Final scene scale (live area)", 0.45f, 0.85f, sceneScale) { sceneScale = it; prefs.edit().putFloat("sceneScale", it).apply(); applyVf() })
        panel.addView(slider("Stability window s", 1f, 5f, stabSec) { stabSec = it; prefs.edit().putFloat("stabSec", it).apply(); applyVf() })
        panel.addView(slider("Safe hold angle °", 5f, 30f, holdDeg) { holdDeg = it; prefs.edit().putFloat("holdDeg", it).apply(); applyVf() })
        panel.addView(slider("Depth effect", 0f, 1f, depthAmt) { depthAmt = it; glass.depth = it; prefs.edit().putFloat("depthAmt", it).apply() })
        panel.addView(btn("Re-scan now") { vf.rescan() })
        panel.addView(label("Starts frosted, waits for a steady phone, prepares an offline surround, then pulls back automatically. " +
          "Once revealed, aim anywhere inside the safe angle: the surround shifts with depth; past it the view blurs out, then rescans. Photo unlocks when the scene is focused; recording is always available.\n" + vf.debug()))
        panel.addView(btn("Refresh") { showTab("Scene") })
      }
      "Camera" -> {
        val c = cam
        if (c == null) {
          panel.addView(label(if (arOn) "ARCore camera is active (Perspective): zoom, AE/WB lock, AF toggle, stabilise and lens choice belong to the normal camera and are unavailable. Turn Perspective off in the Diag tab to get them back." else "Camera not ready"))
          return
        }
        val zr = runCatching { c.getZoomRange() }.getOrNull()
        if (zr != null && zr.upper > zr.lower) panel.addView(slider("Zoom", zr.lower, zr.upper, runCatching { c.getZoom() }.getOrDefault(1f)) { c.setZoom(it) })
        val r = row()
        r.addView(toggle("AF", c.isAutoFocusEnabled()) { if (it) c.enableAutoFocus() else c.disableAutoFocus() })
        r.addView(toggle("AE lock", c.isExposureLockEnabled()) { if (it) c.enableExposureLock() else c.disableExposureLock() })
        r.addView(toggle("WB lock", c.isWhiteBalanceLockEnabled()) { if (it) c.enableWhiteBalanceLock() else c.disableWhiteBalanceLock() })
        r.addView(toggle("Stabilize", c.isVideoStabilizationEnabled()) { if (it) c.enableVideoStabilization() else c.disableVideoStabilization() })
        panel.addView(r)
        val ids = runCatching { c.camerasAvailable().toList() }.getOrDefault(emptyList())
        if (ids.size > 1) {
          val lr = row()
          ids.forEach { id -> lr.addView(btn("Lens $id") { openLens(id) }) }
          panel.addView(lr)
        }
        panel.addView(label("Unsupported controls fail quietly; shader Exposure EV in Look always works."))
      }
      "Presets" -> {
        allPresets().keys.forEach { n -> panel.addView(btn((if (n == presetName) "✓ " else "") + n) { selectPreset(n) }) }
        val r = row()
        r.addView(btn("Save as…") { askName { n -> saveCustom(n, values); selectPreset(n) } })
        r.addView(btn("Reset") { selectPreset(presetName) })
        r.addView(btn(if (locked) "Unlock" else "Lock") { locked = !locked; showTab("Presets") })
        panel.addView(r)
        val r2 = row()
        r2.addView(btn("Copy JSON") {
          (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("preset", Look.toJson(presetName, values)))
          toast("Preset copied")
        })
        r2.addView(btn("Paste JSON") {
          val txt = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
          try { val (n, v) = Look.fromJson(txt); saveCustom(n, v); selectPreset(n); toast("Imported $n") }
          catch (e: Exception) { toast("Not a valid preset: ${e.message}") }
        })
        panel.addView(r2)
      }
      "Output" -> {
        profiles.forEachIndexed { i, p -> panel.addView(btn((if (i == profileIdx) "✓ " else "") + p.name + "  ${p.bitrate / 1000} kbps") { changeProfile(i); showTab("Output") }) }
        panel.addView(label("LIVE sends to the RTMPS endpoint you type. It is not proof of public TikTok LIVE — confirm in TikTok LIVE Center."))
      }
      "Diag" -> {
        panel.addView(label(diag()))
        panel.addView(label("Miniature Perspective (experimental; needs ARCore + a depth-capable back camera). Off = the original camera exactly."))
        val pr = row()
        pr.addView(btn(if (PerspectiveFlags.enabled) "✓ Perspective: ON" else "Perspective: off") { setPerspective(!PerspectiveFlags.enabled); showTab("Diag") })
        pr.addView(btn("Debug: ${PerspectiveFlags.debugView.name}") {
          val v = DebugView.values(); PerspectiveFlags.debugView = v[(PerspectiveFlags.debugView.ordinal + 1) % v.size]; showTab("Diag")
        })
        panel.addView(pr)
        val pf = row()
        pf.addView(toggle("Depth focus", PerspectiveFlags.depthFocus) { PerspectiveFlags.depthFocus = it; prefs.edit().putBoolean("mpDepthFocus", it).apply() })
        pf.addView(toggle("Depth mesh", PerspectiveFlags.depthMesh) { PerspectiveFlags.depthMesh = it; prefs.edit().putBoolean("mpDepthMesh", it).apply() })
        pf.addView(toggle("Virtual lift", PerspectiveFlags.virtualLift) { PerspectiveFlags.virtualLift = it; prefs.edit().putBoolean("mpVirtualLift", it).apply() })
        pf.addView(toggle("Top-down log", PerspectiveFlags.debugLog) { PerspectiveFlags.debugLog = it; prefs.edit().putBoolean("mpDebugLog", it).apply() })
        panel.addView(pf)
        val pg = row() // second row: three toggles per row fit a phone width
        pg.addView(toggle("Textures 3D", PerspectiveFlags.surfaceMaterials) { PerspectiveFlags.surfaceMaterials = it; prefs.edit().putBoolean("mpSurfaceMaterials", it).apply() })
        pg.addView(toggle("Surface cache", PerspectiveFlags.surfaceCache) { PerspectiveFlags.surfaceCache = it; prefs.edit().putBoolean("mpSurfaceCache", it).apply() })
        panel.addView(pg)
        panel.addView(btn("Refresh") { showTab("Diag") })
      }
    }
    if (locked && t == "Look") for (i in 0 until panel.childCount) panel.getChildAt(i).isEnabled = false
  }

  private fun motionDiag(): String {
    val st = filter.stats
    return (if (filter.tempoStatus.isNotEmpty()) "Tempo: ${filter.tempoStatus}\n" else "") + "Output ticks: ${"%.1f".format(st.ticksPerSec)}/s  (capture ≈ output, 30 fps camera)\n" +
      "Unique images: ${"%.1f".format(st.uniquePerSec)}/s   Intentional holds: ${"%.1f".format(st.heldPerSec)}/s\n" +
      "Accidental cadence misses (no camera frame in slot): ${st.misses}"
  }

  private fun diag(): String {
    val c = cam
    return buildString {
      appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL}  Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
      appendLine("Profile: ${profiles[profileIdx].name}")
      appendLine(motionDiag())
      appendLine("Material: ${filter.materialCounters.ifEmpty { "original" }}${if (filter.materialStatus.isNotEmpty()) "  [${filter.materialStatus}]" else ""}")
      appendLine("Render CPU-submit: ${"%.2f".format(filter.renderMs)} ms")
      appendLine("Camera ids: ${runCatching { c?.camerasAvailable()?.joinToString() }.getOrNull()}")
      appendLine("Zoom range: ${runCatching { c?.getZoomRange() }.getOrNull()}")
      appendLine("Thermal status: $thermal")
      basis?.let { appendLine("Camera: ${it.lens}, sensor ${it.sensorOrientation ?: "AR"}°, display ${it.displayRotation}, ${it.bufferWidth}×${it.bufferHeight} → ${it.encoderRotation}°, mirror ${it.mirror}") }
      appendLine(perspectiveLine())
      if (PerspectiveFlags.enabled && PerspectiveFlags.meshOn) appendLine("Mesh: ${stage.status}")
      appendLine("Top-down: ${topDown.debugLine()}")
      appendLine("Voice: ${if (voiceOn) VoiceMath.label(voiceSpeech, voiceValue()) else "off"} · latency ${"%.0f".format(voice?.latencyMs ?: 0f)} ms · load ${"%.0f".format((voice?.load ?: 0f) * 100)}%${if (voice?.failed == true) " · FAILED" else ""}")
      appendLine("Net: $net $netDetail")
      appendLine("Mic: ${if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "granted" else "denied"}")
    }
  }

  private fun pickPreset() {
    val names = allPresets().keys.toTypedArray()
    AlertDialog.Builder(this).setTitle("Preset").setItems(names) { _, i -> selectPreset(names[i]) }.show()
  }

  private fun askName(done: (String) -> Unit) {
    val e = EditText(this).apply { setText("$presetName copy"); setSingleLine() }
    AlertDialog.Builder(this).setTitle("Preset name").setView(e).setNegativeButton("Cancel", null)
      .setPositiveButton("Save") { _, _ -> e.text.toString().trim().take(40).takeIf { it.isNotEmpty() }?.let(done) }.show()
  }

  private fun setClean(on: Boolean) {
    clean = on
    chrome.forEach { it.visibility = if (on || it === sheet) View.GONE else View.VISIBLE }
    frameUi.setChromeVisible(!on)
    if (on) setSheet(false)
    guides.hideAll = on; guides.invalidate()
    if (Build.VERSION.SDK_INT >= 33) {
      if (on) {
        val cb = OnBackInvokedCallback { setClean(false) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb); backCb = cb
      } else (backCb as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it); backCb = null }
    }
  }

  @Deprecated("pre-33 back handling")
  override fun onBackPressed() { if (::gallery.isInitialized && gallery.onBack()) return; if (::universe.isInitialized && universe.onBack()) return; if (::sheet.isInitialized && sheet.visibility == View.VISIBLE) { setSheet(false); return }; if (clean) setClean(false) else @Suppress("DEPRECATION") super.onBackPressed() }

  private fun onThermal(s: Int) {
    thermal = s
    filter.thermalStatus = s
    heat = CaptureHeat(s)
    stage.thermal = heat.warm
    if (heat.critical) {
      stream?.let { if (it.isRecording) toggleRecord() }
      if (!userStopped || outputActive()) stopLive("Stopped: phone too hot")
    }
  }

  private fun tick() {
    checkReadiness()
    if (!capture.active) return
    val s = stream
    if (!waitingFrames && glass.frames > 0) { if (frost.visibility == View.VISIBLE && frost.alpha == 1f) frost.animate().alpha(0f).setDuration(250).withEndAction { frost.visibility = View.GONE }.start() }
    else if (frost.visibility != View.VISIBLE || frost.alpha != 1f) { frost.animate().cancel(); frost.alpha = 1f; frost.visibility = View.VISIBLE }
    frameUi.setPhotoReady(vf.photoNotReadyReason() == null)
    frameUi.setRecording(s?.isRecording == true, ((SystemClock.elapsedRealtime() - recStart) / 1000).toInt())
    val rec = if (s?.isRecording == true) " ● REC ${(SystemClock.elapsedRealtime() - recStart) / 1000}s" else ""
    val live = when (net) {
      Net.IDLE -> if (netDetail.isNotEmpty()) " · $netDetail" else ""
      else -> " · ${net.name} ${if (net == Net.SENDING) "${bitrate / 1000} kbps " else ""}$netDetail"
    }
    val hot = when {
      heat.severe -> " · 🔥 HOT — lower profile"
      heat.warm -> " · warm"
      else -> ""
    }
    val st = filter.stats
    val vfail = if (voiceOn && voice?.failed == true) " · ⛔ VOICE DSP FAILED — MUTED" else ""
    val vs = vf.statusText().let { if (it.isEmpty()) "" else "$it · " }
    status.text = "$vs${profiles[profileIdx].name}$vfail · out ${"%.0f".format(st.ticksPerSec)} · unique ${"%.0f".format(st.uniquePerSec)} fps${if (filter.tempoStatus.isNotEmpty()) " · ${filter.tempoStatus} · picture delayed — audio live" else ""}${if (filter.slowStatus.isNotEmpty()) " · ${filter.slowStatus} · buffered effect, not real time" else ""}${if (filter.bypass) " · RAW" else ""}${if (filter.materialStatus.isNotEmpty()) " · ${filter.materialStatus}" else ""}$rec$live$hot"
  }

  override fun onPause() {
    foreground = false
    session++
    materialDialog?.dismiss()
    filter.compareOriginal = false
    surface.holder.removeCallback(preview)
    surfaceReady = false
    thermalListener?.let { power.removeThermalStatusListener(it) }
    thermalListener = null
    frameUi.setAnimating(false)
    if (::universe.isInitialized) universe.pauseWeb()
    if (::updater.isInitialized) updater.onPause()
    // Preserve completed exports. Never auto-resume an output or a reconnect.
    stream?.let { if (it.isRecording) toggleRecord() }
    if (!userStopped || outputActive()) stopLive("Stopped: app left foreground")
    synchronizeCapture()
    main.removeCallbacksAndMessages(null)
    super.onPause()
  }

  override fun onResume() {
    super.onResume()
    if (foreground) return
    foreground = true
    val stamp = ++session
    thermalListener = PowerManager.OnThermalStatusChangedListener {
      if (foreground && stamp == session) onThermal(it)
    }.also { power.addThermalStatusListener(mainExecutor, it) }
    if (Build.VERSION.SDK_INT >= 30) onThermal(power.currentThermalStatus)
    surface.holder.addCallback(preview)
    refreshSurface(surface.holder)
    if (::updater.isInitialized) updater.onResume()
    if (::universe.isInitialized && !gallery.isOpen) universe.resumeWeb(false)
    frameUi.setAnimating(true)
  }

  override fun onDestroy() {
    foreground = false
    capture.update(false, false, false)
    main.removeCallbacksAndMessages(null)
    // The dedicated completion handler remains alive through configuration changes.
    releaseWorker.shutdown()
    super.onDestroy()
  }

  // ------------------------------------------------------------------ small view helpers

  private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
  private fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.LTGRAY); textSize = 12f; setPadding(0, 8, 0, 8) }
  private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
    text = t; isAllCaps = false; minHeight = dp(48); minimumHeight = dp(48); setOnClickListener { onClick() }
  }
  private fun toggle(t: String, initial: Boolean, set: (Boolean) -> Unit): Button {
    var on = initial
    return btn("") {}.apply {
      fun paint() { text = (if (on) "✓ " else "") + t }
      paint(); setOnClickListener { on = !on; runCatching { set(on) }; paint() }
    }
  }
  private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

  private fun slider(name: String, min: Float, max: Float, value: Float, set: (Float) -> Unit): View {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 6, 0, 6) }
    val l = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f }
    fun fmt(x: Float) { l.text = "$name: ${"%.2f".format(x)}" }
    fmt(value)
    val sb = SeekBar(this).apply {
      this.max = 1000
      progress = (((value - min) / (max - min)) * 1000).roundToInt()
      minimumHeight = dp(40)
      setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
          if (!fromUser || locked) return
          val x = min + (max - min) * p / 1000f
          fmt(x); set(x)
        }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
      })
    }
    box.addView(l); box.addView(sb)
    return box
  }

  private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

  /** Keeps the preview exactly 9:16 so what you see (and the guides) match the encoded frame. */
  private class AspectFrame(c: Context) : FrameLayout(c) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
      val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
      val (fw, fh) = if (w * 16 <= h * 9) w to w * 16 / 9 else h * 9 / 16 to h
      super.onMeasure(MeasureSpec.makeMeasureSpec(fw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fh, MeasureSpec.EXACTLY))
    }
  }

  /** Guides are Android overlay paths. No overlay pixels enter a camera or encoder texture. */
  private inner class GuideView(c: Context) : View(c) {
    var show = true
    var hideAll = false
    private val line = Paint().apply { color = 0xCCFFD400.toInt(); strokeWidth = 4f; style = Paint.Style.STROKE; isAntiAlias = true }
    private val soft = Paint(line).apply { color = 0x66FFD400; strokeWidth = 2f }
    private val path = android.graphics.Path()
    private val point = FloatArray(2)
    private var view: FrameMapping? = null
    private var band: FloatArray? = null
    private var dragging = false

    fun update(frame: FrameMapping?, params: FloatArray?) {
      view = frame
      band = params
      if (frame == null) dragging = false
      invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      val m = view ?: return
      val p = band ?: return
      if (!show || hideAll || filter.bypass) return
      val vp = m.window(width,height)
      val angle = Math.toRadians(p[Look.idx("angle")].toDouble())
      val ca = cos(angle).toFloat()
      val sa = sin(angle).toFloat()
      val cy = p[Look.idx("focusY")]
      val half = p[Look.idx("focusWidth")] * .5f
      val feather = p[Look.idx("feather")]
      for (edge in 0..3) {
        val off = (if (edge % 2 == 0) 1 else -1) * (half + if (edge >= 2) feather else 0f)
        path.rewind()
        var segment = false
        // Sample in the exact height units used by both Miniature composite shaders.
        for (i in -128..128) {
          val along = i / 120f
          val x = .5f + (ca * along - sa * off) / m.aspect
          val y = cy + sa * along + ca * off
          if (!m.toOutput(x,y,point)) { segment = false; continue }
          val u = vp.left + point[0] * vp.width
          val v = vp.top + point[1] * vp.height
          if (segment) path.lineTo(u,v) else path.moveTo(u,v)
          segment = true
        }
        canvas.drawPath(path, if (edge < 2) line else soft)
      }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
      if (ev.actionMasked == MotionEvent.ACTION_CANCEL || ev.actionMasked == MotionEvent.ACTION_UP) {
        val consumed = dragging
        dragging = false
        return consumed
      }
      if (hideAll || locked || filter.bypass) return false
      if (ev.actionMasked != MotionEvent.ACTION_DOWN && !dragging) return false
      if (ev.actionMasked != MotionEvent.ACTION_DOWN && ev.actionMasked != MotionEvent.ACTION_MOVE) return dragging
      val m = view ?: return false
      if (!m.window(width,height).toOutput(ev.x,ev.y,point)) return dragging
      val angle = Math.toRadians((band ?: values)[Look.idx("angle")].toDouble()).toFloat()
      val y = m.focusAt(point[0],point[1],angle,point) ?: return dragging
      dragging = true
      values = values.copyOf().also { it[Look.idx("focusY")] = y }
      pushLook()
      return true
    }
  }
}
