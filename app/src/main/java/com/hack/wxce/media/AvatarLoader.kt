package com.hack.wxce.media

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.hack.wxce.data.WxRepo
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

object AvatarLoader {
    private const val TAG = "AvatarLoader"
    private const val NEGATIVE_TTL_MS = 10_000L
    private const val MAX_DECODE_DIM = 2048
    private const val MAX_DECODE_PIXELS = 2048L * 2048L

    private data class CachedAvatar(val bitmap: Bitmap, val imageBitmap: ImageBitmap)

    private val executor = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "wxce-avatar").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = ConcurrentHashMap<String, MutableList<(ImageBitmap) -> Unit>>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(ImageBitmap) -> Unit>>()
    private val negativeUntil = ConcurrentHashMap<String, Long>()
    private val writeCounter = AtomicInteger(0)

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var cachedAvatarDir: File? = null

    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cacheSizeKb = (maxMemoryKb / 10).coerceIn(3072, 10240)
    private val memoryLruCache = object : LruCache<String, CachedAvatar>(cacheSizeKb) {
        override fun sizeOf(key: String, entry: CachedAvatar): Int =
            (entry.bitmap.byteCount / 1024).coerceAtLeast(1)
    }

    val contactAvatarUrlMap = ConcurrentHashMap<String, String>()

    fun getMemoryCachedAvatar(key: String): ImageBitmap? {
        if (key.isBlank()) return null
        val entry = memoryLruCache.get(key) ?: return null
        if (entry.bitmap.isRecycled) {
            memoryLruCache.remove(key)
            return null
        }
        return entry.imageBitmap
    }

    fun registerListener(cacheKey: String, listener: (ImageBitmap) -> Unit) {
        if (cacheKey.isBlank()) return
        listeners.getOrPut(cacheKey) { CopyOnWriteArrayList() }.addIfAbsent(listener)
    }

    fun unregisterListener(cacheKey: String, listener: (ImageBitmap) -> Unit) {
        if (cacheKey.isBlank()) return
        listeners[cacheKey]?.let { list ->
            list.remove(listener)
            if (list.isEmpty()) listeners.remove(cacheKey, list)
        }
    }

    fun notifyAvatarReady(username: String, evictOld: Boolean = true) {
        if (username.isBlank()) return
        negativeUntil.remove(username)
        if (evictOld) {
            memoryLruCache.remove(username)
        }
        val activeListeners = listeners[username]?.takeIf { it.isNotEmpty() } ?: return
        val cached = getMemoryCachedAvatar(username)
        if (cached != null) {
            mainHandler.post {
                activeListeners.forEach { cb -> runCatching { cb(cached) } }
            }
            return
        }
        val ctx = appCtx ?: return
        loadAvatar(ctx, username, contactAvatarUrlMap[username].orEmpty()) {}
    }

    fun loadAvatar(
        context: Context,
        username: String,
        httpUrl: String = "",
        onLoaded: (ImageBitmap) -> Unit,
    ) {
        if (username.isBlank() && httpUrl.isBlank()) return
        appCtx = context.applicationContext

        val cacheKey = if (username.isNotBlank()) username else httpUrl
        getMemoryCachedAvatar(cacheKey)?.let { cached ->
            onLoaded(cached)
            return
        }

        val negExpiry = negativeUntil[cacheKey]
        if (negExpiry != null && System.currentTimeMillis() < negExpiry) {
            return
        }

        synchronized(inFlight) {
            val callbacks = inFlight[cacheKey]
            if (callbacks != null) {
                callbacks += onLoaded
                return
            }
            inFlight[cacheKey] = mutableListOf(onLoaded)
        }

        val ctx = context.applicationContext
        executor.execute {
            if (username.isNotBlank()) {
                val nativePath = WxRepo.getAvatarPathForUser(username, allowDownload = true)
                if (nativePath.isNotBlank()) {
                    val bm = decodeSampledBitmapFromFile(nativePath, 96, 96)
                    if (bm != null) {
                        val entry = CachedAvatar(bm, bm.asImageBitmap())
                        memoryLruCache.put(cacheKey, entry)
                        negativeUntil.remove(cacheKey)
                        finishLoad(cacheKey, entry.imageBitmap)
                        return@execute
                    }
                }
            }

            val avatarDir = cachedAvatarDir ?: File(ctx.filesDir, "avatar_cache").also {
                if (!it.exists()) it.mkdirs()
                cachedAvatarDir = it
            }
            val cachedFile = File(avatarDir, diskCacheFileName(cacheKey))
            if (cachedFile.exists() && cachedFile.length() > 0L) {
                val bm = decodeSampledBitmapFromFile(cachedFile.absolutePath, 96, 96)
                if (bm != null) {
                    val entry = CachedAvatar(bm, bm.asImageBitmap())
                    memoryLruCache.put(cacheKey, entry)
                    negativeUntil.remove(cacheKey)
                    finishLoad(cacheKey, entry.imageBitmap)
                    return@execute
                }
            }

            val downloadUrl = httpUrl.ifBlank { contactAvatarUrlMap[username].orEmpty() }
            if (downloadUrl.startsWith("http://") || downloadUrl.startsWith("https://")) {
                var conn: HttpURLConnection? = null
                var tempFile: File? = null
                try {
                    conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 6000
                        doInput = true
                    }
                    conn.connect()
                    if (conn.responseCode == 200) {
                        tempFile = File(avatarDir, ".${cachedFile.name}.${Thread.currentThread().id}.tmp")
                        conn.inputStream.use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buf = ByteArray(8192)
                                var len: Int
                                while (input.read(buf).also { len = it } > 0) {
                                    output.write(buf, 0, len)
                                }
                            }
                        }
                        if (tempFile.length() > 0L) {
                            if (!tempFile.renameTo(cachedFile)) {
                                tempFile.copyTo(cachedFile, overwrite = true)
                                tempFile.delete()
                            }
                            tempFile = null
                            val bm = decodeSampledBitmapFromFile(cachedFile.absolutePath, 96, 96)
                            if (bm != null) {
                                val entry = CachedAvatar(bm, bm.asImageBitmap())
                                memoryLruCache.put(cacheKey, entry)
                                negativeUntil.remove(cacheKey)
                                if (writeCounter.incrementAndGet() % 20 == 0) {
                                    trimDiskCache(avatarDir)
                                }
                                finishLoad(cacheKey, entry.imageBitmap)
                                return@execute
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "下载头像失败 [$username]: ${t.message}")
                } finally {
                    runCatching { tempFile?.delete() }
                    runCatching { conn?.disconnect() }
                }
            }

            negativeUntil[cacheKey] = System.currentTimeMillis() + NEGATIVE_TTL_MS
            finishLoad(cacheKey, null)
        }
    }

    private fun diskCacheFileName(cacheKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return "av_$hex.jpg"
    }

    private fun finishLoad(cacheKey: String, image: ImageBitmap?) {
        val callbacks = synchronized(inFlight) { inFlight.remove(cacheKey).orEmpty() }
        if (image == null) return
        val extraListeners = listeners[cacheKey]
        mainHandler.post {
            callbacks.forEach { cb -> runCatching { cb(image) } }
            extraListeners?.forEach { cb -> runCatching { cb(image) } }
        }
    }

    private fun trimDiskCache(dir: File) {
        val maxBytes = 8L * 1024L * 1024L
        var total = dir.listFiles()?.sumOf { it.length() } ?: 0L
        if (total <= maxBytes) return
        dir.listFiles()?.sortedBy { it.lastModified() }?.forEach { file ->
            if (total <= maxBytes) return@forEach
            total -= file.length()
            file.delete()
        }
    }

    private fun decodeSampledBitmapFromFile(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val safeReqW = reqWidth.coerceIn(1, MAX_DECODE_DIM)
            val safeReqH = reqHeight.coerceIn(1, MAX_DECODE_DIM)
            val maxPixels = (safeReqW.toLong() * safeReqH.toLong() * 2L).coerceAtMost(MAX_DECODE_PIXELS)
            var inSampleSize = 1
            while (true) {
                val curW = bounds.outWidth / inSampleSize
                val curH = bounds.outHeight / inSampleSize
                val nextW = bounds.outWidth / (inSampleSize * 2)
                val nextH = bounds.outHeight / (inSampleSize * 2)
                if (nextW <= 0 || nextH <= 0) break
                val fitsBothNext = nextW >= safeReqW && nextH >= safeReqH
                val exceedsHardLimit = maxOf(curW, curH) > MAX_DECODE_DIM || (curW.toLong() * curH.toLong()) > maxPixels
                if (fitsBothNext || exceedsHardLimit) {
                    inSampleSize *= 2
                } else {
                    break
                }
            }
            val opts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            var bm = BitmapFactory.decodeFile(path, opts) ?: return null
            val maxTarget = maxOf(safeReqW, safeReqH)
            val cap = minOf((maxTarget * 2).coerceAtLeast(1), MAX_DECODE_DIM)
            val maxCur = maxOf(bm.width, bm.height)
            if (maxCur > cap) {
                val ratio = cap.toFloat() / maxCur.toFloat()
                val nw = (bm.width * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val nh = (bm.height * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val scaled = Bitmap.createScaledBitmap(bm, nw, nh, true)
                if (scaled !== bm) {
                    bm.recycle()
                    bm = scaled
                }
            }
            bm
        } catch (_: Throwable) {
            null
        }
    }

    fun prefetchAvatars(context: Context, entries: List<Pair<String, String>>) {
        val ctx = context.applicationContext
        appCtx = ctx
        for ((username, url) in entries) {
            val key = if (username.isNotBlank()) username else url
            if (key.isBlank() || getMemoryCachedAvatar(key) != null) continue
            loadAvatar(ctx, username, url) {}
        }
    }

    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> memoryLruCache.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> memoryLruCache.trimToSize(cacheSizeKb / 2)
        }
    }

    fun clearCacheKeepingMappings() {
        memoryLruCache.evictAll()
        negativeUntil.clear()
        val dir = cachedAvatarDir ?: appCtx?.let { File(it.filesDir, "avatar_cache") }
        if (dir != null && dir.exists()) {
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }
    }

    fun clearMemoryCache(key: String? = null) {
        if (key != null) {
            memoryLruCache.remove(key)
            contactAvatarUrlMap.remove(key)
            negativeUntil.remove(key)
        } else {
            memoryLruCache.evictAll()
            contactAvatarUrlMap.clear()
            negativeUntil.clear()
            synchronized(inFlight) { inFlight.clear() }
        }
    }
}
