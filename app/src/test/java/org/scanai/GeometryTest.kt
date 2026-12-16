package org.scanai

import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    @Test fun clockwiseTurnKeepsTopLeftFirstAndIsReversible() {
        val p = listOf(Corner(.125f,.25f), Corner(.875f,.125f), Corner(.75f,.875f), Corner(.25f,.75f))
        val turned = rotateCorners(p)
        assertEquals(listOf(Corner(.25f,.25f), Corner(.75f,.125f), Corner(.875f,.875f), Corner(.125f,.75f)),turned)
        assertEquals(p,rotateCorners(rotateCorners(rotateCorners(turned))))
        assertEquals(frame,rotateCorners(frame))
    }

    @Test fun automaticCropAnglesUseImageAspectRatio() {
        val skewed = listOf(Corner(.1f,.1f), Corner(.6f,.1f), Corner(.9f,.9f), Corner(.4f,.9f))
        assertEquals(skewed,pageCorners(skewed,.75f))
        // The same normalized corners on a panorama form an implausibly acute angle.
        assertNull(pageCorners(skewed,4f))
        assertNull(pageCorners(skewed,0f))
    }

    @Test fun scanResolutionReflectsHeapAndLowRamFlag() {
        assertEquals(2400,scanLimit(191,false))
        assertEquals(2880,scanLimit(192,false))
        assertEquals(2880,scanLimit(255,false))
        assertEquals(3508,scanLimit(256,false))
        assertEquals(2400,scanLimit(512,true))
    }

    @Test fun scalePreservesSmallImagesAndLimitsBothLandscapeAndPortrait() {
        assertEquals(1.0,pageScale(1700.0,800.0,3508),0.0)
        assertEquals(1200.0 / 1700,pageScale(1700.0,800.0,1200),1e-9)
        assertEquals(3508.0 / 4960,pageScale(3508.0,4960.0,3508),1e-9)
        assertEquals(3508.0 / 4960,pageScale(4960.0,3508.0,3508),1e-9)
    }

    @Test fun squarePagesRespectPixelBudgetEvenWithinLongEdgeLimit() {
        assertEquals(3000.0,3508 * pageScale(3508.0,3508.0,3508),1e-6)
        val side = 2400 * pageScale(2400.0,2400.0,2400)
        assertEquals(2400.0 * 2400 * .8,side * side,1e-6)
    }

    @Test fun exportTitlesKeepVowelSignsAndRemoveSeparators() {
        assertEquals("ꯂꯥꯏꯔꯤꯛ_বাংলা_1",safeName("ꯂꯥꯏꯔꯤꯛ/বাংলা:1"))
    }

    @Test fun normalizesAllCornerPermutations() {
        val p = listOf(Corner(.23f,.05f), Corner(.89f,.16f), Corner(.81f,.86f), Corner(.08f,.87f))
        for (order in listOf(p,p.reversed())) for (i in 0..3) {
            assertEquals(p,pageCorners(order.drop(i)+order.take(i),.75f))
        }
        assertEquals(p,pageCorners(listOf(p[1],p[3],p[0],p[2]),1.4f))
    }

    @Test fun rejectsImplausibleAutomaticCrops() {
        val tapered = listOf(Corner(.4f,.1f), Corner(.6f,.1f), Corner(.95f,.9f), Corner(.05f,.9f))
        assertTrue(validCrop(tapered)) // A manual correction should remain possible.
        assertNull(pageCorners(tapered,1f))
        assertNull(pageCorners(frame.drop(1),1f))
        assertNull(pageCorners(frame.take(3)+frame[1],1f))
    }

    @Test fun interruptedOrMovingFramesRestartTheTimer() {
        val stability = Stability()
        assertFalse(stability.ready(frame,0))
        assertFalse(stability.ready(frame,2000))
        assertFalse(stability.ready(frame.take(3),2200))
        assertFalse(stability.ready(frame,2400))
        val moved = listOf(Corner(.02f,0f))+frame.drop(1)
        assertFalse(stability.ready(moved,2600))
        assertFalse(stability.ready(frame,2800))
        assertFalse(stability.ready(moved,3000))
        assertFalse(stability.ready(frame,3400))
        assertTrue(stability.ready(frame,4400))
    }
}
