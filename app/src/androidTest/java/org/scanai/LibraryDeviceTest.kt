package org.scanai

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryDeviceTest {
    @Test fun summariesSearchAndConcurrentEdits() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(app,DatabaseStore::class.java).build()
        try {
            val dao = db.library()
            val doc = Document("d","Book")
            val first = Page("a",doc.id,0,"eng","Review 10%_","box")
            val second = Page("b",doc.id,1,"ben","মণিপুর","", "ꯃꯅꯤꯄꯨꯔ")
            dao.insert(doc)
            assertTrue(dao.summaries().first().isEmpty())
            dao.insert(second)
            dao.insert(first)
            assertEquals(2,dao.nextPosition(doc.id))
            assertEquals(ScanSummary(doc,first.id,2),dao.summaries().first().single())
            for (term in listOf("REVIEW","10%_","মণিপুর","ꯃꯅꯤꯄꯨꯔ")) {
                assertEquals(listOf(doc.id),dao.matchingPages(term).first())
            }
            assertTrue(dao.matchingPages("R%_").first().isEmpty())

            dao.setPosition(second.id,0)
            dao.setPosition(first.id,1)
            assertEquals(1,dao.updateText(second.id,"বাংলা","corrected","ben"))
            assertEquals(0,dao.updateMayek(second.id,second.text,"stale"))
            val saved = requireNotNull(dao.watch(doc.id).first()).pages.first()
            assertEquals(second.copy(position=0,text="বাংলা",boxes="corrected",mayekNeedsReview=true),saved)
            assertEquals(1,dao.updateMayek(second.id,saved.text,null))
            assertTrue(dao.matchingPages("ꯃꯅꯤꯄꯨꯔ").first().isEmpty())
            assertEquals(second.id,dao.summaries().first().single().firstPageId)
            dao.delete(saved)
            dao.shiftLeft(doc.id,0)
            assertEquals(1,dao.nextPosition(doc.id))
            assertEquals(0,dao.updateText(second.id,"late","","ben"))
            assertEquals(listOf(first),dao.watch(doc.id).first()?.pages)
            dao.delete(doc)
            assertNull(dao.watch(doc.id).first())
            assertTrue(dao.orderedIds(doc.id).isEmpty())
        } finally { db.close() }
    }
}
