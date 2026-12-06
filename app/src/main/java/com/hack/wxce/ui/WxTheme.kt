package com.hack.wxce.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

val WxColorScheme = ColorScheme(
    primary = Color(0xFF7BDC95),
    primaryDim = Color(0xFF5FC07A),
    primaryContainer = Color(0xFF0E5B2C),
    onPrimary = Color(0xFF00391A),
    onPrimaryContainer = Color(0xFF97F8AF),
    secondary = Color(0xFFB4CCB7),
    secondaryDim = Color(0xFF9AB29D),
    secondaryContainer = Color(0xFF2F4A35),
    onSecondary = Color(0xFF203526),
    onSecondaryContainer = Color(0xFFD0E8D2),
    tertiary = Color(0xFFA2CDDC),
    tertiaryDim = Color(0xFF88B1C0),
    tertiaryContainer = Color(0xFF214C59),
    onTertiary = Color(0xFF033541),
    onTertiaryContainer = Color(0xFFBEE9F9),
    surfaceContainerLow = Color(0xFF181D19),
    surfaceContainer = Color(0xFF1F2620),
    surfaceContainerHigh = Color(0xFF2A322B),
    onSurface = Color(0xFFE1E4DE),
    onSurfaceVariant = Color(0xFFC0C9BF),
    outline = Color(0xFF8A9389),
    outlineVariant = Color(0xFF414941),
    background = Color.Black,
    onBackground = Color.White,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun WxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = WxColorScheme, content = content)
}

private val avatarColors = listOf(
    Color(0xFF4F8A5B), Color(0xFF3C6E8F), Color(0xFF8F5A3C),
    Color(0xFF6B4F8F), Color(0xFF8F3C5A), Color(0xFF5A7A2E),
)

@Composable
fun Avatar(name: String, size: Dp = 32.dp) {
    val c = avatarColors[(name.hashCode() and 0x7fffffff) % avatarColors.size]
    Box(
        Modifier.size(size).clip(CircleShape).background(c),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1),
            color = Color.White,
            fontSize = (size.value * 0.45f).sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun UnreadBadge(n: Int) {
    Box(
        Modifier.size(18.dp).clip(CircleShape).background(Color(0xFFFA5151)),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (n > 99) "…" else "$n", color = Color.White, fontSize = 10.sp)
    }
}
