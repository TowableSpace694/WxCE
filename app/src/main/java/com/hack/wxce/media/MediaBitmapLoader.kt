package com.hack.wxce.media

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

object MediaBitmapLoader {
    private const val TAG = "MediaBitmapLoader"
    private const val THUMB_CACHE_DIR = "img_thumb_cache"
    private const val MAX_DISK_BYTES = 24L * 1024L * 1024L
    private const val MIN_SOURCE_BYTES_FOR_DISK_THUMB = 48L * 1024L
    private const val MAX_DECODE_DIM = 2048
    private const val MAX_DECODE_PIXELS = 2048L * 2048L

    private data class CachedMedia(
        val bitmap: Bitmap,
        val imageBitmap: ImageBitmap,
        val maxDim: Int,
    )

    private val decodeExecutor = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "wxce-media").apply { isDaemon = true }
    }
    private val diskWriteExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-thumb-disk").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = ConcurrentHashMap<String, MutableList<(ImageBitmap?) -> Unit>>()
    private val pathListeners = ConcurrentHashMap<String, CopyOnWriteArrayList<() -> Unit>>()
    private val pathThumbFiles = ConcurrentHashMap<String, CopyOnWriteArraySet<File>>()
    private val thumbWriteCount = AtomicInteger(0)

    @Volatile
    private var thumbDir: File? = null

    private val cacheSizeKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L)
        .toInt()
        .coerceIn(4 * 1024, 20 * 1024)

    private val memoryCache = object : LruCache<String, CachedMedia>(cacheSizeKb) {
        override fun sizeOf(key: String, value: CachedMedia): Int =
            (value.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun init(context: Context) {
        if (thumbDir != null) return
        val dir = File(context.applicationContext.cacheDir, THUMB_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        thumbDir = dir
    }

    fun getDiskCacheDir(context: Context): File {
        thumbDir?.let { return it }
        return File(context.applicationContext.cacheDir, THUMB_CACHE_DIR).also {
            if (!it.exists()) it.mkdirs()
            thumbDir = it
        }
    }

    fun getCached(path: String, reqWidth: Int, reqHeight: Int): ImageBitmap? {
        if (path.isBlank()) return null
        val key = memoryKey(path, reqWidth, reqHeight)
        val entry = memoryCache.get(key) ?: return null
        if (entry.bitmap.isRecycled) {
            memoryCache.remove(key)
            return null
        }
        return entry.imageBitmap
    }

    fun getBestCached(path: String, reqWidth: Int, reqHeight: Int): Pair<ImageBitmap?, Boolean> {
        if (path.isBlank()) return null to false
        getCached(path, reqWidth, reqHeight)?.let { return it to true }
        val prefix = "$path|"
        var best: CachedMedia? = null
        val snap = memoryCache.snapshot()
        for ((k, v) in snap) {
            if (!k.startsWith(prefix)) continue
            if (v.bitmap.isRecycled) {
                memoryCache.remove(k)
                continue
            }
            if (best == null || v.maxDim > best.maxDim) {
                best = v
            }
        }
        val exactEnough = best != null && best.maxDim >= maxOf(reqWidth, reqHeight)
        return best?.imageBitmap to exactEnough
    }

    fun registerPathListener(path: String, listener: () -> Unit) {
        if (path.isBlank()) return
        pathListeners.getOrPut(path) { CopyOnWriteArrayList() }.addIfAbsent(listener)
    }

    fun unregisterPathListener(path: String, listener: () -> Unit) {
        if (path.isBlank()) return
        pathListeners[path]?.let { list ->
            list.remove(listener)
            if (list.isEmpty()) pathListeners.remove(path, list)
        }
    }

    fun notifyPathReady(path: String, evictOld: Boolean = false) {
        if (path.isBlank()) return
        if (evictOld) evictPath(path)
        val listeners = pathListeners[path]?.takeIf { it.isNotEmpty() } ?: return
        mainHandler.post {
            listeners.forEach { cb -> runCatching { cb() } }
        }
    }

    fun evictPath(filePath: String) {
        if (filePath.isBlank()) return
        clear(filePath)
        pathThumbFiles.remove(filePath)?.forEach { f ->
            runCatching { f.delete() }
        }
        val dir = thumbDir ?: return
        val prefix = "t_${pathHash(filePath)}_"
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(prefix)) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    fun load(
        path: String,
        reqWidth: Int,
        reqHeight: Int,
        onLoaded: (ImageBitmap?) -> Unit,
    ) {
        if (path.isBlank()) {
            mainHandler.post { onLoaded(null) }
            return
        }

        val key = memoryKey(path, reqWidth, reqHeight)
        getCached(path, reqWidth, reqHeight)?.let { cached ->
            onLoaded(cached)
            return
        }

        synchronized(inFlight) {
            val callbacks = inFlight[key]
            if (callbacks != null) {
                callbacks += onLoaded
                return
            }
            inFlight[key] = mutableListOf(onLoaded)
        }

        decodeExecutor.execute {
            val resultImg = decodeAndCache(path, reqWidth, reqHeight, key)
            val callbacks = synchronized(inFlight) { inFlight.remove(key).orEmpty() }
            mainHandler.post {
                callbacks.forEach { cb -> runCatching { cb(resultImg) } }
            }
        }
    }

    fun prefetch(paths: List<String>, reqWidth: Int = 360, reqHeight: Int = 360) {
        for (p in paths) {
            if (p.isBlank()) continue
            val key = memoryKey(p, reqWidth, reqHeight)
            if (memoryCache.get(key) != null) continue
            val shouldRun = synchronized(inFlight) {
                if (inFlight.containsKey(key)) false
                else {
                    inFlight[key] = mutableListOf()
                    true
                }
            }
            if (!shouldRun) continue
            decodeExecutor.execute {
                val img = decodeAndCache(p, reqWidth, reqHeight, key)
                val callbacks = synchronized(inFlight) { inFlight.remove(key).orEmpty() }
                if (callbacks.isNotEmpty()) {
                    mainHandler.post {
                        callbacks.forEach { cb -> runCatching { cb(img) } }
                    }
                }
            }
        }
    }

    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> memoryCache.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> memoryCache.trimToSize(cacheSizeKb / 2)
        }
    }

    fun clear(path: String? = null) {
        if (path.isNullOrBlank()) {
            memoryCache.evictAll()
        } else {
            val prefix = "$path|"
            memoryCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { memoryCache.remove(it) }
        }
    }

    fun clearDiskCache(context: Context? = null) {
        pathThumbFiles.clear()
        val dir = thumbDir ?: context?.let { File(it.applicationContext.cacheDir, THUMB_CACHE_DIR) } ?: return
        diskWriteExecutor.execute {
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }
    }

    private fun decodeAndCache(path: String, reqWidth: Int, reqHeight: Int, key: String): ImageBitmap? {
        val file = File(path)
        if (!file.exists()) return null
        val fileSize = file.length()
        if (fileSize <= 0L) return null

        val useThumbDisk = maxOf(reqWidth, reqHeight) <= 512 && fileSize >= MIN_SOURCE_BYTES_FOR_DISK_THUMB
        val thumbFile = if (useThumbDisk) resolveThumbFile(path, fileSize, file.lastModified(), reqWidth, reqHeight) else null

        var bitmap: Bitmap? = null
        if (thumbFile != null && thumbFile.exists() && thumbFile.length() > 0L) {
            bitmap = runCatching {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(thumbFile.absolutePath, opts)
            }.getOrNull()
        }

        if (bitmap == null) {
            bitmap = decodeSampled(file, reqWidth, reqHeight)
            if (bitmap != null && !bitmap.isRecycled && thumbFile != null) {
                pathThumbFiles.getOrPut(path) { CopyOnWriteArraySet() }.add(thumbFile)
                scheduleWriteThumb(bitmap, thumbFile)
            }
        }

        if (bitmap == null || bitmap.isRecycled) return null
        val entry = CachedMedia(bitmap, bitmap.asImageBitmap(), maxOf(bitmap.width, bitmap.height))
        memoryCache.put(key, entry)
        return entry.imageBitmap
    }

    private fun pathHash(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun resolveThumbFile(
        path: String,
        size: Long,
        mtime: Long,
        reqW: Int,
        reqH: Int,
    ): File? {
        val dir = thumbDir ?: return null
        val pHash = pathHash(path)
        val metaRaw = "$size|$mtime|${reqW}x${reqH}"
        val metaDigest = MessageDigest.getInstance("MD5").digest(metaRaw.toByteArray(Charsets.UTF_8))
        val mHash = metaDigest.joinToString("") { "%02x".format(it) }.take(12)
        return File(dir, "t_${pHash}_${mHash}.jpg")
    }

    private fun scheduleWriteThumb(bitmap: Bitmap, target: File) {
        val dir = target.parentFile ?: return
        diskWriteExecutor.execute {
            if (bitmap.isRecycled || target.exists()) return@execute
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val tmp = File(dir, ".${target.name}.tmp")
                FileOutputStream(tmp).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
                if (tmp.length() > 0L && !tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                if (thumbWriteCount.incrementAndGet() % 25 == 0) {
                    trimDiskThumbCache(dir)
                }
            }
        }
    }

    private fun trimDiskThumbCache(dir: File) {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= MAX_DISK_BYTES * 3 / 4) return@forEach
            total -= f.length()
            runCatching { f.delete() }
        }
    }

    private fun memoryKey(path: String, reqWidth: Int, reqHeight: Int): String =
        "$path|${reqWidth}x${reqHeight}"

    private fun computeSafeSampleSize(outW: Int, outH: Int, reqW: Int, reqH: Int): Int {
        val safeReqW = reqW.coerceIn(1, MAX_DECODE_DIM)
        val safeReqH = reqH.coerceIn(1, MAX_DECODE_DIM)
        val maxPixels = (safeReqW.toLong() * safeReqH.toLong() * 2L).coerceAtMost(MAX_DECODE_PIXELS)
        var sampleSize = 1
        while (true) {
            val curW = outW / sampleSize
            val curH = outH / sampleSize
            val nextW = outW / (sampleSize * 2)
            val nextH = outH / (sampleSize * 2)
            if (nextW <= 0 || nextH <= 0) break
            val fitsBothNext = nextW >= safeReqW && nextH >= safeReqH
            val exceedsHardLimit = maxOf(curW, curH) > MAX_DECODE_DIM || (curW.toLong() * curH.toLong()) > maxPixels
            if (fitsBothNext || exceedsHardLimit) {
                sampleSize *= 2
            } else {
                break
            }
        }
        return sampleSize
    }

    private fun decodeSampled(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = computeSafeSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
            val useRgb565 = maxOf(reqWidth, reqHeight) <= 512
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = if (useRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            var decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: run {
                if (useRgb565) {
                    options.inPreferredConfig = Bitmap.Config.ARGB_8888
                    BitmapFactory.decodeFile(file.absolutePath, options)
                } else null
            } ?: return null

            val maxTarget = maxOf(reqWidth, reqHeight).coerceIn(1, MAX_DECODE_DIM)
            val triggerCap = minOf((maxTarget * 1.25f).toInt().coerceAtLeast(1), MAX_DECODE_DIM)
            val maxCur = maxOf(decoded.width, decoded.height)
            if (maxCur > triggerCap) {
                val ratio = maxTarget.toFloat() / maxCur.toFloat()
                val nw = (decoded.width * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val nh = (decoded.height * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true)
                if (scaled !== decoded) {
                    decoded.recycle()
                    decoded = scaled
                }
            }

            decoded = applyExifOrientation(decoded, file.absolutePath)
            decoded
        } catch (t: Throwable) {
            Log.w(TAG, "图片解码失败: ${file.name}: ${t.message}")
            null
        }
    }

    private fun applyExifOrientation(bmp: Bitmap, path: String): Bitmap {
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return bmp
        }
        val transformed = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (transformed !== bmp) bmp.recycle()
        return transformed
    }
}
