package org.scanai

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.tan

class IntelligenceTest {
    @Test fun oldGeometryAndUserCorrections() {
        val old = "1,2,3,4"
        assertEquals(old, LineBox.decode(old)!!.encode())
        assertNull(LineBox.decode("4,2,3,4"))
        assertNull(LineBox.decode("1,2,broken,4"))
        val boxes = "1,2,30,40,49;1,50,30,80,93"
        assertEquals(setOf(0),uncertainLines("one\ntwo",boxes))
        val corrected = editedBoxes("one\ntwo","ONE\ntwo",boxes)
        assertEquals("1,2,30,40;1,50,30,80,93",corrected)
        assertEquals(emptySet<Int>(),uncertainLines("ONE\ntwo",corrected))
        assertEquals("",editedBoxes("one\ntwo","together",boxes))
    }

    @Test fun editedBoxesPreservesUnchangedLinesAcrossNewlineEdits() {
        val boxes = "1,10,100,30,90;1,40,100,60,92;1,70,100,90,95"
        val inserted = editedBoxes("alpha\nbeta\ngamma", "alpha\nINSERTED\nbeta\ngamma", boxes)
        assertEquals("1,10,100,30,90;;1,40,100,60,92;1,70,100,90,95", inserted)
        val deleted = editedBoxes("alpha\nbeta\ngamma", "alpha\ngamma", boxes)
        assertEquals("1,10,100,30,90;1,70,100,90,95", deleted)
    }

    @Test fun retryAndProtectCompleteness() {
        val empty = Recognition("","")
        val low = Recognition("Partly legible text from a full page","",68)
        val fragment = Recognition("Partly","",85)
        val rescued = Recognition("Fully legible text from a full page","",86)
        assertTrue(empty.needsRetry())
        assertTrue(low.needsRetry())
        assertFalse(rescued.needsRetry())
        assertEquals(rescued,empty.choose(rescued,Language.ENGLISH))
        assertEquals(low,low.choose(fragment,Language.ENGLISH))
        assertEquals(rescued,low.choose(rescued,Language.ENGLISH))
        assertEquals(low,low.choose(Recognition("...","",96),Language.ENGLISH))
        assertEquals(low,low.choose(empty,Language.ENGLISH))
        assertEquals("বাংলা",empty.choose(Recognition("বাংলা","",90),Language.BENGALI).text)
    }

    @Test fun combiningMarksRequireABaseCharacter() {
        val missing = Recognition("এটি ামার বই","",96)
        val better = Recognition("এটি আমার বই","",93)
        assertTrue(missing.needsRetry())
        assertFalse(better.needsRetry())
        assertEquals(better, missing.choose(better, Language.BENGALI))
        assertEquals(setOf(0),uncertainLines(missing.text,"1,2,3,4,96"))
        assertFalse(hasOrphanMark("Cafe\u0301"))
    }

    @Test fun retryForMissingLineButNotForBorders() {
        fun missing(boxes: String, strokes: Boolean) = missingTextBand(300,200,boxes) { y, row ->
            for (i in row.indices) {
                val ink = y in 40..55 || y in 120..137 && (if (strokes) i%16 < 3 else i in 60..240)
                row[i] = if (ink) 0 else 0xFFFFFF
            }
        }
        assertTrue(missing("1,40,300,56,93",true))
        assertFalse(missing("1,40,300,56,93;1,120,300,138,93",true))
        assertFalse(missing("1,40,300,56,93",false))
    }

    @Test fun rotatedBaselines() {
        val x = IntArray(2100) { it%300-150 }
        for (angle in listOf(-5.5, 0.0, 3.7)) {
            val y = IntArray(x.size) { i ->
                40 + (i/300)*28 + (x[i]*tan(Math.toRadians(angle))).roundToInt()
            }
            assertEquals(angle,textSlope(x,y,300,300),.15)
        }
    }

    @Test fun cameraHints() {
        fun hint(pixel: (Int)->Int) = qualityHint(
            ByteBuffer.wrap(ByteArray(320*240) { pixel(it%320).toByte() }),320,320,240,frame)
        assertEquals(CaptureHint.DARK,hint { 38 })
        assertNull(hint { 185 })
        assertEquals(CaptureHint.SOFT,hint { 92 + kotlin.math.abs(it%24-12)*10 })
        val page = frame.map { Corner(it.x*.3f,it.y*.3f) }
        assertEquals(CaptureHint.SMALL,qualityHint(ByteBuffer.allocate(10000),100,100,100,page))
    }
}
