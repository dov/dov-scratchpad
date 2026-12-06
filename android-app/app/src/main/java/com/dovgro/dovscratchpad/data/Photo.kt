package com.dovgro.dovscratchpad.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the picture looks like once its EXIF orientation (rotation and mirroring) is applied. */
object Photo {
    fun orientation(file: File): Int = try {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** The matrix that turns raw pixels into the displayed picture for an EXIF orientation value. */
    fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            2 -> postScale(-1f, 1f)
            3 -> postRotate(180f)
            4 -> { postRotate(180f); postScale(-1f, 1f) }
            5 -> { postRotate(90f); postScale(-1f, 1f) }
            6 -> postRotate(90f)
            7 -> { postRotate(-90f); postScale(-1f, 1f) }
            8 -> postRotate(-90f)
        }
    }

    /** Raw pixel size of the file (before orientation is applied). */
    fun rawSize(file: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return o.outWidth to o.outHeight
    }

    /** Size the user sees: raw size with width and height swapped for the rotated orientations. */
    fun displaySize(file: File, orientation: Int = orientation(file)): Pair<Int, Int> {
        val (w, h) = rawSize(file)
        return if (swapsAxes(orientation)) h to w else w to h
    }

    /** A screen-sized, correctly oriented copy for the crop screen. */
    suspend fun preview(file: File, maxDim: Int = 1800): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val (rw, rh) = rawSize(file)
            var sample = 1
            while (maxOf(rw, rh) / (sample * 2) >= maxDim) sample *= 2
            val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@withContext null
            val o = orientation(file)
            if (o == 1) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, orientationMatrix(o), true)
        } catch (e: Exception) {
            null
        }
    }

    /** "photo_20261129_221530.jpg", like a camera names its files. */
    fun newName(): String = "photo_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"

    /**
     * Crops [src] to [crop] (a rectangle of the displayed picture) and scales it for [res], writing a JPEG to [dest].
     * Only the needed region is decoded, downsampled to within 2x of the target, so even a 50 MP photo stays
     * within a few tens of MB. The rotation is baked into the pixels (the EXIF orientation, or [orientation] if the user turned the picture), so the result carries no EXIF tag.
     * Returns the pixel size written.
     */
    suspend fun process(src: File, crop: NormRect, res: Resolution, dest: File, orientation: Int = orientation(src)): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val (rw, rh) = rawSize(src)
        val r = rawRect(crop, rw, rh, orientation)
        val (dw, dh) = if (swapsAxes(orientation)) r.h to r.w else r.w to r.h
        val (ow, oh) = outputSize(dw, dh, res)

        // Largest power-of-two downsample that still leaves the region at least as big as the output.
        var sample = 1
        while (r.w / (sample * 2) >= (if (swapsAxes(orientation)) oh else ow) &&
            r.h / (sample * 2) >= (if (swapsAxes(orientation)) ow else oh)) sample *= 2

        @Suppress("DEPRECATION")
        val decoder = BitmapRegionDecoder.newInstance(src.path, false)
            ?: throw IllegalStateException("cannot decode ${src.name}")
        val region = try {
            decoder.decodeRegion(Rect(r.x, r.y, r.x + r.w, r.y + r.h), BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            decoder.recycle()
        } ?: throw IllegalStateException("cannot decode region")

        val m = orientationMatrix(orientation)
        // Scale so the result is exactly the output size (after rotation).
        val (curW, curH) = if (swapsAxes(orientation)) region.height to region.width else region.width to region.height
        m.postScale(ow.toFloat() / curW, oh.toFloat() / curH)
        val out = Bitmap.createBitmap(region, 0, 0, region.width, region.height, m, true)
        dest.parentFile?.mkdirs()
        dest.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, res.jpegQuality, it) }
        val size = out.width to out.height
        if (out !== region) region.recycle()
        out.recycle()
        size
    }
}
