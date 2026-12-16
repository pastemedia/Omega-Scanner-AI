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
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT,Size(5.0,5.0))
    val area = width.toDouble()*height
    val pixels by lazy(LazyThreadSafetyMode.NONE) { ByteArray(width*height).also { gray.get(0,0,it) } }

    fun findPaper(): List<Corner>? {
        Imgproc.morphologyEx(mask,mask,Imgproc.MORPH_CLOSE,kernel)
        val contours = mutableListOf<MatOfPoint>()
        var best = area*.13
        var crop: List<Corner>? = null
        try {
            Imgproc.findContours(mask,contours,hierarchy,Imgproc.RETR_EXTERNAL,Imgproc.CHAIN_APPROX_SIMPLE)
            for (contour in contours) {
                val size = Imgproc.contourArea(contour)
                if (size < best || size > area*.985) continue
                contour.convertTo(curve,CvType.CV_32F)
                val perimeter = Imgproc.arcLength(curve,true)
                Imgproc.approxPolyDP(curve,approx,.022*perimeter,true)
                if (approx.total() != 4L || abs(Imgproc.contourArea(approx)-size) > size*.09) continue
                val points = approx.toList().map { Corner(it.x.toFloat()/(width-1),it.y.toFloat()/(height-1)) }
                val corners = pageCorners(points,width.toFloat()/height) ?: continue
                if (!supportedByPaper(corners,pixels,width,height)) continue
                crop = corners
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
        Imgproc.Canny(gray,mask,12.0,34.0)
        return findPaper()
    } finally {
        gray.release()
        mask.release()
        hierarchy.release()
        curve.release()
        approx.release()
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
            if (inner-outer >= 6) brighter++
            if (outer-inner >= 6) {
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
    }
    return light >= 3 || dark >= 3
}
