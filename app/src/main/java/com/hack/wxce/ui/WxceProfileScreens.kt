package com.hack.wxce.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.BuildConfig
import com.hack.wxce.data.NetworkStatus
import com.hack.wxce.data.UiSettings
import com.hack.wxce.data.WxProfileOps
import com.hack.wxce.data.WxRepo
import com.hack.wxce.data.formatByteSize
import com.hack.wxce.data.formatMsgTime
import com.hack.wxce.keepalive.KeepAliveManager
import com.hack.wxce.keepalive.WxceKeepAliveService
import com.hack.wxce.media.MediaBitmapLoader
import com.hack.wxce.spoof.IlinkStore
import com.hack.wxce.spoof.WatchProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@Composable
fun AccountDetailScreen(
    nickname: String,
    username: String,
    networkStatus: NetworkStatus,
    loggingOut: Boolean = false,
    onLogout: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val displayName = nickname.ifBlank { username.ifBlank { "未登录" } }
    var uploading by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null || uploading) return@rememberLauncherForActivityResult
        uploading = true
        Toast.makeText(ctx, "正在上传头像…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val tmpPath = withContext(Dispatchers.IO) { copyUriToCacheFile(ctx, uri) }
            if (tmpPath == null) {
                uploading = false
                Toast.makeText(ctx, "读取图片失败", Toast.LENGTH_SHORT).show()
            } else {
                WxProfileOps.updateSelfAvatar(tmpPath) { _, msg ->
                    runCatching { File(tmpPath).delete() }
                    uploading = false
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    WearListScreen { spec ->
        wearHeader("header", spec, "我的账号")

        item(key = "avatar") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .wearUnitTransform(this, spec),
                contentAlignment = Alignment.Center,
            ) {
                WearAvatar(
                    username = username,
                    placeholderText = displayName,
                    size = 56.dp,
                )
            }
        }

        item(key = "nick") { WearInfoRow(spec, "昵称", displayName) }
        if (username.isNotBlank()) {
            item(key = "wxid") { WearInfoRow(spec, "微信号", username) }
        }
        item(key = "net") { WearInfoRow(spec, "连接状态", networkStatus.label) }

        item(key = "change_avatar") {
            WearRowButton(
                spec = spec,
                label = if (uploading) "头像上传中…" else "更换头像",
                icon = Icons.Rounded.PhotoCamera,
                enabled = !uploading,
                onClick = {
                    runCatching { picker.launch("image/*") }.onFailure {
                        Toast.makeText(ctx, "当前设备不支持选择相册图片", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }

        item(key = "logout") {
            WearRowButton(
                spec = spec,
                label = if (loggingOut) "正在退出…" else "退出登录",
                icon = Icons.AutoMirrored.Rounded.Logout,
                enabled = !loggingOut,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    iconColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                onClick = { confirmLogout = true },
            )
        }
    }

    RotaryDialogGuard(confirmLogout)
    AlertDialog(
        visible = confirmLogout,
        onDismissRequest = { confirmLogout = false },
        icon = { Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null) },
        title = { Text("退出登录？") },
        text = { Text("退出后需要用手机微信重新扫码绑定") },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmLogout = false
                    onLogout()
                },
            )
        },
        dismissButton = {
            AlertDialogDefaults.DismissButton(onClick = { confirmLogout = false })
        },
    )
}

