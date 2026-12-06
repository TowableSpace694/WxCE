package com.hack.wxce.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hack.wxce.audio.VoiceEngine
import com.hack.wxce.msg.WxMessageApi
import com.hack.wxce.spoof.KernelSmoke
import com.tencent.wechat.alita.interfaces.CommonUtil
import com.tencent.wechat.alita.proto.entity.AlitaCommonUtilEntity
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

object WxVoiceOps {

    private const val TAG = "WxVoiceOps"
    private const val TRANS_TIMEOUT_MS = 18_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-voice-ops").apply { isDaemon = true }
    }
    private val taskSeq = AtomicLong(1000L)

    private data class PendingTrans(
        val pcmFile: File,
        val onResult: (ok: Boolean, textOrError: String) -> Unit,
        val timeoutRunnable: Runnable,
    )

    private val pendingTransMap = ConcurrentHashMap<Long, PendingTrans>()

    @Volatile
    private var attachedCommonUtil: CommonUtil? = null

    fun attachCallback(alita: com.tencent.wechat.alita.interfaces.Context) {
        val cu = alita.commonUtil ?: return
        if (attachedCommonUtil === cu) return
        attachedCommonUtil = cu
        runCatching {
            cu.setCallback(object : CommonUtil.Callback {
                override fun onVoiceTranceComplete(
                    taskId: Long,
                    errorCode: Int,
                    errMsg: String?,
                    result: String?,
                ) {
                    val pending = pendingTransMap.remove(taskId) ?: return
                    mainHandler.removeCallbacks(pending.timeoutRunnable)
                    runCatching { pending.pcmFile.delete() }
                    val text = result?.trim().orEmpty()
                    Log.i(TAG, "onVoiceTranceComplete task=$taskId code=$errorCode len=${text.length}")
                    mainHandler.post {
                        if (errorCode == 0 && text.isNotBlank()) {
                            pending.onResult(true, text)
                        } else {
                            val reason = when {
                                errorCode == 0 && text.isBlank() -> "未识别到清晰语音"
                                !errMsg.isNullOrBlank() -> "转写失败：$errMsg"
                                else -> "转写失败 (错误码 $errorCode)"
                            }
                            pending.onResult(false, reason)
                        }
                    }
                }
            })
        }.onFailure { Log.w(TAG, "attach CommonUtil callback failed: ${it.message}") }
    }

    fun sendVoice(
        convId: String,
        filePath: String,
        durationMs: Int,
        taskIdOverride: Long = 0L,
        onDone: ((Boolean, String) -> Unit)? = null,
    ) {
        val alita = KernelSmoke.alitaContext
        val mm = alita?.messageManager
        if (mm == null) {
            mainHandler.post { onDone?.invoke(false, "内核未连接") }
            return
        }
        val f = File(filePath)
        if (!f.exists() || f.length() == 0L) {
            mainHandler.post { onDone?.invoke(false, "录音文件无效") }
            return
        }
        worker.execute {
            runCatching {
                val tid = if (taskIdOverride > 0L) {
                    taskIdOverride
                } else {
                    alita.taskManager?.createTask() ?: System.currentTimeMillis()
                }
                WxMessageApi.sendVoice(mm, convId, filePath, durationMs, taskId = tid)
            }.onSuccess {
                mainHandler.post { onDone?.invoke(true, "语音已发送") }
            }.onFailure { t ->
                mainHandler.post { onDone?.invoke(false, "发送失败：${t.message}") }
            }
        }
    }

    fun transcribeAudioFile(
        context: Context,
        audioFilePath: String,
        onResult: (ok: Boolean, textOrError: String) -> Unit,
    ) {
        val ctx = context.applicationContext
        val alita = KernelSmoke.alitaContext
        val cu = alita?.commonUtil
        if (cu == null) {
            mainHandler.post { onResult(false, "内核未连接，暂无法转文字") }
            return
        }
        attachCallback(alita)

        worker.execute {
            val pcmDir = File(ctx.cacheDir, "voice_pcm").apply { if (!exists()) mkdirs() }
            val taskId = System.currentTimeMillis() + taskSeq.incrementAndGet()
            val pcmFile = File(pcmDir, "stt_$taskId.pcm")

            val decoded = VoiceEngine.decodeToPcm16k(audioFilePath, pcmFile.absolutePath)
            if (!decoded || !pcmFile.exists() || pcmFile.length() == 0L) {
                runCatching { pcmFile.delete() }
                mainHandler.post { onResult(false, "音频解码失败，请重试") }
                return@execute
            }

            val timeoutRunnable = Runnable {
                val expired = pendingTransMap.remove(taskId) ?: return@Runnable
                runCatching { expired.pcmFile.delete() }
                expired.onResult(false, "语音转文字超时，请检查网络")
            }
            pendingTransMap[taskId] = PendingTrans(pcmFile, onResult, timeoutRunnable)
            mainHandler.postDelayed(timeoutRunnable, TRANS_TIMEOUT_MS)

            runCatching {
                cu.voiceTrance(
                    taskId,
                    pcmFile.absolutePath,
                    AlitaCommonUtilEntity.VoiceTransEncodeType.kVoiceTransEncodeTypePcm,
                )
            }.onFailure { t ->
                pendingTransMap.remove(taskId)?.let { mainHandler.removeCallbacks(it.timeoutRunnable) }
                runCatching { pcmFile.delete() }
                mainHandler.post { onResult(false, "发起转写失败：${t.message}") }
            }
        }
    }

    fun transcribeVoiceMessage(
        context: Context,
        convId: String,
        msg: UiMessage,
        onResult: (ok: Boolean, textOrError: String) -> Unit,
    ) {
        val existing = msg.voiceTransText.ifBlank { WxLocalCache.getVoiceTrans(msg.key) }
        if (existing.isNotBlank()) {
            WxRepo.updateVoiceTransText(convId, msg.key, existing)
            mainHandler.post { onResult(true, existing) }
            return
        }
        WxRepo.ensureVoiceDownloaded(convId, msg) { path ->
            if (path.isNullOrBlank()) {
                mainHandler.post { onResult(false, "语音下载失败，无法转文字") }
                return@ensureVoiceDownloaded
            }
            transcribeAudioFile(context, path) { ok, res ->
                if (ok) {
                    WxLocalCache.putVoiceTrans(context, msg.key, res)
                    WxRepo.updateVoiceTransText(convId, msg.key, res)
                }
                onResult(ok, res)
            }
        }
    }
}
