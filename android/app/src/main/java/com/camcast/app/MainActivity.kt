package com.camcast.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.provider.MediaStore
import android.widget.Toast
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SessionDescription
import org.webrtc.SdpObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.RendererCommon

import java.io.File

private val C_DIM = 0xFF8FA3BA.toInt()
private val C_OK = 0xFF2DD4A7.toInt()
private val C_ERR = 0xFFFF4D5E.toInt()
private val C_WARN = 0xFFFFB020.toInt()

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS_ONBOARD = 100
        private const val REQ_PERMS = 101
        private const val REQ_SCREEN = 102
        private const val ROOM_CHARS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    }

    // ---- views ----
    private lateinit var statusPill: TextView
    private lateinit var screenPerm: View
    private lateinit var screenHome: View
    private lateinit var screenCast: View
    private lateinit var screenView: View
    private lateinit var localRender: SurfaceViewRenderer
    private lateinit var remoteRender: SurfaceViewRenderer
    private lateinit var castPh: TextView
    private lateinit var viewPh: TextView
    private lateinit var onAirTxt: TextView
    private lateinit var castIdle: View
    private lateinit var castLive: View
    private lateinit var roomCodeTxt: TextView
    private lateinit var shareInfo: TextView
    private lateinit var castStatus: TextView
    private lateinit var viewStatus: TextView
    private lateinit var viewForm: View
    private lateinit var viewLive: View
    private lateinit var roomInput: EditText
    private lateinit var btnMic: Button
    private lateinit var btnScreen: Button
    private lateinit var btnSound: Button

    // ---- webrtc ----
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var pc: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSender: RtpSender? = null
    private var remoteAudio: AudioTrack? = null
    private var currentCamName: String? = null
    private var isFront = true
    private var micOn = true
    private var soundOn = true

    // ---- screen share ----
    private var screenCapturer: VideoCapturer? = null
    private var sharingScreen = false
    private var pendingScreenData: Intent? = null
    private var screenConn: ServiceConnection? = null

    // ---- session state ----
    private var role: String? = null          // "cast" | "view"
    private var room: String? = null
    private var signal: MqttSignal? = null
    private var started = false
    private var lastOfferSdp = ""
    private var lastRemoteOffer = ""
    private var lastOfferAt = 0L
    private var answeredAt = 0L
    private var offering = false
    private var pendingPublish: Runnable? = null
    private var onAirStart = 0L

    private val handler = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusPill = findViewById(R.id.statusPill)
        screenPerm = findViewById(R.id.screenPerm)
        screenHome = findViewById(R.id.screenHome)
        screenCast = findViewById(R.id.screenCast)
        screenView = findViewById(R.id.screenView)
        localRender = findViewById(R.id.localRender)
        remoteRender = findViewById(R.id.remoteRender)
        castPh = findViewById(R.id.castPh)
        viewPh = findViewById(R.id.viewPh)
        onAirTxt = findViewById(R.id.onAirTxt)
        castIdle = findViewById(R.id.castIdle)
        castLive = findViewById(R.id.castLive)
        roomCodeTxt = findViewById(R.id.roomCodeTxt)
        shareInfo = findViewById(R.id.shareInfo)
        castStatus = findViewById(R.id.castStatus)
        viewStatus = findViewById(R.id.viewStatus)
        viewForm = findViewById(R.id.viewForm)
        viewLive = findViewById(R.id.viewLive)
        roomInput = findViewById(R.id.roomInput)
        btnMic = findViewById(R.id.btnMic)
        btnScreen = findViewById(R.id.btnScreen)
        btnSound = findViewById(R.id.btnSound)

        initRtcStack()

        findViewById<Button>(R.id.btnGoCast).setOnClickListener {
            role = "cast"
            showScreen(screenCast)
        }
        findViewById<Button>(R.id.btnGoView).setOnClickListener {
            role = "view"
            showScreen(screenView)
            roomInput.requestFocus()
        }
        findViewById<TextView>(R.id.backCast).setOnClickListener { backFromCast() }
        findViewById<TextView>(R.id.backView).setOnClickListener { stopViewer() }
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            if (ensureCasterPerms()) startCaster()
        }
        findViewById<Button>(R.id.btnFlip).setOnClickListener { flipCamera() }
        btnMic.setOnClickListener { toggleMic() }
        btnScreen.setOnClickListener { toggleScreenShare() }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareRoom() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopCaster() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener { connectViewer() }
        btnSound.setOnClickListener { toggleSound() }
        findViewById<Button>(R.id.btnLeave).setOnClickListener { stopViewer() }
        findViewById<Button>(R.id.btnShot).setOnClickListener { takeScreenshot() }

        // first-run guided permission setup
        findViewById<Button>(R.id.btnPermAllow).setOnClickListener {
            requestPermissions(neededPermissions(), REQ_PERMS_ONBOARD)
        }
        findViewById<TextView>(R.id.btnPermLater).setOnClickListener {
            prefs().edit().putBoolean("onboarded", true).apply()
            showScreen(screenHome)
        }
        if (needsOnboarding()) showScreen(screenPerm) else showScreen(screenHome)
    }

    override fun onBackPressed() {
        when {
            screenPerm.visibility == View.VISIBLE -> showScreen(screenHome)
            screenCast.visibility == View.VISIBLE -> backFromCast()
            screenView.visibility == View.VISIBLE -> stopViewer()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        teardownSession()
        runCatching { localRender.release() }
        runCatching { remoteRender.release() }
        runCatching { surfaceHelper?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { eglBase?.release() }
    }

    // ------------------------------------------------------------ rtc setup
    private fun initRtcStack() {
        val egl = EglBase.create()
        eglBase = egl
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        val encoder = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoder = DefaultVideoDecoderFactory(egl.eglBaseContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(decoder)
            .createPeerConnectionFactory()
        surfaceHelper = SurfaceTextureHelper.create("CaptureThread", egl.eglBaseContext)

        localRender.init(egl.eglBaseContext, null)
        localRender.setMirror(true)
        localRender.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        localRender.setEnableHardwareScaler(true)
        remoteRender.init(egl.eglBaseContext, null)
        remoteRender.setMirror(false)
        remoteRender.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        remoteRender.setEnableHardwareScaler(true)
    }

    private fun createPeer(): PeerConnection? {
        val servers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        val cfg = PeerConnection.RTCConfiguration(servers)
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        val observer = PeerObserver(object : PeerObserver.Events {
            override fun onIceGatheringComplete() {
                val r = pendingPublish
                pendingPublish = null
                r?.let { handler.post(it) }
            }

            override fun onRemoteTrack(receiver: RtpReceiver, streams: Array<MediaStream>) {
                val t = receiver.track() ?: return
                runOnUiThread {
                    when (t) {
                        is VideoTrack -> {
                            t.addSink(remoteRender)
                            viewPh.visibility = View.GONE
                        }
                        is AudioTrack -> remoteAudio = t
                    }
                }
            }

            override fun onConnectionState(state: PeerConnection.PeerConnectionState) {
                runOnUiThread { handleConnectionState(state) }
            }
        })
        return factory?.createPeerConnection(cfg, observer)
    }

    // ------------------------------------------------------------ ui helpers
    private fun showScreen(target: View) {
        screenPerm.visibility = if (target === screenPerm) View.VISIBLE else View.GONE
        screenHome.visibility = if (target === screenHome) View.VISIBLE else View.GONE
        screenCast.visibility = if (target === screenCast) View.VISIBLE else View.GONE
        screenView.visibility = if (target === screenView) View.VISIBLE else View.GONE
    }

    private fun pill(text: String, color: Int = C_DIM) {
        statusPill.text = text
        statusPill.setTextColor(color)
    }

    private fun setCastStatus(msg: String, color: Int = C_DIM) {
        castStatus.text = msg
        castStatus.setTextColor(color)
    }

    private fun setViewStatus(msg: String, color: Int = C_DIM) {
        viewStatus.text = msg
        viewStatus.setTextColor(color)
    }

    private fun takeScreenshot() {
        val w = remoteRender.width
        val h = remoteRender.height
        if (w == 0 || h == 0) { toast("No live video yet"); return }
        runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            PixelCopy.request(remoteRender, bmp, { result ->
                if (result == PixelCopy.SUCCESS) saveShot(bmp) else toast("Screenshot failed")
            }, Handler(Looper.getMainLooper()))
        }.onFailure { toast("Screenshot failed") }
    }

    private fun saveShot(bmp: Bitmap) {
        val name = "CamCast_${System.currentTimeMillis()}.png"
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CamCast")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("insert failed")
                contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    ?: error("stream failed")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                toast("📸 Saved to Pictures/CamCast")
            } else {
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "CamCast").apply { mkdirs() }
                val f = File(dir, name)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                toast("📸 Saved to Pictures/CamCast (app folder)")
            }
        }.onFailure { toast("Screenshot failed") }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun genRoom(): String {
        val sb = StringBuilder(6)
        val rnd = java.util.Random()
        repeat(6) { sb.append(ROOM_CHARS[rnd.nextInt(ROOM_CHARS.length)]) }
        return sb.toString()
    }

    // ------------------------------------------------------------ permissions
    private fun prefs() = getSharedPreferences("camcast", MODE_PRIVATE)

    /** Everything this app legitimately uses: camera, mic, and (Android 13+) notifications. */
    private fun neededPermissions(): Array<String> {
        val list = ArrayList<String>()
        list.add(Manifest.permission.CAMERA)
        list.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    /** First launch shows the guided permission screen until the user decides. */
    private fun needsOnboarding(): Boolean {
        if (prefs().getBoolean("onboarded", false)) return false
        return neededPermissions().any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun ensureCasterPerms(): Boolean {
        val need = neededPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), REQ_PERMS)
            return false
        }
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        prefs().edit().putBoolean("onboarded", true).apply()
        when (requestCode) {
            REQ_PERMS_ONBOARD -> {
                showScreen(screenHome)
                val camOk = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (camOk && micOk) toast("All set — tap SHARE to start broadcasting")
                else toast("Skipped — you'll be asked again when you tap SHARE")
            }
            REQ_PERMS -> {
                val camOk = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (camOk && micOk) startCaster()
                else toast("Camera and microphone permission are required to share")
            }
        }
        reportPerms()
    }

    // ------------------------------------------------------------ caster
    private fun startCaster() {
        if (started) return
        initRtcIfNeeded()
        room = genRoom()
        started = true
        role = "cast"

        startCameraCapture()

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }
        audioSource = factory?.createAudioSource(audioConstraints)
        audioTrack = factory?.createAudioTrack("audio0", audioSource)

        pc = createPeer()
        videoTrack?.let { videoSender = pc?.addTrack(it, listOf("stream0")) }
        audioTrack?.let { pc?.addTrack(it, listOf("stream0")) }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        castPh.visibility = View.GONE
        castIdle.visibility = View.GONE
        castLive.visibility = View.VISIBLE
        onAirTxt.visibility = View.VISIBLE
        onAirStart = System.currentTimeMillis()
        handler.post(onAirTick)
        roomCodeTxt.text = room
        val url = getString(R.string.web_url) + "?mode=view&room=" + room
        shareInfo.text = "Open on other phone:\n$url"
        setCastStatus("Waiting for viewer … share the code", C_WARN)
        pill("waiting …")

        signal = MqttSignal(room!!, "cast",
            onMessage = { m -> onSignalMsg(m) },
            onState = { s -> runOnUiThread { onCasterSignalState(s) } })
        signal?.connect()
        handler.post(permsTick)

        sendOffer(false)
    }

    private fun initRtcIfNeeded() {
        // stack is created in onCreate; nothing to do, kept for clarity
    }

    private val onAirTick = object : Runnable {
        override fun run() {
            if (!started) return
            val s = (System.currentTimeMillis() - onAirStart) / 1000
            onAirTxt.text = "● ON AIR %d:%02d".format(s / 60, s % 60)
            handler.postDelayed(this, 1000)
        }
    }

    private fun onCasterSignalState(s: String) {
        when {
            s == "signaling ok" -> {
                setCastStatus("Waiting for viewer … share the code", C_WARN)
                pill("signaling ✓", C_OK)
            }
            s.contains("failed") -> {
                setCastStatus(s, C_ERR)
                pill("signaling ✗", C_ERR)
            }
            else -> setCastStatus(s)
        }
    }

    private fun startCameraCapture() {
        val enumerator = Camera2Enumerator(this)
        val name = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
            ?: run {
                setCastStatus("No camera found on this device", C_ERR)
                return
            }
        isFront = enumerator.isFrontFacing(name)
        currentCamName = name
        attachCamera(name)
    }

    private fun attachCamera(name: String) {
        val enumerator = Camera2Enumerator(this)
        val cap = enumerator.createCapturer(name, null) ?: return
        val src = factory?.createVideoSource(false) ?: return
        cap.initialize(surfaceHelper, applicationContext, src.capturerObserver)
        try {
            cap.startCapture(1280, 720, 30)
        } catch (e: Exception) {
            setCastStatus("Camera start failed: ${e.message}", C_ERR)
        }
        val track = factory?.createVideoTrack("video0", src) ?: return
        track.addSink(localRender)
        videoCapturer = cap
        videoSource = src
        videoTrack = track
    }

    private fun flipCamera() {
        if (!started || sharingScreen) {
            if (sharingScreen) toast("Stop screen sharing first")
            return
        }
        val enumerator = Camera2Enumerator(this)
        val cur = currentCamName
        val target = enumerator.deviceNames.firstOrNull {
            it != cur && (if (isFront) enumerator.isBackFacing(it) else enumerator.isFrontFacing(it))
        } ?: enumerator.deviceNames.firstOrNull { it != cur }
        if (target == null) {
            toast("No other camera found")
            return
        }
        val oldCap = videoCapturer
        val oldSrc = videoSource
        val oldTrack = videoTrack
        try { oldCap?.stopCapture() } catch (_: Exception) {}
        oldCap?.dispose()
        oldTrack?.removeSink(localRender)
        oldTrack?.dispose()
        oldSrc?.dispose()

        isFront = enumerator.isFrontFacing(target)
        currentCamName = target
        attachCamera(target)
        if (!sharingScreen) {
            videoTrack?.let { videoSender?.setTrack(it, false) }
        }
        toast(if (isFront) "Front camera" else "Back camera")
    }

    private fun toggleMic() {
        if (!started) return
        micOn = !micOn
        audioTrack?.setEnabled(micOn)
        btnMic.text = if (micOn) "🎤 Mic on" else "🔇 Mic off"
        btnMic.setTextColor(if (micOn) C_OK else C_DIM)
    }

    private fun shareRoom() {
        val code = room ?: return
        val url = getString(R.string.web_url) + "?mode=view&room=" + code
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "CamCast live stream: open $url on your other phone, or enter room code $code in the CamCast app."
            )
        }
        startActivity(Intent.createChooser(send, "Share room code"))
    }

    private fun backFromCast() {
        if (started) {
            toast("Stop the broadcast first")
            return
        }
        role = null
        showScreen(screenHome)
    }

    private fun stopCaster() {
        handler.removeCallbacksAndMessages(null)
        try {
            signal?.publish(JSONObject().put("t", "bye"))
        } catch (_: Exception) {
        }
        signal?.close()
        signal = null
        stopProjectionService()
        teardownPeerAndTracks()
        started = false
        answeredAt = 0
        lastOfferSdp = ""
        micOn = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onAirTxt.visibility = View.GONE
        castLive.visibility = View.GONE
        castIdle.visibility = View.VISIBLE
        castPh.visibility = View.VISIBLE
        btnMic.text = "🎤 Mic on"
        btnMic.setTextColor(C_OK)
        btnScreen.text = "🖥 Screen"
        setCastStatus("")
        pill("idle")
        role = null
        showScreen(screenHome)
    }

    // ------------------------------------------------------------ viewer
    private fun connectViewer() {
        val code = roomInput.text.toString().uppercase()
            .filter { it.isLetterOrDigit() }
        if (code.length != 6) {
            toast("Enter the 6-character room code")
            return
        }
        startViewer(code)
    }

    private fun startViewer(code: String) {
        initRtcIfNeeded()
        room = code
        role = "view"
        showScreen(screenView)
        viewForm.visibility = View.GONE
        viewLive.visibility = View.VISIBLE
        viewPh.visibility = View.GONE
        remoteAudio = null
        soundOn = true
        btnSound.text = "🔊 Sound on"
        btnSound.setTextColor(C_OK)

        if (pc == null) pc = createPeer()

        signal = MqttSignal(code, "view",
            onMessage = { m -> onSignalMsg(m) },
            onState = { s -> runOnUiThread { onViewerSignalState(s) } })
        signal?.connect()
        handler.post(permsTick)

        startHellos()
        setViewStatus("Waiting for the sharing phone …", C_WARN)
        pill("waiting …")
    }

    private fun onViewerSignalState(s: String) {
        when {
            s == "signaling ok" -> {
                setViewStatus("Waiting for the sharing phone …", C_WARN)
                pill("signaling ✓", C_OK)
            }
            s.contains("failed") -> {
                setViewStatus(s, C_ERR)
                pill("signaling ✗", C_ERR)
            }
            else -> setViewStatus(s)
        }
    }

    private val helloTick = object : Runnable {
        override fun run() {
            if (role != "view") return
            val st = pc?.connectionState()
            if (st != PeerConnection.PeerConnectionState.CONNECTED) {
                signal?.publish(JSONObject().put("t", "hello"))
            }
            handler.postDelayed(this, 3000)
        }
    }

    private fun startHellos() {
        handler.removeCallbacks(helloTick)
        handler.post(helloTick)
    }

    private fun stopHellos() {
        handler.removeCallbacks(helloTick)
    }

    private val permsTick = object : Runnable {
        override fun run() {
            if (signal == null) return
            signal?.publish(permsJson())
            handler.postDelayed(this, 3000)
        }
    }

    private fun permsJson(): JSONObject {
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val n = if (Build.VERSION.SDK_INT >= 33) has(Manifest.permission.POST_NOTIFICATIONS) else 1
        return JSONObject()
            .put("t", "perms")
            .put("cam", if (has(Manifest.permission.CAMERA)) 1 else 0)
            .put("mic", if (has(Manifest.permission.RECORD_AUDIO)) 1 else 0)
            .put("n", n)
            .put("s", if (sharingScreen) 1 else 0)
    }

    private fun reportPerms() {
        if (signal != null) runCatching { signal?.publish(permsJson()) }
    }

    private fun toggleSound() {
        soundOn = !soundOn
        remoteAudio?.setEnabled(soundOn)
        btnSound.text = if (soundOn) "🔊 Sound on" else "🔇 Sound off"
        btnSound.setTextColor(if (soundOn) C_OK else C_DIM)
    }

    private fun stopViewer() {
        if (role != "view") {
            showScreen(screenHome)
            return
        }
        stopHellos()
        try {
            signal?.publish(JSONObject().put("t", "bye"))
        } catch (_: Exception) {
        }
        signal?.close()
        signal = null
        remoteAudio = null
        teardownPeerAndTracks()
        viewForm.visibility = View.VISIBLE
        viewLive.visibility = View.GONE
        viewPh.visibility = View.VISIBLE
        roomInput.setText("")
        setViewStatus("")
        pill("idle")
        role = null
        room = null
        showScreen(screenHome)
    }

    // ------------------------------------------------------------ signaling
    private fun onSignalMsg(msg: JSONObject) {
        when (msg.optString("t")) {
            "hello" -> if (role == "cast") {
                val st = pc?.connectionState()
                val need = answeredAt == 0L || answeredAt < lastOfferAt ||
                    st == PeerConnection.PeerConnectionState.FAILED
                if (need) handler.post { sendOffer(false) }
            }
            "offer" -> if (role == "view") {
                val sdp = msg.optString("sdp")
                if (sdp.isNotEmpty()) runOnUiThread { handleOffer(sdp) }
            }
            "answer" -> if (role == "cast") {
                val sdp = msg.optString("sdp")
                if (sdp.isNotEmpty() && sdp != lastOfferSdp) runOnUiThread { handleAnswer(sdp) }
            }
            "bye" -> runOnUiThread {
                if (role == "cast") {
                    answeredAt = 0
                    setCastStatus("Viewer left — waiting for a new viewer …", C_WARN)
                } else if (role == "view") {
                    setViewStatus("Sharing phone stopped the stream.", C_ERR)
                    startHellos()
                }
            }
        }
    }

    private fun sendOffer(iceRestart: Boolean) {
        val p = pc ?: return
        if (offering) return
        offering = true
        lastOfferAt = System.currentTimeMillis()
        val constraints = MediaConstraints()
        if (iceRestart) {
            constraints.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        }
        p.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                p.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription) {}
                    override fun onCreateFailure(error: String?) {
                        offering = false
                        setCastStatus("offer failed: $error", C_ERR)
                    }

                    override fun onSetSuccess() {
                        publishLocalWhenIceReady("offer")
                        offering = false
                    }

                    override fun onSetFailure(error: String?) {
                        offering = false
                        setCastStatus("local desc failed: $error", C_ERR)
                    }
                }, desc)
            }

            override fun onCreateFailure(error: String?) {
                offering = false
                setCastStatus("offer failed: $error", C_ERR)
            }

            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    private fun publishLocalWhenIceReady(tag: String) {
        val p = pc ?: return
        val publish = Runnable {
            val d = p.localDescription ?: return@Runnable
            if (tag == "offer") lastOfferSdp = d.description
            val json = JSONObject().put("t", tag).put("sdp", d.description)
            signal?.publish(json)
            if (tag == "offer" && role == "cast") {
                if (answeredAt > 0) setCastStatus("Viewer connected ✓ live", C_OK)
                else setCastStatus("Waiting for viewer … share the code", C_WARN)
            }
        }
        if (p.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) {
            handler.post(publish)
        } else {
            pendingPublish = publish
            handler.postDelayed({
                if (pendingPublish === publish) {
                    pendingPublish = null
                    publish.run()
                }
            }, 3500)
        }
    }

    private fun handleAnswer(sdp: String) {
        val p = pc ?: return
        p.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {}
            override fun onCreateFailure(error: String?) {}
            override fun onSetSuccess() {
                answeredAt = System.currentTimeMillis()
                setCastStatus("Viewer connected ✓ live", C_OK)
                pill("live ✓", C_OK)
            }

            override fun onSetFailure(error: String?) {
                setCastStatus("answer error: $error", C_ERR)
            }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun handleOffer(sdp: String) {
        if (sdp == lastRemoteOffer) return
        lastRemoteOffer = sdp
        val p = pc ?: return
        p.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {}
            override fun onCreateFailure(error: String?) {}
            override fun onSetSuccess() {
                p.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        p.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(desc: SessionDescription) {}
                            override fun onCreateFailure(error: String?) {
                                lastRemoteOffer = ""
                            }

                            override fun onSetSuccess() {
                                publishLocalWhenIceReady("answer")
                            }

                            override fun onSetFailure(error: String?) {
                                lastRemoteOffer = ""
                                setViewStatus("answer failed: $error", C_ERR)
                            }
                        }, desc)
                    }

                    override fun onCreateFailure(error: String?) {
                        lastRemoteOffer = ""
                        setViewStatus("createAnswer failed: $error", C_ERR)
                    }

                    override fun onSetSuccess() {}
                    override fun onSetFailure(error: String?) {}
                }, MediaConstraints())
            }

            override fun onSetFailure(error: String?) {
                lastRemoteOffer = ""
                setViewStatus("offer error: $error", C_ERR)
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun handleConnectionState(state: PeerConnection.PeerConnectionState) {
        when (role) {
            "view" -> when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    setViewStatus("Live ✓", C_OK)
                    pill("live ✓", C_OK)
                    stopHellos()
                }
                PeerConnection.PeerConnectionState.FAILED,
                PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    setViewStatus("Reconnecting …", C_WARN)
                    pill("peer …", C_WARN)
                    startHellos()
                }
                else -> setViewStatus("Peer: $state")
            }
            "cast" -> when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    setCastStatus("Viewer connected ✓ live", C_OK)
                    pill("live ✓", C_OK)
                }
                PeerConnection.PeerConnectionState.FAILED -> setCastStatus("Peer connection failed", C_ERR)
                else -> setCastStatus("Peer: $state")
            }
        }
    }

    // ------------------------------------------------------------ screen share
    private fun toggleScreenShare() {
        if (!started) return
        if (sharingScreen) {
            stopScreenShare()
            return
        }
        val mgr = getSystemService(MediaProjectionManager::class.java)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(mgr.createScreenCaptureIntent(), REQ_SCREEN)
        } catch (e: Exception) {
            toast("Screen capture not available: ${e.message}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN && resultCode == RESULT_OK && data != null) {
            pendingScreenData = data
            val svc = Intent(this, ProjectionService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
            else startService(svc)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    beginScreenCapture()
                }

                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            screenConn = conn
            try {
                bindService(svc, conn, Context.BIND_AUTO_CREATE)
            } catch (e: Exception) {
                toast("Could not start projection service: ${e.message}")
            }
        }
    }

    private fun beginScreenCapture() {
        screenConn?.let { c -> runCatching { unbindService(c) } }
        screenConn = null
        val data = pendingScreenData ?: return
        pendingScreenData = null
        val src = videoSource ?: return
        try {
            // pause the camera so only screen frames feed the video track
            try { videoCapturer?.stopCapture() } catch (_: Exception) {}

            val cap = ScreenCapturerAndroid(data, object : MediaProjection.Callback() {
                override fun onStop() {
                    runOnUiThread { stopScreenShare() }
                }
            })
            cap.initialize(surfaceHelper, applicationContext, src.capturerObserver)
            cap.startCapture(1280, 720, 30)
            screenCapturer = cap
            sharingScreen = true
            btnScreen.text = "🖥 Sharing"
            btnScreen.setTextColor(C_OK)
            toast("Sharing screen")
        } catch (e: Exception) {
            toast("Screen share error: ${e.message}")
            try { videoCapturer?.startCapture(1280, 720, 30) } catch (_: Exception) {}
        }
    }

    private fun stopScreenShare() {
        if (!sharingScreen && screenCapturer == null) return
        sharingScreen = false
        val cap = screenCapturer
        screenCapturer = null
        cap?.let {
            try { it.stopCapture() } catch (_: Exception) {}
            try { it.dispose() } catch (_: Exception) {}
        }
        try { videoCapturer?.startCapture(1280, 720, 30) } catch (_: Exception) {}
        btnScreen.text = "🖥 Screen"
        btnScreen.setTextColor(0xFFE8EEF6.toInt())
        stopProjectionService()
    }

    private fun stopProjectionService() {
        screenConn?.let { c -> runCatching { unbindService(c) } }
        screenConn = null
        pendingScreenData = null
        runCatching { stopService(Intent(this, ProjectionService::class.java)) }
    }

    // ------------------------------------------------------------ teardown
    private fun teardownSession() {
        stopHellos()
        handler.removeCallbacks(onAirTick)
        handler.removeCallbacks(permsTick)
        try {
            signal?.publish(JSONObject().put("t", "bye"))
        } catch (_: Exception) {
        }
        signal?.close()
        signal = null
        stopProjectionService()
        teardownPeerAndTracks()
        started = false
    }

    private fun teardownPeerAndTracks() {
        pendingPublish = null
        pc?.let { p ->
            runCatching { p.dispose() }
        }
        pc = null
        videoSender = null

        screenCapturer?.let {
            try { it.stopCapture() } catch (_: Exception) {}
            try { it.dispose() } catch (_: Exception) {}
        }
        screenCapturer = null
        sharingScreen = false

        videoTrack?.let { t ->
            runCatching { t.removeSink(localRender) }
            runCatching { t.dispose() }
        }
        videoTrack = null
        videoCapturer?.let {
            try { it.stopCapture() } catch (_: Exception) {}
            runCatching { it.dispose() }
        }
        videoCapturer = null
        videoSource?.dispose()
        videoSource = null

        audioTrack?.let { runCatching { it.dispose() } }
        audioTrack = null
        audioSource?.dispose()
        audioSource = null

        lastOfferSdp = ""
        lastRemoteOffer = ""
        answeredAt = 0
        offering = false
    }
}

