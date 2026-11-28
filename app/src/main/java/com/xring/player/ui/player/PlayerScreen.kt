package com.xring.player.ui.player

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xring.player.data.PlayEndMode
import com.xring.player.data.PlaybackPrefs
import com.xring.player.data.SeekPreviewProvider
import com.xring.player.data.SleepTimerPreset
import com.xring.player.data.formatDuration
import com.xring.player.data.normalizeMediaPath
import com.xring.player.engine.*
import com.xring.player.ui.theme.CinemaColors
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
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
    screenW: Int,
    screenH: Int,
    onBackToLibrary: () -> Unit,
    onSwitchFile: (File) -> Unit,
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

    var playbackPrefs by remember { mutableStateOf(PlaybackPrefs.load(context)) }
    var sleepTimerPreset by remember { mutableStateOf(SleepTimerPreset.OFF) }
    var sleepRemainingSec by remember { mutableIntStateOf(0) }
    var autoNextSeconds by remember { mutableIntStateOf(-1) }

    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(SideSheetTab.NONE) }
    var locked by remember { mutableStateOf(false) }
    var debugOverlay by remember { mutableStateOf(QualityPrefs.loadDebugOverlay(context)) }
    var scaleMode by remember { mutableIntStateOf(0) }
    var subDelay by remember { mutableDoubleStateOf(0.0) }
    var gestureHud by remember { mutableStateOf<GestureHudState?>(null) }
    var holdSpeedActive by remember { mutableStateOf(false) }
    var speedBeforeHold by remember { mutableDoubleStateOf(1.0) }
    var draggingProgress by remember { mutableStateOf<Double?>(null) }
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
    val nextEpisode = remember(siblings, currentIndex) {
        if (currentIndex in 0 until siblings.lastIndex) siblings[currentIndex + 1] else null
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
    LaunchedEffect(state.eofReached, currentPath, playbackPrefs.playEndMode, sleepTimerPreset) {
        if (!state.eofReached) {
            autoNextSeconds = -1
            return@LaunchedEffect
        }
        if (sleepTimerPreset == SleepTimerPreset.END_OF_EPISODE) {
            engine.setPaused(true)
            sleepTimerPreset = SleepTimerPreset.OFF
            gestureHud = GestureHudState("timer", "本集已播完 · 定时暂停")
            return@LaunchedEffect
        }
        if (playbackPrefs.playEndMode == PlayEndMode.AUTO_NEXT && nextEpisode != null) {
            for (sec in 3 downTo 1) {
                autoNextSeconds = sec
                delay(1000)
                if (!state.eofReached) {
                    autoNextSeconds = -1
                    return@LaunchedEffect
                }
            }
            autoNextSeconds = -1
            onSwitchFile(nextEpisode)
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

    // Real-time clock + battery & telemetry
    var clockStr by remember { mutableStateOf("") }
    var batteryPct by remember { mutableIntStateOf(-1) }
    var powerText by remember { mutableStateOf("") }
    LaunchedEffect(debugOverlay, controlsVisible) {
        val fmt = SimpleDateFormat("HH:mm", Locale.ROOT)
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        while (debugOverlay || controlsVisible) {
            clockStr = fmt.format(Date())
            val intent = context.registerReceiver(null, batteryFilter)
            val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
            batteryPct = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
            val currentUa = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
            val ma = abs(currentUa) / 1000f
            val mw = ma * voltageMv / 1000f
            powerText = if (ma > 1f) {
                val watts = mw / 1000f
                if (debugOverlay) {
                    android.util.Log.i(
                        "PowerTelemetry",
                        String.format(
                            Locale.ROOT,
                            "W=%.2f mA=%.0f V=%dmV temp=%.1fC Hz=%.0f hdr=%s shaders=%d",
                            watts, ma, voltageMv, tempC, state.displayFps, state.hdrActive, state.activeShaders.size
                        )
                    )
                }
                String.format(Locale.ROOT, "%.0fmA · %.1fW · %d%% · %.1f°C", ma, watts, batteryPct, tempC)
            } else {
                String.format(Locale.ROOT, "电量 %d%% · %.1f°C", batteryPct, tempC)
            }
            delay(1500)
        }
    }

    LaunchedEffect(controlsVisible, state.paused, activeSheet, draggingProgress) {
        if (controlsVisible && !state.paused && activeSheet == SideSheetTab.NONE && draggingProgress == null) {
            delay(4000)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureHud) {
        if (gestureHud != null) {
            delay(850)
            gestureHud = null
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
                    label = "${formatDuration((target * 1000).toLong())}  ($sign${delta.roundToInt()}s)",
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
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xB3090B10),
                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 24.dp, top = if (controlsVisible) 80.dp else 20.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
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
                        color = Color(0xFFB8F3C8),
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
                        color = Color(0xCCFFFFFF),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (state.comparingOriginal) {
                        Text("正在对比原画（已关闭全部超分）", color = CinemaColors.Warning, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    state.lastShaderError?.let { err ->
                        Text("Shader 错误: $err", color = Color(0xFFF87171), fontSize = 11.sp)
                    }
                }
            }
        }

        // 4. Hold-Speed Indicator Pill
        AnimatedVisibility(
            visible = holdSpeedActive,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xD90D1017),
                border = BorderStroke(1.dp, CinemaColors.Accent.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.FastForward, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        String.format(Locale.ROOT, "%.1f× 倍速播放中", playbackPrefs.holdSpeed),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Zoom Reset Pill (appears cleanly at top-center whenever video is pinched-zoomed)
        AnimatedVisibility(
            visible = abs(videoScale - 1f) > 0.03f && !holdSpeedActive && !state.comparingOriginal,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = if (controlsVisible) 76.dp else 22.dp)
        ) {
            Surface(
                onClick = {
                    videoScale = 1f
                    videoPanX = 0f
                    videoPanY = 0f
                    engine.resetZoomAndPan()
                    gestureHud = GestureHudState("zoom", "已复位 1.00×")
                },
                shape = RoundedCornerShape(20.dp),
                color = Color(0xD90D1017),
                border = BorderStroke(1.dp, CinemaColors.BorderActive)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.CenterFocusWeak, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        String.format(Locale.ROOT, "%.2f× · 点击复位", videoScale),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // 5. Graphical Gesture HUD (supports live thumbnail preview while swipe-seeking!)
        AnimatedVisibility(
            visible = gestureHud != null,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            gestureHud?.let { hud ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xE00D1017),
                    border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp).widthIn(min = 156.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val bmp = if (hud.showPreview) previewBitmap else null
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 200.dp, height = 112.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (hud.icon) {
                                    "bright" -> Icons.Rounded.LightMode
                                    "vol" -> Icons.AutoMirrored.Rounded.VolumeUp
                                    "timer" -> Icons.Rounded.Bedtime
                                    "zoom" -> Icons.Rounded.ZoomIn
                                    "shot" -> Icons.Rounded.PhotoCamera
                                    else -> Icons.Rounded.FastForward
                                },
                                contentDescription = null,
                                tint = CinemaColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(hud.label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (hud.progress != null) {
                            Spacer(Modifier.height(10.dp))
                            Box(
                                modifier = Modifier
                                    .width(130.dp)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x33FFFFFF))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(hud.progress.coerceIn(0f, 1f))
                                        .clip(CircleShape)
                                        .background(
                                            Brush.horizontalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary))
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.buffering && state.playbackError == null) {
            CircularProgressIndicator(color = CinemaColors.Accent, modifier = Modifier.align(Alignment.Center))
        }

        // Friendly playback error overlay (prevents black-screen confusion on expired/webpage URLs)
        state.playbackError?.let { errMsg ->
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xEB10131C),
                border = BorderStroke(1.dp, Color(0x55F87171)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 460.dp)
                    .padding(horizontal = 24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = Color(0xFFF87171), modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("无法播放该视频源", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        errMsg,
                        color = CinemaColors.TextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onBackToLibrary, shape = RoundedCornerShape(12.dp)) {
                        Text("返回主页")
                    }
                }
            }
        }

        // 6. Symmetrically Aligned Top & Bottom Cinema Chrome with smooth directional glide animations
        val chromeVisible = controlsVisible && !locked && activeSheet == SideSheetTab.NONE
        Box(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { -it / 3 },
                exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { -it / 3 },
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                // Top Bar (consumes pointer events so near-button taps never misfire)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xE006070B), Color.Transparent)))
                        .pointerInput(Unit) {}
                        .padding(
                            horizontal = if (isLandscape) 24.dp else 12.dp,
                            vertical = if (isLandscape) 18.dp else 10.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TopIconGlassButton(Icons.Rounded.ArrowBackIosNew, "返回主页", false, onBackToLibrary)

                    Spacer(Modifier.width(if (isLandscape) 12.dp else 8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            title.substringBeforeLast('.'),
                            color = Color.White,
                            fontSize = if (isLandscape) 16.sp else 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildList {
                            if (state.videoHeight > 0) add("${state.videoHeight}p")
                            add(quality.displaySummary)
                            if (isLandscape) {
                                if (sleepTimerPreset == SleepTimerPreset.END_OF_EPISODE) {
                                    add("定时:本集完")
                                } else if (sleepRemainingSec > 0) {
                                    add(String.format(Locale.ROOT, "定时 %02d:%02d", sleepRemainingSec / 60, sleepRemainingSec % 60))
                                }
                                if (playbackPrefs.audioBoostPct > 100) add("增益${playbackPrefs.audioBoostPct}%")
                                if (clockStr.isNotEmpty()) add(clockStr)
                                if (batteryPct >= 0) add("$batteryPct%")
                            }
                        }.joinToString(" · ")
                        Text(meta, color = CinemaColors.Accent, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Spacer(Modifier.width(if (isLandscape) 12.dp else 6.dp))

                    if (isLandscape) {
                        // Top-Right Super-Resolution & Engine Cluster
                        val compareInteraction = remember { MutableInteractionSource() }
                        val isPressed by compareInteraction.collectIsPressedAsState()
                        LaunchedEffect(isPressed) {
                            engine.setComparingOriginal(isPressed)
                        }
                        DisposableEffect(Unit) {
                            onDispose { engine.setComparingOriginal(false) }
                        }
                        Surface(
                            onClick = {},
                            interactionSource = compareInteraction,
                            shape = RoundedCornerShape(19.dp),
                            color = if (isPressed) CinemaColors.Warning.copy(alpha = 0.28f) else Color(0x28FFFFFF),
                            border = BorderStroke(1.dp, if (isPressed) CinemaColors.Warning else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Compare,
                                    null,
                                    tint = if (isPressed) CinemaColors.Warning else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (isPressed) "原画中" else "按住对比",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))
                    }

                    // Highlighted Super-Resolution Quality button in Top-Right
                    val srActive = quality.hwDec != HwDecMode.MEDIACODEC && quality.model != UpscaleModel.OFF
                    Surface(
                        onClick = { activeSheet = SideSheetTab.QUALITY },
                        shape = RoundedCornerShape(19.dp),
                        color = if (srActive) CinemaColors.Accent.copy(alpha = 0.22f) else Color(0x28FFFFFF),
                        border = BorderStroke(1.dp, if (srActive) CinemaColors.Accent else CinemaColors.BorderSubtle),
                        modifier = Modifier.height(if (isLandscape) 38.dp else 34.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = if (isLandscape) 14.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                null,
                                tint = if (srActive) CinemaColors.Accent else Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "超分画质",
                                color = if (srActive) CinemaColors.Accent else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (isLandscape) {
                        Spacer(Modifier.width(8.dp))
                        TopIconGlassButton(Icons.Rounded.Analytics, "性能监控", debugOverlay) {
                            debugOverlay = !debugOverlay
                            QualityPrefs.saveDebugOverlay(context, debugOverlay)
                        }
                    }
                    Spacer(Modifier.width(if (isLandscape) 8.dp else 6.dp))
                    TopIconGlassButton(Icons.Rounded.Tune, "渲染引擎", activeSheet == SideSheetTab.MORE) {
                        activeSheet = SideSheetTab.MORE
                    }
                }
            }

            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 3 },
                exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it / 3 },
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                // Redesigned Floating Frosted Glass Cinema Dock (centered ergonomic tablet layout)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xA605060A))))
                        .padding(
                            horizontal = if (isLandscape) 28.dp else 12.dp,
                            vertical = if (isLandscape) 20.dp else 12.dp
                        ),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        shape = RoundedCornerShape(if (isLandscape) 24.dp else 20.dp),
                        color = Color(0xD60C0E15),
                        border = BorderStroke(1.dp, Color(0x26FFFFFF)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 920.dp)
                            .pointerInput(Unit) {}
                    ) {
                        Column(
                            modifier = Modifier.padding(
                                horizontal = if (isLandscape) 22.dp else 14.dp,
                                vertical = if (isLandscape) 14.dp else 10.dp
                            )
                        ) {
                            val displayPos = draggingProgress ?: pendingSeekTarget ?: state.positionSec
                            val dur = state.durationSec.coerceAtLeast(0.1)

                            // Row 1: Sleek CinemaSeekBar flanked by crisp monospace timecodes
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    formatDuration((displayPos * 1000).toLong()),
                                    color = Color.White,
                                    fontSize = if (isLandscape) 12.sp else 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.Start,
                                    modifier = Modifier.width(if (isLandscape) 52.dp else 44.dp)
                                )
                                CinemaSeekBar(
                                    positionSec = displayPos,
                                    bufferedSec = state.bufferedSec,
                                    durationSec = dur,
                                    previewBitmap = previewBitmap,
                                    onScrub = { draggingProgress = it },
                                    onScrubEnd = { target ->
                                        pendingSeekTarget = target
                                        draggingProgress = null
                                        engine.seekAbsolute(target)
                                    },
                                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                                )
                                Text(
                                    formatDuration((state.durationSec * 1000).toLong()),
                                    color = CinemaColors.TextSecondary,
                                    fontSize = if (isLandscape) 12.sp else 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(if (isLandscape) 52.dp else 44.dp)
                                )
                            }

                            Spacer(Modifier.height(if (isLandscape) 8.dp else 4.dp))

                            // Row 2: Balanced Ergonomic Control Dock (Responsive layout for portrait phones!)
                            Row(
                                modifier = Modifier.fillMaxWidth().height(if (isLandscape) 50.dp else 44.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                // Left Section
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (isLandscape) 8.dp else 4.dp)
                                ) {
                                    DockIconButton(Icons.Rounded.LockOpen, "锁屏", false) {
                                        locked = true
                                        controlsVisible = false
                                    }
                                    val speeds = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
                                    HudPill(
                                        text = String.format(Locale.ROOT, "%.2gx", state.speed),
                                        active = abs(state.speed - 1.0) > 0.01,
                                        onClick = {
                                            val idx = speeds.indexOfFirst { abs(it - state.speed) < 0.05 }
                                            engine.setSpeed(speeds[(idx + 1) % speeds.size])
                                        }
                                    )
                                    if (isLandscape) {
                                        val scaleNames = listOf("适应", "铺满", "16:9", "4:3")
                                        HudPill(
                                            text = scaleNames[scaleMode],
                                            active = scaleMode != 0,
                                            onClick = {
                                                scaleMode = (scaleMode + 1) % scaleNames.size
                                                videoScale = 1f
                                                videoPanX = 0f
                                                videoPanY = 0f
                                                engine.setScaleMode(scaleMode)
                                            }
                                        )
                                    }
                                }

                                // Center Section: Prev · -10s · Play/Pause · +10s · Next
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (isLandscape) 8.dp else 4.dp)
                                ) {
                                    if (siblings.size > 1 && isLandscape) {
                                        IconButton(
                                            enabled = currentIndex > 0,
                                            onClick = { if (currentIndex > 0) onSwitchFile(siblings[currentIndex - 1]) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.SkipPrevious,
                                                "上一集",
                                                tint = if (currentIndex > 0) Color.White else CinemaColors.TextMuted,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { engine.seekRelative(-10.0) },
                                        modifier = Modifier.size(if (isLandscape) 38.dp else 34.dp)
                                    ) {
                                        Icon(Icons.Rounded.Replay10, "快退10秒", tint = Color.White, modifier = Modifier.size(if (isLandscape) 24.dp else 20.dp))
                                    }
                                    val playInteraction = remember { MutableInteractionSource() }
                                    val playPressed by playInteraction.collectIsPressedAsState()
                                    val playScale by animateFloatAsState(
                                        targetValue = if (playPressed) 0.90f else 1f,
                                        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
                                        label = "playScale"
                                    )
                                    Surface(
                                        onClick = { engine.togglePause() },
                                        interactionSource = playInteraction,
                                        shape = CircleShape,
                                        color = Color.White,
                                        modifier = Modifier
                                            .size(if (isLandscape) 48.dp else 40.dp)
                                            .graphicsLayer {
                                                scaleX = playScale
                                                scaleY = playScale
                                            }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            AnimatedContent(
                                                targetState = state.paused,
                                                transitionSpec = {
                                                    (fadeIn(tween(140)) + scaleIn(initialScale = 0.78f)) togetherWith
                                                        (fadeOut(tween(110)) + scaleOut(targetScale = 0.78f))
                                                },
                                                label = "playIcon"
                                            ) { isPaused ->
                                                Icon(
                                                    if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                                    contentDescription = "播放/暂停",
                                                    tint = Color(0xFF090A0E),
                                                    modifier = Modifier.size(if (isLandscape) 28.dp else 24.dp)
                                                )
                                            }
                                        }
                                    }
                                    IconButton(
                                        onClick = { engine.seekRelative(10.0) },
                                        modifier = Modifier.size(if (isLandscape) 38.dp else 34.dp)
                                    ) {
                                        Icon(Icons.Rounded.Forward10, "快进10秒", tint = Color.White, modifier = Modifier.size(if (isLandscape) 24.dp else 20.dp))
                                    }
                                    if (siblings.size > 1 && isLandscape) {
                                        IconButton(
                                            enabled = currentIndex in 0 until siblings.lastIndex,
                                            onClick = { if (currentIndex in 0 until siblings.lastIndex) onSwitchFile(siblings[currentIndex + 1]) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.SkipNext,
                                                "下一集",
                                                tint = if (currentIndex in 0 until siblings.lastIndex) Color.White else CinemaColors.TextMuted,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                }

                                // Right Section
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (isLandscape) 8.dp else 4.dp)
                                ) {
                                    if (siblings.size > 1) {
                                        HudPill(
                                            text = if (isLandscape) "选集 (${siblings.size})" else "选集",
                                            active = false,
                                            onClick = { activeSheet = SideSheetTab.EPISODES }
                                        )
                                    }
                                    DockIconButton(Icons.Rounded.PhotoCamera, "截图", false) {
                                        onCaptureScreenshot { ok ->
                                            gestureHud = GestureHudState(
                                                "shot",
                                                if (ok) "已保存高清截图至相册" else "截图失败"
                                            )
                                        }
                                    }
                                    DockIconButton(Icons.Rounded.Subtitles, "音轨与字幕", false) {
                                        activeSheet = SideSheetTab.TRACKS
                                    }
                                    if (isLandscape) {
                                        DockIconButton(Icons.Rounded.PictureInPictureAlt, "画中画", false, onEnterPip)
                                    }
                                    DockIconButton(
                                        if (isLandscape) Icons.Rounded.ScreenLockRotation else Icons.Rounded.Fullscreen,
                                        if (isLandscape) "切竖屏" else "全屏",
                                        false,
                                        onToggleOrientation
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Lock Unlock Chip
        if (locked && controlsVisible) {
            Surface(
                onClick = { locked = false },
                shape = CircleShape,
                color = Color(0xCC0D1017),
                border = BorderStroke(1.dp, CinemaColors.BorderActive),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 28.dp)
            ) {
                Icon(Icons.Rounded.Lock, "解锁", tint = CinemaColors.Accent, modifier = Modifier.padding(14.dp))
            }
        }

        // 6.5 Auto-Next Episode Countdown Banner
        AnimatedVisibility(
            visible = autoNextSeconds > 0 && nextEpisode != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 142.dp)
        ) {
            nextEpisode?.let { next ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xE60D1017),
                    border = BorderStroke(1.dp, CinemaColors.BorderActive)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.widthIn(max = 260.dp)) {
                            Text(
                                "${autoNextSeconds} 秒后自动播放下一集",
                                color = CinemaColors.Accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                next.nameWithoutExtension,
                                color = Color.White,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            onClick = { autoNextSeconds = -1 },
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0x22FFFFFF)
                        ) {
                            Text("取消", color = CinemaColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                        Surface(
                            onClick = {
                                autoNextSeconds = -1
                                onSwitchFile(next)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = CinemaColors.Accent
                        ) {
                            Text("立即播放", color = Color(0xFF06131E), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                }
            }
        }

        // 7. Right-Side Translucent Drawer
        AnimatedVisibility(
            visible = activeSheet != SideSheetTab.NONE,
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            PlayerSideDrawer(
                tab = activeSheet,
                state = state,
                quality = quality,
                playbackPrefs = playbackPrefs,
                sleepTimerPreset = sleepTimerPreset,
                sleepRemainingSec = sleepRemainingSec,
                currentPath = currentPath,
                siblings = siblings,
                subDelay = subDelay,
                onClose = { activeSheet = SideSheetTab.NONE },
                onApplyPreset = { engine.applyPreset(it) },
                onApplyQuality = { engine.applyQuality(it) },
                onUpdatePlaybackPrefs = { updated ->
                    val prev = playbackPrefs
                    if (updated.backgroundPlay && !prev.backgroundPlay) {
                        onBackgroundPlayEnabled()
                    }
                    playbackPrefs = updated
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
                onSelectSleepTimer = { preset ->
                    sleepTimerPreset = preset
                },
                onSkipIntro = {
                    engine.seekRelative(85.0)
                    gestureHud = GestureHudState("seek", "已跳过片头 +85s")
                },
                onImportSubtitle = onImportSubtitle,
                onSelectAudio = { engine.selectAudioTrack(it) },
                onSelectSub = { engine.selectSubTrack(it) },
                onSubDelayChange = { subDelay = it; engine.adjustSubDelay(it) },
                onSwitchFile = onSwitchFile,
                onCompareChange = { engine.setComparingOriginal(it) }
            )
        }
    }
}

@Composable
private fun TopIconGlassButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) CinemaColors.Accent.copy(alpha = 0.24f) else Color(0x26FFFFFF),
        border = BorderStroke(1.dp, if (active) CinemaColors.Accent else CinemaColors.BorderSubtle),
        modifier = Modifier.size(38.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = if (active) CinemaColors.Accent else Color.White,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun DockIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (active) CinemaColors.Accent.copy(alpha = 0.22f) else Color(0x1CFFFFFF),
        border = BorderStroke(1.dp, if (active) CinemaColors.Accent else CinemaColors.BorderSubtle),
        modifier = Modifier.size(36.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = if (active) CinemaColors.Accent else Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun HudPill(text: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (active) CinemaColors.Accent.copy(alpha = 0.22f) else Color(0x1CFFFFFF),
        border = BorderStroke(1.dp, if (active) CinemaColors.Accent else CinemaColors.BorderSubtle),
        modifier = Modifier.height(36.dp)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 13.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                color = if (active) CinemaColors.Accent else Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
