package com.hack.wxce.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object WxLocalCache {

    private const val TAG = "WxLocalCache"
    private const val DIR_NAME = "wxce_cache"
    private const val FILE_SESSION = "session_snapshot.json"
    private const val FILE_CONVS = "conversations_snapshot.json"
    private const val FILE_CONTACTS = "contacts_snapshot.json"
    private const val FILE_EMOJIS = "emojis_snapshot.json"
    private const val FILE_VOICE_TRANS = "voice_trans_cache.json"
    private const val MAX_CACHED_CONVS = 80
    private const val MAX_MSG_FILES = 12
    private const val MAX_MSGS_PER_CONV = 40
    private const val MAX_VOICE_TRANS = 300
    private const val WRITE_DEBOUNCE_MS = 600L

    data class SessionSnapshot(
        val loggedIn: Boolean = false,
        val username: String = "",
        val nickname: String = "",
        val avatarUrl: String = "",
        val savedAtMs: Long = 0L,
    )

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-cache-io").apply { isDaemon = true }
    }
    private val debounceHandler = Handler(Looper.getMainLooper())
    private val convDebounceLock = Any()
    private var pendingConvsRunnable: Runnable? = null
    private val pendingMsgRunnables = ConcurrentHashMap<String, Runnable>()
    private val sessionEpoch = AtomicLong(0L)
    private val convMsgEpochs = ConcurrentHashMap<String, AtomicLong>()
    private val initialized = AtomicBoolean(false)
    private val fileLocks = ConcurrentHashMap<String, Any>()
    private val voiceTransLock = Any()

    @Volatile
    private var cacheDir: File? = null

    private val voiceTransMap = object : LinkedHashMap<String, String>(MAX_VOICE_TRANS + 16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_VOICE_TRANS
    }
    private val topOverrideMap = ConcurrentHashMap<String, Boolean>()
    private val muteOverrideMap = ConcurrentHashMap<String, Boolean>()

    private fun convEpochFor(convId: String): AtomicLong =
        convMsgEpochs.getOrPut(convId) { AtomicLong(0L) }

    private fun lockFor(file: File): Any =
        fileLocks.getOrPut(file.absolutePath) { Any() }

    private fun readTextLocked(file: File): String? = synchronized(lockFor(file)) {
        if (!file.exists()) return null
        runCatching { file.readText() }.getOrNull()
    }

    fun init(context: Context) {
        val dir = ensureDir(context) ?: return
        if (!initialized.compareAndSet(false, true)) return
        val epoch = sessionEpoch.get()
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            loadVoiceTransCache(dir, epoch)
        }
    }

    private fun ensureDir(context: Context? = null): File? {
        cacheDir?.let { return it }
        val ctx = context?.applicationContext ?: return null
        return File(ctx.filesDir, DIR_NAME).apply {
            if (!exists()) mkdirs()
            cacheDir = this
        }
    }

    fun readSession(context: Context): SessionSnapshot {
        val dir = ensureDir(context) ?: return SessionSnapshot()
        val f = File(dir, FILE_SESSION)
        val raw = readTextLocked(f) ?: return SessionSnapshot()
        return runCatching {
            val j = JSONObject(raw)
            SessionSnapshot(
                loggedIn = j.optBoolean("loggedIn", false),
                username = j.optString("username", ""),
                nickname = j.optString("nickname", ""),
                avatarUrl = j.optString("avatarUrl", ""),
                savedAtMs = j.optLong("savedAtMs", 0L),
            )
        }.getOrDefault(SessionSnapshot())
    }

    fun saveSession(context: Context?, snapshot: SessionSnapshot) {
        val dir = ensureDir(context) ?: return
        val epoch = sessionEpoch.get()
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            val j = JSONObject().apply {
                put("loggedIn", snapshot.loggedIn)
                put("username", snapshot.username)
                put("nickname", snapshot.nickname)
                put("avatarUrl", snapshot.avatarUrl)
                put("savedAtMs", System.currentTimeMillis())
            }
            writeAtomic(File(dir, FILE_SESSION), j.toString())
        }
    }

    fun clearSessionAndConversations(context: Context?) {
        val epoch = sessionEpoch.incrementAndGet()
        convMsgEpochs.values.forEach { it.incrementAndGet() }
        synchronized(convDebounceLock) {
            pendingConvsRunnable?.let { debounceHandler.removeCallbacks(it) }
            pendingConvsRunnable = null
        }
        pendingMsgRunnables.keys.toList().forEach { key ->
            pendingMsgRunnables.remove(key)?.let { debounceHandler.removeCallbacks(it) }
        }
        val dir = ensureDir(context) ?: return
        synchronized(voiceTransLock) {
            voiceTransMap.clear()
        }
        topOverrideMap.clear()
        muteOverrideMap.clear()
        val sessionFile = File(dir, FILE_SESSION)
        synchronized(lockFor(sessionFile)) {
            runCatching { sessionFile.delete() }
            runCatching { File(dir, "$FILE_SESSION.tmp").delete() }
        }
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            runCatching {
                dir.listFiles()?.forEach { f ->
                    synchronized(lockFor(f)) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    fun readConversations(context: Context): List<UiConversation> {
        val dir = ensureDir(context) ?: return emptyList()
        val f = File(dir, FILE_CONVS)
        val raw = readTextLocked(f) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    if (id.isBlank()) continue
                    add(
                        UiConversation(
                            id = id,
                            name = o.optString("name", id),
                            lastText = o.optString("lastText", ""),
                            lastTimeSec = o.optLong("lastTimeSec", 0L),
                            unread = o.optInt("unread", 0),
                            avatarUrl = o.optString("avatarUrl", ""),
                            isTop = o.optBoolean("isTop", false),
                            isMute = o.optBoolean("isMute", false),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveConversations(context: Context?, list: List<UiConversation>) {
        val dir = ensureDir(context) ?: return
        val snapshot = list.take(MAX_CACHED_CONVS)
        val epoch = sessionEpoch.get()
        val task = object : Runnable {
            override fun run() {
                synchronized(convDebounceLock) {
                    if (pendingConvsRunnable === this) pendingConvsRunnable = null
                }
                if (epoch != sessionEpoch.get()) return
                io.execute {
                    if (epoch != sessionEpoch.get()) return@execute
                    val arr = JSONArray()
                    for (c in snapshot) {
                        arr.put(
                            JSONObject().apply {
                                put("id", c.id)
                                put("name", c.name)
                                put("lastText", c.lastText)
                                put("lastTimeSec", c.lastTimeSec)
                                put("unread", c.unread)
                                put("avatarUrl", c.avatarUrl)
                                put("isTop", c.isTop)
                                put("isMute", c.isMute)
                            },
                        )
                    }
                    writeAtomic(File(dir, FILE_CONVS), arr.toString())
                }
            }
        }
        synchronized(convDebounceLock) {
            pendingConvsRunnable?.let { debounceHandler.removeCallbacks(it) }
            pendingConvsRunnable = task
        }
        debounceHandler.postDelayed(task, WRITE_DEBOUNCE_MS)
    }

    fun readContacts(context: Context?): List<UiContact> {
        val dir = ensureDir(context) ?: return emptyList()
        val f = File(dir, FILE_CONTACTS)
        val raw = readTextLocked(f) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("username", "")
                    if (u.isBlank()) continue
                    add(
                        UiContact(
                            username = u,
                            displayName = o.optString("displayName", u),
                            avatarUrl = o.optString("avatarUrl", ""),
                            isGroup = o.optBoolean("isGroup", u.endsWith("@chatroom")),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveContacts(context: Context?, contacts: List<UiContact>) {
        val dir = ensureDir(context) ?: return
        val snapshot = contacts.toList()
        val epoch = sessionEpoch.get()
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            val arr = JSONArray()
            for (c in snapshot) {
                arr.put(
                    JSONObject().apply {
                        put("username", c.username)
                        put("displayName", c.displayName)
                        put("avatarUrl", c.avatarUrl)
                        put("isGroup", c.isGroup)
                    },
                )
            }
            writeAtomic(File(dir, FILE_CONTACTS), arr.toString())
        }
    }

    fun readCustomEmojis(context: Context?): List<CustomEmojiItem> {
        val dir = ensureDir(context) ?: return emptyList()
        val f = File(dir, FILE_EMOJIS)
        val raw = readTextLocked(f) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val md5 = o.optString("md5", "")
                    if (md5.isBlank()) continue
                    add(
                        CustomEmojiItem(
                            md5 = md5,
                            thumbPath = o.optString("thumbPath", ""),
                            path = o.optString("path", ""),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveCustomEmojis(context: Context?, list: List<CustomEmojiItem>) {
        val dir = ensureDir(context) ?: return
        val snapshot = list.take(200)
        val epoch = sessionEpoch.get()
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            val arr = JSONArray()
            for (e in snapshot) {
                arr.put(
                    JSONObject().apply {
                        put("md5", e.md5)
                        put("thumbPath", e.thumbPath)
                        put("path", e.path)
                    },
                )
            }
            writeAtomic(File(dir, FILE_EMOJIS), arr.toString())
        }
    }

    fun readMessages(context: Context?, convId: String): List<UiMessage> {
        val dir = ensureDir(context) ?: return emptyList()
        val f = File(dir, msgFileName(convId))
        val raw = readTextLocked(f) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val key = o.optString("key", "")
                    if (key.isBlank()) continue
                    val cachedTrans = getVoiceTrans(key)
                    val trans = o.optString("voiceTransText", "").ifBlank { cachedTrans }
                    add(
                        UiMessage(
                            key = key,
                            msgId = o.optLong("msgId", 0L),
                            svrId = o.optLong("svrId", 0L),
                            localId = o.optLong("localId", 0L),
                            conversationId = o.optString("conversationId", convId),
                            fromUsername = o.optString("fromUsername", ""),
                            senderName = o.optString("senderName", ""),
                            mine = o.optBoolean("mine", false),
                            text = o.optString("text", ""),
                            quotePreview = o.optString("quotePreview", "").ifBlank { null },
                            isPlaceholder = o.optBoolean("isPlaceholder", false),
                            isRecalled = o.optBoolean("isRecalled", false),
                            msgType = o.optInt("msgType", 1),
                            createTimeSec = o.optLong("createTimeSec", 0L),
                            imagePath = o.optString("imagePath", ""),
                            emojiMd5 = o.optString("emojiMd5", ""),
                            avatarUrl = o.optString("avatarUrl", ""),
                            voicePath = o.optString("voicePath", ""),
                            voiceDurationSec = o.optInt("voiceDurationSec", 0),
                            voiceTransText = trans,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveMessages(context: Context?, convId: String, messages: List<UiMessage>) {
        val dir = ensureDir(context) ?: return
        val snapshot = messages.takeLast(MAX_MSGS_PER_CONV)
        val epoch = sessionEpoch.get()
        val convEpoch = convEpochFor(convId).get()
        val task = object : Runnable {
            override fun run() {
                pendingMsgRunnables.remove(convId, this)
                if (epoch != sessionEpoch.get() || convEpoch != convEpochFor(convId).get()) return
                io.execute {
                    if (epoch != sessionEpoch.get() || convEpoch != convEpochFor(convId).get()) return@execute
                    val arr = JSONArray()
                    for (m in snapshot) {
                        arr.put(
                            JSONObject().apply {
                                put("key", m.key)
                                put("msgId", m.msgId)
                                put("svrId", m.svrId)
                                put("localId", m.localId)
                                put("conversationId", m.conversationId)
                                put("fromUsername", m.fromUsername)
                                put("senderName", m.senderName)
                                put("mine", m.mine)
                                put("text", m.text)
                                put("quotePreview", m.quotePreview.orEmpty())
                                put("isPlaceholder", m.isPlaceholder)
                                put("isRecalled", m.isRecalled)
                                put("msgType", m.msgType)
                                put("createTimeSec", m.createTimeSec)
                                put("imagePath", m.imagePath)
                                put("emojiMd5", m.emojiMd5)
                                put("avatarUrl", m.avatarUrl)
                                put("voicePath", m.voicePath)
                                put("voiceDurationSec", m.voiceDurationSec)
                                put("voiceTransText", m.voiceTransText)
                            },
                        )
                    }
                    writeAtomic(File(dir, msgFileName(convId)), arr.toString())
                    pruneOldMsgFiles(dir)
                }
            }
        }
        val prev = pendingMsgRunnables.put(convId, task)
        prev?.let { debounceHandler.removeCallbacks(it) }
        debounceHandler.postDelayed(task, WRITE_DEBOUNCE_MS)
    }

    fun clearMessages(context: Context?, convId: String) {
        val epoch = sessionEpoch.get()
        val convEpoch = convEpochFor(convId).incrementAndGet()
        pendingMsgRunnables.remove(convId)?.let { debounceHandler.removeCallbacks(it) }
        val dir = ensureDir(context) ?: return
        io.execute {
            if (epoch != sessionEpoch.get() || convEpoch != convEpochFor(convId).get()) return@execute
            val target = File(dir, msgFileName(convId))
            synchronized(lockFor(target)) {
                runCatching { target.delete() }
                runCatching { File(target.parentFile, "${target.name}.tmp").delete() }
            }
        }
    }

    fun getVoiceTrans(msgKey: String): String = synchronized(voiceTransLock) {
        voiceTransMap[msgKey].orEmpty()
    }

    fun putVoiceTrans(context: Context?, msgKey: String, text: String) {
        if (msgKey.isBlank() || text.isBlank()) return
        val epoch = sessionEpoch.get()
        synchronized(voiceTransLock) {
            if (epoch != sessionEpoch.get()) return
            voiceTransMap[msgKey] = text
        }
        val dir = ensureDir(context) ?: return
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            persistVoiceTrans(dir, epoch)
        }
    }

    fun migrateVoiceTrans(context: Context?, oldKey: String, newKey: String) {
        if (oldKey.isBlank() || newKey.isBlank() || oldKey == newKey) return
        val epoch = sessionEpoch.get()
        val moved = synchronized(voiceTransLock) {
            if (epoch != sessionEpoch.get()) return
            val existing = voiceTransMap.remove(oldKey) ?: return
            if (!voiceTransMap.containsKey(newKey)) {
                voiceTransMap[newKey] = existing
            }
            true
        }
        if (!moved) return
        val dir = ensureDir(context) ?: return
        io.execute {
            if (epoch != sessionEpoch.get()) return@execute
            persistVoiceTrans(dir, epoch)
        }
    }

    private fun persistVoiceTrans(dir: File, epoch: Long) {
        val jsonStr = synchronized(voiceTransLock) {
            if (epoch != sessionEpoch.get()) return
            JSONObject().apply {
                for ((k, v) in voiceTransMap) put(k, v)
            }.toString()
        }
        writeAtomic(File(dir, FILE_VOICE_TRANS), jsonStr)
    }

    fun getTopOverride(convId: String): Boolean? = topOverrideMap[convId]
    fun setTopOverride(convId: String, top: Boolean) { topOverrideMap[convId] = top }
    fun getMuteOverride(convId: String): Boolean? = muteOverrideMap[convId]
    fun setMuteOverride(convId: String, mute: Boolean) { muteOverrideMap[convId] = mute }

    private fun loadVoiceTransCache(dir: File, epoch: Long) {
        val f = File(dir, FILE_VOICE_TRANS)
        val raw = readTextLocked(f) ?: return
        runCatching {
            val j = JSONObject(raw)
            synchronized(voiceTransLock) {
                if (epoch != sessionEpoch.get()) return
                val it = j.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = j.optString(k, "")
                    if (v.isNotBlank() && !voiceTransMap.containsKey(k)) {
                        voiceTransMap[k] = v
                    }
                }
            }
        }
    }

    private fun pruneOldMsgFiles(dir: File) {
        val files = dir.listFiles { _, name -> name.startsWith("msgs_") && name.endsWith(".json") }
            ?: return
        if (files.size <= MAX_MSG_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_MSG_FILES)
            .forEach { f ->
                synchronized(lockFor(f)) {
                    runCatching { f.delete() }
                }
            }
    }

    private fun msgFileName(convId: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(convId.toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }.take(16)
        return "msgs_$hex.json"
    }

    private fun writeAtomic(target: File, content: String) {
        synchronized(lockFor(target)) {
            val parent = target.parentFile ?: return
            if (!parent.exists()) parent.mkdirs()
            val tmp = File(parent, "${target.name}.tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                if (!tmp.renameTo(target)) {
                    if (target.exists()) {
                        val bak = File(parent, "${target.name}.bak")
                        runCatching { bak.delete() }
                        if (target.renameTo(bak)) {
                            if (tmp.renameTo(target)) {
                                runCatching { bak.delete() }
                            } else {
                                bak.renameTo(target)
                                runCatching { tmp.delete() }
                                Log.w(TAG, "writeAtomic ${target.name}: rename failed, restored original")
                            }
                        } else {
                            runCatching { tmp.delete() }
                            Log.w(TAG, "writeAtomic ${target.name}: backup rename failed, kept original")
                        }
                    } else {
                        runCatching { tmp.delete() }
                        Log.w(TAG, "writeAtomic ${target.name}: renameTo failed")
                    }
                }
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                Log.w(TAG, "writeAtomic ${target.name} failed: ${t.message}")
            }
        }
    }
}
