package com.baker.clipforge

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.text.format.DateUtils
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    var deleting by remember { mutableStateOf<DraftInfo?>(null) }
    val pickVideos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { if (it.isNotEmpty()) vm.newDraft(it) }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.message = null
        }
    }

    fun newVideo() = pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))

    LazyVerticalGrid(
        GridCells.Fixed(2),
        Modifier.fillMaxSize().systemBarsPadding(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("ClipForge", style = MaterialTheme.typography.headlineMedium)
                Text("Make something worth watching", color = Muted)
                Column(
                    Modifier.padding(top = 20.dp).fillMaxWidth().height(148.dp).clip(RoundedCornerShape(28.dp))
                        .background(AccentBrush).clickable { newVideo() },
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(52.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Add, null, tint = Color.Black, modifier = Modifier.size(30.dp))
                    }
                    Text(
                        "New video", Modifier.padding(top = 12.dp), color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                QueueList(vm)
                Text("Drafts", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        if (vm.draftList.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Sheet).padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Rounded.VideoLibrary, null, Modifier.size(40.dp), tint = Muted)
                    Text("Videos you start are saved here.", Modifier.padding(top = 12.dp), color = Muted)
                }
            }
        }
        items(vm.draftList, key = { it.id }) { draft ->
            DraftCard(draft, onOpen = { vm.openDraft(draft.id) }, onDelete = { deleting = draft })
        }
    }

    deleting?.let { draft ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this draft?") },
            text = { Text("Your original videos stay on the phone.") },
            confirmButton = { TextButton({ vm.deleteDraft(draft.id); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

private val covers = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

@Composable
private fun DraftCard(draft: DraftInfo, onOpen: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val first = draft.project.clips.firstOrNull()
    val key = first?.let { "${it.uri}|${it.startMs}" }
    val thumb by produceState(key?.let { covers.get(it) }, key) {
        if (value != null) return@produceState
        value = first?.let { clip ->
            withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, clip.uri)
                    r.getScaledFrameAtTime(
                        clip.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480
                    )
                } catch (e: Exception) {
                    null
                } finally {
                    r.release()
                }
            }
        }?.also { if (key != null) covers.put(key, it) }
    }
    Column(Modifier.clip(RoundedCornerShape(20.dp)).background(Sheet).clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.8f).background(Raised)) {
            thumb?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Text(
                time(draft.project.durationMs),
                Modifier.align(Alignment.BottomStart).padding(8.dp).clip(CircleShape)
                    .background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium, color = Color.White,
            )
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(34.dp).clip(CircleShape)
                    .background(Color(0x99000000)).clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Delete, "Delete draft", Modifier.size(18.dp), tint = Color.White) }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            val clips = draft.project.clips.size
            Text("$clips ${if (clips == 1) "clip" else "clips"}", style = MaterialTheme.typography.titleSmall)
            Text(
                if (System.currentTimeMillis() - draft.modified < DateUtils.MINUTE_IN_MILLIS) "Just now"
                else DateUtils.getRelativeTimeSpanString(draft.modified).toString(),
                style = MaterialTheme.typography.labelMedium, color = Muted,
            )
        }
    }
}
