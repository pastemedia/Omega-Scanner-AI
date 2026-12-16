package org.scanai

import android.graphics.*
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class PerspectiveDeviceTest {
    @Test fun autoCropRestoresTheShapeOfAnObliqueSheet() {
        assertTrue(OpenCVLoader.initLocal())
        val image = Bitmap.createBitmap(1200,1600,Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.DKGRAY)
            // A 0.62:1 sheet at 38 degrees pitch, -21 degrees yaw, f=1392 pixels.
            val corners = floatArrayOf(430.9f,321.9f,986.1f,391.7f,733.2f,1027.7f,318.5f,1054.8f)
            val projection = Matrix()
            assertTrue(projection.setPolyToPoly(floatArrayOf(0f,0f,620f,0f,620f,1000f,0f,1000f),
                0,corners,0,4))
            canvas.concat(projection)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawRect(0f,0f,620f,1000f,paint)
            paint.color = Color.BLACK
            for (x in listOf(16f,604f)) for (y in listOf(16f,984f)) canvas.drawCircle(x,y,8f,paint)
            val automatic = requireNotNull(detect(image))
            val page = process(image,automatic,Filter.SMART)
            try {
                assertEquals(.62,page.width.toDouble()/page.height,.018)
                for (x in listOf(16,604)) for (y in listOf(16,984)) {
                    assertTrue(Color.red(page.getPixel(x*page.width/620,y*page.height/1000)) < 90)
                }
            } finally { page.recycle() }
            val letter = process(image,automatic,Filter.ORIGINAL,PaperShape.LETTER,null)
            try { assertEquals(8.5/11,letter.width.toDouble()/letter.height,.003) }
            finally { letter.recycle() }
        } finally { image.recycle() }
    }

    @Test fun seesAPalePageOnAUniformLightingRamp() {
        assertTrue(OpenCVLoader.initLocal())
        val bytes = java.nio.ByteBuffer.allocateDirect(640*480)
        for (y in 0 until 480) for (x in 0 until 640) {
            val paper = x in 65..570 && y in 40..433
            bytes.put((224-x/16-y/12 + if (paper) 11 else 0).toByte())
        }
        bytes.rewind()
        val p = requireNotNull(detectLuma(bytes,640,640,480))
        assertEquals(64.5f, p[0].x*639,2f)
        assertEquals(433.5f,p[2].y*479,2f)
    }
}
