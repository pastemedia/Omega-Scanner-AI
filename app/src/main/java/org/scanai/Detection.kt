package org.scanai

import java.nio.ByteBuffer
import kotlin.math.*
import org.opencv.core.*
import org.opencv.imgproc.Imgproc

// Read only the camera's Y plane. Keep the proxy open until this synchronous call returns.
fun detectLuma(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int): List<Corner>? {
    if (!buffer.isDirect || min(width,height) < 48 || rowStride < width ||
        buffer.remaining() < (height-1L)*rowStride + width) return null
    val camera = Mat(height,width,CvType.CV_8UC1,buffer.slice(),rowStride.toLong())
    try {
        val scale = 640.0/max(width,height)
        if (scale >= 1) return pageOutline(camera)
        val sample = Mat()
        try {
            Imgproc.resize(camera,sample,Size(),scale,scale,Imgproc.INTER_AREA)
            return pageOutline(sample)
        } finally { sample.release() }
    } finally { camera.release() }
}

internal fun pageOutline(source: Mat): List<Corner>? {
    val width = source.cols()
    val height = source.rows()
    if (min(width,height) < 48) return null
    val gray = Mat()
    val mask = Mat()
    val hierarchy = Mat()
    val curve = MatOfPoint2f()
    val approx = MatOfPoint2f()
    val indices = MatOfInt()
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(5.0,5.0))
    val reduced = Mat()
    val pixels by lazy(LazyThreadSafetyMode.NONE) { ByteArray(width*height).also { gray.get(0,0,it) } }

    fun findPaper(mode: Int = Imgproc.RETR_EXTERNAL): List<Corner>? {
        Imgproc.morphologyEx(mask,mask,Imgproc.MORPH_CLOSE,kernel)
        val contours = mutableListOf<MatOfPoint>()
        val area = mask.total().toDouble()
        var best = area*.13
        var crop: List<Corner>? = null
        try {
            Imgproc.findContours(mask,contours,hierarchy,mode,Imgproc.CHAIN_APPROX_SIMPLE)
            for (contour in contours) {
                // The contour of a broken edge can enclose almost no area. Its hull often
                // spans the page, so test the bounds before discarding a candidate.
                if (Imgproc.boundingRect(contour).area() < best) continue
                Imgproc.convexHull(contour, indices)
                val all = contour.toArray()
                curve.fromList(indices.toArray().map { all[it] })
                val size = Imgproc.contourArea(curve)
                if (size < best || size > area*.985) continue
                val perimeter = Imgproc.arcLength(curve,true)
                Imgproc.approxPolyDP(curve,approx,.021*perimeter,true)
                if (approx.total() > 4L) Imgproc.approxPolyDP(curve,approx,.042*perimeter,true)
                if (approx.total() != 4L || abs(Imgproc.contourArea(approx)-size) > size*.17) continue
                val points = approx.toList().map { Corner(it.x.toFloat()/(mask.cols()-1),it.y.toFloat()/(mask.rows()-1)) }
                val corners = pageCorners(points,width.toFloat()/height) ?: continue
                val refined = refineBoundary(corners,pixels,width,height) ?: continue
                if (!supportedByPaper(refined,pixels,width,height)) continue
                crop = refined
                best = size
            }
        } finally { contours.forEach { it.release() } }
        return crop
    }

    try {
        Imgproc.GaussianBlur(source,gray,Size(5.0,5.0),0.0)
        // A region mask picks up white-on-light pages even when gradient edges are faint.
        Imgproc.threshold(gray,mask,0.0,255.0,Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
        findPaper()?.let { return it }
        // Fall back to local edges when printed ink or uneven light dominates the histogram.
        // A coarser proposal joins partial edges through texture and keeps the
        // fallback affordable. Side fitting still uses the full resolution.
        val scale = 560.0/max(width,height)
        val edges = if (scale >= 1) gray else reduced.also {
            Imgproc.resize(gray,it,Size(),scale,scale,Imgproc.INTER_AREA)
        }
        Imgproc.Canny(edges,mask,13.0,29.0)
        findPaper(Imgproc.RETR_LIST)?.let { return it }
        Imgproc.Canny(edges,mask,4.0,10.0)
        return findPaper(Imgproc.RETR_LIST)
    } finally {
        gray.release()
        reduced.release()
        mask.release()
        hierarchy.release()
        curve.release()
        approx.release()
        indices.release()
        kernel.release()
    }
}

