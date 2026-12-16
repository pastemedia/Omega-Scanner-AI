package org.scanai

import kotlin.math.*

data class Corner(val x: Float, val y: Float) {
    fun distance(other: Corner) = hypot(x-other.x, y-other.y)
}
val frame = listOf(Corner(0f,0f), Corner(1f,0f), Corner(1f,1f), Corner(0f,1f))

internal fun rotateCorners(corners: List<Corner>) =
    List(4) { corners[(it+3)%4].let { p -> Corner(1f-p.y,p.x) } }

internal fun scanLimit(memoryMiB: Int, lowRam: Boolean): Int = when {
    lowRam || memoryMiB < 192 -> 2400
    memoryMiB < 256 -> 2880
    else -> 3508
}

// Budget both dimensions. A square image needs more memory than an A4 page
// at the same long edge. Never enlarge an image to hit the target.
internal fun pageScale(width: Double, height: Double, limit: Int): Double {
    val budget = minOf(9_000_000.0, limit.toDouble()*limit*.80)
    return minOf(1.0, limit / maxOf(width,height), sqrt(budget / (width*height)))
}

fun validCrop(p: List<Corner>): Boolean = p.size == 4 && p.indices.all { i ->
    val a = p[i]
    val b = p[(i+1)%4]
    val c = p[(i+2)%4]
    a.x in 0f..1f && a.y in 0f..1f &&
        (b.x-a.x)*(c.y-b.y)-(b.y-a.y)*(c.x-b.x) > 0.008f
}

// The crop handles permit strong perspective. Automatic capture is more selective.
internal fun pageCorners(points: List<Corner>, aspect: Float): List<Corner>? {
    if (points.size != 4 || aspect <= 0f) return null
    val cx = points.sumOf { it.x.toDouble() } / 4
    val cy = points.sumOf { it.y.toDouble() } / 4
    val sorted = points.sortedBy { atan2(it.y - cy, it.x - cx) }
    if (!validCrop(sorted)) return null
    val vectors = List(4) { i ->
        val a = sorted[i]
        val b = sorted[(i+1)%4]
        Corner((b.x-a.x)*aspect,b.y-a.y)
    }
    val lengths = vectors.map { hypot(it.x,it.y) }
    val unit = vectors.mapIndexed { i, v -> Corner(v.x/lengths[i],v.y/lengths[i]) }
    for (i in 0..3) {
        val a = unit[i]
        val b = unit[(i+1)%4]
        // Exclude acute triangles with one extra vertex and implausibly foreshortened sides.
        if (abs(a.x*b.x+a.y*b.y) > .78f || lengths[i] < .4f*lengths[(i+2)%4]) return null
    }
    // Align all four edges with the screen axes. A single extreme corner can be misleading.
    val start = (0..3).maxBy { i ->
        unit[i].x + unit[(i+1)%4].y - unit[(i+2)%4].x - unit[(i+3)%4].y
    }
    return List(4) { sorted[(it+start)%4] }
}

class Stability {
    private var anchor: List<Corner>? = null
    private var last: List<Corner>? = null
    private var since = 0L
    private var previousTime = 0L
    fun ready(points: List<Corner>?, time: Long): Boolean {
        val start = anchor
        val old = last
        val gap = time - previousTime
        previousTime = time
        last = points?.takeIf(::validCrop)
        // Compare both to the first frame (drift) and the preceding frame (tremor).
        if (points == null || last == null || old == null || start == null || gap !in 1L..1000L ||
            points.indices.any { points[it].distance(start[it]) > .024f || points[it].distance(old[it]) > .015f }) {
            anchor = last
            since = time
            return false
        }
        return time-since >= 950L
    }
}

// Keep dependent vowels and other combining signs in Bengali and Mayek titles.
fun safeName(name: String) = name.map {
    if (it.isLetterOrDigit() || it in " -_" || it.category == CharCategory.NON_SPACING_MARK ||
        it.category == CharCategory.COMBINING_SPACING_MARK) it else '_'
}
    .joinToString("").trim().take(60).ifBlank { "Scan" }
