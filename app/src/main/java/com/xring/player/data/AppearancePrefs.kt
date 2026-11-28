package com.xring.player.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

enum class ThemeMode(val id: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "日间"),
    DARK("dark", "夜间")
}

enum class AccentSource(val id: String, val label: String, val desc: String) {
    SYSTEM_MONET("system_monet", "系统莫奈", "跟随 Android Material You 动态取色"),
    WALLPAPER_MONET("wallpaper_monet", "壁纸取色", "自动提取自定义背景的主视觉色调"),
    PRESET("preset", "精选色板", "手工调校的高对比动漫与影院主题色")
}

enum class AccentPreset(
    val id: String,
    val label: String,
    val lightArgb: Long,
    val darkArgb: Long,
    val secondaryArgb: Long
) {
    CYAN("cyan", "天青琉璃", 0xFF0077C2, 0xFF63C5FF, 0xFF8B7CFA),
    SAKURA("sakura", "樱花绯红", 0xFFD6336C, 0xFFFF7EB6, 0xFFB084F8),
    VIOLET("violet", "极光幻紫", 0xFF6D28D9, 0xFFA78BFA, 0xFF60A5FA),
    EMERALD("emerald", "翡翠青岚", 0xFF059669, 0xFF34D399, 0xFF38BDF8),
    AMBER("amber", "琥珀暖阳", 0xFFD97706, 0xFFFBBF24, 0xFFFB7185),
    OCEAN("ocean", "深海星蓝", 0xFF1D4ED8, 0xFF60A5FA, 0xFF2DD4BF)
}

enum class BackdropStyle(
    val id: String,
    val label: String,
    val desc: String,
    val defaultBlurDp: Float,
    val defaultSurfaceOpacity: Float,
    val defaultScrim: Float
) {
    SOLID("solid", "纯净", "纯色不透明，极致清晰省电", 0f, 1.0f, 0.0f),
    MICA("mica", "云母", "柔和漫射着色，温润耐看", 34f, 0.86f, 0.44f),
    ACRYLIC("acrylic", "亚克力", "细腻毛玻璃透景，层次立体", 20f, 0.72f, 0.28f),
    CRYSTAL("crystal", "琉璃通透", "低模糊高通透，尽显壁纸细节", 8f, 0.56f, 0.18f)
}

data class AppearanceConfig(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentSource: AccentSource = AccentSource.SYSTEM_MONET,
    val accentPreset: AccentPreset = AccentPreset.CYAN,
    val backdropStyle: BackdropStyle = BackdropStyle.MICA,
    val blurRadiusDp: Float = 26f,
    val surfaceOpacity: Float = 0.86f,
    val backdropScrim: Float = 0.40f,
    val hasWallpaper: Boolean = false,
    val wallpaperVersion: Long = 0L,
    val wallpaperSeedArgb: Int = 0xFF63C5FF.toInt()
)

object AppearanceStore {
    private const val PREF_NAME = "mirror_appearance_v1"
    private const val WALLPAPER_FILENAME = "mirror_wallpaper.jpg"

    private val _config = MutableStateFlow(AppearanceConfig())
    val config: StateFlow<AppearanceConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    fun wallpaperFile(context: Context): File = File(context.filesDir, WALLPAPER_FILENAME)

    fun ensureLoaded(context: Context): AppearanceConfig {
        if (loaded) return _config.value
        synchronized(this) {
            if (loaded) return _config.value
            val appCtx = context.applicationContext
            val sp = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val theme = ThemeMode.entries.firstOrNull { it.id == sp.getString("themeMode", null) }
                ?: ThemeMode.SYSTEM
            val source = AccentSource.entries.firstOrNull { it.id == sp.getString("accentSource", null) }
                ?: AccentSource.SYSTEM_MONET
            val preset = AccentPreset.entries.firstOrNull { it.id == sp.getString("accentPreset", null) }
                ?: AccentPreset.CYAN
            val style = BackdropStyle.entries.firstOrNull { it.id == sp.getString("backdropStyle", null) }
                ?: BackdropStyle.MICA
            val blur = sp.getFloat("blurRadiusDp", style.defaultBlurDp).coerceIn(0f, 48f)
            val opacity = sp.getFloat("surfaceOpacity", style.defaultSurfaceOpacity).coerceIn(0.35f, 1.0f)
            val scrim = sp.getFloat("backdropScrim", style.defaultScrim).coerceIn(0.0f, 0.85f)
            val wpFile = wallpaperFile(appCtx)
            val hasWp = wpFile.exists() && wpFile.length() > 1024L
            val wpVer = sp.getLong("wallpaperVersion", if (hasWp) wpFile.lastModified() else 0L)
            val wpSeed = sp.getInt("wallpaperSeedArgb", 0xFF63C5FF.toInt())

            val cfg = AppearanceConfig(
                themeMode = theme,
                accentSource = source,
                accentPreset = preset,
                backdropStyle = style,
                blurRadiusDp = blur,
                surfaceOpacity = opacity,
                backdropScrim = scrim,
                hasWallpaper = hasWp,
                wallpaperVersion = wpVer,
                wallpaperSeedArgb = wpSeed
            )
            _config.value = cfg
            loaded = true
            return cfg
        }
    }

    fun update(context: Context, transform: (AppearanceConfig) -> AppearanceConfig) {
        ensureLoaded(context)
        val next = transform(_config.value).let { c ->
            c.copy(
                blurRadiusDp = c.blurRadiusDp.coerceIn(0f, 48f),
                surfaceOpacity = c.surfaceOpacity.coerceIn(0.35f, 1.0f),
                backdropScrim = c.backdropScrim.coerceIn(0.0f, 0.85f)
            )
        }
        _config.value = next
        persist(context.applicationContext, next)
    }