@Composable
fun MyQrCodeScreen() {
    val qrState by WxProfileOps.myQrState.collectAsState()
    var refreshSeq by remember { mutableIntStateOf(0) }
    var qrImage by remember(qrState.path, refreshSeq) {
        mutableStateOf<ImageBitmap?>(MediaBitmapLoader.getCached(qrState.path, 512, 512))
    }
    val latestPath by rememberUpdatedState(qrState.path)
    val latestSeq by rememberUpdatedState(refreshSeq)

    LaunchedEffect(Unit) {
        if (qrState.path.isBlank() && !qrState.loading) {
            WxProfileOps.requestMyQrCode()
        }
    }

    LaunchedEffect(qrState.path, qrState.loading, refreshSeq) {
        if (!qrState.loading && qrState.path.isNotBlank() && qrImage == null) {
            val reqPath = qrState.path
            val reqSeq = refreshSeq
            MediaBitmapLoader.load(reqPath, 512, 512) { loaded ->
                if (latestPath == reqPath && latestSeq == reqSeq) {
                    qrImage = loaded
                }
            }
        }
    }

    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = {
                    if (qrState.path.isNotBlank()) {
                        MediaBitmapLoader.evictPath(qrState.path)
                    }
                    qrImage = null
                    refreshSeq++
                    WxProfileOps.requestMyQrCode()
                },
                enabled = !qrState.loading,
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新二维码")
            }
        },
    ) { spec ->
        wearHeader("header", spec, "我的二维码")
        item(key = "hint") { WearBodyNote(spec, "用手机微信扫一扫，加我为好友") }
        item(key = "qr") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .wearUnitTransform(this, spec),
                contentAlignment = Alignment.Center,
            ) {
                val img = qrImage
                when {
                    img != null -> {
                        Box(
                            Modifier
                                .size(136.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(Color.White)
                                .padding(6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = img,
                                contentDescription = "我的微信二维码",
                                modifier = Modifier.size(124.dp),
                                filterQuality = FilterQuality.None,
                            )
                        }
                    }
                    qrState.loading -> {
                        Box(
                            Modifier
                                .size(96.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    else -> {
                        WearBodyNote(spec, qrState.error ?: "点击下方按钮获取二维码")
                    }
                }
            }
        }
    }
}

private fun copyUriToCacheFile(context: Context, uri: Uri): String? = runCatching {
    val outFile = File(context.cacheDir, "avatar_upload_${System.currentTimeMillis()}.jpg")
    context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(outFile).use { output -> input.copyTo(output) }
    } ?: return null
    outFile.absolutePath.takeIf { outFile.exists() && outFile.length() > 0L }
}.getOrNull()

@Composable
fun RealSettingsScreen(
    nickname: String,
    username: String,
    networkStatus: NetworkStatus,
    settings: UiSettings,
    ilinkCredential: IlinkStore.Credential?,
    ilinkSource: IlinkStore.Source,
    onOpenAccount: () -> Unit,
    onOpenNotify: () -> Unit,
    onOpenKeepAlive: () -> Unit,
    onToggleSquareScreen: (Boolean) -> Unit,
    onOpenStorage: () -> Unit,
    onOpenIlink: () -> Unit,
    onOpenDebug: () -> Unit,
    onOpenAnnouncements: () -> Unit,
    onOpenUpdate: () -> Unit,
    onOpenAbout: () -> Unit,
    hasUnreadAnnouncement: Boolean = false,
    hasUpdateAvailable: Boolean = false,
    loggingOut: Boolean = false,
    onLogout: () -> Unit,
) {
    val displayName = nickname.ifBlank { username.ifBlank { "未登录" } }
    val keepAliveRunning by WxceKeepAliveService.running.collectAsState()
    var confirmLogout by remember { mutableStateOf(false) }

    WearListScreen { spec ->
        wearHeader("header", spec, "设置")

        item(key = "account") {
            WearRowButton(
                spec = spec,
                label = displayName,
                secondary = networkStatus.label,
                iconContent = {
                    WearAvatar(
                        username = username,
                        placeholderText = displayName,
                        size = ButtonDefaults.LargeIconSize,
                    )
                },
                onClick = onOpenAccount,
            )
        }

        item(key = "notify") {
            val notifySub = when {
                settings.doNotDisturb -> "免打扰中"
                !settings.notifyEnabled -> "已关闭"
                else -> "已开启"
            }
            WearRowButton(
                spec = spec,
                label = "消息与通知",
                secondary = notifySub,
                icon = Icons.Rounded.Notifications,
                onClick = onOpenNotify,
            )
        }

        item(key = "keepalive") {
            WearRowButton(
                spec = spec,
                label = "后台保活",
                secondary = if (keepAliveRunning) "前台常驻运行中" else if (settings.keepAliveEnabled) "已启用" else "未开启",
                icon = Icons.Rounded.BatteryChargingFull,
                onClick = onOpenKeepAlive,
            )
        }

        item(key = "square_screen") {
            WearRowSwitch(
                spec = spec,
                label = "方屏模式",
                secondary = if (settings.squareScreenMode) "无鱼眼缩放特效" else "圆表鱼眼缩放",
                checked = settings.squareScreenMode,
                onCheckedChange = onToggleSquareScreen,
            )
        }

        item(key = "storage") {
            WearRowButton(
                spec = spec,
                label = "数据与存储",
                icon = Icons.Rounded.Storage,
                onClick = onOpenStorage,
            )
        }

        item(key = "ilink") {
            val ilinkSummary = buildString {
                append(ilinkSource.label)
                ilinkCredential?.let { append(" · ${it.productId}") }
            }
            WearRowButton(
                spec = spec,
                label = "iLink 证书",
                secondary = ilinkSummary,
                icon = Icons.Rounded.Key,
                onClick = onOpenIlink,
            )
        }

        item(key = "debug") {
            WearRowButton(
                spec = spec,
                label = "环境自检",
                icon = Icons.Rounded.BugReport,
                onClick = onOpenDebug,
            )
        }

        item(key = "announcements") {
            WearRowButton(
                spec = spec,
                label = "公告中心",
                secondary = if (hasUnreadAnnouncement) "有未读公告" else null,
                icon = Icons.Rounded.Campaign,
                onClick = onOpenAnnouncements,
            )
        }

        item(key = "update") {
            WearRowButton(
                spec = spec,
                label = "检查更新",
                secondary = if (hasUpdateAvailable) "发现新版本" else "当前 v${BuildConfig.VERSION_NAME}",
                icon = Icons.Rounded.SystemUpdate,
                onClick = onOpenUpdate,
            )
        }

        item(key = "about") {
            WearRowButton(
                spec = spec,
                label = "关于 WXCE",
                secondary = "v${BuildConfig.VERSION_NAME}",
                icon = Icons.Rounded.Info,
                onClick = onOpenAbout,
            )
        }

        item(key = "logout") {
            WearRowButton(
                spec = spec,
                label = if (loggingOut) "正在退出…" else "退出登录",
                icon = Icons.AutoMirrored.Rounded.Logout,
                enabled = !loggingOut,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    iconColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                onClick = { confirmLogout = true },
            )
        }
    }

    RotaryDialogGuard(confirmLogout)
    AlertDialog(
        visible = confirmLogout,
        onDismissRequest = { confirmLogout = false },
        icon = { Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null) },
        title = { Text("退出登录？") },
        text = { Text("退出后需要重新扫码登录") },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmLogout = false
                    onLogout()
                },
            )
        },
        dismissButton = {
            AlertDialogDefaults.DismissButton(onClick = { confirmLogout = false })
        },
    )
}

