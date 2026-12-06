package com.hack.wxce.cloud

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import com.hack.wxce.BuildConfig
import com.hack.wxce.spoof.BuildSpoofer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class AnnouncementsUiState(
    val loading: Boolean = false,
    val items: List<CloudAnnouncement> = emptyList(),
    val error: String? = null,
    val lastUpdatedMs: Long = 0L,
)

@Immutable
data class UpdateUiState(
    val checking: Boolean = false,
    val hasUpdate: Boolean = false,
    val latest: CloudRelease? = null,
    val error: String? = null,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val statusText: String = "",
)

object WxceCloudRepo {

    private const val TAG = "WxceCloudRepo"
    private const val PREFS_NAME = "wxce_cloud_prefs"
    private const val KEY_DEVICE_HASH = "device_hash"
    private const val KEY_LAST_READ_ANN = "last_read_ann_id"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "wxce-cloud").apply { isDaemon = true }
    }
    private val launchReported = AtomicBoolean(false)

    private val _announcements = MutableStateFlow(AnnouncementsUiState())
    val announcements: StateFlow<AnnouncementsUiState> = _announcements.asStateFlow()

    private val _update = MutableStateFlow(UpdateUiState())
    val update: StateFlow<UpdateUiState> = _update.asStateFlow()

    private val _hasUnreadAnnouncement = MutableStateFlow(false)
    val hasUnreadAnnouncement: StateFlow<Boolean> = _hasUnreadAnnouncement.asStateFlow()

    private val _hasUpdateBadge = MutableStateFlow(false)
    val hasUpdateBadge: StateFlow<Boolean> = _hasUpdateBadge.asStateFlow()

    @Volatile
    private var latestServerAnnId: Long = 0L

    fun reportLaunchOnce(context: Context) {
        if (!launchReported.compareAndSet(false, true)) return
        val app = context.applicationContext
        executor.execute {
            try {
                val deviceHash = stableAnonymousDeviceId(app)
                val isWatch = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
                val res = WxceCloudApi.reportLaunch(
                    deviceId = deviceHash,
                    appVersion = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    brand = BuildSpoofer.realBrand,
                    model = BuildSpoofer.realModel,
                    androidSdk = Build.VERSION.SDK_INT,
                    isWatch = isWatch,
                )
                Log.i(TAG, "launch reported ok=${res.ok} hasUpdate=${res.hasUpdate} annId=${res.latestAnnouncementId}")
                if (res.latestRelease != null) {
                    val isNewer = res.hasUpdate || res.latestRelease.versionCode > BuildConfig.VERSION_CODE
                    _hasUpdateBadge.value = isNewer
                    val cur = _update.value
                    if (!cur.downloading) {
                        val validApk = resolveValidDownloadedPath(cur.downloadedApkPath, app, res.latestRelease)
                        _update.value = cur.copy(
                            hasUpdate = isNewer,
                            latest = res.latestRelease,
                            downloadedApkPath = validApk,
                        )
                    }
                }
                if (res.latestAnnouncementId > 0L) {
                    latestServerAnnId = res.latestAnnouncementId
                    val lastRead = getLastReadAnnId(app)
                    _hasUnreadAnnouncement.value = res.latestAnnouncementId > lastRead
                }
            } catch (t: Throwable) {
                Log.w(TAG, "reportLaunch failed: ${t.message}")
            }
        }
    }

    fun refreshAnnouncements(context: Context, markRead: Boolean = false) {
        val app = context.applicationContext
        if (_announcements.value.loading) return
        _announcements.value = _announcements.value.copy(loading = true, error = null)
        executor.execute {
            try {
                val list = WxceCloudApi.fetchAnnouncements(limit = 30)
                val maxId = list.maxOfOrNull { it.id } ?: 0L
                if (maxId > latestServerAnnId) latestServerAnnId = maxId
                _announcements.value = AnnouncementsUiState(
                    loading = false,
                    items = list,
                    error = null,
                    lastUpdatedMs = System.currentTimeMillis(),
                )
                if (markRead && maxId > 0L) {
                    markAnnouncementsRead(app, maxId)
                } else if (maxId > 0L) {
                    _hasUnreadAnnouncement.value = maxId > getLastReadAnnId(app)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "refreshAnnouncements failed: ${t.message}")
                _announcements.value = _announcements.value.copy(
                    loading = false,
                    error = t.message ?: "加载公告失败，请检查网络",
                )
            }
        }
    }

    fun markAnnouncementsRead(context: Context, explicitMaxId: Long = 0L) {
        val app = context.applicationContext
        val maxId = maxOf(
            explicitMaxId,
            latestServerAnnId,
            _announcements.value.items.maxOfOrNull { it.id } ?: 0L,
        )
        if (maxId > 0L) {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_READ_ANN, maxId).apply()
        }
        _hasUnreadAnnouncement.value = false
    }

    fun checkUpdate(context: Context) {
        if (_update.value.checking || _update.value.downloading) return
        val app = context.applicationContext
        _update.value = _update.value.copy(
            checking = true,
            error = null,
            statusText = "正在检查更新…",
        )
        executor.execute {
            try {
                val res = WxceCloudApi.fetchLatestUpdate(BuildConfig.VERSION_CODE)
                val latest = res.latest
                val hasUpdate = res.hasUpdate || (latest != null && latest.versionCode > BuildConfig.VERSION_CODE)
                _hasUpdateBadge.value = hasUpdate
                val validApkPath = resolveValidDownloadedPath(_update.value.downloadedApkPath, app, latest)
                _update.value = _update.value.copy(
                    checking = false,
                    hasUpdate = hasUpdate,
                    latest = latest,
                    downloadedApkPath = validApkPath,
                    error = null,
                    statusText = when {
                        latest == null -> "服务端暂未发布新版本"
                        hasUpdate -> "发现新版本 v${latest.versionName}"
                        else -> "当前已是最新版本 (v${BuildConfig.VERSION_NAME})"
                    },
                )
            } catch (t: Throwable) {
                Log.w(TAG, "checkUpdate failed: ${t.message}")
                _update.value = _update.value.copy(
                    checking = false,
                    error = t.message ?: "检查更新失败，请稍后重试",
                    statusText = "",
                )
            }
        }
    }

    fun downloadAndInstall(context: Context, onToast: (String) -> Unit) {
        val cur = _update.value
        val rel = cur.latest
        if (cur.checking || cur.downloading) return
        if (rel == null || rel.downloadUrl.isBlank()) {
            postToast(onToast, "暂无可下载的安装包")
            return
        }
        val app = context.applicationContext
        val destFile = runCatching { resolveApkDestFile(app, rel) }.getOrElse { t ->
            _update.value = _update.value.copy(
                error = t.message ?: "安装包文件名非法",
                statusText = "",
            )
            postToast(onToast, t.message ?: "安装包文件名非法")
            return
        }

        _update.value = _update.value.copy(
            downloading = true,
            downloadProgress = 0f,
            downloadedBytes = 0L,
            totalBytes = rel.fileSize,
            error = null,
            statusText = "正在准备下载 v${rel.versionName}…",
        )
        executor.execute {
            try {
                if (rel.sha256.isNotBlank() &&
                    destFile.exists() &&
                    destFile.length() > 0L &&
                    (rel.fileSize <= 0L || destFile.length() == rel.fileSize) &&
                    verifySha256(destFile, rel.sha256)
                ) {
                    val size = destFile.length()
                    _update.value = _update.value.copy(
                        downloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = size,
                        totalBytes = size,
                        downloadedApkPath = destFile.absolutePath,
                        error = null,
                        statusText = "安装包已就绪，正在拉起安装…",
                    )
                    installApkFile(app, destFile, onToast)
                    return@execute
                }

                _update.value = _update.value.copy(
                    statusText = "正在下载 v${rel.versionName}…",
                )
                WxceCloudApi.downloadApk(
                    urlStr = rel.downloadUrl,
                    destFile = destFile,
                    expectedSha256 = rel.sha256,
                    expectedSize = rel.fileSize,
                ) { downloaded, total ->
                    val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    _update.value = _update.value.copy(
                        downloading = true,
                        downloadProgress = frac,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        statusText = if (total > 0L) "下载中 ${(frac * 100).toInt()}%" else "正在下载…",
                    )
                }
                _update.value = _update.value.copy(
                    downloading = false,
                    downloadProgress = 1f,
                    downloadedApkPath = destFile.absolutePath,
                    error = null,
                    statusText = "下载完成，正在拉起安装…",
                )
                installApkFile(app, destFile, onToast)
            } catch (t: Throwable) {
                Log.w(TAG, "downloadAndInstall failed: ${t.message}")
                _update.value = _update.value.copy(
                    downloading = false,
                    error = t.message ?: "下载失败",
                    statusText = "",
                )
                postToast(onToast, t.message ?: "下载失败")
            }
        }
    }

    fun installApkFile(context: Context, apkFile: File, onToast: (String) -> Unit) {
        val app = context.applicationContext
        val action = Runnable {
            if (!apkFile.exists()) {
                onToast("安装包文件不存在")
                return@Runnable
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !app.packageManager.canRequestPackageInstalls()
                ) {
                    onToast("请先允许 WXCE 安装未知应用")
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${app.packageName}"),
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    app.startActivity(permIntent)
                    return@Runnable
                }
                val uri = FileProvider.getUriForFile(
                    app,
                    "${app.packageName}.fileprovider",
                    apkFile,
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                app.startActivity(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "installApkFile failed: ${t.message}")
                onToast("无法拉起安装：${t.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    private fun postToast(onToast: (String) -> Unit, msg: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onToast(msg)
        } else {
            mainHandler.post { onToast(msg) }
        }
    }

    private fun sanitizeApkFilename(raw: String, versionCode: Int): String {
        val tail = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = File(tail).name
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
        val fallback = "WxCE-${versionCode}.apk"
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") return fallback
        val withExt = if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
        return withExt.take(128)
    }

    private fun resolveApkDestFile(app: Context, rel: CloudRelease): File {
        val updatesDir = File(app.cacheDir, "updates").apply { mkdirs() }
        val safeName = sanitizeApkFilename(rel.apkFilename, rel.versionCode)
        val candidate = File(updatesDir, safeName)
        val dirCanonical = updatesDir.canonicalPath
        val fileCanonical = candidate.canonicalPath
        require(fileCanonical.startsWith(dirCanonical + File.separator)) {
            "非法的安装包路径: $safeName"
        }
        return candidate
    }

    private fun resolveValidDownloadedPath(curPath: String?, app: Context, rel: CloudRelease?): String? {
        if (curPath.isNullOrBlank() || rel == null || rel.sha256.isBlank()) return null
        return runCatching {
            val expected = resolveApkDestFile(app, rel)
            val current = File(curPath)
            if (current.canonicalPath == expected.canonicalPath &&
                expected.exists() &&
                expected.length() > 0L &&
                (rel.fileSize <= 0L || expected.length() == rel.fileSize) &&
                verifySha256(expected, rel.sha256)
            ) {
                expected.absolutePath
            } else {
                null
            }
        }.getOrNull()
    }

    private fun verifySha256(file: File, expected: String): Boolean {
        if (expected.isBlank()) return false
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
                .equals(expected.trim(), ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun getLastReadAnnId(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getLong(KEY_LAST_READ_ANN, 0L)

    private fun stableAnonymousDeviceId(ctx: Context): String {
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.getString(KEY_DEVICE_HASH, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val raw = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().ifBlank { UUID.randomUUID().toString() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("wxce:$raw".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        sp.edit().putString(KEY_DEVICE_HASH, hash).apply()
        return hash
    }
}
