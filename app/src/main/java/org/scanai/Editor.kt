package org.scanai

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PrintedTextPicker(
    lang: Language,
    modifier: Modifier = Modifier,
    convertManipuri: Boolean = false,
    offerConversion: Boolean = false,
    select: (Language, Boolean) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = when {
        convertManipuri -> "Manipuri · Bengali script"
        lang == Language.BENGALI -> "Bengali · বাংলা"
        else -> lang.label
    }
    OutlinedButton(onClick = { open = true }, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Text(if (offerConversion) "Printed text · $label" else label,
            Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Default.ArrowDropDown, contentDescription = "Choose printed text")
    }
    if (open) {
        AlertDialog(onDismissRequest = { open = false },
            title = { Text("Printed text") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    @Composable fun option(language: Language, title: String, help: String = "",
                                           convert: Boolean = false) {
                        val selected = lang == language && convertManipuri == convert
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton) {
                            open = false
                            select(language, convert)
                        }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = null)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    option(Language.ENGLISH, "English")
                    option(Language.BENGALI, "Bengali · বাংলা")
                    option(Language.MAYEK, "Meitei Mayek",
                        "Read printed Meitei Mayek directly. Experimental.")
                    if (offerConversion) {
                        option(Language.BENGALI, "Manipuri · Bengali script",
                            "Read Bengali letters and create a separate Meitei Mayek draft.", convert = true)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } })
    }
}

@Composable
fun Editor(vm: ScannerModel,d: Draft,back: ()->Unit) {
    val image = d.result ?: d.image
    val preview = remember(image) { image.asImageBitmap() }
    val latest by rememberUpdatedState(d)
    val editing = d.result==null
    Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=back) { Text(if (editing) "Discard" else "Back") }
            Spacer(Modifier.weight(1f))
            Text(if (editing) "Crop page" else "Review",fontWeight=FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={vm.turn(d)}) { Text("Rotate") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF15211F)).padding(22.dp),
            contentAlignment=Alignment.Center) {
            Box(Modifier.aspectRatio(image.width.toFloat()/image.height)) {
                Image(preview,"Scanned image",Modifier.fillMaxSize())
                if (editing) Canvas(Modifier.fillMaxSize().pointerInput(image) {
                    var index = 0
                    var corners = latest.corners
                    detectDragGestures(onDragStart={ start ->
                        corners = latest.corners
                        index = corners.indices.minBy {
                            val pt = corners[it]
                            (Offset(pt.x*size.width,pt.y*size.height)-start).getDistance()
                        }
                    }) { change,drag ->
                        change.consume()
                        // More than one pointer event can arrive before the next recomposition.
                        val points = corners.toMutableList()
                        val old = points[index]
                        points[index]=Corner((old.x+drag.x/size.width).coerceIn(0f,1f),
                            (old.y+drag.y/size.height).coerceIn(0f,1f))
                        if (validCrop(points)) {
                            corners=points
                            vm.draft=latest.copy(corners=points)
                        }
                    }
                }) {
                    val points=d.corners.map { Offset(size.width*it.x,size.height*it.y) }
                    val color=Color(0xFF00D1A1)
                    val outline=Path().apply {
                        moveTo(points.first().x,points.first().y)
                        points.drop(1).forEach { lineTo(it.x,it.y) }
                        close()
                    }
                    drawPath(outline,color.copy(alpha=.12f))
                    drawPath(outline,color,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    points.forEach {
                        drawCircle(Color.White,10.dp.toPx(),it)
                        drawCircle(Color(0xFF006956),7.dp.toPx(),it)
                    }
                }
            }
        }
        if (editing) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Drag corners to adjust")
                TextButton(onClick={vm.draft=d.copy(corners=frame)}) { Text("Full page") }
            }
        } else {
            PrintedTextPicker(d.language, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                convertManipuri = d.manipuri, offerConversion = true) { lang, convert ->
                vm.draft = d.copy(language = lang, manipuri = convert)
            }
            if (d.manipuri) Text("Bengali script → Meitei Mayek draft",
                style=MaterialTheme.typography.bodySmall)
            else if (d.language == Language.MAYEK) Text("Experimental OCR · check each line",
                style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Filter.entries.forEach { f ->
                FilterChip(d.filter==f,{
                    if (d.filter==f) return@FilterChip
                    val next=d.copy(filter=f,result=null)
                    if (editing) vm.draft=next else vm.preview(next)
                },{ Text(f.label) })
            }
        }
        Button(onClick={ if (editing) vm.preview(d) else vm.commit(d) },
            modifier=Modifier.padding(12.dp).fillMaxWidth().height(52.dp)) {
            Text(if (editing) "Preview page" else if (d.manipuri) "Save and review Mayek" else "Save and read text")
        }
    }
}
