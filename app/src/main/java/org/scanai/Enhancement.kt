package org.scanai

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.math.abs
import kotlin.math.roundToInt

private data class Exposure(val dark: Int, val light: Int, val noise: Double, val skipCorrection: Boolean,
                            val paperColor: DoubleArray, val mayBeGray: Boolean)

// Sample native-resolution rows so that reducing the image doesn't hide sensor noise.
// Measure both adjacent and block-spanning second differences so JPEG quantization
// inside 8x8 blocks cannot mask blocky sensor grain.
private fun exposure(rgba: Mat): Exposure {
    val brightness = IntArray(256)
    val differences = IntArray(511)
    val blockDifferences = IntArray(511)
    val channels = Array(3) { IntArray(256) }
    val cols = rgba.cols()
    val row = ByteArray(cols * 4)
    val lumas = IntArray(cols)
    var saturated = 0
    var samples = 0
    for (y in 0 until rgba.rows() step maxOf(1, rgba.rows() / 40)) {
        rgba.get(y, 0, row)
        for (x in 0 until cols) {
            val i = x shl 2
            val r = row[i].toInt() and 255
            val g = row[i+1].toInt() and 255
            val b = row[i+2].toInt() and 255
            val value = (77*r + 150*g + 29*b) shr 8
            lumas[x] = value
            brightness[value]++
            channels[0][r]++
            channels[1][g]++
            channels[2][b]++
            if (maxOf(r,g,b) - minOf(r,g,b) > 54) saturated++
            if (x >= 2) differences[abs(value - 2*lumas[x-1] + lumas[x-2])]++
            if (x >= 12) blockDifferences[abs(value - 2*lumas[x-6] + lumas[x-12])]++
            samples++
        }
    }
    fun percentile(histogram: IntArray, fraction: Double): Int {
        val total = histogram.sum()
        if (total == 0) return 0
        var left = (total * fraction).roundToInt().coerceAtLeast(1)
        for (i in histogram.indices) {
            left -= histogram[i]
            if (left <= 0) return i
        }
        return 0
    }
    // Independent channel percentiles estimate the tint of the brightest paper.
    val white = DoubleArray(3) { percentile(channels[it], .93).toDouble() }
    val luma = (.299*white[0] + .587*white[1] + .114*white[2]).coerceAtLeast(1.0)
    val vivid = white.max() - white.min() > .30*luma
    val light = percentile(brightness, .93)
    val mostlyDark = percentile(brightness, .50) < light * .58
    // The median absolute second difference is about 1.65 times sigma for
    // independent Gaussian noise. Gradual shadows have little influence on it.
    val rawNoise = maxOf(percentile(differences, .5), percentile(blockDifferences, .5)) / 1.65
    val gain = if (rawNoise >= 2.2) 235.0 / light.coerceIn(115, 235) else 1.0
    val noise = rawNoise * gain
    val mixedColors = saturated > samples * .35 && white.max()-white.min() < 35
    return Exposure(percentile(brightness, .02), light, noise, mostlyDark || vivid || mixedColors,
        DoubleArray(3) { (white[it]/luma).coerceIn(.78,1.2) },
        channels[0].contentEquals(channels[1]) && channels[0].contentEquals(channels[2]))
}

/**
 * Infer illumination from unprinted paper. A stamp, a highlighter stroke or a
 * photograph must not serve as its own white point. Work on a thumbnail and
 * interpolate missing illumination only, never the original document pixels.
 */
