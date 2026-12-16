package org.scanai

import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.exp
import kotlin.math.roundToInt

class FoldLightingTest {
    @Test fun preservesSoftGrayRulesBothOnFlatPaperAndAcrossAFold() {
        assertTrue(OpenCVLoader.initLocal())
        for (fold in listOf(false,true)) for (transpose in listOf(false,true)) {
            val page = Mat(640,480,CvType.CV_8UC4)
            val dst = Mat()
            try {
                val row = DoubleArray(page.cols()) { x ->
                    val dx = (x-240)/10.0
                    240 * if (fold) 1-.38*exp(-dx*dx) else 1.0
                }
                val data = ByteArray(page.cols()*4)
                for (y in 0 until page.rows()) {
                    for (x in row.indices) {
                        val ink = x in 150..330 && y in 300..309
                        val v = (row[x] * if (ink) .75 else 1.0).roundToInt().toByte()
                        for (c in 0..2) data[4*x+c] = v
                        data[4*x+3] = -1
                    }
                    page.put(y,0,data)
                }
                Imgproc.GaussianBlur(page,page,Size(13.0,13.0),2.0)
                if (transpose) Core.transpose(page,page)
                val result = enhance(page,Filter.SMART,dst)
                fun tone(y: Int) = if (transpose) result.get(240,y)[0] else result.get(y,240)[0]
                val paper = tone(225)
                val rule = tone(305)
                assertTrue("Fold left on blank paper at $paper, fold=$fold, transpose=$transpose",paper > 225)
                assertTrue("Gray rule washed out at $rule",paper-rule > 40)
            } finally {
                dst.release()
                page.release()
            }
        }
    }
}
