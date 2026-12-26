package com.baker.clipforge

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
        Text("ClipForge", Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.headlineMedium)
        Button(
            { pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Rounded.Add, null)
            Text("New video", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
        }
        Text("Drafts", Modifier.padding(top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
        if (vm.draftList.isEmpty()) {
            Text("Videos you start are saved here.", color = Color.Gray)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(vm.draftList, key = { it.id }) { draft ->
                DraftRow(draft, onOpen = { vm.openDraft(draft.id) }, onDelete = { deleting = draft })
            }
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

@Composable
private fun DraftRow(draft: DraftInfo, onOpen: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val first = draft.project.clips.firstOrNull()
    val thumb by produceState<Bitmap?>(null, first?.uri, first?.startMs) {
        value = first?.let { clip ->
            withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, clip.uri)
                    r.getScaledFrameAtTime(
                        clip.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 200, 200
                    )
                } catch (e: Exception) {
                    null
                } finally {
                    r.release()
                }
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C1C1E))
            .clickable(onClick = onOpen).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).background(Color.DarkGray)) {
            thumb?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            val clips = draft.project.clips.size
            Text("${time(draft.project.durationMs)} · $clips ${if (clips == 1) "clip" else "clips"}")
            Text(
                if (System.currentTimeMillis() - draft.modified < DateUtils.MINUTE_IN_MILLIS) "Just now"
                else DateUtils.getRelativeTimeSpanString(draft.modified).toString(),
                style = MaterialTheme.typography.labelMedium, color = Color.Gray,
            )
        }
        IconButton(onDelete) { Icon(Icons.Rounded.Delete, "Delete draft") }
    }
}
