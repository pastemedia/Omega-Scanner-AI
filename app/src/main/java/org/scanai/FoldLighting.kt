package org.scanai

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

/**
 * A narrow crease can disappear from the coarse white-point map, leaving a
 * dark stripe that the faint-print filter then strengthens. Look for a smooth
 * slope across several adjacent pixels of unprinted paper. A printed border
 * usually changes brightness in one step, a fill has a flat interior.
 */
private fun ramp(samples: ByteArray, i: Int, stride: Int): Boolean {
    val a = samples[i-4*stride].toInt() and 255
    val b = samples[i-2*stride].toInt() and 255
    val c = samples[i].toInt() and 255
    val d = samples[i+2*stride].toInt() and 255
    val e = samples[i+4*stride].toInt() and 255
    val span = abs(e-a)
    if (span !in 14..119 || minOf(a,e) < 60) return false
    if (maxOf(abs(a-b),abs(b-c),abs(c-d),abs(d-e)) > span/2+1) return false
    val tolerance = 3 + span/6
    return abs(b-a-(e-a)/4) <= tolerance && abs(d-e-(a-e)/4) <= tolerance &&
        abs(c-(a+e)/2) <= tolerance && minOf(b,c,d) >= minOf(a,e)-2
}

private fun chroma(rgb: ByteArray?, i: Int): Int {
    if (rgb == null) return 0
    val r = rgb[3*i].toInt() and 255
    val g = rgb[3*i+1].toInt() and 255
    val b = rgb[3*i+2].toInt() and 255
    return maxOf(r,g,b)-minOf(r,g,b)
}

// A fold can connect shaded rows of a form to the page border. A printed
// band has a nearly simultaneous step down and back up across most of the
// row. Factor out that drop before estimating the shadow inside the band.
private fun protectRows(w: Int, h: Int, surface: ByteArray, light: ByteArray, boost: Mat) {
    val counts = IntArray(256)
    val median = IntArray(h) { y ->
        counts.fill(0)
        for (i in y*w until (y+1)*w step 3) counts[surface[i].toInt() and 255]++
        var n = w/6
        var value = 0
        while (n >= counts[value]) {
            n -= counts[value]
            value++
        }
        value
    }
    var top = -1
    for (y in 8 until h-8) {
        val jump = median[y+1]-median[y-1]
        if (jump <= -14 && (top < 0 || y-top > 2)) top = y
        if (jump < 14 || top < 0) continue
        val start = top
        top = -1
        if (y-start !in 8..h/8) continue
        val outside = (median[start-3]+median[y+3])/2
        val inside = (median[start+3]+median[y-3])/2
        if (inside < outside*.55 || outside-inside < 14 ||
            abs(median[start-3]-median[y+3])>12 || abs(median[start+3]-median[y-3])>12) continue
        // Use the paired steps to delimit the printed part of the sheet.
        // Outside the left and right edges a fold is on plain paper.
        fun step(x: Int): Int {
            fun tone(row: Int) = surface[row*w+x].toInt() and 255
            return tone(start-3)+tone(y+3)-tone(start+3)-tone(y-3)
        }
        val left = (0 until w).firstOrNull { step(it) >= outside-inside } ?: continue
        val right = (w-1 downTo left).first { step(it) >= outside-inside }
        if (right-left < w/2) continue
        val band = boost.rowRange((start-2)*boost.rows()/h,(y+3)*boost.rows()/h+1)
        try { band.setTo(Scalar.all(0.0)) } finally { band.release() }
        for (r in start-2..y+2) for (x in left..right) {
            val i = r*w+x
            val above = light[(start-8)*w+x].toInt() and 255
            val below = light[(y+8)*w+x].toInt() and 255
            val background = above+(below-above)*(r-start+8)/(y-start+16)
            val value = surface[i].toInt() and 255
            light[i] = maxOf(light[i].toInt() and 255,background).toByte()
            if (r in start..y) {
                val adjusted = minOf(255,value*outside/inside)
                surface[i] = adjusted.toByte()
                light[i] = maxOf(light[i].toInt() and 255,minOf(adjusted,outside)).toByte()
            }
        }
    }
}

/**
 * Refine illumination only, so a crease crossing a printed character cannot
 * replace it with blank pixels. All temporary buffers are thumbnail sized.
 */
internal fun refineFoldLighting(page: Mat, paper: Mat, tint: DoubleArray, boost: Mat) {
    val scale = minOf(1.0, 1024.0/maxOf(page.cols(),page.rows()))
    if (minOf(page.cols(),page.rows())*scale < 96) return
    val thumb = Mat()
    val gray = Mat()
    val field = Mat()
    val evidence = Mat()
    val fine = Mat()
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(5.0,5.0))
    try {
        Imgproc.resize(page,thumb,Size(),scale,scale,Imgproc.INTER_AREA)
        val color = thumb.channels() == 3
        if (color) {
            Core.divide(thumb,Scalar(tint),thumb)
            Imgproc.cvtColor(thumb,gray,Imgproc.COLOR_RGB2GRAY)
        } else thumb.copyTo(gray)
        val w = gray.cols()
        val h = gray.rows()
        val n = w*h
        val pixels = ByteArray(n)
        val light = ByteArray(n)
        val mask = ByteArray(n)
        val rgb = if (color) ByteArray(3*n).also { thumb.get(0,0,it) } else null
        gray.get(0,0,pixels)
        Imgproc.resize(paper,field,gray.size())
        field.get(0,0,light)
        var slopes = 0
        for (y in 4 until h-4) for (x in 4 until w-4) {
            val i = y*w+x
            val white = light[i].toInt() and 255
            val value = pixels[i].toInt() and 255
            if (value < white*.48 || white-value < 4) continue
            if (!ramp(pixels,i,1) && !ramp(pixels,i,w)) continue
            if (chroma(rgb,i)>14) continue
            mask[i] = -1
            slopes++
        }
        if (slopes < 32) return
        // Require spatial agreement. Allow the two slopes to cover the
        // trough between them and small interruptions where text crosses it.
        evidence.create(h,w,CvType.CV_8U)
        evidence.put(0,0,mask)
        Imgproc.blur(evidence,evidence,Size(11.0,11.0))
        Imgproc.threshold(evidence,evidence,43.0,255.0,Imgproc.THRESH_BINARY)
        if (Core.countNonZero(evidence) < 64) return
        Imgproc.dilate(evidence,evidence,kernel,Point(-1.0,-1.0),3)
        Imgproc.GaussianBlur(evidence,evidence,Size(9.0,9.0),2.0)
        evidence.get(0,0,mask)

        // Closing bridges small ink strokes. Never use a dark or strongly
        // colored patch as the new white point. Limit gain in deep shadows.
        Imgproc.morphologyEx(gray,fine,Imgproc.MORPH_CLOSE,kernel)
        Imgproc.GaussianBlur(fine,fine,Size(3.0,3.0),.75)
        val envelope = ByteArray(n)
        fine.get(0,0,envelope)
        protectRows(w,h,envelope,light,boost)
        for (i in mask.indices) {
            val confidence = mask[i].toInt() and 255
            if (confidence == 0) continue
            val white = light[i].toInt() and 255
            val level = envelope[i].toInt() and 255
            if (level >= white || chroma(rgb,i)>18) continue
            val target = maxOf(white*47/100,level-3,72)
            light[i] = (white-(white-target)*confidence/255).toByte()
        }
        paper.create(h,w,CvType.CV_8U)
        paper.put(0,0,light)
    } finally {
        kernel.release()
        fine.release()
        evidence.release()
        field.release()
        gray.release()
        thumb.release()
    }
}
