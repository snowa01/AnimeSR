package com.animesr.player.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class RenderBackend(val mpvVo: String, val label: String) {
    GPU_NEXT("gpu-next", "智能引擎"),
    GPU("gpu", "OpenGL")
}

enum class HwDecMode(val mpvValue: String, val label: String) {
    MEDIACODEC_COPY("mediacodec-copy", "硬件回拷"),
    MEDIACODEC("mediacodec", "纯硬解"),
    SOFTWARE("no", "软件解码")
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

enum class SuperResProfile(val id: String, val label: String) {
    STANDARD("standard", "标准"),
    FLAGSHIP_VL("flagship_vl", "高质量")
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
    SOFT("soft", "开启", "开", "AnimeHDR_HLG_Opt.glsl", 2.25f)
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
    val hwDec: HwDecMode = HwDecMode.MEDIACODEC_COPY,
    val srProfile: SuperResProfile = SuperResProfile.STANDARD
) {
    val superResEnabled: Boolean
        get() = model != UpscaleModel.OFF && hwDec != HwDecMode.MEDIACODEC

    val isExperimentalSrActive: Boolean
        get() = superResEnabled && srProfile != SuperResProfile.STANDARD

    val hdrEnabled: Boolean
        get() = animeHdr != AnimeHdrMode.OFF

    val debandEnabled: Boolean
        get() = superResEnabled || hdrEnabled

    val displaySummary: String
        get() = when {
            superResEnabled && hdrEnabled -> "${if (srProfile == SuperResProfile.STANDARD) "超分" else srProfile.label} · HDR"
            superResEnabled -> if (srProfile == SuperResProfile.STANDARD) "超分" else srProfile.label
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

    fun withSrProfile(profile: SuperResProfile): QualityConfig {
        return withSuperRes(true).copy(srProfile = profile)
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
    private const val PREF_NAME = "animesr_quality_v9"

    private val _config = MutableStateFlow(QualityConfig())
    val config: StateFlow<QualityConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    fun load(context: Context): QualityConfig {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val srOn = if (sp.contains("srEnabledV11")) {
            sp.getBoolean("srEnabledV11", true)
        } else {
            sp.getString("preset", ScenePreset.ANIME_DUAL.id) != ScenePreset.ECO.id
        }
        val savedProfile = SuperResProfile.entries.firstOrNull { it.id == sp.getString("srProfileV1", null) }
            ?: SuperResProfile.STANDARD
        val hdrOn = sp.getString("animeHdr", AnimeHdrMode.OFF.id) != AnimeHdrMode.OFF.id
        val backend = RenderBackend.entries.firstOrNull { it.mpvVo == sp.getString("backend", null) }
            ?: RenderBackend.GPU_NEXT
        val base = QualityConfig(backend = backend).withSuperRes(srOn).withHdr(hdrOn)
            .copy(srProfile = savedProfile)
        val savedHw = HwDecMode.entries.firstOrNull { it.mpvValue == sp.getString("hwDec", null) }
        val resolved = if (savedHw == HwDecMode.SOFTWARE) base.copy(hwDec = HwDecMode.SOFTWARE) else base
        _config.value = resolved
        loaded = true
        return resolved
    }

    fun ensureLoaded(context: Context): QualityConfig =
        if (loaded) _config.value else load(context)

    fun save(context: Context, cfg: QualityConfig) {
        _config.value = cfg
        loaded = true
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("srEnabledV11", cfg.superResEnabled)
            .putString("srProfileV1", cfg.srProfile.id)
            .putString("preset", if (cfg.superResEnabled) ScenePreset.ANIME_DUAL.id else ScenePreset.ECO.id)
            .putString("animeHdr", cfg.animeHdr.id)
            .putString("backend", cfg.backend.mpvVo)
            .putString("hwDec", cfg.hwDec.mpvValue)
            .apply()
    }

    fun resetDefaults(context: Context): QualityConfig {
        val def = QualityConfig()
        save(context, def)
        return def
    }

    fun loadDebugOverlay(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean("debugOverlay", false)

    fun saveDebugOverlay(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("debugOverlay", enabled).apply()
    }
}

object ShaderCatalog {
    private const val TAG = "ShaderCatalog"
    private const val SHADER_VERSION = 64

    private const val ANIME_CLEAN_LITE = "AnimeCleanLite.glsl"
    private const val ANIME4K_RESTORE_L = "Anime4K_Restore_CNN_L.glsl"
    private const val ANIME4K_RESTORE_VL = "Anime4K_Restore_CNN_VL.glsl"
    private const val ANIME4K_UPSCALE_VL = "Anime4K_Upscale_CNN_x2_VL.glsl"
    private const val CFL_LITE = "CfL_Prediction_Lite.glsl"
    private const val DESCALE_LOW_BITRATE_768P = "Descale_LowBitrate_768p.glsl"
    private const val CLAMP_HIGHLIGHTS = "Anime4K_Clamp_Highlights.glsl"
    private const val ANIME4K_RESTORE_M = "Anime4K_Restore_CNN_M.glsl"
    private const val ANIME4K_UPSCALE_M = "Anime4K_Upscale_CNN_x2_M.glsl"
    private const val ANIME4K_DENOISE_VL = "Anime4K_Upscale_Denoise_CNN_x2_VL.glsl"
    private const val POST_FUSED_DUAL_SDR = "PostFused_Dual_SDR.glsl"
    private const val CAS_OUTPUT = "CAS.glsl"
    private const val ANIME_HDR_PQ_OPT = "AnimeHDR_PQ_Opt.glsl"
    private const val ANIME_HDR_HLG_OPT = "AnimeHDR_HLG_Opt.glsl"

    fun ensureExtracted(context: Context): File {
        val dir = File(context.filesDir, "mpv/shaders")
        if (!dir.exists()) dir.mkdirs()

        val prefs = context.getSharedPreferences("animesr_shaders", Context.MODE_PRIVATE)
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
        lowBitrate1080p: Boolean = false,
        useOledHlgHdr: Boolean = false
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

            when (config.srProfile) {
                SuperResProfile.FLAGSHIP_VL -> {
                    if (config.cleanMode != CleanMode.OFF && (isSub1080p || is1080pTier)) {
                        names += ANIME_CLEAN_LITE
                    }
                    names += CFL_LITE
                    if (needsUpscale) {
                        if (useLowBitrateVl) {
                            names += DESCALE_LOW_BITRATE_768P
                            names += CLAMP_HIGHLIGHTS
                            names += ANIME4K_DENOISE_VL
                        } else if (isSub1080p || is1080pTier) {
                            names += ANIME4K_RESTORE_L
                            names += ANIME4K_UPSCALE_M
                        }
                    }
                    if (!sourceIsNativeHdr && config.sharpen != SharpenMode.OFF) {
                        names += CAS_OUTPUT
                    }
                    if (!sourceIsNativeHdr && (config.antiAlias != AntiAliasMode.OFF || config.lineRepair != LineRepairMode.OFF)) {
                        names += POST_FUSED_DUAL_SDR
                    }
                }

                SuperResProfile.STANDARD -> {
                    if (config.cleanMode != CleanMode.OFF && (isSub1080p || is1080pTier)) {
                        names += ANIME_CLEAN_LITE
                    }
                    names += CFL_LITE
                    if (needsUpscale) {
                        if (isSub1080p) {
                            names += CLAMP_HIGHLIGHTS
                            names += ANIME4K_DENOISE_VL
                        } else if (useLowBitrateVl) {
                            names += DESCALE_LOW_BITRATE_768P
                            names += CLAMP_HIGHLIGHTS
                            names += ANIME4K_DENOISE_VL
                        } else if (is1080pTier) {
                            names += ANIME4K_RESTORE_M
                            names += ANIME4K_UPSCALE_M
                        }
                    }
                    if (!sourceIsNativeHdr && config.sharpen != SharpenMode.OFF) {
                        names += CAS_OUTPUT
                    }
                    if (!sourceIsNativeHdr && (config.antiAlias != AntiAliasMode.OFF || config.lineRepair != LineRepairMode.OFF)) {
                        names += POST_FUSED_DUAL_SDR
                    }
                }
            }
        }

        if (useAnimePqHdr) {
            names += if (useOledHlgHdr) ANIME_HDR_HLG_OPT else ANIME_HDR_PQ_OPT
        }

        return names.distinct().map { File(shaderDir, it) }.filter { it.exists() }
    }
}
