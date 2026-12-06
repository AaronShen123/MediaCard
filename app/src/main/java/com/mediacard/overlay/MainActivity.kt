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
        Text("媒體卡片", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(
            "Chrome 等任何 App 開始播放時，螢幕下方會立即彈出控制列；1.8 秒沒碰它就自動淡出，輕點螢幕任何地方立刻重新出現。把控制列往下拖出螢幕可收成右下角微光條。",
            color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp,
        )

        StepCard(
            n = 1, title = "顯示在其他應用程式上層", granted = overlay,
            button = "開啟懸浮視窗權限",
        ) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
            )
        }

        StepCard(
            n = 2, title = "通知讀取權（偵測媒體播放）", granted = listener,
            button = "開啟通知讀取權",
            hint = "若開關是灰色無法開啟：點下方「App 資訊」→ 右上角 ⋮ →「允許受限制的設定」，再回來按一次。",
        ) {
            val cn = ComponentName(ctx, MediaListenerService::class.java)
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString())
            runCatching { ctx.startActivity(detail) }
                .onFailure { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        StepCard(
            n = 3, title = "無障礙：子母畫面自動貼合（選用）", granted = pipWatch,
            button = "開啟無障礙設定",
            hint = "在清單中點「媒體卡片 · 子母畫面貼合」並開啟。只用來取得 PiP 小視窗的位置，讓控制列貼在它下方。",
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
        ) { Text("App 資訊（允許受限制的設定）") }

        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { OverlayService.start(ctx, OverlayService.ACTION_SHOW) },
            enabled = overlay,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text("立即顯示卡片（測試）", fontSize = 16.sp) }
        OutlinedButton(
            onClick = { OverlayService.stop(ctx) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("停止懸浮服務") }

        Text(
            if (overlay && listener) "✅ 已就緒：去 Chrome 播放影片試試看。" else "完成上面兩個權限後即可使用。",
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
                if (granted) "已開啟" else "未開啟",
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
