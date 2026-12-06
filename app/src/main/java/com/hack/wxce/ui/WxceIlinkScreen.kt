package com.hack.wxce.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.hack.wxce.spoof.IlinkStore

private enum class IlinkField {
    PRODUCT_ID,
    KEY_VERSION,
    DEVICE_SN,
    SIGNATURE,
}

@Composable
fun WxceIlinkScreen(
    fromSettings: Boolean,
    currentCredential: IlinkStore.Credential?,
    currentSource: IlinkStore.Source,
    onDetectEnv: () -> IlinkStore.Credential?,
    onUseEnvDirect: () -> Unit,
    onSaveCredential: (IlinkStore.Credential, Boolean) -> Unit,
    onClearSaved: () -> Unit,
) {
    val ctx = LocalContext.current
    val state = rememberTransformingLazyColumnState()
    DisposableEffect(state) {
        RotaryHub.attach(state)
        onDispose { RotaryHub.detach(state) }
    }

    var productId by remember(currentCredential) {
        mutableStateOf(currentCredential?.productId?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var keyVersion by remember(currentCredential) {
        mutableStateOf(currentCredential?.keyVersion?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var deviceSn by remember(currentCredential) {
        mutableStateOf(currentCredential?.deviceSn.orEmpty())
    }
    var deviceSignature by remember(currentCredential) {
        mutableStateOf(currentCredential?.signature.orEmpty())
    }

    var activeField by remember { mutableStateOf<IlinkField?>(null) }
    var showPasteBox by remember { mutableStateOf(false) }
    var pasteDraft by remember { mutableStateOf("") }
    var usingDetectedEnv by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    val builtCredential = remember(productId, keyVersion, deviceSn, deviceSignature) {
        val pid = productId.trim().toIntOrNull() ?: 0
        val kv = keyVersion.trim().toIntOrNull() ?: 0
        IlinkStore.Credential(pid, deviceSn.trim(), deviceSignature.trim(), kv)
            .takeIf { it.isComplete() }
    }

    fun applyParsed(c: IlinkStore.Credential) {
        productId = c.productId.toString()
        keyVersion = c.keyVersion.toString()
        deviceSn = c.deviceSn
        deviceSignature = c.signature
        activeField = null
    }

    fun readClipboard(): String? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0).coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    val edgeActionLabel = when {
        !fromSettings && usingDetectedEnv -> "使用环境证书"
        !fromSettings -> "保存并继续"
        else -> "保存"
    }

    ScreenScaffold(
        scrollState = state,
        edgeButton = {
            EdgeButton(
                onClick = {
                    val cred = builtCredential ?: return@EdgeButton
                    if (!fromSettings && usingDetectedEnv) {
                        onUseEnvDirect()
                    } else {
                        val overrideEnv = fromSettings && onDetectEnv() != null
                        onSaveCredential(cred, overrideEnv)
                    }
                },
                enabled = builtCredential != null,
                buttonSize = EdgeButtonSize.Medium,
            ) {
                Text(edgeActionLabel)
            }
        },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                ListHeader {
                    Text(if (fromSettings) "iLink 证书" else "配置 iLink 证书")
                }
            }

            item {
                val baseHint = if (!fromSettings) {
                    "未检测到系统 iLink 证书，请输入并保存"
                } else {
                    "当前来源：${currentSource.label}"
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = baseHint,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    statusText?.let { msg ->
                        Spacer(Modifier.size(3.dp))
                        Text(
                            text = msg,
                            fontSize = 11.sp,
                            color = if (statusError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            item {
                FilledTonalButton(
                    onClick = {
                        val detected = onDetectEnv()
                        if (detected != null) {
                            applyParsed(detected)
                            showPasteBox = false
                            usingDetectedEnv = !fromSettings
                            statusError = false
                            statusText = if (!fromSettings) {
                                "已检测到系统环境证书，可直接点击下方使用"
                            } else {
                                "已读入系统环境证书，保存将写入手动副本"
                            }
                        } else {
                            usingDetectedEnv = false
                            statusError = true
                            statusText = "系统环境未写入 iLink 证书"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                ) {
                    Text("重新检测环境")
                }
            }

            item {
                FilledTonalButton(
                    onClick = {
                        val clip = readClipboard()
                        val parsed = clip?.let { IlinkStore.parseText(it) }
                        if (parsed != null) {
                            applyParsed(parsed)
                            showPasteBox = false
                            usingDetectedEnv = false
                            statusError = false
                            statusText = "已从剪贴板解析"
                        } else {
                            if (!clip.isNullOrBlank()) pasteDraft = clip
                            showPasteBox = !showPasteBox
                            if (showPasteBox) {
                                activeField = null
                                statusError = clip != null
                                statusText = if (clip == null) "剪贴板为空，请在下方粘贴" else "未识别剪贴板内容，可手工调整后解析"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.ContentPaste, contentDescription = null) },
                ) {
                    Text("粘贴导入（JSON / 文本）")
                }
            }

            if (showPasteBox) {
                item {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(10.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            if (pasteDraft.isEmpty()) {
                                Text(
                                    "粘贴 JSON 或 ilink_product_id=... 多行文本",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = pasteDraft,
                                onValueChange = { pasteDraft = it },
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 11.sp,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.size(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    readClipboard()?.let { pasteDraft = it }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("粘贴", fontSize = 11.sp)
                            }
                            Button(
                                onClick = {
                                    val parsed = IlinkStore.parseText(pasteDraft)
                                    if (parsed != null) {
                                        applyParsed(parsed)
                                        showPasteBox = false
                                        usingDetectedEnv = false
                                        statusError = false
                                        statusText = "已解析并填入 4 个字段"
                                    } else {
                                        statusError = true
                                        statusText = "格式无效，需包含完整 4 项"
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("解析填入", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            item {
                IlinkFieldItem(
                    label = "Product ID",
                    preview = productId.ifBlank { "未填写" },
                    expanded = activeField == IlinkField.PRODUCT_ID,
                    value = productId,
                    numericOnly = true,
                    onToggle = {
                        activeField = if (activeField == IlinkField.PRODUCT_ID) null else IlinkField.PRODUCT_ID
                        showPasteBox = false
                    },
                    onValueChange = { next ->
                        productId = next.filter(Char::isDigit)
                        usingDetectedEnv = false
                    },
                    onPaste = {
                        readClipboard()?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }?.let {
                            productId = it
                            usingDetectedEnv = false
                        }
                    },
                )
            }

            item {
                IlinkFieldItem(
                    label = "Key Version",
                    preview = keyVersion.ifBlank { "未填写" },
                    expanded = activeField == IlinkField.KEY_VERSION,
                    value = keyVersion,
                    numericOnly = true,
                    onToggle = {
                        activeField = if (activeField == IlinkField.KEY_VERSION) null else IlinkField.KEY_VERSION
                        showPasteBox = false
                    },
                    onValueChange = { next ->
                        keyVersion = next.filter(Char::isDigit)
                        usingDetectedEnv = false
                    },
                    onPaste = {
                        readClipboard()?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }?.let {
                            keyVersion = it
                            usingDetectedEnv = false
                        }
                    },
                )
            }

            item {
                IlinkFieldItem(
                    label = "Device SN",
                    preview = deviceSn.ifBlank { "未填写" },
                    expanded = activeField == IlinkField.DEVICE_SN,
                    value = deviceSn,
                    numericOnly = false,
                    onToggle = {
                        activeField = if (activeField == IlinkField.DEVICE_SN) null else IlinkField.DEVICE_SN
                        showPasteBox = false
                    },
                    onValueChange = { next ->
                        deviceSn = next
                        usingDetectedEnv = false
                    },
                    onPaste = {
                        readClipboard()?.let {
                            deviceSn = it
                            usingDetectedEnv = false
                        }
                    },
                )
            }

            item {
                val sigPreview = deviceSignature.trim().takeIf { it.isNotEmpty() }?.let {
                    IlinkStore.Credential(1, "x", it, 1).maskedSignature()
                } ?: "未填写"
                IlinkFieldItem(
                    label = "Device Signature",
                    preview = sigPreview,
                    expanded = activeField == IlinkField.SIGNATURE,
                    value = deviceSignature,
                    numericOnly = false,
                    onToggle = {
                        activeField = if (activeField == IlinkField.SIGNATURE) null else IlinkField.SIGNATURE
                        showPasteBox = false
                    },
                    onValueChange = { next ->
                        deviceSignature = next
                        usingDetectedEnv = false
                    },
                    onPaste = {
                        readClipboard()?.let {
                            deviceSignature = it
                            usingDetectedEnv = false
                        }
                    },
                )
            }

            if (fromSettings && currentSource == IlinkStore.Source.MANUAL) {
                item {
                    FilledTonalButton(
                        onClick = {
                            onClearSaved()
                            usingDetectedEnv = false
                            val env = onDetectEnv()
                            if (env != null) {
                                applyParsed(env)
                                statusError = false
                                statusText = "已清除手动证书，恢复使用系统环境"
                            } else {
                                productId = ""
                                keyVersion = ""
                                deviceSn = ""
                                deviceSignature = ""
                                statusError = false
                                statusText = "已清除手动证书"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                    ) {
                        Text("清除手动证书")
                    }
                }
            }
        }
    }
}

@Composable
private fun IlinkFieldItem(
    label: String,
    preview: String,
    expanded: Boolean,
    value: String,
    numericOnly: Boolean,
    onToggle: () -> Unit,
    onValueChange: (String) -> Unit,
    onPaste: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        FilledTonalButton(
            onClick = onToggle,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            icon = { Icon(Icons.Rounded.Key, contentDescription = null) },
            secondaryLabel = {
                Text(
                    preview,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (expanded) {
            Spacer(Modifier.size(4.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(8.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    if (value.isEmpty()) {
                        Text(
                            "输入 $label…",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (numericOnly) KeyboardType.Number else KeyboardType.Ascii,
                        ),
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.size(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FilledTonalButton(
                        onClick = onPaste,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("粘贴", fontSize = 11.sp)
                    }
                    Button(
                        onClick = onToggle,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("完成", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
