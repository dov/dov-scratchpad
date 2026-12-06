package com.dovgro.dovscratchpad.data

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Output size choices for a photo. [maxSide] is the longer side in pixels; null keeps the cropped size. */
enum class Resolution(val label: String, val maxSide: Int?, val jpegQuality: Int) {
    FULL("Full", null, 92),
    MEDIUM("Medium", 1600, 85),
    LOW("Low", 800, 80),
}

/** A rectangle with all four sides as fractions (0..1) of an image. */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isWhole get() = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f

    /** The same rectangle after the picture it lies on is turned a quarter turn clockwise. */
    fun rotatedCw() = NormRect(1f - bottom, left, 1f - top, right)

    companion object { val WHOLE = NormRect(0f, 0f, 1f, 1f) }
}

/**
 * The EXIF orientation value that shows the same picture as [orientation] turned by a further [quarterTurns]
 * clockwise. An orientation is a rotation followed by an optional mirror; turning a mirrored picture clockwise
 * means turning its raw pixels the other way.
 */
fun rotateOrientation(orientation: Int, quarterTurns: Int): Int {
    val (rot, mirror) = when (orientation) {
        2 -> 0 to true; 3 -> 2 to false; 4 -> 2 to true; 5 -> 1 to true
        6 -> 1 to false; 7 -> 3 to true; 8 -> 3 to false; else -> 0 to false
    }
    val r = Math.floorMod(if (mirror) rot - quarterTurns else rot + quarterTurns, 4)
    return if (mirror) when (r) { 0 -> 2; 1 -> 5; 2 -> 4; else -> 7 } else when (r) { 0 -> 1; 1 -> 6; 2 -> 3; else -> 8 }
}

data class PxRect(val x: Int, val y: Int, val w: Int, val h: Int)

/** True for the EXIF orientations that swap width and height (5..8). */
fun swapsAxes(orientation: Int) = orientation in 5..8

/**
 * Maps a crop drawn on the *displayed* image (the file with its EXIF orientation applied, which is what
 * the user sees) to the matching rectangle of *raw* pixels in the file. Phone photos are usually stored
 * landscape with a rotate tag, so this is what keeps a portrait crop on the right part of the picture.
 *
 * [orientation] is the EXIF value (1 = normal ... 8); anything else is treated as 1.
 */
fun rawRect(crop: NormRect, rawW: Int, rawH: Int, orientation: Int): PxRect {
    // Display (u, v) -> raw (x, y), all in 0..1.
    fun inv(u: Float, v: Float): Pair<Float, Float> = when (orientation) {
        2 -> (1 - u) to v
        3 -> (1 - u) to (1 - v)
        4 -> u to (1 - v)
        5 -> v to u
        6 -> v to (1 - u)
        7 -> (1 - v) to (1 - u)
        8 -> (1 - v) to u
        else -> u to v
    }
    val (x1, y1) = inv(crop.left, crop.top)
    val (x2, y2) = inv(crop.right, crop.bottom)
    val x0 = (min(x1, x2) * rawW).roundToInt().coerceIn(0, rawW - 1)
    val y0 = (min(y1, y2) * rawH).roundToInt().coerceIn(0, rawH - 1)
    val xe = (max(x1, x2) * rawW).roundToInt().coerceIn(x0 + 1, rawW)
    val ye = (max(y1, y2) * rawH).roundToInt().coerceIn(y0 + 1, rawH)
    return PxRect(x0, y0, xe - x0, ye - y0)
}

/** The size a [w]x[h] picture gets for [res]; never enlarges, and "Full" is capped at [maxPixels] to bound memory. */
fun outputSize(w: Int, h: Int, res: Resolution, maxPixels: Long = 16_000_000L): Pair<Int, Int> {
    var scale = 1.0
    res.maxSide?.let { scale = min(scale, it.toDouble() / max(w, h)) }
    if (w.toLong() * h * scale * scale > maxPixels) scale = kotlin.math.sqrt(maxPixels.toDouble() / (w.toLong() * h))
    if (scale >= 1.0) return w to h
    return max(1, (w * scale).roundToInt()) to max(1, (h * scale).roundToInt())
}
