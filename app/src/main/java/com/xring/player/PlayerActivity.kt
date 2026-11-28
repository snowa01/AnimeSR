package com.xring.player

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.xring.player.data.MediaRepository
import com.xring.player.data.PlayEndMode
import com.xring.player.data.PlaybackPrefs
import com.xring.player.data.ResumeStore
import com.xring.player.data.normalizeMediaPath
import com.xring.player.engine.MpvEngine
import com.xring.player.engine.PlaybackMediaSession
import com.xring.player.engine.QualityPrefs
import com.xring.player.ui.player.PlayerScreen
import com.xring.player.ui.theme.XRingCinemaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Flagship PlayerActivity host:
 * - Zero-copy SurfaceView + libmpv lifecycle & 48Hz/60Hz integer refresh cadence lock
 * - Interactive PiP RemoteActions (-10s / Play-Pause / +10s)
 * - Background audio playback + MediaSessionCompat notification & Bluetooth/headset controls
 * - One-tap full-resolution GPU super-resolved PNG screenshot saved to Pictures/Mirror
 * - External subtitle picker, AudioFocus, keyboard shortcuts, and guaranteed library return
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUDIO_URL = "audio_url"
        const val EXTRA_RESUME_MS = "resume_ms"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_COOKIE = "cookie"

        private const val ACTION_PIP_CONTROL = "com.mirror.player.PIP_CONTROL"
        private const val EXTRA_PIP_CMD = "pip_cmd"
        private const val PIP_CMD_REW = 1
        private const val PIP_CMD_TOGGLE = 2
        private const val PIP_CMD_FWD = 3
    }

    private lateinit var engine: MpvEngine
    private lateinit var resumeStore: ResumeStore
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: PlaybackMediaSession
    private var focusRequest: AudioFocusRequest? = null
    private var currentPathState = mutableStateOf("")
    private var currentTitleState = mutableStateOf("")
    private var volumeFloat: Float = -1f

    private val subPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importSubtitleFromUri(uri)
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional: MediaSession headset controls still work regardless */ }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                engine.setPaused(true)
            }
        }
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL || !::engine.isInitialized) return
            when (intent.getIntExtra(EXTRA_PIP_CMD, 0)) {
                PIP_CMD_REW -> engine.seekRelative(-10.0)
                PIP_CMD_TOGGLE -> engine.togglePause()
                PIP_CMD_FWD -> engine.seekRelative(10.0)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        val rawPath = intent.getStringExtra(EXTRA_PATH).orEmpty()
        if (rawPath.isBlank()) {
            navigateBackToLibrary()
            return
        }
        val normPath = normalizeMediaPath(rawPath)
        currentPathState.value = normPath
        currentTitleState.value = intent.getStringExtra(EXTRA_TITLE)
            ?: normPath.substringAfterLast('/').ifBlank { "Mirror" }
        val resumeMs = intent.getLongExtra(EXTRA_RESUME_MS, 0L)
        val audioUrl = intent.getStringExtra(EXTRA_AUDIO_URL).orEmpty()
        val referer = intent.getStringExtra(EXTRA_REFERER).orEmpty()
        val userAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty()
        val cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty()

        resumeStore = ResumeStore(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        requestAudioFocus()
        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        ContextCompat.registerReceiver(
            this,
            pipActionReceiver,
            IntentFilter(ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val dm = resources.displayMetrics
        val screenShort = minOf(dm.widthPixels, dm.heightPixels)
        engine = MpvEngine(this, screenShort)
        engine.initialize(QualityPrefs.load(this))

        mediaSession = PlaybackMediaSession(
            context = this,
            onPlayPause = { engine.togglePause() },
            onSeekRelative = { delta -> engine.seekRelative(delta) },
            onSeekToMs = { posMs -> engine.seekAbsolute(posMs / 1000.0) },
            onStopRequested = {
                engine.setPaused(true)
                mediaSession.setNotificationVisible(false)
            }
        )

        val pPrefs = PlaybackPrefs.load(this)
        engine.adjustSubScale(pPrefs.subScale)
        engine.adjustSubPos(pPrefs.subPos)
        engine.setVolumeBoost(pPrefs.audioBoostPct)
        engine.setLoopFile(pPrefs.playEndMode == PlayEndMode.LOOP_ONE)

        engine.open(
            pathOrUri = normPath,
            startPosSec = resumeMs / 1000.0,
            audioUrl = audioUrl,
            referer = referer,
            userAgent = userAgent,
            cookie = cookie
        )

        setContent {
            XRingCinemaTheme(forceDark = true) {
                val activePath by currentPathState
                val activeTitle by currentTitleState
                val siblings by produceState<List<File>>(initialValue = emptyList(), activePath) {
                    value = withContext(Dispatchers.IO) { MediaRepository.listSiblingVideos(activePath) }
                }
                val conf = androidx.compose.ui.platform.LocalConfiguration.current
                val isLandscape = conf.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val engineState by engine.state.collectAsState()
                var controlsOrSheetOpen by remember { mutableStateOf(true) }

                LaunchedEffect(engineState.hdrActive) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        window.colorMode = if (engineState.hdrActive) {
                            android.content.pm.ActivityInfo.COLOR_MODE_HDR
                        } else {
                            android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
                        }
                    }
                }

                // Sync MediaSession + live PiP play/pause icon whenever playback state changes
                LaunchedEffect(activeTitle, engineState.paused, engineState.durationSec, engineState.speed) {
                    mediaSession.updateState(
                        title = activeTitle.substringBeforeLast('.'),
                        paused = engineState.paused,
                        positionMs = (engine.getCurrentPositionSec() * 1000.0).toLong(),
                        durationMs = (engineState.durationSec * 1000.0).toLong(),
                        speed = engineState.speed.toFloat()
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
                        runCatching { setPictureInPictureParams(buildPipParams(engineState.paused)) }
                    }
                }

                // Drop 13-inch display from 120Hz -> 48Hz/60Hz exact video cadence whenever controls/drawer are closed
                LaunchedEffect(controlsOrSheetOpen, engineState.paused, engineState.containerFps) {
                    val fps = engineState.containerFps
                    val targetHz = when {
                        controlsOrSheetOpen || engineState.paused -> 0f
                        fps in 22.0..26.0 -> 48f
                        fps in 28.0..31.0 -> 60f
                        else -> 0f
                    }
                    val lp = window.attributes
                    if (lp.preferredRefreshRate != targetHz) {
                        lp.preferredRefreshRate = targetHz
                        window.attributes = lp
                    }
                }

                PlayerScreen(
                    engine = engine,
                    title = activeTitle,
                    currentPath = activePath,
                    siblings = siblings,
                    screenW = if (isLandscape) maxOf(dm.widthPixels, dm.heightPixels) else minOf(dm.widthPixels, dm.heightPixels),
                    screenH = if (isLandscape) minOf(dm.widthPixels, dm.heightPixels) else maxOf(dm.widthPixels, dm.heightPixels),
                    isLandscape = isLandscape,
                    onToggleOrientation = { toggleOrientation() },
                    onHudActiveChanged = { controlsOpen, telemetryActive ->
                        controlsOrSheetOpen = controlsOpen
                        engine.setUiHudVisible(telemetryActive)
                    },
                    onBackToLibrary = { navigateBackToLibrary() },
                    onSwitchFile = { file -> switchToFile(file) },
                    onEnterPip = { enterPipMode() },
                    onCaptureScreenshot = { onDone -> captureScreenshotToGallery(onDone) },
                    onBackgroundPlayEnabled = { requestNotificationPermissionIfNeeded() },
                    onImportSubtitle = { launchSubtitlePicker() },
                    onAdjustBrightness = { delta -> adjustBrightness(delta) },
                    onAdjustVolume = { delta -> adjustSystemVolume(delta) }
                )
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun captureScreenshotToGallery(onResult: (Boolean) -> Unit) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
                val safeTitle = currentTitleState.value
                    .substringBeforeLast('.')
                    .replace(Regex("[^a-zA-Z0-9\\u4e00-\\u9fa5_-]"), "_")
                    .take(28)
                    .ifBlank { "Mirror" }
                val fileName = "${safeTitle}_${ts}.png"
                val tmpFile = File(cacheDir, "shot_$ts.png")
                val captured = engine.captureScreenshot(tmpFile, includeSubtitles = true)
                if (!captured) {
                    tmpFile.delete()
                    return@withContext false
                }
                val ok = runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Mirror")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@runCatching false
                    contentResolver.openOutputStream(uri)?.use { out ->
                        tmpFile.inputStream().use { inp -> inp.copyTo(out) }
                    } ?: return@runCatching false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        contentResolver.update(uri, done, null, null)
                    }
                    true
                }.getOrDefault(false)
                tmpFile.delete()
                ok
            }
            onResult(saved)
        }
    }

    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun launchSubtitlePicker() {
        runCatching {
            subPickerLauncher.launch(arrayOf("*/*"))
        }.onFailure {
            Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun importSubtitleFromUri(uri: Uri) {
        val displayName = resolveDisplayName(uri).ifBlank { "external_${System.currentTimeMillis()}.ass" }
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val allowed = setOf("ass", "ssa", "srt", "vtt", "sub", "sup", "smi", "idx")
        if (ext.isNotEmpty() && ext !in allowed) {
            Toast.makeText(this, "请选择字幕文件（.ass / .srt / .ssa / .vtt）", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val subDir = File(cacheDir, "mpv/subs").apply { mkdirs() }
            val safeName = displayName.replace(Regex("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            val dest = File(subDir, safeName)
            contentResolver.openInputStream(uri)?.use { inp ->
                dest.outputStream().use { out -> inp.copyTo(out) }
            } ?: error("Cannot read subtitle stream")
            engine.addExternalSubtitle(dest.absolutePath)
            Toast.makeText(this, "已加载外挂字幕：$displayName", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "加载字幕失败：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx).orEmpty()
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    private fun navigateBackToLibrary() {
        saveProgressNow()
        if (::mediaSession.isInitialized) {
            mediaSession.setNotificationVisible(false)
        }
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        )
        finish()
    }

    private fun saveProgressNow() {
        if (::engine.isInitialized && ::resumeStore.isInitialized) {
            val st = engine.state.value
            resumeStore.save(
                currentPathState.value,
                (engine.getCurrentPositionSec() * 1000).toLong(),
                (st.durationSec * 1000).toLong()
            )
        }
    }

    private fun switchToFile(file: File) {
        saveProgressNow()
        val nextPath = normalizeMediaPath(file.absolutePath)
        currentPathState.value = nextPath
        currentTitleState.value = file.name
        engine.resetZoomAndPan()
        val savedPos = resumeStore.get(nextPath)?.positionMs ?: 0L
        engine.open(nextPath, savedPos / 1000.0)
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        engine.setPaused(true)
                    }
                }
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun buildPipParams(paused: Boolean): PictureInPictureParams {
        val st = engine.state.value
        val rawW = if (st.videoWidth > 0) st.videoWidth else 16
        val rawH = if (st.videoHeight > 0) st.videoHeight else 9
        // Clamp PiP aspect ratio to Android's allowed [0.42..2.39] bounds so ultra-wide/tall never throws!
        val ratioVal = rawW.toFloat() / rawH.toFloat()
        val ratio = when {
            ratioVal < 0.5f -> Rational(1, 2)
            ratioVal > 2.35f -> Rational(235, 100)
            else -> Rational(rawW, rawH)
        }

        fun pipAction(cmd: Int, iconRes: Int, title: String): RemoteAction {
            val pi = PendingIntent.getBroadcast(
                this,
                100 + cmd,
                Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_PIP_CMD, cmd),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return RemoteAction(Icon.createWithResource(this, iconRes), title, title, pi)
        }

        val actions = listOf(
            pipAction(PIP_CMD_REW, R.drawable.ic_media_rew10, "-10s"),
            pipAction(
                PIP_CMD_TOGGLE,
                if (paused) R.drawable.ic_media_play else R.drawable.ic_media_pause,
                if (paused) "播放" else "暂停"
            ),
            pipAction(PIP_CMD_FWD, R.drawable.ic_media_fwd10, "+10s")
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(actions)
            .build()
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                enterPictureInPictureMode(buildPipParams(engine.state.value.paused))
            }
        }
    }

    private fun readSystemBrightnessNormalized(): Float {
        runCatching {
            val f = android.provider.Settings.System.getFloat(contentResolver, "screen_brightness_float", -1f)
            if (f in 0.005f..1.0f) return f
        }
        return runCatching {
            val raw = android.provider.Settings.System.getInt(
                contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS,
                64
            )
            val maxResId = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            val resMax = if (maxResId != 0) runCatching { resources.getInteger(maxResId) }.getOrDefault(255) else 255
            val maxVal = when {
                raw > 4095 -> maxOf(resMax, raw)
                raw > 2047 -> maxOf(resMax, 4095)
                raw > 1023 -> maxOf(resMax, 2047)
                raw > 255 -> maxOf(resMax, 1023)
                else -> 255
            }.coerceAtLeast(1)
            (raw.toFloat() / maxVal.toFloat()).coerceIn(0.01f, 1.0f)
        }.getOrDefault(0.25f)
    }

    private fun adjustBrightness(deltaNormalized: Float): Int {
        val lp = window.attributes
        val current = if (lp.screenBrightness < 0f) readSystemBrightnessNormalized() else lp.screenBrightness
        val next = (current + deltaNormalized).coerceIn(0.01f, 1.0f)
        lp.screenBrightness = next
        window.attributes = lp
        return (next * 100).roundToInt()
    }

    private fun adjustSystemVolume(deltaNormalized: Float): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (volumeFloat < 0f) {
            volumeFloat = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max.toFloat()
        }
        volumeFloat = (volumeFloat + deltaNormalized).coerceIn(0f, 1f)
        val targetStep = (volumeFloat * max).roundToInt().coerceIn(0, max)
        if (targetStep != audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
        }
        return (volumeFloat * 100).roundToInt()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                engine.togglePause(); true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                engine.seekRelative(10.0); true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                engine.seekRelative(-10.0); true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                adjustSystemVolume(0.07f); true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                adjustSystemVolume(-0.07f); true
            }
            KeyEvent.KEYCODE_K -> {
                engine.seekRelative(85.0); true
            }
            KeyEvent.KEYCODE_C -> {
                engine.setComparingOriginal(!engine.state.value.comparingOriginal); true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val rawPath = intent.getStringExtra(EXTRA_PATH).orEmpty()
        if (rawPath.isBlank() || !::engine.isInitialized) return
        saveProgressNow()
        val normPath = normalizeMediaPath(rawPath)
        currentPathState.value = normPath
        currentTitleState.value = intent.getStringExtra(EXTRA_TITLE)
            ?: normPath.substringAfterLast('/').ifBlank { "Mirror" }
        engine.resetZoomAndPan()
        val resumeMs = intent.getLongExtra(EXTRA_RESUME_MS, 0L)
        engine.open(
            pathOrUri = normPath,
            startPosSec = resumeMs / 1000.0,
            audioUrl = intent.getStringExtra(EXTRA_AUDIO_URL).orEmpty(),
            referer = intent.getStringExtra(EXTRA_REFERER).orEmpty(),
            userAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty(),
            cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty()
        )
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (::mediaSession.isInitialized) {
            mediaSession.setNotificationVisible(false)
        }
    }

    override fun onPause() {
        super.onPause()
        volumeFloat = -1f
        saveProgressNow()
        if (!isInPictureInPictureMode && ::engine.isInitialized) {
            val bgPlay = PlaybackPrefs.load(this).backgroundPlay
            if (bgPlay && !engine.state.value.paused && !isFinishing) {
                if (::mediaSession.isInitialized) {
                    mediaSession.setNotificationVisible(true)
                }
            } else {
                engine.setPaused(true)
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(noisyReceiver) }
        runCatching { unregisterReceiver(pipActionReceiver) }
        if (::mediaSession.isInitialized) {
            mediaSession.release()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
        if (::engine.isInitialized) {
            engine.destroy()
        }
        super.onDestroy()
    }
}
