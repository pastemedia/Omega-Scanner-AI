package org.scanai

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

private const val STRIPS = 24

// Find the vertical displacement of two adjacent columns of print. A small
// search window avoids confusing one line with the next on regularly spaced text.
private fun alignment(a: DoubleArray, b: DoubleArray, center: Int, radius: Int): Double? {
    val scores = DoubleArray(2*radius+1) { i ->
        val delta = center+i-radius
        var score = 0.0
        for (y in max(0,-delta) until min(a.size,a.size-delta)) score += a[y]*b[y+delta]
        score
    }
    val i = scores.indices.maxBy { scores[it] }
    if (scores[i] < .35) return null
    val whole = center+i-radius.toDouble()
    if (i == 0 || i == scores.lastIndex) return whole
    val gap = 2*scores[i]-scores[i-1]-scores[i+1]
    return whole + if (gap > 0) .5*(scores[i+1]-scores[i-1])/gap else 0.0
}

internal fun findTextColumns(mask: ByteArray, w: Int, h: Int): List<IntRange> {
    val gutter = max(3,w/180)
    var gap = 0
    var start = -1
    val columns = ArrayList<IntRange>(6)
    for (x in 0 until w) {
        var ink = 0
        for (y in h/8 until h-h/8) {
            if (mask[y*w+x].toInt()!=0) ink++
            if (ink > h/200) break
        }
        if (ink > h/200) {
            if (start < 0) start = x
            gap = 0
        } else if (start >= 0) {
            gap++
            if (gap == gutter) {
                val end = x - gap
                if (end - start + 1 >= w/22) columns.add(start..end)
                start = -1
            }
        }
    }
    if (start >= 0 && w-start-gap >= w/22) columns.add(start..(w-1-gap))
    return columns
}

// Staggered cell contents can look curved on a flat form. Two long straight
// rules through the center contradict a nonlinear remap. Look for small
// tilts too, allowing one pixel for sampling and rounding.
internal fun supportsText(mask: ByteArray, w: Int, h: Int, nonlinear: Boolean): Boolean {
    val center = w/2
    fun ruled(y: Int, rise: Int): Boolean {
        for (x in w/6 until w*5/6 step 5) {
            val row = y+(x-center)*rise/center
            if (row !in 1 until h-1) return false
            val p = row*w+x
            if (mask[p].toInt()==0 && mask[p-w].toInt()==0 && mask[p+w].toInt()==0) return false
        }
        return true
    }
    var detailed = 0
    var ruling = -h
    // On a tilted receipt only a short segment of a text line crosses
    // each horizontal row. Rotation needs fewer strokes than dewarping.
    val minRuns = if (nonlinear) w/50 else max(6,w/120)
    val clusterSpan = w/5
    val recent = IntArray(5)
    for (y in 2 until h-2) {
        // Repeated decorative waves can agree on a bend or diagonal slope but lack
        // character-spaced clusters of separate strokes within a word-sized span.
        var runs = 0
        var clustered = false
        val start = y*w
        for (i in start+1 until start+w) {
            if (mask[i].toInt()!=0 && mask[i-1].toInt()==0) {
                val x = i - start
                if (!clustered && runs >= 4 && x - recent[(runs-4)%5] <= clusterSpan) clustered = true
                recent[runs % 5] = x
                runs++
                if (clustered && runs > minRuns) {
                    detailed++
                    break
                }
            }
        }
        // Straight rules support a rotation, but contradict a bend.
        if (!nonlinear || mask[start+center].toInt()==0 || y-ruling < w/35) continue
        if ((-w/12..w/12).any { ruled(y,it) }) {
            if (ruling >= 0) return false
            ruling = y
        }
    }
    val minRows = if (nonlinear) h/40 else minOf(h/40,5)
    if (detailed < minRows) return false
    // Several independent columns separated by persistent white gutters
    // can have different baseline heights even on perfectly flat paper.
    return findTextColumns(mask,w,h).size < 4
}

