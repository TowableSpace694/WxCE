package com.hack.wxce.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.BuildConfig
import com.hack.wxce.cloud.CloudAnnouncement
import com.hack.wxce.cloud.WxceCloudRepo
import com.hack.wxce.data.formatByteSize
import com.hack.wxce.data.formatMsgTime
import java.io.File

@Composable
fun AnnouncementsScreen() {
    val ctx = LocalContext.current
    val ui by WxceCloudRepo.announcements.collectAsState()

    LaunchedEffect(Unit) {
        WxceCloudRepo.refreshAnnouncements(ctx, markRead = true)
    }

    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = { WxceCloudRepo.refreshAnnouncements(ctx, markRead = true) },
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
                enabled = !ui.loading,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新公告")
            }
        },
    ) { spec ->
        wearHeader("header", spec, "公告中心")

        if (ui.loading && ui.items.isEmpty()) {
            item(key = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearUnitTransform(this, spec),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            item(key = "loading_note") {
                WearBodyNote(spec, "正在拉取最新公告…")
            }
            return@WearListScreen
        }

        if (!ui.error.isNullOrBlank()) {
            item(key = "err_card") {
                Card(
                    onClick = { WxceCloudRepo.refreshAnnouncements(ctx, markRead = true) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "加载失败",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ui.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (ui.items.isEmpty() && ui.error.isNullOrBlank()) {
            item(key = "empty") {
                WearBodyNote(spec, "暂无公告")
            }
        } else {
            items(items = ui.items, key = { "ann_${it.id}" }) { ann ->
                AnnouncementCardItem(ann = ann, spec = spec)
            }
        }
    }
}

@Composable
private fun androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope.AnnouncementCardItem(
    ann: CloudAnnouncement,
    spec: androidx.wear.compose.material3.lazy.TransformationSpec,
) {
    val accentColor = when (ann.level) {
        "warning" -> MaterialTheme.colorScheme.error
        "important" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val levelIcon = when {
        ann.level == "warning" -> Icons.Rounded.WarningAmber
        ann.pinned -> Icons.Rounded.PushPin
        ann.level == "important" -> Icons.Rounded.Campaign
        else -> Icons.Rounded.Info
    }
    val tagLabel = buildString {
        if (ann.pinned) append("置顶")
        if (ann.level == "warning") {
            if (isNotEmpty()) append(" · ")
            append("提醒")
        } else if (ann.level == "important") {
            if (isNotEmpty()) append(" · ")
            append("重要")
        }
        val ts = formatMsgTime(ann.createdAtSec)
        if (ts.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append(ts)
        }
    }

    Card(
        onClick = {},
        modifier = Modifier
            .fillMaxWidth()
            .wearTransformedHeight(this, spec),
        transformation = wearSurfaceTransformation(spec),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = levelIcon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = tagLabel.ifBlank { "公告" },
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = ann.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (ann.content.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = ann.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun UpdateScreen() {
    val ctx = LocalContext.current
    val ui by WxceCloudRepo.update.collectAsState()

    LaunchedEffect(Unit) {
        if (ui.latest == null && !ui.downloading) {
            WxceCloudRepo.checkUpdate(ctx)
        }
    }

    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = { WxceCloudRepo.checkUpdate(ctx) },
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
                enabled = !ui.checking && !ui.downloading,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "重新检查更新")
            }
        },
    ) { spec ->
        wearHeader("header", spec, "检查更新")

        item(key = "cur_ver") {
            WearInfoRow(
                spec = spec,
                label = "当前版本",
                value = "WXCE v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            )
        }

        if (ui.checking) {
            item(key = "checking") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearUnitTransform(this, spec),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            item(key = "checking_text") {
                WearBodyNote(spec, "正在检查服务器最新版本…")
            }
            return@WearListScreen
        }

        if (!ui.error.isNullOrBlank()) {
            item(key = "err") {
                Card(
                    onClick = { WxceCloudRepo.checkUpdate(ctx) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "检查或下载失败",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ui.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        val rel = ui.latest
        if (rel != null) {
            item(key = "release_card") {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (ui.hasUpdate) Icons.Rounded.SystemUpdate else Icons.Rounded.CheckCircleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (ui.hasUpdate) "发现新版本 v${rel.versionName}" else "已是最新版本",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (rel.fileSize > 0L) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "大小 ${formatByteSize(rel.fileSize)} · Build ${rel.versionCode}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (rel.changelog.isNotBlank()) {
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = rel.changelog,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (ui.downloading) {
                item(key = "dl_progress") {
                    Card(
                        onClick = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .wearTransformedHeight(this, spec),
                        transformation = wearSurfaceTransformation(spec),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                progress = { ui.downloadProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = ui.statusText.ifBlank { "下载中…" },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        if (ui.totalBytes > 0L) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "${formatByteSize(ui.downloadedBytes)} / ${formatByteSize(ui.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                val apkPath = ui.downloadedApkPath
                if (!apkPath.isNullOrBlank() && File(apkPath).exists()) {
                    item(key = "install_now") {
                        val appCtx = ctx.applicationContext
                        WearRowButton(
                            spec = spec,
                            label = "立即安装 v${rel.versionName}",
                            icon = Icons.Rounded.InstallMobile,
                            colors = ButtonDefaults.buttonColors(),
                            onClick = {
                                WxceCloudRepo.installApkFile(appCtx, File(apkPath)) { msg ->
                                    Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                } else if (ui.hasUpdate && rel.downloadUrl.isNotBlank()) {
                    item(key = "download_btn") {
                        val appCtx = ctx.applicationContext
                        WearRowButton(
                            spec = spec,
                            label = "下载并更新",
                            secondary = if (rel.fileSize > 0L) formatByteSize(rel.fileSize) else null,
                            icon = Icons.Rounded.Download,
                            colors = ButtonDefaults.buttonColors(),
                            onClick = {
                                WxceCloudRepo.downloadAndInstall(appCtx) { msg ->
                                    Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                }
            }
        } else if (ui.error.isNullOrBlank()) {
            item(key = "no_release") {
                WearBodyNote(spec, ui.statusText.ifBlank { "已是最新版本" })
            }
        }
    }
}
