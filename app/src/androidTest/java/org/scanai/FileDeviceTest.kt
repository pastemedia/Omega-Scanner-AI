package org.scanai

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test fun importKeepsIntermediateResolutionAndAppliesExifAfterScaling() = withPhoto { image, _ ->
        // eng.jpg is 1700 × 800. Power-of-two subsampling alone returned only 850 × 400.
        val scaled = decode(image,1200)
        val expected = try {
            assertEquals(1200,scaled.width)
            assertEquals(565,scaled.height)
            assertEquals(Bitmap.Config.ARGB_8888,scaled.config)
            rotate(scaled)
        } finally { scaled.recycle() }
        try {
            ExifInterface(image.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val rotated = decode(image,1200)
            try {
                assertEquals(565,rotated.width)
                assertEquals(1200,rotated.height)
                assertTrue(expected.sameAs(rotated))
            } finally { rotated.recycle() }
        } finally { expected.recycle() }
    }

    @Test fun turningEditedPagePreservesIndependentAutomaticCrop() = runBlocking(Dispatchers.Main) {
        val store = ViewModelStore()
        val factory = ViewModelProvider.AndroidViewModelFactory(app.applicationContext as Application)
        val model = ViewModelProvider(store,factory)[ScannerModel::class.java]
        val image = Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888)
        val automatic = listOf(Corner(.125f,.25f),Corner(.875f,.25f),Corner(.875f,.75f),Corner(.125f,.75f))
        val manual = listOf(Corner(.25f,.125f)) + frame.drop(1)
        try {
            for (detected in listOf(automatic,null)) {
                val draft = Draft(image,manual,result=image,autoCorners=detected)
                model.draft = draft
                model.turn(draft)
                withTimeout(5000) { while (model.busy != null) delay(10) }
                val turned = requireNotNull(model.draft)
                try {
                    assertEquals(60,turned.image.width)
                    assertEquals(80,turned.image.height)
                    assertEquals(rotateCorners(manual),turned.corners)
                    assertEquals(detected?.let(::rotateCorners),turned.autoCorners)
                    assertNull(turned.result)
                } finally { if (turned.image !== image) turned.image.recycle() }
            }
        } finally {
            store.clear()
            image.recycle()
        }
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
