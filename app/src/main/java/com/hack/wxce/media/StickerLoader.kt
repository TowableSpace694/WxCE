package com.hack.wxce.media

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.spoof.BuildSpoofer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object StickerLoader {
    private const val TAG = "StickerLoader"
    private const val MAX_DECODE_DIM = 2048
    private const val MAX_DECODE_PIXELS = 2048L * 2048L

    private data class CachedSticker(val bitmap: Bitmap, val imageBitmap: ImageBitmap)

    private val animatedCache = ConcurrentHashMap<String, Boolean>()
    private val prefetchExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-sticker-pre").apply { isDaemon = true }
    }
    private val animatedDrawableLru = object : LruCache<String, Drawable>(8) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Drawable, newValue: Drawable?) {
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P && oldValue is AnimatedImageDrawable) {
                @Suppress("NewApi")
                runCatching { oldValue.stop() }
            }
        }
    }
    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cacheSizeKb = (maxMemoryKb / 8).coerceIn(3072, 10240)
    private val memoryLruCache = object : LruCache<String, CachedSticker>(cacheSizeKb) {
        override fun sizeOf(key: String, entry: CachedSticker): Int =
            (entry.bitmap.byteCount / 1024).coerceAtLeast(1)
    }

    fun getMemoryCached(filePath: String, reqWidth: Int = 140, reqHeight: Int = reqWidth): ImageBitmap? {
        if (filePath.isBlank()) return null
        val key = "${filePath}_${reqWidth}x${reqHeight}"
        val entry = memoryLruCache.get(key) ?: return null
        if (entry.bitmap.isRecycled) {
            memoryLruCache.remove(key)
            return null
        }
        return entry.imageBitmap
    }

    fun isAnimatedFile(filePath: String): Boolean {
        if (filePath.isBlank()) return false
        animatedCache[filePath]?.let { return it }
        val animated = runCatching {
            val file = File(filePath)
            if (!file.exists() || file.length() < 16L) return@runCatching false
            val header = ByteArray(minOf(file.length(), 4096L).toInt())
            file.inputStream().use { it.read(header) }
            when {
                header.size >= 6 && header[0] == 'G'.code.toByte() &&
                    header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte() -> true
                header.size >= 16 && header[0] == 'R'.code.toByte() && header[8] == 'W'.code.toByte() ->
                    containsAscii(header, "ANIM")
                header.size >= 24 && header[1] == 'P'.code.toByte() && header[2] == 'N'.code.toByte() ->
                    containsAscii(header, "acTL")
                else -> false
            }
        }.getOrDefault(false)
        if (animatedCache.size > 500) animatedCache.clear()
        animatedCache[filePath] = animated
        return animated
    }

    private fun containsAscii(bytes: ByteArray, token: String): Boolean {
        val t = token.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..(bytes.size - t.size)) {
            for (j in t.indices) {
                if (bytes[i + j] != t[j]) continue@outer
            }
            return true
        }
        return false
    }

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

    fun decodeSampledImage(filePath: String, reqWidth: Int = 140, reqHeight: Int = 140): ImageBitmap? {
        if (filePath.isBlank()) return null
        val safeReqW = reqWidth.coerceIn(1, MAX_DECODE_DIM)
        val safeReqH = reqHeight.coerceIn(1, MAX_DECODE_DIM)
        val cacheKey = "${filePath}_${reqWidth}x${reqHeight}"
        getMemoryCached(filePath, reqWidth, reqHeight)?.let { return it }

        val file = File(filePath)
        if (!file.exists() || file.length() <= 0L) return null

        var resultBm: Bitmap? = null

        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(filePath, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val sampleSize = computeSafeSampleSize(bounds.outWidth, bounds.outHeight, safeReqW, safeReqH)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                resultBm = BitmapFactory.decodeFile(filePath, opts)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "采样解码异常: ${t.message}")
        }

        if (resultBm == null && BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) {
            resultBm = runCatching {
                @Suppress("NewApi")
                val source = ImageDecoder.createSource(file)
                @Suppress("NewApi")
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = maxOf(safeReqW, safeReqH)
                    val sz = info.size
                    if (sz.width > maxDim || sz.height > maxDim) {
                        val scale = maxOf(sz.width.toFloat() / maxDim, sz.height.toFloat() / maxDim)
                        decoder.setTargetSize(
                            (sz.width / scale).toInt().coerceIn(1, MAX_DECODE_DIM),
                            (sz.height / scale).toInt().coerceIn(1, MAX_DECODE_DIM),
                        )
                    }
                }
            }.getOrNull()
        }

        if (resultBm != null && !resultBm.isRecycled) {
            val maxTarget = maxOf(safeReqW, safeReqH)
            val cap = minOf((maxTarget * 1.5f).toInt().coerceAtLeast(1), MAX_DECODE_DIM)
            val maxCur = maxOf(resultBm.width, resultBm.height)
            if (maxCur > cap) {
                val ratio = maxTarget.toFloat() / maxCur.toFloat()
                val nw = (resultBm.width * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val nh = (resultBm.height * ratio).toInt().coerceIn(1, MAX_DECODE_DIM)
                val scaled = Bitmap.createScaledBitmap(resultBm, nw, nh, true)
                if (scaled !== resultBm) {
                    resultBm.recycle()
                    resultBm = scaled
                }
            }
            val entry = CachedSticker(resultBm, resultBm.asImageBitmap())
            memoryLruCache.put(cacheKey, entry)
            return entry.imageBitmap
        }
        return null
    }

    fun createDrawableInstance(filePath: String, maxDim: Int = 200): Drawable? {
        if (filePath.isBlank()) return null
        val cached = animatedDrawableLru.get(filePath)
        val cloned = cached?.constantState?.newDrawable()?.mutate()
        if (cloned != null) return cloned
        if (BuildSpoofer.realSdkInt < Build.VERSION_CODES.P) return null
        return runCatching {
            val safeMaxDim = maxDim.coerceIn(1, MAX_DECODE_DIM)
            @Suppress("NewApi")
            val source = ImageDecoder.createSource(File(filePath))
            @Suppress("NewApi")
            val decoded = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                val sz = info.size
                if (sz.width > safeMaxDim || sz.height > safeMaxDim) {
                    val scale = maxOf(sz.width.toFloat() / safeMaxDim, sz.height.toFloat() / safeMaxDim)
                    decoder.setTargetSize(
                        (sz.width / scale).toInt().coerceIn(1, MAX_DECODE_DIM),
                        (sz.height / scale).toInt().coerceIn(1, MAX_DECODE_DIM),
                    )
                }
            }
            if (decoded.constantState != null) {
                animatedDrawableLru.put(filePath, decoded)
                decoded.constantState?.newDrawable()?.mutate() ?: decoded
            } else {
                decoded
            }
        }.getOrNull()
    }

    fun getCachedDrawable(filePath: String): Drawable? {
        if (filePath.isBlank()) return null
        val cached = animatedDrawableLru.get(filePath) ?: return null
        return cached.constantState?.newDrawable()?.mutate()
    }

    fun putCachedDrawable(filePath: String, drawable: Drawable) {
        if (filePath.isNotBlank() && drawable.constantState != null) {
            animatedDrawableLru.put(filePath, drawable)
        }
    }

    fun prefetch(paths: List<String>, targetSize: Int = 140) {
        for (p in paths) {
            if (p.isBlank() || getMemoryCached(p, targetSize, targetSize) != null) continue
            prefetchExecutor.execute {
                runCatching {
                    isAnimatedFile(p)
                    decodeSampledImage(p, targetSize, targetSize)
                }
            }
        }
    }

    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                memoryLruCache.evictAll()
                animatedDrawableLru.evictAll()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                memoryLruCache.trimToSize(cacheSizeKb / 2)
                animatedDrawableLru.trimToSize(4)
            }
        }
    }

    fun clear() {
        memoryLruCache.evictAll()
        animatedDrawableLru.evictAll()
        animatedCache.clear()
    }
}

