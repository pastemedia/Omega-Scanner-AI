package org.scanai

import android.graphics.*
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader
import java.io.ByteArrayOutputStream
import java.util.UUID

class OfflineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Test fun tiltedPaper() {
        assertTrue(OpenCVLoader.initLocal())
        val image=Bitmap.createBitmap(1000,1200,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(image)
        canvas.drawColor(Color.DKGRAY)
        canvas.drawPath(Path().apply {
            moveTo(130f,80f); lineTo(920f,160f)
            lineTo(870f,1080f); lineTo(40f,1130f); close()
        }, Paint().apply { color=Color.WHITE })
        val corners=requireNotNull(detect(image))
        assertTrue(validCrop(corners))
        for (filter in Filter.entries) {
            val output=process(image,corners,filter)
            assertTrue(output.width in 800..860)
            assertTrue(output.height in 1020..1080)
            output.recycle()
        }
    }

    @Test fun smallMayekOnLargeCanvasKeepsOriginalCoordinates() {
        val sample = instrumentation.context.assets.open("mni.jpg").use { BitmapFactory.decodeStream(it) }
        val page = Bitmap.createBitmap(1200,1500,Bitmap.Config.ARGB_8888)
        try {
            val area = Rect(610,870,878,1095)
            Canvas(page).apply {
                drawColor(Color.WHITE)
                drawBitmap(sample,null,area,Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val result = OfflineReader.read(app,page,Language.MAYEK)
            assertTrue(result.text,result.text.contains("ꯂꯥꯏꯔꯤꯛ"))
            val boxes = result.boxes.split(';').map { requireNotNull(LineBox.decode(it)) }
            assertEquals(4,boxes.size)
            assertTrue(boxes.zipWithNext().all { (a,b) -> a.bottom <= b.top })
            assertTrue(boxes.all {
                it.left >= area.left && it.top >= area.top && it.right <= area.right && it.bottom <= area.bottom
            })
        } finally {
            sample.recycle()
            page.recycle()
            OfflineReader.release()
        }
    }

    @Test fun readAndExport() {
        val pages=mutableListOf<Page>()
        try {
            val words = mapOf(Language.ENGLISH to "scanning", Language.BENGALI to "বাংলা",
                Language.MAYEK to "ꯂꯥꯏꯔꯤꯛ")
            for (lang in Language.entries) {
                val image=instrumentation.context.assets.open("${lang.code}.jpg").use { BitmapFactory.decodeStream(it) }
                try {
                    val result=OfflineReader.read(app,image,lang)
                    assertTrue(result.text, result.text.contains(words.getValue(lang)))
                    assertTrue(result.boxes.isNotBlank())
                    assertTrue(result.boxes.split(';').all { LineBox.decode(it)?.confidence != null })
                    val deep = OfflineReader.precise(app,image,lang)
                    assertTrue(deep.text, deep.text.contains(words.getValue(lang)))
                    if (lang == Language.MAYEK) {
                        assertFalse(MayekScript.hasSource(result.text))
                        assertEquals(4,result.text.lines().size)
                    }
                    val page=Page(UUID.randomUUID().toString(),"test",pages.size,lang.code,result.text,result.boxes)
                    pages.add(page)
                    app.photo(page.id).outputStream().use { image.compress(Bitmap.CompressFormat.JPEG,94,it) }
                } finally { image.recycle() }
            }
            app.assets.open("models.sha256").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val path = line.substringAfter("  ")
                    assertEquals(path,line.substringBefore("  "),java.io.File(app.noBackupFilesDir,path).sha256())
                }
            }
            val scan=Scan(Document("test","Test"),pages)
            val data=ByteArrayOutputStream()
            export(app,scan,pages.first(),Format.PDF,data)
            PDDocument.load(data.toByteArray()).use { pdf ->
                assertEquals(words.size,pdf.numberOfPages)
                val text=PDFTextStripper().getText(pdf)
                for (word in words.values) assertTrue(text, text.contains(word))
            }
            val txt=ByteArrayOutputStream()
            export(app,scan,pages.first(),Format.TEXT,txt)
            for (word in words.values) {
                assertTrue(scan.matches(word))
                assertTrue(txt.toString("UTF-8").contains(word))
            }
        } finally {
            OfflineReader.release()
            pages.forEach { app.photo(it.id).delete() }
        }
    }
}
