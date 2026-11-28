package com.xring.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.xring.player.data.AppearanceStore
import com.xring.player.data.MediaRepository
import com.xring.player.data.ResumeStore
import com.xring.player.data.ThemeMode
import com.xring.player.ui.library.LibraryScreen
import com.xring.player.ui.theme.XRingCinemaTheme
import kotlinx.coroutines.launch

/**
 * Clean MainActivity host for the Media Library & Appearance Settings.
 * Dynamically syncs Edge-to-Edge status/navigation bar icon contrast with Day/Night mode.
 */
class MainActivity : ComponentActivity() {

    private var refreshTrigger = mutableIntStateOf(0)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTrigger.intValue++
    }

    private val videoFilePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val (resolvedPath, title) = MediaRepository.resolvePickedVideo(this, uri)
            val resumeMs = ResumeStore(this).get(resolvedPath)?.positionMs ?: 0L
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_PATH, resolvedPath)
                putExtra(PlayerActivity.EXTRA_TITLE, title)
                putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
            })
        }
    }

    private val wallpaperPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                val ok = AppearanceStore.importWallpaper(this@MainActivity, uri)
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "已应用自定义背景并提取壁纸主题色" else "无法读取该图片，请重试",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppearanceStore.ensureLoaded(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )

        requestMediaPermissionIfNeeded()

        setContent {
            val appearance by AppearanceStore.config.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (appearance.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            SideEffect {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            XRingCinemaTheme {
                LibraryScreen(
                    refreshKey = refreshTrigger.intValue,
                    onRefresh = { refreshTrigger.intValue++ },
                    onRequestAllFiles = { openAllFilesPermission() },
                    onPickWallpaper = {
                        runCatching {
                            wallpaperPicker.launch(arrayOf("image/*"))
                        }.onFailure {
                            Toast.makeText(this, "无法打开系统相册选择器", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenSystemFile = {
                        runCatching {
                            videoFilePicker.launch(arrayOf("*/*"))
                        }.onFailure {
                            Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onPlayVideo = { item, resumeMs ->
                        startActivity(Intent(this, PlayerActivity::class.java).apply {
                            putExtra(PlayerActivity.EXTRA_PATH, item.path.ifBlank { item.uri.toString() })
                            putExtra(PlayerActivity.EXTRA_TITLE, item.name)
                            putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
                        })
                    },
                    onPlayUrl = { entry, resumeMs ->
                        startActivity(Intent(this, PlayerActivity::class.java).apply {
                            putExtra(PlayerActivity.EXTRA_PATH, entry.url)
                            putExtra(PlayerActivity.EXTRA_TITLE, entry.title)
                            putExtra(PlayerActivity.EXTRA_AUDIO_URL, entry.audioUrl)
                            putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
                            putExtra(PlayerActivity.EXTRA_REFERER, entry.referer)
                            putExtra(PlayerActivity.EXTRA_USER_AGENT, entry.userAgent)
                            putExtra(PlayerActivity.EXTRA_COOKIE, entry.cookie)
                        })
                    }
                )
            }
        }

        // Forward external VIEW/SEND intent WITHOUT finishing MainActivity,
        // so tapping Back in PlayerActivity lands smoothly on Library Home!
        forwardExternalIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        forwardExternalIntent(intent)
        refreshTrigger.intValue++
    }

    override fun onResume() {
        super.onResume()
        refreshTrigger.intValue++
    }

    private fun forwardExternalIntent(intent: Intent?) {
        if (intent == null) return
        val target = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.toString()
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        // Clear action so returning to MainActivity doesn't re-trigger playback
        intent.action = Intent.ACTION_MAIN
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_PATH, target)
            putExtra(PlayerActivity.EXTRA_TITLE, target.substringAfterLast('/'))
        })
    }

    private fun requestMediaPermissionIfNeeded() {
        val perm = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
            permLauncher.launch(arrayOf(perm))
        }
    }

    private fun openAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                })
            }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
}
