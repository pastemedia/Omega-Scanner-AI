package org.scanai

import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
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
