package org.scanai

import android.graphics.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class BoundaryTest {
    @Test fun interruptedPerspectiveEdgesDoNotRequireOneConnectedContour() {
        assertTrue(OpenCVLoader.initLocal())
        val image = ByteBuffer.allocateDirect(640*480)
        for (y in 0 until 480) for (x in 0 until 640) {
            val page = x >= 88+y/14 && x <= 560-y/12 && y >= 45+x/18 && y <= 425-x/24
            // Two obstructions interrupt every edge of the tilted sheet.
            val hidden = x in 296..344 || y in 216..264
            image.put((if (page && !hidden) 215 else 100).toByte())
        }
        image.rewind()
        val points = requireNotNull(detectLuma(image,640,640,480))
        val expected = listOf(Corner(91f,50f),Corner(554f,75f),Corner(527f,404f),Corner(118f,421f))
        points.forEachIndexed { i, p ->
            assertEquals(expected[i].x,p.x*639,3f)
            assertEquals(expected[i].y,p.y*479,3f)
        }
    }

    @Test fun rejectsWideDarkRulesSurroundedByWhitePaper() {
        assertTrue(OpenCVLoader.initLocal())
        val image = ByteBuffer.allocateDirect(640*480)
        for (y in 0 until 480) for (x in 0 until 640) {
            val rule = x in 90..550 && y in 60..420 && (x !in 114..526 || y !in 84..396)
            image.put((if (rule) 44 else 235).toByte())
        }
        image.rewind()
        assertNull(detectLuma(image,640,640,480))
    }

    @Test fun recoversStraightSidesAndIgnoresPrintedTables() {
        assertTrue(OpenCVLoader.initLocal())
        val image = Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.DKGRAY)
        paint.color = Color.WHITE
        canvas.drawRoundRect(70f,50f,570f,430f,22f,22f,paint)
        // Interrupt the middle of one edge without changing the expected page corners.
        paint.color = Color.DKGRAY
        canvas.drawRect(50f,170f,88f,230f,paint)
        val corners = requireNotNull(detect(image))
        val expected = listOf(Corner(70f,50f),Corner(570f,50f),Corner(570f,430f),Corner(70f,430f))
        for ((i,point) in corners.withIndex()) {
            assertEquals(expected[i].x,point.x*639,2f)
            assertEquals(expected[i].y,point.y*479,2f)
        }
        canvas.drawColor(Color.WHITE)
        paint.strokeWidth = 3f
        repeat(11) { i -> canvas.drawLine(70f+i*50,50f,70f+i*50,430f,paint) }
        repeat(20) { i -> canvas.drawLine(70f,50f+i*20,570f,50f+i*20,paint) }
        assertNull(detect(image))
        image.recycle()
    }

    @Test fun faintEdgesAndPrintedBlocks() {
        assertTrue(OpenCVLoader.initLocal())
        val image = Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val path = Path().apply {
            moveTo(96f,40f)
            lineTo(540f,60f)
            lineTo(574f,407f)
            lineTo(75f,429f)
            close()
        }
        canvas.drawColor(Color.rgb(230,230,230))
        canvas.drawPath(path,Paint().apply { color = Color.rgb(242,242,242) })
        val edges = requireNotNull(detect(image))
        assertTrue(edges.first().distance(Corner(.15f,.083f)) < .02f)
        canvas.drawColor(Color.WHITE)
        canvas.drawPath(path,Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f })
        assertNull(detect(image))
        canvas.drawColor(Color.WHITE)
        val ink = Paint().apply { strokeWidth = 3f }
        repeat(60) { i -> canvas.drawLine(132f,74f+5*i,495f,74f+5*i,ink) }
        assertNull(detect(image))
        image.recycle()
    }

    @Test fun readsPaddedCameraRowsWithoutWritingToTheBuffer() {
        assertTrue(OpenCVLoader.initLocal())
        val bytes = ByteArray(672*480)
        for (y in 0 until 480) for (x in 0 until 640) {
            bytes[672*y+x] = (if (x in 101..539 && y in 41..439) 220 else 40).toByte()
        }
        val input = ByteBuffer.allocateDirect(bytes.size)
        input.put(bytes)
        input.rewind()
        val points = requireNotNull(detectLuma(input,672,640,480))
        assertTrue(points.first().distance(Corner(.158f,.086f)) < .02f)
        assertEquals(0,input.position())
        val unchanged = ByteArray(bytes.size)
        input.get(unchanged)
        assertArrayEquals(bytes,unchanged)
    }
}