// A printed table or text block has similar paper brightness on both sides of its border.
// Test several positions on each edge so a shadow or a single text line cannot decide the crop.
private fun supportedByPaper(points: List<Corner>, pixels: ByteArray, w: Int, h: Int): Boolean {
    val distance = (min(w,h)*.018f).coerceIn(3f,10f)
    fun brightness(x: Float,y: Float): Int {
        val row = y.roundToInt().coerceIn(0,h-1)
        val col = x.roundToInt().coerceIn(0,w-1)
        return pixels[row*w+col].toInt() and 255
    }
    var light = 0
    var dark = 0
    var missing = 0
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i+1)%4]
        val dx = (b.x-a.x)*(w-1)
        val dy = (b.y-a.y)*(h-1)
        val scale = distance/hypot(dx,dy)
        var brighter = 0
        var darker = 0
        for (step in 1..9) {
            val x = a.x*(w-1)+dx*step/10
            val y = a.y*(h-1)+dy*step/10
            val inner = brightness(x-dy*scale,y+dx*scale)
            val outer = brightness(x+dy*scale,y-dx*scale)
            // Reject printed frames (same paper beyond the ink) and broad lighting ramps.
            val inside = brightness(x-dy*scale*2.2f,y+dx*scale*2.2f)
            val outside = brightness(x+dy*scale*2.2f,y-dx*scale*2.2f)
            val near = 3f/hypot(dx,dy)
            val stepContrast = brightness(x-dy*near,y+dx*near)-brightness(x+dy*near,y-dx*near)
            if (inner-outer >= 4 && inside-outside >= 4 && stepContrast >= max((inner-outer)*.58f,(inside-outside)*.39f)) brighter++
            if (outer-inner >= 6 && outside-inside >= 6 && -stepContrast >= (outer-inner)*.54f) {
                // Dense text on a white sheet can look like a dark rectangle after closing.
                // Accept dark paper only if its margin stays dark and relatively even.
                val even = (1..4).all { offset ->
                    val deeper = scale*(1f+offset*.2f)
                    val next = brightness(x-dy*deeper,y+dx*deeper)
                    outer-next >= 6 && abs(next-inner) <= max(14,(outer-inner)/3)
                }
                if (even) darker++
            }
        }
        if (brighter >= 5) light++
        if (darker >= 5) dark++
        if (max(darker,brighter) < 4) missing++
    }
    return missing == 0 && (light >= 3 || dark >= 3)
}

// Fit each side independently. Intersecting the fitted lines recovers the actual
// corners of a curled or rounded page, even when the contour cuts across the tip.
private data class Edge(val x: Double, val y: Double, val dx: Double, val dy: Double)

private fun refineBoundary(p: List<Corner>, pixels: ByteArray, w: Int, h: Int): List<Corner>? {
    val radius = (min(w,h)*.037).roundToInt().coerceIn(5,32)
    val profile = IntArray(radius*2+13)
    val offsets = DoubleArray(21)
    fun fit(a: Corner,b: Corner): Edge? {
        val x = a.x.toDouble()*(w-1)
        val y = a.y.toDouble()*(h-1)
        val dx = b.x.toDouble()*(w-1)-x
        val dy = b.y.toDouble()*(h-1)-y
        val length = hypot(dx,dy)
        val nx = -dy/length
        val ny = dx/length
        // Look perpendicular to the side. Prefer a nearby step over distant text.
        for (i in offsets.indices) {
            val t = (i+2)/24.0
            val cx = x + t*dx
            val cy = y + t*dy
            for (j in profile.indices) {
                val d = j-radius-6
                val col = (cx+d*nx).roundToInt().coerceIn(0,w-1)
                val row = (cy+d*ny).roundToInt().coerceIn(0,h-1)
                profile[j] = pixels[row*w+col].toInt() and 255
            }
            fun strength(j: Int) = abs(profile[j+2]-profile[j-2])
            var best = 0.0
            var offset = Double.NaN
            for (j in 6 until profile.size-6) {
                val value = strength(j)
                if (value < 4 || value < .46*abs(profile[j+6]-profile[j-6]) || value < strength(j-1) || value < strength(j+1)) continue
                val d = j-radius-6
                val score = min(value,48)/(1.0+abs(d)*.12)
                if (score <= best) continue
                val before = strength(j-1)
                val after = strength(j+1)
                val peak = 2*value-before-after
                offset = d + if (peak == 0) 0.0 else (after-before)*.5/peak
                best = score
            }
            offsets[i] = offset
        }
        // Choose the line supported by the most samples, then refit only its
        // inliers. This tolerates gaps, page numbers and shadows across a side.
        var bestCount = 0
        var base = 0.0
        var slope = 0.0
        for (i in 0..14) for (j in i+6..20) {
            val m = (offsets[j]-offsets[i])/(j-i)
            if (!m.isFinite() || abs(m*24) > radius*1.8) continue
            val b0 = offsets[i]-i*m
            val count = offsets.indices.count { abs(offsets[it] - (b0+m*it)) < 1.6 }
            if (count > bestCount) {
                bestCount = count
                base = b0
                slope = m
            }
        }
        if (bestCount < 9) return null
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        for (i in offsets.indices) {
            val v = offsets[i]
            if (!v.isFinite() || abs(v-(base+slope*i)) >= 1.6) continue
            val t = (i+2)/24.0
            sx += t
            sy += v
            sxx += t*t
            sxy += t*v
        }
        val delta = (bestCount*sxy-sx*sy)/(bestCount*sxx-sx*sx)
        val start = (sy-delta*sx)/bestCount
        if (max(abs(start),abs(start+delta)) > radius*1.3) return null
        return Edge(x+nx*start,y+ny*start,dx+nx*delta,dy+ny*delta)
    }
    val edges = List(4) { fit(p[it],p[(it+1)%4]) ?: return null }
    val intersections = List(4) {
        val a = edges[it]
        val b = edges[(it+3)%4]
        val cross = a.dx*b.dy-a.dy*b.dx
        if (abs(cross) < 1) return null
        val t = ((b.x-a.x)*b.dy-(b.y-a.y)*b.dx)/cross
        val x = (a.x+t*a.dx)/(w-1)
        val y = (a.y+t*a.dy)/(h-1)
        if (x !in -.01..1.01 || y !in -.01..1.01) return null
        Corner(x.toFloat().coerceIn(0f,1f),y.toFloat().coerceIn(0f,1f))
    }
    return intersections.takeIf(::validCrop)
}
