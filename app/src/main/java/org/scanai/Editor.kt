package org.scanai

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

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

private val cropGreen = Color(0xFF51F6C5)
private val cropDark = Color(0xFF003B32)
private val cornerNames = listOf("Top left", "Top right", "Bottom right", "Bottom left")

private fun Rect.screen(point: Corner) = Offset(left + width * point.x, top + height * point.y)

private fun List<Corner>.moveCorner(index: Int, dx: Float, dy: Float): List<Corner>? {
    val from = this[index]
    val to = Corner((from.x + dx).coerceIn(0f, 1f), (from.y + dy).coerceIn(0f, 1f))
    if (from == to) return null
    return toMutableList().apply { this[index] = to }.takeIf(::validCrop)
}

private fun List<Corner>.moveEdge(edge: Int, dx: Float, dy: Float): List<Corner>? {
    val a = this[edge]
    val b = this[(edge + 1) % 4]
    val na = Corner((a.x + dx).coerceIn(0f, 1f), (a.y + dy).coerceIn(0f, 1f))
    val nb = Corner((b.x + dx).coerceIn(0f, 1f), (b.y + dy).coerceIn(0f, 1f))
    if (na == a && nb == b) return null
    return toMutableList().apply {
        this[edge] = na
        this[(edge + 1) % 4] = nb
    }.takeIf(::validCrop)
}

private fun DrawScope.drawPreview(image: ImageBitmap, left: Float, top: Float, w: Float, h: Float) {
    drawImage(image, srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
        dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
        filterQuality = FilterQuality.Low)
}

// Draw the same texture through a circular clip. No cropped bitmaps are allocated during a drag.
private fun DrawScope.drawLoupe(image: ImageBitmap, bounds: Rect, point: Corner) {
    val radius = minOf(64.dp.toPx(), size.minDimension * .24f)
    if (radius < 18.dp.toPx()) return
    val inset = radius + 8.dp.toPx()
    val top = Offset(if (point.x < .5f) size.width - inset else inset, inset)
    val center = if ((bounds.screen(point) - top).getDistance() < radius + 28.dp.toPx())
        Offset(top.x, size.height - inset) else top
    val clip = Path().apply { addOval(Rect(center, radius)) }
    val width = bounds.width * 3.5f
    val height = bounds.height * 3.5f
    drawCircle(Color.Black.copy(alpha = .55f), radius + 4.dp.toPx(), center)
    clipPath(clip) {
        drawCircle(cropDark, radius, center)
        drawPreview(image, center.x - width * point.x, center.y - height * point.y, width, height)
        for (direction in listOf(Offset(1f,0f), Offset(-1f,0f), Offset(0f,1f), Offset(0f,-1f))) {
            val start = center + direction * 4.dp.toPx()
            val end = center + direction * (radius * .72f)
            drawLine(cropDark, start, end, 3.dp.toPx())
            drawLine(cropGreen, start, end, 1.dp.toPx())
        }
    }
    drawCircle(Color.White, radius, center, style = Stroke(2.dp.toPx()))
}

