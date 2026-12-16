package org.scanai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.*

enum class Filter(val label: String) {
    SMART("Smart"), ORIGINAL("Original"), COLOR("Enhance"), GRAY("Gray"), INK("B&W")
}

fun decode(file: File, maxSide: Int = 2400): Bitmap {
    require(maxSide > 0)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    require(options.outWidth > 0 && options.outHeight > 0) { "Unsupported image" }
    options.inJustDecodeBounds = false
    // Keep wide-gamut photos in OpenCV's supported 4-byte format instead of RGBA_F16.
    options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    val ratio = pageScale(options.outWidth.toDouble(),options.outHeight.toDouble(),maxSide)
    // Prefer a modest oversample to losing half the print detail on a 12 MP
    // camera. Use decoder scaling before EXIF rotation to bound the bitmap.
    var sample = 1
    while (ratio * sample < 0.70) sample *= 2
    options.inSampleSize = sample
    if (ratio * sample < 1.0) {
        options.inScaled = true
        options.inDensity = 10000
        options.inTargetDensity = (ratio * sample * options.inDensity).roundToInt()
    }
    val raw = requireNotNull(BitmapFactory.decodeFile(file.path, options))
    raw.density = Bitmap.DENSITY_NONE
    val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) }.getOrDefault(1)
    val transform = Matrix().apply {
        val scale = pageScale(raw.width.toDouble(),raw.height.toDouble(),maxSide).toFloat()
        postScale(scale,scale)
        when (orientation) {
            3,4 -> postRotate(180f)
            5,6 -> postRotate(90f)
            7,8 -> postRotate(270f)
        }
        if (orientation in listOf(2,4,5,7)) postScale(-1f,1f)
    }
    if (transform.isIdentity) return raw
    return Bitmap.createBitmap(raw,0,0,raw.width,raw.height,transform,true).also {
        if (it !== raw) raw.recycle()
    }
}

internal fun cameraHint(file: File, image: Bitmap): Double? = runCatching {
    val mm = ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,0)
    equivalentFocal(mm,image.width,image.height)
}.getOrNull()

fun rotate(image: Bitmap): Bitmap = Bitmap.createBitmap(image,0,0,image.width,image.height,
    Matrix().apply { postRotate(90f) }, true)

private inline fun <T> withMats(block: (MutableList<Mat>)->T): T {
    val mats = mutableListOf<Mat>()
    try { return block(mats) } finally { mats.forEach { it.release() } }
}

fun detect(bitmap: Bitmap): List<Corner>? = withMats { mats ->
    val rgba = Mat().also { mats.add(it) }
    val gray = Mat().also { mats.add(it) }
    val size = max(bitmap.height,bitmap.width)
    var scale = 1f
    fun proposal(limit: Int): List<Corner>? {
        scale = min(1f,limit.toFloat()/size)
        val small = Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).roundToInt().coerceAtLeast(1),
            (bitmap.height*scale).roundToInt().coerceAtLeast(1),true)
        try { Utils.bitmapToMat(small,rgba) } finally { if (small !== bitmap) small.recycle() }
        Imgproc.cvtColor(rgba,gray,Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
        return pageOutline(gray)
    }
    // Retry weak boundaries at a finer scale only on a still photo, never in
    // the live analyzer. A candidate still needs support from all four sides.
    val coarse = proposal(720) ?: (if (size > 720) proposal(1080) else null) ?: return@withMats null
    if (scale < 1f) {
        Utils.bitmapToMat(bitmap,rgba)
        Imgproc.cvtColor(rgba,gray,Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
    }
    val refined = preciseOutline(gray, coarse)
    val points = refined ?: coarse
    val trim = if (refined != null) 1.1f else 1.1f/scale
    val inset = points.indices.map { i ->
        val p = points[i]
        fun step(q: Corner): Corner {
            val dx = q.x-p.x
            val dy = q.y-p.y
            val k = trim / hypot(dx*(gray.cols()-1),dy*(gray.rows()-1))
            return Corner(dx*k,dy*k)
        }
        val a = step(points[(i+1)%4])
        val b = step(points[(i+3)%4])
        Corner(p.x+a.x+b.x,p.y+a.y+b.y)
    }
    inset.takeIf(::validCrop) ?: points
}

fun process(image: Bitmap, corners: List<Corner>, filter: Filter): Bitmap =
    process(image,corners,filter,PaperShape.AUTO,null)

internal fun process(image: Bitmap, corners: List<Corner>, filter: Filter,
                     shape: PaperShape, focalHint: Double?, smoothWrinkles: Boolean = true): Bitmap = withMats { mats ->
    require(validCrop(corners))
    // Preserve independent ownership of the preview without a full-size JNI round trip.
    if (filter == Filter.ORIGINAL && corners == frame)
        return@withMats requireNotNull(image.copy(Bitmap.Config.ARGB_8888, false))
    fun mat() = Mat().also { mats.add(it) }
    val src = mat()
    Utils.bitmapToMat(image,src)
    val warped = if (corners == frame) src else {
        val p = corners.map { Point(it.x.toDouble()*(image.width-1),it.y.toDouble()*(image.height-1)) }
        fun dist(i: Int,j: Int) = hypot(p[i].x-p[j].x,p[i].y-p[j].y)
        // Retain the pixel budget of the near edges. Rectify directly from
        // the original pixels to the recovered proportions in a single warp.
        val top = 1+dist(0,1)
        val bottom = 1+dist(2,3)
        val left = 1+dist(0,3)
        val right = 1+dist(1,2)
        val edgeAspect = sqrt(top*bottom/(left*right))
        val aspect = pageAspect(corners,image.width,image.height,edgeAspect,shape,focalHint)
        val area = max(top,bottom)*max(left,right)
        val width = sqrt(area*aspect)
        val height = sqrt(area/aspect)
        val scale = pageScale(width,height,maxOf(2400,image.width,image.height))
        val w = (width*scale).roundToInt().coerceAtLeast(2)
        val h = (height*scale).roundToInt().coerceAtLeast(2)
        val from = MatOfPoint2f(*p.toTypedArray()).also { mats.add(it) }
        val to = MatOfPoint2f(*frame.map { Point(it.x.toDouble()*(w-1),it.y.toDouble()*(h-1)) }.toTypedArray()).also { mats.add(it) }
        val transform = Imgproc.getPerspectiveTransform(from,to).also { mats.add(it) }
        mat().also {
            Imgproc.warpPerspective(src,it,transform,Size(w.toDouble(),h.toDouble()),
                Imgproc.INTER_CUBIC,Core.BORDER_REPLICATE)
            src.release()
        }
    }
    val dst = enhance(warped,filter,mat(),smoothWrinkles)
    // Photos without a reliable paper reference retain the original RGBA data.
    val corrected = if (filter == Filter.SMART && dst.channels() != 4) {
        // The curved baseline includes any global tilt. Resample only once.
        val flat = if (smoothWrinkles) flattenText(dst) else null
        flat ?: straighten(dst,guardLayout=smoothWrinkles)
    } else null
    val output = corrected?.also { mats.add(it); dst.release() } ?: dst
    Bitmap.createBitmap(output.cols(),output.rows(),Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(output,it) }
}
