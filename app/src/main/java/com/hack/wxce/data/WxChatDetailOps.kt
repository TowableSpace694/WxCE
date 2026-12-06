package com.hack.wxce.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hack.wxce.media.AvatarLoader
import com.hack.wxce.spoof.KernelSmoke
import com.tencent.wechat.alita.interfaces.ChatRoomManager
import com.tencent.wechat.alita.proto.entity.AlitaChatRoomEntity
import com.tencent.wechat.alita.proto.entity.AlitaContactEntity
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

object WxChatDetailOps {

    private const val TAG = "WxChatDetailOps"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-detail-ops").apply { isDaemon = true }
    }

    private val _detail = MutableStateFlow<UiChatDetail?>(null)
    val detail: StateFlow<UiChatDetail?> = _detail.asStateFlow()

    @Volatile
    private var watchingId: String = ""

    @Volatile
    private var attachedRoomMgr: ChatRoomManager? = null

    @Volatile
    private var pendingQuitCallback: ((Boolean, String) -> Unit)? = null

    fun attachCallback(alita: com.tencent.wechat.alita.interfaces.Context) {
        val crm = alita.chatRoomManager ?: return
        if (attachedRoomMgr === crm) return
        attachedRoomMgr = crm
        runCatching {
            crm.setCallback(object : ChatRoomManager.Callback {
                override fun onUpdateChatRoomDetailComplete(
                    taskId: Long,
                    code: Int,
                    msg: String?,
                    roomId: String?,
                    detail: AlitaChatRoomEntity.ChatRoomDetail?,
                ) {
                    if (!roomId.isNullOrBlank() && roomId == watchingId) {
                        loadDetail(roomId, triggerRemote = false)
                    }
                }

                override fun onUpdateChatRoomMemberComplete(
                    taskId: Long,
                    code: Int,
                    msg: String?,
                    roomId: String?,
                    members: AlitaChatRoomEntity.ChatRoomMemberList?,
                ) {
                    if (!roomId.isNullOrBlank() && roomId == watchingId) {
                        loadDetail(roomId, triggerRemote = false)
                    }
                }

                override fun onQuitChatRoomComplete(
                    taskId: Long,
                    code: Int,
                    msg: String?,
                    roomId: String?,
                ) {
                    val cb = pendingQuitCallback
                    pendingQuitCallback = null
                    mainHandler.post {
                        if (code == 0) {
                            cb?.invoke(true, "已退出群聊")
                        } else {
                            cb?.invoke(false, msg?.ifBlank { null } ?: "退群失败 ($code)")
                        }
                    }
                }

                override fun onSetRoomMuteStatusComplete(taskId: Long, code: Int, msg: String?) {
                    val id = watchingId
                    if (id.isNotBlank()) loadDetail(id, triggerRemote = false)
                }

                override fun onAddRoomMemberComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onChatRoomVersionUpdateEvent(roomId: String?, a: Int, b: Int) = Unit
                override fun onCreateChatRoomComplete(
                    taskId: Long,
                    code: Int,
                    msg: String?,
                    roomId: String?,
                    list: AlitaChatRoomEntity.UnverifyMemberList?,
                ) = Unit
                override fun onDeleteRoomMemberComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onInviteRoomMemberComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onSetDisplayNameVisibilityComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onSetRoomAnnouncementComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onSetRoomInContactComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onSetRoomNickNameComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onSetSelfDisplayNameComplete(taskId: Long, code: Int, msg: String?) = Unit
                override fun onUpdateMemberContactComplete(
                    taskId: Long,
                    code: Int,
                    msg: String?,
                    contact: AlitaContactEntity.Contact?,
                ) = Unit
            })
        }.onFailure { Log.w(TAG, "attach ChatRoomManager callback failed: ${it.message}") }
    }

    fun loadDetail(convId: String, triggerRemote: Boolean = true) {
        if (convId.isBlank()) return
        watchingId = convId
        val isGroup = convId.endsWith("@chatroom")
        val existing = _detail.value
        if (existing == null || existing.id != convId) {
            val cachedConv = WxRepo.conversations.value.firstOrNull { it.id == convId }
            _detail.value = UiChatDetail(
                id = convId,
                isGroup = isGroup,
                displayName = cachedConv?.name ?: convId,
                avatarUrl = cachedConv?.avatarUrl.orEmpty(),
                isTop = WxLocalCache.getTopOverride(convId) ?: cachedConv?.isTop ?: false,
                isMute = WxLocalCache.getMuteOverride(convId) ?: cachedConv?.isMute ?: false,
                loading = triggerRemote,
            )
        }
        worker.execute {
            if (watchingId != convId) return@execute
            val alita = KernelSmoke.alitaContext ?: run {
                if (watchingId == convId) {
                    _detail.value = _detail.value?.takeIf { it.id == convId }?.copy(loading = false)
                }
                return@execute
            }
            attachCallback(alita)

            val contact = runCatching { alita.contactManager?.getContact(convId) }.getOrNull()
            val conv = runCatching { alita.conversationManager?.getConversation(convId) }.getOrNull()
            val rawFlag = (conv?.flag ?: 0) or (contact?.flag ?: 0)
            val flagTop = (rawFlag and AlitaDefineEntity.ContactFlag.kContactFlagTop_VALUE) != 0
            val flagMute = (rawFlag and AlitaDefineEntity.ContactFlag.kContactFlagMute_VALUE) != 0
            val isTop = WxLocalCache.getTopOverride(convId) ?: flagTop
            val isMute = WxLocalCache.getMuteOverride(convId) ?: flagMute

            val avatarUrl = contact?.avatarUrl.orEmpty()
                .ifBlank { contact?.hdAvatarUrl.orEmpty() }
                .ifBlank { AvatarLoader.contactAvatarUrlMap[convId].orEmpty() }
            if (avatarUrl.isNotBlank()) AvatarLoader.contactAvatarUrlMap[convId] = avatarUrl

            if (isGroup) {
                val roomDetail = runCatching { alita.chatRoomManager?.getChatRoomDetail(convId) }.getOrNull()
                val memberList = runCatching { alita.chatRoomManager?.getChatRoomMemberList(convId) }.getOrNull()
                val owner = roomDetail?.owner.orEmpty()
                val members = mutableListOf<UiChatMember>()
                if (memberList != null) {
                    val count = memberList.chatroomMemberCount
                    for (i in 0 until count) {
                        val m = runCatching { memberList.getChatroomMember(i) }.getOrNull() ?: continue
                        val u = m.username.orEmpty()
                        if (u.isBlank()) continue
                        val mAvatar = m.avatarUrl.orEmpty().ifBlank { m.hdAvatarUrl.orEmpty() }
                        if (mAvatar.isNotBlank()) AvatarLoader.contactAvatarUrlMap[u] = mAvatar
                        val name = m.displayName.orEmpty()
                            .ifBlank { m.nickName.orEmpty() }
                            .ifBlank { u }
                        members.add(
                            UiChatMember(
                                username = u,
                                displayName = name,
                                avatarUrl = mAvatar,
                                isOwner = owner.isNotBlank() && u == owner,
                            ),
                        )
                    }
                }
                val displayName = roomDetail?.remarkname.orEmpty()
                    .ifBlank { roomDetail?.nickName.orEmpty() }
                    .ifBlank { contact?.remark.orEmpty() }
                    .ifBlank { contact?.nickname.orEmpty() }
                    .ifBlank { WxRepo.conversations.value.firstOrNull { it.id == convId }?.name.orEmpty() }
                    .ifBlank { "群聊" }

                if (watchingId != convId) return@execute
                _detail.value = UiChatDetail(
                    id = convId,
                    isGroup = true,
                    displayName = displayName,
                    nickname = roomDetail?.nickName.orEmpty(),
                    remark = roomDetail?.remarkname.orEmpty(),
                    avatarUrl = avatarUrl,
                    isTop = isTop,
                    isMute = isMute,
                    announcement = roomDetail?.announcement.orEmpty(),
                    ownerUsername = owner,
                    memberCount = members.size,
                    members = members,
                    loading = false,
                )

                if (triggerRemote && watchingId == convId) {
                    val now = System.currentTimeMillis()
                    runCatching { alita.chatRoomManager?.updateChatRoomDetail(now, convId) }
                    runCatching { alita.chatRoomManager?.updateChatRoomMember(now + 1, convId) }
                }
            } else {
                val remark = contact?.remark.orEmpty()
                val nick = contact?.nickname.orEmpty()
                val displayName = remark.ifBlank { nick }
                    .ifBlank { contact?.defaultName.orEmpty() }
                    .ifBlank { WxRepo.conversations.value.firstOrNull { it.id == convId }?.name.orEmpty() }
                    .ifBlank { convId }
                val region = listOf(
                    contact?.country.orEmpty(),
                    contact?.province.orEmpty(),
                    contact?.city.orEmpty(),
                ).filter { it.isNotBlank() }.joinToString(" ")

                if (watchingId != convId) return@execute
                _detail.value = UiChatDetail(
                    id = convId,
                    isGroup = false,
                    displayName = displayName,
                    nickname = nick,
                    remark = remark,
                    alias = contact?.alias.orEmpty(),
                    signature = contact?.signature.orEmpty(),
                    region = region,
                    avatarUrl = avatarUrl,
                    isTop = isTop,
                    isMute = isMute,
                    loading = false,
                )

                if (triggerRemote && watchingId == convId) {
                    runCatching { alita.contactManager?.updateContact(System.currentTimeMillis(), convId) }
                }
            }
        }
    }

    fun setTop(convId: String, onTop: Boolean) {
        WxLocalCache.setTopOverride(convId, onTop)
        _detail.value = _detail.value?.takeIf { it.id == convId }?.copy(isTop = onTop)
        WxRepo.updateConversationFlags(convId, isTop = onTop)
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val taskId = System.currentTimeMillis()
            if (convId.endsWith("@chatroom")) {
                runCatching {
                    val flag = if (onTop) {
                        AlitaDefineEntity.ContactFlag.kContactFlagTop
                    } else {
                        AlitaDefineEntity.ContactFlag.kContactFlagNone
                    }
                    alita.conversationManager?.setConversationFlags(convId, flag)
                }
                runCatching { alita.contactManager?.setContactOnTop(taskId, convId, onTop) }
            } else {
                runCatching { alita.contactManager?.setContactOnTop(taskId, convId, onTop) }
            }
        }
    }

    fun setMute(convId: String, mute: Boolean) {
        WxLocalCache.setMuteOverride(convId, mute)
        _detail.value = _detail.value?.takeIf { it.id == convId }?.copy(isMute = mute)
        WxRepo.updateConversationFlags(convId, isMute = mute)
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val taskId = System.currentTimeMillis()
            if (convId.endsWith("@chatroom")) {
                runCatching { alita.chatRoomManager?.setRoomMuteStatus(taskId, convId, mute) }
            } else {
                runCatching { alita.contactManager?.setContactMute(taskId, convId, mute) }
            }
        }
    }

    fun setRemark(username: String, remark: String, onDone: (Boolean, String) -> Unit) {
        val clean = remark.trim()
        worker.execute {
            val alita = KernelSmoke.alitaContext
            if (alita == null) {
                mainHandler.post { onDone(false, "内核未连接") }
                return@execute
            }
            runCatching {
                alita.contactManager?.remarkContact(System.currentTimeMillis(), username, clean)
            }.onSuccess {
                _detail.value = _detail.value?.takeIf { it.id == username }?.copy(
                    remark = clean,
                    displayName = clean.ifBlank { _detail.value?.nickname.orEmpty().ifBlank { username } },
                )
                WxRepo.updateDisplayNameCache(username, clean)
                mainHandler.post { onDone(true, if (clean.isBlank()) "已清除备注" else "备注已保存") }
            }.onFailure { t ->
                mainHandler.post { onDone(false, "修改备注失败：${t.message}") }
            }
        }
    }

    fun clearHistory(context: Context, convId: String, onDone: (Boolean, String) -> Unit) {
        worker.execute {
            val alita = KernelSmoke.alitaContext
            runCatching { alita?.messageManager?.deleteMessage(convId) }
            WxRepo.clearConversationMessages(context, convId)
            mainHandler.post { onDone(true, "已清空聊天记录") }
        }
    }

    fun quitGroup(context: Context, roomId: String, onDone: (Boolean, String) -> Unit) {
        worker.execute {
            val alita = KernelSmoke.alitaContext
            val crm = alita?.chatRoomManager
            if (crm == null) {
                mainHandler.post { onDone(false, "内核未连接") }
                return@execute
            }
            attachCallback(alita)
            pendingQuitCallback = { ok, msg ->
                if (ok) {
                    runCatching { alita.conversationManager?.deleteConversation(roomId, true) }
                    WxRepo.removeConversationLocal(context, roomId)
                }
                onDone(ok, msg)
            }
            runCatching {
                crm.quitChatRoom(System.currentTimeMillis(), roomId)
            }.onFailure { t ->
                pendingQuitCallback = null
                mainHandler.post { onDone(false, "退群失败：${t.message}") }
            }
        }
    }

    fun deleteFriend(context: Context, username: String, onDone: (Boolean, String) -> Unit) {
        worker.execute {
            val alita = KernelSmoke.alitaContext
            val cm = alita?.contactManager
            if (cm == null) {
                mainHandler.post { onDone(false, "内核未连接") }
                return@execute
            }
            runCatching {
                cm.deleteContact(System.currentTimeMillis(), username)
                alita.conversationManager?.deleteConversation(username, true)
                WxRepo.removeConversationLocal(context, username)
                WxProfileOps.refreshContacts()
            }.onSuccess {
                mainHandler.post { onDone(true, "已删除联系人") }
            }.onFailure { t ->
                mainHandler.post { onDone(false, "删除失败：${t.message}") }
            }
        }
    }
}
