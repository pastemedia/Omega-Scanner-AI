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
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    val side = max(options.outHeight, options.outWidth)
    require(side > 0) { "Unsupported image" }
    options.inJustDecodeBounds = false
    // Keep wide-gamut photos in OpenCV's supported 4-byte format instead of RGBA_F16.
    options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    while (side/options.inSampleSize.coerceAtLeast(1) > maxSide*1.35)
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1)*2
    val raw = requireNotNull(BitmapFactory.decodeFile(file.path, options))
    val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) }.getOrDefault(1)
    val transform = Matrix().apply {
        val scale = min(1f,maxSide.toFloat()/max(raw.width,raw.height))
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

fun rotate(image: Bitmap): Bitmap = Bitmap.createBitmap(image,0,0,image.width,image.height,
    Matrix().apply { postRotate(90f) }, true)

private inline fun <T> withMats(block: (MutableList<Mat>)->T): T {
    val mats = mutableListOf<Mat>()
    try { return block(mats) } finally { mats.forEach { it.release() } }
}

fun detect(bitmap: Bitmap): List<Corner>? = withMats { mats ->
    val scale = min(1f,720f/max(bitmap.height,bitmap.width))
    val small = Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).roundToInt().coerceAtLeast(1),
        (bitmap.height*scale).roundToInt().coerceAtLeast(1),true)
    val rgba = Mat().also { mats.add(it) }
    try { Utils.bitmapToMat(small,rgba) } finally { if (small !== bitmap) small.recycle() }
    val gray = Mat().also { mats.add(it) }
    Imgproc.cvtColor(rgba,gray,Imgproc.COLOR_RGBA2GRAY)
    rgba.release()
    pageOutline(gray)
}

fun process(image: Bitmap, corners: List<Corner>, filter: Filter): Bitmap = withMats { mats ->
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
        val w = (1+max(dist(0,1),dist(2,3))).coerceIn(2.0,2600.0).roundToInt()
        val h = (1+max(dist(0,3),dist(1,2))).coerceIn(2.0,2600.0).roundToInt()
        val from = MatOfPoint2f(*p.toTypedArray()).also { mats.add(it) }
        val to = MatOfPoint2f(*frame.map { Point(it.x.toDouble()*(w-1),it.y.toDouble()*(h-1)) }.toTypedArray()).also { mats.add(it) }
        val transform = Imgproc.getPerspectiveTransform(from,to).also { mats.add(it) }
        mat().also {
            Imgproc.warpPerspective(src,it,transform,Size(w.toDouble(),h.toDouble()))
            src.release()
        }
    }
    val dst = enhance(warped,filter,mat())
    val corrected = if (filter == Filter.SMART && dst.channels() != 4) straighten(dst) else null
    val output = corrected?.also { mats.add(it); dst.release() } ?: dst
    Bitmap.createBitmap(output.cols(),output.rows(),Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(output,it) }
}
