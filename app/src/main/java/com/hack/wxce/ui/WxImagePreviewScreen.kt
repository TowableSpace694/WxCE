package com.hack.wxce.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.data.WxRepo
import com.hack.wxce.media.MediaBitmapLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun WxImagePreviewScreen(
    imagePath: String,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val scaleAnim = remember(imagePath) { Animatable(1f) }
    var offset by remember(imagePath) { mutableStateOf(Offset.Zero) }
    val focusRequester = remember { FocusRequester() }
    val latestPath by rememberUpdatedState(imagePath)

    LaunchedEffect(imagePath) {
        runCatching { focusRequester.requestFocus() }
    }

    fun snapScale(newScale: Float) {
        val clamped = newScale.coerceIn(1f, 5f)
        if (clamped <= 1f) offset = Offset.Zero
        scope.launch(Dispatchers.Main.immediate) {
            scaleAnim.snapTo(clamped)
        }
    }

    DisposableEffect(imagePath) {
        val handler: (Float) -> Boolean = { delta ->
            val clamped = delta.coerceIn(-72f, 72f)
            snapScale(scaleAnim.value - clamped * 0.005f)
            true
        }
        RotaryHub.pushInterceptor(handler)
        onDispose { RotaryHub.popInterceptor(handler) }
    }

    BackHandler(onBack = onBack)

    val currentScale = scaleAnim.value

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onRotaryScrollEvent { event ->
                val v = event.verticalScrollPixels
                val h = event.horizontalScrollPixels
                val raw = if (abs(v) >= abs(h)) v else h
                if (raw == 0f) return@onRotaryScrollEvent false
                val delta = raw.coerceIn(-72f, 72f)
                snapScale(scaleAnim.value - delta * 0.005f)
                true
            }
            .pointerInput(imagePath) {
                detectTapGestures(
                    onDoubleTap = {
                        val target = if (scaleAnim.value > 1.2f) 1f else 2.5f
                        if (target <= 1f) offset = Offset.Zero
                        scope.launch {
                            scaleAnim.animateTo(target, animationSpec = tween(durationMillis = 200))
                        }
                    },
                    onTap = {
                        if (scaleAnim.value <= 1.05f) {
                            onBack()
                        } else {
                            offset = Offset.Zero
                            scope.launch {
                                scaleAnim.animateTo(1f, animationSpec = tween(durationMillis = 200))
                            }
                        }
                    },
                    onLongPress = {
                        WxRepo.saveMediaToGallery(ctx, imagePath, isVideo = false) { _, msg ->
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
            .pointerInput(imagePath) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scaleAnim.value * zoom).coerceIn(1f, 5f)
                    if (newScale > 1f) {
                        val maxOffset = (newScale - 1f) * 200f
                        offset = Offset(
                            x = (offset.x + pan.x).coerceIn(-maxOffset, maxOffset),
                            y = (offset.y + pan.y).coerceIn(-maxOffset, maxOffset),
                        )
                    } else {
                        offset = Offset.Zero
                    }
                    scope.launch(Dispatchers.Main.immediate) {
                        scaleAnim.snapTo(newScale)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val initialBest = remember(imagePath) {
            MediaBitmapLoader.getBestCached(imagePath, 1280, 1280)
        }
        var img by remember(imagePath) { mutableStateOf(initialBest.first) }
        var isHighRes by remember(imagePath) { mutableStateOf(initialBest.second) }
        var isLoading by remember(imagePath) { mutableStateOf(initialBest.first == null) }

        LaunchedEffect(imagePath) {
            if (!isHighRes && imagePath.isNotBlank()) {
                val requestPath = imagePath
                MediaBitmapLoader.load(requestPath, 1280, 1280) { loaded ->
                    if (latestPath != requestPath) return@load
                    if (loaded != null) {
                        img = loaded
                        isHighRes = true
                    }
                    isLoading = false
                }
            } else {
                isLoading = false
            }
        }

        val previewImg = img
        when {
            previewImg != null -> {
                Image(
                    bitmap = previewImg,
                    contentDescription = "大图预览",
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = currentScale
                            scaleY = currentScale
                            translationX = offset.x
                            translationY = offset.y
                        },
                    contentScale = ContentScale.Fit,
                )
            }
            imagePath.isNotBlank() && isLoading -> {
                Text("图片加载中…", color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
            else -> {
                Text("图片不存在或解码失败", color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
        }

        FilledTonalIconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                modifier = Modifier.size(20.dp),
            )
        }

        FilledTonalIconButton(
            onClick = {
                WxRepo.saveMediaToGallery(ctx, imagePath, isVideo = false) { _, msg ->
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(bottom = 26.dp, end = 24.dp),
        ) {
            Icon(
                Icons.Rounded.Download,
                contentDescription = "保存相册",
                modifier = Modifier.size(20.dp),
            )
        }

        if (currentScale > 1.05f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("${(currentScale * 100).toInt()}%", color = Color.White, fontSize = 11.sp)
            }
        }
    }
}
