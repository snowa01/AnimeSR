package com.xring.player.engine

import android.content.Context
import android.util.Log
import java.io.File

enum class RenderBackend(val mpvVo: String, val label: String, val desc: String) {
    GPU_NEXT("gpu-next", "智能引擎", "按需自动切换 OpenGL / Vulkan"),
    GPU("gpu", "OpenGL", "经典兼容模式")
}

enum class HwDecMode(val mpvValue: String, val label: String, val desc: String) {
    MEDIACODEC_COPY("mediacodec-copy", "硬件回拷", "支持超分与滤镜"),
    MEDIACODEC("mediacodec", "纯硬解", "直通省电"),
    SOFTWARE("no", "软件解码", "CPU 解码")
}

enum class UpscaleModel(
    val id: String,
    val label: String,
    val shortLabel: String,
    val assetFiles: List<String>
) {
    OFF("off", "原画", "原画", emptyList()),
    ANIME4K_DUAL_CNN(
        "anime4k_dual_cnn",
        "动漫超分",
        "超分",
        listOf("Anime4K_Upscale_Denoise_CNN_x2_VL.glsl")
    )
}

enum class SharpenMode(val id: String, val label: String, val assetFile: String?) {
    OFF("off", "关闭", null),
    CAS("cas", "CAS", "CAS.glsl")
}

enum class CleanMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val lumaPreFile: String?,
    val debandThreshold: Int,
    val debandRange: Int,
    val debandGrain: Int
) {
    OFF("off", "关闭", "关", null, 0, 16, 0),
    LITE("lite", "轻度", "轻度", "AnimeCleanLite.glsl", 48, 20, 0)
}

enum class AntiAliasMode(
    val id: String,
    val label: String,
    val shortLabel: String
) {
    OFF("off", "关闭", "关"),
    LITE("lite", "开启", "开")
}

enum class LineRepairMode(
    val id: String,
    val label: String,
    val shortLabel: String
) {
    OFF("off", "关闭", "关"),
    LITE("lite", "开启", "开")
}

enum class MotionSmoothMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val interpolate: Boolean,
    val tscale: String
) {
    OFF("off", "关闭", "关", false, "oversample")
}

enum class AnimeHdrMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val assetFile: String?,
    val targetHeadroom: Float
) {
    OFF("off", "关闭", "关", null, 1.0f),
    SOFT("soft", "开启", "开", "AnimeHDR_PQ.glsl", 2.25f)
}

enum class ScenePreset(
    val id: String,
    val label: String,
    val subtitle: String,
    val model: UpscaleModel,
    val sharpen: SharpenMode,
    val cleanMode: CleanMode,
    val antiAlias: AntiAliasMode,
    val lineRepair: LineRepairMode,
    val motionSmooth: MotionSmoothMode,
    val hwDec: HwDecMode
) {
    ANIME_DUAL(
        "anime_dual", "动漫超分", "洁净丝滑",
        UpscaleModel.ANIME4K_DUAL_CNN, SharpenMode.CAS, CleanMode.LITE, AntiAliasMode.LITE, LineRepairMode.LITE,
        MotionSmoothMode.OFF, HwDecMode.MEDIACODEC_COPY
    ),
    ECO(
        "eco", "原画", "硬解直通",
        UpscaleModel.OFF, SharpenMode.OFF, CleanMode.OFF, AntiAliasMode.OFF, LineRepairMode.OFF,
        MotionSmoothMode.OFF, HwDecMode.MEDIACODEC
    )
}

