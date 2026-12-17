package org.scanai

import kotlin.math.*

/** Shape of the rectified page, independent of PDF print size and resolution. */
enum class PaperShape(val label: String, val portrait: Double? = null) {
    AUTO("Auto shape"), A4("A4", 210.0/297), LETTER("Letter", 8.5/11),
    LEGAL("Legal", 8.5/14), EDGES("Edge lengths")
}

private fun layer(input: DoubleArray, weights: DoubleArray, activate: Boolean = true): DoubleArray {
    var j = 0
    return DoubleArray(weights.size/(input.size+1)) {
        var value = 0.0
        for (x in input) value += x*weights[j++]
        value += weights[j++]
        if (activate) tanh(value) else value
    }
}

// Fold signs and sort the projected directions so rotating a scan through
// 90 degrees changes the output orientation but not the inferred focal length.
internal fun cameraFocal(inputs: DoubleArray): Double {
    val first = layer(inputs, CameraWeights.layer0)
    val second = layer(first, CameraWeights.layer1)
    return exp(layer(second, CameraWeights.layer2, false)[0]).coerceIn(.50,1.45)
}

internal fun equivalentFocal(mm35: Int, width: Int, height: Int): Double? {
    if (mm35 !in 14..60 || min(width,height) <= 0) return null
    // Use the 35mm diagonal rather than assuming a landscape 3:2 sensor.
    return mm35/hypot(36.0,24.0) * hypot(width.toDouble(),height.toDouble())/max(width,height)
}

private data class XY(val x: Double, val y: Double) {
    operator fun minus(other: XY) = XY(x-other.x,y-other.y)
    operator fun times(k: Double) = XY(x*k,y*k)
    fun cross(other: XY) = x*other.y - y*other.x
    fun length() = hypot(x,y)
}

/**
 * Recover the metric shape of a planar rectangular sheet from four corners.
 * Assume square pixels and a centered principal point. Coordinates use the
 * long image dimension as their unit. Return null for incompatible geometry.
 */
internal fun metricAspect(corners: List<Corner>, width: Int, height: Int, focalHint: Double? = null): Double? {
    if (!validCrop(corners) || min(width,height)<2) return null
    val scale = max(width,height).toDouble()
    val p = corners.map { XY((it.x-.5)*(width-1)/scale,(it.y-.5)*(height-1)/scale) }
    val (a,b,c,d) = p
    // Solve the last row [g, h, 1] of the unit-square to image homography.
    val x = b-c
    val y = d-c
    val z = (a-b)-y
    val det = x.cross(y)
    if (abs(det) < 1e-7) return null
    val g = z.cross(y)/det
    val h = x.cross(z)/det
    if (minOf(1+g,1+h,1+g+h) < .15) return null
    val u = b*(1+g)-a
    val v = d*(1+h)-a
    val nu = u.length()
    val nv = v.length()
    if (min(nu,nv) < 1e-6) return null
    val ax = abs(g)/nu
    val ay = abs(h)/nv
    if (max(ax,ay) > 3.5) return null
    val product = ax*ay
    val cosine = (u.x*v.x+u.y*v.y)/(nu*nv)
    // Exact orthogonality gives f² = -(u·v)/(g*h), but this is ill-conditioned
    // when one pair of edges is nearly parallel. Supply bounded evidence to
    // the trained estimator, never divide by a vanishing perspective term.
    val signed = if (g*h < 0.0) cosine else -cosine
    val raw = (signed/max(1e-7,product)).coerceIn(.16,2.56)
    val side = p.indices.minOf { (p[it]-p[(it+1)%4]).length() }
    val prediction = cameraFocal(doubleArrayOf(min(3.0,max(ax,ay)),min(2.0,min(ax,ay)),
        min(2.0,product),signed,.5*ln(raw),side))
    // When both pairs of edges converge appreciably, direct projective orthogonality
    // avoids prior shrinkage toward midrange lenses while staying rotation-invariant.
    val minor = min(ax,ay)
    val ortho = if (signed > 0.0 && product > 1e-7) sqrt(signed/product) else 0.0
    val orthoWeight = if (ortho in .52..1.38) {
        min(1.0, (ortho-.50)*(1.40-ortho)*16.0).coerceAtLeast(0.0) * (minor*minor)/(minor*minor+.045*.045)
    } else 0.0
    val baseFocal = prediction + (ortho-prediction)*orthoWeight
    // Metadata can disambiguate a tilt around a single axis. On cropped or
    // edited images prefer the observed geometry when the two disagree.
    val hint = focalHint?.takeIf { it in .45..1.7 && abs(cosine + g*h*it*it/(nu*nv)) < .04 }
    val focal = if (hint == null) baseFocal else baseFocal + (hint-baseFocal)*(.9/(1+20*product))
    val sx = hypot(1.0,ax*focal)
    val sy = hypot(1.0,ay*focal)
    val residual = abs(cosine + g*h*focal*focal/(nu*nv))/(sx*sy)
    if (residual > .12) return null
    return (nu*sx/(nv*sy)).takeIf { it in .075..(1/.075) }
}

internal fun pageAspect(corners: List<Corner>, width: Int, height: Int, edgeAspect: Double,
                        shape: PaperShape, focalHint: Double?): Double {
    if (shape == PaperShape.EDGES || corners == frame) return edgeAspect
    val predicted = metricAspect(corners,width,height,focalHint)
        ?.takeIf { it/edgeAspect in .45..(1/.45) } ?: edgeAspect
    return shape.portrait?.let { if (predicted > 1) 1/it else it } ?: predicted
}
