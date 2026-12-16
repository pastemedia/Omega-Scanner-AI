package org.scanai

import org.junit.Assert.*
import org.junit.Test

class ReviewStateTest {
    private val page = Page("a", "doc", 0, "eng", "First reading", "")

    @Test fun originalAndAlternativeKeepIndependentEdits() {
        val state = ReviewState()
        state.open(page)
        val session = requireNotNull(state.active)
        session.edits.value = "My edit"
        session.language.value = Language.MAYEK
        session.receive(page.copy(language = "mni", text = "ꯃꯅꯤꯄꯨꯔ"))
        assertTrue(session.comparing.value)
        assertTrue(session.editedOriginal)
        assertFalse(session.editedResult)
        session.resultEdits.value = "ꯃꯅꯤꯄꯨꯔ꯫"
        session.comparing.value = false
        val rebound = requireNotNull(state.active)
        assertEquals("My edit", rebound.edits.value)
        assertEquals("ꯃꯅꯤꯄꯨꯔ꯫", rebound.resultEdits.value)
        assertTrue(rebound.editedResult)
        assertEquals(Language.MAYEK, rebound.language.value)
    }

    @Test fun delayedCallbacksCannotCloseOrReplaceAnotherReview() {
        val state = ReviewState()
        state.open(page)
        val old = requireNotNull(state.active)
        state.open(page.copy(id = "b"))
        val current = requireNotNull(state.active)
        old.receive(page.copy(text = "Delayed"))
        current.receive(page.copy(text = "Wrong page"))
        state.close(old)
        assertSame(current, state.active)
        assertNull(current.result.value)
        state.close(current)
        assertNull(state.active)
    }

    @Test fun sourceChangePreservesSavedConversionUntilExplicitRegeneration() {
        val saved = "ꯃꯅꯤꯄꯨꯔ"
        val updated = page.copy(text = "নং", mayek = saved, mayekNeedsReview = true)
        val session = ReviewSession(updated, convert = true)
        assertEquals(saved, session.edits.value)
        assertFalse(session.editedOriginal)
        session.edits.value = requireNotNull(session.draft).text
        assertTrue(session.editedOriginal)
        assertEquals(saved, updated.mayek)
    }
}
