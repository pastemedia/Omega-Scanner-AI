package org.scanai

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.*

private const val PROFILE_COUNT = 64

private data class PaperLine(val x: Double, val y: Double, val dx: Double, val dy: Double)

// Sample across each side away from rounded corners. Three parallel traces
// at each position reduce sensor noise without blurring across the boundary.
private fun fraction(i: Int) = (i + 4.5) / (PROFILE_COUNT + 8.0)

private fun locateStep(p: DoubleArray, base: Int, span: Int, radius: Int, polarity: Int): Double {
    val center = base + span / 2
    fun gradient(j: Int) = polarity * (p[j+1] + p[j+2] - p[j-1] - p[j-2]) * .5
    var best = 0.0
    var offset = Double.NaN
    for (j in center-radius..center+radius) {
        val strength = gradient(j)
        if (strength < 3.0) continue
        val before = gradient(j-1)
        val after = gradient(j+1)
        if (strength < before || strength < after) continue
        // A printed rule returns to the same paper color. A soft shadow's
        // gradient grows with the size of the sampling window.
        val far = polarity * (p[j+7] + p[j+6] + p[j+5] - p[j-5] - p[j-6] - p[j-7]) / 3
        if (far < 3.5 || strength < .30*far || strength > 1.75*far+3) continue
        val peak = 2*strength - max(0.0, before) - max(0.0, after)
        val d = j-center + if (peak > 0) .5*(max(0.0, after)-max(0.0, before))/peak else 0.0
        val score = min(strength, 36.0) / (1 + 5*d*d/(radius*radius))
        if (score > best) {
            best = score
            offset = d
        }
    }
    return offset
}

// A long gap or a shadow can spoil many neighboring profiles. Seed the
// estimate with the median slope of widely separated pairs, then refit
// only points close to the resulting line.
private fun fitSide(offset: DoubleArray, radius: Int, line: PaperLine, work: DoubleArray, weak: Boolean = false): PaperLine? {
    var n = 0
    for (i in offset.indices) {
        if (!offset[i].isFinite()) continue
        for (j in i+PROFILE_COUNT/4 until PROFILE_COUNT) {
            if (!offset[j].isFinite()) continue
            work[n++] = (offset[j]-offset[i]) / (fraction(j)-fraction(i))
        }
    }
    if (n == 0) return null
    work.sort(0,n)
    var slope = work[n/2]
    n = 0
    for (i in offset.indices) if (offset[i].isFinite()) work[n++] = offset[i]-fraction(i)*slope
    work.sort(0,n)
    var start = work[n/2]
    repeat(2) { pass ->
        val tolerance = (if (pass == 0) 1.9 else 1.2) * (if (weak) 2 else 1)
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        var nearStart = 0
        var nearEnd = 0
        n = 0
        for (i in offset.indices) {
            val t = fraction(i)
            val v = offset[i]
            if (!v.isFinite() || abs(v-start-t*slope) > tolerance) continue
            if (i < PROFILE_COUNT/4) nearStart++
            if (i >= 3*PROFILE_COUNT/4) nearEnd++
            sx += t
            sy += v
            sxx += t*t
            sxy += t*v
            n++
        }
        // Avoid extrapolating a corner from evidence on just one end.
        if (n < (if (weak) 24 else PROFILE_COUNT/2) || nearStart < 3 || nearEnd < 3) return null
        slope = (n*sxy-sx*sy)/(n*sxx-sx*sx)
        start = (sy-slope*sx)/n
    }
    if (max(abs(start),abs(start+slope)) > radius) return null
    val length = hypot(line.dx,line.dy)
    val nx = -line.dy/length
    val ny = line.dx/length
    return PaperLine(line.x+nx*start,line.y+ny*start,line.dx+nx*slope,line.dy+ny*slope)
}

/** Refine an automatic proposal on the original 8-bit grayscale photo, before any inset. */
internal fun preciseOutline(original: Mat, points: List<Corner>): List<Corner>? {
    val w = original.cols()-1
    val h = original.rows()-1
    if (min(w,h)<64 || original.type()!=CvType.CV_8UC1 || !validCrop(points)) return null
    val radius = (max(w,h)/100.0).roundToInt().coerceIn(5,30)
    val width = 2*(radius+7)+1
    val pixels = ByteArray(width*PROFILE_COUNT*3)
    val coordinates = FloatArray(2*pixels.size)
    val profiles = Array(4) { DoubleArray(PROFILE_COUNT * width) }
    val offsets = DoubleArray(PROFILE_COUNT)
    val work = DoubleArray(PROFILE_COUNT * PROFILE_COUNT / 2)
    val map = Mat(PROFILE_COUNT*3,width,CvType.CV_32FC2)
    val unused = Mat()
    val strip = Mat()
    try {
        val baseLines = List(4) { edge ->
            val a = points[edge]
            val b = points[(edge+1)%4]
            val x = a.x.toDouble()*w
            val y = a.y.toDouble()*h
            val dx = b.x.toDouble()*w-x
            val dy = b.y.toDouble()*h-y
            val length = hypot(dx,dy)
            val ux = dx/length
            val uy = dy/length
            var k = 0
            for (i in offsets.indices) {
                val t = fraction(i)
                for (j in -1..1) {
                    val cx = x+dx*t+j*ux
                    val cy = y+dy*t+j*uy
                    for (col in 0 until width) {
                        val d = col-width/2
                        coordinates[k++] = (cx-d*uy).toFloat()
                        coordinates[k++] = (cy+d*ux).toFloat()
                    }
                }
            }
            map.put(0,0,coordinates)
            Imgproc.remap(original,strip,map,unused,Imgproc.INTER_LINEAR,Core.BORDER_REPLICATE)
            strip.get(0,0,pixels)
            val dest = profiles[edge]
            for (i in offsets.indices) {
                for (col in 0 until width) {
                    val at = 3*i*width+col
                    dest[i*width+col] = ((pixels[at].toInt() and 255) + (pixels[at+width].toInt() and 255) +
                        (pixels[at+2*width].toInt() and 255))/3.0
                }
            }
            PaperLine(x,y,dx,dy)
        }
        for (polarity in intArrayOf(1, -1)) {
            val sides = ArrayList<PaperLine>(4)
            for (edge in 0..3) {
                val src = profiles[edge]
                for (i in offsets.indices) {
                    offsets[i] = locateStep(src, i*width, width, radius, polarity)
                }
                // JPEG quantization can spread a weak edge over multiple pixels.
                // Still require a consensus spanning both ends of the side.
                val fitted = fitSide(offsets,radius,baseLines[edge],work)
                    ?: fitSide(offsets,radius,baseLines[edge],work,weak=true) ?: break
                sides.add(fitted)
            }
            if (sides.size != 4) continue
            val corners = ArrayList<Corner>(4)
            for (i in 0..3) {
                val a = sides[i]
                val b = sides[(i+3)%4]
                val cross = a.dx*b.dy-a.dy*b.dx
                if (abs(cross) < 1) break
                val t = ((b.x-a.x)*b.dy-(b.y-a.y)*b.dx)/cross
                val x = a.x+t*a.dx
                val y = a.y+t*a.dy
                if (x !in 0.0..w.toDouble() || y !in 0.0..h.toDouble() ||
                    hypot(x-points[i].x*w,y-points[i].y*h) > 1.5*radius) break
                corners.add(Corner((x/w).toFloat(),(y/h).toFloat()))
            }
            if (corners.size == 4 && validCrop(corners)) return corners
        }
        return null
    } finally {
        map.release()
        strip.release()
        unused.release()
    }
}
