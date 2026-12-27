package com.baker.clipforge

import android.graphics.Bitmap
import android.graphics.ColorMatrix as AndroidColorMatrix
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Filters shown on a frame of the user's own video. */
@Composable
fun FilterStrip(clip: Clip?, selected: Filter, onPick: (Filter) -> Unit) {
    val context = LocalContext.current
    val frame by produceState<Bitmap?>(null, clip?.uri, clip?.startMs) {
        value = clip?.let {
            withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, it.uri)
                    r.getScaledFrameAtTime(
                        it.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 200, 200
                    )
                } catch (e: Exception) {
                    null
                } finally {
                    r.release()
                }
            }
        }
    }
    val list = rememberLazyListState(selected.ordinal)
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(Filter.entries) { filter ->
            val colors = remember(filter) { ColorFilter.colorMatrix(filter.swatch()) }
            Column(
                Modifier.width(64.dp).clickable { onPick(filter) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(64.dp, 80.dp).clip(RoundedCornerShape(14.dp)).background(Color.DarkGray)
                        .border(
                            2.dp,
                            if (filter == selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            RoundedCornerShape(14.dp),
                        )
                        .padding(2.dp)
                ) {
                    frame?.let {
                        Image(
                            it.asImageBitmap(), null, Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Crop, colorFilter = colors,
                        )
                    }
                }
                Text(
                    filter.label, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    color = if (filter == selected) MaterialTheme.colorScheme.primary else Color.White,
                )
            }
        }
    }
}

/**
 * A close likeness of each filter for the small tiles. The preview and the export use the real
 * effects, so those are the reference.
 */
private fun Filter.swatch(): ColorMatrix {
    val result = AndroidColorMatrix()
    fun then(values: FloatArray) = result.postConcat(AndroidColorMatrix(values))
    fun scale(r: Float, g: Float, b: Float) =
        then(floatArrayOf(r, 0f, 0f, 0f, 0f, 0f, g, 0f, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
    fun light(amount: Float) {
        val o = amount * 255
        then(floatArrayOf(1f, 0f, 0f, 0f, o, 0f, 1f, 0f, 0f, o, 0f, 0f, 1f, 0f, o, 0f, 0f, 0f, 1f, 0f))
    }
    fun contrast(amount: Float) {
        val f = (1 + amount) / (1.0001f - amount)
        val o = 127.5f * (1 - f)
        then(floatArrayOf(f, 0f, 0f, 0f, o, 0f, f, 0f, 0f, o, 0f, 0f, f, 0f, o, 0f, 0f, 0f, 1f, 0f))
    }
    fun saturate(percent: Float) =
        result.postConcat(AndroidColorMatrix().apply { setSaturation(1 + percent / 100) })
    fun sepia(amount: Float) {
        fun mix(tone: Float, identity: Float) = identity + (tone - identity) * amount
        then(
            floatArrayOf(
                mix(0.393f, 1f), mix(0.769f, 0f), mix(0.189f, 0f), 0f, 0f,
                mix(0.349f, 0f), mix(0.686f, 1f), mix(0.168f, 0f), 0f, 0f,
                mix(0.272f, 0f), mix(0.534f, 0f), mix(0.131f, 1f), 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
    }
    when (this) {
        Filter.NONE -> Unit
        Filter.MONO -> saturate(-100f)
        Filter.WARM -> scale(1.15f, 1.03f, 0.88f)
        Filter.COOL -> scale(0.9f, 1f, 1.15f)
        Filter.VIVID -> saturate(35f)
        Filter.BRIGHT -> light(0.1f)
        Filter.PUNCH -> contrast(0.25f)
        Filter.FADE -> { contrast(-0.2f); light(0.05f) }
        Filter.NOIR -> { saturate(-100f); contrast(0.35f) }
        Filter.SEPIA -> sepia(1f)
        Filter.VINTAGE -> { sepia(0.55f); contrast(-0.1f) }
        Filter.GOLDEN -> { scale(1.2f, 1.08f, 0.8f); saturate(12f) }
        Filter.SUNSET -> { scale(1.25f, 0.95f, 0.82f); contrast(0.1f) }
        Filter.ROSE -> { scale(1.15f, 0.93f, 1.03f); light(0.03f) }
        Filter.MINT -> scale(0.92f, 1.12f, 1.02f)
        Filter.TEAL -> { scale(0.82f, 1.05f, 1.12f); contrast(0.12f) }
        Filter.ARCTIC -> { scale(0.9f, 1.02f, 1.22f); light(0.06f); saturate(-15f) }
        Filter.NIGHT -> { scale(0.75f, 0.85f, 1.15f); light(-0.08f) }
        Filter.NEON -> { saturate(60f); contrast(0.2f) }
        Filter.SOFT -> { contrast(-0.12f); light(0.08f); saturate(8f) }
        Filter.MUTED -> saturate(-35f)
        Filter.DRAMA -> { saturate(-20f); contrast(0.4f); light(-0.04f) }
        Filter.NEGATIVE -> then(
            floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)
        )
    }
    return ColorMatrix(result.array)
}
