package com.hack.wxce.login

import android.util.Log
import java.io.File
import java.io.FileOutputStream

object QrBitmap {

    private const val TAG = "QrBitmap"

    fun encodeToPng(content: String, size: Int = 512): ByteArray? {
        return try {
            val matrix = com.google.zxing.qrcode.QRCodeWriter()
                .encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
            val w = matrix.width
            val h = matrix.height

            val stride = w + 1
            val raw = ByteArray(stride * h)
            for (y in 0 until h) {
                val rowStart = y * stride
                raw[rowStart] = 0
                for (x in 0 until w) {
                    raw[rowStart + 1 + x] = if (matrix.get(x, y)) 0.toByte() else 0xFF.toByte()
                }
            }
            png(w, h, deflateStored(raw))
        } catch (t: Throwable) {
            Log.e(TAG, "encode failed: ${t.message}", t)
            null
        }
    }

    fun save(dir: File, name: String, content: String): File? {
        val png = encodeToPng(content) ?: return null
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, name)
        FileOutputStream(file).use { it.write(png) }
        Log.i(TAG, "qr png saved: ${file.absolutePath}")
        return file
    }

    private fun png(w: Int, h: Int, idat: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        val ihdr = java.nio.ByteBuffer.allocate(13)
        ihdr.putInt(w)
        ihdr.putInt(h)
        ihdr.put(8)
        ihdr.put(0)
        ihdr.put(0)
        ihdr.put(0)
        ihdr.put(0)
        chunk(out, "IHDR", ihdr.array())
        chunk(out, "IDAT", idat)
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: java.io.ByteArrayOutputStream, type: String, data: ByteArray) {
        val len = java.nio.ByteBuffer.allocate(4).putInt(data.size).array()
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(len)
        out.write(typeBytes)
        out.write(data)
        val crc = java.util.zip.CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(java.nio.ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    private fun deflateStored(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(0x78)
        out.write(0x01)
        var offset = 0
        while (offset < data.size) {
            val block = minOf(65535, data.size - offset)
            val isLast = offset + block >= data.size
            out.write(if (isLast) 1 else 0)
            out.write(block and 0xFF)
            out.write((block ushr 8) and 0xFF)
            val nlen = block.inv()
            out.write(nlen and 0xFF)
            out.write((nlen ushr 8) and 0xFF)
            out.write(data, offset, block)
            offset += block
        }
        val adler = java.util.zip.Adler32()
        adler.update(data)
        out.write(java.nio.ByteBuffer.allocate(4).putInt(adler.value.toInt()).array())
        return out.toByteArray()
    }
}
