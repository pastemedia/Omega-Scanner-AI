package org.scanai

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private fun markUncertain(indices: Set<Int>) = VisualTransformation { input ->
    val highlighted = buildAnnotatedString {
        append(input)
        var offset = 0
        input.text.split('\n').forEachIndexed { i, line ->
            if (i in indices && line.isNotBlank()) {
                addStyle(SpanStyle(background=Color(0xFFFFE2A3),color=Color(0xFF3B2600)),offset,offset+line.length)
            }
            offset += line.length+1
        }
    }
    TransformedText(highlighted, OffsetMapping.Identity)
}

private enum class ReviewAction { DISCARD, RETRY, SAVE_VISIBLE }

@Composable
fun ZoomPage(page: Page, modifier: Modifier) {
    var scale by remember(page.id) { mutableFloatStateOf(1f) }
    var pan by remember(page.id) { mutableStateOf(Offset.Zero) }
    Box(modifier.clipToBounds().pointerInput(page.id) {
        detectTransformGestures { center, delta, zoom, _ ->
            val updated = (scale*zoom).coerceIn(1f,6f)
            val focus = center - Offset(size.width/2f,size.height/2f)
            val translation = focus + (pan-focus)*(updated/scale) + delta
            val x = size.width*(updated-1)/2f
            val y = size.height*(updated-1)/2f
            pan = Offset(translation.x.coerceIn(-x,x),translation.y.coerceIn(-y,y))
            scale = updated
        }
    }) {
        SavedImage(page,Modifier.fillMaxSize().graphicsLayer {
            scaleX=scale
            scaleY=scale
            translationX=pan.x
            translationY=pan.y
        },1600)
    }
}

@Composable
internal fun ReviewText(vm: ScannerModel, session: ReviewSession, close: ()->Unit) {
    val page = session.page
    var originalText by session.edits
    val result by session.result
    var resultText by session.resultEdits
    var comparing by session.comparing
    var lang by session.language
    var confirm by remember { mutableStateOf<ReviewAction?>(null) }
    val current = if (comparing) result ?: page else page
    val text = if (comparing) resultText else originalText
    val directMayek = current.language == Language.MAYEK.code
    val originalLines = remember(current) { current.text.lines() }
    val initialFlags = remember(current) { uncertainLines(current.text,current.boxes) }
    val flagged = remember(current,text) {
        if (initialFlags.isEmpty() || text == current.text) initialFlags
        else {
            val lines = text.lines()
            if (lines.size != originalLines.size) emptySet()
            else initialFlags.filterTo(mutableSetOf()) { lines[it] == originalLines[it] }
        }
    }
    val highlight = remember(flagged) { markUncertain(flagged) }
    fun cancel() {
        if (session.editedOriginal || session.editedResult) confirm = ReviewAction.DISCARD else close()
    }
    fun saveVisible() {
        vm.update(page.revise(text,editedBoxes(current.text,text,current.boxes),current.language), close)
    }
    fun retry() { vm.reread(page,lang,session::receive) }

    Dialog(onDismissRequest=::cancel,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal=16.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick=::cancel) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    Text("Review text",style=MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={
                        val hiddenEdits = if (comparing) session.editedOriginal else session.editedResult
                        if (hiddenEdits) confirm = ReviewAction.SAVE_VISIBLE else saveVisible()
                    }) { Text("Save") }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val showPhoto = maxHeight > 375.dp
                    val compact = maxHeight < 250.dp
                    val scroll = rememberScrollState()
                    Column(if (compact) Modifier.fillMaxSize().verticalScroll(scroll) else Modifier.fillMaxSize()) {
                        if (showPhoto) ZoomPage(page,Modifier.fillMaxWidth().weight(.8f))
                        Row(Modifier.fillMaxWidth(),
                            verticalAlignment=Alignment.CenterVertically) {
                            PrintedTextPicker(lang, Modifier.weight(1f)) { selected, _ -> lang=selected }
                            TextButton(onClick={
                                if (session.editedResult) confirm = ReviewAction.RETRY else retry()
                            }) { Text("Deep OCR") }
                        }
                        if (result!=null) {
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                FilterChip(!comparing,{comparing=false},{ Text("Original") })
                                val language = Language.entries.firstOrNull { it.code == result?.language }
                                FilterChip(comparing,{comparing=true},{ Text("Deep OCR · ${language?.label ?: result?.language}") })
                            }
                        }
                        Text(when {
                            lang.code != current.language ->
                                "Tap Deep OCR to try the selected script. Save keeps the visible text."
                            directMayek && flagged.isNotEmpty() ->
                                "Experimental OCR. Check each line, especially the highlights."
                            directMayek -> "Experimental Meitei Mayek OCR. Check each line against the scan."
                            flagged.isNotEmpty() -> "Check the highlighted lines against the scan."
                            comparing -> "Compare the two versions. Save keeps the selected text."
                            else -> "Deep OCR uses a larger offline model. It may take longer."
                        },style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(bottom=8.dp))
                        OutlinedTextField(text,{if (comparing) resultText=it else originalText=it},
                            Modifier.fillMaxWidth().then(if (compact) Modifier.height(150.dp) else Modifier.weight(1f))
                                .padding(bottom=12.dp),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily=documentFont(text,directMayek)),
                            visualTransformation=highlight, placeholder={Text("Type or tap Deep OCR")})
                    }
                }
            }
        }
    }
    confirm?.let { action ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(when (action) {
                ReviewAction.DISCARD -> "Discard your text edits?"
                ReviewAction.RETRY -> "Replace your edited Deep OCR result?"
                ReviewAction.SAVE_VISIBLE -> "Save only the visible version?"
            }) },
            text = { Text(when (action) {
                ReviewAction.DISCARD -> "Only the previously saved text will remain."
                ReviewAction.RETRY -> "A successful new reading will replace the edits in Deep OCR."
                ReviewAction.SAVE_VISIBLE -> "Unsaved edits in the other version will be lost."
            }) },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Keep editing") } },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (action) {
                        ReviewAction.DISCARD -> close()
                        ReviewAction.RETRY -> retry()
                        ReviewAction.SAVE_VISIBLE -> saveVisible()
                    }
                }) { Text(when (action) {
                    ReviewAction.DISCARD -> "Discard"
                    ReviewAction.RETRY -> "Run again"
                    ReviewAction.SAVE_VISIBLE -> "Save visible"
                }) }
            })
    }
}
