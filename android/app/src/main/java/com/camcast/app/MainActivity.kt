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
import android.graphics.BitmapFactory
import android.media.MediaPlayer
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
import android.provider.Settings
import android.telephony.TelephonyManager
import android.widget.Toast
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.MediaController
import android.widget.ListView
import android.widget.VideoView
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import org.webrtc.AudioSource
import org.webrtc.AudioTrackSink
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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val C_DIM = 0xFF8FA3BA.toInt()
private val C_OK = 0xFF2DD4A7.toInt()
private val C_ERR = 0xFFFF4D5E.toInt()
private val C_WARN = 0xFFFFB020.toInt()

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS_ONBOARD = 100
        private const val REQ_PERMS = 101
        private const val REQ_SCREEN = 102
        private const val REQ_FILES = 103
        private const val FX_CHUNK = 65536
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

    // ---- call recording (audio -> WAV)
    private var recording = false
    private var recRaf: RandomAccessFile? = null
    private var recTrack: AudioTrack? = null
    private var recFile: File? = null
    private var recRate = 48000
    private var recCh = 1
    private var recBits = 16
    private val recLock = Any()

    // ---- file explorer
    private lateinit var screenFiles: View
    private lateinit var filesPath: TextView
    private lateinit var filesStatus: TextView
    private lateinit var fileList: ListView
    private lateinit var filePreview: View
    private lateinit var pvImage: ImageView
    private lateinit var pvVideo: VideoView
    private lateinit var pvInfo: TextView
    private lateinit var pvPlay: Button
    private var fileEntries: List<File> = emptyList()
    private var mediaInDir: List<File> = emptyList()
    private var pvIdx = -1
    private var pvPlayer: MediaPlayer? = null
    private var curDir: File? = null
    // ---- web file-explorer fetch (t:"fx") ----
    @Volatile private var pendingFxList: JSONObject? = null
    private val fxExec = Executors.newSingleThreadExecutor()
    private var fxBufPath: String? = null
    private var fxBuf: ByteArray? = null
    private var curPreview: File? = null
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
        screenFiles = findViewById(R.id.screenFiles)
        filesPath = findViewById(R.id.filesPath)
        filesStatus = findViewById(R.id.filesStatus)
        fileList = findViewById(R.id.fileList)
        filePreview = findViewById(R.id.filePreview)
        pvImage = findViewById(R.id.pvImage)
        pvVideo = findViewById(R.id.pvVideo)
        pvInfo = findViewById(R.id.pvInfo)
        pvPlay = findViewById(R.id.pvPlay)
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
        findViewById<Button>(R.id.btnCallRec).setOnClickListener { toggleCallRec() }
        findViewById<Button>(R.id.btnRecView).setOnClickListener { toggleCallRec() }
        findViewById<TextView>(R.id.backFiles).setOnClickListener { filesBack() }
        findViewById<Button>(R.id.pvPrev).setOnClickListener { stepMedia(-1) }
        findViewById<Button>(R.id.pvNext).setOnClickListener { stepMedia(1) }
        pvPlay.setOnClickListener { togglePvPlay() }
        findViewById<Button>(R.id.pvClose).setOnClickListener { closePreview() }
        fileList.setOnItemClickListener { _, _, pos, _ ->
            val f = fileEntries.getOrNull(pos) ?: return@setOnItemClickListener
            if (f.isDirectory) listDir(f) else showMedia(f)
        }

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
            screenFiles.visibility == View.VISIBLE -> filesBack()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        teardownSession()
        runCatching { closePreview() }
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
        screenFiles.visibility = if (target === screenFiles) View.VISIBLE else View.GONE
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

    // ------------------------------------------------------- call recording
    private val callRecSink = object : AudioTrackSink {
        override fun onData(
            buffer: ByteBuffer,
            bitsPerSample: Int,
            sampleRate: Int,
            channels: Int,
            numberOfFrames: Int,
            absoluteCaptureTimestampMs: Long
        ) {
            synchronized(recLock) {
                if (!recording) return
                val raf = recRaf ?: return
                recRate = sampleRate
                recCh = channels
                recBits = bitsPerSample
                val b = buffer.duplicate()
                val bytes = ByteArray(b.remaining())
                b.get(bytes)
                try { raf.write(bytes) } catch (_: Exception) {}
            }
        }
    }

    private fun toggleCallRec() {
        if (recording) stopCallRec() else startCallRec()
    }

    private fun startCallRec() {
        if (recording) return
        val tr = if (role == "view") remoteAudio else audioTrack
        if (tr == null) { toast("No audio stream yet"); return }
        runCatching {
            val base = getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                ?: error("storage unavailable")
            val dir = File(base, "CamCast").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())
            val f = File(dir, "Call_$stamp.wav")
            val raf = RandomAccessFile(f, "rw")
            raf.setLength(0)
            raf.write(ByteArray(44))
            synchronized(recLock) {
                recRaf = raf
                recFile = f
                recRate = 48000
                recCh = 1
                recBits = 16
                recording = true
            }
            recTrack = tr
            tr.addSink(callRecSink)
            setRecButtons(true)
            toast("⏺ Recording call audio — tap to stop")
        }.onFailure {
            synchronized(recLock) {
                recording = false
                recRaf = null
                recFile = null
            }
            toast("Cannot start recording")
        }
    }

    private fun stopCallRec() {
        if (!recording) return
        synchronized(recLock) { recording = false }
        runCatching { recTrack?.removeSink(callRecSink) }
        recTrack = null
        val f = recFile
        val raf = recRaf
        recFile = null
        recRaf = null
        runCatching {
            if (raf != null) {
                val dataLen = raf.length() - 44
                raf.seek(0)
                raf.write(wavHeader(recRate, recCh, recBits, dataLen))
                raf.close()
                persistRec(f)
                toast("💿 Recording saved to Music/CamCast")
            }
        }.onFailure { toast("Recording save failed") }
        setRecButtons(false)
    }

    private fun setRecButtons(on: Boolean) {
        runCatching {
            val cast = findViewById<Button>(R.id.btnCallRec)
            val vw = findViewById<Button>(R.id.btnRecView)
            for (b in listOf(cast, vw)) {
                if (on) {
                    b.text = "⏹ Recording…"
                    b.setTextColor(C_ERR)
                    b.setBackgroundResource(R.drawable.stop_bg)
                } else {
                    b.text = if (b.id == R.id.btnCallRec) "⏺ Rec" else "⏺ Record call (audio)"
                    b.setTextColor(0xFFE8EEF6.toInt())
                    b.setBackgroundResource(R.drawable.ctl_bg)
                }
            }
        }
    }

    private fun wavHeader(rate: Int, ch: Int, bits: Int, dataLen: Long): ByteArray {
        val byteRate = rate * ch * bits / 8
        val blockAlign = ch * bits / 8
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray())
        b.putInt((36 + dataLen).toInt())
        b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray())
        b.putInt(16)
        b.putShort(1)
        b.putShort(ch.toShort())
        b.putInt(rate)
        b.putInt(byteRate)
        b.putShort(blockAlign.toShort())
        b.putShort(bits.toShort())
        b.put("data".toByteArray())
        b.putInt(dataLen.toInt())
        return b.array()
    }

    private fun persistRec(f: File?) {
        f ?: return
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/CamCast")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                f.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            f.delete()
        }
    }

    // ---------------------------------------------------------- file explorer
    private fun openFiles() {
        showScreen(screenFiles)
        if (curDir == null) curDir = Environment.getExternalStorageDirectory()
        if (!hasFilePerms()) {
            filesStatus.text = "Storage access needed to browse files"
            requestPermissions(filePerms(), REQ_FILES)
        } else {
            curDir?.let { listDir(it) }
        }
    }

    private fun filePerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO
        ) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun hasFilePerms(): Boolean =
        filePerms().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun isMediaFile(f: File): Boolean {
        val e = f.extension.lowercase()
        return e in setOf(
            "jpg", "jpeg", "png", "webp", "gif", "bmp",
            "mp4", "mkv", "3gp", "webm", "avi", "mov",
            "mp3", "wav", "m4a", "aac", "ogg", "flac", "amr"
        )
    }

    private fun listDir(d: File) {
        curDir = d
        closePreview()
        filesPath.text = d.absolutePath
        val labels = ArrayList<String>()
        val files = ArrayList<File>()
        d.parentFile?.let { p ->
            if (p.absolutePath != d.absolutePath) {
                labels.add("↩  .. (up)")
                files.add(p)
            }
        }
        val kids = d.listFiles()
        if (kids == null) {
            filesStatus.text = "Cannot read this folder"
        } else {
            val dirs = kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
            val meds = kids.filter { !it.isDirectory && isMediaFile(it) }.sortedBy { it.name.lowercase() }
            for (x in dirs) { labels.add("📁  " + x.name); files.add(x) }
            for (x in meds) {
                val e = x.extension.lowercase()
                val ic = when {
                    e in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> "🖼"
                    e in setOf("mp4", "mkv", "3gp", "webm", "avi", "mov") -> "🎬"
                    else -> "🎵"
                }
                labels.add("$ic  " + x.name)
                files.add(x)
            }
            filesStatus.text = "${dirs.size} folders · ${meds.size} media files"
        }
        fileEntries = files
        fileList.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
    }

    private fun showMedia(f: File) {
        releasePvPlayer()
        runCatching { pvVideo.stopPlayback() }
        pvImage.setImageDrawable(null)
        mediaInDir = fileEntries.filter { !it.isDirectory }
        pvIdx = mediaInDir.indexOfFirst { it.absolutePath == f.absolutePath }
        curPreview = f
        fileList.visibility = View.GONE
        filePreview.visibility = View.VISIBLE
        filesPath.text = f.name
        val e = f.extension.lowercase()
        pvPlay.visibility = View.GONE
        pvInfo.text = f.name
        when {
            e in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> {
                pvImage.visibility = View.VISIBLE
                pvVideo.visibility = View.GONE
                showImage(f)
            }
            e in setOf("mp4", "mkv", "3gp", "webm", "avi", "mov") -> {
                pvVideo.visibility = View.VISIBLE
                pvImage.visibility = View.GONE
                pvVideo.setVideoPath(f.absolutePath)
                pvVideo.setMediaController(MediaController(this))
                pvVideo.requestFocus()
                pvVideo.start()
            }
            else -> {
                pvPlay.visibility = View.VISIBLE
                pvImage.visibility = View.GONE
                pvVideo.visibility = View.GONE
                pvPlay.text = "▶ Play"
            }
        }
    }

    private fun showImage(f: File) {
        Thread {
            val bmp = runCatching {
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, b)
                var s = 1
                while (b.outWidth / s > 2048 || b.outHeight / s > 2048) s *= 2
                BitmapFactory.decodeFile(
                    f.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = s }
                )
            }.getOrNull()
            runOnUiThread {
                if (curPreview?.absolutePath == f.absolutePath) {
                    if (bmp != null) pvImage.setImageBitmap(bmp)
                    else pvInfo.text = "Cannot open this image"
                }
            }
        }.start()
    }

    private fun togglePvPlay() {
        val f = curPreview ?: return
        if (pvPlayer != null && pvPlayer?.isPlaying == true) {
            pvPlayer?.pause()
            pvPlay.text = "▶ Play"
            return
        }
        if (pvPlayer == null) {
            val p = MediaPlayer()
            runCatching {
                p.setDataSource(f.absolutePath)
                p.prepare()
                p.setOnCompletionListener { pvPlay.text = "▶ Play" }
                p.start()
                pvPlayer = p
                pvPlay.text = "⏸ Pause"
            }.onFailure {
                runCatching { p.release() }
                toast("Cannot play this file")
            }
        } else {
            pvPlayer?.start()
            pvPlay.text = "⏸ Pause"
        }
    }

    private fun stepMedia(dir: Int) {
        if (mediaInDir.isEmpty()) return
        val n = pvIdx + dir
        if (n < 0 || n >= mediaInDir.size) return
        showMedia(mediaInDir[n])
    }

    private fun closePreview() {
        runCatching { pvVideo.stopPlayback() }
        releasePvPlayer()
        pvImage.setImageDrawable(null)
        curPreview = null
        filePreview.visibility = View.GONE
        fileList.visibility = View.VISIBLE
        curDir?.let { filesPath.text = it.absolutePath }
    }

    private fun releasePvPlayer() {
        runCatching { pvPlayer?.release() }
        pvPlayer = null
        runCatching { pvPlay.text = "▶ Play" }
    }

    private fun filesBack() {
        if (filePreview.visibility == View.VISIBLE) {
            closePreview()
            return
        }
        val d = curDir ?: return showScreen(screenHome)
        val p = d.parentFile
        val root = Environment.getExternalStorageDirectory()
        if (p != null && d.absolutePath != root.absolutePath) listDir(p)
        else showScreen(screenHome)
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
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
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
            REQ_FILES -> {
                val pending = pendingFxList
                pendingFxList = null
                if (pending != null) {
                    if (hasFilePerms()) {
                        val pid = pending.optInt("id", -1)
                        val ppath = pending.optString("p")
                        fxExec.execute { fxList(ppath, pid) }
                    } else fxErr(pending.optInt("id", -1), "storage permission denied on the phone")
                } else if (hasFilePerms()) curDir?.let { listDir(it) }
                else toast("Storage permission is needed to browse files")
            }
        }
        reportPerms()
    }

    // ---- web file explorer: list / get / chunk (t:"fx") ----
    private fun fxReply(o: JSONObject) {
        signal?.publish(o)
    }

    private fun fxErr(id: Int, m: String) {
        fxReply(JSONObject().put("t", "fx").put("k", "err").put("id", id).put("m", m))
    }

    private fun fxRoot(): File = Environment.getExternalStorageDirectory()

    private fun fxSafe(path: String): File? = try {
        val root = fxRoot().canonicalFile
        val f = if (path.isEmpty()) root else File(path).canonicalFile
        if (f.path == root.path || f.path.startsWith(root.path + "/")) f else null
    } catch (_: Exception) {
        null
    }

    private fun handleFx(msg: JSONObject) {
        val id = msg.optInt("id", -1)
        when (msg.optString("k")) {
            "list" -> {
                if (!hasFilePerms()) {
                    pendingFxList = msg
                    runOnUiThread { requestPermissions(filePerms(), REQ_FILES) }
                    return
                }
                fxList(msg.optString("p"), id)
            }
            "get" -> if (msg.optString("p") == "__shot__") fxShot(id)
            else fxGet(msg.optString("p"), id)
            "chunk" -> fxChunk(msg.optString("p"), msg.optInt("i", -1), id)
            "cancel" -> {
                fxBuf = null
                fxBufPath = null
            }
        }
    }

    private fun fxList(path: String, id: Int) {
        val dir = fxSafe(path) ?: return fxErr(id, "invalid path")
        val kids = dir.listFiles() ?: return fxErr(id, "cannot read this folder")
        val rootPath = fxRoot().canonicalFile.path
        val outP = if (dir.canonicalFile.path == rootPath) "" else dir.path
        val arr = JSONArray()
        val dirs = kids.filter { it.isDirectory }.sortedBy { it.name.lowercase() }.take(400)
        val meds = kids.filter { !it.isDirectory && isMediaFile(it) }.sortedBy { it.name.lowercase() }.take(400)
        for (d in dirs) arr.put(JSONObject().put("n", d.name).put("d", 1).put("p", d.path))
        for (f in meds) arr.put(JSONObject().put("n", f.name).put("d", 0).put("p", f.path).put("s", f.length()))
        fxReply(
            JSONObject().put("t", "fx").put("k", "list").put("id", id)
                .put("p", outP).put("e", arr)
        )
    }

    private fun fxGet(path: String, id: Int) {
        val f = fxSafe(path) ?: return fxErr(id, "invalid path")
        if (f.isDirectory || !isMediaFile(f)) return fxErr(id, "not a media file")
        val size = f.length()
        if (size <= 0 || size > 15L * 1024 * 1024) return fxErr(id, "file too large (max 15 MB)")
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return fxErr(id, "cannot read file")
        fxBufPath = f.path
        fxBuf = bytes
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
            ?: "application/octet-stream"
        val chunks = ((size + FX_CHUNK - 1) / FX_CHUNK).toInt()
        fxReply(
            JSONObject().put("t", "fx").put("k", "meta").put("id", id)
                .put("p", path).put("s", size).put("m", mime).put("c", chunks)
        )
    }

    private fun fxChunk(path: String, i: Int, id: Int) {
        val bytes = fxBuf ?: return fxErr(id, "no file loaded")
        if (path != fxBufPath) return fxErr(id, "file changed")
        if (i < 0) return fxErr(id, "bad index")
        val start = i.toLong() * FX_CHUNK
        if (start >= bytes.size) return fxErr(id, "past end")
        val end = minOf(start + FX_CHUNK, bytes.size.toLong()).toInt()
        val b64 = Base64.encodeToString(bytes.copyOfRange(start.toInt(), end), Base64.NO_WRAP)
        fxReply(
            JSONObject().put("t", "fx").put("k", "data").put("id", id)
                .put("i", i).put("b", b64)
        )
    }

    /** Web dashboard "Take Screenshot": capture the local camera preview,
     *  save it to the phone gallery, and serve the PNG over the fx pipeline. */
    private fun fxShot(id: Int) {
        runOnUiThread {
            val w = localRender.width
            val h = localRender.height
            if (w == 0 || h == 0) {
                fxErr(id, "no camera preview to capture yet")
                return@runOnUiThread
            }
            runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                PixelCopy.request(localRender, bmp, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        saveShot(bmp)
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        val bytes = out.toByteArray()
                        fxBufPath = "__shot__"
                        fxBuf = bytes
                        val chunks = ((bytes.size + FX_CHUNK - 1) / FX_CHUNK).toInt()
                        fxExec.execute {
                            fxReply(
                                JSONObject().put("t", "fx").put("k", "meta").put("id", id)
                                    .put("p", "__shot__").put("s", bytes.size.toLong())
                                    .put("m", "image/png").put("c", chunks)
                            )
                        }
                    } else fxErr(id, "capture failed")
                }, Handler(Looper.getMainLooper()))
            }.onFailure { fxErr(id, "capture failed") }
        }
    }

    // ------------------------------------------------------------ caster
    private fun startCaster() {
        if (started) return
        initRtcIfNeeded()
        room = "CAMCAST" // the one open room shared with the web page — no codes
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
        val url = getString(R.string.web_url)
        shareInfo.text = "Open on other phone:\n$url"
        setCastStatus("Waiting for viewer … anyone opening the page can watch", C_WARN)
        pill("waiting …")

        signal = MqttSignal(room!!, "cast",
            onMessage = { m -> onSignalMsg(m) },
            onState = { s -> runOnUiThread { onCasterSignalState(s) } })
        signal?.connect()
        handler.post(permsTick)
        handler.post(phoneTick)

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
                setCastStatus("Waiting for viewer … anyone opening the page can watch", C_WARN)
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
        if (room == null) return
        val url = getString(R.string.web_url)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "CamCast live stream: open $url on your other phone to watch live."
            )
        }
        startActivity(Intent.createChooser(send, "Share page link"))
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
        if (recording) stopCallRec()
        fxBuf = null
        fxBufPath = null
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
        handler.post(phoneTick)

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

    private val phoneTick = object : Runnable {
        override fun run() {
            if (signal == null) return
            sendPhoneStatus()
            handler.postDelayed(this, 5000)
        }
    }

    private fun sendPhoneStatus() {
        val dt = SimpleDateFormat("dd MMM yyyy · HH:mm:ss", Locale.ENGLISH).format(Date())
        val (id, kind) = phoneId()
        val o = JSONObject().put("t", "phone").put("dt", dt).put("id", id).put("kind", kind)
        signal?.publish(o)
    }

    /** Real IMEI is only readable on Android 8-9; Android 10+ blocks it for regular apps,
     *  so fall back to the stable Settings.Secure device id. */
    private fun phoneId(): Pair<String, String> = try {
        val tm = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        @Suppress("DEPRECATION")
        val imei = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) null else tm.deviceId
        if (!imei.isNullOrEmpty()) imei to "IMEI"
        else Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) to "Device ID"
    } catch (_: Exception) {
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) to "Device ID"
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
        if (recording) stopCallRec()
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
                sendPhoneStatus()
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
            "fx" -> if (role == "cast") fxExec.execute { handleFx(msg) }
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
                else setCastStatus("Waiting for viewer … anyone opening the page can watch", C_WARN)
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
        if (recording) stopCallRec()
        stopHellos()
        handler.removeCallbacks(onAirTick)
        handler.removeCallbacks(permsTick)
        handler.removeCallbacks(phoneTick)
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

