package com.hack.wxce.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.data.WxRepo
import com.hack.wxce.media.AsyncStickerImage

@Composable
fun WxCloudEmojiScreen(
    onSelectEmojiMd5: ((String) -> Unit)? = null,
) {
    val emojis by WxRepo.customEmojis.collectAsState()

    LaunchedEffect(Unit) {
        WxRepo.refreshCustomEmojis()
    }

    val refreshEdge: @Composable androidx.compose.foundation.layout.BoxScope.(Modifier) -> Unit = { mod ->
        EdgeButton(
            onClick = { WxRepo.refreshCustomEmojis() },
            modifier = mod,
            buttonSize = EdgeButtonSize.Small,
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "刷新表情")
        }
    }

    if (emojis.isEmpty()) {
        WearEmptyScreen(
            icon = Icons.Rounded.EmojiEmotions,
            text = "暂无自定义表情\n在聊天中长按表情可添加",
            edgeButton = refreshEdge,
        )
        return
    }

    val chunked = remember(emojis) { emojis.chunked(3) }

    WearListScreen(edgeButton = refreshEdge) { spec ->
        wearHeader("header", spec, "表情包 (${emojis.size})")
        itemsIndexed(
            chunked,
            key = { idx, row -> "row_${idx}_${row.joinToString("_") { it.md5 }}" },
        ) { _, rowList ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .wearUnitTransform(this, spec),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (item in rowList) {
                    val localPath = item.path.ifBlank { item.thumbPath }
                    Card(
                        onClick = { onSelectEmojiMd5?.invoke(item.md5) },
                        enabled = onSelectEmojiMd5 != null,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                        contentPadding = PaddingValues(4.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (localPath.isNotBlank()) {
                                AsyncStickerImage(
                                    filePath = localPath,
                                    modifier = Modifier.fillMaxSize(),
                                    targetSize = 120,
                                )
                            } else {
                                Text(
                                    "...",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
                if (rowList.size < 3) {
                    repeat(3 - rowList.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
