package org.scanai

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/** Accessed only on the main thread, including when the analysis result is delivered. */
internal class AutoShutter {
    private var stable = Stability()
    private var resetAt = -1L

    fun reset(now: Long) {
        resetAt = now
        stable = Stability()
    }

    fun isCurrent(start: Long, now: Long) = start > resetAt && now-start in 0L..450L

    fun ready(points: List<Corner>?, start: Long, now: Long): Boolean {
        if (!isCurrent(start,now)) {
            stable = Stability()
            return false
        }
        return stable.ready(points,start)
    }
}

internal fun visibleOutline(xy: FloatArray, width: Int, height: Int): Boolean =
    width > 0 && height > 0 && xy.size == 8 && xy.indices.all { i ->
        xy[i] in 0f..(if (i % 2 == 0) width else height).toFloat()
    }

enum class CaptureHint(val message: String) {
    DARK("Add light or turn on the torch"),
    SOFT("Tap the text to focus"),
    SMALL("Move closer to fill the frame")
}

// Judge a grid inside the detected page. Only call an image soft if there is a
// pattern with appreciable contrast but neither fine edges nor sharp transitions.
internal fun qualityHint(y: ByteBuffer, stride: Int, w: Int, h: Int, p: List<Corner>): CaptureHint? {
    val area = p.indices.sumOf { i ->
        val a = p[i]
        val b = p[(i+1)%4]
        (a.x*b.y-b.x*a.y).toDouble()
    } / 2
    if (area < .22) return CaptureHint.SMALL
    val start = y.position()
    fun value(x: Int, row: Int) = y[start+row*stride+x].toInt() and 255
    var lit = 0
    var contrast = 0
    var sharp = 0
    for (j in 1..30) {
        val v = j/31f
        val x1 = p[0].x*(1-v) + p[3].x*v
        val x2 = p[1].x*(1-v) + p[2].x*v
        val y1 = p[0].y*(1-v) + p[3].y*v
        val y2 = p[1].y*(1-v) + p[2].y*v
        for (i in 1..40) {
            val u = i/41f
            val x = ((x1*(1-u)+x2*u)*w).toInt().coerceIn(4,w-5)
            val row = ((y1*(1-u)+y2*u)*h).toInt().coerceIn(4,h-5)
            val c = value(x,row)
            if (c >= 90) lit++
            if (max(abs(c-value(x+4,row)),abs(c-value(x,row+4))) >= 30) contrast++
            if (max(abs(c-value(x+1,row)),abs(c-value(x,row+1))) >= 25) sharp++
        }
    }
    return when {
        lit < 320 -> CaptureHint.DARK
        contrast >= 60 && sharp*14 < contrast -> CaptureHint.SOFT
        else -> null
    }
}
