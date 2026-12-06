package com.hack.wxce.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hack.wxce.media.AvatarLoader
import com.hack.wxce.media.MediaBitmapLoader
import com.hack.wxce.media.StickerLoader
import com.hack.wxce.spoof.KernelSmoke
import com.tencent.wechat.alita.interfaces.ContactManager
import com.tencent.wechat.alita.interfaces.UserManager
import com.tencent.wechat.alita.proto.entity.AlitaContactEntity
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import com.tencent.wechat.alita.proto.entity.AlitaUnifyErrorEntity
import com.tencent.wechat.alita.proto.entity.AlitaUserEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object WxProfileOps {

    private const val TAG = "WxProfileOps"
    private val ioWorker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-profile-ops").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _contacts = MutableStateFlow<List<UiContact>>(emptyList())
    val contacts: StateFlow<List<UiContact>> = _contacts.asStateFlow()

    private val _contactsLoading = MutableStateFlow(false)
    val contactsLoading: StateFlow<Boolean> = _contactsLoading.asStateFlow()

    private val _friendRequests = MutableStateFlow<List<UiFriendRequest>>(emptyList())
    val friendRequests: StateFlow<List<UiFriendRequest>> = _friendRequests.asStateFlow()

    private val _unreadFriendRequests = MutableStateFlow(0)
    val unreadFriendRequests: StateFlow<Int> = _unreadFriendRequests.asStateFlow()

    private val _searchState = MutableStateFlow(UiFriendSearchState())
    val searchState: StateFlow<UiFriendSearchState> = _searchState.asStateFlow()

    private val _myQrState = MutableStateFlow(UiMyQrState())
    val myQrState: StateFlow<UiMyQrState> = _myQrState.asStateFlow()

    private val _storageStats = MutableStateFlow(UiStorageStats())
    val storageStats: StateFlow<UiStorageStats> = _storageStats.asStateFlow()

    private val pendingAdds = ConcurrentHashMap<Long, Pair<String, String>>()
    private val pendingAvatarCallbacks = ConcurrentHashMap<Long, (Boolean, String) -> Unit>()

    @Volatile
    private var pendingSearchTaskId: Long = 0L

    fun attachCallbacks(alita: com.tencent.wechat.alita.interfaces.Context) {
        runCatching {
            alita.contactManager?.setCallback(contactCallback)
        }.onFailure { Log.w(TAG, "set contact callback failed: ${it.message}") }

        runCatching {
            alita.userManager?.setCallback(userCallback)
        }.onFailure { Log.w(TAG, "set user callback failed: ${it.message}") }

        refreshContacts()
        refreshFriendRequests()
    }

    fun hydrateContactsFromCache(context: Context) {
        if (_contacts.value.isNotEmpty()) return
        ioWorker.execute {
            if (_contacts.value.isNotEmpty()) return@execute
            val cached = WxLocalCache.readContacts(context)
            if (cached.isNotEmpty()) {
                cached.forEach { c ->
                    if (c.avatarUrl.isNotBlank()) AvatarLoader.contactAvatarUrlMap[c.username] = c.avatarUrl
                }
                _contacts.value = cached
            }
        }
    }

    fun clearState() {
        pendingAdds.clear()
        pendingAvatarCallbacks.clear()
        pendingSearchTaskId = 0L
        _contacts.value = emptyList()
        _contactsLoading.value = false
        _friendRequests.value = emptyList()
        _unreadFriendRequests.value = 0
        _searchState.value = UiFriendSearchState()
        _myQrState.value = UiMyQrState()
    }

    fun refreshContacts() {
        val alita = KernelSmoke.alitaContext ?: return
        ioWorker.execute {
            _contactsLoading.value = true
            try {
                val list = runCatching { alita.contactManager?.contactList }.getOrNull()
                val out = mutableListOf<UiContact>()
                if (list != null) {
                    for (i in 0 until list.contactCount) {
                        val c = runCatching { list.getContact(i) }.getOrNull() ?: continue
                        val u = c.username.orEmpty()
                        if (u.isBlank() || u == "fmessage" || u.startsWith("gh_")) continue
                        val name = c.remark.orEmpty().ifBlank {
                            c.nickname.orEmpty().ifBlank { c.defaultName.orEmpty().ifBlank { u } }
                        }
                        val avatar = c.avatarUrl.orEmpty()
                        if (avatar.isNotBlank()) {
                            AvatarLoader.contactAvatarUrlMap[u] = avatar
                        }
                        out.add(
                            UiContact(
                                username = u,
                                displayName = name,
                                avatarUrl = avatar,
                                isGroup = u.endsWith("@chatroom"),
                            ),
                        )
                    }
                }
                val sorted = out.sortedWith(
                    compareByDescending<UiContact> { it.isGroup }
                        .thenBy { it.displayName.lowercase() },
                )
                if (_contacts.value != sorted) {
                    _contacts.value = sorted
                    WxLocalCache.saveContacts(null, sorted)
                }
            } finally {
                _contactsLoading.value = false
            }
        }
    }

    fun refreshFriendRequests() {
        val alita = KernelSmoke.alitaContext ?: return
        ioWorker.execute {
            val cm = alita.contactManager ?: return@execute
            runCatching {
                val summary = cm.verifyContactSummary
                if (summary != null) {
                    _unreadFriendRequests.value = summary.unreadCount
                    val items = (0 until summary.verifyContactCount).mapNotNull { idx ->
                        val v = runCatching { summary.getVerifyContact(idx) }.getOrNull() ?: return@mapNotNull null
                        toUiVerify(v)
                    }
                    if (items.isNotEmpty()) {
                        _friendRequests.value = items
                        return@execute
                    }
                }
                val list = cm.getVerifyContactList(50)
                val items = if (list != null) {
                    (0 until list.verifyContactCount).mapNotNull { idx ->
                        val v = runCatching { list.getVerifyContact(idx) }.getOrNull() ?: return@mapNotNull null
                        toUiVerify(v)
                    }
                } else emptyList()
                _friendRequests.value = items
            }.onFailure { Log.w(TAG, "refreshFriendRequests failed: ${it.message}") }
        }
    }

    private fun toUiVerify(v: AlitaContactEntity.VerifyContact): UiFriendRequest? {
        val u = v.username.orEmpty()
        if (u.isBlank()) return null
        val url = v.avatarUrl.orEmpty()
        if (url.isNotBlank()) AvatarLoader.contactAvatarUrlMap[u] = url
        return UiFriendRequest(
            username = u,
            nickname = v.nickname.orEmpty().ifBlank { u },
            content = v.content.orEmpty(),
            avatarUrl = url,
            state = v.state,
        )
    }

    fun handleFriendRequest(username: String, accept: Boolean) {
        val alita = KernelSmoke.alitaContext ?: return
        if (username.isBlank()) return
        ioWorker.execute {
            val cm = alita.contactManager ?: return@execute
            val taskId = runCatching { alita.taskManager?.createTask() ?: System.currentTimeMillis() }
                .getOrDefault(System.currentTimeMillis())
            val op = if (accept) {
                AlitaDefineEntity.ContactVerifyOpCode.kContactVerifyOpCodeAccept
            } else {
                AlitaDefineEntity.ContactVerifyOpCode.kContactVerifyOpCodeMarkRead
            }
            runCatching { cm.handleVerify(taskId, op, username) }
                .onFailure { Log.w(TAG, "handleVerify failed: ${it.message}") }
        }
    }

    fun searchFriend(keyword: String) {
        val clean = keyword.trim()
        if (clean.isEmpty()) {
            _searchState.value = UiFriendSearchState(error = "请输入微信号或手机号")
            return
        }
        val alita = KernelSmoke.alitaContext ?: run {
            _searchState.value = UiFriendSearchState(error = "内核未就绪")
            return
        }
        ioWorker.execute {
            val cm = alita.contactManager ?: return@execute
            val taskId = runCatching { alita.taskManager?.createTask() ?: System.currentTimeMillis() }
                .getOrDefault(System.currentTimeMillis())
            pendingSearchTaskId = taskId
            _searchState.value = UiFriendSearchState(loading = true)
            runCatching {
                cm.searchContact(
                    taskId,
                    clean,
                    AlitaContactEntity.SearchContactFromScene.kSearchContactFromSceneScanQrcodeNormal,
                    AlitaContactEntity.SearchContactScene.kSearchContactSceneAddFriend,
                )
            }.onFailure { t ->
                _searchState.value = UiFriendSearchState(error = "搜索失败：${t.message}")
            }
        }
    }

    fun addFriend(target: UiSearchContact, verifyMsg: String) {
        val alita = KernelSmoke.alitaContext ?: return
        if (target.username.isBlank()) return
        ioWorker.execute {
            val cm = alita.contactManager ?: return@execute
            val taskId = runCatching { alita.taskManager?.createTask() ?: System.currentTimeMillis() }
                .getOrDefault(System.currentTimeMillis())
            val cleanMsg = verifyMsg.trim().ifBlank { "你好，我想添加你为好友" }
            pendingAdds[taskId] = target.username to cleanMsg
            _searchState.update { it.copy(adding = true, error = null, notice = null) }
            runCatching {
                cm.addToContact(
                    taskId,
                    target.username,
                    AlitaDefineEntity.ContactAddScene.kContactAddSceneAddKidsGuardian,
                )
            }.onFailure { t ->
                pendingAdds.remove(taskId)
                _searchState.update { it.copy(adding = false, error = "添加失败：${t.message}") }
            }
        }
    }

    fun clearFriendSearch() {
        _searchState.value = UiFriendSearchState()
    }

    fun requestMyQrCode() {
        val alita = KernelSmoke.alitaContext ?: run {
            _myQrState.value = UiMyQrState(error = "内核未就绪")
            return
        }
        ioWorker.execute {
            val um = alita.userManager ?: return@execute
            _myQrState.value = UiMyQrState(loading = true)
            runCatching { um.getLoggedInUserQrCode(0L) }
                .onFailure { t ->
                    _myQrState.value = UiMyQrState(error = "获取二维码失败：${t.message}")
                }
        }
    }

    fun updateSelfAvatar(localPath: String, onResult: (Boolean, String) -> Unit) {
        val alita = KernelSmoke.alitaContext ?: run {
            mainHandler.post { onResult(false, "内核未就绪") }
            return
        }
        ioWorker.execute {
            val um = alita.userManager ?: run {
                mainHandler.post { onResult(false, "用户服务未就绪") }
                return@execute
            }
            val file = File(localPath)
            if (!file.exists() || file.length() <= 0L) {
                mainHandler.post { onResult(false, "图片文件无效") }
                return@execute
            }
            val taskId = runCatching { alita.taskManager?.createTask() ?: System.currentTimeMillis() }
                .getOrDefault(System.currentTimeMillis())
            pendingAvatarCallbacks[taskId] = onResult
            runCatching { um.updateLoggedInUserAvatar(taskId, localPath) }
                .onFailure { t ->
                    pendingAvatarCallbacks.remove(taskId)
                    mainHandler.post { onResult(false, "上传失败：${t.message}") }
                }
        }
    }

    fun scanStorageStats(context: Context) {
        val appCtx = context.applicationContext
        ioWorker.execute {
            val wechatBytes = dirSize(File(appCtx.filesDir, "wechat"))
            val avatarBytes = dirSize(File(appCtx.filesDir, "avatar_cache"))
            val emojiBytes = dirSize(File(appCtx.filesDir, "custom_emojis"))
            val logBytes = dirSize(File(appCtx.filesDir, "wxce-log")) + dirSize(appCtx.cacheDir)
            _storageStats.value = UiStorageStats(
                kernelBytes = wechatBytes,
                avatarBytes = avatarBytes,
                emojiBytes = emojiBytes,
                logBytes = logBytes,
            )
        }
    }

    fun cleanAllCache(context: Context, onDone: (String) -> Unit) {
        val appCtx = context.applicationContext
        ioWorker.execute {
            runCatching {
                val alita = KernelSmoke.alitaContext
                val taskId = alita?.taskManager?.createTask() ?: System.currentTimeMillis()
                alita?.application?.cleanCache(taskId, 0L)
            }
            deleteChildren(File(appCtx.filesDir, "avatar_cache"))
            deleteChildren(File(appCtx.filesDir, "wxce-log"))
            deleteChildren(File(appCtx.cacheDir, "img_thumb_cache"))
            AvatarLoader.clearCacheKeepingMappings()
            MediaBitmapLoader.clear()
            MediaBitmapLoader.clearDiskCache(appCtx)
            StickerLoader.clear()
            scanStorageStats(appCtx)
            mainHandler.post { onDone("缓存已清理") }
        }
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += if (child.isDirectory) dirSize(child) else child.length()
        }
        return total
    }

    private fun deleteChildren(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            runCatching { f.deleteRecursively() }
        }
    }

    private val contactCallback = object : ContactManager.Callback {
        override fun onContactUpdateEvent(
            op: AlitaDefineEntity.CommonOperation?,
            contact: AlitaContactEntity.Contact?,
        ) {
            refreshContacts()
        }

        override fun onInitContactsComplete(taskId: Long, errCode: Int, errMsg: String?) {
            refreshContacts()
            refreshFriendRequests()
        }

        override fun onInitContactsProgress(taskId: Long, progress: Int) = Unit

        override fun onNewVerifyEvent(
            op: AlitaDefineEntity.CommonOperation?,
            summary: AlitaContactEntity.VerifyContactSummery?,
        ) {
            if (summary != null) {
                _unreadFriendRequests.value = summary.unreadCount
                val items = (0 until summary.verifyContactCount).mapNotNull { idx ->
                    val v = runCatching { summary.getVerifyContact(idx) }.getOrNull() ?: return@mapNotNull null
                    toUiVerify(v)
                }
                _friendRequests.value = items
            } else {
                refreshFriendRequests()
            }
        }

        override fun onVerifyContactUpdateEvent(
            op: AlitaDefineEntity.CommonOperation?,
            contact: AlitaContactEntity.VerifyContact?,
        ) {
            refreshFriendRequests()
        }

        override fun onHandleVerifyComplete(taskId: Long, errCode: Int, errMsg: String?) {
            refreshFriendRequests()
            refreshContacts()
        }

        override fun onSearchContactComplete(
            taskId: Long,
            err: AlitaUnifyErrorEntity.UnifyError?,
            result: AlitaContactEntity.SearchContactItemList?,
        ) {
            if (pendingSearchTaskId != taskId) return
            pendingSearchTaskId = 0L
            if (err != null && err.errorCode != 0) {
                val msg = err.content.orEmpty().ifBlank { "未找到该用户(${err.errorCode})" }
                _searchState.value = UiFriendSearchState(error = msg)
                return
            }
            val list = mutableListOf<UiSearchContact>()
            if (result != null) {
                for (i in 0 until result.itemListCount) {
                    val item = runCatching { result.getItemList(i) }.getOrNull() ?: continue
                    val u = item.userName?.string.orEmpty()
                    if (u.isBlank()) continue
                    val nick = item.nickName?.string.orEmpty().ifBlank { u }
                    val avatar = item.smallHeadImgUrl.orEmpty().ifBlank { item.bigHeadImgUrl.orEmpty() }
                    if (avatar.isNotBlank()) AvatarLoader.contactAvatarUrlMap[u] = avatar
                    val region = listOf(item.country.orEmpty(), item.province.orEmpty(), item.city.orEmpty())
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                    list.add(
                        UiSearchContact(
                            username = u,
                            nickname = nick,
                            alias = item.alias.orEmpty(),
                            signature = item.signature.orEmpty(),
                            region = region,
                            avatarUrl = avatar,
                        ),
                    )
                }
            }
            _searchState.value = UiFriendSearchState(
                results = list,
                notice = if (list.isEmpty()) "没有找到匹配用户" else null,
            )
        }

        override fun onAddToContactComplete(
            taskId: Long,
            err: AlitaUnifyErrorEntity.UnifyError?,
            username: String?,
        ) {
            val pair = pendingAdds.remove(taskId) ?: return
            if (err != null && err.errorCode != 0) {
                val alita = KernelSmoke.alitaContext ?: run {
                    _searchState.update { it.copy(adding = false, error = "添加失败") }
                    return
                }
                ioWorker.execute {
                    val cm = alita.contactManager ?: return@execute
                    val nextTask = runCatching { alita.taskManager?.createTask() ?: System.currentTimeMillis() }
                        .getOrDefault(System.currentTimeMillis())
                    pendingAdds[nextTask] = pair
                    runCatching {
                        cm.sendAddContactRequest(
                            nextTask,
                            pair.first,
                            AlitaDefineEntity.ContactAddScene.kContactAddSceneAddKidsGuardian,
                            pair.second,
                        )
                    }.onFailure { t ->
                        pendingAdds.remove(nextTask)
                        _searchState.update { it.copy(adding = false, error = "发送申请失败：${t.message}") }
                    }
                }
                return
            }
            refreshContacts()
            _searchState.update { it.copy(adding = false, notice = "已添加为好友") }
        }

        override fun onSendAddContactRequestComplete(taskId: Long, err: AlitaUnifyErrorEntity.UnifyError?) {
            pendingAdds.remove(taskId)
            if (err != null && err.errorCode != 0) {
                val msg = err.content.orEmpty().ifBlank { "申请发送失败(${err.errorCode})" }
                _searchState.update { it.copy(adding = false, error = msg) }
            } else {
                refreshContacts()
                _searchState.update { it.copy(adding = false, notice = "好友申请已发送") }
            }
        }

        override fun onBatchUpdateContactComplete(t: Long, c: Int, m: String?) = Unit
        override fun onDeleteContactComplete(t: Long, c: Int, m: String?) { refreshContacts() }
        override fun onRemarkContactComplete(t: Long, c: Int, m: String?) { refreshContacts() }
        override fun onSetContactFavourComplete(t: Long, c: Int, m: String?) = Unit
        override fun onSetContactMuteComplete(t: Long, c: Int, m: String?) = Unit
        override fun onSetContactOnTopComplete(t: Long, c: Int, m: String?) = Unit
        override fun onUpdateContactComplete(t: Long, c: Int, m: String?) { refreshContacts() }
    }

    private val userCallback = object : UserManager.Callback {
        override fun onGetLoggedInUserQrCodeComplete(
            taskId: Long,
            errCode: Int,
            errMsg: String?,
            filePath: String?,
        ) {
            if (errCode != 0 || filePath.isNullOrBlank()) {
                _myQrState.value = UiMyQrState(error = errMsg.orEmpty().ifBlank { "获取二维码失败($errCode)" })
            } else {
                MediaBitmapLoader.evictPath(filePath)
                _myQrState.value = UiMyQrState(path = filePath)
            }
        }

        override fun onUpdateLoggedInUserAvatarComplete(taskId: Long, err: AlitaUnifyErrorEntity.UnifyError?) {
            val cb = pendingAvatarCallbacks.remove(taskId)
            val ok = err == null || err.errorCode == 0
            if (ok) {
                val self = WxRepo.selfUsername.value
                if (self.isNotBlank()) AvatarLoader.notifyAvatarReady(self, evictOld = true)
            }
            val msg = if (ok) "头像已更新" else (err?.content.orEmpty().ifBlank { "更新头像失败" })
            cb?.let { mainHandler.post { it(ok, msg) } }
        }

        override fun onLoggedInUserProfileUpdateEvent(profile: AlitaUserEntity.UserProfile?) = Unit
        override fun onUpdateLoggedInUserProfileComplete(t: Long, c: Int, m: String?) = Unit
        override fun onUserUpdateEvent(op: AlitaDefineEntity.CommonOperation?, user: AlitaUserEntity.User?) = Unit
    }
}