private fun paperMap(small: Mat, light: Mat, scene: Exposure, boost: Mat): Boolean {
    val w = small.cols()
    val h = small.rows()
    val rgb = ByteArray(w*h*4)
    val white = ByteArray(w*h)
    small.get(0,0,rgb)
    light.get(0,0,white)
    val cell = 9
    val cols = (w+cell-1)/cell
    val rows = (h+cell-1)/cell
    val weights = IntArray(cols*rows)
    val values = IntArray(cols*rows)
    val neutral = DoubleArray(3) { 1.0 / scene.paperColor[it] }
    val pale = ByteArray(w*h)
    val cellX = IntArray(w) { it/cell }
    var paper = 0
    for (y in 0 until h) for (x in 0 until w) {
        val i = y*w+x
        val r = (rgb[4*i].toInt() and 255)*neutral[0]
        val g = (rgb[4*i+1].toInt() and 255)*neutral[1]
        val b = (rgb[4*i+2].toInt() and 255)*neutral[2]
        val value = white[i].toInt() and 255
        if (maxOf(r,g,b)-minOf(r,g,b) > 17 || value < scene.light*.38) continue
        val brightness = .299*r+.587*g+.114*b
        pale[i] = ((brightness/value - .55)*1400).toInt().coerceIn(0,255).toByte()
        if (abs(value - brightness) > 14) continue
        val index = (y/cell)*cols + cellX[x]
        weights[index]++
        values[index] += value
        paper++
    }
    if (paper < white.size*.24) return false

    // Keep a neighborhood around strong ink, colored stamps and photos on a
    // gentler curve. Boost only faint strokes surrounded by light paper.
    boost.create(h,w,CvType.CV_8U)
    boost.put(0,0,pale)
    val window = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0,9.0))
    try {
        Imgproc.erode(boost,boost,window)
        Imgproc.GaussianBlur(boost,boost,Size(7.0,7.0),1.25)
    } finally { window.release() }

    val field = Mat(rows,cols,CvType.CV_8U)
    val mask = Mat(rows,cols,CvType.CV_8U)
    val estimate = Mat()
    try {
        val missing = ByteArray(values.size) { if (weights[it]<6) -1 else 0 }
        field.put(0,0,ByteArray(values.size) { (values[it]/weights[it].coerceAtLeast(1)).toByte() })
        mask.put(0,0,missing)
        if (missing.any { it.toInt()!=0 } && missing.any { it.toInt()==0 }) {
            Photo.inpaint(field,mask,estimate,2.0,Photo.INPAINT_NS)
        } else field.copyTo(estimate)
        Imgproc.resize(estimate,estimate,small.size(),0.0,0.0,Imgproc.INTER_LINEAR)
        val smooth = ByteArray(w*h)
        estimate.get(0,0,smooth)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y*w+x
            val direct = white[i].toInt() and 255
            val nearby = smooth[i].toInt() and 255
            // Only substitute where the local estimate came from printed content.
            if (nearby > 0 && (missing[(y/cell)*cols + cellX[x]].toInt()!=0 ||
                    abs(nearby-direct) > 22)) white[i] = smooth[i]
        }
        light.put(0,0,white)
        protectFills(small,light,boost)
        Imgproc.GaussianBlur(light,light,Size(5.0,5.0),1.0)
        return true
    } finally {
        field.release()
        mask.release()
        estimate.release()
    }
}

// A broad gray fill can survive text removal and become its own white point.
// Recover the surrounding field only on compact, two-sided dips. A gradual
// lighting ramp is unchanged by closing. Leave isolated noise alone.
private fun protectFills(input: Mat, light: Mat, boost: Mat) {
    val radius = (minOf(light.cols(),light.rows())/15).coerceAtMost(24)
    if (radius < 8) return
    val k = 2.0*radius+1
    val wide = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(k,k))
    val small = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(5.0,5.0))
    val clean = Mat()
    val mask = Mat()
    try {
        Imgproc.morphologyEx(light,clean,Imgproc.MORPH_CLOSE,wide)
        Core.subtract(clean,light,mask)
        Imgproc.threshold(mask,mask,6.0,255.0,Imgproc.THRESH_BINARY)
        Imgproc.morphologyEx(mask,mask,Imgproc.MORPH_OPEN,small)
        if (!Core.hasNonZero(mask)) return
        // Do not darken an empty fold. A local black-hat filter distinguishes
        // small strokes from a broad dip, so faded type across a fold still
        // receives contrast. Limit all work to the low-resolution thumbnail.
        val strokes = Mat()
        try {
            Imgproc.cvtColor(input,strokes,Imgproc.COLOR_RGBA2GRAY)
            Imgproc.morphologyEx(strokes,strokes,Imgproc.MORPH_BLACKHAT,small)
            Imgproc.threshold(strokes,strokes,18.0,255.0,Imgproc.THRESH_BINARY)
            Imgproc.dilate(strokes,strokes,wide)
            Core.subtract(mask,strokes,strokes)
            boost.setTo(Scalar.all(0.0),strokes)
        } finally { strokes.release() }
        // Folds and cast shadows often run to the edge of the page. Join
        // the mask perimeter and remove the entire connected band.
        val unused = Mat()
        try {
            Imgproc.rectangle(mask,Point(),Point(mask.cols()-1.0,mask.rows()-1.0),Scalar.all(255.0),3)
            Imgproc.floodFill(mask,unused,Point(),Scalar.all(0.0))
        } finally { unused.release() }
        Imgproc.dilate(mask,mask,small)
        clean.copyTo(light,mask)
        boost.setTo(Scalar.all(0.0),mask)
    } finally {
        clean.release()
        mask.release()
        small.release()
        wide.release()
    }
}