// Correlate rows of ink in narrow strips without reading the script. Only
// a broad run of columns agreeing on several repeated lines is usable.
private fun textCurve(mask: ByteArray, w: Int, h: Int): DoubleArray? {
    val profiles = Array(STRIPS) { i ->
        val a = i*w/STRIPS
        val b = (i+1)*w/STRIPS
        val rows = DoubleArray(h)
        var count = 0
        for (y in h/50 until h-h/50) {
            var hits = 0
            for (x in a until b) if (mask[y*w+x].toInt()!=0) hits++
            if (hits > .80*(b-a)) continue // Ignore solid rules and blocks.
            rows[y] = hits.toDouble()
            count += hits
        }
        val signal = DoubleArray(h)
        if (count > .012*h*(b-a) && count < .30*h*(b-a)) {
            // Subtract the local mean so that headings, gaps and page
            // boundaries contribute less than the individual strokes.
            val prefix = DoubleArray(h+1)
            for (y in 0 until h) prefix[y+1] = prefix[y]+rows[y]
            val radius = max(6,w/52)
            var norm = 0.0
            for (y in 1 until h-1) {
                val mean = (prefix[min(h,y+radius)]-prefix[max(0,y-radius)])/(2*radius)
                signal[y] = .25*(rows[y-1]+2*rows[y]+rows[y+1])-mean
                norm += signal[y]*signal[y]
            }
            if (norm > 0) {
                val scale = 1/sqrt(norm)
                for (y in signal.indices) signal[y] *= scale
            }
        }
        signal
    }
    val step = w.toDouble()/STRIPS
    val offsets = DoubleArray(STRIPS)
    var start = 0
    var left = 0
    var right = 0
    for (i in 1 until STRIPS) {
        val shift = alignment(profiles[i-1],profiles[i],0,ceil(.24*step).toInt())
        if (shift == null) start = i else offsets[i] = offsets[i-1]+shift
        if (i-start > right-left) {
            left = start
            right = i
        }
    }
    if (right-left < 13) return null

    // Refit to a common line pattern to remove the drift from summing
    // noisy pairwise estimates. Smooth in x before mapping full-size pixels.
    fun project(shifts: DoubleArray): DoubleArray {
        val rows = DoubleArray(h)
        for (i in left..right) {
            val d = floor(shifts[i]).toInt()
            val f = shifts[i]-d
            val p = profiles[i]
            for (y in max(0,-d) until min(h,h-1-d)) {
                rows[y] += p[y+d]*(1-f)+p[y+d+1]*f
            }
        }
        return rows
    }
    fun center() {
        var sum = 0.0
        for (i in left..right) sum += offsets[i]
        for (i in left..right) offsets[i] -= sum/(right-left+1)
    }
    center()
    repeat(2) {
        val model = project(offsets)
        val fit = offsets.copyOf()
        for (i in left..right) {
            fit[i] = alignment(model,profiles[i],offsets[i].roundToInt(),ceil(step*.16).toInt()) ?: offsets[i]
        }
        for (i in left+1 until right) offsets[i] = .25*(fit[i-1]+2*fit[i]+fit[i+1])
        offsets[left] = fit[left]
        offsets[right] = fit[right]
        center()
    }

    // Distinguish a bend from a simple tilt. Both halves of the page must
    // produce sharper text lines than either the original or a linear fit.
    val middle = (left+right)*.5
    var xy = 0.0
    var xx = 0.0
    var energy = 0.0
    var steepest = 0.0
    for (i in left..right) {
        xy += offsets[i]*(i-middle)
        xx += (i-middle)*(i-middle)
        if (abs(offsets[i]) > min(.05*w,.06*h)) return null
        if (i > left) {
            val delta = offsets[i]-offsets[i-1]
            energy += delta*delta
            steepest = max(steepest,abs(delta))
        }
    }
    // A sudden step between columns of type can resemble a fold. Require
    // the slope to be distributed across several neighboring strips.
    if (steepest > .30*step || steepest*steepest > .25*energy) return null
    val line = DoubleArray(STRIPS) { (it-middle)*xy/xx }
    var residual = 0.0
    for (i in left..right) residual += (offsets[i]-line[i]).pow(2)
    if (sqrt(residual/(right-left+1)) < max(1.3,.002*w)) return null
    val original = project(DoubleArray(STRIPS))
    val linear = project(line)
    val flat = project(offsets)
    for (half in 0..1) {
        var before = 0.0
        var tilted = 0.0
        var after = 0.0
        var peaks = 0
        var previous = -h
        var gap = true
        for (y in half*h/2 until (half+1)*h/2) {
            before += original[y]*original[y]
            tilted += linear[y]*linear[y]
            after += flat[y]*flat[y]
            if (flat[y] < 0) gap = true
            if (gap && flat[y] > (right-left+1)/sqrt(h.toDouble()) && y-previous > w/55) {
                peaks++
                gap = false
                previous = y
            }
        }
        if (peaks < 3 || after < 1.12*max(before,tilted)) return null
    }
    if (!supportsText(mask,w,h,nonlinear=true)) return null
    for (i in 0 until left) offsets[i] = offsets[left]
    for (i in right+1 until STRIPS) offsets[i] = offsets[right]
    return offsets
}

