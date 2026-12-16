package org.scanai

import org.junit.Assert.*
import org.junit.Test

class MayekLibraryTest {
    private val source = Page("one","doc",0,"ben","মণিপুর","10,20,100,60,94")
    private val converted = source.withMayek("ꯃꯅꯤꯄꯨꯔ")
    private val second = Page("two","doc",1,"eng","English","")
    private val scan = Scan(Document("doc","Sample"),listOf(second,converted))

    @Test fun bothScriptsAreSearchable() {
        assertTrue(scan.matches("মণিপুর"))
        assertTrue(scan.matches("ꯃꯅꯤꯄꯨꯔ"))
        assertEquals(source,converted.withMayek(null))
        assertEquals(source.boxes,converted.boxes)
    }

    @Test fun exportsDoNotMixUpSavedVersions() {
        assertEquals("মণিপুর",Format.PDF.pageText(converted))
        assertEquals("ꯃꯅꯤꯄꯨꯔ",Format.MAYEK_PDF.pageText(converted))
        assertEquals("ꯃꯅꯤꯄꯨꯔ\n\nEnglish",scan.pages.joinToString("\n\n", transform=Format.MAYEK_TEXT::pageText))
        assertEquals("Scan-mayek.pdf", Format.MAYEK_PDF.fileName("Scan"))
        assertEquals("Scan.pdf", Format.PDF.fileName("Scan"))
    }

    @Test fun keepManualCorrectionsWhenOcrChanges() {
        val changed=converted.revise("মনিপুর","","ben")
        assertTrue(changed.mayekNeedsReview)
        assertEquals(converted.mayek,changed.mayek)
        assertThrows(IllegalStateException::class.java) { Format.MAYEK_TEXT.pageText(changed) }
        assertEquals("মনিপুর",Format.TEXT.pageText(changed))
        assertFalse(changed.withMayek("ꯃꯅꯤꯄꯨꯔ").mayekNeedsReview)
        assertFalse(changed.withMayek(null).mayekNeedsReview)
        assertFalse(converted.revise(source.text,"","ben").mayekNeedsReview)
    }
}