// Apply extra contrast to single-channel grayscale pages in strips to keep memory bounded.
private fun liftFaintGrayInk(page: Mat, boost: Mat, curve: Mat) {
    if (!Core.hasNonZero(boost)) return
    val shade = Mat()
    try {
        curve.put(0,0,ByteArray(256) { i ->
            val v = i / 255.0
            (255 * 2.55 * v*v*v*(1-v)).roundToInt().toByte()
        })
        Imgproc.resize(boost,boost,page.size())
        for (y in 0 until page.rows() step 128) {
            val end = minOf(y+128,page.rows())
            val band = page.rowRange(y,end)
            val mask = boost.rowRange(y,end)
            try {
                Core.LUT(band,curve,shade)
                Core.multiply(shade,mask,shade,1.0/255)
                Core.subtract(band,shade,band)
            } finally {
                band.release()
                mask.release()
            }
        }
    } finally {
        shade.release()
    }
}

// Render color Smart pages in 128-row bands: whiten and de-cast near-white paper,
// lift faint neutral strokes, and avoid channel-clipping or over-darkening colored marks and photos.
private fun finishSmartColor(page: Mat, boost: Mat, toneLut: IntArray, colorLut: IntArray, ceiling: Double) {
    val hasBoost = Core.hasNonZero(boost)
    if (hasBoost) Imgproc.resize(boost, boost, page.size())
    val lift = IntArray(256) { i ->
        val v = i / 255.0
        (255 * 2.55 * v*v*v*(1-v)).roundToInt()
    }
    val cleanFloor = (ceiling - 7.0).roundToInt().coerceAtLeast(210)
    val ceilInt = ceiling.roundToInt()
    val cols = page.cols()
    val fullRgb = ByteArray(128 * cols * 3)
    val fullMask = if (hasBoost) ByteArray(128 * cols) else null
    for (y in 0 until page.rows() step 128) {
        val rows = minOf(128, page.rows() - y)
        val pixels = rows * cols
        val rgbBuf = if (rows == 128) fullRgb else ByteArray(pixels * 3)
        val maskBuf = if (!hasBoost) null else if (rows == 128) fullMask else ByteArray(pixels)
        val band = page.rowRange(y, y + rows)
        val maskBand = if (hasBoost) boost.rowRange(y, y + rows) else null
        try {
            band.get(0, 0, rgbBuf)
            maskBand?.get(0, 0, maskBuf)
            for (p in 0 until pixels) {
                val idx = p * 3
                val r = rgbBuf[idx].toInt() and 255
                val g = rgbBuf[idx+1].toInt() and 255
                val b = rgbBuf[idx+2].toInt() and 255
                if (r >= ceilInt && g >= ceilInt && b >= ceilInt) {
                    rgbBuf[idx] = -1; rgbBuf[idx+1] = -1; rgbBuf[idx+2] = -1
                    continue
                }
                val m = if (maskBuf != null) maskBuf[p].toInt() and 255 else 0
                if (r == g && g == b) {
                    var t = toneLut[r]
                    if (m > 0) t = (t - (lift[t] * m + 127) / 255).coerceAtLeast(0)
                    val v = t.toByte()
                    rgbBuf[idx] = v; rgbBuf[idx+1] = v; rgbBuf[idx+2] = v
                    continue
                }
                val hi = maxOf(r, g, b)
                val lo = minOf(r, g, b)
                val chr = hi - lo
                var tr: Int
                var tg: Int
                var tb: Int
                if (chr <= 16 && lo >= cleanFloor) {
                    val lum = (77*r + 150*g + 29*b + 128) shr 8
                    val tl = toneLut[lum]
                    val w = 16 - chr
                    tr = (toneLut[r] * chr + tl * w + 8) shr 4
                    tg = (toneLut[g] * chr + tl * w + 8) shr 4
                    tb = (toneLut[b] * chr + tl * w + 8) shr 4
                } else if (chr > 18) {
                    val cw = minOf(36, chr - 18)
                    val nw = 36 - cw
                    tr = (toneLut[r] * nw + colorLut[r] * cw + 18) / 36
                    tg = (toneLut[g] * nw + colorLut[g] * cw + 18) / 36
                    tb = (toneLut[b] * nw + colorLut[b] * cw + 18) / 36
                } else {
                    tr = toneLut[r]
                    tg = toneLut[g]
                    tb = toneLut[b]
                }
                if (m > 0) {
                    val lum = (77*tr + 150*tg + 29*tb + 128) shr 8
                    val d = (lift[lum] * m + 127) / 255
                    if (d > 0) {
                        tr = (tr - d).coerceAtLeast(0)
                        tg = (tg - d).coerceAtLeast(0)
                        tb = (tb - d).coerceAtLeast(0)
                    }
                }
                rgbBuf[idx] = tr.toByte()
                rgbBuf[idx+1] = tg.toByte()
                rgbBuf[idx+2] = tb.toByte()
            }
            band.put(0, 0, rgbBuf)
        } finally {
            maskBand?.release()
            band.release()
        }
    }
}

