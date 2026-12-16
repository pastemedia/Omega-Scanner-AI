package org.scanai

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

private data class Exposure(val dark: Int, val light: Int, val noise: Double, val colorful: Boolean)

// Sample native-resolution rows so that reducing the image doesn't hide sensor noise.
private fun exposure(rgba: Mat): Exposure {
    val brightness = IntArray(256)
    val differences = IntArray(511)
    val row = ByteArray(rgba.cols() * 4)
    var saturated = 0
    var samples = 0
    for (y in 0 until rgba.rows() step maxOf(1, rgba.rows() / 40)) {
        rgba.get(y, 0, row)
        var previous = 0
        var before = 0
        for (i in row.indices step 4) {
            val r = row[i].toInt() and 255
            val g = row[i+1].toInt() and 255
            val b = row[i+2].toInt() and 255
            val value = (77*r + 150*g + 29*b) shr 8
            brightness[value]++
            if (maxOf(r,g,b) - minOf(r,g,b) > 54) saturated++
            if (i >= 8) differences[abs(value - 2*previous + before)]++
            before = previous
            previous = value
            samples++
        }
    }
    fun percentile(histogram: IntArray, fraction: Double): Int {
        var left = (histogram.sum() * fraction).roundToInt().coerceAtLeast(1)
        for (i in histogram.indices) {
            left -= histogram[i]
            if (left <= 0) return i
        }
        return 0
    }
    // A second difference removes slow illumination gradients. Its median absolute
    // value for independent Gaussian noise is approximately 1.65 times sigma.
    return Exposure(percentile(brightness, .02), percentile(brightness, .93),
        percentile(differences, .5) / 1.65, saturated > samples * .35)
}

/** Consume the rectified RGBA page. Caller owns both Mats and the result aliases one. */
internal fun enhance(page: Mat, filter: Filter, dst: Mat): Mat {
    if (filter == Filter.ORIGINAL) return page
    val scene = exposure(page)
    val smart = filter == Filter.SMART
    // A dense photograph has no reliable paper reference. Keep its colors unchanged.
    if (smart && (scene.colorful || scene.light < 65)) return page
    val color = smart || filter == Filter.COLOR
    val paper = Mat()
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(13.0, 13.0))
    val curve = Mat(1, 256, CvType.CV_8U)
    try {
        // Closing fills gaps in the paper caused by ink. Work on a small, single-channel
        // image and apply the same illumination correction to every color channel.
        val factor = minOf(.25, 448.0 / maxOf(page.cols(), page.rows()))
        val small = Size(maxOf(1.0, page.cols()*factor), maxOf(1.0, page.rows()*factor))
        Imgproc.resize(page, paper, small, 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(paper, paper, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.morphologyEx(paper, paper, Imgproc.MORPH_CLOSE, kernel)
        Imgproc.GaussianBlur(paper, paper, Size(7.0, 7.0), 1.5)
        // Limit amplification on large patches of dark ink and in deep shadows.
        Core.max(paper, Scalar.all(maxOf(72.0, scene.light * .39)), paper)
        // In-place cvtColor first clones the entire RGBA input. Convert directly into
        // the narrower output and release the input before expanding the paper map.
        Imgproc.cvtColor(page, dst, if (color) Imgproc.COLOR_RGBA2RGB else Imgproc.COLOR_RGBA2GRAY)
        page.release()
        if (scene.noise >= 3.5) {
            val sigma = (.50 + scene.noise * .025).coerceAtMost(.8)
            Imgproc.GaussianBlur(dst, dst, Size(3.0, 3.0), sigma)
        }
        if (color) Imgproc.cvtColor(paper, paper, Imgproc.COLOR_GRAY2RGB)
        Imgproc.resize(paper, paper, dst.size())
        Core.divide(dst, paper, dst, 254.0)

        if (filter == Filter.INK) {
            val window = (minOf(dst.cols(), dst.rows()) / 28).coerceIn(21, 81) or 1
            Imgproc.adaptiveThreshold(dst, dst, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C,
                Imgproc.THRESH_BINARY, window, (8.0 + 1.7 * scene.noise).coerceAtMost(24.0))
        } else {
            // Expand pale strokes more strongly on faded pages. A curve anchored at
            // black and white avoids clipping the darker half of the tonal range.
            val contrast = if (smart) {
                val spread = scene.light - scene.dark
                (.20 + (160 - spread).coerceIn(0, 130) / 220.0) / (1 + scene.noise * .055)
            } else .25
            curve.put(0, 0, ByteArray(256) { i ->
                (i - contrast * i * (1.0 - i / 255.0)).roundToInt().toByte()
            })
            Core.LUT(dst, curve, dst)
        }
        return dst
    } finally {
        paper.release()
        kernel.release()
        curve.release()
    }
}
