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

val Accent = Color(0xFFFF8A3D)
val Sheet = Color(0xFF17171C)
val Raised = Color(0xFF24242B)
val Muted = Color(0xFF9A9AA5)

/** The one gradient, kept for the main action on each screen. */
val AccentBrush = Brush.linearGradient(listOf(Color(0xFFFFA23D), Color(0xFFFF4D6D)))

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.Black,
    secondaryContainer = Accent,
    onSecondaryContainer = Color.Black,
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Raised,
    surfaceContainerLow = Sheet,
    surfaceContainer = Sheet,
    surfaceContainerHigh = Sheet,
    surfaceContainerHighest = Raised,
)

@Composable
fun ClipForgeTheme(content: @Composable () -> Unit) {
    val base = Typography()
    MaterialTheme(
        colorScheme = Colors,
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
            .background(if (selected) Color.White else Raised).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            label, color = if (selected) Color.Black else Color.White, maxLines = 1,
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
        Text(label, color = Color.White, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun Knob() {
    Box(Modifier.size(20.dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape))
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
