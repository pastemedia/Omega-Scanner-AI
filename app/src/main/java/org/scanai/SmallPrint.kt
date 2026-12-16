package org.scanai

// Bounds are in the original image and exclude right and bottom. The temporary
// 2x bitmap stays below four megapixels even on a full-resolution camera page.
internal data class TextStrip(val left: Int, val top: Int, val width: Int, val height: Int)

private const val MAX_STRIP_PIXELS = 1_000_000

/** Plan non-overlapping crops using both OCR boxes and ink missed by OCR.
 * Keep whole lines together. If there is no safe cut, use normal-size OCR.
 */
internal fun textStrips(
    width: Int, height: Int, boxes: String, readRow: (Int, IntArray) -> Unit
): List<TextStrip> {
    if (width.toLong()*height <= MAX_STRIP_PIXELS) return listOf(TextStrip(0,0,width,height))
    val occupied = BooleanArray(height)
    var left = width
    var right = 0
    for (line in boxes.split(';')) {
        val box = LineBox.decode(line) ?: continue
        if (box.bottom > height || box.right > width) continue
        left = minOf(left, box.left)
        right = maxOf(right, box.right)
        occupied.fill(true, box.top, box.bottom)
    }
    val pixels = IntArray(width)
    for (y in 0 until height) {
        readRow(y, pixels)
        var start = -1
        var end = -1
        var count = 0
        for (x in pixels.indices) {
            if (brightness(pixels[x]) < 165) {
                if (start < 0) start = x
                end = x
                count++
            }
        }
        if (count >= 3) {
            occupied[y] = true
            left = minOf(left, start)
            right = maxOf(right, end + 1)
        }
    }
    val first = occupied.indexOfFirst { it }
    if (first < 0) return emptyList()
    val last = occupied.indexOfLast { it }
    val x = maxOf(0, left - 24)
    val w = minOf(width, right + 24) - x
    val limit = MAX_STRIP_PIXELS / w
    val result = mutableListOf<TextStrip>()
    var y = maxOf(0, first - 20)
    val bottom = minOf(height, last + 21)
    while (y < bottom) {
        var cut = bottom
        if (bottom - y > limit) {
            // Leave at least three blank rows on each side of a cut. A noisy
            // photograph without gutters falls back rather than losing strokes.
            cut = y + limit
            while (cut > y + limit / 2 && (cut-3 until cut+3).any { it in occupied.indices && occupied[it] }) cut--
            if (cut <= y + limit / 2) return emptyList()
        }
        if ((y until cut).any { occupied[it] }) result.add(TextStrip(x,y,w,cut-y))
        y = cut
    }
    return result
}

internal fun joinStrips(readings: List<Recognition>): Recognition {
    val weight = readings.sumOf { it.text.length.toLong() }.coerceAtLeast(1)
    val confidence = readings.sumOf { it.confidence.toLong() * it.text.length } / weight
    return Recognition(readings.joinToString("\n") { it.text },
        readings.joinToString(";") { it.boxes }, confidence.toInt())
}
