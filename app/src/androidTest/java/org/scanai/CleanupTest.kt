package org.scanai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class CleanupTest {
    @Test fun balancesWarmPaperWhileKeepingFaintRulesAndColoredStamps() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(800,1000,Bitmap.Config.ARGB_8888)
        val page = Canvas(source)
        val paint = Paint()
        paint.shader = LinearGradient(0f,0f,800f,0f,Color.rgb(244,222,190),Color.rgb(148,135,116),Shader.TileMode.CLAMP)
        page.drawPaint(paint)
        paint.shader = null
        paint.color = Color.argb(64,0,0,0)
        page.drawRect(100f,200f,700f,203f,paint)
        paint.color = Color.rgb(140,28,28)
        page.drawRect(140f,400f,232f,460f,paint)
        paint.color = Color.rgb(20,35,106)
        page.drawRect(580f,580f,646f,626f,paint)
        val original = source.getPixel(680,365)
        val scan = process(source,frame,Filter.SMART)
        try {
            assertEquals(source.width,scan.width)
            assertEquals(source.height,scan.height)
            assertEquals(original,source.getPixel(680,365))
            for (x in listOf(120,680)) {
                val blank = scan.getPixel(x,365)
                assertTrue(Color.red(blank) >= 245 && Color.green(blank) >= 245 && Color.blue(blank) >= 245)
                assertTrue(Color.green(blank)-Color.green(scan.getPixel(x,201)) > 70)
            }
            val red = scan.getPixel(190,430)
            val blue = scan.getPixel(610,600)
            assertTrue(Color.red(red)-Color.green(red) > 100)
            assertTrue(Color.blue(blue)-Color.red(blue) > 100)
        } finally {
            scan.recycle()
            source.recycle()
        }
    }

    @Test fun darkPhotoBypassesPaperCorrection() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(256,320,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(40,48,45))
        canvas.drawRect(40f,80f,150f,180f,Paint().apply { color = Color.LTGRAY })
        val output = process(source,frame,Filter.SMART)
        try {
            assertTrue(source.sameAs(output))
        } finally {
            output.recycle()
            source.recycle()
        }
    }
}
