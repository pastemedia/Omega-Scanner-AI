package org.scanai

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun Languages(lang: Language, change: (Language)->Unit) {
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        Text("Text",Modifier.padding(end=6.dp))
        Language.entries.forEach { l ->
            FilterChip(lang==l,{ change(l) },{ Text(l.label) })
        }
    }
}

@Composable
fun Editor(vm: ScannerModel,d: Draft,back: ()->Unit) {
    val image = d.result ?: d.image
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
                Image(image.asImageBitmap(),"Scanned image",Modifier.fillMaxSize())
                if (editing) Canvas(Modifier.fillMaxSize().pointerInput(image) {
                    var index = 0
                    detectDragGestures(onDragStart={ start ->
                        index = latest.corners.indices.minBy {
                            val pt = latest.corners[it]
                            (Offset(pt.x*size.width,pt.y*size.height)-start).getDistance()
                        }
                    }) { change,drag ->
                        change.consume()
                        val points = latest.corners.toMutableList()
                        val old = points[index]
                        points[index]=Corner((old.x+drag.x/size.width).coerceIn(0f,1f),
                            (old.y+drag.y/size.height).coerceIn(0f,1f))
                        if (validCrop(points)) vm.draft=latest.copy(corners=points)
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
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Language.entries.forEach { l ->
                    FilterChip(!d.manipuri && d.language==l,
                        { vm.draft=d.copy(language=l,manipuri=false) },{ Text(l.label) })
                }
                FilterChip(d.manipuri,
                    { vm.draft=d.copy(language=Language.BENGALI,manipuri=true) },{ Text("Manipuri") })
            }
            if (d.manipuri) Text("Bengali script → Meitei Mayek draft",
                style=MaterialTheme.typography.bodySmall)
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
