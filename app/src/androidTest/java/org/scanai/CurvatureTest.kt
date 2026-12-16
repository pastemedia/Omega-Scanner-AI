package org.scanai

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

class CurvatureTest {
    @Before fun loadOpenCV() {
        assertTrue(OpenCVLoader.initLocal())
    }

    // Variable-height strokes terminate on known baselines. Include a last
    // partial remap band and marks on the very first and last rows.
    private val width = 672
    private val height = 851
    private val lines = 68..782 step 34

    private fun bend(x: Int) = 8*cos(2*PI*x/width)

    private fun sheet(shift: (x: Int, y: Int) -> Double?): Mat {
        val pixels = ByteArray(width*height) { -1 }
        for (base in lines) for (x in 56 until width-56) {
            if (x%10 >= 4) continue
            val row = base+(shift(x,base) ?: continue).roundToInt()
            for (d in 0..8+((x/10+base)%6)) pixels[(row-d)*width+x] = 24
        }
        return Mat(height,width,CvType.CV_8UC1).apply { put(0,0,pixels) }
    }

    @Test fun correctsSharedBendAndTiltWhileRetainingColoredMargins() {
        val page = sheet { x,_ -> bend(x)+.02*(x-width/2) }
        try {
            Imgproc.cvtColor(page,page,Imgproc.COLOR_GRAY2RGB)
            page.put(0,110,244.0,22.0,36.0)
            page.put(height-1,431,17.0,39.0,210.0)
            val result = requireNotNull(flattenText(page))
            try {
                assertEquals(page.size(),result.size())
                assertEquals(page.type(),result.type())
                assertArrayEquals(page.get(0,110),result.get(0,110),0.0)
                assertArrayEquals(page.get(height-1,431),result.get(height-1,431),0.0)
                val data = ByteArray(width*height*3)
                result.get(0,0,data)
                for (base in lines) {
                    val bottoms = (81..591 step 10).map { x ->
                        (base+14 downTo base-14).first { y ->
                            (data[3*(y*width+x)].toInt() and 255)<128
                        }
                    }
                    assertTrue("Baseline $base spans ${bottoms.min()}..${bottoms.max()}",
                        bottoms.max()-bottoms.min() <= 3)
                }
            } finally { result.release() }
        } finally { page.release() }
    }

    @Test fun declinesFlatTiltedAndConflictingRows() {
        val pages = listOf(
            sheet { _,_ -> 0.0 },
            sheet { x,_ -> .06*(x-width/2) },
            sheet { x,y -> if (y < height/2) bend(x) else -bend(x) },
            // Two flat columns with different vertical starting positions.
            sheet { x,_ -> when {
                abs(x-width/2) < 14 -> null
                x < width/2 -> 0.0
                else -> 8.0
            } }
        )
        for (page in pages) {
            try { assertNull(flattenText(page)) } finally { page.release() }
        }
    }

    @Test fun skipsStaggeredCellsInsideStraightRules() {
        // Each column is individually flat, with different cell padding.
        val page = sheet { x,_ -> bend(56+((x-56)/112.0).roundToInt()*112) }
        try {
            for (base in lines) {
                val y = base+10.0
                Imgproc.line(page,Point(52.0,y),Point(619.0,y),Scalar.all(26.0))
            }
            assertNull(flattenText(page))
        } finally { page.release() }
    }

    @Test fun skipsIndependentColumnsButKeepsOrdinaryTilt() {
        val columns = sheet { x,_ ->
            val cell = (x-56)/112
            if ((x-56)%112 < 10) null else bend(112+cell*112)
        }
        val tilted = sheet { x,_ -> .06*(x-width/2) }
        try {
            assertNull(flattenText(columns))
            assertEquals(0.0,skewDegrees(columns),.001)
            assertEquals(Math.toDegrees(atan(.06)),skewDegrees(tilted),.2)
        } finally {
            columns.release()
            tilted.release()
        }
    }

    @Test fun straightensShortTiltedLinesWithWideMargins() {
        val page = sheet { x,y ->
            if (x < 385 && y in 136..340 && y%68 == 0) .13*(x-56) else null
        }
        try {
            assertEquals(Math.toDegrees(atan(.13)),skewDegrees(page),.2)
        } finally { page.release() }
    }

    @Test fun skipsDecorativeWavesWithoutPrintedStrokes() {
        val pixels = ByteArray(width*height) { -1 }
        for (base in 50 until 800 step 27) for (x in 47 until 625) {
            val row = base+(11*sin(5*PI*x/width)).roundToInt()
            pixels[row*width+x] = 26
            pixels[(row+1)*width+x] = 26
        }
        val page = Mat(height,width,CvType.CV_8UC1)
        try {
            page.put(0,0,pixels)
            assertNull(flattenText(page))
            assertEquals(0.0,skewDegrees(page),.001)
        } finally { page.release() }
    }
}
