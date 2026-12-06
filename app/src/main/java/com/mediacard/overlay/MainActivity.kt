package com.mediacard.overlay

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF0A84FF))) { SetupScreen() }
        }
    }
}

private fun overlayGranted(ctx: Context) = Settings.canDrawOverlays(ctx)
private fun pipWatchGranted(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val me = ComponentName(ctx, PipWatchService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

private fun listenerGranted(ctx: Context) =
    NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

@Composable
private fun SetupScreen() {
    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(overlayGranted(ctx)) }
    var listener by remember { mutableStateOf(listenerGranted(ctx)) }
    var pipWatch by remember { mutableStateOf(pipWatchGranted(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlay = overlayGranted(ctx)
        listener = listenerGranted(ctx)
        pipWatch = pipWatchGranted(ctx)
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(overlay, listener) {
        if (overlay && listener) OverlayService.start(ctx)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("MediaCard", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(
            "When Chrome starts playing a video, a control bar pops up at the bottom of the screen. It fades out after 1.8 s without a touch; tap anywhere to bring it back. Drag it off the bottom edge to tuck it into a thin glow bar at the bottom-right.",
            color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp,
        )

        StepCard(
            n = 1, title = "Display over other apps", granted = overlay,
            button = "Allow display over other apps",
        ) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
            )
        }

        StepCard(
            n = 2, title = "Notification access (detects playback)", granted = listener,
            button = "Allow notification access",
            hint = "Toggle greyed out? Tap \"App info\" below → ⋮ (top-right) → \"Allow restricted settings\", then come back and try again.",
        ) {
            val cn = ComponentName(ctx, MediaListenerService::class.java)
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString())
            runCatching { ctx.startActivity(detail) }
                .onFailure { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        StepCard(
            n = 3, title = "Accessibility: leave detection & PiP docking (recommended)", granted = pipWatch,
            button = "Open accessibility settings",
            hint = "Tap \"MediaCard · PiP docking\" in the list and turn it on. Used only to hide the bar when you leave Chrome and to dock it under the PiP window.",
        ) {
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        OutlinedButton(
            onClick = {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("App info (allow restricted settings)") }

        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { OverlayService.start(ctx, OverlayService.ACTION_SHOW) },
            enabled = overlay,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text("Show controls now (test)", fontSize = 16.sp) }
        OutlinedButton(
            onClick = { OverlayService.stop(ctx) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Stop overlay service") }

        Text(
            if (overlay && listener) "✅ Ready — play a video in Chrome to try it." else "Grant the first two permissions above to get started.",
            color = if (overlay && listener) Color(0xFF30D158) else Color.White.copy(alpha = 0.5f),
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun StepCard(
    n: Int,
    title: String,
    granted: Boolean,
    button: String,
    hint: String? = null,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF1C1C1E), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$n. $title", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            Text(
                if (granted) "On" else "Off",
                color = if (granted) Color(0xFF30D158) else Color(0xFFFF453A), fontSize = 14.sp,
            )
        }
        if (!granted) {
            Button(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(),
            ) { Text(button) }
            if (hint != null) Text(hint, color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
        }
    }
}