@Composable
private fun CropCanvas(image: ImageBitmap, corners: List<Corner>, update: (List<Corner>) -> Unit) {
    val latest by rememberUpdatedState(corners)
    val onMove by rememberUpdatedState(update)
    // 0..3 = corners, 4..7 = edge midpoints
    var active by remember(image) { mutableIntStateOf(-1) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        if (w < 2 || h < 2) return@BoxWithConstraints
        val hitRadius = with(density) { 26.dp.toPx() }
        // Keep the area outside the photo touchable, even when using the full frame.
        val gutter = minOf(hitRadius + 1f, w * .18f, h * .18f)
        val scale = minOf((w - 2*gutter) / image.width, (h - 2*gutter) / image.height)
        val width = (image.width * scale).roundToInt().coerceAtLeast(1).toFloat()
        val height = (image.height * scale).roundToInt().coerceAtLeast(1).toFloat()
        val left = ((w-width)/2).roundToInt().toFloat()
        val top = ((h-height)/2).roundToInt().toFloat()
        val bounds = Rect(left, top, left+width, top+height)

        Canvas(Modifier.fillMaxSize().pointerInput(image, bounds) {
            awaitEachGesture {
                val down = awaitFirstDown()
                var points = latest
                val cornerIdx = points.indices.minBy { (bounds.screen(points[it]) - down.position).getDistance() }
                val cornerDist = (bounds.screen(points[cornerIdx]) - down.position).getDistance()
                var handle = if (cornerDist <= hitRadius) cornerIdx else -1
                if (handle < 0) {
                    val midIdx = (0..3).minBy { e ->
                        val a = bounds.screen(points[e])
                        val b = bounds.screen(points[(e + 1) % 4])
                        (Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f) - down.position).getDistance()
                    }
                    val a = bounds.screen(points[midIdx])
                    val b = bounds.screen(points[(midIdx + 1) % 4])
                    val midDist = (Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f) - down.position).getDistance()
                    if (midDist <= hitRadius) handle = 4 + midIdx
                }
                if (handle < 0) return@awaitEachGesture
                down.consume()
                active = handle
                try {
                    drag(down.id) { change ->
                        val delta = change.positionChange()
                        change.consume()
                        // Accumulate each event, including those between consecutive frames.
                        val moved = if (handle < 4) points.moveCorner(handle, delta.x / width, delta.y / height)
                        else points.moveEdge(handle - 4, delta.x / width, delta.y / height)
                        moved?.let {
                            points = it
                            onMove(it)
                        }
                    }
                } finally { active = -1 }
            }
        }) {
            drawPreview(image, left, top, width, height)
            val points = corners.map { bounds.screen(it) }
            val outline = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 1..3) lineTo(points[i].x, points[i].y)
                close()
            }
            val mask = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(bounds)
                addPath(outline)
            }
            drawPath(mask, Color.Black.copy(alpha=.48f))
            drawPath(outline, cropDark, style = Stroke(3.5.dp.toPx()))
            drawPath(outline, cropGreen, style = Stroke(1.8.dp.toPx()))
            for (e in 0..3) {
                val mid = Offset((points[e].x + points[(e + 1) % 4].x) / 2f, (points[e].y + points[(e + 1) % 4].y) / 2f)
                val r = if (active == 4 + e) 9.dp.toPx() else 6.5.dp.toPx()
                drawCircle(cropDark, r + 1.dp.toPx(), mid)
                drawCircle(if (active == 4 + e) cropGreen else Color.White, r, mid)
            }
            points.forEachIndexed { i, p ->
                val radius = if (active == i) 15.dp.toPx() else 11.dp.toPx()
                drawCircle(cropDark, radius + 1.dp.toPx(), p)
                drawCircle(if (active==i) cropGreen else Color.White, radius, p)
                drawCircle(cropDark, 6.dp.toPx(), p)
                drawCircle(cropGreen, 2.dp.toPx(), p)
            }
            val loupePoint = when (active) {
                in 0..3 -> corners.getOrNull(active)
                in 4..7 -> {
                    val a = corners[active - 4]
                    val b = corners[(active - 3) % 4]
                    Corner((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                }
                else -> null
            }
            loupePoint?.let { drawLoupe(image, bounds, it) }
        }
        corners.forEachIndexed { i, point ->
            val center = bounds.screen(point)
            fun nudge(dx: Float, dy: Float): Boolean {
                val moved = latest.moveCorner(i, dx / width, dy / height) ?: return false
                onMove(moved)
                return true
            }
            Spacer(Modifier.absoluteOffset {
                IntOffset((center.x-hitRadius).roundToInt(), (center.y-hitRadius).roundToInt())
            }.size(52.dp).semantics {
                contentDescription = "${cornerNames[i]} crop corner"
                stateDescription = "${(point.x*100).roundToInt()}% across, ${(point.y*100).roundToInt()}% down"
                customActions = listOf(
                    CustomAccessibilityAction("Move left") { nudge(-1f, 0f) },
                    CustomAccessibilityAction("Move right") { nudge(1f, 0f) },
                    CustomAccessibilityAction("Move up") { nudge(0f, -1f) },
                    CustomAccessibilityAction("Move down") { nudge(0f, 1f) }
                )
            })
        }
    }
}

