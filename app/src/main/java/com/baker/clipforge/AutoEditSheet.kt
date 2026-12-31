@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun AutoEditSheet(vm: EditorViewModel, onAddMusic: () -> Unit, onDismiss: () -> Unit, onStart: (AutoOptions) -> Unit) {
    var style by remember { mutableStateOf(EditStyle.TALKING) }
    var captions by remember { mutableStateOf(true) }
    var vertical by remember { mutableStateOf(false) }
    var tidy by remember { mutableStateOf(true) }
    var length by remember { mutableLongStateOf(30_000L) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Auto edit", style = MaterialTheme.typography.titleLarge)
            Text("One tap for a finished first cut. Undo puts it all back.", color = Muted)
            EditStyle.entries.forEach {
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Raised)
                        .border(2.dp, if (it == style) Accent else Color.Transparent, RoundedCornerShape(16.dp))
                        .clickable { style = it }.padding(14.dp)
                ) {
                    Text(it.label, style = MaterialTheme.typography.titleSmall)
                    Text(it.about, color = Muted, style = MaterialTheme.typography.labelMedium)
                }
            }
            if (style == EditStyle.HIGHLIGHTS) {
                Text("Length", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                ChoiceRow {
                    listOf(15_000L, 30_000L, 60_000L).forEach { ms -> Pill("${ms / 1000} s", length == ms) { length = ms } }
                }
                if (vm.project.music == null) TextButton(onAddMusic) { Text("Add music to cut to its beat") }
                else Text("Cuts will follow your music.", color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            if (style == EditStyle.TALKING) {
                Option("Captions", "Downloads the speech model the first time", captions) { captions = it }
                Option("Cut ums and repeats", "Listens for stumbles. It can miss some", tidy) { tidy = it }
            }
            Option("Make vertical", "Crops to 9:16, following the subject", vertical) { vertical = it }
            GradientButton("Create edit", Modifier.fillMaxWidth().padding(top = 12.dp)) {
                onDismiss()
                val talking = style == EditStyle.TALKING
                onStart(AutoOptions(style, captions && talking, vertical, length, tidy && talking))
            }
        }
    }
}

@Composable
private fun Option(title: String, about: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(about, color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        Switch(on, onChange)
    }
}
