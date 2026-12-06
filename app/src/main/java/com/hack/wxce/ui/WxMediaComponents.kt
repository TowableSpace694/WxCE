package com.hack.wxce.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.media.AvatarLoader
import com.hack.wxce.media.MediaBitmapLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val fallbackAvatarColors = listOf(
    Color(0xFF4F8A5B), Color(0xFF3C6E8F), Color(0xFF8F5A3C),
    Color(0xFF6B4F8F), Color(0xFF8F3C5A), Color(0xFF5A7A2E),
)

@Composable
fun WearAvatar(
    username: String,
    avatarUrl: String = "",
    placeholderText: String = "",
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cacheKey = if (username.isNotBlank()) username else avatarUrl
    var image by remember(cacheKey) {
        mutableStateOf(AvatarLoader.getMemoryCachedAvatar(cacheKey))
    }

    DisposableEffect(cacheKey) {
        if (cacheKey.isBlank()) return@DisposableEffect onDispose {}
        val listener: (ImageBitmap) -> Unit = { loaded -> image = loaded }
        AvatarLoader.registerListener(cacheKey, listener)
        onDispose { AvatarLoader.unregisterListener(cacheKey, listener) }
    }

    if (image == null && cacheKey.isNotBlank()) {
        LaunchedEffect(cacheKey, avatarUrl) {
            AvatarLoader.loadAvatar(context, username, avatarUrl) { loaded ->
                image = loaded
            }
        }
    }

    val initial = remember(placeholderText, username) {
        when {
            placeholderText.isNotBlank() -> placeholderText.take(1)
            username.endsWith("@chatroom") -> "群"
            username.isNotBlank() -> username.take(1).uppercase()
            else -> "?"
        }
    }
    val bgColor = remember(cacheKey, placeholderText) {
        val seed = cacheKey.ifBlank { placeholderText }
        fallbackAvatarColors[(seed.hashCode() and 0x7fffffff) % fallbackAvatarColors.size]
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgColor),
        contentAlignment = Alignment.Center,
    ) {
        val currentImg = image
        if (currentImg != null) {
            Image(
                bitmap = currentImg,
                contentDescription = "头像",
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                text = initial,
                color = Color.White,
                fontSize = (size.value * 0.45f).sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun AsyncMediaImage(
    filePath: String,
    modifier: Modifier = Modifier,
    maxSize: Dp = 148.dp,
    contentScale: ContentScale = ContentScale.Crop,
    fillContent: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
) {
    var image by remember(filePath) {
        mutableStateOf(MediaBitmapLoader.getCached(filePath, 360, 360))
    }
    var failed by remember(filePath) { mutableStateOf(false) }
    var retryToken by remember(filePath) { mutableIntStateOf(0) }
    val latestPath by rememberUpdatedState(filePath)

    DisposableEffect(filePath) {
        if (filePath.isBlank()) return@DisposableEffect onDispose {}
        val listener: () -> Unit = {
            retryToken++
        }
        MediaBitmapLoader.registerPathListener(filePath, listener)
        onDispose { MediaBitmapLoader.unregisterPathListener(filePath, listener) }
    }

    LaunchedEffect(filePath, retryToken) {
        if (image != null || filePath.isBlank()) return@LaunchedEffect
        val reqPath = filePath
        failed = false
        MediaBitmapLoader.load(reqPath, 360, 360) { loaded ->
            if (latestPath != reqPath) return@load
            if (loaded != null) {
                image = loaded
                failed = false
            } else {
                failed = true
            }
        }
        delay(650L)
        if (isActive && image == null && latestPath == reqPath) {
            MediaBitmapLoader.load(reqPath, 360, 360) { loaded ->
                if (latestPath != reqPath) return@load
                if (loaded != null) {
                    image = loaded
                    failed = false
                }
            }
        }
    }

    val gestureModifier = if (onClick != null || onLongPress != null) {
        Modifier.pointerInput(filePath, retryToken) {
            detectTapGestures(
                onTap = {
                    onClick?.invoke()
                    if (image == null) retryToken++
                },
                onLongPress = { onLongPress?.invoke() },
            )
        }
    } else {
        Modifier
    }

    val cs = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(cs.surfaceContainerHigh)
            .then(gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        val current = image
        if (current != null) {
            Image(
                bitmap = current,
                contentDescription = "图片",
                modifier = if (fillContent) Modifier.fillMaxSize()
                else Modifier.sizeIn(maxWidth = maxSize, maxHeight = maxSize),
                contentScale = contentScale,
            )
        } else {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 76.dp, minHeight = 76.dp)
                    .sizeIn(maxWidth = maxSize, maxHeight = maxSize),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (failed) "点击加载图片" else "图片加载中…",
                    color = cs.onSurfaceVariant,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
