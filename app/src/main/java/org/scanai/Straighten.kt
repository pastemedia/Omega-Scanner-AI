package org.scanai

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

/** Infer a common text baseline from dark strokes. Search a small thumbnail only. */
@JvmOverloads
internal fun skewDegrees(input: Mat, guardLayout: Boolean = true): Double {
    if (min(input.width(), input.height()) < 55) return 0.0
    val scale = min(1.0, 960.0 / max(input.width(), input.height()))
    val reduced = Mat()
    val gray = Mat()
    val mask = Mat()
    try {
        Imgproc.resize(input, reduced, Size(), scale, scale, Imgproc.INTER_AREA)
        if (reduced.channels() == 1) reduced.copyTo(gray)
        else Imgproc.cvtColor(reduced, gray, Imgproc.COLOR_RGB2GRAY)
        // Retain local contrast, even when the paper itself is in shadow.
        Imgproc.adaptiveThreshold(gray, mask, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C,
            Imgproc.THRESH_BINARY_INV, 25, 22.0)
        return skewDegreesFromMask(mask, guardLayout)
    } finally {
        reduced.release()
        gray.release()
        mask.release()
    }
}

internal fun skewDegreesFromMask(mask: Mat, guardLayout: Boolean): Double {
    val count = Core.countNonZero(mask)
    if (count < 200 || count > mask.total() * 0.23) return 0.0
    val pixels = ByteArray(mask.total().toInt())
    mask.get(0, 0, pixels)
    val step = (count + 39999) / 40000
    val xs = IntArray((count + step - 1) / step)
    val ys = IntArray(xs.size)
    val width = mask.width()
    val height = mask.height()
    var source = 0
    var n = 0
    for (i in pixels.indices) {
        if (pixels[i].toInt() == 0 || source++ % step != 0) continue
        xs[n] = i % width - width / 2
        ys[n++] = i / width
    }
    val angle = textSlope(xs, ys, height, width)
    if (angle == 0.0 || !guardLayout) return angle
    if (!supportsText(pixels, width, height, nonlinear = false)) return 0.0
    // Two or three upright columns with staggered vertical padding can produce a
    // false cross-column tilt. Confirm the angle also sharpens individual columns.
    val cols = findTextColumns(pixels, width, height)
    if (cols.size in 2..3) {
        val pad = width / 8 + 2
        val rows = DoubleArray(height + 2 * pad)
        fun withinColumns(deg: Double): Double {
            val slope = tan(Math.toRadians(deg))
            var total = 0.0
            for (col in cols) {
                val minX = col.first - width / 2
                val maxX = col.last - width / 2
                val center = (minX + maxX) * .5
                rows.fill(0.0)
                for (i in 0 until n) {
                    val x = xs[i]
                    if (x < minX || x > maxX) continue
                    val row = ys[i] + pad - (x - center) * slope
                    val lower = row.toInt()
                    val fraction = row - lower
                    rows[lower] += 1 - fraction
                    rows[lower + 1] += fraction
                }
                for (i in 1 until rows.lastIndex) {
                    val ink = rows[i - 1] + 2 * rows[i] + rows[i + 1]
                    total += ink * ink
                }
            }
            return total
        }
        if (withinColumns(angle) <= withinColumns(0.0) * 1.08) return 0.0
    }
    return angle
}

// At the correct angle, more ink falls in the same rows, with clear gaps between lines.
// Interpolate row weights to keep near-horizontal angles from winning due to rounding.
internal fun textSlope(xs: IntArray, ys: IntArray, height: Int, width: Int): Double {
    val pad = width / 8 + 2
    val rows = DoubleArray(height + 2 * pad)
    fun score(angle: Double): Double {
        rows.fill(0.0)
        val slope = tan(Math.toRadians(angle))
        for (i in xs.indices) {
            val row = ys[i] + pad - xs[i] * slope
            val lower = row.toInt()
            val fraction = row - lower
            rows[lower] += 1 - fraction
            rows[lower + 1] += fraction
        }
        var sum = 0.0
        for (i in 1 until rows.lastIndex) {
            val ink = rows[i - 1] + 2 * rows[i] + rows[i + 1]
            sum += ink * ink
        }
        return sum
    }
    val base = score(0.0)
    var best = base
    var degrees = 0.0
    fun check(angle: Double) {
        val value = score(angle)
        if (value > best) {
            best = value
            degrees = angle
        }
    }
    for (i in -20..20) if (i != 0) check(i * .5)
    if (degrees == 0.0 || abs(degrees) >= 10.0) return 0.0
    val coarse = degrees
    for (i in -4..4) check(coarse + .1 * i)
    return if (best > base * 1.10 && abs(degrees) >= .5) degrees else 0.0
}

internal fun rotatePage(image: Mat, angle: Double): Mat? {
    if (angle == 0.0) return null
    val w = image.cols()
    val h = image.rows()
    val rad = Math.toRadians(angle)
    val targetWidth = ceil(w * cos(rad) + h * abs(sin(rad)))
    val targetHeight = ceil(h * cos(rad) + w * abs(sin(rad)))
    val transform = Imgproc.getRotationMatrix2D(Point((w-1)/2.0, (h-1)/2.0), angle, 1.0)
    val out = Mat()
    try {
        transform.put(0, 2, transform.get(0, 2)[0] + (targetWidth-w) / 2)
        transform.put(1, 2, transform.get(1, 2)[0] + (targetHeight-h) / 2)
        Imgproc.warpAffine(image, out, transform, Size(targetWidth, targetHeight), Imgproc.INTER_CUBIC,
            Core.BORDER_CONSTANT, Scalar.all(255.0))
        return out
    } catch (e: Throwable) {
        out.release()
        throw e
    } finally { transform.release() }
}

/** Returns a new expanded image when a correction is justified. Caller owns both Mats. */
@JvmOverloads
internal fun straighten(image: Mat, guardLayout: Boolean = true): Mat? =
    rotatePage(image, skewDegrees(image, guardLayout))
