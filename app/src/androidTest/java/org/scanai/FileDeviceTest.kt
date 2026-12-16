package org.scanai

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class FileDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun withPhoto(test: (File, String) -> Unit) {
        val id = UUID.randomUUID().toString()
        val image = app.photo(id)
        try {
            instrumentation.context.assets.open("eng.jpg").use { input ->
                image.outputStream().use { input.copyTo(it) }
            }
            test(image,id)
        } finally { image.delete() }
    }

    @Test fun rotatesImportedJpegUsingExif() = withPhoto { image, _ ->
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.path,info)
        ExifInterface(image.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val rotated = decode(image,maxOf(info.outWidth,info.outHeight))
        try {
            assertEquals(info.outHeight,rotated.width)
            assertEquals(info.outWidth,rotated.height)
        } finally { rotated.recycle() }
    }

    @Test fun longPdfKeepsSearchableLastPage() = withPhoto { image, id ->
        // Reuse a fixture but embed enough separate streams to force disk spill.
        val count = (9 * 1024 * 1024 / image.length()).toInt() + 1
        val pages = List(count) { i -> Page(id,"book",i,"mni","ꯃꯅꯤꯄꯨꯔ $i","") }
        val scan = Scan(Document("book","Book"),pages)
        val file = File.createTempFile("book",".pdf",app.cacheDir)
        try {
            file.outputStream().use { export(app,scan,pages.first(),Format.PDF,it) }
            assertTrue(file.length() > 8L * 1024 * 1024)
            val memory = MemoryUsageSetting.setupMixed(4L * 1024 * 1024).setTempDir(app.cacheDir)
            PDDocument.load(file,memory).use { pdf ->
                assertEquals(count,pdf.numberOfPages)
                val last = PDFTextStripper().apply { startPage = count }
                assertEquals(pages.last().text,last.getText(pdf).trim())
            }
        } finally { file.delete() }
    }
}