data class QualityConfig(
    val preset: ScenePreset? = ScenePreset.ANIME_DUAL,
    val model: UpscaleModel = UpscaleModel.ANIME4K_DUAL_CNN,
    val sharpen: SharpenMode = SharpenMode.CAS,
    val cleanMode: CleanMode = CleanMode.LITE,
    val antiAlias: AntiAliasMode = AntiAliasMode.LITE,
    val lineRepair: LineRepairMode = LineRepairMode.LITE,
    val motionSmooth: MotionSmoothMode = MotionSmoothMode.OFF,
    val animeHdr: AnimeHdrMode = AnimeHdrMode.OFF,
    val backend: RenderBackend = RenderBackend.GPU_NEXT,
    val hwDec: HwDecMode = HwDecMode.MEDIACODEC_COPY
) {
    val superResEnabled: Boolean
        get() = model != UpscaleModel.OFF && hwDec != HwDecMode.MEDIACODEC

    val hdrEnabled: Boolean
        get() = animeHdr != AnimeHdrMode.OFF

    val debandEnabled: Boolean
        get() = superResEnabled || hdrEnabled

    val displaySummary: String
        get() = when {
            superResEnabled && hdrEnabled -> "超分 · HDR"
            superResEnabled -> "超分"
            hdrEnabled -> "HDR"
            else -> "原画"
        }

    fun withSuperRes(enabled: Boolean): QualityConfig {
        return if (enabled) {
            copy(
                preset = ScenePreset.ANIME_DUAL,
                model = UpscaleModel.ANIME4K_DUAL_CNN,
                sharpen = SharpenMode.CAS,
                cleanMode = CleanMode.LITE,
                antiAlias = AntiAliasMode.LITE,
                lineRepair = LineRepairMode.LITE,
                motionSmooth = MotionSmoothMode.OFF,
                hwDec = HwDecMode.MEDIACODEC_COPY
            )
        } else {
            copy(
                preset = ScenePreset.ECO,
                model = UpscaleModel.OFF,
                sharpen = SharpenMode.OFF,
                cleanMode = CleanMode.OFF,
                antiAlias = AntiAliasMode.OFF,
                lineRepair = LineRepairMode.OFF,
                motionSmooth = MotionSmoothMode.OFF,
                hwDec = if (hdrEnabled) HwDecMode.MEDIACODEC_COPY else HwDecMode.MEDIACODEC
            )
        }
    }

    fun withHdr(enabled: Boolean): QualityConfig {
        return if (enabled) {
            copy(
                animeHdr = AnimeHdrMode.SOFT,
                backend = RenderBackend.GPU_NEXT,
                hwDec = HwDecMode.MEDIACODEC_COPY
            )
        } else {
            copy(
                animeHdr = AnimeHdrMode.OFF,
                hwDec = if (superResEnabled) HwDecMode.MEDIACODEC_COPY else HwDecMode.MEDIACODEC
            )
        }
    }
}

object QualityPrefs {
    private const val PREF_NAME = "xring_quality_v9"

    fun load(context: Context): QualityConfig {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val srOn = if (sp.contains("srEnabledV11")) {
            sp.getBoolean("srEnabledV11", true)
        } else {
            sp.getString("preset", ScenePreset.ANIME_DUAL.id) != ScenePreset.ECO.id
        }
        val hdrOn = sp.getString("animeHdr", AnimeHdrMode.OFF.id) != AnimeHdrMode.OFF.id
        val backend = RenderBackend.entries.firstOrNull { it.mpvVo == sp.getString("backend", null) }
            ?: RenderBackend.GPU_NEXT
        val base = QualityConfig(backend = backend).withSuperRes(srOn).withHdr(hdrOn)
        val savedHw = HwDecMode.entries.firstOrNull { it.mpvValue == sp.getString("hwDec", null) }
        return if (savedHw == HwDecMode.SOFTWARE) base.copy(hwDec = HwDecMode.SOFTWARE) else base
    }

    fun save(context: Context, cfg: QualityConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("srEnabledV11", cfg.superResEnabled)
            .putString("preset", if (cfg.superResEnabled) ScenePreset.ANIME_DUAL.id else ScenePreset.ECO.id)
            .putString("animeHdr", cfg.animeHdr.id)
            .putString("backend", cfg.backend.mpvVo)
            .putString("hwDec", cfg.hwDec.mpvValue)
            .apply()
    }

    fun loadDebugOverlay(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean("debugOverlay", false)

    fun saveDebugOverlay(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("debugOverlay", enabled).apply()
    }
}

object ShaderCatalog {
    private const val TAG = "ShaderCatalog"
    private const val SHADER_VERSION = 52

