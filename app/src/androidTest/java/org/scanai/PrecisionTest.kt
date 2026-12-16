package org.scanai

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc

class PrecisionTest {
    @Before fun loadOpenCV() {
        assertTrue(OpenCVLoader.initLocal())
    }

    // Native pixels are centered at integer positions. The paper starts
    // halfway between the last background pixel and the first paper pixel.
    private fun corner(x: Float, y: Float) = Corner(x/1199f, y/899f)

    @Test fun locatesSubpixelSidesDespiteAGapAndNearbyPrintedRules() {
        val page = Mat(900,1200,CvType.CV_8UC1,Scalar.all(45.0))
        try {
            Imgproc.rectangle(page,Point(120.0,90.0),Point(1079.0,809.0),Scalar.all(220.0),-1)
            Imgproc.rectangle(page,Point(130.0,100.0),Point(1069.0,799.0),Scalar.all(15.0),2)
            Imgproc.rectangle(page,Point(96.0,330.0),Point(140.0,470.0),Scalar.all(45.0),-1)
            val coarse = listOf(corner(122f,88f),corner(1077f,92f),corner(1081f,808f),corner(118f,812f))
            val actual = requireNotNull(preciseOutline(page,coarse))
            val expected = listOf(corner(119.5f,89.5f),corner(1079.5f,89.5f),
                corner(1079.5f,809.5f),corner(119.5f,809.5f))
            for (i in actual.indices) {
                assertEquals(expected[i].x*1199,actual[i].x*1199,.2f)
                assertEquals(expected[i].y*899,actual[i].y*899,.2f)
            }
        } finally { page.release() }
    }

    @Test fun handlesPerspectiveAndDarkStock() {
        val page = Mat(900,1200,CvType.CV_8UC1,Scalar.all(225.0))
        val shape = MatOfPoint(Point(293.0,160.0),Point(987.0,63.0),Point(1108.0,793.0),Point(66.0,738.0))
        try {
            Imgproc.fillConvexPoly(page,shape,Scalar.all(62.0))
            val coarse = listOf(corner(291f,158f),corner(989f,65f),corner(1106f,795f),corner(68f,736f))
            val actual = requireNotNull(preciseOutline(page,coarse))
            for ((i,p) in shape.toList().withIndex()) {
                assertEquals(p.x.toFloat(),actual[i].x*1199,1.5f)
                assertEquals(p.y.toFloat(),actual[i].y*899,1.5f)
            }
        } finally {
            shape.release()
            page.release()
        }
    }

    @Test fun declinesUniformPaperAndPrintedFrameWithoutAnOuterEdge() {
        val page = Mat(900,1200,CvType.CV_8UC1,Scalar.all(235.0))
        try {
            val coarse = listOf(corner(120f,90f),corner(1080f,90f),corner(1080f,810f),corner(120f,810f))
            assertNull(preciseOutline(page,coarse))
            Imgproc.rectangle(page,Point(120.0,90.0),Point(1080.0,810.0),Scalar.all(0.0),2)
            assertNull(preciseOutline(page,coarse))
        } finally { page.release() }
    }
}
