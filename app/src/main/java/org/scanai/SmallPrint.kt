package org.scanai

// Bounds are in the original image and exclude right and bottom. The temporary
// 2x bitmap stays below four megapixels even on a full-resolution camera page.
internal data class TextStrip(val left: Int, val top: Int, val width: Int, val height: Int)

private const val MAX_STRIP_PIXELS = 1_000_000
private const val BAND_PIXELS = 32 * 1024 // 128 KiB of ARGB pixels
private const val SIDE_PADDING = 24

/** Plan non-overlapping crops using both OCR boxes and ink missed by OCR.
 * Keep whole lines together. If there is no safe cut, use normal-size OCR.
 */
internal fun textStrips(
    width: Int, height: Int, boxes: String, readRows: (first: Int, count: Int, pixels: IntArray) -> Unit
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
    // Read consecutive rows together to avoid a separate JNI call per scanline.
    val rowsPerBand = (BAND_PIXELS / width).coerceIn(1, height)
    val pixels = IntArray(width * rowsPerBand)
    for (top in 0 until height step rowsPerBand) {
        val bottom = minOf(top + rowsPerBand, height)
        val fullWidth = left <= SIDE_PADDING && right >= width - SIDE_PADDING
        if (fullWidth && (top until bottom).all { occupied[it] }) continue
        readRows(top, bottom - top, pixels)
        for (y in top until bottom) {
            if (fullWidth && occupied[y]) continue
            val offset = (y - top) * width
            var start = 0
            while (start < width && brightness(pixels[offset + start]) >= 165) start++
            if (start + 2 >= width) continue
            var end = width - 1
            while (end > start + 1 && brightness(pixels[offset + end]) >= 165) end--
            // The two extremes determine the bounds. One more dark pixel
            // anywhere between them is enough to distinguish ink from specks.
            if (end <= start + 1 || (occupied[y] && start >= left && end < right)) continue
            var middle = start + 1
            while (middle < end && brightness(pixels[offset + middle]) >= 165) middle++
            if (middle == end) continue
            occupied[y] = true
            left = minOf(left, start)
            right = maxOf(right, end + 1)
        }
    }
    val first = occupied.indexOfFirst { it }
    if (first < 0) return emptyList()
    val last = occupied.indexOfLast { it }
    val x = maxOf(0, left - SIDE_PADDING)
    val w = minOf(width, right + SIDE_PADDING) - x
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

// Only promote a complete set of enlarged strips. A manual Deep OCR read
// already has its native-size result, including when it found no text.
internal inline fun enlargedRead(
    strips: List<TextStrip>, previousDeep: Recognition?,
    read: (TextStrip) -> Recognition, nativeRead: () -> Recognition
): Recognition {
    if (strips.isEmpty()) return previousDeep ?: nativeRead()
    val readings = ArrayList<Recognition>(strips.size)
    for (strip in strips) {
        val part = read(strip)
        if (part.text.isBlank()) return previousDeep ?: nativeRead()
        readings.add(part)
    }
    return joinStrips(readings)
}