    private const val ANIME_CLEAN_LITE = "AnimeCleanLite.glsl"
    private const val CFL_LITE = "CfL_Prediction_Lite.glsl"
    private const val DESCALE_LOW_BITRATE_768P = "Descale_LowBitrate_768p.glsl"
    private const val CLAMP_HIGHLIGHTS = "Anime4K_Clamp_Highlights.glsl"
    private const val ANIME4K_RESTORE_M = "Anime4K_Restore_CNN_M.glsl"
    private const val ANIME4K_UPSCALE_M = "Anime4K_Upscale_CNN_x2_M.glsl"
    private const val ANIME4K_DENOISE_VL = "Anime4K_Upscale_Denoise_CNN_x2_VL.glsl"
    private const val POST_FUSED_DUAL_SDR = "PostFused_Dual_SDR.glsl"
    private const val CAS_OUTPUT = "CAS.glsl"
    private const val ANIME_HDR_PQ = "AnimeHDR_PQ.glsl"

    fun ensureExtracted(context: Context): File {
        val dir = File(context.filesDir, "mpv/shaders")
        if (!dir.exists()) dir.mkdirs()

        val prefs = context.getSharedPreferences("xring_shaders", Context.MODE_PRIVATE)
        val savedVer = prefs.getInt("ver", 0)
        val forceCopy = savedVer < SHADER_VERSION

        val assetFiles = context.assets.list("shaders").orEmpty().toSet()
        if (forceCopy) {
            dir.listFiles()?.forEach { existing ->
                if (existing.name !in assetFiles) {
                    runCatching { existing.delete() }
                }
            }
        }
        for (name in assetFiles) {
            val outFile = File(dir, name)
            if (forceCopy || !outFile.exists() || outFile.length() == 0L) {
                runCatching {
                    context.assets.open("shaders/$name").use { input ->
                        outFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }.onFailure {
                    Log.e(TAG, "Failed extracting shader $name", it)
                }
            }
        }
        if (forceCopy) {
            prefs.edit().putInt("ver", SHADER_VERSION).apply()
        }
        return dir
    }

    fun buildShaderFiles(
        config: QualityConfig,
        shaderDir: File,
        videoWidth: Int,
        videoHeight: Int,
        screenHeight: Int,
        hdrOutputActive: Boolean = false,
        sourceIsNativeHdr: Boolean = false,
        lowBitrate1080p: Boolean = false
    ): List<File> {
        if (config.hwDec == HwDecMode.MEDIACODEC) return emptyList()

        val useAnimePqHdr = hdrOutputActive && !sourceIsNativeHdr && config.hdrEnabled
        val names = mutableListOf<String>()

        if (config.superResEnabled) {
            val isSub1080p = videoHeight in 1..800
            val is1080pTier = videoHeight in 801..1200
            val useLowBitrateVl = is1080pTier && lowBitrate1080p
            val needsUpscale = videoHeight <= 0 || screenHeight <= 0 ||
                (screenHeight.toFloat() / videoHeight.toFloat()) >= 1.25f

            // Edge-preserving Luma + Chroma pre-clean wipes H.264 mosquito noise & 4:2:0 color bleed on <=1080p!
            if (isSub1080p || is1080pTier) {
                names += ANIME_CLEAN_LITE
            }
            names += CFL_LITE
            if (needsUpscale) {
                if (isSub1080p) {
                    // <=800p (720p) -> Clamp_Highlights + flagship Denoise_CNN_x2_VL (147KB -> 1440p)
                    names += CLAMP_HIGHLIGHTS
                    names += ANIME4K_DENOISE_VL
                } else if (useLowBitrateVl) {
                    // Low-bitrate blurry 1080p (e.g. <=2.0Mbps H.264 webrip) -> Catmull-Rom 771p descale
                    // + flagship 147KB Denoise_CNN_x2_VL (-> 2742x1542): wipes compression blur & reconstructs crisp ink!
                    names += DESCALE_LOW_BITRATE_768P
                    names += CLAMP_HIGHLIGHTS
                    names += ANIME4K_DENOISE_VL
                } else if (is1080pTier) {
                    // Clean normal/high-bitrate 1080p -> Restore_CNN_M + Upscale_CNN_x2_M (-> 4K, 0 drops)
                    names += ANIME4K_RESTORE_M
                    names += ANIME4K_UPSCALE_M
                }
            }
            names += CAS_OUTPUT
            names += POST_FUSED_DUAL_SDR
        }

        if (useAnimePqHdr) {
            names += ANIME_HDR_PQ
        }

        return names.distinct().map { File(shaderDir, it) }.filter { it.exists() }
    }
}
