package org.fossify.camera.helpers

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCapture.Metadata
import androidx.camera.core.ImageCaptureException
import androidx.exifinterface.media.ExifInterface
import org.fossify.camera.models.MediaOutput
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isQPlus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Saves an already-encoded fused bitmap to the given [MediaOutput]. Kept
 * separate from [ImageSaver] because that one is tightly coupled to
 * [androidx.camera.core.ImageProxy]. Mirrors the temp-file flow so EXIF
 * attributes can be edited before the final copy.
 */
object FusedImageSaver {

    private const val TEMP_FILE_PREFIX = "SimpleCameraFusion"
    private const val TEMP_FILE_SUFFIX = ".tmp"
    private const val COPY_BUFFER_SIZE = 1024
    private const val PENDING = 1
    private const val NOT_PENDING = 0

    fun save(
        contentResolver: ContentResolver,
        bitmap: Bitmap,
        mediaOutput: MediaOutput.ImageCaptureOutput,
        metadata: Metadata,
        jpegQuality: Int,
        saveExifAttributes: Boolean,
        onImageSaved: (Uri) -> Unit,
        onError: (ImageCaptureException) -> Unit,
    ) {
        ensureBackgroundThread {
            val tempFile = writeTempFile(bitmap, jpegQuality)
            if (tempFile == null) {
                onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "Failed to encode fused image", null))
                return@ensureBackgroundThread
            }

            if (saveExifAttributes && !applyExifAttributes(tempFile, metadata)) {
                tempFile.delete()
                onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "Failed to write fused image EXIF", null))
                return@ensureBackgroundThread
            }

            copyTempFileToDestination(contentResolver, tempFile, mediaOutput, onImageSaved, onError)
        }
    }

    private fun writeTempFile(bitmap: Bitmap, jpegQuality: Int): File? {
        val bytes = ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, stream)
            stream.toByteArray()
        }

        return try {
            val tempFile = File.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX)
            FileOutputStream(tempFile).use { stream -> stream.write(bytes) }
            tempFile
        } catch (ignored: IOException) {
            null
        }
    }

    private fun applyExifAttributes(tempFile: File, metadata: Metadata): Boolean {
        return try {
            val exifInterface = ExifInterface(tempFile.absolutePath)
            if (metadata.isReversedHorizontal) {
                exifInterface.flipHorizontally()
            }
            if (metadata.isReversedVertical) {
                exifInterface.flipVertically()
            }
            if (metadata.location != null) {
                exifInterface.setGpsInfo(metadata.location)
            }
            exifInterface.saveAttributes()
            true
        } catch (ignored: IOException) {
            false
        }
    }

    private fun copyTempFileToDestination(
        contentResolver: ContentResolver,
        tempFile: File,
        mediaOutput: MediaOutput.ImageCaptureOutput,
        onImageSaved: (Uri) -> Unit,
        onError: (ImageCaptureException) -> Unit,
    ) {
        var outputUri: Uri? = null
        var imageCaptureError = ImageCapture.ERROR_UNKNOWN

        try {
            when (mediaOutput) {
                is MediaOutput.MediaStoreOutput -> {
                    val values = mediaOutput.contentValues
                    if (isQPlus()) {
                        values.put(MediaStore.Images.Media.IS_PENDING, PENDING)
                    }
                    val uri = contentResolver.insert(mediaOutput.contentUri, values)
                    if (uri == null) {
                        imageCaptureError = ImageCapture.ERROR_FILE_IO
                    } else {
                        val copied = contentResolver.openOutputStream(uri)?.use { stream ->
                            copyFile(tempFile, stream)
                        } ?: false
                        if (!copied) {
                            imageCaptureError = ImageCapture.ERROR_FILE_IO
                        }
                        if (isQPlus()) {
                            val pendingValues = ContentValues()
                            pendingValues.put(MediaStore.Images.Media.IS_PENDING, NOT_PENDING)
                            contentResolver.update(uri, pendingValues, null, null)
                        }
                        outputUri = if (copied) uri else null
                    }
                }

                is MediaOutput.OutputStreamMediaOutput -> {
                    copyFile(tempFile, mediaOutput.outputStream)
                    outputUri = mediaOutput.uri
                }

                is MediaOutput.FileMediaOutput -> {
                    val targetFile = mediaOutput.file
                    if (targetFile.exists()) {
                        targetFile.delete()
                    }
                    if (tempFile.renameTo(targetFile)) {
                        outputUri = Uri.fromFile(targetFile)
                    } else {
                        imageCaptureError = ImageCapture.ERROR_FILE_IO
                    }
                }

                else -> imageCaptureError = ImageCapture.ERROR_UNKNOWN
            }
        } catch (ignored: Exception) {
            imageCaptureError = ImageCapture.ERROR_FILE_IO
        } finally {
            tempFile.delete()
        }

        if (outputUri != null) {
            onImageSaved(outputUri)
        } else {
            onError(ImageCaptureException(imageCaptureError, "Failed to save fused image", null))
        }
    }

    @Throws(IOException::class)
    private fun copyFile(tempFile: File, outputStream: java.io.OutputStream): Boolean {
        FileInputStream(tempFile).use { inputStream ->
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            var length: Int
            while (inputStream.read(buffer).also { length = it } > 0) {
                outputStream.write(buffer, 0, length)
            }
        }
        return true
    }
}
