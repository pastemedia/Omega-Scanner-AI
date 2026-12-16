package org.scanai

import android.graphics.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class BoundaryTest {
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
