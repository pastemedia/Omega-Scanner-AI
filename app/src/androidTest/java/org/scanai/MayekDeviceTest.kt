package org.scanai

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class MayekDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Test fun upgradeFromOriginalLibrary() = runBlocking {
        val name = "upgrade-${UUID.randomUUID()}.db"
        try {
            app.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { db ->
                db.execSQL("CREATE TABLE Document (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,folder TEXT NOT NULL,modified INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE Page (id TEXT NOT NULL PRIMARY KEY,documentId TEXT NOT NULL,position INTEGER NOT NULL,language TEXT NOT NULL,text TEXT NOT NULL,boxes TEXT NOT NULL, FOREIGN KEY(documentId) REFERENCES Document(id) ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX index_Page_documentId ON Page(documentId)")
                db.execSQL("INSERT INTO Document VALUES('doc','Example','Scans',123)")
                db.execSQL("INSERT INTO Page VALUES('p','doc',0,'ben','মণিপুর','0,0,40,45')")
                db.version=1
            }
            val db=Room.databaseBuilder(app,DatabaseStore::class.java,name).addMigrations(addMayek).build()
            try {
                val library=db.library()
                val old=requireNotNull(library.watch("doc").first()).pages.single()
                assertEquals(Page("p","doc",0,"ben","মণিপুর","0,0,40,45"),old)
                library.updateMayek(old.id,old.text,MayekScript.convert(old.text).text)
                val saved=requireNotNull(library.watch("doc").first())
                assertTrue(saved.matches("ꯃꯅꯤꯄꯨꯔ"))
                assertTrue(saved.matches("মণিপুর"))
            } finally { db.close() }
        } finally { app.deleteDatabase(name) }
    }

    @Test fun printedManipuri() {
        val image = instrumentation.context.assets.open("manipuri.jpg").use {
            android.graphics.BitmapFactory.decodeStream(it)
        }
        try {
            val source = OfflineReader.precise(app,image,Language.BENGALI).text
            val draft = MayekScript.convert(source).text
            assertTrue(source.contains("মণিপুর"))
            assertTrue(draft.contains("ꯃꯅꯤꯄꯨꯔ"))
        } finally {
            image.recycle()
            OfflineReader.release()
        }
    }

    @Test fun separateSearchLayers() {
        val id=UUID.randomUUID().toString()
        val page=Page(id,"doc",0,"ben","মণিপুর","20,20,220,100", "ꯃꯅꯤꯄꯨꯔ")
        val scan=Scan(Document("doc","Sample"),listOf(page))
        try {
            instrumentation.context.assets.open("ben.jpg").use { input ->
                app.photo(id).outputStream().use { input.copyTo(it) }
            }
            for (format in listOf(Format.PDF,Format.MAYEK_PDF,Format.TEXT,Format.MAYEK_TEXT)) {
                val data=ByteArrayOutputStream()
                export(app,scan,page,format,data)
                val text=if (format.ext=="pdf") PDDocument.load(data.toByteArray()).use {
                    PDFTextStripper().getText(it).trim()
                } else data.toString("UTF-8")
                assertEquals(if (format.converted) page.mayek else page.text,text)
            }
        } finally { app.photo(id).delete() }
    }
}