@Composable
fun NotificationSettingsScreen(
    settings: UiSettings,
    onToggleNotify: (Boolean) -> Unit,
    onToggleSound: (Boolean) -> Unit,
    onToggleVibrate: (Boolean) -> Unit,
    onToggleDnd: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPerm by remember(ctx) { mutableStateOf(KeepAliveManager.hasNotificationPermission(ctx)) }

    DisposableEffect(lifecycleOwner, ctx) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPerm = KeepAliveManager.hasNotificationPermission(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    WearListScreen { spec ->
        wearHeader("header", spec, "消息与通知")

        item(key = "notify") {
            WearRowSwitch(
                spec = spec,
                label = "新消息通知",
                secondary = "后台收到消息弹出提醒",
                checked = settings.notifyEnabled,
                onCheckedChange = onToggleNotify,
            )
        }

        item(key = "sound") {
            WearRowSwitch(
                spec = spec,
                label = "提示音",
                checked = settings.notifySound,
                onCheckedChange = onToggleSound,
            )
        }

        item(key = "vibrate") {
            WearRowSwitch(
                spec = spec,
                label = "新消息震动",
                checked = settings.vibrateOnNewMsg,
                onCheckedChange = onToggleVibrate,
            )
        }

        item(key = "dnd") {
            WearRowSwitch(
                spec = spec,
                label = "免打扰",
                secondary = "关闭所有声音与震动通知",
                checked = settings.doNotDisturb,
                onCheckedChange = onToggleDnd,
            )
        }

        item(key = "sys_perm") {
            WearRowButton(
                spec = spec,
                label = "系统通知权限",
                secondary = if (hasPerm) "已授权" else "未授权，点击前往开启",
                icon = Icons.Rounded.Notifications,
                onClick = { KeepAliveManager.openNotificationSettings(ctx) },
            )
        }
    }
}

@Composable
fun KeepAliveSettingsScreen(
    settings: UiSettings,
    networkStatus: NetworkStatus,
    onToggleKeepAlive: (Boolean) -> Unit,
    onSyncReconnect: () -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val serviceRunning by WxceKeepAliveService.running.collectAsState()
    val lastHbMs by WxceKeepAliveService.lastHeartbeatMs.collectAsState()
    var batteryIgnored by remember { mutableStateOf(KeepAliveManager.isIgnoringBatteryOptimizations(ctx)) }
    var notifGranted by remember { mutableStateOf(KeepAliveManager.hasNotificationPermission(ctx)) }

    DisposableEffect(lifecycleOwner, ctx) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryIgnored = KeepAliveManager.isIgnoringBatteryOptimizations(ctx)
                notifGranted = KeepAliveManager.hasNotificationPermission(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    WearListScreen { spec ->
        wearHeader("header", spec, "后台保活")

        item(key = "fgs_switch") {
            WearRowSwitch(
                spec = spec,
                label = "前台常驻保活",
                secondary = if (serviceRunning) "运行中 · 每4分钟心跳守护" else "防止系统杀后台断连",
                checked = settings.keepAliveEnabled,
                onCheckedChange = onToggleKeepAlive,
            )
        }

        item(key = "battery_opt") {
            WearRowButton(
                spec = spec,
                label = "电池优化白名单",
                secondary = if (batteryIgnored) "已加入白名单" else "未加入，点击申请忽略优化",
                icon = Icons.Rounded.BatteryChargingFull,
                colors = if (!batteryIgnored) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                onClick = {
                    KeepAliveManager.requestIgnoreBatteryOptimizations(ctx)
                    batteryIgnored = KeepAliveManager.isIgnoringBatteryOptimizations(ctx)
                },
            )
        }

        item(key = "notif_perm") {
            WearRowButton(
                spec = spec,
                label = "通知栏权限",
                secondary = if (notifGranted) "已允许后台推送通知" else "未授权，点击开启",
                icon = Icons.Rounded.Notifications,
                onClick = { KeepAliveManager.openNotificationSettings(ctx) },
            )
        }

        item(key = "reconnect") {
            WearRowButton(
                spec = spec,
                label = "立即重连并同步",
                secondary = networkStatus.label,
                icon = Icons.Rounded.Sync,
                onClick = {
                    onSyncReconnect()
                    Toast.makeText(ctx, "已触发心跳重连与同步", Toast.LENGTH_SHORT).show()
                },
            )
        }

        item(key = "hb_info") {
            val hbText = if (lastHbMs > 0L) formatMsgTime(lastHbMs) else "等待下次心跳"
            WearInfoRow(spec, "最近保活心跳", hbText)
        }
    }
}

@Composable
fun StorageSettingsScreen(
    onSyncAll: () -> Unit,
) {
    val ctx = LocalContext.current
    val stats by WxProfileOps.storageStats.collectAsState()
    var cleaning by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { WxProfileOps.scanStorageStats(ctx) }
    }

    WearListScreen { spec ->
        wearHeader("header", spec, "数据与存储")

        item(key = "total") {
            WearInfoRow(spec, "总占用空间", formatByteSize(stats.totalBytes))
        }
        item(key = "kernel") {
            WearInfoRow(spec, "内核与消息数据", formatByteSize(stats.kernelBytes))
        }
        item(key = "avatar") {
            WearInfoRow(spec, "头像缓存", formatByteSize(stats.avatarBytes))
        }
        item(key = "emoji") {
            WearInfoRow(spec, "自定义表情", formatByteSize(stats.emojiBytes))
        }
        item(key = "logs") {
            WearInfoRow(spec, "日志与临时缓存", formatByteSize(stats.logBytes))
        }

        item(key = "sync_all") {
            WearRowButton(
                spec = spec,
                label = "全量同步消息与联系人",
                icon = Icons.Rounded.Sync,
                onClick = {
                    onSyncAll()
                    Toast.makeText(ctx, "已触发全量同步", Toast.LENGTH_SHORT).show()
                },
            )
        }

        item(key = "clean") {
            WearRowButton(
                spec = spec,
                label = if (cleaning) "正在清理…" else "清理临时缓存",
                secondary = "清理头像缓存、日志与内存缓存",
                icon = Icons.Rounded.DeleteOutline,
                enabled = !cleaning,
                onClick = {
                    cleaning = true
                    WxProfileOps.cleanAllCache(ctx) { msg ->
                        cleaning = false
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

@Composable
fun AboutScreen(networkStatus: NetworkStatus) {
    val d = WatchProfile.device
    WearListScreen { spec ->
        wearHeader("header", spec, "关于 WXCE")
        item(key = "ver") {
            WearInfoRow(spec, "客户端版本", "WXCE v${BuildConfig.VERSION_NAME} (Alita ${WatchProfile.VERSION_NAME})")
        }
        item(key = "dev") { WearInfoRow(spec, "伪装设备档案", "${d.brand} ${d.model} (API ${d.sdkInt})") }
        item(key = "net") { WearInfoRow(spec, "长连接状态", networkStatus.label) }
        item(key = "note") { WearBodyNote(spec, "全部界面基于 Wear Material 3 与 Wear Compose 原生控件构建") }
    }
}
