package org.fossify.camera.helpers

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Range
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import org.fossify.camera.extensions.config
import org.fossify.camera.extensions.toVideoQuality
import org.fossify.camera.models.CameraSelectorVideoQualities
import org.fossify.camera.models.VideoQuality
import org.fossify.commons.extensions.showErrorToast

class VideoQualityManager(
    private val activity: AppCompatActivity,
) {
    companion object {
        private val QUALITIES = listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
        private val CAMERA_SELECTORS =
            arrayOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)

        val FPS_OPTIONS = listOf(24, 30, 60)
        private const val NANOS_PER_SECOND = 1_000_000_000L
    }

    private val videoQualities = mutableListOf<CameraSelectorVideoQualities>()
    private val fpsInfoBySelector =
        mutableMapOf<CameraSelector, Pair<StreamConfigurationMap?, Array<Range<Int>>?>>()
    private val mediaSizeStore = MediaSizeStore(activity.config)

    @OptIn(ExperimentalCamera2Interop::class)
    fun initSupportedQualities(cameraProvider: ProcessCameraProvider) {
        if (videoQualities.isEmpty()) {
            for (camSelector in CAMERA_SELECTORS) {
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(activity, camSelector)
                try {
                    if (cameraProvider.hasCamera(camSelector)) {
                        val camera2Info = Camera2CameraInfo.from(camera.cameraInfo)
                        fpsInfoBySelector[camSelector] = Pair(
                            camera2Info.getCameraCharacteristic(
                                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
                            ),
                            camera2Info.getCameraCharacteristic(
                                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
                            ),
                        )

                        QualitySelector.getSupportedQualities(camera.cameraInfo)
                            .filter(QUALITIES::contains)
                            .also { allQualities ->
                                val qualities = allQualities.map { it.toVideoQuality() }
                                videoQualities.add(
                                    CameraSelectorVideoQualities(
                                        camSelector,
                                        qualities
                                    )
                                )
                            }
                    }
                } catch (e: Exception) {
                    activity.showErrorToast(e)
                }
            }
        }
    }

    fun getUserSelectedQuality(cameraSelector: CameraSelector): VideoQuality {
        val isFrontCamera = cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
        val selectionIndex = mediaSizeStore.getCurrentSizeIndex(
            isPhotoCapture = false,
            isFrontCamera = isFrontCamera
        ).coerceAtLeast(0)
        return getSupportedQualities(cameraSelector).getOrElse(selectionIndex) { VideoQuality.HD }
    }

    fun getSupportedQualities(cameraSelector: CameraSelector): List<VideoQuality> {
        return videoQualities.filter { it.camSelector == cameraSelector }
            .flatMap { it.qualities }
            .sortedByDescending { it.pixels }
    }

    fun getSupportedFps(cameraSelector: CameraSelector, quality: VideoQuality): Set<Int> {
        val (configMap, aeRanges) = fpsInfoBySelector[cameraSelector]
            ?: return FPS_OPTIONS.toSet()
        if (configMap == null) {
            return FPS_OPTIONS.toSet()
        }

        val maxFps = getMaxFps(configMap, quality)
        return FPS_OPTIONS.filter { fps ->
            fps <= maxFps && (aeRanges.isNullOrEmpty() || aeRanges.any { it.lower <= fps && fps <= it.upper })
        }.toSet()
    }

    fun getSelectedFps(cameraSelector: CameraSelector, quality: VideoQuality): Int? {
        val fps = activity.config.videoFps
        return if (fps in getSupportedFps(cameraSelector, quality)) fps else null
    }

    private fun getMaxFps(configMap: StreamConfigurationMap, quality: VideoQuality): Int {
        return try {
            val sizes = configMap.getOutputSizes(SurfaceTexture::class.java)
                ?.sortedByDescending { it.width * it.height }
                ?: return Int.MAX_VALUE
            val size = sizes.firstOrNull { it.width <= quality.width && it.height <= quality.height }
                ?: sizes.lastOrNull()
                ?: return Int.MAX_VALUE
            val minDurationNanos = configMap.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
            if (minDurationNanos > 0) {
                (NANOS_PER_SECOND / minDurationNanos).toInt()
            } else {
                Int.MAX_VALUE
            }
        } catch (ignored: Exception) {
            Int.MAX_VALUE
        }
    }
}