@Composable
fun Editor(vm: ScannerModel,d: Draft,back: ()->Unit) {
    val editing = d.result==null
    // Keep the inspection point while reprocessing a filter or a fold.
    // Returning to the crop editor starts a new inspection.
    val zoom = remember(d.image,editing) { PageZoom() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=back) {
                if (editing) Icon(Icons.Default.Close,"Discard page")
                else Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back to crop")
            }
            val baseTitle = if (editing) "Crop page" else "Review"
            val title = if (vm.importRemaining > 0) "$baseTitle (+${vm.importRemaining} more)" else baseTitle
            Text(title,Modifier.weight(1f),
                style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            if (!editing) TextButton(onClick=zoom::toggle) {
                Text(if (zoom.scale>1f) "Fit" else "Zoom")
            }
            TextButton(onClick={vm.turn(d)}) { Text("Rotate") }
        }
        PageLayout(Modifier.weight(1f).fillMaxWidth(),page={ area ->
            EditorPhoto(vm,d,zoom,area)
        }) {
            EditorControls(vm,d,Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun EditorPhoto(vm: ScannerModel, d: Draft, zoom: PageZoom, modifier: Modifier) {
    val image = d.result ?: d.image
    val preview = remember(image) { image.asImageBitmap() }
    Box(modifier.background(Color(0xFF15211F)), contentAlignment=Alignment.Center) {
        if (d.result == null) CropCanvas(preview,d.corners) { vm.draft=d.copy(corners=it) }
        else InspectImage(preview,"Scanned image",zoom,Modifier.fillMaxSize().padding(10.dp))
    }
}

@Composable
private fun EditorControls(vm: ScannerModel, d: Draft, modifier: Modifier) {
    val editing = d.result == null
    Column(modifier,horizontalAlignment=Alignment.CenterHorizontally) {
        if (editing) {
            val detected = d.autoCorners
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                FilterChip(selected=d.corners==detected, enabled=detected!=null, onClick={
                    if (detected!=null) vm.draft=d.copy(corners=detected)
                }, label={ Text("Auto crop") })
                FilterChip(selected=d.corners==frame, onClick={ vm.draft=d.copy(corners=frame) },
                    label={ Text("Full page") })
                if (d.corners != frame) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        FilterChip(selected=d.shape != PaperShape.AUTO, onClick={ menu=true },
                            label={ Text(d.shape.label) }, trailingIcon={
                                Icon(Icons.Default.ArrowDropDown,"Choose page proportions")
                            })
                        DropdownMenu(expanded=menu,onDismissRequest={ menu=false }) {
                            PaperShape.entries.forEach { shape ->
                                DropdownMenuItem(text={ Text(shape.label) },onClick={
                                    menu=false
                                    vm.draft=d.copy(shape=shape)
                                })
                            }
                        }
                    }
                }
                Text(if (detected == null) "Drag to crop" else "Drag corners",
                    style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(
                value=d.readText, role=Role.Switch,
                onValueChange={ enabled ->
                    vm.ocrEnabled = enabled
                    vm.draft = d.copy(readText = enabled)
                }
            ).padding(horizontal=16.dp), verticalAlignment=Alignment.CenterVertically) {
                Text("Read text (OCR)", Modifier.weight(1f), style=MaterialTheme.typography.titleSmall)
                Switch(checked=d.readText, onCheckedChange=null)
            }
            if (d.readText) {
                PrintedTextPicker(d.language, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    convertManipuri = d.manipuri, offerConversion = true) { lang, convert ->
                    vm.draft = d.copy(language = lang, manipuri = convert)
                }
                if (d.manipuri) Text("Bengali script → Meitei Mayek draft",
                    style=MaterialTheme.typography.bodySmall)
                else if (d.language == Language.MAYEK) Text("Experimental OCR · check each line",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal=6.dp),
            horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            Filter.entries.forEach { f ->
                val selected = d.filter == f
                val colors = MaterialTheme.colorScheme
                val shape = RoundedCornerShape(18.dp)
                Box(Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).clip(shape)
                    .selectable(selected,role=Role.RadioButton) {
                        if (!selected) {
                            val next = d.copy(filter=f,result=null)
                            if (editing) vm.draft=next else vm.preview(next)
                        }
                    },contentAlignment=Alignment.Center) {
                    Text(f.label,style=MaterialTheme.typography.labelLarge,
                        color=if (selected) colors.onPrimary else colors.onSurfaceVariant,
                        modifier=Modifier.background(if (selected) colors.primary else Color.Transparent,shape)
                            .padding(horizontal=8.dp,vertical=7.dp))
                }
            }
        }
        if (d.filter == Filter.SMART) {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(
                value=d.smoothWrinkles,role=Role.Switch,
                onValueChange={ enabled ->
                    val next=d.copy(smoothWrinkles=enabled,result=null)
                    if (editing) vm.draft=next else vm.preview(next)
                }
            ).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Smooth wrinkles",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                Switch(checked=d.smoothWrinkles,onCheckedChange=null)
            }
        }
        Button(onClick={ if (editing) vm.preview(d) else vm.commit(d, runOcr = d.readText) },
            modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp).fillMaxWidth().heightIn(min=52.dp)) {
            Text(when {
                editing -> "Preview page"
                !d.readText -> "Save page"
                d.manipuri -> "Save and review Mayek"
                else -> "Save and read text"
            })
        }
    }
}
