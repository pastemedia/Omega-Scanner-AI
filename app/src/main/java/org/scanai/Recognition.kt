package org.scanai

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import kotlin.math.roundToInt

interface Recognizer {
    fun read(context: Context, image: Bitmap, language: Language): Recognition
}

/** Only one native engine is kept warm. Never share its mutable state across reads. */
object OfflineReader : Recognizer {
    private var engine: TessBaseAPI? = null
    private var key: String? = null

    @Synchronized
    fun release() {
        engine?.recycle()
        engine = null
        key = null
    }

    private fun getEngine(context: Context, language: Language, precise: Boolean): TessBaseAPI {
        val prefix = if (precise) "accurate/" else ""
        val path = "${prefix}tessdata/${language.code}.traineddata"
        if (key == path) engine?.let { return it }
        release()
        val base = context.noBackupFilesDir
        val model = File(base,path)
        if (!model.isFile) {
            model.parentFile!!.mkdirs()
            val tmp = File.createTempFile("model",".tmp",base)
            try {
                context.assets.open(path).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.renameTo(model)) { "Could not install text model" }
            } finally { tmp.delete() }
        }
        val tess = TessBaseAPI()
        try {
            check(tess.init(File(base,prefix).absolutePath,language.code,TessBaseAPI.OEM_LSTM_ONLY)) {
                "Unable to load ${language.label}"
            }
        } catch (e: Exception) {
            tess.recycle()
            throw e
        }
        engine = tess
        key = path
        return tess
    }

    private fun retry(read: Recognition, image: Bitmap): Boolean =
        read.needsRetry() || missingTextBand(image.width,image.height,read.boxes) { y, pixels ->
            image.getPixels(pixels,0,image.width,0,y,image.width,1)
        }

    @Synchronized
    override fun read(context: Context, image: Bitmap, language: Language): Recognition {
        val quick = try {
            recognize(getEngine(context,language,false), image, TessBaseAPI.PageSegMode.PSM_AUTO)
        } catch (e: Exception) {
            release()
            return precise(context,image,language)
        }
        if (!retry(quick,image)) return quick
        return try {
            val layout = if (quick.text.isBlank()) TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
                else TessBaseAPI.PageSegMode.PSM_AUTO
            val second = recognize(getEngine(context,language,true), image, layout)
            quick.choose(second,language)
        } catch (_: Exception) {
            release()
            quick
        }
    }

    @Synchronized
    fun precise(context: Context, image: Bitmap, language: Language): Recognition {
        val tess = getEngine(context,language,true)
        val first = recognize(tess,image,TessBaseAPI.PageSegMode.PSM_AUTO)
        if (!retry(first,image)) return first
        return first.choose(recognize(tess,image,TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK),language)
    }

    private fun recognize(tess: TessBaseAPI, image: Bitmap, layout: Int): Recognition {
        try {
            tess.pageSegMode = layout
            tess.setImage(image)
            val plain = tess.getUTF8Text().orEmpty().trim()
            if (plain.isBlank()) return Recognition("","")
            val confidence = tess.meanConfidence().coerceIn(0,100)
            val lines = mutableListOf<String>()
            val boxes = mutableListOf<String>()
            val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
            val iterator = tess.resultIterator
            if (iterator != null) try {
                iterator.begin()
                do {
                    val line = iterator.getUTF8Text(level).orEmpty().trim()
                    if (line.isNotBlank()) {
                        lines.add(line)
                        val rect = iterator.getBoundingBox(level)
                        val score = iterator.confidence(level).roundToInt().coerceIn(0,100)
                        boxes.add(LineBox(rect[0],rect[1],rect[2],rect[3],score).encode())
                    }
                } while (iterator.next(level))
            } finally { iterator.delete() }
            return Recognition(lines.joinToString("\n").ifBlank { plain },boxes.joinToString(";"),confidence)
        } finally {
            // Drop native pixel buffers and recognition data between documents.
            tess.clear()
        }
    }
}
