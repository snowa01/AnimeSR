package com.xring.player.engine

import android.content.Context
import android.hardware.DataSpace
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

data class TrackItem(
    val id: Int,
    val type: String,
    val title: String,
    val lang: String,
    val codec: String,
    val selected: Boolean
)

data class PlaybackState(
    val initialized: Boolean = false,
    val paused: Boolean = false,
    val buffering: Boolean = false,
    val eofReached: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val bufferedSec: Double = 0.0,
    val speed: Double = 1.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val estimatedFps: Double = 0.0,
    val containerFps: Double = 0.0,
    val displayFps: Double = 60.0,
    val frameDrops: Int = 0,
    val voCurrent: String = "",
    val gpuApiCurrent: String = "",
    val hwdecCurrent: String = "",
    val mediaTitle: String = "",
    val activeShaders: List<String> = emptyList(),
    val comparingOriginal: Boolean = false,
    val lastShaderError: String? = null,
    val playbackError: String? = null,
    val hdrSupported: Boolean = false,
    val hdrActive: Boolean = false,
    val hdrHeadroom: Float = 1.0f,
    val hdrPeakNits: Float = 0f,
    val sourceIsNativeHdr: Boolean = false,
    val audioTracks: List<TrackItem> = emptyList(),
    val subTracks: List<TrackItem> = emptyList()
)

/**
 * Clean SurfaceView-first libmpv engine wrapper with zero-copy HWC path,
 * race-free surface attach, deduplicated shader application, and instant original comparison.
 */
