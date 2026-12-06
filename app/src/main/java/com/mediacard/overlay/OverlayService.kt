package com.mediacard.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service that owns the floating card and reacts to [MediaHub] events immediately. */
class OverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: OverlayController? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        val o = OverlayController(this)
        overlay = o
        scope.launch {
            MediaHub.events.collect { e ->
                when (e) {
                    is HubEvent.AutoExpand -> o.expand()
                    HubEvent.SessionsGone, HubEvent.LeftPlayer -> o.hideAll()
                }
            }
        }
        scope.launch { MediaHub.pipBounds.collect { o.setPip(it) } }
        if (MediaHub.snapshot.value?.isPlaying == true) o.expand()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOW) overlay?.expand()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onDestroy() {
        scope.cancel()
        overlay?.destroy()
        overlay = null
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Floating media controls", NotificationManager.IMPORTANCE_MIN)
        )
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("MediaCard is standing by")
            .setContentText("Controls pop up at the bottom of the screen when Chrome plays a video")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
    }

    companion object {
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 1
        const val ACTION_SHOW = "com.mediacard.overlay.SHOW"

        fun start(ctx: Context, action: String? = null) {
            if (!Settings.canDrawOverlays(ctx)) return
            try {
                ContextCompat.startForegroundService(
                    ctx, Intent(ctx, OverlayService::class.java).setAction(action),
                )
            } catch (e: Exception) {
                Log.w("OverlayService", "start failed", e)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, OverlayService::class.java))
        }
    }
}
