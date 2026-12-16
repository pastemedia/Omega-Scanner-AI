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

    @Test fun readAndExport() {
        val pages=mutableListOf<Page>()
        try {
            for (lang in Language.entries) {
                val image=instrumentation.context.assets.open("${lang.code}.jpg").use { BitmapFactory.decodeStream(it) }
                val result=OfflineReader.read(app,image,lang)
                assertTrue(result.text.contains(if (lang==Language.ENGLISH) "scanning" else "বাংলা"))
                assertTrue(result.boxes.isNotBlank())
                assertTrue(result.boxes.split(';').all { LineBox.decode(it)?.confidence != null })
                val deep = OfflineReader.precise(app,image,lang)
                assertTrue(deep.text.contains(if (lang==Language.ENGLISH) "scanning" else "বাংলা"))
                val page=Page(UUID.randomUUID().toString(),"test",pages.size,lang.code,result.text,result.boxes)
                pages.add(page)
                app.photo(page.id).outputStream().use { image.compress(Bitmap.CompressFormat.JPEG,94,it) }
            }
            val scan=Scan(Document("test","Test"),pages)
            val data=ByteArrayOutputStream()
            export(app,scan,pages.first(),Format.PDF,data)
            PDDocument.load(data.toByteArray()).use { pdf ->
                assertEquals(2,pdf.numberOfPages)
                val text=PDFTextStripper().getText(pdf)
                assertTrue(text.contains("scanning"))
                assertTrue(text.contains("বাংলা"))
            }
        } finally {
            OfflineReader.release()
            pages.forEach { app.photo(it.id).delete() }
        }
    }
}
