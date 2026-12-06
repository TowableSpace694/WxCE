package com.hack.wxce.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScrollProgress
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.TransformedContainerPainterScope
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight

val LocalSquareScreenMode = compositionLocalOf { false }

object NoFisheyeTransformationSpec : TransformationSpec {
    override fun getTransformedHeight(
        measuredHeight: Int,
        scrollProgress: TransformingLazyColumnItemScrollProgress,
    ): Int = measuredHeight

    override fun GraphicsLayerScope.applyContentTransformation(
        scrollProgress: TransformingLazyColumnItemScrollProgress,
    ) = Unit

    override fun GraphicsLayerScope.applyContainerTransformation(
        scrollProgress: TransformingLazyColumnItemScrollProgress,
    ) = Unit

    override fun TransformedContainerPainterScope.createTransformedContainerPainter(
        painter: Painter,
        shape: Shape,
        border: BorderStroke?,
    ): Painter = painter
}

@Composable
fun rememberWearTransformationSpec(): TransformationSpec =
    if (LocalSquareScreenMode.current) NoFisheyeTransformationSpec else rememberTransformationSpec()

fun TransformingLazyColumnItemScope.wearSurfaceTransformation(
    spec: TransformationSpec,
): SurfaceTransformation? =
    if (spec === NoFisheyeTransformationSpec) null else SurfaceTransformation(spec)

fun Modifier.wearTransformedHeight(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
): Modifier =
    if (spec === NoFisheyeTransformationSpec) this else transformedHeight(scope, spec)

@Composable
fun WearListScreen(
    state: TransformingLazyColumnState = rememberTransformingLazyColumnState(),
    edgeButton: (@Composable BoxScope.(Modifier) -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: TransformingLazyColumnScope.(TransformationSpec) -> Unit,
) {
    val spec = rememberWearTransformationSpec()
    BindRotaryListState(state)
    val body: @Composable BoxScope.(PaddingValues) -> Unit = { padding ->
        TransformingLazyColumn(
            state = state,
            contentPadding = padding,
            modifier = Modifier.fillMaxWidth().then(modifier),
        ) {
            content(spec)
        }
    }
    if (edgeButton != null) {
        ScreenScaffold(
            scrollState = state,
            edgeButton = { edgeButton(Modifier.wearEdgeButtonScrolls(state)) },
            content = body,
        )
    } else {
        ScreenScaffold(scrollState = state, content = body)
    }
}

@Composable
fun Modifier.wearEdgeButtonScrolls(state: TransformingLazyColumnState): Modifier {
    val effect = rememberOverscrollEffect() ?: return this
    return scrollable(
        state = state,
        orientation = Orientation.Vertical,
        reverseDirection = true,
        overscrollEffect = effect,
    )
}

fun Modifier.wearUnitTransform(
    scope: TransformingLazyColumnItemScope,
    spec: TransformationSpec,
): Modifier = if (spec === NoFisheyeTransformationSpec) {
    this
} else {
    with(scope) {
        this@wearUnitTransform
            .transformedHeight(scope, spec)
            .graphicsLayer { with(spec) { applyContainerTransformation(scrollProgress) } }
    }
}

fun TransformingLazyColumnScope.wearHeader(
    key: String,
    spec: TransformationSpec,
    title: String,
) {
    item(key = key) {
        ListHeader(
            modifier = Modifier
                .fillMaxWidth()
                .wearTransformedHeight(this, spec)
                .semantics { heading() },
            transformation = wearSurfaceTransformation(spec),
        ) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

fun TransformingLazyColumnScope.wearSubHeader(
    key: String,
    spec: TransformationSpec,
    title: String,
) {
    item(key = key) {
        ListSubHeader(
            modifier = Modifier
                .fillMaxWidth()
                .wearTransformedHeight(this, spec),
            transformation = wearSurfaceTransformation(spec),
            label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    }
}

@Composable
fun TransformingLazyColumnItemScope.WearRowButton(
    spec: TransformationSpec,
    label: String,
    icon: ImageVector? = null,
    secondary: String? = null,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    enabled: Boolean = true,
    iconContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .wearTransformedHeight(this, spec),
        transformation = wearSurfaceTransformation(spec),
        colors = colors,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        icon = iconContent?.let { c -> { c() } } ?: icon?.let { { Icon(it, contentDescription = null) } },
        contentPadding = if (iconContent != null) ButtonDefaults.ButtonWithLargeIconContentPadding else ButtonDefaults.ContentPadding,
    )
}

@Composable
fun TransformingLazyColumnItemScope.WearRowSwitch(
    spec: TransformationSpec,
    label: String,
    checked: Boolean,
    secondary: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = Modifier
            .fillMaxWidth()
            .wearTransformedHeight(this, spec),
        transformation = wearSurfaceTransformation(spec),
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
fun TransformingLazyColumnItemScope.WearInfoRow(
    spec: TransformationSpec,
    label: String,
    value: String,
    icon: ImageVector? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .wearUnitTransform(this, spec),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun TransformingLazyColumnItemScope.WearBodyNote(
    spec: TransformationSpec,
    text: String,
) {
    Text(
        text = text,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .wearUnitTransform(this, spec),
    )
}

@Composable
fun WearEmptyScreen(
    icon: ImageVector,
    text: String,
    edgeButton: (@Composable BoxScope.(Modifier) -> Unit)? = null,
) {
    val state = rememberTransformingLazyColumnState()
    val body: @Composable BoxScope.(PaddingValues) -> Unit = { _ ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ButtonDefaults.IconSpacing),
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    if (edgeButton != null) {
        ScreenScaffold(
            scrollState = state,
            edgeButton = { edgeButton(Modifier.wearEdgeButtonScrolls(state)) },
            content = body,
        )
    } else {
        ScreenScaffold(scrollState = state, content = body)
    }
}

@Composable
fun WearLoadingScreen(
    text: String = "正在加载…",
    edgeButton: (@Composable BoxScope.(Modifier) -> Unit)? = null,
) {
    val state = rememberTransformingLazyColumnState()
    val body: @Composable BoxScope.(PaddingValues) -> Unit = { _ ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ButtonDefaults.IconSpacing),
            ) {
                CircularProgressIndicator()
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    if (edgeButton != null) {
        ScreenScaffold(
            scrollState = state,
            edgeButton = { edgeButton(Modifier.wearEdgeButtonScrolls(state)) },
            content = body,
        )
    } else {
        ScreenScaffold(scrollState = state, content = body)
    }
}
