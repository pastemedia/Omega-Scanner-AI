package org.scanai

import kotlin.math.min

enum class Language(val code: String, val label: String) {
    ENGLISH("eng","English"), BENGALI("ben","বাংলা"), MAYEK("mni","Meitei Mayek")
}

// Version 0.1 stored only four coordinates per line. Scores are optional so that
// existing scans remain readable, without rewriting or re-recognizing user text.
data class LineBox(val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Int?) {
    fun encode() = listOfNotNull(left,top,right,bottom,confidence).joinToString(",")
    companion object {
        fun decode(s: String): LineBox? {
            val fields = s.split(',')
            if (fields.size !in 4..5) return null
            val values = fields.take(4).map { it.toIntOrNull() ?: return null }
            val (l,t,r,b) = values
            if (l<0 || t<0 || r<=l || b<=t) return null
            return LineBox(l,t,r,b,fields.getOrNull(4)?.toIntOrNull()?.takeIf { it in 0..100 })
        }
    }
}

// A combining mark has no base character at the beginning of a word. This can
// catch a missing initial letter even when the model gives the line a high score.
internal fun hasOrphanMark(text: String): Boolean = text.indices.any { i ->
    val c = text[i]
    c == '\uFFFD' || ((i == 0 || text[i-1].isWhitespace()) &&
        (c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK))
}

data class Recognition(val text: String, val boxes: String, val confidence: Int = 0) {
    fun needsRetry() = text.isBlank() || confidence < 78 || text.none { it.isLetterOrDigit() } || hasOrphanMark(text)

    // Small Mayek signs above and below a line can disappear during binarization.
    internal fun smallPrint(): Boolean {
        val lines = boxes.split(';').mapNotNull(LineBox::decode)
        return lines.count { it.bottom - it.top < 34 } > lines.size / 2
    }

    internal fun fromDoubleSize(x: Int = 0, y: Int = 0): Recognition = copy(boxes = boxes.split(';').joinToString(";") {
        val b = LineBox.decode(it) ?: return@joinToString ""
        b.copy(left=x+b.left/2, top=y+b.top/2, right=x+(b.right+1)/2, bottom=y+(b.bottom+1)/2).encode()
    })

    // Confidence alone can reward segmentation that finds just a title. Discount
    // partial reads, and avoid promoting pages made mostly of punctuation.
    fun choose(other: Recognition, language: Language): Recognition {
        if (other.text.isBlank()) return this
        val a = text.count { it.isLetterOrDigit() }
        val b = other.text.count { it.isLetterOrDigit() }
        if (b == 0) return this
        if (a == 0) return other
        val longest = maxOf(a,b).toDouble()
        fun score(read: Recognition, length: Int): Double {
            val letters = read.text.count { it.isLetter() }
            val correct = read.text.count { it.isLetter() && when (language) {
                Language.ENGLISH -> it in 'A'..'Z' || it in 'a'..'z'
                Language.BENGALI -> it in '\u0980'..'\u09ff'
                Language.MAYEK -> it in '\uabc0'..'\uabff' || it in '\uaae0'..'\uaaff'
            } }
            val mismatch = if (letters<4) 0.0 else 12.0*(letters-correct)/letters
            val noise = read.text.count { it == '\uFFFD' || it == '|' || it == '~' }
            return read.confidence + 28.0 * length/longest - mismatch - min(12,noise*2) -
                if (hasOrphanMark(read.text)) 10.0 else 0.0
        }
        return if (score(other,b) > score(this,a) + 1.0) other else this
    }
}

const val REVIEW_THRESHOLD = 75

fun uncertainLines(text: String, boxes: String): Set<Int> {
    val rows = boxes.split(';')
    val lines = text.lines()
    if (rows.size != lines.size) return emptySet()
    return rows.indices.filterTo(mutableSetOf()) {
        val score = LineBox.decode(rows[it])?.confidence
        score != null && (score < REVIEW_THRESHOLD || hasOrphanMark(lines[it]))
    }
}

// Discard stale confidence when a person corrects a line. Preserve its position,
// and retain boxes for unchanged lines even when newlines are inserted or deleted.
fun editedBoxes(original: String, edited: String, boxes: String): String {
    if (original == edited) return boxes
    val before = original.lines()
    val after = edited.lines()
    val rows = boxes.split(';')
    if (before.size != rows.size) return ""
    if (before.size == after.size) {
        return rows.mapIndexed { i, s ->
            if (before[i] == after[i]) s else LineBox.decode(s)?.copy(confidence=null)?.encode().orEmpty()
        }.joinToString(";")
    }
    // Guard against huge quadratic DP tables on unusually long pages.
    if (before.size * after.size > 250_000) return ""
    val m = before.size
    val n = after.size
    val dp = Array(m + 1) { IntArray(n + 1) }
    for (i in m - 1 downTo 0) {
        for (j in n - 1 downTo 0) {
            dp[i][j] = if (before[i] == after[j] && before[i].isNotBlank()) dp[i + 1][j + 1] + 1
            else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
    }
    if (dp[0][0] == 0) return ""
    val mapped = Array(n) { "" }
    var i = 0
    var j = 0
    while (i < m && j < n) {
        if (before[i] == after[j] && before[i].isNotBlank() && dp[i][j] == dp[i + 1][j + 1] + 1) {
            mapped[j] = rows[i]
            i++
            j++
        } else if (dp[i + 1][j] >= dp[i][j + 1]) {
            i++
        } else {
            j++
        }
    }
    return mapped.joinToString(";")
}

internal fun brightness(rgb: Int) =
    ((rgb shr 16 and 255) + 2*(rgb shr 8 and 255) + (rgb and 255))/4

// Confidence covers only characters the engine found. Look for a run of rows
// with repeated dark strokes in gaps between or beyond its text lines.
internal inline fun missingTextBand(
    width: Int, height: Int, boxes: String, finePrint: Boolean = false, readRow: (Int, IntArray) -> Unit
): Boolean {
    if (width<64 || height<32 || boxes.isEmpty() && !finePrint) return false
    val covered = BooleanArray(height)
    val margin = maxOf(1,height/640)*2
    val stride = if (finePrint) minOf(2,margin/2) else margin/2
    for (encoded in boxes.split(';')) {
        val box = LineBox.decode(encoded) ?: continue
        val first = maxOf(0,box.top-margin)
        val last = minOf(height,box.bottom+margin)
        for (y in first until last) covered[y] = true
    }
    val pixels = IntArray(width)
    val dx = if (finePrint) 1 else maxOf(1,width/900)
    var hits = 0
    for (y in margin until height-margin step stride) {
        if (covered[y]) {
            hits = 0
            continue
        }
        readRow(y,pixels)
        var dark = false
        var strokes = 0
        var ink = 0
        for (x in dx until width-dx step dx) {
            val value = brightness(pixels[x])
            if (value<150 && !dark) {
                strokes++
                dark=true
            }
            if (value>185) dark=false
            if (dark) ink++
        }
        if (finePrint) {
            // Tiny marks may have a blank row in the middle of the ink band.
            val hit = strokes >= 4 && ink in maxOf(6,width/360)..width/2
            hits = ((hits shl 1) and 31) or (if (hit) 1 else 0)
            if (hits.countOneBits() >= 3) return true
        } else {
            hits = if (strokes>=6 && ink*dx in width/80..width/2) hits+1 else 0
            if (hits>=4) return true
        }
    }
    return false
}
