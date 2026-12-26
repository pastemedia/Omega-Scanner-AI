package org.scanai

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private enum class MayekAction { DISCARD, REMOVE, RESET }

private fun MayekDraft.reviewHint(): String {
    val checks = buildList {
        if ("unresolved" in flags) add("unconverted characters")
        if ("nasal" in flags) add("nasal sounds")
        if ("possible-suffix" in flags) add("word endings")
    }
    return if (checks.isEmpty()) "Check spelling before saving."
        else "Check ${checks.joinToString(", ")} before saving."
}

@Composable
internal fun MayekReview(vm: ScannerModel, session: ReviewSession, close: () -> Unit) {
    val page = session.page
    val draft = requireNotNull(session.draft)
    val hasSource = remember(page.text) { MayekScript.hasSource(page.text) }
    val suggestions = remember(page.text) { MayekScript.suggestions(page.text) }
    var text by session.edits
    var action by remember { mutableStateOf<MayekAction?>(null) }
    var suggestion by remember { mutableStateOf<String?>(null) }
    var showScan by remember { mutableStateOf(false) }
    val mayek = remember { FontFamily(Font(R.font.mayek)) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    fun cancel() {
        if (session.editedOriginal) action = MayekAction.DISCARD else close()
    }
    fun copy(value: String) {
        clipboard.setText(AnnotatedString(value))
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
        }
    }
    @Composable fun original(modifier: Modifier) {
        OutlinedTextField(value = page.text, onValueChange = {}, readOnly = true,
            modifier = modifier, label = { Text("Original · Bengali script") })
    }
    @Composable fun converted(modifier: Modifier) {
        OutlinedTextField(value = text, onValueChange = { text = it }, modifier = modifier,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = mayek),
            label = { Text("Meitei Mayek · editable") })
    }

    Dialog(onDismissRequest = ::cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::cancel) { Text("Cancel") }
                    Text("Meitei Mayek", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(onClick = { showScan = !showScan }) { Text(if (showScan) "Hide scan" else "Scan") }
                    TextButton(enabled = text.isNotBlank(), onClick = {
                        vm.saveMayek(page, text, close)
                    }) { Text("Save") }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val wide = maxWidth >= 600.dp
                    val available = (maxHeight - if (showScan) 340.dp else 184.dp).coerceAtLeast(280.dp)
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (showScan) {
                            ZoomPage(page, Modifier.fillMaxWidth().height(160.dp))
                        }
                        Text("For Manipuri written in Bengali script only. Saving keeps the original text.",
                            style = MaterialTheme.typography.bodyMedium)
                        if (page.mayekNeedsReview) {
                            Text(if (hasSource) "Source text changed. Check your saved draft or regenerate it."
                                else "Source text changed. Check the saved copy before exporting it.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                        if (wide) {
                            Row(Modifier.fillMaxWidth().height(available),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                original(Modifier.weight(1f).fillMaxHeight())
                                converted(Modifier.weight(1f).fillMaxHeight())
                            }
                        } else {
                            original(Modifier.fillMaxWidth().height(available * .4f))
                            converted(Modifier.fillMaxWidth().height(available * .6f))
                        }
                        Text(draft.reviewHint(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (suggestions.isNotEmpty()) {
                            Text("Possible spellings", style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((from, to) in suggestions) {
                                    AssistChip(onClick = { suggestion = from }, label = { Text("$from → $to") })
                                }
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { copy(text) }, enabled = text.isNotBlank()) { Text("Copy draft") }
                            if (text != draft.text && hasSource) {
                                TextButton(onClick = { action = MayekAction.RESET }) { Text("Regenerate") }
                            }
                            if (page.mayek != null) {
                                TextButton(onClick = { action = MayekAction.REMOVE }) {
                                    Text("Remove saved copy", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    suggestion?.let { from ->
        val to = suggestions.getValue(from)
        val old = MayekScript.convert(from).text
        val replacement = MayekScript.convert(to).text
        // Never overwrite the entire draft or guess which of several matches the user meant.
        val match = Regex("(?<![ঀ-ৣৰৱꯀ-ꯪ꯭])${Regex.escape(old)}(?![ঀ-ৣৰৱꯀ-ꯪ꯭])")
            .findAll(text).singleOrNull()
        val canReplace = match != null && old != replacement
        AlertDialog(onDismissRequest = { suggestion = null }, title = { Text("Check spelling") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$from → $to")
                    Text("$old → $replacement", fontFamily = mayek, style = MaterialTheme.typography.titleLarge)
                    Text(if (canReplace) "Replace this word in the draft only?"
                        else "Copy the suggestion and paste it where you want it in the draft.")
                }
            },
            dismissButton = { TextButton(onClick = { suggestion = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    if (canReplace) text = text.replaceRange(match.range, replacement)
                    else copy(replacement)
                    suggestion = null
                }) { Text(if (canReplace) "Replace word" else "Copy word") }
            })
    }
    action?.let { selected ->
        AlertDialog(onDismissRequest = { action = null },
            title = { Text(when (selected) {
                MayekAction.REMOVE -> "Remove the saved Mayek copy?"
                MayekAction.DISCARD -> "Discard your changes?"
                MayekAction.RESET -> "Replace this draft with a fresh conversion?"
            }) },
            text = { Text("The original scan and recognized text will stay unchanged.") },
            dismissButton = { TextButton(onClick = { action = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    action = null
                    when (selected) {
                        MayekAction.DISCARD -> close()
                        MayekAction.RESET -> text = draft.text
                        MayekAction.REMOVE -> vm.saveMayek(page, null, close)
                    }
                }) { Text(when (selected) {
                    MayekAction.REMOVE -> "Remove"
                    MayekAction.DISCARD -> "Discard"
                    MayekAction.RESET -> "Reset"
                }) }
            })
    }
}