private fun remapCurve(image: Mat, curve: DoubleArray, scale: Double): Mat {
    val w = image.cols()
    val h = image.rows()
    // A vertical remap retains the original width and height. Fade to zero
    // at the top and bottom so even ink touching the margins stays in frame.
    val dy = FloatArray(w) { x ->
        val t = ((x+.5)*STRIPS/w-.5).coerceIn(0.0,STRIPS-1.0)
        val i = min(t.toInt(),STRIPS-2)
        ((curve[i]+(t-i)*(curve[i+1]-curve[i]))/scale).toFloat()
    }
    val fade = max(.045f*h,dy.maxOf { abs(it) }*4)
    val band = 64
    val rows = FloatArray(w*band) { (it%w).toFloat() }
    val mapX = Mat(band,w,CvType.CV_32F)
    val mapY = Mat(band,w,CvType.CV_32F)
    val out = Mat()
    try {
        out.create(h,w,image.type())
        mapX.put(0,0,rows)
        for (y in 0 until h step band) {
            val end = min(h,y+band)
            for (r in y until end) {
                val factor = min(1f,min(r,h-1-r)/fade)
                for (x in 0 until w) rows[(r-y)*w+x] = r+factor*dy[x]
            }
            mapY.put(0,0,rows)
            val mx = mapX.rowRange(0,end-y)
            val my = mapY.rowRange(0,end-y)
            val dst = out.rowRange(y,end)
            try {
                Imgproc.remap(image,dst,mx,my,Imgproc.INTER_CUBIC,Core.BORDER_REPLICATE)
            } finally {
                dst.release()
                my.release()
                mx.release()
            }
        }
        return out
    } catch (e: Throwable) {
        out.release()
        throw e
    } finally {
        mapX.release()
        mapY.release()
    }
}

/** Return a new corrected page only when several lines share a consistent curve. */
internal fun flattenText(image: Mat): Mat? {
    val w = image.cols()
    val h = image.rows()
    val scale = minOf(1.0,920.0/w,1280.0/h)
    if (min(w,h)*scale < 320) return null
    val thumb = Mat()
    val gray = Mat()
    val curve = try {
        Imgproc.resize(image,thumb,Size(),scale,scale,Imgproc.INTER_AREA)
        if (thumb.channels()==1) thumb.copyTo(gray) else Imgproc.cvtColor(thumb,gray,Imgproc.COLOR_RGB2GRAY)
        Imgproc.adaptiveThreshold(gray,gray,255.0,Imgproc.ADAPTIVE_THRESH_MEAN_C,Imgproc.THRESH_BINARY_INV,25,24.0)
        val ink = Core.countNonZero(gray)
        if (ink < gray.total()*.012 || ink > gray.total()*.25) return null
        val mask = ByteArray(gray.total().toInt())
        gray.get(0,0,mask)
        textCurve(mask,gray.cols(),gray.rows()) ?: return null
    } finally {
        gray.release()
        thumb.release()
    }
    return remapCurve(image, curve, scale)
}

/** Share one resized grayscale thumbnail across curvature and linear deskew in Smart scans. */
internal fun flattenOrStraighten(image: Mat, smoothWrinkles: Boolean): Mat? {
    if (!smoothWrinkles) return straighten(image, guardLayout = false)
    val w = image.cols()
    val h = image.rows()
    if (min(w, h) < 55) return null
    val scale = minOf(1.0, 920.0/w, 1280.0/h)
    if (min(w, h) * scale < 320) return straighten(image, guardLayout = true)
    val thumb = Mat()
    val gray = Mat()
    val maskMat = Mat()
    try {
        Imgproc.resize(image, thumb, Size(), scale, scale, Imgproc.INTER_AREA)
        if (thumb.channels() == 1) thumb.copyTo(gray) else Imgproc.cvtColor(thumb, gray, Imgproc.COLOR_RGB2GRAY)
        thumb.release()
        Imgproc.adaptiveThreshold(gray, maskMat, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 24.0)
        val ink = Core.countNonZero(maskMat)
        if (ink >= maskMat.total() * .012 && ink <= maskMat.total() * .25) {
            val mask = ByteArray(maskMat.total().toInt())
            maskMat.get(0, 0, mask)
            val curve = textCurve(mask, maskMat.cols(), maskMat.rows())
            if (curve != null) return remapCurve(image, curve, scale)
        }
        // Reuse the already-resized grayscale thumbnail when falling back to linear deskew.
        Imgproc.adaptiveThreshold(gray, maskMat, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 22.0)
        val angle = skewDegreesFromMask(maskMat, guardLayout = true)
        return rotatePage(image, angle)
    } finally {
        maskMat.release()
        gray.release()
        thumb.release()
    }
}