@Composable
fun AsyncStickerImage(
    filePath: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    targetSize: Int = 140,
) {
    var image by remember(filePath, targetSize) {
        mutableStateOf(StickerLoader.getMemoryCached(filePath, targetSize, targetSize))
    }
    var isLoading by remember(filePath, targetSize) { mutableStateOf(image == null) }

    LaunchedEffect(filePath, targetSize) {
        if (image == null && filePath.isNotBlank()) {
            val loaded = withContext(Dispatchers.IO) {
                StickerLoader.decodeSampledImage(filePath, targetSize, targetSize)
            }
            image = loaded
            isLoading = false
        } else {
            isLoading = false
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val current = image
        if (current != null) {
            Image(
                bitmap = current,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else if (isLoading) {
            Text("...", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun AsyncAnimatedStickerView(
    filePath: String,
    modifier: Modifier = Modifier,
    isScrolling: Boolean = false,
) {
    var isAnimated by remember(filePath) { mutableStateOf<Boolean?>(null) }
    var drawable by remember(filePath) { mutableStateOf<Drawable?>(null) }

    LaunchedEffect(filePath) {
        if (filePath.isBlank()) {
            isAnimated = false
            drawable = null
            return@LaunchedEffect
        }
        val anim = withContext(Dispatchers.IO) { StickerLoader.isAnimatedFile(filePath) }
        isAnimated = anim
        if (anim && BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P && drawable == null) {
            val loaded = withContext(Dispatchers.IO) {
                StickerLoader.createDrawableInstance(filePath, maxDim = 200)
            }
            if (loaded != null) {
                drawable = loaded
            }
        }
    }

    DisposableEffect(filePath, drawable) {
        val current = drawable
        onDispose {
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P && current is AnimatedImageDrawable) {
                @Suppress("NewApi")
                runCatching { current.stop() }
            }
        }
    }

    val currentDrawable = drawable
    if (isAnimated == true && !isScrolling &&
        BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P && currentDrawable != null
    ) {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
            },
            update = { imageView ->
                if (imageView.drawable !== currentDrawable) {
                    imageView.setImageDrawable(currentDrawable)
                }
                if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P &&
                    currentDrawable is AnimatedImageDrawable && !currentDrawable.isRunning
                ) {
                    @Suppress("NewApi")
                    currentDrawable.start()
                }
            },
            onRelease = { imageView ->
                if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) {
                    @Suppress("NewApi")
                    (imageView.drawable as? AnimatedImageDrawable)?.stop()
                }
                imageView.setImageDrawable(null)
            },
            modifier = modifier,
        )
    } else {
        AsyncStickerImage(
            filePath = filePath,
            modifier = modifier,
            targetSize = 180,
        )
    }
}
