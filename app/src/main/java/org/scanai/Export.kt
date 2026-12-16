package org.scanai

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File
import java.io.OutputStream

enum class Format(val ext: String, val mime: String, val title: String) {
    PDF("pdf","application/pdf","Searchable PDF"),
    JPEG("jpg","image/jpeg","Current page · JPEG"),
    TEXT("txt","text/plain","All text · TXT"),
    MAYEK_PDF("pdf","application/pdf","Meitei Mayek · PDF"),
    MAYEK_TEXT("txt","text/plain","Meitei Mayek · TXT");

    val converted get() = this == MAYEK_PDF || this == MAYEK_TEXT

    fun fileName(title: String) = safeName(title) + (if (converted) "-mayek" else "") + "." + ext

    fun pageText(page: Page): String {
        if (!converted || page.mayek == null) return page.text
        check(!page.mayekNeedsReview) { "Review the Mayek copy of page ${page.position+1} before exporting." }
        return page.mayek
    }
}

fun Context.photo(id: String) = File(filesDir,"$id.jpg")

fun export(context: Context, scan: Scan, current: Page, format: Format, out: OutputStream) {
    when (format) {
        Format.TEXT, Format.MAYEK_TEXT -> out.write(scan.pages.joinToString("\n\n") { format.pageText(it) }.toByteArray())
        Format.JPEG -> context.photo(current.id).inputStream().use { it.copyTo(out) }
        Format.PDF, Format.MAYEK_PDF -> {
            PDFBoxResourceLoader.init(context.applicationContext)
            PDDocument().use { pdf ->
                fun font(name: String) = context.assets.open("$name.ttf").use { PDType0Font.load(pdf,it,true) }
                val latin by lazy { font("latin") }
                val bengali by lazy { font("bengali") }
                val mayek by lazy {
                    context.resources.openRawResource(R.font.mayek).use { PDType0Font.load(pdf,it,true) }
                }
                val glyphs = mutableMapOf<Char,PDType0Font?>()
                fun fontFor(c: Char): PDType0Font? {
                    if (c in glyphs) return glyphs[c]
                    fun supports(f: PDType0Font) = runCatching { f.encode(c.toString()) }.isSuccess
                    val eastern = c in '\u0980'..'\u09ff' || c=='।' || c=='॥'
                    val primary = when {
                        c in '\uabc0'..'\uabff' || c in '\uaae0'..'\uaaff' -> mayek
                        eastern -> bengali
                        else -> latin
                    }
                    val result = if (supports(primary)) primary
                        else (if (eastern) latin else bengali).takeIf(::supports)
                    glyphs[c] = result
                    return result
                }
                for (page in scan.pages) {
                    val image = context.photo(page.id).inputStream().use { JPEGFactory.createFromStream(pdf,it) }
                    val scale = 842f/maxOf(image.width,image.height)
                    val width = image.width*scale
                    val height = image.height*scale
                    val sheet = PDPage(PDRectangle(width,height))
                    pdf.addPage(sheet)
                    PDPageContentStream(pdf,sheet).use { stream ->
                        stream.drawImage(image,0f,0f,width,height)
                        val lines = format.pageText(page).lines()
                        val boxes = page.boxes.split(';').map(LineBox::decode)
                        for ((i,line) in lines.withIndex()) {
                            if (line.isBlank()) continue
                            val box = boxes.getOrNull(i)?.takeIf { boxes.size==lines.size }
                            val x = if (box!=null) box.left*scale else width*.04f
                            val y = if (box!=null) height-box.bottom*scale else height*(1f-(i+1f)/(lines.size+1))
                            val w = if (box!=null) (box.right-box.left)*scale else width*.92f
                            val size = if (box!=null) (box.bottom-box.top)*scale else minOf(12f,height/(lines.size+1))
                            val runs = mutableListOf<Pair<PDType0Font,StringBuilder>>()
                            for (c in line) {
                                val f = fontFor(c) ?: continue
                                if (runs.lastOrNull()?.first != f) runs.add(f to StringBuilder())
                                runs.last().second.append(c)
                            }
                            val advance = runs.sumOf { (it.first.getStringWidth(it.second.toString())*size/1000).toDouble() }
                            if (advance<=0 || w<=0) continue
                            stream.beginText()
                            stream.setRenderingMode(RenderingMode.NEITHER)
                            stream.setHorizontalScaling((100*w/advance).toFloat())
                            stream.newLineAtOffset(x,y)
                            for ((f,chars) in runs) {
                                stream.setFont(f,size)
                                stream.showText(chars.toString())
                            }
                            stream.endText()
                        }
                    }
                }
                pdf.save(out)
            }
        }
    }
}
