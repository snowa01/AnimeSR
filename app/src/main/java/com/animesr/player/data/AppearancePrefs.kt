package com.animesr.player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val id: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色")
}

data class AppearanceConfig(
    val themeMode: ThemeMode = ThemeMode.SYSTEM
)

object AppearanceStore {
    private const val PREF_NAME = "animesr_appearance_v1"

    private val _config = MutableStateFlow(AppearanceConfig())
    val config: StateFlow<AppearanceConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): AppearanceConfig {
        if (loaded) return _config.value
        synchronized(this) {
            if (loaded) return _config.value
            val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val theme = ThemeMode.entries.firstOrNull { it.id == sp.getString("themeMode", null) }
                ?: ThemeMode.SYSTEM
            val cfg = AppearanceConfig(themeMode = theme)
            _config.value = cfg
            loaded = true
            return cfg
        }
    }

    fun update(context: Context, transform: (AppearanceConfig) -> AppearanceConfig) {
        ensureLoaded(context)
        val next = transform(_config.value)
        _config.value = next
        persist(context.applicationContext, next)
    }

    fun resetThemeDefaults(context: Context) {
        resetDefaults(context)
    }

    fun resetDefaults(context: Context) {
        val next = AppearanceConfig(themeMode = ThemeMode.SYSTEM)
        _config.value = next
        persist(context.applicationContext, next)
    }

    private fun persist(context: Context, cfg: AppearanceConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("themeMode", cfg.themeMode.id)
            .apply()
    }
}
