package org.scanai

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PerspectiveTest {
    // Physical projection of an arbitrary rectangle in front of a pinhole camera.
    // Apply pitch about X and then yaw about Y. Offset the sheet from the axis.
    private fun photo(k: Double, pitch: Double, yaw: Double, focal: Double): List<Corner> {
        val rx = Math.toRadians(pitch)
        val ry = Math.toRadians(yaw)
        return frame.map {
            val x = (it.x-.5)*.59*k
            val y = (it.y-.5)*.59
            val depth = 1-x*sin(ry)+y*sin(rx)*cos(ry)
            val u = (x*cos(ry)+y*sin(rx)*sin(ry)+.013)*focal/depth
            val v = (y*cos(rx)-.03)*focal/depth
            Corner((.5+u*1600/1199).toFloat(),(.5+v*1600/1599).toFloat())
        }
    }

    @Test fun bundledNetworkMatchesPythonInference() {
        val x = doubleArrayOf(.010050213413137922,.006974648256447849,
            7.009670345887119e-5,-.0028014883993324343,-.9162907318741551,.25496419233150797)
        assertEquals(.8248203193310860,cameraFocal(x),1e-9)
    }

    @Test fun rectifiesForeshorteningWithoutAssumingAStandardSheet() {
        for (ratio in listOf(.306,.633,.79)) for (f in listOf(.68,.89,1.08)) {
            val p = photo(ratio,32.0,-24.0,f)
            assertTrue(validCrop(p))
            val actual = requireNotNull(metricAspect(p,1200,1600))
            assertEquals(ratio,actual,ratio*.03)
            val rotated = requireNotNull(metricAspect(rotateCorners(p),1600,1200))
            assertEquals(1.0,actual*rotated,1e-5)
        }
    }

    @Test fun frontViewAndSingleAxisTiltAreWellDefined() {
        val flat = photo(.64,0.0,0.0,.78)
        assertEquals(.64,requireNotNull(metricAspect(flat,1200,1600)),1e-5)
        val tilted = photo(.64,42.0,0.0,.81)
        assertEquals(.64,requireNotNull(metricAspect(tilted,1200,1600)),.025)
        val telephoto = photo(.64,38.0,0.0,1.18)
        assertEquals(.64,requireNotNull(metricAspect(telephoto,1200,1600,1.18)),.02)
    }

    @Test fun explicitShapesRespectOrientationAndFullImage() {
        val p = photo(.7,38.0,23.0,.85)
        assertEquals(210.0/297,pageAspect(p,1200,1600,.85,PaperShape.A4,null),1e-9)
        assertEquals(11.0/8.5,pageAspect(rotateCorners(p),1600,1200,1.2,PaperShape.LETTER,null),1e-9)
        assertEquals(.85,pageAspect(p,1200,1600,.85,PaperShape.EDGES,null),0.0)
        assertEquals(.75,pageAspect(frame,1200,1600,.75,PaperShape.LEGAL,null),0.0)
    }

    @Test fun impossibleGeometryAndInvalidCameraTagsFallBackSafely() {
        for (n in listOf(-1,0,65535)) assertNull(equivalentFocal(n,1200,1600))
        assertEquals(equivalentFocal(28,1200,1600),equivalentFocal(28,1600,1200))
        assertNull(metricAspect(frame.reversed(),500,500))
        val shear = listOf(Corner(0f,0f),Corner(.5f,0f),Corner(1f,1f),Corner(.5f,1f))
        assertNull(metricAspect(shear,500,500))
        assertEquals(.47,pageAspect(shear,500,500,.47,PaperShape.AUTO,null),0.0)
    }
}
