package com.animesr.player.ui.player

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.BatteryManager
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.animesr.player.data.DEFAULT_SKIP_INTRO_SEC
import com.animesr.player.data.MediaNameCleaner
import com.animesr.player.data.OnlineEpisodeSession
import com.animesr.player.data.PlayEndMode
import com.animesr.player.data.PlaybackPrefs
import com.animesr.player.data.SeekPreviewProvider
import com.animesr.player.data.SleepTimerPreset
import com.animesr.player.data.TransitionCoverBridge
import com.animesr.player.data.formatDuration
import com.animesr.player.data.normalizeMediaPath
import com.animesr.player.engine.*
import com.animesr.player.ui.library.qBounceClickable
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.hyperGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class GestureHudState(
    val icon: String,
    val label: String,
    val progress: Float? = null,
    val showPreview: Boolean = false
)

@Composable
fun PlayerScreen(
    engine: MpvEngine,
    title: String,
    currentPath: String,
    siblings: List<File>,
    onlineSession: OnlineEpisodeSession? = null,
    switchingLabel: String? = null,
    onBackToLibrary: () -> Unit,
    onSwitchFile: (File) -> Unit,
    onSwitchOnlineEpisode: (roadIdx: Int, epIdx: Int) -> Unit = { _, _ -> },
    onCancelOnlineSwitch: () -> Unit = {},
    onEnterPip: () -> Unit,
    onImportSubtitle: () -> Unit,
    onAdjustBrightness: (Float) -> Int,
    onAdjustVolume: (Float) -> Int,
    isLandscape: Boolean = true,
    onToggleOrientation: () -> Unit = {},
    onCaptureScreenshot: ((Boolean) -> Unit) -> Unit = {},
    onBackgroundPlayEnabled: () -> Unit = {},
    onHudActiveChanged: (controlsOpen: Boolean, telemetryActive: Boolean) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val state by engine.state.collectAsState()
    val quality by engine.quality.collectAsState()

    LaunchedEffect(Unit) { PlaybackPrefs.ensureLoaded(context) }
    val playbackPrefs by PlaybackPrefs.config.collectAsState()
    var sleepTimerPreset by remember { mutableStateOf(SleepTimerPreset.OFF) }
    var sleepRemainingSec by remember { mutableIntStateOf(0) }
    var autoNextSeconds by remember(currentPath) { mutableIntStateOf(-1) }
    var autoNextDismissed by remember(currentPath) { mutableStateOf(false) }

    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(SideSheetTab.NONE) }
    var locked by remember { mutableStateOf(false) }
    var debugOverlay by remember { mutableStateOf(QualityPrefs.loadDebugOverlay(context)) }
    var scaleMode by remember(currentPath) { mutableIntStateOf(0) }
    var subDelay by remember(currentPath) { mutableDoubleStateOf(0.0) }
    var gestureHud by remember { mutableStateOf<GestureHudState?>(null) }
    var lastVerticalHud by remember { mutableStateOf<GestureHudState?>(null) }
    var lastCenterHud by remember { mutableStateOf<GestureHudState?>(null) }
    var holdSpeedActive by remember { mutableStateOf(false) }
    var speedBeforeHold by remember { mutableDoubleStateOf(1.0) }
    var draggingProgress by remember { mutableStateOf<Double?>(null) }
    var seekBarDragging by remember { mutableStateOf(false) }
    var pendingSeekTarget by remember(currentPath) { mutableStateOf<Double?>(null) }
    var videoScale by remember(currentPath) { mutableFloatStateOf(1.0f) }

    LaunchedEffect(pendingSeekTarget) {
        if (pendingSeekTarget != null) {
            delay(950)
            pendingSeekTarget = null
        }
    }
    LaunchedEffect(state.positionSec, pendingSeekTarget) {
        val target = pendingSeekTarget
        if (target != null && abs(state.positionSec - target) < 1.2) {
            pendingSeekTarget = null
        }
    }
    var videoPanX by remember(currentPath) { mutableFloatStateOf(0.0f) }
    var videoPanY by remember(currentPath) { mutableFloatStateOf(0.0f) }
    var previewBitmap by remember(currentPath) { mutableStateOf<Bitmap?>(null) }

    val previewProvider = remember(currentPath) { SeekPreviewProvider(context, currentPath) }
    DisposableEffect(previewProvider) {
        onDispose { previewProvider.release() }
    }
    val previewBucket = draggingProgress?.let { (it.coerceAtLeast(0.0) / 2.0).toInt() }
    LaunchedEffect(previewBucket, previewProvider) {
        val pos = draggingProgress
        if (pos == null) {
            previewBitmap = null
        } else {
            previewProvider.getCached(pos)?.let { previewBitmap = it }
            val bmp = previewProvider.loadFrame(pos)
            if (bmp != null) previewBitmap = bmp
        }
    }

    LaunchedEffect(controlsVisible, debugOverlay, activeSheet) {
        val controlsOpen = controlsVisible || activeSheet != SideSheetTab.NONE
        onHudActiveChanged(controlsOpen, controlsOpen || debugOverlay)
    }

    val currentIndex = remember(siblings, currentPath) {
        siblings.indexOfFirst { normalizeMediaPath(it.absolutePath) == currentPath }
    }
    val nextLocalEpisode = remember(siblings, currentIndex) {
        if (currentIndex in 0 until siblings.lastIndex) siblings[currentIndex + 1] else null
    }
    val hasPrevEp = if (onlineSession != null) onlineSession.hasPrev else currentIndex > 0
    val hasNextEp = if (onlineSession != null) onlineSession.hasNext else nextLocalEpisode != null
    val totalEpisodeCount = onlineSession?.episodes?.size ?: siblings.size
    val hasEpisodeDrawer = totalEpisodeCount > 1 || (onlineSession?.roads?.size ?: 0) > 1
    val nextEpisodeDisplayName = remember(onlineSession, nextLocalEpisode) {
        if (onlineSession != null && onlineSession.hasNext) {
            val nextCh = onlineSession.episodes.getOrNull(onlineSession.episodeIndex + 1)
            if (nextCh != null) "${onlineSession.animeTitle} · ${nextCh.title}" else null
        } else {
            nextLocalEpisode?.nameWithoutExtension
        }
    }

    fun triggerPrevEpisode() {
        if (onlineSession != null && onlineSession.hasPrev) {
            onSwitchOnlineEpisode(onlineSession.roadIndex, onlineSession.episodeIndex - 1)
        } else if (currentIndex > 0) {
            onSwitchFile(siblings[currentIndex - 1])
        }
    }

    fun triggerNextEpisode() {
        if (onlineSession != null && onlineSession.hasNext) {
            onSwitchOnlineEpisode(onlineSession.roadIndex, onlineSession.episodeIndex + 1)
        } else if (nextLocalEpisode != null) {
            onSwitchFile(nextLocalEpisode)
        }
    }

    // Sleep timer countdown
    LaunchedEffect(sleepTimerPreset) {
        if (sleepTimerPreset.minutes > 0) {
            sleepRemainingSec = sleepTimerPreset.minutes * 60
            while (sleepRemainingSec > 0) {
                delay(1000)
                if (!state.paused) {
                    sleepRemainingSec -= 1
                }
            }
            if (sleepTimerPreset.minutes > 0) {
                engine.setPaused(true)
                sleepTimerPreset = SleepTimerPreset.OFF
                gestureHud = GestureHudState("timer", "睡眠定时已暂停")
            }
        } else {
            sleepRemainingSec = 0
        }
    }

    // EOF handler: sleep-at-end-of-episode OR 3-second auto-next countdown
    LaunchedEffect(state.eofReached, currentPath, playbackPrefs.playEndMode, sleepTimerPreset, autoNextDismissed) {
        if (!state.eofReached || autoNextDismissed) {
            autoNextSeconds = -1
            return@LaunchedEffect
        }
        if (sleepTimerPreset == SleepTimerPreset.END_OF_EPISODE) {
            engine.setPaused(true)
            sleepTimerPreset = SleepTimerPreset.OFF
            gestureHud = GestureHudState("timer", "本集已播完 · 定时暂停")
            return@LaunchedEffect
        }
        if (playbackPrefs.playEndMode == PlayEndMode.AUTO_NEXT && hasNextEp) {
            for (sec in 3 downTo 1) {
                if (autoNextDismissed || !state.eofReached) {
                    autoNextSeconds = -1
                    return@LaunchedEffect
                }
                autoNextSeconds = sec
                delay(1000)
            }
            if (!autoNextDismissed && state.eofReached) {
                autoNextSeconds = -1
                triggerNextEpisode()
            }
        }
    }

    // System back closes drawer first, otherwise returns cleanly to Media Library Home
    BackHandler {
        if (activeSheet != SideSheetTab.NONE) {
            activeSheet = SideSheetTab.NONE
        } else {
            onBackToLibrary()
        }
    }

    // Power telemetry (polled off main thread ONLY when debugOverlay is enabled)
    var powerText by remember { mutableStateOf("") }
    LaunchedEffect(debugOverlay) {
        if (!debugOverlay) {
            powerText = ""
            return@LaunchedEffect
        }
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        while (debugOverlay) {
            val text = withContext(Dispatchers.IO) {
                val intent = runCatching { context.registerReceiver(null, batteryFilter) }.getOrNull()
                val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
                val pct = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
                val currentUa = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
                val ma = abs(currentUa) / 1000f
                val watts = (ma * voltageMv) / 1_000_000f
                if (ma > 1f) {
                    String.format(Locale.ROOT, "%.0fmA · %.1fW · %d%% · %.1f°C", ma, watts, pct, tempC)
                } else {
                    String.format(Locale.ROOT, "%d%% · %.1f°C", pct, tempC)
                }
            }
            powerText = text
            delay(1500)
        }
    }

    // Auto-hide controls safely (never while paused, drawer open, scrubbing, or hold-speeding)
    LaunchedEffect(controlsVisible, state.paused, activeSheet, draggingProgress, holdSpeedActive) {
        if (controlsVisible && !state.paused && activeSheet == SideSheetTab.NONE && draggingProgress == null && !holdSpeedActive) {
            delay(4000)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureHud) {
        val current = gestureHud ?: return@LaunchedEffect
        val isVert = current.icon == "bright" || current.icon == "vol"
        if (isVert) lastVerticalHud = current else lastCenterHud = current
        delay(if (isVert) 1_100L else 850L)
        if (gestureHud === current) gestureHud = null
    }

    val transitionCover = remember(currentPath) {
        TransitionCoverBridge.consume(currentPath)?.asImageBitmap()
    }
    var firstFrameReady by remember(currentPath) { mutableStateOf(transitionCover == null) }
    LaunchedEffect(currentPath, state.videoWidth, state.estimatedFps, state.playbackError) {
        if (!firstFrameReady && ((state.videoWidth > 0 && state.estimatedFps > 0.5) || state.playbackError != null)) {
            delay(50)
            firstFrameReady = true
            TransitionCoverBridge.clear()
        }
    }
    LaunchedEffect(currentPath) {
        if (!firstFrameReady) {
            delay(1350)
            firstFrameReady = true
            TransitionCoverBridge.clear()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. Hardware SurfaceView
        AndroidView(
            factory = { ctx -> engine.createSurfaceView(ctx) },
            modifier = Modifier.fillMaxSize()
        )

        // 1.5 Seamless Zero-Black-Flash Cover Bridge
        AnimatedVisibility(
            visible = !firstFrameReady && transitionCover != null,
            exit = fadeOut(tween(220)),
            modifier = Modifier.fillMaxSize()
        ) {
            transitionCover?.let { cover ->
                Image(
                    bitmap = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().background(Color.Black)
                )
            }
        }

        // 2. Anti-Misoperation Tablet Gesture Layer
        PlayerGestureOverlay(
            locked = locked,
            drawerOpen = activeSheet != SideSheetTab.NONE,
            durationSec = state.durationSec,
            getCurrentPosSec = { engine.getCurrentPositionSec() },
            onSingleTap = {
                if (activeSheet != SideSheetTab.NONE) {
                    activeSheet = SideSheetTab.NONE
                } else {
                    controlsVisible = !controlsVisible
                }
            },
            onDoubleTapLeft = {
                engine.seekRelative(-10.0)
                gestureHud = GestureHudState("seek", "−10s")
            },
            onDoubleTapCenter = { engine.togglePause() },
            onDoubleTapRight = {
                engine.seekRelative(10.0)
                gestureHud = GestureHudState("seek", "+10s")
            },
            onLongPressStart = {
                speedBeforeHold = state.speed
                holdSpeedActive = true
                engine.setSpeed(playbackPrefs.holdSpeed)
            },
            onLongPressEnd = {
                if (holdSpeedActive) {
                    holdSpeedActive = false
                    engine.setSpeed(speedBeforeHold)
                }
            },
            onSeekPreview = { target, delta ->
                draggingProgress = target
                val sign = if (delta >= 0) "+" else ""
                gestureHud = GestureHudState(
                    icon = "seek",
                    label = "${formatDuration((target.coerceAtLeast(0.0) * 1000).toLong())}  ($sign${delta.roundToInt()}s)",
                    showPreview = true
                )
            },
            onSeekCommit = { target ->
                pendingSeekTarget = target
                draggingProgress = null
                engine.seekAbsolute(target)
            },
            onSeekCancel = { draggingProgress = null },
            onBrightnessDelta = { delta ->
                val pct = onAdjustBrightness(delta)
                gestureHud = GestureHudState("bright", "亮度 $pct%", pct / 100f)
            },
            onVolumeDelta = { delta ->
                val pct = onAdjustVolume(delta)
                gestureHud = GestureHudState("vol", "音量 $pct%", pct / 100f)
            },
            onPinchTransform = { zoomDelta, panDxNorm, panDyNorm ->
                val nextScale = (videoScale * zoomDelta).coerceIn(0.75f, 3.5f)
                val maxPan = ((nextScale - 1f) / (2f * nextScale)).coerceAtLeast(0f)
                val nextPanX = if (nextScale <= 1.02f) 0f else (videoPanX + panDxNorm / nextScale).coerceIn(-maxPan, maxPan)
                val nextPanY = if (nextScale <= 1.02f) 0f else (videoPanY + panDyNorm / nextScale).coerceIn(-maxPan, maxPan)
                videoScale = nextScale
                videoPanX = nextPanX
                videoPanY = nextPanY
                engine.setVideoZoomAndPan(nextScale, nextPanX, nextPanY)
                gestureHud = GestureHudState(
                    icon = "zoom",
                    label = String.format(Locale.ROOT, "缩放 %.2f×", nextScale)
                )
            }
        )

        // 3. Telemetry Pill (Debug Overlay)
        if (debugOverlay) {
            val srRunning = !state.comparingOriginal && quality.superResEnabled
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 22.dp, top = if (controlsVisible) 86.dp else 20.dp)
                    .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = String.format(
                            Locale.ROOT,
                            "%d×%d · %s · %s / %s · %s",
                            state.videoWidth, state.videoHeight,
                            if (srRunning) "超分开" else "原画",
                            "${state.voCurrent.ifBlank { quality.backend.mpvVo }}(${state.gpuApiCurrent.ifBlank { "gl" }})",
                            state.hwdecCurrent.ifBlank { quality.hwDec.mpvValue },
                            when {
                                state.hdrActive && state.sourceIsNativeHdr -> "硬件HDR10"
                                state.hdrActive -> "Vulkan HDR10"
                                state.gpuApiCurrent == "vulkan" -> "Vulkan SDR"
                                else -> "OpenGL SDR"
                            }
                        ),
                        color = Color(0xFF9DF0B8),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = String.format(
                            Locale.ROOT,
                            "FPS %.1f / %.1f · 丢帧 %d · Shader(%d) · %s",
                            state.estimatedFps, state.containerFps,
                            state.frameDrops,
                            if (state.comparingOriginal) 0 else state.activeShaders.size,
                            powerText
                        ),
                        color = PlayerTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (state.comparingOriginal) {
                        Text("对比原画中", color = CinemaColors.Warning, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    state.lastShaderError?.let { err ->
                        Text("Shader 错误: $err", color = CinemaColors.Danger, fontSize = 11.sp)
                    }
                }
            }
        }

        // 4. Hold-Speed Indicator Pill
        AnimatedVisibility(
            visible = holdSpeedActive,
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp)
        ) {
            Row(
                modifier = Modifier
                    .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 10.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.FastForward, null, tint = CinemaColors.Accent, modifier = Modifier.size(17.dp))
                Text(
                    String.format(Locale.ROOT, "%.1f× 倍速中", playbackPrefs.holdSpeed),
                    color = PlayerTextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }

        // Zoom Reset Pill
        AnimatedVisibility(
            visible = abs(videoScale - 1f) > 0.03f && !holdSpeedActive && !state.comparingOriginal,
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp)
        ) {
            Row(
                modifier = Modifier
                    .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp)) {
                        videoScale = 1f
                        videoPanX = 0f
                        videoPanY = 0f
                        engine.resetZoomAndPan()
                        gestureHud = GestureHudState("zoom", "已复位 1.00×")
                    }
                    .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 10.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.CenterFocusWeak, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                Text(
                    String.format(Locale.ROOT, "%.2f× · 复位", videoScale),
                    color = PlayerTextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }

        // 4.5 Live Online Episode Switching Pill
        AnimatedVisibility(
            visible = switchingLabel != null,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
        ) {
            switchingLabel?.let { lbl ->
                Row(
                    modifier = Modifier
                        .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 10.dp)
                        .padding(start = 15.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        color = CinemaColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(lbl, color = PlayerTextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Box(
                        modifier = Modifier
                            .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp), onClick = onCancelOnlineSwitch)
                            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("取消", color = PlayerTextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // 5. Gesture HUD: authentic HyperOS 3 Control Center vertical liquid-fill capsules
        //    Uses native SurfaceFlinger cross-window blur sub-window (API 31+) with
        //    FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so vertical gesture scrubbing never interrupts.
        val vHudCrossWindowBlur = rememberCrossWindowBlurEnabled()
        val vHudDensity = LocalDensity.current
        val showVerticalHud = gestureHud?.let { it.icon == "bright" || it.icon == "vol" } == true
        val verticalHudData = if (showVerticalHud) gestureHud else lastVerticalHud
        val verticalIsBright = verticalHudData?.icon == "bright"

        if (vHudCrossWindowBlur) {
            val capWidthPx = with(vHudDensity) { 56.dp.roundToPx() }
            val capHeightPx = with(vHudDensity) { 186.dp.roundToPx() }
            val capOffsetXPx = with(vHudDensity) { 28.dp.roundToPx() }
            HyperBlurSubWindow(
                visible = showVerticalHud && verticalHudData != null,
                widthPx = capWidthPx,
                heightPx = capHeightPx,
                gravity = (if (verticalIsBright) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL,
                offsetXPx = capOffsetXPx,
                cornerRadius = 16.dp,
                blurRadius = 40.dp,
                touchable = false
            ) {
                verticalHudData?.let { hud ->
                    HyperVerticalCapsuleSlider(
                        isBrightness = hud.icon == "bright",
                        progress = hud.progress ?: 0f,
                        onDelta = null,
                        nativeWindowBlur = true
                    )
                }
            }
        } else {
            AnimatedVisibility(
                visible = showVerticalHud && verticalHudData != null,
                enter = fadeIn(tween(110)) + scaleIn(initialScale = 0.90f),
                exit = fadeOut(tween(170)),
                modifier = Modifier
                    .align(if (verticalIsBright) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 28.dp)
            ) {
                verticalHudData?.let { hud ->
                    HyperVerticalCapsuleSlider(
                        isBrightness = hud.icon == "bright",
                        progress = hud.progress ?: 0f,
                        onDelta = { delta ->
                            val pct = if (hud.icon == "bright") onAdjustBrightness(delta) else onAdjustVolume(delta)
                            gestureHud = GestureHudState(hud.icon, "${if (hud.icon == "bright") "亮度" else "音量"} $pct%", pct / 100f)
                        },
                        nativeWindowBlur = false
                    )
                }
            }
        }

        val showCenterHud = gestureHud?.let { it.icon != "bright" && it.icon != "vol" } == true
        val centerHudData = if (showCenterHud) gestureHud else lastCenterHud
        AnimatedVisibility(
            visible = showCenterHud && centerHudData != null,
            enter = fadeIn(tween(110)) + scaleIn(initialScale = 0.93f),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            centerHudData?.let { hud ->
                Box(
                    modifier = Modifier.hyperGlass(HyperGlassLevel.Theater, cornerRadius = 20.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .widthIn(min = 126.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val bmp = if (hud.showPreview) previewBitmap else null
                        val previewImg = remember(bmp) { bmp?.asImageBitmap() }
                        if (previewImg != null) {
                            Image(
                                bitmap = previewImg,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 200.dp, height = 112.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (hud.icon) {
                                    "timer" -> Icons.Rounded.Bedtime
                                    "zoom" -> Icons.Rounded.ZoomIn
                                    "shot" -> Icons.Rounded.PhotoCamera
                                    else -> Icons.Rounded.FastForward
                                },
                                contentDescription = null,
                                tint = PlayerTextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                hud.label,
                                color = PlayerTextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }
            }
        }

        // First-frame watchdog
        var firstFrameTimedOut by remember(currentPath) { mutableStateOf(false) }
        LaunchedEffect(currentPath, state.videoWidth, state.playbackError) {
            if (state.videoWidth == 0 && state.playbackError == null) {
                delay(12_000L)
                val latest = engine.state.value
                if (latest.videoWidth == 0 && latest.playbackError == null) firstFrameTimedOut = true
            } else {
                firstFrameTimedOut = false
            }
        }

        if (state.videoWidth == 0 && state.playbackError == null && !firstFrameTimedOut) {
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 10.dp)
                    .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.dp, modifier = Modifier.size(17.dp))
                Text("连接视频流…", color = PlayerTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                val backRetryShape = remember { RoundedCornerShape(10.dp) }
                Box(
                    modifier = Modifier
                        .qBounceClickable(scaleDown = 0.93f, shape = backRetryShape, onClick = onBackToLibrary)
                        .clip(backRetryShape)
                        .background(Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE9EEF7))))
                        .padding(horizontal = 13.dp, vertical = 6.dp)
                ) {
                    Text("返回换源", color = PlayerPorcelainInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (state.buffering && state.playbackError == null && !firstFrameTimedOut) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(52.dp)
                    .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 26.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = PlayerTextPrimary, strokeWidth = 2.4.dp, modifier = Modifier.size(22.dp))
            }
        }

        // Friendly playback error overlay
        val shownError = state.playbackError
            ?: if (firstFrameTimedOut) "连接超时" else null
        shownError?.let { errMsg ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 440.dp)
                    .padding(horizontal = 24.dp)
                    .hyperGlass(HyperGlassLevel.TheaterDrawer, cornerRadius = 16.dp)
                    .padding(horizontal = 26.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = CinemaColors.Danger, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text("无法播放该视频源", color = PlayerTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    errMsg,
                    color = PlayerTextSecondary,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(18.dp))
                val errActionShape = remember { RoundedCornerShape(10.dp) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (hasEpisodeDrawer) {
                        Box(
                            modifier = Modifier
                                .height(38.dp)
                                .qBounceClickable(scaleDown = 0.93f, shape = errActionShape) {
                                    activeSheet = SideSheetTab.EPISODES
                                }
                                .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("选集", color = PlayerTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(38.dp)
                            .qBounceClickable(scaleDown = 0.93f, shape = errActionShape, onClick = onBackToLibrary)
                            .clip(errActionShape)
                            .background(Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE9EEF7))))
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("返回重选源", color = PlayerPorcelainInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 6. Floating HyperOS Soft-Light Glass Top & Bottom HUD
        //    GPU-only spring choreography (0 recomposition per animation frame!)
        val chromeVisible = controlsVisible && !locked && activeSheet == SideSheetTab.NONE
        val hudProgressState = animateFloatAsState(
            targetValue = if (chromeVisible) 1f else 0f,
            animationSpec = if (chromeVisible) {
                spring(dampingRatio = 0.82f, stiffness = 380f)
            } else {
                tween(durationMillis = 190)
            },
            label = "playerHudSpring"
        )
        val density = LocalDensity.current
        val topSlidePx = with(density) { 36.dp.toPx() }
        val bottomSlidePx = with(density) { 48.dp.toPx() }
        val cfg = LocalConfiguration.current
        val screenWdp = cfg.screenWidthDp.toFloat()
        val screenHdp = cfg.screenHeightDp.toFloat()
        // Exact 16:9 letterbox height on 3:2 tablets (e.g. 1363.2x908.8dp -> 71.0dp top & bottom)
        val letterboxDp = if (isLandscape && screenHdp > 0f && screenWdp / screenHdp < 1.72f) {
            ((screenHdp - screenWdp * 9f / 16f) * 0.5f).coerceIn(48f, 84f).dp
        } else 0.dp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val parked = !chromeVisible && hudProgressState.value <= 0.005f
                    if (parked) {
                        layout(0, 0) {}
                    } else {
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            placeable.place(0, 0)
                        }
                    }
                }
        ) {
            // Subtle edge scrims strictly bounded inside letterbox bars
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(if (letterboxDp > 0.dp) letterboxDp else 72.dp)
                    .graphicsLayer { alpha = hudProgressState.value.coerceIn(0f, 1f) * 0.85f }
                    .background(Brush.verticalGradient(listOf(Color(0xCC04060B), Color.Transparent)))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(if (letterboxDp > 0.dp) letterboxDp else if (isLandscape) 96.dp else 132.dp)
                    .graphicsLayer { alpha = hudProgressState.value.coerceIn(0f, 1f) * 0.90f }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDC04060B))))
            )

            // TOP BAR
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .then(if (letterboxDp > 0.dp) Modifier.height(letterboxDp) else Modifier)
                    .graphicsLayer {
                        val p = hudProgressState.value
                        alpha = p.coerceIn(0f, 1f)
                        translationY = -(1f - p) * topSlidePx
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {}
                        .padding(
                            horizontal = if (isLandscape) 20.dp else 12.dp,
                            vertical = if (letterboxDp > 0.dp) 0.dp else if (isLandscape) 12.dp else 8.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val isCompactLandscape = isLandscape && LocalConfiguration.current.screenWidthDp < 960
                    val topCtrlH = if (isCompactLandscape) 34.dp else 38.dp

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        HyperPlayerCircleButton(
                            icon = PlayerIcons.Back,
                            contentDescription = "返回主页",
                            size = topCtrlH,
                            onClick = onBackToLibrary
                        )
                        Spacer(Modifier.width(if (isLandscape) 12.dp else 8.dp))
                        Text(
                            MediaNameCleaner.cleanDisplayTitle(title),
                            color = PlayerTextPrimary,
                            fontSize = if (isLandscape) 15.sp else 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isLandscape) 8.dp else 6.dp)
                    ) {
                        if (isLandscape) {
                            val compareInteraction = remember { MutableInteractionSource() }
                            val isPressed by compareInteraction.collectIsPressedAsState()
                            LaunchedEffect(isPressed) {
                                engine.setComparingOriginal(isPressed)
                            }
                            DisposableEffect(Unit) {
                                onDispose { engine.setComparingOriginal(false) }
                            }
                            HyperPlayerPill(
                                text = if (isPressed) "原画中" else "对比",
                                active = isPressed,
                                leadingIcon = PlayerIcons.Compare,
                                height = topCtrlH,
                                interactionSource = compareInteraction,
                                onClick = {}
                            )
                        }

                        HyperPlayerPill(
                            text = "超分",
                            active = quality.superResEnabled,
                            leadingDot = true,
                            height = topCtrlH,
                            onClick = { engine.applyQuality(quality.withSuperRes(!quality.superResEnabled)) }
                        )

                        HyperPlayerCircleButton(
                            icon = PlayerIcons.Sliders,
                            contentDescription = "更多设置",
                            active = activeSheet == SideSheetTab.MORE,
                            size = topCtrlH,
                            onClick = { activeSheet = SideSheetTab.MORE }
                        )
                    }
                }
            }

            // BOTTOM BAR
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = hudProgressState.value
                        alpha = p.coerceIn(0f, 1f)
                        translationY = (1f - p) * bottomSlidePx
                    }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isLandscape) 20.dp else 12.dp,
                            vertical = if (letterboxDp > 0.dp) 0.dp else 4.dp
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Unclipped floating seekbar thumbnail preview
                    AnimatedVisibility(
                        visible = seekBarDragging && draggingProgress != null,
                        enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.94f),
                        exit = fadeOut(tween(100))
                    ) {
                        val pos = (draggingProgress ?: 0.0).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                        val bmp = previewBitmap
                        val previewImg = remember(bmp) { bmp?.asImageBitmap() }
                        Box(
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 16.dp)
                        ) {
                            if (previewImg != null) {
                                Box(modifier = Modifier.size(width = 192.dp, height = 108.dp)) {
                                    Image(
                                        bitmap = previewImg,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(28.dp)
                                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD806080E))))
                                    )
                                    Text(
                                        text = formatDuration((pos * 1000).toLong()),
                                        color = PlayerTextPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = 4.dp)
                                    )
                                }
                            } else {
                                Text(
                                    text = formatDuration((pos * 1000).toLong()),
                                    color = PlayerTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (letterboxDp > 0.dp) 20.dp else 4.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {},
                        verticalArrangement = Arrangement.Center
                    ) {
                        val rawDisplayPos = draggingProgress ?: pendingSeekTarget ?: state.positionSec
                        val displayPos = rawDisplayPos.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                        val safeDur = state.durationSec.takeIf { it.isFinite() && it > 0.0 } ?: 0.1
                        val safeBuf = state.bufferedSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0

                        // Row 1: CinemaSeekBar flanked by tabular timecodes
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                formatDuration((displayPos * 1000).toLong()),
                                color = PlayerTextPrimary,
                                fontSize = if (isLandscape) 11.5.sp else 11.sp,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                textAlign = TextAlign.Start,
                                modifier = Modifier.width(if (isLandscape) 48.dp else 42.dp)
                            )
                            CinemaSeekBar(
                                positionSec = displayPos,
                                bufferedSec = safeBuf,
                                durationSec = safeDur,
                                onScrub = {
                                    seekBarDragging = true
                                    draggingProgress = it
                                },
                                onScrubEnd = { target ->
                                    seekBarDragging = false
                                    pendingSeekTarget = target
                                    draggingProgress = null
                                    engine.seekAbsolute(target)
                                },
                                onScrubCancel = {
                                    seekBarDragging = false
                                    draggingProgress = null
                                },
                                modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                            )
                            Text(
                                formatDuration((safeDur.let { if (state.durationSec > 0.0) it else 0.0 } * 1000).toLong()),
                                color = PlayerTextSecondary,
                                fontSize = if (isLandscape) 11.5.sp else 11.sp,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(if (isLandscape) 48.dp else 42.dp)
                            )
                        }

                        Spacer(Modifier.height(if (isLandscape) (if (letterboxDp > 0.dp) 8.dp else 4.dp) else 8.dp))

                        if (!isLandscape) {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                HyperPlayerCircleButton(PlayerIcons.Unlock, "锁屏") {
                                    locked = true
                                    controlsVisible = false
                                }
                                HyperTransportCapsule(
                                    paused = state.paused,
                                    showEpisodeSkip = false,
                                    hasPrev = false,
                                    hasNext = false,
                                    compact = true,
                                    onPrev = {},
                                    onSeekBack = { engine.seekRelative(-10.0) },
                                    onTogglePlay = { engine.togglePause() },
                                    onSeekForward = { engine.seekRelative(10.0) },
                                    onNext = {}
                                )
                                HyperPlayerCircleButton(PlayerIcons.Fullscreen, "横屏全屏", onClick = onToggleOrientation)
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                            ) {
                                val speeds = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
                                HyperPlayerPill(
                                    text = String.format(Locale.ROOT, "%.2gx", state.speed),
                                    active = abs(state.speed - 1.0) > 0.01,
                                    onClick = {
                                        val idx = speeds.indexOfFirst { abs(it - state.speed) < 0.05 }
                                        engine.setSpeed(speeds[(idx + 1) % speeds.size])
                                    }
                                )
                                HyperPlayerPill(
                                    text = "跳过片头",
                                    active = false,
                                    onClick = {
                                        engine.seekRelative(DEFAULT_SKIP_INTRO_SEC)
                                        gestureHud = GestureHudState("seek", "已跳过片头 +85s")
                                    }
                                )
                                if (hasEpisodeDrawer) {
                                    HyperPlayerPill(
                                        text = "选集",
                                        active = activeSheet == SideSheetTab.EPISODES,
                                        onClick = { activeSheet = SideSheetTab.EPISODES }
                                    )
                                }
                                HyperPlayerCircleButton(PlayerIcons.Subtitles, "音轨与字幕", activeSheet == SideSheetTab.TRACKS) {
                                    activeSheet = SideSheetTab.TRACKS
                                }
                                HyperPlayerCircleButton(PlayerIcons.Sliders, "更多", activeSheet == SideSheetTab.MORE) {
                                    activeSheet = SideSheetTab.MORE
                                }
                            }
                        } else {
                            val isCompactLandscape = LocalConfiguration.current.screenWidthDp < 960
                            val ctrlH = if (isCompactLandscape) 38.dp else 44.dp
                            val podGap = if (isCompactLandscape) 6.dp else 8.dp
                            Box(modifier = Modifier.fillMaxWidth().height(ctrlH)) {
                                // Left pod
                                Row(
                                    modifier = Modifier.align(Alignment.CenterStart),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(podGap)
                                ) {
                                    HyperPlayerCircleButton(PlayerIcons.Unlock, "锁屏", size = ctrlH) {
                                        locked = true
                                        controlsVisible = false
                                    }
                                    val speeds = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
                                    HyperPlayerPill(
                                        text = String.format(Locale.ROOT, "%.2gx", state.speed),
                                        active = abs(state.speed - 1.0) > 0.01,
                                        height = ctrlH,
                                        onClick = {
                                            val idx = speeds.indexOfFirst { abs(it - state.speed) < 0.05 }
                                            engine.setSpeed(speeds[(idx + 1) % speeds.size])
                                        }
                                    )
                                    if (!isCompactLandscape) {
                                        val scaleNames = listOf("适应", "铺满", "16:9", "4:3")
                                        HyperPlayerPill(
                                            text = scaleNames[scaleMode.coerceIn(0, scaleNames.lastIndex)],
                                            active = scaleMode != 0,
                                            height = ctrlH,
                                            onClick = {
                                                scaleMode = (scaleMode + 1) % scaleNames.size
                                                videoScale = 1f
                                                videoPanX = 0f
                                                videoPanY = 0f
                                                engine.setScaleMode(scaleMode)
                                            }
                                        )
                                    }
                                    HyperPlayerPill(
                                        text = "跳过片头",
                                        active = false,
                                        height = ctrlH,
                                        onClick = {
                                            engine.seekRelative(DEFAULT_SKIP_INTRO_SEC)
                                            gestureHud = GestureHudState("seek", "已跳过片头 +85s")
                                        }
                                    )
                                }

                                // Center HyperOS transport capsule
                                HyperTransportCapsule(
                                    paused = state.paused,
                                    showEpisodeSkip = hasEpisodeDrawer && !isCompactLandscape,
                                    hasPrev = hasPrevEp,
                                    hasNext = hasNextEp,
                                    compact = isCompactLandscape,
                                    onPrev = { triggerPrevEpisode() },
                                    onSeekBack = { engine.seekRelative(-10.0) },
                                    onTogglePlay = { engine.togglePause() },
                                    onSeekForward = { engine.seekRelative(10.0) },
                                    onNext = { triggerNextEpisode() },
                                    modifier = Modifier.align(Alignment.Center)
                                )

                                // Right pod
                                Row(
                                    modifier = Modifier.align(Alignment.CenterEnd),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(podGap)
                                ) {
                                    if (hasEpisodeDrawer) {
                                        HyperPlayerPill(
                                            text = "选集 $totalEpisodeCount",
                                            active = activeSheet == SideSheetTab.EPISODES,
                                            height = ctrlH,
                                            onClick = { activeSheet = SideSheetTab.EPISODES }
                                        )
                                    }
                                    HyperPlayerCircleButton(
                                        PlayerIcons.Subtitles,
                                        "音轨与字幕",
                                        active = activeSheet == SideSheetTab.TRACKS,
                                        size = ctrlH
                                    ) { activeSheet = SideSheetTab.TRACKS }
                                    if (!isCompactLandscape) {
                                        HyperPlayerCircleButton(PlayerIcons.Pip, "画中画", size = ctrlH, onClick = onEnterPip)
                                    }
                                    HyperPlayerCircleButton(PlayerIcons.Rotate, "切竖屏", size = ctrlH, onClick = onToggleOrientation)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Lock Unlock Chip
        AnimatedVisibility(
            visible = locked && controlsVisible,
            enter = fadeIn(tween(180)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.84f),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.88f),
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 28.dp)
        ) {
            HyperPlayerCircleButton(
                icon = PlayerIcons.Lock,
                contentDescription = "解锁",
                active = true,
                size = 48.dp,
                iconSize = 22.dp,
                onClick = { locked = false }
            )
        }

        // 6.5 Auto-Next Episode Countdown Banner
        AnimatedVisibility(
            visible = autoNextSeconds > 0 && nextEpisodeDisplayName != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = if (isLandscape) 96.dp else 142.dp)
        ) {
            nextEpisodeDisplayName?.let { nextName ->
                Row(
                    modifier = Modifier
                        .hyperGlass(HyperGlassLevel.TheaterDrawer, cornerRadius = 24.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.widthIn(max = 260.dp)) {
                        Text(
                            "${autoNextSeconds} 秒后播放下一集",
                            color = CinemaColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                        )
                        Text(
                            nextName,
                            color = PlayerTextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp)) {
                                autoNextDismissed = true
                                autoNextSeconds = -1
                            }
                            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("取消", color = PlayerTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    Box(
                        modifier = Modifier
                            .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp)) {
                                autoNextDismissed = true
                                autoNextSeconds = -1
                                triggerNextEpisode()
                            }
                            .clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE9EEF7))))
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text("立即播放", color = PlayerPorcelainInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 7. Right-Side Theater Drawer (in-window 144Hz slide, zero cross-window blur jank)
        var lastActiveSheet by remember { mutableStateOf(SideSheetTab.MORE) }
        LaunchedEffect(activeSheet) {
            if (activeSheet != SideSheetTab.NONE) {
                lastActiveSheet = activeSheet
            }
        }

        AnimatedVisibility(
            visible = activeSheet != SideSheetTab.NONE,
            enter = slideInHorizontally { it } + fadeIn(tween(180)),
            exit = slideOutHorizontally { it } + fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            PlayerSideDrawer(
                tab = if (activeSheet != SideSheetTab.NONE) activeSheet else lastActiveSheet,
                isLandscape = isLandscape,
                state = state,
                quality = quality,
                playbackPrefs = playbackPrefs,
                sleepTimerPreset = sleepTimerPreset,
                sleepRemainingSec = sleepRemainingSec,
                debugOverlay = debugOverlay,
                scaleMode = scaleMode,
                currentPath = currentPath,
                siblings = siblings,
                onlineSession = onlineSession,
                subDelay = subDelay,
                hasEpisodeDrawer = hasEpisodeDrawer,
                inSubWindow = false,
                nativeWindowBlur = false,
                onSelectTab = { activeSheet = it },
                onClose = { activeSheet = SideSheetTab.NONE },
                onSwitchOnlineEpisode = { rIdx, eIdx ->
                    activeSheet = SideSheetTab.NONE
                    onSwitchOnlineEpisode(rIdx, eIdx)
                },
                onApplyQuality = { engine.applyQuality(it) },
                onUpdatePlaybackPrefs = { updated ->
                    val prev = playbackPrefs
                    if (updated.backgroundPlay && !prev.backgroundPlay) {
                        onBackgroundPlayEnabled()
                    }
                    PlaybackPrefs.save(context, updated)
                    if (updated.playEndMode != prev.playEndMode) {
                        engine.setLoopFile(updated.playEndMode == PlayEndMode.LOOP_ONE)
                    }
                    if (abs(updated.subScale - prev.subScale) > 0.001) {
                        engine.adjustSubScale(updated.subScale)
                    }
                    if (updated.subPos != prev.subPos) {
                        engine.adjustSubPos(updated.subPos)
                    }
                    if (updated.audioBoostPct != prev.audioBoostPct) {
                        engine.setVolumeBoost(updated.audioBoostPct)
                    }
                },
                onSelectSleepTimer = { preset -> sleepTimerPreset = preset },
                onToggleDebugOverlay = { on ->
                    debugOverlay = on
                    QualityPrefs.saveDebugOverlay(context, on)
                },
                onSelectScaleMode = { mode ->
                    scaleMode = mode
                    videoScale = 1f
                    videoPanX = 0f
                    videoPanY = 0f
                    engine.setScaleMode(mode)
                },
                onImportSubtitle = onImportSubtitle,
                onCaptureScreenshot = {
                    activeSheet = SideSheetTab.NONE
                    onCaptureScreenshot { ok ->
                        gestureHud = GestureHudState("shot", if (ok) "已保存截图" else "截图失败")
                    }
                },
                onSelectAudio = { engine.selectAudioTrack(it) },
                onSelectSub = { engine.selectSubTrack(it) },
                onSubDelayChange = { subDelay = it; engine.adjustSubDelay(it) },
                onSwitchFile = onSwitchFile,
                onCompareChange = { engine.setComparingOriginal(it) }
            )
        }
    }
}