class MpvEngine(
    private val context: Context,
    private val screenHeightPx: Int
) : MPVLib.EventObserver, MPVLib.LogObserver {

    companion object {
        private const val TAG = "MpvEngine"
    }

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val _quality = MutableStateFlow(QualityPrefs.load(context))
    val quality: StateFlow<QualityConfig> = _quality.asStateFlow()

    private var shaderDir: File = ShaderCatalog.ensureExtracted(context)
    private var initialized = false
    private var surfaceAttached = false
    private var pendingPath: String? = null
    private var pendingSeekSec: Double = 0.0
    private var pendingAudioUrl: String = ""
    private var activeExternalAudioUrl: String = ""
    private var externalAudioAttached: Boolean = false
    private var pendingReferer: String = ""
    private var pendingUserAgent: String = ""
    private var pendingCookie: String = ""
    private var currentPath: String? = null
    private var currentFileSizeBytes: Long = 0L
    private var detectedBitrateMbps: Float = 0f
    private var detectedLowBitrate1080p: Boolean = false
    private var lastAppliedShaderChain: String? = null
    private var surfaceView: SurfaceView? = null
    private var surfaceCallback: SurfaceHolder.Callback? = null
    private var currentSurface: Surface? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var activeDisplayRefreshRate: Float = 60f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastHdrActive: Boolean = false
    private var activeGpuApi: String = "opengl"
    @Volatile private var uiHudVisible: Boolean = true
    @Volatile private var latestPositionSec: Double = 0.0
    private var lastPosEmitMs: Long = 0L
    private var lastFpsEmitMs: Long = 0L
    private var lastBufEmitMs: Long = 0L

    fun setUiHudVisible(visible: Boolean) {
        uiHudVisible = visible
        if (visible) {
            _state.update { it.copy(positionSec = latestPositionSec) }
        }
    }

    fun getCurrentPositionSec(): Double = latestPositionSec

    fun createSurfaceView(viewContext: Context): SurfaceView {
        val sv = SurfaceView(viewContext)
        val cb = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                attachSurface(holder.surface, sv.width, sv.height)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (!initialized) return
                MPVLib.setPropertyString("android-surface-size", "${width}x${height}")
                if (!surfaceAttached) {
                    attachSurface(holder.surface, width, height)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (initialized && surfaceAttached) {
                    runCatching {
                        MPVLib.setPropertyString("vo", "null")
                        MPVLib.detachSurface()
                    }
                    surfaceAttached = false
                }
            }
        }
        sv.holder.addCallback(cb)
        surfaceView = sv
        surfaceCallback = cb
        return sv
    }

    fun initialize(initialConfig: QualityConfig = _quality.value) {
        if (initialized) return
        _quality.value = initialConfig
        shaderDir = ShaderCatalog.ensureExtracted(context)

        val configDir = File(context.filesDir, "mpv").apply { mkdirs() }
        val cacheDir = File(context.cacheDir, "mpv").apply { mkdirs() }
        val netCacheDir = File(cacheDir, "netcache").apply { mkdirs() }
        val caFile = File(configDir, "cacert.pem")
        if (!caFile.exists() || caFile.length() == 0L) {
            runCatching {
                context.assets.open("cacert.pem").use { inp ->
                    caFile.outputStream().use { out -> inp.copyTo(out) }
                }
            }
        }

        MPVLib.create(context.applicationContext)
        MPVLib.setOptionString("config", "no")
        MPVLib.setOptionString("config-dir", configDir.absolutePath)
        MPVLib.setOptionString("gpu-shader-cache-dir", cacheDir.absolutePath)
        MPVLib.setOptionString("icc-cache-dir", cacheDir.absolutePath)
        MPVLib.setOptionString("cache-dir", netCacheDir.absolutePath)

        // Disable lua scripts & ytdl subprocess hooks: on Android 17, ytdl_hook's subprocess fork/close
        // corrupts RenderThread Vulkan fence FDs and triggers fatal bionic fdsan SIGABRT crashes!
        MPVLib.setOptionString("ytdl", "no")
        MPVLib.setOptionString("load-scripts", "no")
        MPVLib.setOptionString("load-stats-overlay", "no")
        MPVLib.setOptionString("load-console", "no")

        // TLS & network tuning
        MPVLib.setOptionString("tls-verify", "no")
        MPVLib.setOptionString("tls-ca-file", caFile.absolutePath)
        MPVLib.setOptionString("network-timeout", "20")
        MPVLib.setOptionString("cache", "yes")
        MPVLib.setOptionString("demuxer-max-bytes", "${64 * 1024 * 1024}")
        MPVLib.setOptionString("demuxer-max-back-bytes", "${16 * 1024 * 1024}")
        MPVLib.setOptionString("demuxer-readahead-secs", "30")

        // Query display capabilities first so we can pick low-power OpenGL ES for SDR
        // and reserve Vulkan androidvk exclusively for true 10-bit Hardware HDR10!
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        displayManager = dm
        activeDisplayRefreshRate = readDisplayRefreshRate(dm)
        val (hdrOk, hdrRatio, hdrPeak) = readDisplayHdrInfo(dm)

        // Defer VO opening until SurfaceHolder.surfaceCreated attaches a valid Surface
        MPVLib.setOptionString("vo", "null")
        MPVLib.setOptionString("force-window", "no")
        val initVulkan = shouldUseVulkan(initialConfig, hdrOk, sourceIsNativeHdr = false)
        if (initVulkan) {
            activeGpuApi = "vulkan"
            MPVLib.setOptionString("gpu-api", "vulkan")
            MPVLib.setOptionString("gpu-context", "androidvk")
            // Single Vulkan queue + strict FIFO VSync + FP16 FBO + disk cache:
            // eliminates Mali multi-queue/mailbox spin & 32-bit FBO VRAM bloat with zero quality loss!
            MPVLib.setOptionString("vulkan-swap-mode", "fifo")
            MPVLib.setOptionString("vulkan-async-compute", "no")
            MPVLib.setOptionString("vulkan-async-transfer", "no")
            MPVLib.setOptionString("vulkan-queue-count", "1")
            MPVLib.setOptionString("swapchain-depth", "2")
            MPVLib.setOptionString("fbo-format", "rgba16hf")
            MPVLib.setOptionString("gpu-shader-cache", "yes")
        } else {
            activeGpuApi = "opengl"
            MPVLib.setOptionString("gpu-api", "opengl")
            MPVLib.setOptionString("gpu-context", "android")
            MPVLib.setOptionString("opengl-es", "yes")
            MPVLib.setOptionString("fbo-format", "rgba16hf")
            MPVLib.setOptionString("gpu-shader-cache", "yes")
        }
        Log.i(TAG, "Smart GPU-API init -> gpu-api=$activeGpuApi (vo=${initialConfig.backend.mpvVo}, hdrSupported=$hdrOk, animeHdr=${initialConfig.animeHdr})")
        MPVLib.setOptionString("hwdec", initialConfig.hwDec.mpvValue)
        MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        MPVLib.setOptionString("ao", "audiotrack,opensles")

        // Ringing-free high-quality scalers & HDR tone-mapping (tuned for anime & mobile power efficiency)
        // spline36 + antiring preserves crisp 2x neural edges up to 3408x2272 and during pinch-zoom with zero halos
        MPVLib.setOptionString("scale", "spline36")
        MPVLib.setOptionString("scale-antiring", "0.85")
        MPVLib.setOptionString("cscale", "spline36")
        MPVLib.setOptionString("cscale-antiring", "0.85")
        MPVLib.setOptionString("dscale", "catmull_rom")
        MPVLib.setOptionString("dscale-antiring", "0.8")
        MPVLib.setOptionString("correct-downscaling", "yes")
        MPVLib.setOptionString("linear-downscaling", "no")
        MPVLib.setOptionString("sigmoid-upscaling", "no")
        MPVLib.setOptionString("dither", "ordered")
        MPVLib.setOptionString("dither-depth", "auto")
        MPVLib.setOptionString("tone-mapping", "spline")
        MPVLib.setOptionString("hdr-compute-peak", "no")
        val useDeband = initialConfig.debandEnabled
        MPVLib.setOptionString("deband", if (useDeband) "yes" else "no")
        MPVLib.setOptionString("deband-iterations", "2")
        MPVLib.setOptionString("deband-threshold", initialConfig.cleanMode.debandThreshold.coerceAtLeast(48).toString())
        MPVLib.setOptionString("deband-range", initialConfig.cleanMode.debandRange.coerceAtLeast(20).toString())
        MPVLib.setOptionString("deband-grain", initialConfig.cleanMode.debandGrain.coerceAtLeast(0).toString())

        // Publish display refresh rate & HDR metadata
        _state.update {
            it.copy(
                displayFps = activeDisplayRefreshRate.toDouble(),
                gpuApiCurrent = activeGpuApi,
                hdrSupported = hdrOk,
                hdrHeadroom = hdrRatio,
                hdrPeakNits = hdrPeak
            )
        }
        val initSmooth = initialConfig.motionSmooth
        if (initSmooth.interpolate) {
            MPVLib.setOptionString("override-display-fps", String.format(java.util.Locale.ROOT, "%.3f", activeDisplayRefreshRate))
            MPVLib.setOptionString("video-sync", "display-resample")
            MPVLib.setOptionString("interpolation", "yes")
            MPVLib.setOptionString("tscale", initSmooth.tscale)
            MPVLib.setOptionString("interpolation-threshold", "0.01")
            MPVLib.setOptionString("audio-pitch-correction", "no")
        } else {
            MPVLib.setOptionString("video-sync", "audio")
            MPVLib.setOptionString("interpolation", "no")
            MPVLib.setOptionString("audio-pitch-correction", "yes")
        }

        val dl = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY && initialized) {
                    val hz = readDisplayRefreshRate(displayManager)
                    if (kotlin.math.abs(hz - activeDisplayRefreshRate) > 0.5f) {
                        activeDisplayRefreshRate = hz
                        _state.update { it.copy(displayFps = hz.toDouble()) }
                        runCatching { MPVLib.setPropertyDouble("override-display-fps", hz.toDouble()) }
                    }
                }
            }
        }
        displayListener = dl
        dm?.registerDisplayListener(dl, Handler(Looper.getMainLooper()))

        // Playback behavior & subtitle auto-discovery
        MPVLib.setOptionString("keep-open", "yes")
        MPVLib.setOptionString("save-position-on-quit", "no")
        MPVLib.setOptionString("volume-max", "200")
        MPVLib.setOptionString("sub-auto", "fuzzy")
        MPVLib.setOptionString("sub-file-paths", "ass:srt:sub:subs:Subtitles")
        MPVLib.setOptionString("sub-codepage", "auto")
        MPVLib.setOptionString("sub-pos", "92")
        MPVLib.setOptionString("sub-font-size", "46")
        MPVLib.setOptionString("terminal", "no")
        MPVLib.setOptionString("input-default-bindings", "no")
        MPVLib.setOptionString("input-vo-keyboard", "no")
        MPVLib.setOptionString("osc", "no")
        MPVLib.setOptionString("osd-bar", "no")
        MPVLib.setOptionString("msg-level", "all=warn")

        MPVLib.addObserver(this)
        MPVLib.addLogObserver(this)
        MPVLib.init()

        MPVLib.setOptionString("idle", "yes")

        // Observe key properties
        MPVLib.observeProperty("time-pos", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("duration", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("demuxer-cache-time", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("pause", MPVLib.Format.FLAG)
        MPVLib.observeProperty("paused-for-cache", MPVLib.Format.FLAG)
        MPVLib.observeProperty("eof-reached", MPVLib.Format.FLAG)
        MPVLib.observeProperty("width", MPVLib.Format.INT64)
        MPVLib.observeProperty("height", MPVLib.Format.INT64)
        MPVLib.observeProperty("estimated-vf-fps", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("container-fps", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("frame-drop-count", MPVLib.Format.INT64)
        MPVLib.observeProperty("hwdec-current", MPVLib.Format.STRING)
        MPVLib.observeProperty("current-vo", MPVLib.Format.STRING)
        MPVLib.observeProperty("media-title", MPVLib.Format.STRING)
        MPVLib.observeProperty("speed", MPVLib.Format.DOUBLE)
        MPVLib.observeProperty("track-list/count", MPVLib.Format.INT64)
        MPVLib.observeProperty("video-params/gamma", MPVLib.Format.STRING)

        initialized = true
        _state.update { it.copy(initialized = true) }

        val sv = surfaceView
        if (sv != null && sv.holder.surface?.isValid == true) {
            attachSurface(sv.holder.surface, sv.width, sv.height)
        }
    }

    private fun readDisplayRefreshRate(dm: DisplayManager?): Float {
        val hz = runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f }.getOrDefault(60f)
        return if (hz in 24f..240f) hz else 60f
    }

    private fun readDisplayHdrInfo(dm: DisplayManager?): Triple<Boolean, Float, Float> {
        return runCatching {
            val d = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return Triple(false, 1.0f, 0f)
            val isHdr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) d.isHdr else false
            val peakNits = d.hdrCapabilities?.desiredMaxLuminance ?: 0f
            val highestReflect = runCatching {
                Display::class.java.getMethod("getHighestHdrSdrRatio").invoke(d) as? Float
            }.getOrNull() ?: 0f
            val currentRatio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && d.isHdrSdrRatioAvailable) {
                d.hdrSdrRatio
            } else 1.0f
            val ratio = when {
                highestReflect > 1.05f -> highestReflect.coerceIn(1.0f, 5.0f)
                currentRatio > 1.05f -> currentRatio.coerceIn(1.0f, 5.0f)
                isHdr && peakNits > 200f -> (peakNits / 185f).coerceIn(1.6f, 4.0f)
                isHdr -> 2.0f
                else -> 1.0f
            }
            val supported = isHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && ratio > 1.05f
            Triple(supported, ratio, peakNits)
        }.getOrDefault(Triple(false, 1.0f, 0f))
    }

    private fun shouldUseVulkan(
        config: QualityConfig,
        hdrSupported: Boolean,
        sourceIsNativeHdr: Boolean
    ): Boolean {
        return config.backend == RenderBackend.GPU_NEXT &&
            hdrSupported &&
            (sourceIsNativeHdr || (config.animeHdr != AnimeHdrMode.OFF && config.hwDec != HwDecMode.MEDIACODEC))
    }

    private fun switchGpuApiIfNeeded(wantVulkan: Boolean, forceReopenVo: Boolean = false) {
        if (!initialized) return
        val target = if (wantVulkan) "vulkan" else "opengl"
        if (!forceReopenVo && target == activeGpuApi) return
        Log.i(TAG, "Smart GPU-API switch: $activeGpuApi -> $target (vo=${_quality.value.backend.mpvVo}, attached=$surfaceAttached)")
        runCatching {
            if (surfaceAttached) {
                MPVLib.setPropertyString("vo", "null")
            }
            if (wantVulkan) {
                MPVLib.setPropertyString("gpu-api", "vulkan")
                MPVLib.setPropertyString("gpu-context", "androidvk")
                MPVLib.setPropertyString("vulkan-swap-mode", "fifo")
                MPVLib.setPropertyString("vulkan-async-compute", "no")
                MPVLib.setPropertyString("vulkan-async-transfer", "no")
                MPVLib.setPropertyString("vulkan-queue-count", "1")
                MPVLib.setPropertyString("swapchain-depth", "2")
                MPVLib.setPropertyString("fbo-format", "rgba16hf")
            } else {
                MPVLib.setPropertyString("gpu-api", "opengl")
                MPVLib.setPropertyString("gpu-context", "android")
                MPVLib.setPropertyString("opengl-es", "yes")
                MPVLib.setPropertyString("fbo-format", "rgba16hf")
            }
            activeGpuApi = target
            _state.update { it.copy(gpuApiCurrent = target) }
            if (surfaceAttached) {
                MPVLib.setPropertyString("vo", _quality.value.backend.mpvVo)
            }
        }
    }

    private fun applyHdrPipeline(config: QualityConfig, comparingOriginal: Boolean = false) {
        if (!initialized) return
        val st = _state.value
        val vulkanCapable = config.backend == RenderBackend.GPU_NEXT
        val wantNativeHdr = st.hdrSupported && vulkanCapable && st.sourceIsNativeHdr
        val wantAnimeHdr = !comparingOriginal &&
            st.hdrSupported &&
            vulkanCapable &&
            config.hwDec != HwDecMode.MEDIACODEC &&
            config.animeHdr != AnimeHdrMode.OFF &&
            !st.sourceIsNativeHdr
        val wantHdr = wantNativeHdr || wantAnimeHdr

        // Auto-switch GPU API for maximum battery life:
        // All SDR presets -> OpenGL ES (lowest CPU/power), Hardware HDR10 -> Vulkan androidvk (10-bit BT2020_PQ).
        // Skip VO reopen during momentary hold-to-compare-original so A/B comparison stays instant!
        if (!comparingOriginal) {
            switchGpuApiIfNeeded(wantVulkan = wantHdr)
        }

        // For SDR anime HDR10 mastering, declare 800-nit filmic HDR10 peak so SurfaceFlinger engages
        // full 2.25x hardware HDR headroom without pushing BT.2020 reds into P3 gamut-clipping bands!
        val rawPeak = if (st.hdrPeakNits > 200f) st.hdrPeakNits else 420f
        val targetPeak = if (wantNativeHdr) {
            rawPeak.toInt().coerceIn(300, 1600)
        } else {
            800
        }

        if (wantHdr != lastHdrActive) {
            lastHdrActive = wantHdr
            Log.i(TAG, "Vulkan Hardware HDR -> active=$wantHdr animeITM=$wantAnimeHdr native=$wantNativeHdr peak=${targetPeak}nits headroom=${"%.2f".format(st.hdrHeadroom)}x")
        }
        _state.update { it.copy(hdrActive = wantHdr) }

        runCatching {
            if (wantHdr) {
                // True 10-bit Vulkan HDR10 swapchain (BT2020_PQ) directly on the BLAST buffer!
                // Keep generic inverse-tone-mapping=no on SDR anime so faces never bleach white;
                // our dedicated AnimeHDR_PQ.glsl selectively boosts only true specular/emissive highlights!
                MPVLib.setPropertyString("target-colorspace-hint", "yes")
                MPVLib.setPropertyString("target-prim", "bt.2020")
                MPVLib.setPropertyString("target-trc", "pq")
                MPVLib.setPropertyString("target-peak", targetPeak.toString())
                MPVLib.setPropertyString("inverse-tone-mapping", "no")
                MPVLib.setPropertyString("tone-mapping", "spline")
                MPVLib.setPropertyString("gamut-mapping-mode", "perceptual")
                // Disable per-frame GPU peak histogram pass on SDR anime (huge free Vulkan FPS boost!)
                MPVLib.setPropertyString("hdr-compute-peak", if (wantNativeHdr) "auto" else "no")
                MPVLib.setPropertyString("blend-subtitles", "no")
            } else {
                MPVLib.setPropertyString("target-colorspace-hint", "no")
                MPVLib.setPropertyString("inverse-tone-mapping", "no")
                MPVLib.setPropertyString("target-prim", "auto")
                MPVLib.setPropertyString("target-trc", "auto")
                MPVLib.setPropertyString("target-peak", "auto")
                MPVLib.setPropertyString("blend-subtitles", "no")
            }
        }
    }

    private fun updateSurfaceFrameRateHint() {
        val surface = currentSurface ?: return
        if (!surface.isValid || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val smooth = _quality.value.motionSmooth
        val videoFps = _state.value.containerFps.toFloat()
        // Never force 60Hz while display-resample uses native 120Hz (prevents 2x VSync A/V drift!)
        val targetHz = when {
            smooth.interpolate -> 0f // Keep native active display refresh rate matching override-display-fps 1:1
            videoFps in 20f..144f -> videoFps // Native cadence: HyperOS snaps 24fps -> 48Hz/120Hz/144Hz integer multiple
            else -> 0f
        }
        val compat = if (!smooth.interpolate && targetHz > 0f) {
            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
        } else {
            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(targetHz, compat, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            } else {
                surface.setFrameRate(targetHz, compat)
            }
        }
    }

    private fun applyMotionSmooth(mode: MotionSmoothMode) {
        if (!initialized) return
        updateSurfaceFrameRateHint()
        val hz = readDisplayRefreshRate(displayManager)
        activeDisplayRefreshRate = hz
        _state.update { it.copy(displayFps = hz.toDouble()) }
        runCatching {
            if (mode.interpolate) {
                MPVLib.setPropertyDouble("override-display-fps", hz.toDouble())
                MPVLib.setPropertyString("tscale", mode.tscale)
                MPVLib.setPropertyString("audio-pitch-correction", "no")
                MPVLib.setPropertyString("video-sync", "display-resample")
                MPVLib.setPropertyString("interpolation", "yes")
            } else {
                MPVLib.setPropertyString("interpolation", "no")
                MPVLib.setPropertyString("video-sync", "audio")
                MPVLib.setPropertyString("audio-pitch-correction", "yes")
            }
        }
    }

    private fun attachSurface(surface: Surface, width: Int, height: Int) {
        if (!initialized || !surface.isValid) return
        currentSurface = surface
        updateSurfaceFrameRateHint()
        MPVLib.attachSurface(surface)
        if (width > 0 && height > 0) {
            MPVLib.setPropertyString("android-surface-size", "${width}x${height}")
        }
        MPVLib.setOptionString("force-window", "yes")
        MPVLib.setPropertyString("vo", _quality.value.backend.mpvVo)
        surfaceAttached = true
        applyHdrPipeline(_quality.value)

        pendingPath?.let { target ->
            pendingPath = null
            loadMediaNow(target, pendingSeekSec, pendingAudioUrl, pendingReferer, pendingUserAgent, pendingCookie)
        }
    }

    fun open(
        pathOrUri: String,
        startPosSec: Double = 0.0,
        audioUrl: String = "",
        referer: String = "",
        userAgent: String = "",
        cookie: String = ""
    ) {
        currentPath = pathOrUri
        pendingSeekSec = startPosSec
        pendingAudioUrl = audioUrl
        pendingReferer = referer
        pendingUserAgent = userAgent
        pendingCookie = cookie
        if (!initialized || !surfaceAttached) {
            pendingPath = pathOrUri
            return
        }
        loadMediaNow(pathOrUri, startPosSec, audioUrl, referer, userAgent, cookie)
    }

    private fun loadMediaNow(
        pathOrUri: String,
        startPosSec: Double,
        audioUrl: String,
        referer: String,
        userAgent: String,
        cookie: String
    ) {
        if (startPosSec > 3.0) {
            MPVLib.setOptionString("start", String.format(java.util.Locale.ROOT, "+%.2f", startPosSec))
        } else {
            MPVLib.setOptionString("start", "none")
        }
        val isNet = pathOrUri.startsWith("http://", ignoreCase = true) ||
            pathOrUri.startsWith("https://", ignoreCase = true)
        if (isNet) {
            runCatching {
                MPVLib.setOptionString(
                    "user-agent",
                    userAgent.ifBlank { "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" }
                )
                MPVLib.setOptionString("referrer", referer)
                if (cookie.isNotBlank()) {
                    MPVLib.setOptionString("http-header-fields", "Cookie: $cookie")
                } else {
                    MPVLib.setOptionString("http-header-fields", "")
                }
            }
        }
        activeExternalAudioUrl = audioUrl
        externalAudioAttached = false
        lastAppliedShaderChain = null
        val isContentUri = pathOrUri.startsWith("content://", ignoreCase = true)
        var resolvedTarget = pathOrUri
        currentFileSizeBytes = when {
            !isNet && pathOrUri.startsWith("/") -> runCatching { File(pathOrUri).length() }.getOrDefault(0L)
            isContentUri -> runCatching {
                val pfd = context.contentResolver.openFileDescriptor(android.net.Uri.parse(pathOrUri), "r")
                val size = pfd?.statSize?.coerceAtLeast(0L) ?: 0L
                val fd = pfd?.detachFd() ?: -1
                if (fd >= 0) resolvedTarget = "fdclose://$fd"
                size
            }.getOrDefault(0L)
            else -> 0L
        }
        detectedBitrateMbps = 0f
        detectedLowBitrate1080p = false
        latestPositionSec = startPosSec.coerceAtLeast(0.0)
        _state.update {
            it.copy(
                playbackError = null,
                buffering = isNet,
                videoWidth = 0,
                videoHeight = 0,
                sourceIsNativeHdr = false
            )
        }
        // Defer applying resolution-adaptive shaders until mpv reports actual videoWidth/videoHeight
        // (prevents 1080p videos from briefly allocating 6K/8K 720p-tier Vulkan VRAM slabs!)
        MPVLib.command(arrayOf("loadfile", resolvedTarget, "replace"))
        MPVLib.setPropertyBoolean("pause", false)
    }

    fun applyQuality(newConfig: QualityConfig) {
        val old = _quality.value
        _quality.value = newConfig
        QualityPrefs.save(context, newConfig)
        if (!initialized) return

        val backendChanged = old.backend != newConfig.backend
        val hwChanged = old.hwDec != newConfig.hwDec

        val useDeband = newConfig.debandEnabled
        MPVLib.setPropertyString("deband", if (useDeband) "yes" else "no")
        if (useDeband) {
            MPVLib.setPropertyInt("deband-iterations", 2)
            MPVLib.setPropertyInt("deband-threshold", newConfig.cleanMode.debandThreshold.coerceAtLeast(48))
            MPVLib.setPropertyInt("deband-range", newConfig.cleanMode.debandRange.coerceAtLeast(20))
            MPVLib.setPropertyInt("deband-grain", newConfig.cleanMode.debandGrain.coerceAtLeast(0))
        }

        if (hwChanged) {
            MPVLib.setPropertyString("hwdec", newConfig.hwDec.mpvValue)
            MPVLib.setPropertyString(
                "framedrop",
                if (newConfig.hwDec == HwDecMode.MEDIACODEC) "vo" else "no"
            )
        }

        if (backendChanged && surfaceAttached) {
            val st = _state.value
            val wantVk = shouldUseVulkan(newConfig, st.hdrSupported, st.sourceIsNativeHdr)
            switchGpuApiIfNeeded(wantVulkan = wantVk, forceReopenVo = true)
        }

        if (old.motionSmooth != newConfig.motionSmooth || backendChanged) {
            applyMotionSmooth(newConfig.motionSmooth)
        }

        val hdrChanged = old.animeHdr != newConfig.animeHdr || hwChanged || backendChanged
        if (hdrChanged) {
            applyHdrPipeline(newConfig)
        }

        _state.update { it.copy(comparingOriginal = false, lastShaderError = null) }
        applyShadersOnly(newConfig, force = backendChanged || hwChanged || hdrChanged)
    }

    fun applyPreset(preset: ScenePreset) {
        val current = _quality.value
        applyQuality(
            current.copy(
                preset = preset,
                model = preset.model,
                sharpen = preset.sharpen,
                cleanMode = preset.cleanMode,
                antiAlias = preset.antiAlias,
                lineRepair = preset.lineRepair,
                motionSmooth = preset.motionSmooth,
                animeHdr = if (preset == ScenePreset.ECO) AnimeHdrMode.OFF else current.animeHdr,
                hwDec = preset.hwDec
            )
        )
    }

    fun setComparingOriginal(comparing: Boolean) {
        if (!initialized || comparing == _state.value.comparingOriginal) return
        _state.update { it.copy(comparingOriginal = comparing) }
        val cfg = _quality.value
        if (comparing) {
            lastAppliedShaderChain = ""
            MPVLib.setPropertyString("glsl-shaders", "")
            MPVLib.setPropertyString("deband", "no")
            applyHdrPipeline(cfg, comparingOriginal = true)
        } else {
            MPVLib.setPropertyString("deband", if (cfg.debandEnabled) "yes" else "no")
            applyHdrPipeline(cfg, comparingOriginal = false)
            applyShadersOnly(cfg, force = true)
        }
    }

    private fun refreshBitrateClassification() {
        if (!initialized) return
        val st = _state.value
        val dur = if (st.durationSec > 5.0) st.durationSec else (MPVLib.getPropertyDouble("duration") ?: 0.0)
        val fileBytes = if (currentFileSizeBytes > 0L) {
            currentFileSizeBytes.toDouble()
        } else {
            MPVLib.getPropertyDouble("file-size") ?: 0.0
        }
        val mbps = when {
            fileBytes > 0.0 && dur > 5.0 -> ((fileBytes * 8.0 / dur) / 1_000_000.0).toFloat()
            else -> ((MPVLib.getPropertyDouble("video-bitrate") ?: 0.0) / 1_000_000.0).toFloat()
        }
        if (mbps > 0.05f) {
            detectedBitrateMbps = mbps
            val codec = MPVLib.getPropertyString("video-format").orEmpty().lowercase()
            val isModernCodec = codec.contains("hevc") || codec.contains("265") ||
                codec.contains("av1") || codec.contains("vp9")
            val threshold = if (isModernCodec) 1.05f else 1.85f
            detectedLowBitrate1080p = st.videoHeight in 801..1200 && mbps <= threshold
        }
    }

    private fun applyShadersOnly(config: QualityConfig, force: Boolean = false) {
        if (!initialized) return
        val st = _state.value
        if (st.videoHeight <= 0 && config.hwDec != HwDecMode.MEDIACODEC) return
        refreshBitrateClassification()
        val files = ShaderCatalog.buildShaderFiles(
            config = config,
            shaderDir = shaderDir,
            videoWidth = st.videoWidth,
            videoHeight = st.videoHeight,
            screenHeight = screenHeightPx,
            hdrOutputActive = st.hdrActive,
            sourceIsNativeHdr = st.sourceIsNativeHdr,
            lowBitrate1080p = detectedLowBitrate1080p
        )
        val joined = files.joinToString(":") { it.absolutePath }
        if (!force && joined == lastAppliedShaderChain) return

        lastAppliedShaderChain = joined
        MPVLib.setPropertyString("glsl-shaders", joined)
        _state.update { it.copy(activeShaders = files.map { f -> f.name }) }
        val brTag = if (detectedBitrateMbps > 0f) {
            String.format(
                java.util.Locale.ROOT,
                " [%dx%d %.2fMbps lowBR=%s]",
                st.videoWidth, st.videoHeight, detectedBitrateMbps, detectedLowBitrate1080p
            )
        } else ""
        Log.i(TAG, "Applied shader chain (${files.size})$brTag: ${files.joinToString(" -> ") { it.name }}")
    }

    fun togglePause() {
        if (!initialized) return
        if (_state.value.eofReached) {
            seekAbsolute(0.0)
            MPVLib.setPropertyBoolean("pause", false)
        } else {
            MPVLib.setPropertyBoolean("pause", !_state.value.paused)
        }
    }

    fun setPaused(paused: Boolean) {
        if (!initialized) return
        MPVLib.setPropertyBoolean("pause", paused)
    }

    fun seekAbsolute(seconds: Double) {
        if (!initialized) return
        val clamped = seconds.coerceIn(0.0, (_state.value.durationSec).coerceAtLeast(0.0))
        MPVLib.command(arrayOf("seek", String.format(java.util.Locale.ROOT, "%.2f", clamped), "absolute+exact"))
    }

    fun seekRelative(deltaSeconds: Double) {
        if (!initialized) return
        MPVLib.command(arrayOf("seek", String.format(java.util.Locale.ROOT, "%.2f", deltaSeconds), "relative+exact"))
    }

    fun setSpeed(speed: Double) {
        if (!initialized) return
        MPVLib.setPropertyDouble("speed", speed.coerceIn(0.25, 4.0))
    }

    fun setScaleMode(mode: Int) {
        if (!initialized) return
        when (mode) {
            0 -> {
                MPVLib.setPropertyString("panscan", "0")
                MPVLib.setPropertyString("video-aspect-override", "no")
                MPVLib.setPropertyDouble("video-zoom", 0.0)
                MPVLib.setPropertyDouble("video-pan-x", 0.0)
                MPVLib.setPropertyDouble("video-pan-y", 0.0)
            }
            1 -> {
                MPVLib.setPropertyString("panscan", "1.0")
                MPVLib.setPropertyString("video-aspect-override", "no")
                MPVLib.setPropertyDouble("video-zoom", 0.0)
                MPVLib.setPropertyDouble("video-pan-x", 0.0)
                MPVLib.setPropertyDouble("video-pan-y", 0.0)
            }
            2 -> {
                MPVLib.setPropertyString("panscan", "0")
                MPVLib.setPropertyString("video-aspect-override", "16:9")
                MPVLib.setPropertyDouble("video-zoom", 0.0)
                MPVLib.setPropertyDouble("video-pan-x", 0.0)
                MPVLib.setPropertyDouble("video-pan-y", 0.0)
            }
            3 -> {
                MPVLib.setPropertyString("panscan", "0")
                MPVLib.setPropertyString("video-aspect-override", "4:3")
                MPVLib.setPropertyDouble("video-zoom", 0.0)
                MPVLib.setPropertyDouble("video-pan-x", 0.0)
                MPVLib.setPropertyDouble("video-pan-y", 0.0)
            }
        }
    }

    fun setVideoZoomAndPan(scale: Float, panX: Float, panY: Float) {
        if (!initialized) return
        val clampedScale = scale.coerceIn(0.75f, 3.5f)
        val zoomLog2 = kotlin.math.ln(clampedScale.toDouble()) / kotlin.math.ln(2.0)
        val maxPan = ((clampedScale - 1f) / (2f * clampedScale)).coerceAtLeast(0f)
        val cx = panX.coerceIn(-maxPan, maxPan).toDouble()
        val cy = panY.coerceIn(-maxPan, maxPan).toDouble()
        runCatching {
            MPVLib.setPropertyDouble("video-zoom", zoomLog2)
            MPVLib.setPropertyDouble("video-pan-x", cx)
            MPVLib.setPropertyDouble("video-pan-y", cy)
        }
    }

    fun resetZoomAndPan() {
        if (!initialized) return
        runCatching {
            MPVLib.setPropertyDouble("video-zoom", 0.0)
            MPVLib.setPropertyDouble("video-pan-x", 0.0)
            MPVLib.setPropertyDouble("video-pan-y", 0.0)
        }
    }

    fun captureScreenshot(outputFile: File, includeSubtitles: Boolean = true): Boolean {
        if (!initialized) return false
        return runCatching {
            MPVLib.setPropertyString("screenshot-format", "png")
            MPVLib.setPropertyString("screenshot-png-compression", "5")
            val flags = if (includeSubtitles) "subtitles" else "video"
            MPVLib.command(arrayOf("screenshot-to-file", outputFile.absolutePath, flags))
            outputFile.exists() && outputFile.length() > 1024L
        }.getOrDefault(false)
    }

    fun selectAudioTrack(id: Int) {
        if (!initialized) return
        MPVLib.setPropertyString("aid", if (id <= 0) "no" else id.toString())
        refreshTracks()
    }

    fun selectSubTrack(id: Int) {
        if (!initialized) return
        MPVLib.setPropertyString("sid", if (id <= 0) "no" else id.toString())
        refreshTracks()
    }

    fun adjustSubScale(scale: Double) {
        if (!initialized) return
        MPVLib.setPropertyDouble("sub-scale", scale.coerceIn(0.5, 2.0))
    }

    fun adjustSubPos(pos: Int) {
        if (!initialized) return
        MPVLib.setPropertyInt("sub-pos", pos.coerceIn(50, 100))
    }

    fun adjustSubDelay(delaySec: Double) {
        if (!initialized) return
        MPVLib.setPropertyDouble("sub-delay", delaySec)
    }

    fun addExternalSubtitle(filePath: String) {
        if (!initialized || filePath.isBlank()) return
        MPVLib.command(arrayOf("sub-add", filePath, "select"))
        refreshTracks()
    }

    fun setLoopFile(loop: Boolean) {
        if (!initialized) return
        MPVLib.setPropertyString("loop-file", if (loop) "inf" else "no")
    }

    fun setVolumeBoost(percent: Int) {
        if (!initialized) return
        MPVLib.setPropertyDouble("volume", percent.coerceIn(100, 200).toDouble())
    }

    fun refreshTracks() {
        if (!initialized) return
        val count = MPVLib.getPropertyInt("track-list/count") ?: 0
        val audios = mutableListOf<TrackItem>()
        val subs = mutableListOf<TrackItem>()
        for (i in 0 until count) {
            val type = MPVLib.getPropertyString("track-list/$i/type") ?: continue
            val id = MPVLib.getPropertyInt("track-list/$i/id") ?: continue
            val title = MPVLib.getPropertyString("track-list/$i/title").orEmpty()
            val lang = MPVLib.getPropertyString("track-list/$i/lang").orEmpty()
            val codec = MPVLib.getPropertyString("track-list/$i/codec").orEmpty()
            val selected = MPVLib.getPropertyBoolean("track-list/$i/selected") == true
            val item = TrackItem(id, type, title, lang, codec, selected)
            when (type) {
                "audio" -> audios += item
                "sub" -> subs += item
            }
        }
        _state.update { it.copy(audioTracks = audios, subTracks = subs) }
    }

    fun destroy() {
        if (!initialized) return
        initialized = false
        displayListener?.let { dl -> runCatching { displayManager?.unregisterDisplayListener(dl) } }
        displayListener = null
        currentSurface = null
        surfaceCallback?.let { cb -> surfaceView?.holder?.removeCallback(cb) }
        MPVLib.removeObserver(this)
        MPVLib.removeLogObserver(this)
        runCatching {
            if (surfaceAttached) {
                MPVLib.detachSurface()
                surfaceAttached = false
            }
            MPVLib.destroy()
        }
        surfaceView = null
        surfaceCallback = null
    }

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) {
        when (property) {
            "width" -> _state.update { it.copy(videoWidth = value.toInt()) }
            "height" -> {
                _state.update { it.copy(videoHeight = value.toInt()) }
                if (!_state.value.comparingOriginal) {
                    applyShadersOnly(_quality.value)
                }
            }
            "frame-drop-count" -> _state.update { it.copy(frameDrops = value.toInt()) }
            "track-list/count" -> refreshTracks()
        }
    }

    override fun eventProperty(property: String, value: Double) {
        val now = android.os.SystemClock.uptimeMillis()
        when (property) {
            "time-pos" -> {
                latestPositionSec = value
                // Throttle UI recomposition: 4Hz when HUD visible, skip when HUD hidden so display drops to 48Hz!
                if (uiHudVisible && (now - lastPosEmitMs >= 250L)) {
                    lastPosEmitMs = now
                    _state.update { it.copy(positionSec = value) }
                }
            }
            "duration" -> {
                _state.update { it.copy(durationSec = value) }
                if (!_state.value.comparingOriginal && _state.value.videoHeight in 801..1200) {
                    applyShadersOnly(_quality.value)
                }
            }
            "demuxer-cache-time" -> {
                if (uiHudVisible && (now - lastBufEmitMs >= 1000L)) {
                    lastBufEmitMs = now
                    _state.update { it.copy(bufferedSec = value) }
                }
            }
            "estimated-vf-fps" -> {
                if (uiHudVisible && (now - lastFpsEmitMs >= 700L)) {
                    lastFpsEmitMs = now
                    _state.update { it.copy(estimatedFps = value) }
                }
            }
            "container-fps" -> {
                _state.update { it.copy(containerFps = value) }
                updateSurfaceFrameRateHint()
            }
            "speed" -> _state.update { it.copy(speed = value) }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        when (property) {
            "pause" -> _state.update { it.copy(paused = value) }
            "paused-for-cache" -> _state.update { it.copy(buffering = value) }
            "eof-reached" -> _state.update { it.copy(eofReached = value) }
        }
    }

    override fun eventProperty(property: String, value: String) {
        when (property) {
            "hwdec-current" -> _state.update { it.copy(hwdecCurrent = value) }
            "current-vo" -> _state.update { it.copy(voCurrent = value) }
            "media-title" -> _state.update { it.copy(mediaTitle = value) }
            "video-params/gamma" -> {
                val nativeHdr = value.equals("pq", ignoreCase = true) || value.equals("hlg", ignoreCase = true)
                if (nativeHdr != _state.value.sourceIsNativeHdr) {
                    _state.update { it.copy(sourceIsNativeHdr = nativeHdr) }
                    applyHdrPipeline(_quality.value)
                    if (!_state.value.comparingOriginal) {
                        applyShadersOnly(_quality.value, force = true)
                    }
                }
            }
        }
    }

    override fun event(eventId: Int) {
        if (eventId == MPVLib.Event.FILE_LOADED) {
            if (activeExternalAudioUrl.isNotBlank() && !externalAudioAttached) {
                externalAudioAttached = true
                Log.i(TAG, "Attaching external DASH audio track via audio-add")
                MPVLib.command(arrayOf("audio-add", activeExternalAudioUrl, "select"))
            }
        }
        if (eventId == MPVLib.Event.FILE_LOADED || eventId == MPVLib.Event.VIDEO_RECONFIG) {
            _state.update { it.copy(playbackError = null, buffering = false) }
            refreshTracks()
            if (!_state.value.comparingOriginal) {
                applyShadersOnly(_quality.value)
            }
        }
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        val msg = text.trim()
        if (msg.contains("shader compile log (status=0)", ignoreCase = true) ||
            msg.contains("shader link log (status=0)", ignoreCase = true)
        ) {
            Log.e(TAG, "Shader error [$prefix]: $msg")
            _state.update { it.copy(lastShaderError = msg.take(120)) }
        } else if (
            msg.contains("Failed to recognize file format", ignoreCase = true) ||
            msg.contains("Failed to open", ignoreCase = true) ||
            msg.contains("HTTP error", ignoreCase = true) ||
            msg.contains("403 Forbidden", ignoreCase = true) ||
            msg.contains("404 Not Found", ignoreCase = true)
        ) {
            Log.e(TAG, "Playback error [$prefix]: $msg")
            val friendly = when {
                msg.contains("403", ignoreCase = true) -> "服务器拒绝访问 (403)，请尝试在「网页嗅探」中打开并自动附带 Referer / Cookie"
                msg.contains("404", ignoreCase = true) -> "视频地址不存在或已失效 (404)"
                msg.contains("Failed to recognize file format", ignoreCase = true) -> "该链接不是直接视频流（可能是网页），请返回使用「网页嗅探」抓取真实视频地址"
                else -> "无法打开该视频源：${msg.take(90)}"
            }
            _state.update { it.copy(playbackError = friendly, buffering = false) }
        } else if (level <= 20 && !msg.contains("Both surface and native_window are NULL")) {
            Log.e(TAG, "mpv [$prefix]: $msg")
        }
    }
}
