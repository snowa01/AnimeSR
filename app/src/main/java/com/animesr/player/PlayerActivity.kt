package com.animesr.player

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.animesr.player.data.AnimeWatchlistStore
import com.animesr.player.data.DEFAULT_SKIP_INTRO_SEC
import com.animesr.player.data.MediaRepository
import com.animesr.player.data.NetworkStreamEntry
import com.animesr.player.data.AnimeSourceReliabilityStore
import com.animesr.player.data.extractEpisodeNumber
import com.animesr.player.data.findChapterIndex
import com.animesr.player.data.OnlineEpisodeBridge
import com.animesr.player.data.OnlineEpisodeSession
import com.animesr.player.data.PlayEndMode
import com.animesr.player.data.PlaybackPrefs
import com.animesr.player.data.ResumeStore
import com.animesr.player.data.ThumbnailCache
import com.animesr.player.data.normalizeMediaPath
import com.animesr.player.data.SmbServerStore
import com.animesr.player.data.SmbUri
import com.animesr.player.data.SmbConnectionPool
import com.animesr.player.engine.LocalHlsAdFilterProxy
import com.animesr.player.engine.LocalSmbStreamProxy
import com.animesr.player.engine.SmbPlaybackBridge
import com.animesr.player.engine.MpvEngine
import com.animesr.player.engine.PlaybackMediaSession
import com.animesr.player.engine.QualityPrefs
import com.animesr.player.ui.library.HeadlessStreamResolver
import com.animesr.player.ui.library.StreamHeaderProber
import com.animesr.player.ui.library.isDirectMediaPathUrl
import com.animesr.player.ui.library.isLikelyDirectMediaUrl
import com.animesr.player.ui.player.PlayerScreen
import com.animesr.player.ui.theme.AnimeSRTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
 * - One-tap full-resolution GPU super-resolved PNG screenshot saved to Pictures/AnimeSR
 * - External subtitle picker, AudioFocus, keyboard shortcuts, and guaranteed library return
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUDIO_URL = "audio_url"
        const val EXTRA_RESUME_MS = "resume_ms"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_COOKIE = "cookie"

        private val ACTION_PIP_CONTROL = "${BuildConfig.APPLICATION_ID}.PIP_CONTROL"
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
    private var onlineSessionState = mutableStateOf<OnlineEpisodeSession?>(null)
    private var fallbackDurationMs: Long = 0L
    private var lastExitCapturePath: String = ""
    private var lastExitCaptureWallMs: Long = 0L
    private var volumeFloat: Float = -1f
    // ---- Play-session scoring: one result per load token (prevents double counting / cross-source leaks) ----
    private var loadToken: Long = 0L
    private var activeRuleId: String = ""
    private var activeAnimeKey: String = ""
    private var activeIsFallbackSwitch: Boolean = false
    private var reportedToken: Long = 0L
    private val loadTokenState = mutableStateOf(0L)
    // Smoothness settlement (only after >= 20s of continuous playback) & cancellation grace (< 4s)
    private var loadStartedAtMs: Long = 0L
    private var firstFrameAtMs: Long = 0L
    private var bufferingAccumMs: Long = 0L
    private var bufferingStartMs: Long = 0L
    private var smoothnessSettledToken: Long = 0L
    /** Actively-played ms for THIS load token (width>0 && !paused && !buffering): positive award only after 10s (60s suspicious). */
    private var playedActiveMs: Long = 0L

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
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && ::engine.isInitialized) {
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
        AnimeSourceReliabilityStore.ensure(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, android.R.anim.fade_out)
        }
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
            ?: normPath.substringAfterLast('/').ifBlank { "AnimeSR" }
        onlineSessionState.value = if (normPath.startsWith("http://", true) || normPath.startsWith("https://", true)) {
            OnlineEpisodeBridge.current
        } else null
        val resumeMs = intent.getLongExtra(EXTRA_RESUME_MS, 0L)
        fallbackDurationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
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
        engine.onStreamFirstFrame = {
            // mpv event thread -> main thread
            runOnUiThread {
                val token = loadToken
                if (token == 0L || activeRuleId.isBlank() || reportedToken == token) return@runOnUiThread
                // Only mark the first-frame timestamp here; success points settle after >= 10s of REAL playback
                val now = android.os.SystemClock.elapsedRealtime()
                if (firstFrameAtMs <= 0L) firstFrameAtMs = now
            }
        }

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

        openWithAdFilter(
            NetworkStreamEntry(
                url = normPath,
                title = currentTitleState.value,
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                audioUrl = audioUrl
            ),
            startPosSec = resumeMs / 1000.0
        )

        setContent {
            AnimeSRTheme(forceDark = true) {
                val activePath by currentPathState
                val activeTitle by currentTitleState
                val onlineSession by onlineSessionState
                var switchingTarget by remember { mutableStateOf<Pair<Int, Int>?>(null) } // roadIdx to epIdx
                var switchAttempt by remember { mutableIntStateOf(0) }
                val siblings by produceState<List<File>>(initialValue = emptyList(), activePath) {
                    value = withContext(Dispatchers.IO) { MediaRepository.listSiblingVideos(activePath) }
                }
                val conf = androidx.compose.ui.platform.LocalConfiguration.current
                val isLandscape = conf.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val engineState by engine.state.collectAsState()
                var controlsOrSheetOpen by remember { mutableStateOf(true) }

                // Play-session scoring bound to the current load token:
                //  - first frame decoded (width & height > 0)  -> success, once per token
                //  - playbackError before first frame           -> failure, once per token
                //  - 12s without any frame                      -> failure, once per token
                val currentLoadToken = loadTokenState.value
                LaunchedEffect(currentLoadToken, engineState.videoWidth, engineState.videoHeight, engineState.playbackError) {
                    if (currentLoadToken == 0L || activeRuleId.isBlank() || reportedToken == currentLoadToken) return@LaunchedEffect
                    if (engineState.playbackError != null) {
                        // Explicit error (403/404/format) always counts as a failure regardless of elapsed time
                        reportedToken = currentLoadToken
                        AnimeSourceReliabilityStore.recordPlayFailure(activeRuleId)
                        AnimeSourceReliabilityStore.markAnimeFailed(activeAnimeKey, activeRuleId, onlineSessionState.value?.activeRoad?.name.orEmpty())
                    } else if (engineState.videoWidth > 0 && engineState.videoHeight > 0) {
                        // Only record the first-frame time; positive points settle after real playback (below)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (firstFrameAtMs <= 0L) firstFrameAtMs = now
                    }
                }
                // Delayed positive settlement: accumulate ONLY while actually playing (width>0 && !paused && !buffering).
                //  - normal source: >= 10.0s  -> +2.0 / +0.5 (fallback switch) + fast ttff +1.0
                //  - suspicious episode count source: >= 60.0s (prevents wrong-anime 3-second points farming)
                LaunchedEffect(currentLoadToken, engineState.videoWidth, engineState.paused, engineState.buffering) {
                    if (currentLoadToken == 0L || activeRuleId.isBlank() || reportedToken == currentLoadToken) return@LaunchedEffect
                    if (engineState.videoWidth <= 0 || engineState.paused || engineState.buffering) return@LaunchedEffect
                    while (true) {
                        delay(250L)
                        if (loadToken != currentLoadToken || reportedToken == currentLoadToken) break
                        val st = engine.state.value
                        if (st.videoWidth <= 0 || st.paused || st.buffering) break
                        playedActiveMs += 250L
                        val needMs = if (onlineSessionState.value?.isSuspiciousEpisodeCount() == true) 60_000L else 10_000L
                        if (playedActiveMs >= needMs) {
                            reportedToken = currentLoadToken
                            val first = if (firstFrameAtMs > 0L) firstFrameAtMs else android.os.SystemClock.elapsedRealtime()
                            val ttff = if (loadStartedAtMs > 0L) (first - loadStartedAtMs).coerceAtLeast(1L) else 0L
                            AnimeSourceReliabilityStore.recordPlaySuccess(activeRuleId, activeIsFallbackSwitch, ttff, activeAnimeKey)
                            AnimeSourceReliabilityStore.recordSuccessfulRoad(activeRuleId, onlineSessionState.value?.activeRoad?.name.orEmpty())
                            AnimeSourceReliabilityStore.clearAnimeFailure(activeAnimeKey)
                            AnimeSourceReliabilityStore.recordRealPlaybackMetrics(activeRuleId, st.videoHeight, engine.currentBitrateMbps())
                            break
                        }
                    }
                }
                LaunchedEffect(currentLoadToken) {
                    if (currentLoadToken == 0L || activeRuleId.isBlank()) return@LaunchedEffect
                    delay(12_000L)
                    if (reportedToken != currentLoadToken && engine.state.value.videoWidth == 0) {
                        reportedToken = currentLoadToken
                        AnimeSourceReliabilityStore.recordPlayFailure(activeRuleId)
                        AnimeSourceReliabilityStore.markAnimeFailed(activeAnimeKey, activeRuleId, onlineSessionState.value?.activeRoad?.name.orEmpty())
                    }
                    // Real bitrate is often only known a few seconds after playback starts
                    delay(2_500L)
                    if (reportedToken == currentLoadToken) {
                        AnimeSourceReliabilityStore.recordRealPlaybackMetrics(activeRuleId, 0, engine.currentBitrateMbps())
                    }
                }
                // Buffer time accumulator for the continuous-smoothness score
                LaunchedEffect(engineState.buffering) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (engineState.buffering) {
                        if (bufferingStartMs == 0L) bufferingStartMs = now
                    } else if (bufferingStartMs != 0L) {
                        bufferingAccumMs += (now - bufferingStartMs).coerceAtLeast(0L)
                        bufferingStartMs = 0L
                    }
                }

                // Keep Compose UI window in default 8-bit SDR so SurfaceView(BLAST) is the SOLE 10-bit
                // BT2020_PQ HDR layer (eliminates a redundant 3408x2272 FP16 HDR UI layer in HWC!).
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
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

                // Keep native display refresh mode steady (0f) so tapping to reveal HUD NEVER triggers a
                // hardware 48Hz->120Hz DisplayMode switch stall that eats the HUD entrance animation!
                LaunchedEffect(Unit) {
                    val lp = window.attributes
                    if (lp.preferredRefreshRate != 0f) {
                        lp.preferredRefreshRate = 0f
                        window.attributes = lp
                    }
                }

                val switchSession = onlineSession
                val pendingSwitch = switchingTarget
                val switchingLabel = remember(switchSession, pendingSwitch, switchAttempt) {
                    if (switchSession != null && pendingSwitch != null) {
                        val r = switchSession.roads.getOrNull(pendingSwitch.first)
                        val ch = r?.chapters?.getOrNull(pendingSwitch.second)
                        val roadTag = r?.name.orEmpty()
                        val epTag = ch?.title ?: "第 ${pendingSwitch.second + 1} 集"
                        if (switchAttempt > 0) "自动切换 $roadTag 解析 $epTag…"
                        else "正在加载 $epTag（$roadTag）…"
                    } else null
                }

                // Silent background resolver inside PlayerActivity for seamless in-player episode switching!
                if (switchSession != null && pendingSwitch != null) {
                    // Align by episode NUMBER across roads (never by raw list index) to avoid wrong-episode jumps
                    val originChapter = switchSession.roads.getOrNull(switchSession.roadIndex)
                        ?.chapters?.getOrNull(switchSession.episodeIndex)
                    val originEpNumber = originChapter?.let { extractEpisodeNumber(it.title) }
                    val originEpTitle = originChapter?.title.orEmpty()
                    val targetRoad = switchSession.roads.getOrNull(pendingSwitch.first)
                    val targetCh = targetRoad?.chapters?.getOrNull(pendingSwitch.second)
                        ?: targetRoad?.chapters?.lastOrNull()
                    if (targetCh != null) {
                        fun onSwitchFailed(reason: String) {
                            AnimeSourceReliabilityStore.recordPlayFailure(switchSession.rule.id)
                            AnimeSourceReliabilityStore.markAnimeFailed(switchSession.animeKey, switchSession.rule.id, switchSession.activeRoad?.name.orEmpty())
                            val nextTry = switchAttempt + 1
                            if (nextTry < switchSession.roads.size) {
                                switchAttempt = nextTry
                                val nextRoadIdx = (pendingSwitch.first + 1) % switchSession.roads.size
                                val nextEpIdx = findChapterIndex(
                                    switchSession.roads.getOrNull(nextRoadIdx),
                                    originEpNumber,
                                    originEpTitle,
                                    pendingSwitch.second
                                )
                                switchingTarget = nextRoadIdx to nextEpIdx
                            } else {
                                switchingTarget = null
                                switchAttempt = 0
                                Toast.makeText(this@PlayerActivity, "切集失败（$reason），可尝试在选集中切换线路", Toast.LENGTH_SHORT).show()
                            }
                        }

                        fun applyResolvedOnlineEpisode(entry: NetworkStreamEntry) {
                            // New episode: reset the resolve start (monotonic clock) so TTFF never leaks across episodes
                            val nextSess = switchSession.copy(
                                roadIndex = pendingSwitch.first,
                                episodeIndex = pendingSwitch.second,
                                resolveStartedAtMs = android.os.SystemClock.elapsedRealtime()
                            )
                            OnlineEpisodeBridge.current = nextSess
                            onlineSessionState.value = nextSess
                            AnimeWatchlistStore.updateEpisodeProgressByTitle(
                                context = this@PlayerActivity,
                                animeTitle = nextSess.animeTitle,
                                episodeIndex = pendingSwitch.second,
                                episodeName = targetCh.title,
                                ruleName = nextSess.rule.name,
                                ruleId = nextSess.rule.id
                            )
                            switchingTarget = null
                            switchAttempt = 0
                            switchToOnlineEntry(entry)
                        }

                        if (isDirectMediaPathUrl(targetCh.url)) {
                            LaunchedEffect("${pendingSwitch.first}_${targetCh.url}") {
                                val probe = StreamHeaderProber.probeBestHeaders(
                                    NetworkStreamEntry(
                                        url = targetCh.url,
                                        title = "${switchSession.animeTitle} - ${targetCh.title}",
                                        referer = switchSession.rule.referer,
                                        userAgent = switchSession.rule.userAgent
                                    ),
                                    requireConfirmedMedia = true
                                )
                                if (probe.playable) {
                                    applyResolvedOnlineEpisode(probe.entry)
                                } else {
                                    onSwitchFailed(if (probe.httpCode > 0) "HTTP ${probe.httpCode}" else "连接受阻")
                                }
                            }
                        } else {
                            androidx.compose.runtime.key("${pendingSwitch.first}_${targetCh.url}") {
                                HeadlessStreamResolver(
                                    pageUrl = targetCh.url,
                                    title = "${switchSession.animeTitle} - ${targetCh.title}",
                                    userAgent = switchSession.rule.userAgent,
                                    referer = switchSession.rule.referer,
                                    timeoutMs = 9_000L,
                                    useLegacyParser = switchSession.rule.useLegacyParser,
                                    adBlocker = switchSession.rule.adBlocker,
                                    onResolved = { entry -> applyResolvedOnlineEpisode(entry) },
                                    onRoadFailed = { reason -> onSwitchFailed(reason) }
                                )
                            }
                        }
                    } else {
                        switchingTarget = null
                    }
                }

                PlayerScreen(
                    engine = engine,
                    title = activeTitle,
                    currentPath = activePath,
                    siblings = siblings,
                    onlineSession = onlineSession,
                    switchingLabel = switchingLabel,
                    isLandscape = isLandscape,
                    onToggleOrientation = { toggleOrientation() },
                    onHudActiveChanged = { controlsOpen, telemetryActive ->
                        controlsOrSheetOpen = controlsOpen
                        engine.setUiHudState(controlsOpen, telemetryActive)
                    },
                    onBackToLibrary = { navigateBackToLibrary() },
                    onSwitchFile = { file -> switchToFile(file) },
                    onSwitchOnlineEpisode = { roadIdx, epIdx ->
                        switchAttempt = 0
                        switchingTarget = roadIdx to epIdx
                    },
                    onCancelOnlineSwitch = {
                        switchingTarget = null
                        switchAttempt = 0
                    },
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
                    .ifBlank { "AnimeSR" }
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
                            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AnimeSR")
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
        finalizeUnreportedLoadAsFailure()
        saveProgressNow()
        if (::mediaSession.isInitialized) {
            mediaSession.setNotificationVisible(false)
        }
        if (isTaskRoot) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
            )
        }
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, android.R.anim.fade_out)
        }
    }

    private fun saveProgressNow(captureExitFrame: Boolean = true) {
        if (!::engine.isInitialized || !::resumeStore.isInitialized) return
        val path = currentPathState.value
        if (path.isBlank()) return
        val st = engine.state.value
        val posMs = (engine.getCurrentPositionSec() * 1000.0).toLong().coerceAtLeast(0L)
        val durMs = (st.durationSec * 1000.0).toLong().let { if (it > 0L) it else fallbackDurationMs }
        val keptResume = resumeStore.save(path, posMs, durMs)
        if (!keptResume) {
            ThumbnailCache.clearExitFrame(applicationContext, path)
            return
        }
        if (!captureExitFrame || posMs < 500L) return
        val now = System.currentTimeMillis()
        if (lastExitCapturePath == path && now - lastExitCaptureWallMs < 1_500L) return
        lastExitCapturePath = path
        lastExitCaptureWallMs = now

        val tmpFile = File(cacheDir, "exit_snap_${System.nanoTime()}.jpg")
        val ok = engine.captureExitFrame(tmpFile)
        if (ok) {
            ThumbnailCache.saveExitFrameFromFile(applicationContext, path, tmpFile)
        } else {
            runCatching { tmpFile.delete() }
            ThumbnailCache.captureExitFrameAsync(applicationContext, path, posMs)
        }
    }

    private fun switchToFile(file: File) {
        finalizeUnreportedLoadAsFailure()
        saveProgressNow()
        activeRuleId = ""
        activeAnimeKey = ""
        activeIsFallbackSwitch = false
        loadToken += 1
        loadTokenState.value = loadToken
        resetLoadSessionCounters()
        OnlineEpisodeBridge.current = null
        onlineSessionState.value = null
        val nextPath = normalizeMediaPath(file.absolutePath)
        currentPathState.value = nextPath
        currentTitleState.value = file.name
        engine.resetZoomAndPan()
        val savedPos = resumeStore.get(nextPath)?.positionMs ?: 0L
        engine.open(nextPath, savedPos / 1000.0)
    }

    private fun switchToOnlineEntry(entry: NetworkStreamEntry) {
        saveProgressNow(captureExitFrame = false)
        engine.resetZoomAndPan()
        val savedPos = resumeStore.get(entry.url)?.positionMs ?: 0L
        openWithAdFilter(entry, startPosSec = savedPos / 1000.0)
    }

    /**
     * Routes .m3u8 streams through LocalHlsAdFilterProxy (strips inserted #EXT-X-DISCONTINUITY ad
     * blocks that reset the seek bar) before handing the URL to libmpv. Local files open directly.
     */
    private fun openWithAdFilter(entry: NetworkStreamEntry, startPosSec: Double) {
        if (SmbUri.isSmbUri(entry.url)) {
            currentPathState.value = entry.url
            currentTitleState.value = entry.title.ifBlank { entry.url.substringAfterLast('/') }
            finalizeUnreportedLoadAsFailure()
            activeRuleId = ""
            activeAnimeKey = ""
            activeIsFallbackSwitch = false
            loadToken += 1
            val thisToken = loadToken
            loadTokenState.value = thisToken
            resetLoadSessionCounters()
            lifecycleScope.launch {
                val parsed = SmbUri.parse(entry.url) ?: run {
                    Toast.makeText(this@PlayerActivity, "SMB 地址无效", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val bridge = SmbPlaybackBridge.current
                val server = withContext(Dispatchers.IO) {
                    if (bridge != null && bridge.server.id == parsed.first) {
                        bridge.server
                    } else {
                        SmbServerStore(this@PlayerActivity).getById(parsed.first)
                    }
                } ?: run {
                    Toast.makeText(this@PlayerActivity, "未找到对应的 SMB 服务器配置", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val knownSize = if (bridge != null && bridge.entry.relativePath == parsed.third) {
                    bridge.entry.sizeBytes
                } else 0L
                val proxyUrl = runCatching {
                    withContext(Dispatchers.IO) {
                        LocalSmbStreamProxy.registerVideo(server, parsed.third, knownSize)
                    }
                }.getOrElse { err ->
                    Toast.makeText(this@PlayerActivity, "SMB 打开失败：${err.message ?: "连接异常"}", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (loadToken != thisToken) return@launch
                engine.open(proxyUrl, startPosSec)
                // Auto-discover and attach matching same-directory subtitles asynchronously
                launch(Dispatchers.IO) {
                    val subs = SmbConnectionPool.findMatchingSubtitles(server, parsed.third)
                    val firstSub = subs.firstOrNull() ?: return@launch
                    val cached = LocalSmbStreamProxy.cacheSubtitleToLocal(this@PlayerActivity, server, firstSub)
                        ?: return@launch
                    delay(900L)
                    if (loadToken == thisToken) {
                        withContext(Dispatchers.Main) {
                            engine.addExternalSubtitle(cached.absolutePath)
                        }
                    }
                }
            }
            return
        }
        val isNet = entry.url.startsWith("http://", true) || entry.url.startsWith("https://", true)
        currentPathState.value = entry.url
        currentTitleState.value = entry.title.ifBlank { entry.url.substringAfterLast('/') }
        if (!isNet) {
            finalizeUnreportedLoadAsFailure()
            activeRuleId = ""
            activeAnimeKey = ""
            activeIsFallbackSwitch = false
            loadToken += 1
            loadTokenState.value = loadToken
            resetLoadSessionCounters()
            engine.open(entry.url, startPosSec, entry.audioUrl, entry.referer, entry.userAgent, entry.cookie)
            return
        }
        // New load token: the rule-id snapshot belongs to THIS load; a previous unreported load counts as failed
        finalizeUnreportedLoadAsFailure()
        val session = onlineSessionState.value
        val ruleId = session?.rule?.id.orEmpty()
        val animeKey = session?.animeKey.orEmpty()
        activeRuleId = ruleId
        activeAnimeKey = animeKey
        activeIsFallbackSwitch = AnimeSourceReliabilityStore.isFallbackSwitch(animeKey, ruleId)
        loadToken += 1
        loadTokenState.value = loadToken
        resetLoadSessionCounters()
        lifecycleScope.launch {
            val filtered = LocalHlsAdFilterProxy.filterIfNeeded(entry, ruleId)
            engine.open(filtered.url, startPosSec, filtered.audioUrl, filtered.referer, filtered.userAgent, filtered.cookie)
        }
    }

    /**
     * Leaving / switching before the first frame decoded counts as a failed play attempt for that
     * source — once per load token (a black-screen wait must never be invisible to the scoring).
     */
    private fun finalizeUnreportedLoadAsFailure() {
        settleSmoothness()
        val token = loadToken
        if (token == 0L || reportedToken == token || activeRuleId.isBlank()) return
        val width = if (::engine.isInitialized) engine.state.value.videoWidth else 0
        if (width == 0) {
            reportedToken = token
            // < 4s without a frame = user cancelled (wrong episode etc.) -> NOT a play failure.
            // >= 4s black screen without a frame = real failure, settled once per load token.
            val elapsed = android.os.SystemClock.elapsedRealtime() - loadStartedAtMs
            if (elapsed >= 4_000L) {
                AnimeSourceReliabilityStore.recordPlayFailure(activeRuleId)
                AnimeSourceReliabilityStore.markAnimeFailed(activeAnimeKey, activeRuleId, onlineSessionState.value?.activeRoad?.name.orEmpty())
            }
        }
    }

    private fun resetLoadSessionCounters() {
        val now = android.os.SystemClock.elapsedRealtime()
        loadStartedAtMs = now
        playedActiveMs = 0L
        firstFrameAtMs = 0L
        bufferingAccumMs = 0L
        bufferingStartMs = 0L
    }

    /**
     * Continuous-playback smoothness is settled ONCE per load token, only after the episode has been
     * watched continuously for >= 20s (rate = 1 - buffered/watched). Separate from start-up success.
     */
    private fun settleSmoothness() {
        val token = loadToken
        if (token == 0L || smoothnessSettledToken == token || reportedToken != token || activeRuleId.isBlank()) return
        if (firstFrameAtMs <= 0L) return
        val now = android.os.SystemClock.elapsedRealtime()
        val watched = now - firstFrameAtMs
        if (watched < 20_000L) return
        smoothnessSettledToken = token
        val buffered = bufferingAccumMs + if (bufferingStartMs > 0L) (now - bufferingStartMs).coerceAtLeast(0L) else 0L
        val rate = (1.0 - buffered.toDouble() / watched.toDouble()).coerceIn(0.0, 1.0)
        AnimeSourceReliabilityStore.recordSmoothness(activeRuleId, rate)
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
                    if ((change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) && ::engine.isInitialized) {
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
        if (!::engine.isInitialized) return super.onKeyDown(keyCode, event)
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
                engine.seekRelative(DEFAULT_SKIP_INTRO_SEC); true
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
            ?: normPath.substringAfterLast('/').ifBlank { "AnimeSR" }
        onlineSessionState.value = if (normPath.startsWith("http://", true) || normPath.startsWith("https://", true)) {
            OnlineEpisodeBridge.current
        } else null
        engine.resetZoomAndPan()
        val resumeMs = intent.getLongExtra(EXTRA_RESUME_MS, 0L)
        fallbackDurationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
        openWithAdFilter(
            NetworkStreamEntry(
                url = normPath,
                title = currentTitleState.value,
                referer = intent.getStringExtra(EXTRA_REFERER).orEmpty(),
                userAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty(),
                cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty(),
                audioUrl = intent.getStringExtra(EXTRA_AUDIO_URL).orEmpty()
            ),
            startPosSec = resumeMs / 1000.0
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
        finalizeUnreportedLoadAsFailure()
        runCatching { unregisterReceiver(noisyReceiver) }
        runCatching { unregisterReceiver(pipActionReceiver) }
        if (::mediaSession.isInitialized) {
            mediaSession.release()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ::audioManager.isInitialized) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
        if (::engine.isInitialized) {
            engine.destroy()
        }
        // Release HLS & SMB proxy sessions (prefetch jobs, caches, and open SMB handles) for this playback
        LocalHlsAdFilterProxy.reset()
        LocalSmbStreamProxy.reset()
        super.onDestroy()
    }
}
