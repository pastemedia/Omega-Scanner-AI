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
        // Faint paper on a light desk can be less pronounced than a gentle
        // lighting gradient. Test both additive and multiplicative reflectance masks.
        if (leveledMask(edges,mask,proportional=false)) findPaper()?.let { return it }
        if (leveledMask(edges,mask,proportional=true)) findPaper()?.let { return it }
        Imgproc.Canny(edges,mask,13.0,29.0)
        findPaper(Imgproc.RETR_LIST)?.let { return it }
        Imgproc.Canny(edges,mask,4.0,10.0)
        findPaper(Imgproc.RETR_LIST)?.let { return it }
        // A shadow or objects touching the sheet may join its contour to the
        // desk. Only then try independent straight sides, with a stricter veto.
        for (corners in lineCandidates(gray)) {
            val refined = refineBoundary(corners,pixels,width,height) ?: continue
            if (supportedByPaper(refined,pixels,width,height,strict=true)) return refined
        }
        return null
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

// A small corner patch estimates the visible backing, provided the four
// patches are consistent with a gradual illumination change. Extrapolate
// the bilinear background from patch centers, not from the image bounds.
private fun leveledMask(input: Mat, output: Mat, proportional: Boolean = false): Boolean {
    val scale = min(1.0,320.0/max(input.cols(),input.rows()))
    val small = Mat()
    try {
        Imgproc.resize(input,small,Size(),scale,scale,Imgproc.INTER_AREA)
        val w = small.cols()
        val h = small.rows()
        if (min(w,h) < 64) return false
        val pixels = ByteArray(w*h)
        small.get(0,0,pixels)
        val size = (min(w,h)/40).coerceAtLeast(3)
        fun backing(x: Int,y: Int): Float {
            var sum = 0
            for (row in y until y+size) for (col in x until x+size)
                sum += pixels[row*w+col].toInt() and 255
            return sum.toFloat()/(size*size)
        }
        val a = backing(0,0)
        val b = backing(w-size,0)
        val c = backing(w-size,h-size)
        val d = backing(0,h-size)
        val low = minOf(a,b,c,d)
        if (low < 100 || maxOf(a,b,c,d)-low > 112f || abs(a+c-b-d) > 22) return false
        if (proportional && maxOf(a,b,c,d)-low < 12f) return false
        val origin = (size-1)*.5f
        for (y in 0 until h) {
            val t = (y-origin)/(h-size)
            val left = a+(d-a)*t
            val step = (b+(c-b)*t-left)/(w-size)
            for (x in 0 until w) {
                val i = y*w+x
                val bg = left+(x-origin)*step
                val difference = (pixels[i].toInt() and 255)-bg
                val limit = if (proportional) max(4.2f, bg*.043f) else 5f
                pixels[i] = if (difference >= limit) (-1).toByte() else 0
            }
        }
        output.create(h,w,CvType.CV_8UC1)
        output.put(0,0,pixels)
        val nz = Core.countNonZero(output)
        return nz > w*h/10 && nz < w*h*9/10
    } finally { small.release() }
}

// A printed table or text block has similar paper brightness on both sides of its border.
// Test several positions on each edge so a shadow or a single text line cannot decide the crop.
private fun supportedByPaper(points: List<Corner>, pixels: ByteArray, w: Int, h: Int, strict: Boolean = false): Boolean {
    val distance = (min(w,h)*.018f).coerceIn(3f,10f)
    val nearStep = max(3f, min(w,h)*.0058f)
    fun brightness(x: Float,y: Float): Int {
        val row = y.roundToInt().coerceIn(0,h-1)
        val col = x.roundToInt().coerceIn(0,w-1)
        return pixels[row*w+col].toInt() and 255
    }
    var light = 0
    var dark = 0
    var missing = 0
    var pairedBorders = 0
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i+1)%4]
        val dx = (b.x-a.x)*(w-1)
        val dy = (b.y-a.y)*(h-1)
        val len = hypot(dx,dy)
        val scale = distance/len
        val near = nearStep/len
        var brighter = 0
        var darker = 0
        var paired = 0
        for (step in 1..9) {
            val x = a.x*(w-1)+dx*step/10
            val y = a.y*(h-1)+dy*step/10
            val inner = brightness(x-dy*scale,y+dx*scale)
            val outer = brightness(x+dy*scale,y-dx*scale)
            // Reject printed frames (same paper beyond the ink) and broad lighting ramps.
            val inside = brightness(x-dy*scale*2.2f,y+dx*scale*2.2f)
            val outside = brightness(x+dy*scale*2.2f,y-dx*scale*2.2f)
            // Very wide printed rules can cover the usual probe distances. Look
            // for the same pale paper returning on both sides of a dark band.
            val paper = max(inner,outer)
            if (paper >= 145 && min(inner,outer) <= paper-60 &&
                abs(brightness(x-dy*scale*5,y+dx*scale*5)-paper) < 20 &&
                abs(brightness(x+dy*scale*5,y-dx*scale*5)-paper) < 20) paired++
            val stepContrast = brightness(x-dy*near,y+dx*near)-brightness(x+dy*near,y-dx*near)
            // Printed text inside a narrow margin can darken `inside` while `inner`
            // is still clear paper and `outside` remains on the darker backing.
            val insidePaper = max(inner, inside)
            if (inner-outer >= 4 && insidePaper-outside >= 4 &&
                stepContrast >= max((inner-outer)*.55f,(insidePaper-outside)*.38f)) {
                val out4 = brightness(x+dy*scale*4,y-dx*scale*4)
                // Check beyond a broad printed rule, while allowing a gentle desk lighting ramp.
                if (!strict || insidePaper-out4 >= 4 ||
                    (inner-outer in 4..24 && out4-outside in 0..8 && stepContrast >= (inner-outer)*.65f)) brighter++
            }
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
        if (paired >= 6) pairedBorders++
        if (max(darker,brighter) < 4) missing++
    }
    if (pairedBorders >= 3) return false
    return if (strict) light == 4 else missing == 0 && (light >= 3 || dark >= 3)
}

