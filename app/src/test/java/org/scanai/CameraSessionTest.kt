package org.scanai

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class CameraSessionTest {
    @Test fun staleAnalysisAndResetRequireFreshFrames() {
        val gate = AutoShutter()
        assertFalse(gate.ready(frame,0,20))
        assertFalse(gate.ready(frame,800,820))
        gate.reset(1000)
        assertFalse(gate.ready(frame,990,1010))
        assertFalse(gate.ready(frame,1100,1120))
        assertFalse(gate.ready(frame,2100,2600))
        assertFalse(gate.ready(frame,2700,2710))
        assertTrue(gate.ready(frame,3660,3670))
        assertFalse(gate.ready(null,3850,3860))
        assertFalse(gate.ready(frame,4000,4010))
    }

    @Test fun onlyCompleteOnscreenOutlinesQualify() {
        val xy = floatArrayOf(0f,10f,310f,10f,320f,210f,12f,240f)
        assertTrue(visibleOutline(xy,320,240))
        assertFalse(visibleOutline(xy,319,240))
        assertFalse(visibleOutline(xy,320,239))
        assertFalse(visibleOutline(xy,0,0))
        xy[0] = Float.NaN
        assertFalse(visibleOutline(xy,320,240))
    }

    @Test fun meteringRespectsViewportOffsetAndRowPadding() {
        val stride = 384
        val offset = stride*100+70
        val input = ByteBuffer.allocateDirect(stride*200)
        for (row in 0 until 100) for (x in 0 until 240)
            input.put(offset+row*stride+x,180.toByte())
        input.position(offset)
        assertNull(qualityHint(input,stride,240,100,frame))
        assertEquals(offset,input.position())
    }
}
