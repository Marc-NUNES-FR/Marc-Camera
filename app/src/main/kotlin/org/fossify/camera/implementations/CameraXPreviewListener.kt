package org.fossify.camera.implementations

import android.graphics.Bitmap
import android.net.Uri
import org.fossify.camera.models.PhotoSensor
import org.fossify.camera.models.ResolutionOption
import org.fossify.camera.models.VideoQuality

interface CameraXPreviewListener {
    fun onInitPhotoMode()
    fun onInitVideoMode()
    fun setCameraAvailable(available: Boolean) {}
    fun setHasFrontAndBackCamera(hasFrontAndBack: Boolean)
    fun setFlashAvailable(available: Boolean)
    fun onChangeCamera(frontCamera: Boolean) {}
    fun shutterAnimation()
    fun onMediaSaved(uri: Uri)
    fun onImageCaptured(bitmap: Bitmap)
    fun onChangeFlashMode(flashMode: Int)
    fun onPhotoCaptureStart()
    fun onPhotoCaptureEnd()
    fun onVideoRecordingStarted()
    fun onVideoRecordingStopped()
    fun onVideoDurationChanged(durationNanos: Long)
    fun onFocusCamera(xPos: Float, yPos: Float)
    fun onTouchPreview()
    fun displaySelectedResolution(resolutionOption: ResolutionOption)
    fun displaySelectedVideoQuality(quality: VideoQuality, fps: Int?) {}
    fun displaySelectedCustomPhotoResolution(width: Int, height: Int) {}
    fun showImageSizes(
        selectedResolution: ResolutionOption,
        resolutions: List<ResolutionOption>,
        isPhotoCapture: Boolean,
        isFrontCamera: Boolean,
        onSelect: (index: Int, changed: Boolean) -> Unit,
    )

    fun showFlashOptions(photoCapture: Boolean)
    fun adjustPreviewView(requiresCentering: Boolean)
    fun onPreviewSwipeLeft() {}
    fun onPreviewSwipeRight() {}

    fun showPhotoQualityDialog(
        sensors: List<PhotoSensor>,
        selectedSensorId: String?,
        formatLabels: List<String>,
        maxFormatIndex: Int,
        selectedFormatIndex: Int,
        isCustomSelected: Boolean,
        customWidth: Int,
        customHeight: Int,
        onApply: (sensorId: String?, formatIndex: Int, customWidth: Int, customHeight: Int, changed: Boolean) -> Unit,
    ) {}

    fun showVideoQualityFpsDialog(
        selectedQuality: VideoQuality,
        qualities: List<VideoQuality>,
        selectedFps: Int,
        supportedFpsByQuality: Map<VideoQuality, Set<Int>>,
        onApply: (quality: VideoQuality, fps: Int, changed: Boolean) -> Unit,
    ) {}

    fun showEnhancementOptions(
        modes: List<Pair<Int, String>>,
        selectedMode: Int,
        onSelect: (mode: Int) -> Unit,
    ) {}
}
