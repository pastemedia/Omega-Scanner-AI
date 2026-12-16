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
    private var models: ModelStore? = null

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
        val assets = context.applicationContext.assets
        val store = models ?: ModelStore(base) { assets.open(it) }.also { models = it }
        store.ensure(path)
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

    private fun missedInk(image: Bitmap, read: Recognition, mayek: Boolean) =
        missingTextBand(image.width,image.height,read.boxes,mayek) { y, pixels ->
            image.getPixels(pixels,0,image.width,0,y,image.width,1)
        }

    private fun retry(read: Recognition, image: Bitmap, language: Language): Boolean {
        if (read.needsRetry()) return true
        val mayek = language == Language.MAYEK
        if (mayek && read.confidence < 86 && read.smallPrint()) return true
        return missedInk(image,read,mayek)
    }

    // Auto layout can split short Mayek lines into multiple columns, disrupting reading order.
    private fun layout(language: Language, alternate: Boolean = false): Int {
        val singleBlock = if (alternate) language != Language.MAYEK else language == Language.MAYEK
        return if (singleBlock) TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK else TessBaseAPI.PageSegMode.PSM_AUTO
    }

    private fun retryRead(tess: TessBaseAPI, image: Bitmap, language: Language,
                          first: Recognition, alternate: Boolean): Recognition {
        if (language == Language.MAYEK && (first.smallPrint() ||
                (first.text.isBlank() && missedInk(image,first,true)))) {
            val strips = textStrips(image.width,image.height,first.boxes) { y, row ->
                image.getPixels(row,0,image.width,0,y,image.width,1)
            }
            val readings = mutableListOf<Recognition>()
            for (strip in strips) {
                val crop = Bitmap.createBitmap(image,strip.left,strip.top,strip.width,strip.height)
                val larger = try {
                    Bitmap.createScaledBitmap(crop,strip.width*2,strip.height*2,true)
                } finally { if (crop !== image) crop.recycle() }
                val reading = try {
                    recognize(tess,larger,layout(language)).fromDoubleSize(strip.left,strip.top)
                } finally { larger.recycle() }
                // Never promote just the successful strips over a complete first pass.
                if (reading.text.isBlank()) break
                readings.add(reading)
            }
            if (readings.isNotEmpty() && readings.size == strips.size) return joinStrips(readings)
            // A manual Deep OCR pass already tried the native resolution.
            if (alternate && first.text.isNotBlank()) return first
            return recognize(tess,image,layout(language))
        }
        return recognize(tess,image,layout(language,alternate))
    }

    @Synchronized
    override fun read(context: Context, image: Bitmap, language: Language): Recognition {
        val quick = try {
            recognize(getEngine(context,language,false), image, layout(language))
        } catch (e: Exception) {
            release()
            return precise(context,image,language)
        }
        if (!retry(quick,image,language)) return quick
        return try {
            val second = retryRead(getEngine(context,language,true),image,language,quick,
                alternate = quick.text.isBlank())
            quick.choose(second,language)
        } catch (_: Exception) {
            release()
            quick
        }
    }

    @Synchronized
    fun precise(context: Context, image: Bitmap, language: Language): Recognition {
        val tess = getEngine(context,language,true)
        val first = recognize(tess,image,layout(language))
        if (!retry(first,image,language)) return first
        return try {
            first.choose(retryRead(tess,image,language,first,alternate = true),language)
        } catch (_: Exception) {
            release()
            first
        }
    }

    // Conversion starts with the Bengali deep model. A blank page must not run it twice.
    @Synchronized
    fun readManipuri(context: Context, image: Bitmap): Recognition {
        val deep = try {
            precise(context,image,Language.BENGALI)
        } catch (_: Exception) {
            release()
            null
        }
        if (deep != null && deep.text.isNotBlank()) return deep
        return recognize(getEngine(context,Language.BENGALI,false),image,layout(Language.BENGALI))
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