// Unit normal pointing from the candidate side towards the frame centre.
private data class LineCandidate(val nx: Double,val ny: Double,val c: Double,val score: Double) {
    fun intersection(other: LineCandidate, w: Int, h: Int): Corner? {
        val det = nx*other.ny - ny*other.nx
        if (abs(det) < .62) return null
        val x = (c*other.ny - ny*other.c)/det/(w-1)
        val y = (nx*other.c - c*other.nx)/det/(h-1)
        if (x !in .015.. .985 || y !in .015.. .985) return null
        return Corner(x.toFloat(),y.toFloat())
    }
}

private fun lineCandidates(gray: Mat): List<List<Corner>> {
    val sample = Mat()
    val edges = Mat()
    val lines = Mat()
    try {
        // Bound the preview work independently of sensor resolution. Reject very
        // busy fields of edges and flat frames before voting on straight lines.
        val scale = min(1.0,320.0/max(gray.cols(),gray.rows()))
        Imgproc.resize(gray,sample,Size(),scale,scale,Imgproc.INTER_AREA)
        val w = sample.cols()
        val h = sample.rows()
        val short = min(w,h)
        if (short < 80) return emptyList()
        Imgproc.Canny(sample,edges,5.0,13.0)
        if (Core.countNonZero(edges) !in short..(w*h/4)) return emptyList()
        Imgproc.HoughLinesP(edges,lines,1.0,PI/180,(short*.12).toInt(),short*.18,short*.04)
        if (lines.rows() < 4) return emptyList()
        val xy = IntArray(4*min(64,lines.rows()))
        lines.get(0,0,xy)
        val pixels = ByteArray(w*h)
        sample.get(0,0,pixels)
        fun value(x: Double,y: Double) = pixels[y.roundToInt().coerceIn(0,h-1)*w +
            x.roundToInt().coerceIn(0,w-1)].toInt() and 255
        val sides = List(4) { mutableListOf<LineCandidate>() }
        for (i in xy.indices step 4) {
            val x = xy[i].toDouble()
            val y = xy[i+1].toDouble()
            val dx = xy[i+2]-x
            val dy = xy[i+3]-y
            val length = hypot(dx,dy)
            if ((x+dx*.5)/w !in .02.. .98 || (y+dy*.5)/h !in .02.. .98) continue
            val sign = if (dx*(h*.5-y) > dy*(w*.5-x)) 1 else -1
            val nx = -dy*sign/length
            val ny = dx*sign/length
            val c = x*nx+y*ny
            val distance = nx*w*.5+ny*h*.5-c
            if (distance < short*.10) continue
            val side = if (abs(nx) > abs(ny)) {
                if (nx > 0) 3 else 1
            } else if (ny > 0) 0 else 2
            // Prefer long segments with a sustained brightness step, never
            // merely a high edge vote count from a table grid or printed text.
            var support = 0
            for (j in 1..7) {
                val sx = x + dx*j/8
                val sy = y + dy*j/8
                if (value(sx+nx*4,sy+ny*4) - value(sx-nx*4,sy-ny*4) >= 4) support++
            }
            if (support >= 4) sides[side].add(LineCandidate(nx,ny,c,support*length))
        }
        if (sides.any { it.isEmpty() }) return emptyList()
        val top = sides.map { group -> group.sortedByDescending { it.score }.take(2) }
        val candidates = mutableListOf<Pair<Double,List<Corner>>>()
        for (a in top[0]) for (b in top[1]) for (c in top[2]) for (d in top[3]) {
            val p = listOf(d.intersection(a,w,h) ?: continue,a.intersection(b,w,h) ?: continue,
                b.intersection(c,w,h) ?: continue,c.intersection(d,w,h) ?: continue)
            val corners = pageCorners(p,w.toFloat()/h) ?: continue
            val area = p.indices.sumOf { i ->
                val j = (i+1)%4
                (p[i].x*p[j].y-p[j].x*p[i].y).toDouble()
            }/2
            if (area in .18.. .94) candidates.add((a.score+b.score+c.score+d.score)*area to corners)
        }
        return candidates.sortedByDescending { it.first }.take(3).map { it.second }
    } finally {
        sample.release()
        edges.release()
        lines.release()
    }
}

