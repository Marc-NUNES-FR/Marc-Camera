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
 * Fuses a burst of JPEG frames into a single denoised bitmap. Frames are
 * globally aligned using a coarse sum of absolute differences on a
 * quarter-resolution grayscale grid, then combined with a per-pixel per-channel
 * median, which rejects the outliers caused by moving objects or slight
 * misalignment (ghosting suppression).
 */
object NightFusionProcessor {

    private const val ALIGNMENT_SCALE = 4
    private const val ALIGNMENT_SEARCH_RADIUS = 16
    private const val ALIGNMENT_GRID_STRIDE = 4
    private const val COLOR_MASK = 0xFF
    private const val ALPHA_SHIFT = 24
    private const val RED_BYTE_SHIFT = 16
    private const val GREEN_BYTE_SHIFT = 8
    private const val EXIF_ROTATE_90 = 90f
    private const val EXIF_ROTATE_180 = 180f
    private const val EXIF_ROTATE_270 = 270f

    fun fuse(jpegs: List<ByteArray>, maxWorkingPixels: Int): Bitmap? {
        val frameSet = decodeFrames(jpegs, maxWorkingPixels) ?: return null
        val frames = frameSet.pixels
        val width = frameSet.width
        val height = frameSet.height

        val quarterWidth = (width + ALIGNMENT_SCALE - 1) / ALIGNMENT_SCALE
        val quarterHeight = (height + ALIGNMENT_SCALE - 1) / ALIGNMENT_SCALE
        val baseGrid = IntArray(quarterWidth * quarterHeight)
        fillGrid(frames.first(), width, baseGrid, quarterWidth, quarterHeight)

        val offsets = mutableListOf(Offset(0, 0))
        val frameGrid = IntArray(quarterWidth * quarterHeight)
        for (index in 1 until frames.size) {
            fillGrid(frames[index], width, frameGrid, quarterWidth, quarterHeight)
            offsets.add(estimateOffset(baseGrid, frameGrid, quarterWidth, quarterHeight))
        }

        val frameCount = frames.size
        val reds = IntArray(frameCount)
        val greens = IntArray(frameCount)
        val blues = IntArray(frameCount)
        val output = IntArray(width * height)

        for (y in 0 until height) {
            for (x in 0 until width) {
                for (frameIndex in frames.indices) {
                    val offsetX = offsets[frameIndex].x
                    val offsetY = offsets[frameIndex].y
                    val sourceX = (x + offsetX).coerceIn(0, width - 1)
                    val sourceY = (y + offsetY).coerceIn(0, height - 1)
                    val pixel = frames[frameIndex][sourceY * width + sourceX]
                    reds[frameIndex] = pixel shr RED_BYTE_SHIFT and COLOR_MASK
                    greens[frameIndex] = pixel shr GREEN_BYTE_SHIFT and COLOR_MASK
                    blues[frameIndex] = pixel and COLOR_MASK
                }
                val red = median(reds)
                val green = median(greens)
                val blue = median(blues)
                output[y * width + x] = COLOR_MASK shl ALPHA_SHIFT or
                    (red shl RED_BYTE_SHIFT) or (green shl GREEN_BYTE_SHIFT) or blue
            }
        }

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(output, 0, width, 0, 0, width, height)
        return result
    }

    /**
     * Median of the collected values. For an even count the two middle values
     * are averaged, so a two-frame fusion behaves like the previous mean.
     */
    private fun median(values: IntArray): Int {
        for (i in 1 until values.size) {
            val value = values[i]
            var j = i - 1
            while (j >= 0 && values[j] > value) {
                values[j + 1] = values[j]
                j--
            }
            values[j + 1] = value
        }

        val mid = values.size / 2
        return if (values.size % 2 == 1) {
            values[mid]
        } else {
            (values[mid - 1] + values[mid] + 1) shr 1
        }
    }

    private fun decodeFrames(jpegs: List<ByteArray>, maxWorkingPixels: Int): FrameSet? {
        var frames: MutableList<IntArray>? = null
        var targetWidth = 0
        var targetHeight = 0

        for (jpeg in jpegs) {
            val bitmap = decodeUpright(jpeg) ?: continue
            if (frames == null) {
                val scale = if (bitmap.width.toLong() * bitmap.height > maxWorkingPixels) {
                    sqrt(maxWorkingPixels.toDouble() / (bitmap.width.toLong() * bitmap.height))
                } else {
                    1.0
                }
                targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
                targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
                frames = mutableListOf()
            }

            val scaled = if (bitmap.width == targetWidth && bitmap.height == targetHeight) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                    .also { if (it != bitmap) bitmap.recycle() }
            }
            val pixels = IntArray(targetWidth * targetHeight)
            scaled.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            scaled.recycle()
            frames.add(pixels)
        }

        if (frames == null || frames.size < MIN_FUSION_FRAMES) {
            return null
        }
        return FrameSet(frames, targetWidth, targetHeight)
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

    private class FrameSet(val pixels: List<IntArray>, val width: Int, val height: Int)
}
