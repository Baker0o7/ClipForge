@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import android.os.Build
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Named for their jobs, and taken from whichever Material colour scheme is in use.
val Accent: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
val Sheet: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
val Raised: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest
val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** The one gradient, kept for the main action on each screen. */
val AccentBrush: Brush
    @Composable @ReadOnlyComposable
    get() = Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))

/** ClipForge's own colours, used where wallpaper colours are off or not available. */
private val Dark = darkColorScheme(
    primary = Color(0xFFFF8A3D), onPrimary = Color(0xFF2B1200),
    primaryContainer = Color(0xFF6A2F00), onPrimaryContainer = Color(0xFFFFDCC6),
    secondaryContainer = Color(0xFF53382A), onSecondaryContainer = Color(0xFFFFDCC6),
    tertiary = Color(0xFFFF5C7A), onTertiary = Color(0xFF3F0012),
    surfaceContainerLow = Color(0xFF17171C), surfaceContainer = Color(0xFF17171C),
    surfaceContainerHigh = Color(0xFF1E1E24), surfaceContainerHighest = Color(0xFF26262E),
    surfaceVariant = Color(0xFF26262E), onSurface = Color(0xFFF2F0F4), onSurfaceVariant = Color(0xFFA9A8B3),
)

private val Light = lightColorScheme(
    primary = Color(0xFFA94700), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCC6), onPrimaryContainer = Color(0xFF361000),
    secondaryContainer = Color(0xFFFFDCC6), onSecondaryContainer = Color(0xFF2C160A),
    tertiary = Color(0xFFB4264A), onTertiary = Color.White,
    background = Color(0xFFFFF8F6), surface = Color(0xFFFFF8F6),
    surfaceContainerLow = Color(0xFFFCF0EB), surfaceContainer = Color(0xFFFCF0EB),
    surfaceContainerHigh = Color(0xFFF6E9E3), surfaceContainerHighest = Color(0xFFF0E1DA),
    surfaceVariant = Color(0xFFF0E1DA), onSurface = Color(0xFF221A16), onSurfaceVariant = Color(0xFF6B5C54),
)

/** Material 3. The editor asks for [dark] always, so that the video is judged against black. */
@Composable
fun ClipForgeTheme(dark: Boolean, wallpaper: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dynamic = wallpaper && Build.VERSION.SDK_INT >= 31
    var colors = when {
        dynamic && dark -> dynamicDarkColorScheme(context)
        dynamic -> dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    if (dark) colors = colors.copy(background = Color.Black, surface = Color.Black, surfaceContainerLow = colors.surfaceContainer)
    val base = Typography()
    MaterialTheme(
        colorScheme = colors,
        typography = base.copy(
            headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Bold),
            titleSmall = base.titleSmall.copy(fontWeight = FontWeight.Bold),
        ),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(12.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(20.dp),
            extraLarge = RoundedCornerShape(28.dp),
        ),
        content = content,
    )
}

/** A choice in a row of choices: filled white when picked. */
@Composable
fun Pill(label: String, selected: Boolean, fontFamily: FontFamily? = null, onClick: () -> Unit) {
    Box(
        Modifier.padding(end = 8.dp, top = 4.dp, bottom = 4.dp).clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else Raised).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            label, maxLines = 1,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.labelLarge.merge(TextStyle(fontFamily = fontFamily)),
        )
    }
}

@Composable
fun GradientButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(CircleShape).background(AccentBrush).clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun Knob() {
    Box(Modifier.size(20.dp).shadow(3.dp, CircleShape).background(MaterialTheme.colorScheme.primary, CircleShape))
}

/** A thin track and a round knob, in place of the chunky Material default. */
@Composable
fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Knob() },
        track = {
            SliderDefaults.Track(
                sliderState = it, modifier = Modifier.height(4.dp),
                drawStopIndicator = null, thumbTrackGapSize = 0.dp,
            )
        },
    )
}

@Composable
fun AppRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    RangeSlider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        startThumb = { Knob() },
        endThumb = { Knob() },
        track = {
            SliderDefaults.Track(
                rangeSliderState = it, modifier = Modifier.height(4.dp),
                drawStopIndicator = null, thumbTrackGapSize = 0.dp,
            )
        },
    )
}

/** Label, slider and value on one line, so that panels stay short and the video stays large. */
@Composable
fun SliderRow(label: String, readout: String, slider: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(84.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Box(Modifier.weight(1f)) { slider() }
        Text(
            readout, Modifier.width(56.dp).padding(start = 8.dp), color = Muted, maxLines = 1,
            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End,
        )
    }
}

/** Fades whichever edge of a scrolling row has more beyond it, into the colour behind the row. */
fun Modifier.scrollFade(state: ScrollState, behind: Color = Color.Black) = drawWithContent {
    drawContent()
    val edge = 36.dp.toPx()
    if (state.canScrollForward) drawRect(
        Brush.horizontalGradient(listOf(Color.Transparent, behind), size.width - edge, size.width),
        topLeft = Offset(size.width - edge, 0f),
    )
    if (state.canScrollBackward) drawRect(
        Brush.horizontalGradient(listOf(behind, Color.Transparent), 0f, edge),
        size = Size(edge, size.height),
    )
}

/** A row of choices that shows when there are more to scroll to. */
@Composable
fun ChoiceRow(content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    Row(Modifier.scrollFade(scroll, Sheet).horizontalScroll(scroll), content = content)
}
