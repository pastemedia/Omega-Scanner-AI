package org.scanai

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// A landscape phone or a split-screen window can be shorter than the
// controls. Keep the document visible and let just the actions scroll.
@Composable
internal fun PageLayout(
    modifier: Modifier,
    page: @Composable (Modifier) -> Unit,
    controls: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(modifier) {
        val scroll = rememberScrollState()
        if (maxHeight < 410.dp && maxWidth >= 460.dp) {
            val panelWidth = minOf(maxWidth*.5f,320.dp)
            Row(Modifier.fillMaxSize()) {
                page(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(panelWidth).fillMaxHeight()
                    .verticalScroll(scroll),verticalArrangement=Arrangement.Center,content=controls)
            }
        } else {
            val limit = maxHeight*.68f
            Column(Modifier.fillMaxSize()) {
                page(Modifier.fillMaxWidth().weight(1f))
                Column(Modifier.fillMaxWidth().heightIn(max=limit).verticalScroll(scroll),content=controls)
            }
        }
    }
}

@Stable
internal class PageZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    private var pan by mutableStateOf(Offset.Zero)

    // Bound motion to the fitted page itself. A narrow receipt should
    // stay centered until it actually fills the width of the viewer.
    fun translation(view: IntSize, image: IntSize, offset: Offset = pan): Offset {
        if (view.width == 0 || view.height == 0) return Offset.Zero
        val fit = minOf(view.width.toFloat()/image.width,view.height.toFloat()/image.height)
        val x = ((image.width*fit*scale-view.width)/2).coerceAtLeast(0f)
        val y = ((image.height*fit*scale-view.height)/2).coerceAtLeast(0f)
        return Offset(offset.x.coerceIn(-x,x),offset.y.coerceIn(-y,y))
    }

    fun change(view: IntSize, image: IntSize, focus: Offset, delta: Offset, factor: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        val next = (scale*factor).coerceIn(1f,6f)
        val relative = focus - Offset(view.width/2f,view.height/2f)
        val proposed = relative + (translation(view,image)-relative)*(next/scale) + delta
        scale = next
        pan = translation(view,image,proposed)
    }

    fun toggle() {
        scale = if (scale > 1f) 1f else 3f
        pan = Offset.Zero
    }
}

@Composable
internal fun InspectImage(image: ImageBitmap, description: String, zoom: PageZoom, modifier: Modifier) {
    val pixels = IntSize(image.width,image.height)
    Box(modifier.clipToBounds().semantics {
        stateDescription = "Zoom ${(zoom.scale*100).roundToInt()}%"
        customActions = listOf(CustomAccessibilityAction(if (zoom.scale>1f) "Fit page" else "Zoom in") {
            zoom.toggle()
            true
        })
    }.pointerInput(zoom,pixels) {
        detectTapGestures(onDoubleTap = { point ->
            if (zoom.scale>1f) zoom.toggle()
            else zoom.change(size,pixels,point,Offset.Zero,3f)
        })
    }.pointerInput(zoom,pixels) {
        detectTransformGestures { center, delta, factor, _ ->
            zoom.change(size,pixels,center,delta,factor)
        }
    }) {
        Image(image,description,Modifier.fillMaxSize().graphicsLayer {
            val translation = zoom.translation(IntSize(size.width.roundToInt(),size.height.roundToInt()),pixels)
            scaleX = zoom.scale
            scaleY = zoom.scale
            translationX = translation.x
            translationY = translation.y
        })
    }
}
