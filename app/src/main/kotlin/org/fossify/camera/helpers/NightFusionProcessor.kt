package org.fossify.camera.helpers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Fuses a burst of JPEG frames into a single denoised bitmap by averaging
 * aligned frames. Frames are globally aligned using a coarse sum of absolute
 * differences on a quarter-resolution grayscale grid, then accumulated with
 * packed 10-bit channels (R | G << 10 | B << 20) which cannot overflow with
 * the small burst sizes used here.
 */
object NightFusionProcessor {

    private const val ALIGNMENT_SCALE = 4
    private const val ALIGNMENT_SEARCH_RADIUS = 16
    private const val ALIGNMENT_GRID_STRIDE = 4
    private const val CHANNEL_BITS = 10
    private const val CHANNEL_MASK = (1 shl CHANNEL_BITS) - 1
    private const val COLOR_MASK = 0xFF
    private const val RED_SHIFT = CHANNEL_BITS * 2
    private const val GREEN_SHIFT = CHANNEL_BITS
    private const val RED_BYTE_SHIFT = 16
    private const val GREEN_BYTE_SHIFT = 8
    private const val ALPHA_SHIFT = 24
    private const val EXIF_ROTATE_90 = 90f
    private const val EXIF_ROTATE_180 = 180f
    private const val EXIF_ROTATE_270 = 270f

    fun fuse(jpegs: List<ByteArray>, maxWorkingPixels: Int): Bitmap? {
        val frames = jpegs.mapNotNull(::decodeUpright)
        if (frames.size < MIN_FUSION_FRAMES) {
            frames.forEach(Bitmap::recycle)
            return null
        }

        val width = frames.first().width
        val height = frames.first().height
        val scale = if (width.toLong() * height > maxWorkingPixels) {
            sqrt(maxWorkingPixels.toDouble() / (width.toLong() * height))
        } else {
            1.0
        }
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)

        val scaledFrames = frames.map { frame ->
            val scaled = if (frame.width == targetWidth && frame.height == targetHeight) {
                frame
            } else {
                Bitmap.createScaledBitmap(frame, targetWidth, targetHeight, true)
                    .also { if (it != frame) frame.recycle() }
            }
            scaled
        }

        val sums = IntArray(targetWidth * targetHeight)
        val pixels = IntArray(targetWidth * targetHeight)
        val quarterWidth = (targetWidth + ALIGNMENT_SCALE - 1) / ALIGNMENT_SCALE
        val quarterHeight = (targetHeight + ALIGNMENT_SCALE - 1) / ALIGNMENT_SCALE
        val baseGrid = IntArray(quarterWidth * quarterHeight)
        val frameGrid = IntArray(quarterWidth * quarterHeight)
        var fusedCount = 0

        for (frame in scaledFrames) {
            frame.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            if (fusedCount == 0) {
                fillGrid(pixels, targetWidth, baseGrid, quarterWidth, quarterHeight)
            } else {
                fillGrid(pixels, targetWidth, frameGrid, quarterWidth, quarterHeight)
                val offset = estimateOffset(baseGrid, frameGrid, quarterWidth, quarterHeight)
                accumulate(sums, pixels, targetWidth, targetHeight, offset)
            }
            fusedCount++
            frame.recycle()
        }

        return buildResult(sums, fusedCount, targetWidth, targetHeight)
    }

    private fun buildResult(sums: IntArray, fusedCount: Int, width: Int, height: Int): Bitmap {
        val output = IntArray(sums.size)
        for (index in sums.indices) {
            val sum = sums[index]
            val red = (sum and CHANNEL_MASK) / fusedCount
            val green = (sum shr GREEN_SHIFT and CHANNEL_MASK) / fusedCount
            val blue = (sum shr RED_SHIFT and CHANNEL_MASK) / fusedCount
            output[index] = COLOR_MASK shl ALPHA_SHIFT or
                (red shl RED_BYTE_SHIFT) or (green shl GREEN_BYTE_SHIFT) or blue
        }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(output, 0, width, 0, 0, width, height)
        return result
    }

    private fun accumulate(
        sums: IntArray,
        pixels: IntArray,
        width: Int,
        height: Int,
        offset: Offset,
    ) {
        for (y in 0 until height) {
            val sourceY = (y + offset.y).coerceIn(0, height - 1)
            var index = y * width
            for (x in 0 until width) {
                val sourceX = (x + offset.x).coerceIn(0, width - 1)
                val pixel = pixels[sourceY * width + sourceX]
                val red = pixel shr RED_BYTE_SHIFT and COLOR_MASK
                val green = pixel shr GREEN_BYTE_SHIFT and COLOR_MASK
                val blue = pixel and COLOR_MASK
                sums[index] += red or (green shl GREEN_SHIFT) or (blue shl RED_SHIFT)
                index++
            }
        }
    }

    private fun fillGrid(
        pixels: IntArray,
        width: Int,
        grid: IntArray,
        quarterWidth: Int,
        quarterHeight: Int,
    ) {
        for (gy in 0 until quarterHeight) {
            val rowIndex = gy * ALIGNMENT_SCALE * width
            for (gx in 0 until quarterWidth) {
                val pixel = pixels[rowIndex + gx * ALIGNMENT_SCALE]
                val red = pixel shr RED_BYTE_SHIFT and COLOR_MASK
                val green = pixel shr GREEN_BYTE_SHIFT and COLOR_MASK
                val blue = pixel and COLOR_MASK
                grid[gy * quarterWidth + gx] = (red + green + green + blue) shr 2
            }
        }
    }

    private fun estimateOffset(
        baseGrid: IntArray,
        frameGrid: IntArray,
        quarterWidth: Int,
        quarterHeight: Int,
    ): Offset {
        var bestScore = Long.MAX_VALUE
        var bestOffset = Offset(0, 0)
        for (dy in -ALIGNMENT_SEARCH_RADIUS..ALIGNMENT_SEARCH_RADIUS) {
            for (dx in -ALIGNMENT_SEARCH_RADIUS..ALIGNMENT_SEARCH_RADIUS) {
                var score = 0L
                var gy = 0
                while (gy < quarterHeight) {
                    val sampleY = (gy + dy).coerceIn(0, quarterHeight - 1)
                    var gx = 0
                    while (gx < quarterWidth) {
                        val sampleX = (gx + dx).coerceIn(0, quarterWidth - 1)
                        score += abs(
                            baseGrid[gy * quarterWidth + gx] -
                                frameGrid[sampleY * quarterWidth + sampleX]
                        )
                        gx += ALIGNMENT_GRID_STRIDE
                    }
                    gy += ALIGNMENT_GRID_STRIDE
                }
                if (score < bestScore) {
                    bestScore = score
                    bestOffset = Offset(dx, dy)
                }
            }
        }
        return bestOffset
    }

    private fun decodeUpright(jpeg: ByteArray): Bitmap? {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val orientation = try {
            ExifInterface(ByteArrayInputStream(jpeg))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (ignored: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(EXIF_ROTATE_90)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(EXIF_ROTATE_180)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(EXIF_ROTATE_270)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }

        if (matrix.isIdentity) {
            return bitmap
        }

        val upright = Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            matrix,
            true,
        )
        if (upright != bitmap) {
            bitmap.recycle()
        }
        return upright
    }

    private data class Offset(val x: Int, val y: Int)
}