// Fit each side independently. Intersecting the fitted lines recovers the actual
// corners of a curled or rounded page, even when the contour cuts across the tip.
private data class Edge(val x: Double, val y: Double, val dx: Double, val dy: Double)

private fun refineBoundary(p: List<Corner>, pixels: ByteArray, w: Int, h: Int): List<Corner>? {
    val radius = (min(w,h)*.037).roundToInt().coerceIn(5,32)
    val span = radius*2+15
    val profiles = Array(4) { IntArray(21 * span) }
    val offsets = DoubleArray(21)
    for (edge in 0..3) {
        val a = p[edge]
        val b = p[(edge+1)%4]
        val x = a.x.toDouble()*(w-1)
        val y = a.y.toDouble()*(h-1)
        val dx = b.x.toDouble()*(w-1)-x
        val dy = b.y.toDouble()*(h-1)-y
        val length = hypot(dx,dy)
        val nx = -dy/length
        val ny = dx/length
        val dest = profiles[edge]
        for (i in offsets.indices) {
            val t = (i+2)/24.0
            val cx = x + t*dx
            val cy = y + t*dy
            for (j in 0 until span) {
                val d = j-radius-7
                val col = (cx+d*nx).roundToInt().coerceIn(0,w-1)
                val row = (cy+d*ny).roundToInt().coerceIn(0,h-1)
                dest[i*span+j] = pixels[row*w+col].toInt() and 255
            }
        }
    }

    fun fit(edgeIdx: Int, polarity: Int): Edge? {
        val a = p[edgeIdx]
        val b = p[(edgeIdx+1)%4]
        val x = a.x.toDouble()*(w-1)
        val y = a.y.toDouble()*(h-1)
        val dx = b.x.toDouble()*(w-1)-x
        val dy = b.y.toDouble()*(h-1)-y
        val length = hypot(dx,dy)
        val nx = -dy/length
        val ny = dx/length
        val src = profiles[edgeIdx]
        // Look perpendicular to the side with consistent polarity so printed text
        // inside a pale margin or a narrow desk groove cannot outvote the paper edge.
        for (i in offsets.indices) {
            val baseIdx = i*span
            fun strength(j: Int) = polarity * ((src[baseIdx+j+2]+src[baseIdx+j+3]) - (src[baseIdx+j-2]+src[baseIdx+j-3])) * .5
            var best = 0.0
            var offset = Double.NaN
            for (j in 7 until span-7) {
                val value = strength(j)
                val before = strength(j-1)
                val after = strength(j+1)
                if (value < 3.2 || value < before || value < after) continue
                val far = polarity * ((src[baseIdx+j+5]+src[baseIdx+j+6]+src[baseIdx+j+7]) -
                    (src[baseIdx+j-5]+src[baseIdx+j-6]+src[baseIdx+j-7])) / 3.0
                if (far < 3.2 || value < .34*far || value > 1.8*far+3.5) continue
                val d = j-radius-7
                val score = min(value,48.0)/(1.0+abs(d)*.12)
                if (score <= best) continue
                val bClamped = max(0.0, before)
                val aClamped = max(0.0, after)
                val peak = 2*value-bClamped-aClamped
                offset = d + if (peak <= 0.0) 0.0 else (aClamped-bClamped)*.5/peak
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

    for (polarity in intArrayOf(1, -1)) {
        val edges = ArrayList<Edge>(4)
        for (i in 0..3) {
            val e = fit(i, polarity) ?: break
            edges.add(e)
        }
        if (edges.size != 4) continue
        val intersections = ArrayList<Corner>(4)
        for (it in 0..3) {
            val a = edges[it]
            val b = edges[(it+3)%4]
            val cross = a.dx*b.dy-a.dy*b.dx
            if (abs(cross) < 1) break
            val t = ((b.x-a.x)*b.dy-(b.y-a.y)*b.dx)/cross
            val x = (a.x+t*a.dx)/(w-1)
            val y = (a.y+t*a.dy)/(h-1)
            if (x !in -.01..1.01 || y !in -.01..1.01) break
            intersections.add(Corner(x.toFloat().coerceIn(0f,1f),y.toFloat().coerceIn(0f,1f)))
        }
        if (intersections.size == 4 && validCrop(intersections)) return intersections
    }
    return null
}
