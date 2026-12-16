package org.scanai

import android.graphics.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class BoundaryTest {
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
