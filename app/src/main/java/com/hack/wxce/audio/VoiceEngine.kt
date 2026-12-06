package com.hack.wxce.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder as AndroidMediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.tencent.mm.modelvoice.MediaRecorder as SilkMediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object VoiceEngine {

    private const val TAG = "VoiceEngine"
    private const val OUTGOING_VOICE_DIR = "outgoing_voice"
    private const val DECODE_TIMEOUT_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val silkLoaded = AtomicBoolean(false)
    private val silkLock = Any()
    private val playSessionSeq = AtomicLong(0L)
    private val recordFileSeq = AtomicInteger(0)

    @Volatile
    private var appContext: Context? = null

    private var androidRecorder: AndroidMediaRecorder? = null
    private var currentRecordFile: File? = null
    private var recordStartTimeMs: Long = 0L

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _playingKey = MutableStateFlow<String?>(null)
    val playingKey: StateFlow<String?> = _playingKey.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    data class RecordedVoice(
        val filePath: String,
        val durationMs: Int,
    )

    private fun ensureSilkLib() {
        if (silkLoaded.compareAndSet(false, true)) {
            runCatching { System.loadLibrary("wechatvoicesilk_v7a") }
                .onFailure { Log.w(TAG, "load wechatvoicesilk_v7a failed: ${it.message}") }
        }
    }

    fun resolveDurationSec(mediaLenMs: Int, filePath: String = "", rawContent: String = ""): Int {
        if (mediaLenMs > 0) {
            val sec = if (mediaLenMs > 100) ((mediaLenMs + 500) / 1000) else mediaLenMs
            return sec.coerceIn(1, 60)
        }
        if (rawContent.isNotBlank()) {
            Regex("""voicelength="(\d+)"""").find(rawContent)?.groupValues?.get(1)?.toLongOrNull()?.let { v ->
                if (v > 0L) {
                    val sec = if (v > 1000L) ((v + 500L) / 1000L).toInt() else v.toInt()
                    return sec.coerceIn(1, 60)
                }
            }
            Regex("""length="(\d+)"""").find(rawContent)?.groupValues?.get(1)?.toIntOrNull()?.let { v ->
                if (v > 0) return v.coerceIn(1, 60)
            }
        }
        if (filePath.isNotBlank()) {
            val f = File(filePath)
            if (f.exists() && f.length() > 0L) {
                return (f.length() / 1600.0).toInt().coerceIn(1, 60)
            }
        }
        return 1
    }

    fun startRecording(context: Context): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        var recorder: AndroidMediaRecorder? = null
        return try {
            stopPlaying()
            if (_isRecording.value || androidRecorder != null) cancelRecording()

            val dir = File(ctx.filesDir, OUTGOING_VOICE_DIR).apply { if (!exists()) mkdirs() }
            val outFile = File(dir, "voice_${System.currentTimeMillis()}_${recordFileSeq.incrementAndGet()}.amr")
            currentRecordFile = outFile

            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AndroidMediaRecorder(ctx)
            } else {
                @Suppress("DEPRECATION")
                AndroidMediaRecorder()
            }
            androidRecorder = recorder

            recorder.apply {
                setAudioSource(AndroidMediaRecorder.AudioSource.MIC)
                setOutputFormat(AndroidMediaRecorder.OutputFormat.AMR_NB)
                setAudioEncoder(AndroidMediaRecorder.AudioEncoder.AMR_NB)
                setAudioSamplingRate(8000)
                setAudioEncodingBitRate(12200)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }

            recordStartTimeMs = System.currentTimeMillis()
            _isRecording.value = true
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startRecording failed: ${t.message}", t)
            if (androidRecorder == null && recorder != null) {
                runCatching { recorder.release() }
            }
            cancelRecording()
            false
        }
    }

    fun getAmplitudeLevel(): Float {
        if (!_isRecording.value) return 0f
        val amp = runCatching { androidRecorder?.maxAmplitude ?: 0 }.getOrDefault(0)
        return (amp / 14000f).coerceIn(0.08f, 1f)
    }

    fun stopRecording(): RecordedVoice? {
        if (!_isRecording.value || androidRecorder == null) return null
        return try {
            val elapsedMs = (System.currentTimeMillis() - recordStartTimeMs).coerceIn(0L, 60_000L)
            runCatching { androidRecorder?.stop() }
            runCatching { androidRecorder?.release() }
            androidRecorder = null
            _isRecording.value = false

            val file = currentRecordFile
            currentRecordFile = null
            if (file != null && file.exists() && file.length() > 0L && elapsedMs >= 500L) {
                val roundedMs = (((elapsedMs + 999L) / 1000L) * 1000L).toInt().coerceIn(1000, 60_000)
                RecordedVoice(file.absolutePath, roundedMs)
            } else {
                runCatching { file?.delete() }
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "stopRecording failed: ${t.message}", t)
            cancelRecording()
            null
        }
    }

    fun cancelRecording() {
        runCatching { if (_isRecording.value) androidRecorder?.stop() }
        runCatching { androidRecorder?.release() }
        androidRecorder = null
        _isRecording.value = false
        runCatching { currentRecordFile?.delete() }
        currentRecordFile = null
    }

    fun togglePlay(context: Context, key: String, filePath: String, onError: ((String) -> Unit)? = null) {
        if (_playingKey.value == key) {
            stopPlaying()
            return
        }
        playVoice(context, key, filePath, onError)
    }

    fun playVoice(context: Context, key: String, filePath: String, onError: ((String) -> Unit)? = null) {
        appContext = context.applicationContext
        stopPlaying()
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) {
            onError?.invoke("语音文件尚未下载完成")
            return
        }
        val sessionId = playSessionSeq.incrementAndGet()
        requestPlaybackRoute()
        _playingKey.value = key
        try {
            if (isSilkFile(file)) {
                playSilkVoice(file, key, sessionId, onError)
            } else {
                playMediaVoice(filePath, key, sessionId, onError)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "playVoice failed: ${t.message}", t)
            if (sessionId == playSessionSeq.get()) {
                runCatching { playMediaVoice(filePath, key, sessionId, onError) }.onFailure {
                    finishSession(sessionId)
                    onError?.invoke("播放失败")
                }
            }
        }
    }

    fun stopPlaying() {
        playSessionSeq.incrementAndGet()
        abandonAudioFocus()
        releaseMediaPlayer()
        _playingKey.value = null
    }

    private fun finishSession(sessionId: Long) {
        if (sessionId != playSessionSeq.get()) return
        abandonAudioFocus()
        releaseMediaPlayer()
        _playingKey.value = null
    }

    private fun abandonAudioFocus() {
        val manager = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val listener = audioFocusListener
        audioFocusListener = null
        @Suppress("DEPRECATION")
        listener?.let { runCatching { manager?.abandonAudioFocus(it) } }
    }

    private fun releaseMediaPlayer() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
    }

    fun decodeToPcm16k(filePath: String, outputPath: String): Boolean {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) return false
        return try {
            if (isSilkFile(file)) decodeSilkToPcm16k(file, File(outputPath))
            else decodeMediaToPcm16k(filePath, outputPath)
        } catch (t: Throwable) {
            Log.e(TAG, "decodeToPcm16k failed: ${t.message}", t)
            false
        }
    }

    private fun requestPlaybackRoute() {
        val manager = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            ) {
                mainHandler.post { stopPlaying() }
            }
        }
        audioFocusListener = listener
        @Suppress("DEPRECATION")
        manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        manager.mode = AudioManager.MODE_NORMAL
    }

    private fun isSilkFile(file: File): Boolean = runCatching {
        val header = ByteArray(10)
        val read = FileInputStream(file).use { it.read(header) }
        if (read >= 6) {
            val s = String(header, 0, read)
            if (s.startsWith("#!AMR")) return@runCatching false
            if (s.startsWith("#!SILK") || s.startsWith("SILK")) return@runCatching true
        }
        if (read > 0) {
            ensureSilkLib()
            val rate = synchronized(silkLock) {
                runCatching { SilkMediaRecorder.SilkGetEncSampleRate(byteArrayOf(header[0])) }.getOrDefault(0)
            }
            if (rate > 0) return@runCatching true
        }
        false
    }.getOrDefault(false)

    private fun playSilkVoice(
        file: File,
        key: String,
        sessionId: Long,
        onError: ((String) -> Unit)?,
    ) {
        ensureSilkLib()
        Thread({
            var track: AudioTrack? = null
            var decodedFrames = 0
            var failed = false
            try {
                val data = file.readBytes()
                if (data.isEmpty()) {
                    failed = true
                    return@Thread
                }
                synchronized(silkLock) {
                    if (sessionId != playSessionSeq.get()) return@Thread
                    var sampleRate = runCatching {
                        SilkMediaRecorder.SilkGetEncSampleRate(byteArrayOf(data[0]))
                    }.getOrDefault(16000)
                    if (sampleRate <= 0) sampleRate = 16000

                    SilkMediaRecorder.SilkDecUnInit()
                    var initRes = SilkMediaRecorder.SilkDecInit(sampleRate, data, data.size)
                    if (initRes < 0) {
                        sampleRate = 16000
                        initRes = SilkMediaRecorder.SilkDecInit(sampleRate, data, data.size)
                    }
                    if (initRes < 0) {
                        failed = true
                        return@Thread
                    }

                    try {
                        val minBuf = AudioTrack.getMinBufferSize(
                            sampleRate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                        ).coerceAtLeast(2048)

                        @Suppress("DEPRECATION")
                        track = AudioTrack(
                            AudioManager.STREAM_MUSIC,
                            sampleRate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            minBuf * 4,
                            AudioTrack.MODE_STREAM,
                        )
                        if (sessionId != playSessionSeq.get()) return@Thread
                        track?.play()

                        val frameSamples = (sampleRate * 20 / 1000).toShort()
                        val pcm = ByteArray(frameSamples.toInt() * 2)
                        while (sessionId == playSessionSeq.get()) {
                            val res = SilkMediaRecorder.SilkDoDec(pcm, frameSamples)
                            if (res < 0) {
                                if (decodedFrames == 0) failed = true
                                break
                            }
                            decodedFrames++
                            track?.write(pcm, 0, pcm.size)
                            if (res == 0) break
                        }
                    } finally {
                        runCatching { SilkMediaRecorder.SilkDecUnInit() }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "playSilkVoice error: ${t.message}", t)
                if (decodedFrames == 0) failed = true
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                track = null
                mainHandler.post {
                    if (sessionId != playSessionSeq.get()) return@post
                    if (failed) {
                        runCatching {
                            playMediaVoice(file.absolutePath, key, sessionId, onError)
                        }.onFailure {
                            finishSession(sessionId)
                            onError?.invoke("播放失败")
                        }
                    } else {
                        finishSession(sessionId)
                    }
                }
            }
        }, "wxce-silk-play-$sessionId").start()
    }

    private fun playMediaVoice(
        filePath: String,
        key: String,
        sessionId: Long,
        onError: ((String) -> Unit)?,
    ) {
        if (sessionId != playSessionSeq.get()) return
        val player = MediaPlayer()
        var started = false
        try {
            player.setDataSource(filePath)
            player.prepare()
            player.setOnCompletionListener {
                if (sessionId == playSessionSeq.get() && _playingKey.value == key) {
                    finishSession(sessionId)
                }
            }
            player.setOnErrorListener { _, _, _ ->
                if (sessionId == playSessionSeq.get() && _playingKey.value == key) {
                    finishSession(sessionId)
                    onError?.invoke("播放失败")
                }
                true
            }
            if (sessionId != playSessionSeq.get()) {
                return
            }
            player.start()
            mediaPlayer = player
            started = true
        } finally {
            if (!started) {
                runCatching { player.release() }
            }
        }
    }

    private fun decodeSilkToPcm16k(file: File, output: File): Boolean {
        ensureSilkLib()
        val data = file.readBytes()
        if (data.isEmpty()) return false
        synchronized(silkLock) {
            var sampleRate = runCatching {
                SilkMediaRecorder.SilkGetEncSampleRate(byteArrayOf(data[0]))
            }.getOrDefault(16000)
            if (sampleRate <= 0) sampleRate = 16000
            SilkMediaRecorder.SilkDecUnInit()
            var initRes = SilkMediaRecorder.SilkDecInit(sampleRate, data, data.size)
            if (initRes < 0) {
                sampleRate = 16000
                initRes = SilkMediaRecorder.SilkDecInit(sampleRate, data, data.size)
            }
            if (initRes < 0) return false
            return try {
                val frameSamples = sampleRate * 20 / 1000
                val pcm = ByteArray(frameSamples * 2)
                output.parentFile?.mkdirs()
                output.outputStream().use { out ->
                    while (true) {
                        val res = SilkMediaRecorder.SilkDoDec(pcm, frameSamples.toShort())
                        if (res < 0) break
                        out.write(if (sampleRate == 16000) pcm else resampleTo16k(pcm, sampleRate))
                        if (res == 0) break
                    }
                }
                output.length() > 0L
            } finally {
                runCatching { SilkMediaRecorder.SilkDecUnInit() }
            }
        }
    }

    private fun decodeMediaToPcm16k(filePath: String, outputPath: String): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var decoderStarted = false
        val output = File(outputPath).also { it.parentFile?.mkdirs() }
        try {
            extractor.setDataSource(filePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                if (candidate.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = candidate
                    break
                }
            }
            if (track < 0 || format == null) return false
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()
            decoderStarted = true

            var sourceRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                16000
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            val info = MediaCodec.BufferInfo()
            val deadlineMs = SystemClock.elapsedRealtime() + DECODE_TIMEOUT_MS
            output.outputStream().use { out ->
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (SystemClock.elapsedRealtime() > deadlineMs) {
                        Log.w(TAG, "decodeMediaToPcm16k timed out after ${DECODE_TIMEOUT_MS}ms")
                        break
                    }
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = decoder.getInputBuffer(inIdx)
                            if (buf != null) {
                                val size = extractor.readSampleData(buf, 0)
                                if (size < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                    when (val outIdx = decoder.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sourceRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        else -> if (outIdx >= 0) {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val decoded = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.get(decoded)
                                val mono = if (channels <= 1) decoded else downmixToMono(decoded, channels)
                                out.write(if (sourceRate == 16000) mono else resampleTo16k(mono, sourceRate))
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
            return output.length() > 0L
        } finally {
            if (decoderStarted) {
                runCatching { decoder?.stop() }
            }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleTo16k(input: ByteArray, sourceRate: Int): ByteArray {
        val sourceSamples = input.size / 2
        if (sourceSamples <= 0 || sourceRate <= 0) return ByteArray(0)
        val targetSamples = (sourceSamples.toLong() * 16000 / sourceRate).toInt()
        val output = ByteArray(targetSamples * 2)
        for (i in 0 until targetSamples) {
            val idx = (i.toLong() * sourceRate / 16000).toInt().coerceAtMost(sourceSamples - 1)
            output[i * 2] = input[idx * 2]
            output[i * 2 + 1] = input[idx * 2 + 1]
        }
        return output
    }

    private fun downmixToMono(input: ByteArray, channels: Int): ByteArray {
        val frames = input.size / (2 * channels)
        val output = ByteArray(frames * 2)
        for (frame in 0 until frames) {
            var sum = 0
            for (ch in 0 until channels) {
                val idx = (frame * channels + ch) * 2
                sum += (input[idx].toInt() and 0xFF) or (input[idx + 1].toInt() shl 8)
            }
            val sample = (sum / channels).toShort()
            output[frame * 2] = (sample.toInt() and 0xFF).toByte()
            output[frame * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        return output
    }
}
