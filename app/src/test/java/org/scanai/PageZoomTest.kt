package org.scanai

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PageZoomTest {
    private val view = IntSize(400,600)
    private val center = Offset(200f,300f)

    @Test fun zoomsAboutTappedPointAndResets() {
        val zoom = PageZoom()
        zoom.change(view,view,Offset(125f,350f),Offset.Zero,3f)
        assertEquals(3f,zoom.scale)
        assertEquals(Offset(150f,-100f),zoom.translation(view,view))
        zoom.toggle()
        assertEquals(1f,zoom.scale)
        assertEquals(Offset.Zero,zoom.translation(view,view))
    }

    @Test fun narrowReceiptCannotBePannedOffScreen() {
        val zoom = PageZoom()
        val receipt = IntSize(100,1200)
        zoom.change(view,receipt,center,Offset(800f,-1500f),12f)
        assertEquals(6f,zoom.scale)
        assertEquals(Offset(0f,-1500f),zoom.translation(view,receipt))
        val smaller = IntSize(300,200)
        assertEquals(Offset(0f,-500f),zoom.translation(smaller,receipt))
        zoom.change(smaller,receipt,center,Offset.Zero,.05f)
        assertEquals(Offset.Zero,zoom.translation(smaller,receipt))
    }

    @Test fun boundsDependOnPrintedPageAndSurviveFilterChanges() {
        val zoom = PageZoom()
        val wide = IntSize(2400,600)
        zoom.toggle()
        zoom.change(view,wide,center,Offset(1200f,250f),1f)
        assertEquals(Offset(400f,0f),zoom.translation(view,wide))
        assertEquals(Offset(400f,0f),zoom.translation(view,IntSize(1200,300)))
        zoom.change(view,wide,center,Offset.Zero,Float.NaN)
        assertEquals(3f,zoom.scale)
    }
}
