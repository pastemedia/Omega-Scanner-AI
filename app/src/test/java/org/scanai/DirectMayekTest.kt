package org.scanai

import org.junit.Assert.*
import org.junit.Test

class DirectMayekTest {
    @Test fun scaledRetryPreservesLineAlignmentAndConfidence() {
        val detected = Recognition("ꯂꯩ꯫\nꯁꯛꯂꯤ꯫","5,3,61,65,85;4,80,100,132,90",87)
        assertFalse(detected.smallPrint(500,300))
        val mapped = detected.fromDoubleSize()
        assertEquals("2,1,31,33,85;2,40,50,66,90",mapped.boxes)
        assertEquals(detected.text,mapped.text)
        assertEquals(87,mapped.confidence)
        assertTrue(mapped.smallPrint(500,300))
        assertFalse(mapped.smallPrint(1600,1200))
        assertFalse(Recognition("","").smallPrint(500,300))
    }

    @Test fun directOcrIsOriginalSearchableText() {
        val source = "ꯃꯅꯤꯄꯨꯔ ꯲꯰꯲꯶꯫"
        val direct = Page("p","doc",0,Language.MAYEK.code,source,"12,23,480,90,90")
        val converted = Page("q","doc",1,"ben","মণিপুর","",mayek="ꯃꯅꯤꯄꯨꯔ")
        val scan = Scan(Document("doc","Test"),listOf(direct,converted))
        assertEquals("mni",direct.language)
        assertTrue(scan.matches("꯲꯰꯲꯶"))
        assertFalse(MayekScript.hasSource(direct.text))
        assertNull(direct.mayek)
        for (format in listOf(Format.PDF,Format.TEXT,Format.MAYEK_PDF,Format.MAYEK_TEXT)) {
            assertEquals(source,format.pageText(direct))
        }
        val corrected=direct.revise("ꯃꯅꯤꯄꯨꯔ","","mni")
        assertFalse(corrected.mayekNeedsReview)
        assertEquals(corrected.text,Format.TEXT.pageText(corrected))
    }

    @Test fun retryFavoursMayekAndProperlyAttachedVowels() {
        val other = Recognition("মণিপুর","",94)
        val native = Recognition("ꯃꯅꯤꯄꯨꯔ","",92)
        assertEquals(native,other.choose(native,Language.MAYEK))
        assertEquals(other,native.choose(other,Language.BENGALI))
        assertFalse(native.needsRetry())
        assertFalse(Recognition("꯰꯱꯲꯳꯴꯵꯶꯷꯸꯹","",93).needsRetry())
        val orphan = Recognition("ꯃꯅ ꯤꯄꯨꯔ","",96)
        assertTrue(orphan.needsRetry())
        assertEquals(native,orphan.choose(native,Language.MAYEK))
        assertEquals(setOf(0),uncertainLines(orphan.text,"10,20,150,70,96"))
    }
}
