package com.hack.wxce.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

object OutgoingImagePrep {

    private const val OUTGOING_DIR = "outgoing_media"
    private const val MAX_MAIN_EDGE = 1920
    private const val THUMB_SHORT_EDGE = 240
    private const val MAIN_JPEG_QUALITY = 88
    private const val THUMB_JPEG_QUALITY = 85
    private const val MAX_AGE_MS = 24L * 60L * 60L * 1000L

    private val fileSeq = AtomicInteger(0)

    data class PreparedImage(
        val thumbPath: String,
        val mediaPath: String,
    )

    fun prepare(context: Context, uri: Uri): PreparedImage {
        val dir = File(context.applicationContext.filesDir, OUTGOING_DIR).apply { if (!exists()) mkdirs() }
        pruneOld(dir)

        val stamp = "${System.currentTimeMillis()}_${fileSeq.incrementAndGet()}"
        val rawTmp = File(dir, "raw_$stamp.tmp")
        val mediaFile = File(dir, "img_$stamp.jpg")
        val thumbFile = File(dir, "thumb_$stamp.jpg")

        var mainBmp: Bitmap? = null
        var thumbBmp: Bitmap? = null
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "无法读取所选图片" }
                rawTmp.outputStream().use { output -> input.copyTo(output) }
            }
            require(rawTmp.exists() && rawTmp.length() > 0L) { "所选图片为空" }

            val orientation = runCatching {
                ExifInterface(rawTmp.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(rawTmp.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "图片格式无法解析" }

            var mainSample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (mainSample * 2) >= MAX_MAIN_EDGE) {
                mainSample *= 2
            }
            mainBmp = BitmapFactory.decodeFile(
                rawTmp.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = mainSample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            ) ?: error("图片解码失败")

            val curMain = mainBmp
            val maxEdge = maxOf(curMain.width, curMain.height)
            if (maxEdge > MAX_MAIN_EDGE) {
                val scale = MAX_MAIN_EDGE.toFloat() / maxEdge.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    curMain,
                    (curMain.width * scale).toInt().coerceAtLeast(1),
                    (curMain.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== curMain) {
                    curMain.recycle()
                    mainBmp = scaled
                }
            }

            mainBmp = applyExifOrientation(mainBmp!!, orientation)

            FileOutputStream(mediaFile).use { out ->
                check(mainBmp!!.compress(Bitmap.CompressFormat.JPEG, MAIN_JPEG_QUALITY, out)) { "生成主图失败" }
            }

            val finalMain = mainBmp!!
            val shortSide = minOf(finalMain.width, finalMain.height)
            thumbBmp = if (shortSide > THUMB_SHORT_EDGE) {
                val scale = THUMB_SHORT_EDGE.toFloat() / shortSide.toFloat()
                Bitmap.createScaledBitmap(
                    finalMain,
                    (finalMain.width * scale).toInt().coerceAtLeast(1),
                    (finalMain.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                finalMain
            }
            FileOutputStream(thumbFile).use { out ->
                check(thumbBmp!!.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, out)) { "生成缩略图失败" }
            }

            require(mediaFile.exists() && mediaFile.length() > 0L) { "主图写入失败" }
            require(thumbFile.exists() && thumbFile.length() > 0L) { "缩略图写入失败" }
            return PreparedImage(thumbPath = thumbFile.absolutePath, mediaPath = mediaFile.absolutePath)
        } catch (t: Throwable) {
            runCatching { mediaFile.delete() }
            runCatching { thumbFile.delete() }
            throw t
        } finally {
            runCatching {
                if (thumbBmp != null && thumbBmp !== mainBmp && !thumbBmp!!.isRecycled) {
                    thumbBmp!!.recycle()
                }
            }
            runCatching {
                if (mainBmp != null && !mainBmp!!.isRecycled) {
                    mainBmp!!.recycle()
                }
            }
            runCatching { rawTmp.delete() }
        }
    }

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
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

    private fun pruneOld(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (now - f.lastModified() > MAX_AGE_MS) runCatching { f.delete() }
        }
    }
}