    fun applyBackdropPreset(context: Context, style: BackdropStyle) {
        update(context) { cur ->
            cur.copy(
                backdropStyle = style,
                blurRadiusDp = style.defaultBlurDp,
                surfaceOpacity = style.defaultSurfaceOpacity,
                backdropScrim = style.defaultScrim
            )
        }
    }

    fun resetDefaults(context: Context) {
        val cur = ensureLoaded(context)
        val next = AppearanceConfig(
            hasWallpaper = cur.hasWallpaper,
            wallpaperVersion = cur.wallpaperVersion,
            wallpaperSeedArgb = cur.wallpaperSeedArgb
        )
        _config.value = next
        persist(context.applicationContext, next)
    }

    suspend fun importWallpaper(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appCtx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) return@withContext false

            var sample = 1
            while (maxOf(rawW / sample, rawH / sample) > 2048) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = appCtx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return@withContext false

            val seedColor = extractWallpaperSeedColor(bmp)
            val dest = wallpaperFile(appCtx)
            FileOutputStream(dest).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            bmp.recycle()

            val ver = System.currentTimeMillis()
            update(appCtx) { cur ->
                val nextStyle = if (cur.backdropStyle == BackdropStyle.SOLID) BackdropStyle.ACRYLIC else cur.backdropStyle
                cur.copy(
                    hasWallpaper = true,
                    wallpaperVersion = ver,
                    wallpaperSeedArgb = seedColor,
                    backdropStyle = nextStyle,
                    blurRadiusDp = if (cur.backdropStyle == BackdropStyle.SOLID) nextStyle.defaultBlurDp else cur.blurRadiusDp,
                    surfaceOpacity = if (cur.backdropStyle == BackdropStyle.SOLID) nextStyle.defaultSurfaceOpacity else cur.surfaceOpacity,
                    backdropScrim = if (cur.backdropStyle == BackdropStyle.SOLID) nextStyle.defaultScrim else cur.backdropScrim
                )
            }
            true
        }.getOrDefault(false)
    }

    fun clearWallpaper(context: Context) {
        val appCtx = context.applicationContext
        runCatching { wallpaperFile(appCtx).delete() }
        update(appCtx) { cur ->
            cur.copy(
                hasWallpaper = false,
                wallpaperVersion = System.currentTimeMillis(),
                accentSource = if (cur.accentSource == AccentSource.WALLPAPER_MONET) AccentSource.SYSTEM_MONET else cur.accentSource
            )
        }
    }

    suspend fun loadWallpaperBitmap(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        val f = wallpaperFile(context.applicationContext)
        if (!f.exists() || f.length() <= 1024L) return@withContext null
        runCatching {
            BitmapFactory.decodeFile(f.absolutePath)
        }.getOrNull()
    }

    private fun persist(context: Context, cfg: AppearanceConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("themeMode", cfg.themeMode.id)
            .putString("accentSource", cfg.accentSource.id)
            .putString("accentPreset", cfg.accentPreset.id)
            .putString("backdropStyle", cfg.backdropStyle.id)
            .putFloat("blurRadiusDp", cfg.blurRadiusDp)
            .putFloat("surfaceOpacity", cfg.surfaceOpacity)
            .putFloat("backdropScrim", cfg.backdropScrim)
            .putLong("wallpaperVersion", cfg.wallpaperVersion)
            .putInt("wallpaperSeedArgb", cfg.wallpaperSeedArgb)
            .apply()
    }

    /**
     * Lightweight zero-dependency Monet seed extractor:
     * downsamples wallpaper to 48x48 and finds the most vivid yet harmonious hue bucket.
     */
    private fun extractWallpaperSeedColor(bitmap: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val pixels = IntArray(48 * 48)
        small.getPixels(pixels, 0, 48, 0, 0, 48, 48)
        if (small !== bitmap) small.recycle()

        val hueBins = FloatArray(36)
        val satSum = FloatArray(36)
        val valSum = FloatArray(36)
        val count = IntArray(36)
        val hsv = FloatArray(3)

        for (px in pixels) {
            android.graphics.Color.colorToHSV(px, hsv)
            val s = hsv[1]
            val v = hsv[2]
            if (v < 0.16f || v > 0.96f || s < 0.14f) continue
            val bin = ((hsv[0] / 10f).toInt()).coerceIn(0, 35)
            // Favor saturated mid-bright colors (avoid dark mud & blown-out highlights)
            val lumaWeight = 1f - abs(v - 0.62f) * 1.1f
            val weight = (s * s + 0.15f) * lumaWeight.coerceAtLeast(0.1f)
            hueBins[bin] += weight
            satSum[bin] += s
            valSum[bin] += v
            count[bin]++
        }

        var bestBin = -1
        var bestScore = 0f
        for (i in 0 until 36) {
            if (hueBins[i] > bestScore && count[i] > 0) {
                bestScore = hueBins[i]
                bestBin = i
            }
        }
        if (bestBin < 0) return 0xFF63C5FF.toInt()
        val avgS = (satSum[bestBin] / count[bestBin]).coerceIn(0.45f, 0.85f)
        val avgV = (valSum[bestBin] / count[bestBin]).coerceIn(0.58f, 0.90f)
        val hue = bestBin * 10f + 5f
        return android.graphics.Color.HSVToColor(floatArrayOf(hue, avgS, avgV))
    }
}
