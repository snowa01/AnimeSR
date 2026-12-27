package com.animesr.player.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.animesr.player.BuildConfig
import com.animesr.player.PlayerActivity
import com.animesr.player.R

/**
 * Integrates system MediaSessionCompat (Bluetooth/headset controls, lock screen controls)
 * and a clean MediaStyle notification for background audio playback.
 */
class PlaybackMediaSession(
    private val context: Context,
    private val onPlayPause: () -> Unit,
    private val onSeekRelative: (Double) -> Unit,
    private val onSeekToMs: (Long) -> Unit,
    private val onStopRequested: () -> Unit
) {
    companion object {
        private const val CHANNEL_ID = "animesr_playback_channel"
        private const val NOTIF_ID = 9301
        private val ACTION_PLAY_PAUSE = "${BuildConfig.APPLICATION_ID}.ACTION_MEDIA_PLAY_PAUSE"
        private val ACTION_REW10 = "${BuildConfig.APPLICATION_ID}.ACTION_MEDIA_REW10"
        private val ACTION_FWD10 = "${BuildConfig.APPLICATION_ID}.ACTION_MEDIA_FWD10"
    }

    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val session: MediaSessionCompat
    private var notificationVisible = false
    private var lastTitle = "AnimeSR+"
    private var lastPaused = false
    private var lastPosMs = 0L
    private var lastDurMs = 0L

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY_PAUSE -> onPlayPause()
                ACTION_REW10 -> onSeekRelative(-10.0)
                ACTION_FWD10 -> onSeekRelative(10.0)
            }
        }
    }

    init {
        ensureChannel()
        session = MediaSessionCompat(context, "AnimeSRSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { onPlayPause() }
                override fun onPause() { onPlayPause() }
                override fun onFastForward() { onSeekRelative(10.0) }
                override fun onRewind() { onSeekRelative(-10.0) }
                override fun onSeekTo(pos: Long) { onSeekToMs(pos) }
                override fun onStop() { onStopRequested() }
            })
            isActive = true
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_PLAY_PAUSE)
            addAction(ACTION_REW10)
            addAction(ACTION_FWD10)
        }
        ContextCompat.registerReceiver(context, actionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun updateState(title: String, paused: Boolean, positionMs: Long, durationMs: Long, speed: Float) {
        lastTitle = title.ifBlank { "AnimeSR" }
        lastPaused = paused
        lastPosMs = positionMs.coerceAtLeast(0L)
        lastDurMs = durationMs.coerceAtLeast(0L)

        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, lastTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "AnimeSR")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, lastDurMs)
                .build()
        )
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP
        val state = if (paused) PlaybackStateCompat.STATE_PAUSED else PlaybackStateCompat.STATE_PLAYING
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, lastPosMs, if (paused) 0f else speed)
                .build()
        )
        if (notificationVisible) {
            postNotification()
        }
    }

    fun setNotificationVisible(visible: Boolean) {
        notificationVisible = visible
        if (visible) {
            postNotification()
        } else {
            nm.cancel(NOTIF_ID)
        }
    }

    private fun postNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val openIntent = Intent(context, PlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        val contentPi = PendingIntent.getActivity(
            context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val rewPi = broadcastPi(1, ACTION_REW10)
        val ppPi = broadcastPi(2, ACTION_PLAY_PAUSE)
        val fwdPi = broadcastPi(3, ACTION_FWD10)

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_media_play)
            .setContentTitle(lastTitle)
            .setContentText(if (lastPaused) "已暂停" else "后台播放中")
            .setContentIntent(contentPi)
            .setOngoing(!lastPaused)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_media_rew10, "-10s", rewPi)
            .addAction(
                if (lastPaused) R.drawable.ic_media_play else R.drawable.ic_media_pause,
                if (lastPaused) "播放" else "暂停",
                ppPi
            )
            .addAction(R.drawable.ic_media_fwd10, "+10s", fwdPi)
            .setStyle(
                MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
        runCatching { nm.notify(NOTIF_ID, notif) }
    }

    private fun broadcastPi(reqCode: Int, action: String): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "后台播放控制", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun release() {
        notificationVisible = false
        nm.cancel(NOTIF_ID)
        runCatching { context.unregisterReceiver(actionReceiver) }
        session.isActive = false
        session.release()
    }
}