// Confirm the entire page is opaque grayscale. A single colored mark can
// fall between sampled rows. Round-trip short strips to bound temporary memory.
private fun extractIfGray(page: Mat, dst: Mat): Boolean {
    Imgproc.cvtColor(page,dst,Imgproc.COLOR_RGBA2GRAY)
    val check = Mat()
    try {
        for (y in 0 until page.rows() step 64) {
            val end = minOf(y+64,page.rows())
            val original = page.rowRange(y,end)
            val gray = dst.rowRange(y,end)
            try {
                Imgproc.cvtColor(gray,check,Imgproc.COLOR_GRAY2RGBA)
                Core.absdiff(original,check,check)
                val bytes = check.reshape(1)
                try {
                    if (Core.hasNonZero(bytes)) return false
                } finally { bytes.release() }
            } finally {
                original.release()
                gray.release()
            }
        }
        return true
    } finally { check.release() }
}

/** Consume the rectified RGBA page. Caller owns both Mats and the result aliases one. */
internal fun enhance(page: Mat, filter: Filter, dst: Mat, smoothWrinkles: Boolean = true): Mat {
    if (filter == Filter.ORIGINAL) return page
    val scene = exposure(page)
    val smart = filter == Filter.SMART
    // A dense photograph has no reliable paper reference. Keep its colors unchanged.
    if (smart && (scene.skipCorrection || scene.light < 65)) return page
    val paper = Mat()
    val thumb = Mat()
    val boost = Mat()
    val closeSize = if (smart) 9.0 else 13.0
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(closeSize,closeSize))
    val curve = Mat(1, 256, CvType.CV_8U)
    try {
        // Closing fills gaps in the paper caused by ink. Work on a small, single-channel
        // image and apply the same illumination correction to every color channel.
        val factor = minOf(.25, 448.0 / maxOf(page.cols(), page.rows()))
        val small = Size(maxOf(1.0, page.cols()*factor), maxOf(1.0, page.rows()*factor))
        Imgproc.resize(page, thumb, small, 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(thumb, paper, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.morphologyEx(paper, paper, Imgproc.MORPH_CLOSE, kernel)
        Imgproc.GaussianBlur(paper, paper, Size(7.0, 7.0), 1.5)
        if (smart && !paperMap(thumb,paper,scene,boost)) return page
        thumb.release()
        // Limit amplification on large patches of dark ink and in deep shadows.
        Core.max(paper, Scalar.all(maxOf(72.0, scene.light * .39)), paper)
        // In-place cvtColor first clones the entire RGBA input. Convert directly into
        // the narrower output and release the input before expanding the paper map.
        val gray = smart && scene.mayBeGray && extractIfGray(page,dst)
        val color = !gray && (smart || filter == Filter.COLOR)
        if (!gray) Imgproc.cvtColor(page, dst, if (color) Imgproc.COLOR_RGBA2RGB else Imgproc.COLOR_RGBA2GRAY)
        page.release()
        if (scene.noise >= 3.2) {
            val sigma = (.48 + scene.noise * .055).coerceAtMost(.82)
            val smooth = Mat()
            val diff = Mat()
            try {
                Imgproc.GaussianBlur(dst, smooth, Size(3.0, 3.0), sigma)
                Core.absdiff(dst, smooth, diff)
                if (diff.channels() == 3) Imgproc.cvtColor(diff, diff, Imgproc.COLOR_RGB2GRAY)
                Imgproc.threshold(diff, diff, 9.5, 255.0, Imgproc.THRESH_BINARY_INV)
                smooth.copyTo(dst, diff)
            } finally {
                diff.release()
                smooth.release()
            }
        }
        if (smart && smoothWrinkles) refineFoldLighting(dst,paper,scene.paperColor,boost)
        if (color) Imgproc.cvtColor(paper, paper, Imgproc.COLOR_GRAY2RGB)
        if (smart && color) Core.multiply(paper, Scalar(scene.paperColor),paper)
        // Flat lighting can produce one white point across the page. Normalize
        // the 256 possible input levels once instead of expanding a full map.
        val values = paper.reshape(1)
        val range = try { Core.minMaxLoc(values) } finally { values.release() }
        if (range.minVal == range.maxVal) {
            curve.put(0,0,ByteArray(256) { it.toByte() })
            Core.divide(curve,Scalar.all(range.minVal),curve,254.0)
            Core.LUT(dst,curve,dst)
        } else {
            Imgproc.resize(paper, paper, dst.size())
            Core.divide(dst, paper, dst, 254.0)
        }
        paper.release()
        if (smart && scene.noise < 1.5 && maxOf(dst.cols(),dst.rows()) > 2000) {
            Imgproc.GaussianBlur(dst,paper,Size(3.0,3.0),.85)
            Core.addWeighted(dst,1.14,paper,-.14,0.0,dst)
        }

        if (filter == Filter.INK) {
            val window = (minOf(dst.cols(), dst.rows()) / 28).coerceIn(21, 81) or 1
            val local = Mat()
            try {
                Imgproc.adaptiveThreshold(dst, local, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                    Imgproc.THRESH_BINARY, window, (8.0 + 1.6 * scene.noise).coerceAtMost(24.0))
                Imgproc.threshold(dst, dst, 152.0, 255.0, Imgproc.THRESH_BINARY)
                Core.bitwise_and(dst, local, dst)
            } finally { local.release() }
        } else {
            // A soft white shoulder suppresses paper grain without clipping
            // the darker half of the tonal range.
            val contrast = if (smart) (.12 + (155 - (scene.light-scene.dark)).coerceIn(0,100)/500.0) else .25
            val ceiling = if (smart) 249.0 - minOf(13.5, scene.noise*2.3) else 251.0 - minOf(9.0, scene.noise*2.0)
            val toneLut = IntArray(256) { i ->
                val v = minOf(1.0, i/ceiling)
                (255 * (v - contrast*v*(1-v))).roundToInt()
            }
            if (smart && color) {
                val colorLut = IntArray(256) { i ->
                    val v = minOf(1.0, i / 254.0)
                    val cFactor = contrast * (1.0 - .68 * ((i - 110) / 110.0).coerceIn(0.0, 1.0))
                    (255 * (v - cFactor*v*(1-v))).roundToInt()
                }
                finishSmartColor(dst, boost, toneLut, colorLut, ceiling)
            } else {
                curve.put(0, 0, ByteArray(256) { toneLut[it].toByte() })
                Core.LUT(dst, curve, dst)
                if (smart) liftFaintGrayInk(dst, boost, curve)
            }
        }
        return dst
    } finally {
        thumb.release()
        paper.release()
        boost.release()
        kernel.release()
        curve.release()
    }
}
