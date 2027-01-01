@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Writes the subtitles to the Downloads folder and returns where they went. */
fun saveSrt(context: Context, captions: List<Caption>): Uri? = runCatching {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, "ClipForge_${System.currentTimeMillis()}.srt")
        // A generic type, so that the .srt ending is left alone.
        put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
    resolver.openOutputStream(uri)!!.use { it.write(srt(captions).toByteArray()) }
    uri
}.getOrNull()

@Composable
fun CaptionSheet(vm: EditorViewModel, onDismiss: () -> Unit, onSeek: (Long) -> Unit) {
    val context = LocalContext.current
    val project = vm.project
    // Remembered, as most people caption in the same language every time.
    val saved = remember { context.getSharedPreferences("captions", Context.MODE_PRIVATE) }
    var language by remember {
        mutableStateOf(SpeechLanguage.entries.find { it.name == saved.getString("language", null) } ?: SpeechLanguage.AUTO)
    }
    var model by remember {
        mutableStateOf(SpeechModel.entries.find { it.name == saved.getString("model", null) } ?: SpeechModel.FAST)
    }
    var translate by remember { mutableStateOf(saved.getBoolean("translate", false)) }
    // Wording being typed; written into the project when the sheet closes.
    val typed = remember { mutableStateMapOf<Long, String>() }
    fun apply() {
        if (typed.isEmpty()) return
        vm.edit { p ->
            p.copy(captions = p.captions.mapNotNull { c -> typed[c.id]?.let { c.reworded(it) ?: return@mapNotNull null } ?: c })
        }
        typed.clear()
    }
    fun close() {
        apply()
        onDismiss()
    }

    @Composable
    fun Choices() {
        Text("Language", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            SpeechLanguage.entries.forEach { Pill(it.label, it == language) {
                    language = it
                    // The small model is much weaker at Arabic.
                    if (it == SpeechLanguage.ARABIC) model = SpeechModel.BETTER
                }
            }
        }
        Text("Quality", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
        Row {
            SpeechModel.entries.forEach { Pill(it.label, it == model) { model = it } }
        }
        if (language != SpeechLanguage.ENGLISH) Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Translate to English", Modifier.weight(1f))
            Switch(translate, {
                translate = it
                if (it) model = SpeechModel.BETTER
            })
        }
        Text(
            "Speech is recognised on your phone. The model downloads once. Better is recommended for Arabic.",
            color = Muted, style = MaterialTheme.typography.labelMedium,
        )
    }

    ModalBottomSheet({ close() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Text("Auto captions", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
            }
            if (project.captions.isEmpty()) {
                item {
                    Choices()
                    val english = translate && language != SpeechLanguage.ENGLISH
                    GradientButton(
                        if (english) "Generate English captions" else "Generate captions",
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                    ) {
                        saved.edit().putString("language", language.name).putString("model", model.name)
                            .putBoolean("translate", translate).apply()
                        vm.generateCaptions(language, model, english)
                        onDismiss()
                    }
                }
            } else {
                item {
                    Text("Highlight", style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.padding(vertical = 8.dp)) {
                        listOf(0xFFFFD60A, 0xFF30D158, 0xFF64D2FF, 0xFFFF453A, 0xFFFF8A3D, 0xFFFFFFFF)
                            .map { it.toInt() }.forEach { color ->
                                Box(
                                    Modifier.padding(end = 10.dp).size(32.dp).clip(CircleShape).background(Color(color))
                                        .border(
                                            3.dp, if (project.captionColor == color) Accent else Raised, CircleShape
                                        )
                                        .clickable { vm.edit { it.copy(captionColor = color) } }
                                )
                            }
                    }
                    var y by remember(project.captionY) { mutableFloatStateOf(project.captionY) }
                    SliderRow("Height", "${(y * 100).toInt()}%") {
                        AppSlider(y, { y = it }, 0.1f..0.9f, { vm.edit { it.copy(captionY = y) } })
                    }
                    var size by remember(project.captionSize) { mutableFloatStateOf(project.captionSize) }
                    SliderRow("Size", "${(size * 1000).toInt()}") {
                        AppSlider(size, { size = it }, 0.04f..0.12f, { vm.edit { it.copy(captionSize = size) } })
                    }
                    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({
                            apply()
                            val saved = saveSrt(context, vm.project.captions)
                            Toast.makeText(
                                context, if (saved != null) "SRT saved to Downloads" else "Could not save the SRT file",
                                Toast.LENGTH_LONG,
                            ).show()
                        }) { Text("Export SRT") }
                        OutlinedButton({
                            apply()
                            saveSrt(context, vm.project.captions)?.let {
                                val send = Intent(Intent.ACTION_SEND).setType("application/x-subrip")
                                    .putExtra(Intent.EXTRA_STREAM, it)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(send, "Share subtitles"))
                            }
                        }) { Text("Share SRT") }
                    }
                    Text("Tap a time to jump there. Edit wrong words, or use the scissors to cut a line out of the video.", color = Muted)
                }
                items(project.captions, key = { it.id }) { caption ->
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            time(caption.startMs),
                            Modifier.clickable { close(); onSeek(caption.startMs) }.padding(end = 10.dp, top = 12.dp, bottom = 12.dp),
                            color = Accent, style = MaterialTheme.typography.labelMedium,
                        )
                        OutlinedTextField(typed[caption.id] ?: caption.text, { typed[caption.id] = it }, Modifier.weight(1f))
                        // A voiceover's words are not part of the picture, so there is nothing to cut.
                        if (caption.words.none { it.fixed }) IconButton({
                            apply()
                            vm.cutCaption(caption.id)
                        }) { Icon(Icons.Rounded.ContentCut, "Cut this from the video") }
                        IconButton({
                            typed.remove(caption.id)
                            vm.edit { p -> p.copy(captions = p.captions.filterNot { it.id == caption.id }) }
                        }) { Icon(Icons.Rounded.Delete, "Delete line") }
                    }
                }
                item {
                    Row(Modifier.padding(top = 16.dp)) {
                        GradientButton("Done", Modifier.weight(1f)) { close() }
                        TextButton({
                            typed.clear()
                            vm.edit { it.copy(captions = emptyList()) }
                        }) { Text("Remove / redo") }
                    }
                }
            }
        }
    }
}
