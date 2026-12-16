package org.scanai

import org.junit.Assert.*
import org.junit.Test

class SmallPrintTest {
    @Test fun smallPagesKeepTheOriginalTwoTimesRetry() {
        val area = textStrips(1000,1000,"") { _,_ -> fail("Unneeded pixel read") }
        assertEquals(listOf(TextStrip(0,0,1000,1000)),area)
    }

    @Test fun largePagesUseInkEvenOutsideKnownBoxes() {
        val area = textStrips(1600,2200,"200,220,430,245,82") { y, row ->
            row.fill(0xffffff)
            if (y in 420..452) row.fill(0,75,637)
        }.single()
        assertTrue(area.left in 1..75 && area.left+area.width >= 637)
        assertTrue(area.top in 1..220 && area.top+area.height >= 453)
        assertTrue(area.width * area.height <= 1_000_000)
        val mapped = Recognition("ꯃꯅꯤꯄꯨꯔ","5,3,61,65,85",85).fromDoubleSize(area.left,area.top)
        assertEquals(LineBox(area.left+2,area.top+1,area.left+31,area.top+33,85),LineBox.decode(mapped.boxes))
    }

    @Test fun denseTextIsReadOnceInOrderWithNoSplitLines() {
        val lines = (10..2130 step 40).map { LineBox(22,it,1580,it+23,80) }
        val areas = textStrips(1600,2200,lines.joinToString(";") { it.encode() }) { y, row ->
            row.fill(0xffffff)
            if (y%40 in 9..34) row.fill(0,12,1588)
        }
        assertTrue(areas.size > 1)
        assertTrue(areas.all { it.width * it.height * 4 <= 4_000_000 })
        assertTrue(areas.zipWithNext().all { (a,b) -> a.top + a.height <= b.top })
        for (line in lines) {
            assertEquals(1,areas.count { it.top <= line.top && it.top + it.height >= line.bottom })
        }
        val a = Recognition("ꯀꯁꯂ","10,20,30,40,90",90)
        val b = Recognition("ꯃ","10,60,30,80,70",70)
        val result = joinStrips(listOf(a,b))
        assertEquals("ꯀꯁꯂ\nꯃ",result.text)
        assertEquals("10,20,30,40,90;10,60,30,80,70",result.boxes)
        assertEquals(85,result.confidence)
    }

    @Test fun noGuessWhenPageIsBlankOrHasNoSafeGutter() {
        assertTrue(textStrips(1600,2200,"") { _,row -> row.fill(0xffffff) }.isEmpty())
        assertTrue(textStrips(1600,2200,"") { _,row -> row.fill(0) }.isEmpty())
    }

    @Test fun sparseSmallTextCanTriggerRetryWithoutRecognizedBoxes() {
        fun missed(rows: IntRange) = missingTextBand(1600,2200,"",finePrint=true) { y, row ->
            row.fill(0xffffff)
            if (y in rows && y != 106) for (x in 100..160 step 15) row.fill(0,x,x+2)
        }
        assertTrue(missed(102..110))
        assertFalse(missed(100..102))
        assertFalse(missingTextBand(1600,2200,"",finePrint=true) { _, row ->
            row.fill(0xffffff)
            row.fill(0,100,107)
        })
    }
}
