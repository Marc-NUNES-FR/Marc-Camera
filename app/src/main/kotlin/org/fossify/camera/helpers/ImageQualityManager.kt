package org.fossify.camera.helpers

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import org.fossify.camera.R
import org.fossify.camera.extensions.config
import org.fossify.camera.models.CaptureMode
import org.fossify.camera.models.MySize
import org.fossify.camera.models.PhotoSensor
import org.fossify.commons.extensions.showErrorToast

class ImageQualityManager(private val activity: AppCompatActivity) {
    companion object {
        private val CAMERA_LENS =
            arrayOf(CameraCharacteristics.LENS_FACING_FRONT, CameraCharacteristics.LENS_FACING_BACK)
        private const val MIN_CUSTOM_DIMENSION = 1
    }

    private data class SensorQualities(
        val cameraId: String,
        val lensFacing: Int,
        val focalLength: Float,
        val qualities: List<MySize>,
    )

    private val cameraManager = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val sensorQualities = mutableListOf<SensorQualities>()
    private val mediaSizeStore = MediaSizeStore(activity.config)

    fun initSupportedQualities() {
        if (sensorQualities.isEmpty()) {
            for (cameraId in cameraManager.cameraIdList) {
                try {
                    val characteristics = cameraManager.getCameraCharacteristics(cameraId)
                    val lensFacing =
                        characteristics.get(CameraCharacteristics.LENS_FACING) ?: continue
                    if (lensFacing in CAMERA_LENS) {
                        val configMap =
                            characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                                ?: continue
                        val standardImageSizes = configMap.getOutputSizes(ImageFormat.JPEG)
                            .map { MySize(it.width, it.height) }
                        val imageSizes = if (activity.config.captureMode == CaptureMode.MAXIMIZE_QUALITY) {
                            standardImageSizes + configMap.getHighResolutionOutputSizes(ImageFormat.JPEG)
                                .map { MySize(it.width, it.height) }
                        } else {
                            standardImageSizes
                        }
                        val focalLength =
                            characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                                ?.firstOrNull() ?: 0f
                        sensorQualities.add(
                            SensorQualities(cameraId, lensFacing, focalLength, imageSizes)
                        )
                    }
                } catch (e: Exception) {
                    activity.showErrorToast(e)
                }
            }
        }
    }

    fun getSensors(cameraSelector: CameraSelector): List<PhotoSensor> {
        val defaultId = getSensorsFor(cameraSelector).firstOrNull()?.cameraId
        return getSensorsFor(cameraSelector).map { sensor ->
            val label = if (sensor.cameraId == defaultId) {
                activity.getString(R.string.main_sensor)
            } else {
                "${sensor.focalLength.toInt()}mm"
            }
            PhotoSensor(sensor.cameraId, label)
        }
    }

    fun getMaxResolution(cameraSelector: CameraSelector): MySize? {
        return getSensorsFor(cameraSelector).firstOrNull()?.qualities?.maxByOrNull { it.pixels }
    }

    fun getUserSelectedResolution(cameraSelector: CameraSelector): MySize {
        val customWidth = activity.config.customPhotoWidth
        val customHeight = activity.config.customPhotoHeight
        if (customWidth > 0 && customHeight > 0) {
            return clampCustomSize(customWidth, customHeight, getMaxResolution(cameraSelector))
        }

        val resolutions = getSupportedResolutions(cameraSelector)
        val isFrontCamera = cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
        var index = mediaSizeStore.getCurrentSizeIndex(
            isPhotoCapture = true, isFrontCamera = isFrontCamera
        )
        index = index.coerceAtMost(resolutions.lastIndex).coerceAtLeast(0)
        return resolutions[index]
    }

    fun getSupportedResolutions(cameraSelector: CameraSelector): List<MySize> {
        val sensor = getSensorsFor(cameraSelector).firstOrNull() ?: return ArrayList()
        val fullScreenSize = sensor.qualities
            .sortedByDescending { it.width }
            .firstOrNull { it.isSupported(false) }
            ?.copy(isFullScreen = true) ?: return ArrayList()

        return listOf(fullScreenSize) + sensor.qualities
            .sortedByDescending { it.pixels }
            .distinctBy { it.getAspectRatio(activity) }
            .sortedByDescending {
                it.getAspectRatio(activity).split(":").firstOrNull()?.toIntOrNull()
            }
            .filter { it.isSupported(fullScreenSize.isSixteenToNine()) }
    }

    fun clampCustomSize(width: Int, height: Int, maxSize: MySize?): MySize {
        if (maxSize == null || (width <= maxSize.width && height <= maxSize.height)) {
            return MySize(width, height)
        }

        val scale = minOf(maxSize.width / width.toFloat(), maxSize.height / height.toFloat())
        return MySize(
            (width * scale).toInt().coerceAtLeast(MIN_CUSTOM_DIMENSION),
            (height * scale).toInt().coerceAtLeast(MIN_CUSTOM_DIMENSION)
        )
    }

    private fun getSensorsFor(cameraSelector: CameraSelector): List<SensorQualities> {
        val facing = if (cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }

        val sensors = sensorQualities.filter { it.lensFacing == facing }
        val chosenId = activity.config.photoSensorId
        return sensors.filter { it.cameraId == chosenId }.ifEmpty { sensors }
    }
}
