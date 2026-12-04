package org.fossify.camera.implementations

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.SensorManager
import android.hardware.camera2.CameraMetadata
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCapture.Builder
import androidx.camera.core.ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
import androidx.camera.core.ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
import androidx.camera.core.ImageCapture.ERROR_CAPTURE_FAILED
import androidx.camera.core.ImageCapture.FLASH_MODE_AUTO
import androidx.camera.core.ImageCapture.FLASH_MODE_OFF
import androidx.camera.core.ImageCapture.FLASH_MODE_ON
import androidx.camera.core.ImageCapture.Metadata
import androidx.camera.core.ImageCapture.OnImageCapturedCallback
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.google.common.util.concurrent.ListenableFuture
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION
import androidx.camera.core.resolutionselector.ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.camera.view.PreviewView.ScaleType
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.window.layout.WindowMetricsCalculator
import com.bumptech.glide.load.ImageHeaderParser.UNKNOWN_ORIENTATION
import org.fossify.camera.R
import org.fossify.camera.extensions.checkLocationPermission
import org.fossify.camera.extensions.config
import org.fossify.camera.extensions.toAppFlashMode
import org.fossify.camera.extensions.toCameraSelector
import org.fossify.camera.extensions.toCameraXFlashMode
import org.fossify.camera.extensions.toCameraXQuality
import org.fossify.camera.extensions.toLensFacing
import org.fossify.camera.helpers.BitmapUtils
import org.fossify.camera.helpers.ENHANCEMENT_OFF
import org.fossify.camera.helpers.CameraErrorHandler
import org.fossify.camera.helpers.ENHANCEMENT_NIGHT_FUSION
import org.fossify.camera.helpers.FLASH_ALWAYS_ON
import org.fossify.camera.helpers.FLASH_ON
import org.fossify.camera.helpers.FusedImageSaver
import org.fossify.camera.helpers.FUSION_FRAME_COUNT
import org.fossify.camera.helpers.FUSION_MAX_WORKING_PIXELS
import org.fossify.camera.helpers.MIN_FUSION_FRAMES
import org.fossify.camera.helpers.NightFusionProcessor
import org.fossify.camera.helpers.ImageQualityManager
import org.fossify.camera.helpers.ImageSaver
import org.fossify.camera.helpers.ImageUtil
import org.fossify.camera.helpers.MediaOutputHelper
import org.fossify.camera.helpers.MediaSizeStore
import org.fossify.camera.helpers.MediaSoundHelper
import org.fossify.camera.helpers.PinchToZoomOnScaleGestureListener
import org.fossify.camera.helpers.SimpleLocationManager
import org.fossify.camera.helpers.VideoQualityManager
import org.fossify.camera.interfaces.MyPreview
import org.fossify.camera.models.CaptureMode
import org.fossify.camera.models.MediaOutput
import org.fossify.camera.models.MySize
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_ACCESS_FINE_LOCATION
import org.fossify.commons.helpers.ensureBackgroundThread
import java.util.concurrent.Executors
import kotlin.math.abs

class CameraXPreview(
    private val activity: BaseSimpleActivity,
    private val previewView: PreviewView,
    private val mediaSoundHelper: MediaSoundHelper,
    private val mediaOutputHelper: MediaOutputHelper,
    private val cameraErrorHandler: CameraErrorHandler,
    private val listener: CameraXPreviewListener,
    private val isThirdPartyIntent: Boolean,
    initInPhotoMode: Boolean,
) : MyPreview, DefaultLifecycleObserver {

    companion object {
        // Auto focus is 1/6 of the area.
        private const val AF_SIZE = 1.0f / 6.0f
        private const val AE_SIZE = AF_SIZE * 1.5f
        private const val CAMERA_MODE_SWITCH_WAIT_TIME = 500L
        private const val MIN_SWIPE_VELOCITY = 2000f
        private const val SWIPE_DIRECTION_RATIO = 2f
        private const val NO_FORMAT_INDEX = -1
        private const val FORMAT_CUSTOM = -1
    }

    private val config = activity.config
    private val contentResolver = activity.contentResolver
    private val mainExecutor = ContextCompat.getMainExecutor(activity)
    private val displayManager =
        activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val windowMetricsCalculator = WindowMetricsCalculator.getOrCreate()
    private val videoQualityManager = VideoQualityManager(activity)
    private val imageQualityManager = ImageQualityManager(activity)
    private val mediaSizeStore = MediaSizeStore(config)

    private val orientationEventListener =
        object : OrientationEventListener(activity, SensorManager.SENSOR_DELAY_NORMAL) {
            @SuppressLint("RestrictedApi")
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == UNKNOWN_ORIENTATION) {
                    return
                }

                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }

                if (lastRotation != rotation) {
                    preview?.targetRotation = rotation
                    imageCapture?.targetRotation = rotation
                    videoCapture?.targetRotation = rotation
                    lastRotation = rotation
                }
            }
        }
    private val cameraHandler = Handler(Looper.getMainLooper())
    private val photoModeRunnable = Runnable {
        if (imageCapture == null) {
            isPhotoCapture = true
            if (!isThirdPartyIntent) { // we don't want to store the state for 3rd party intents
                config.initPhotoMode = true
            }
            startCamera()
        } else {
            listener.onInitPhotoMode()
        }
    }
    private val videoModeRunnable = Runnable {
        if (videoCapture == null) {
            isPhotoCapture = false
            if (!isThirdPartyIntent) { // we don't want to store the state for 3rd party intents
                config.initPhotoMode = false
            }
            startCamera()
        } else {
            listener.onInitVideoMode()
        }
    }

    private var preview: Preview? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var camera: Camera? = null
    private var currentRecording: Recording? = null
    private var recordingState: VideoRecordEvent? = null
    private var cameraSelector = config.lastUsedCameraLens.toCameraSelector()
    private var flashMode = FLASH_MODE_OFF
    private var isPhotoCapture = initInPhotoMode
    private var lastRotation = 0
    private var lastCameraStartTime = 0L
    private var simpleLocationManager: SimpleLocationManager? = null
    private var extensionsManager: ExtensionsManager? = null
    private var extensionsManagerFuture: ListenableFuture<ExtensionsManager>? = null
    private val extensionsManagerCallbacks = mutableListOf<(ExtensionsManager?) -> Unit>()
    private val fusionExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable).apply { isDaemon = true }
    }
    private var isFusionCaptureInProgress = false
    private val enhancementModes = listOf(
        ExtensionMode.HDR,
        ExtensionMode.NIGHT,
        ExtensionMode.BOKEH,
        ExtensionMode.FACE_RETOUCH,
    )

    init {
        bindToLifeCycle()
    }

    private fun bindToLifeCycle() {
        activity.lifecycle.addObserver(this)
    }

    private fun startCamera(switching: Boolean = false) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(activity.applicationContext)
        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                ensureExtensionsManager(provider)
                imageQualityManager.initSupportedQualities()
                videoQualityManager.initSupportedQualities(provider)
                bindCameraUseCases()
                setupCameraObservers()
            } catch (e: Exception) {
                val errorMessage =
                    if (switching) R.string.camera_switch_error else R.string.camera_open_error
                activity.toast(errorMessage)
            }
        }, mainExecutor)
    }

    private fun bindCameraUseCases() {
        val cameraProvider =
            cameraProvider ?: throw IllegalStateException("Camera initialization failed.")

        val resolution = if (isPhotoCapture) {
            imageQualityManager.getUserSelectedResolution(cameraSelector).also {
                val isCustomResolution = config.customPhotoWidth > 0 && config.customPhotoHeight > 0
                if (isCustomResolution) {
                    listener.displaySelectedCustomPhotoResolution(it.width, it.height)
                } else {
                    listener.displaySelectedResolution(it.toResolutionOption())
                }
            }
        } else {
            val selectedQuality = videoQualityManager.getUserSelectedQuality(cameraSelector).also {
                listener.displaySelectedVideoQuality(it, videoQualityManager.getSelectedFps(cameraSelector, it))
            }
            MySize(selectedQuality.width, selectedQuality.height)
        }

        listener.adjustPreviewView(resolution.requiresCentering())

        val isFullSize = resolution.isFullScreen
        previewView.scaleType = if (isFullSize) ScaleType.FILL_CENTER else ScaleType.FIT_CENTER
        val rotation = previewView.display.rotation
        val targetResolution = Size(resolution.width, resolution.height)

        val previewUseCase = buildPreview(targetResolution, rotation)
        val captureUseCase = getCaptureUseCase(targetResolution, rotation)

        cameraProvider.unbindAll()
        val bindingCameraSelector = getEffectiveCameraSelector()
        camera = if (isFullSize) {
            val metrics = windowMetricsCalculator.computeCurrentWindowMetrics(activity).bounds
            val screenWidth = metrics.width()
            val screenHeight = metrics.height()
            val viewPort = ViewPort.Builder(Rational(screenWidth, screenHeight), rotation).build()

            val useCaseGroupBuilder = UseCaseGroup.Builder()
                .addUseCase(previewUseCase)
                .addUseCase(captureUseCase)

            cameraProvider.bindToLifecycle(
                activity,
                bindingCameraSelector,
                useCaseGroupBuilder.setViewPort(viewPort).build(),
            )
        } else {
            cameraProvider.bindToLifecycle(
                activity,
                bindingCameraSelector,
                previewUseCase,
                captureUseCase,
            )
        }
        preview = previewUseCase
        setupZoomAndFocus()
        setFlashlightState(config.flashlightState)
    }

    override fun restartCamera() {
        startCamera()
    }

    override fun showEnhancementOptions() {
        val provider = cameraProvider
        if (provider == null) {
            return
        }

        val manager = extensionsManager
        if (manager != null) {
            presentEnhancementOptions()
            return
        }

        ensureExtensionsManager(provider) {
            presentEnhancementOptions()
        }
    }

    private fun ensureExtensionsManager(
        provider: ProcessCameraProvider,
        onReady: (ExtensionsManager?) -> Unit = {},
    ) {
        val manager = extensionsManager
        if (manager != null) {
            onReady(manager)
            return
        }

        val future = extensionsManagerFuture
        if (future != null) {
            extensionsManagerCallbacks.add(onReady)
            return
        }

        val newFuture = ExtensionsManager
            .getInstanceAsync(activity.applicationContext, provider)
            .also { extensionsManagerFuture = it }
        extensionsManagerCallbacks.add(onReady)

        newFuture.addListener({
            val loadedManager = runCatching { newFuture.get() }.getOrNull()
            val shouldRebind = extensionsManager == null &&
                    loadedManager != null &&
                    config.photoEnhancementMode != ENHANCEMENT_OFF &&
                    config.photoEnhancementMode != ENHANCEMENT_NIGHT_FUSION &&
                    isPhotoCapture
            extensionsManager = loadedManager
            if (shouldRebind) {
                startCamera()
            }
            val callbacks = extensionsManagerCallbacks.toList()
            extensionsManagerCallbacks.clear()
            callbacks.forEach { it(loadedManager) }
        }, mainExecutor)
    }

    private fun presentEnhancementOptions() {
        val manager = extensionsManager
        val availableModes = if (manager == null) {
            emptyList()
        } else {
            enhancementModes.filter { mode ->
                runCatching { manager.isExtensionAvailable(cameraSelector, mode) }.getOrDefault(false)
            }
        }
        val entries = mutableListOf(
            ENHANCEMENT_NIGHT_FUSION to activity.getString(R.string.enhancement_night_fusion)
        )
        entries.addAll(availableModes.map { mode -> mode to getEnhancementLabel(mode) })
        listener.showEnhancementOptions(entries, config.photoEnhancementMode) { selected ->
            if (selected != config.photoEnhancementMode) {
                config.photoEnhancementMode = selected
                startCamera()
            }
        }
    }

    private fun getEnhancementLabel(mode: Int): String {
        return when (mode) {
            ENHANCEMENT_NIGHT_FUSION -> activity.getString(R.string.enhancement_night_fusion)
            ExtensionMode.HDR -> activity.getString(R.string.enhancement_hdr)
            ExtensionMode.NIGHT -> activity.getString(R.string.enhancement_night)
            ExtensionMode.BOKEH -> activity.getString(R.string.enhancement_bokeh)
            ExtensionMode.FACE_RETOUCH -> activity.getString(R.string.enhancement_face_retouch)
            else -> activity.getString(R.string.enhancement_off)
        }
    }

    private fun getEffectiveCameraSelector(): CameraSelector {
        val mode = config.photoEnhancementMode
        val manager = extensionsManager
        if (isPhotoCapture &&
            mode != ENHANCEMENT_OFF &&
            mode != ENHANCEMENT_NIGHT_FUSION &&
            manager != null
        ) {
            val hasExtension = runCatching {
                manager.isExtensionAvailable(cameraSelector, mode)
            }.getOrDefault(false)
            if (hasExtension) {
                return runCatching {
                    manager.getExtensionEnabledCameraSelector(cameraSelector, mode)
                }.getOrDefault(cameraSelector)
            }
        }
        return getBindingCameraSelector()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun getBindingCameraSelector(): CameraSelector {
        val sensorId = if (isPhotoCapture) config.photoSensorId else null
        if (sensorId == null) {
            return cameraSelector
        }

        val desiredFacing = if (cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA) {
            CameraMetadata.LENS_FACING_FRONT
        } else {
            CameraMetadata.LENS_FACING_BACK
        }

        return CameraSelector.Builder()
            .addCameraFilter { infos ->
                val matched = infos.filter { Camera2CameraInfo.from(it).cameraId == sensorId }
                if (matched.isNotEmpty()) {
                    matched
                } else {
                    infos.filter { it.lensFacing == desiredFacing }
                }
            }
            .build()
    }

    private fun buildPreview(resolution: Size, rotation: Int): Preview {
        return Preview.Builder()
            .setTargetRotation(rotation)
            .setResolutionSelector(getResolutionSelector(resolution))
            .build().apply {
                setSurfaceProvider(previewView.surfaceProvider)
            }
    }

    private fun getCaptureUseCase(resolution: Size, rotation: Int): UseCase {
        return if (isPhotoCapture) {
            buildImageCapture(resolution, rotation).also {
                imageCapture = it
                videoCapture = null
            }
        } else {
            buildVideoCapture().also {
                videoCapture = it
                imageCapture = null
            }
        }
    }

    private fun buildImageCapture(resolution: Size, rotation: Int): ImageCapture {
        return Builder()
            .setCaptureMode(getCaptureMode())
            .setFlashMode(flashMode)
            .setJpegQuality(config.photoQuality)
            .setTargetRotation(rotation)
            .setResolutionSelector(getResolutionSelector(resolution))
            .build()
    }

    private fun getCaptureMode(): Int {
        return when (config.captureMode) {
            CaptureMode.MINIMIZE_LATENCY -> CAPTURE_MODE_MINIMIZE_LATENCY
            CaptureMode.MAXIMIZE_QUALITY -> CAPTURE_MODE_MAXIMIZE_QUALITY
        }
    }

    private fun getResolutionSelector(resolution: Size): ResolutionSelector {
        return ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(resolution, FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .setResolutionFilter { supportedSizes, rotationDegrees ->
                // Sort by closest image ratio
                supportedSizes.sortedBy {
                    size -> abs(size.width / size.height.toFloat() - resolution.width / resolution.height.toFloat())
                }
            }
            .setAllowedResolutionMode(getAllowedResolutionMode())
            .build()
    }

    private fun getAllowedResolutionMode(): Int {
        return when (config.captureMode) {
            CaptureMode.MINIMIZE_LATENCY -> PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION
            CaptureMode.MAXIMIZE_QUALITY -> PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
        }
    }

    private fun buildVideoCapture(): VideoCapture<Recorder> {
        val quality = videoQualityManager.getUserSelectedQuality(cameraSelector)
        val qualitySelector = QualitySelector.from(
            quality.toCameraXQuality(),
            FallbackStrategy.higherQualityOrLowerThan(Quality.SD),
        )

        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .build()

        val builder = VideoCapture.Builder(recorder)
        videoQualityManager.getSelectedFps(cameraSelector, quality)?.let { fps ->
            builder.setTargetFrameRate(Range(fps, fps))
        }
        return builder.build()
    }

    private fun setupCameraObservers() {
        listener.setFlashAvailable(camera?.cameraInfo?.hasFlashUnit() ?: false)
        listener.onChangeCamera(isFrontCameraInUse())
        if (isPhotoCapture) {
            listener.onInitPhotoMode()
        } else {
            listener.onInitVideoMode()
        }
        camera?.cameraInfo?.cameraState?.observe(activity) { cameraState ->
            if (cameraState.error == null) {
                when (cameraState.type) {
                    CameraState.Type.OPENING,
                    CameraState.Type.OPEN -> {
                        listener.setHasFrontAndBackCamera(hasFrontCamera() && hasBackCamera())
                        listener.setCameraAvailable(true)
                    }

                    CameraState.Type.PENDING_OPEN,
                    CameraState.Type.CLOSING,
                    CameraState.Type.CLOSED -> {
                        listener.setCameraAvailable(false)
                    }
                }
            } else {
                listener.setCameraAvailable(false)
                cameraErrorHandler.handleCameraError(cameraState.error)
            }
        }
    }

    private fun hasBackCamera(): Boolean {
        return cameraProvider?.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ?: false
    }

    private fun hasFrontCamera(): Boolean {
        return cameraProvider?.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ?: false
    }

    private fun isFrontCameraInUse(): Boolean {
        return cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
    }

    @SuppressLint("ClickableViewAccessibility")
    // source: https://stackoverflow.com/a/60095886/10552591
    private fun setupZoomAndFocus() {
        val scaleGesture = camera?.let {
            ScaleGestureDetector(
                activity,
                PinchToZoomOnScaleGestureListener(it.cameraInfo, it.cameraControl)
            )
        }
        val gestureDetector = GestureDetector(activity, object : SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean {
                listener.onTouchPreview()
                return super.onDown(event)
            }

            override fun onFling(
                event1: MotionEvent?,
                event2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (abs(velocityX) >= MIN_SWIPE_VELOCITY &&
                    abs(velocityX) > abs(velocityY) * SWIPE_DIRECTION_RATIO
                ) {
                    if (velocityX < 0) {
                        listener.onPreviewSwipeLeft()
                    } else {
                        listener.onPreviewSwipeRight()
                    }
                }

                return super.onFling(event1, event2, velocityX, velocityY)
            }

            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                return camera?.cameraInfo?.let {
                    val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
                    val width = previewView.width.toFloat()
                    val height = previewView.height.toFloat()
                    val factory = DisplayOrientedMeteringPointFactory(display, it, width, height)
                    val xPos = event.x
                    val yPos = event.y
                    val autoFocusPoint = factory.createPoint(xPos, yPos, AF_SIZE)
                    val autoExposurePoint = factory.createPoint(xPos, yPos, AE_SIZE)
                    val focusMeteringAction =
                        FocusMeteringAction.Builder(autoFocusPoint, FocusMeteringAction.FLAG_AF)
                            .addPoint(autoExposurePoint, FocusMeteringAction.FLAG_AE)
                            .disableAutoCancel()
                            .build()
                    camera?.cameraControl?.startFocusAndMetering(focusMeteringAction)
                    listener.onFocusCamera(event.rawX, event.rawY)
                    true
                } ?: false
            }
        })
        previewView.setOnTouchListener { _, event ->
            val handledGesture = gestureDetector.onTouchEvent(event)
            val handledScaleGesture = scaleGesture?.onTouchEvent(event)
            handledGesture || handledScaleGesture ?: false
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        orientationEventListener.enable()
        previewView.doOnLayout {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                startCamera()
            }
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        super.onResume(owner)
        if (config.savePhotoVideoLocation) {
            if (simpleLocationManager == null) {
                simpleLocationManager = SimpleLocationManager(activity)
            }
            requestLocationUpdates()
        }
    }

    private fun requestLocationUpdates() {
        activity.apply {
            if (checkLocationPermission()) {
                simpleLocationManager?.requestLocationUpdates()
            } else {
                handlePermission(PERMISSION_ACCESS_FINE_LOCATION) { _ ->
                    if (checkLocationPermission()) {
                        simpleLocationManager?.requestLocationUpdates()
                    } else {
                        config.savePhotoVideoLocation = false
                    }
                }
            }
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        super.onPause(owner)
        simpleLocationManager?.dropLocationUpdates()
    }

    override fun onStop(owner: LifecycleOwner) {
        orientationEventListener.disable()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        fusionExecutor.shutdown()
    }

    override fun isInPhotoMode(): Boolean {
        return isPhotoCapture
    }

    override fun showChangeResolution() {
        if (isPhotoCapture) {
            showPhotoQualityDialog()
        } else {
            showVideoQualityFpsDialog()
        }
    }

    private fun showPhotoQualityDialog() {
        val sensors = imageQualityManager.getSensors(cameraSelector)
        val selectedSensorId = config.photoSensorId?.takeIf { id -> sensors.any { it.cameraId == id } }
        val resolutions = imageQualityManager.getSupportedResolutions(cameraSelector)
        val maxSize = imageQualityManager.getMaxResolution(cameraSelector)
        val maxFormatIndex = maxSize
            ?.let { size -> resolutions.indexOfFirst { it.pixels == size.pixels } }
            ?.takeIf { it >= 0 } ?: NO_FORMAT_INDEX
        val isCustomSelected = config.customPhotoWidth > 0 && config.customPhotoHeight > 0
        val selectedFormatIndex = mediaSizeStore.getCurrentSizeIndex(true, isFrontCameraInUse())
            .coerceIn(0, resolutions.lastIndex)

        listener.showPhotoQualityDialog(
            sensors = sensors,
            selectedSensorId = selectedSensorId,
            formatLabels = resolutions.map { size ->
                if (size.isFullScreen) {
                    activity.getString(R.string.full_format)
                } else {
                    size.getAspectRatio(activity.applicationContext)
                }
            },
            maxFormatIndex = maxFormatIndex,
            selectedFormatIndex = selectedFormatIndex,
            isCustomSelected = isCustomSelected,
            customWidth = config.customPhotoWidth,
            customHeight = config.customPhotoHeight,
        ) { sensorId, formatIndex, customWidth, customHeight, changed ->
            if (changed) {
                config.photoSensorId = sensorId
                if (formatIndex == FORMAT_CUSTOM && customWidth > 0 && customHeight > 0) {
                    val effectiveSize = imageQualityManager.clampCustomSize(
                        customWidth,
                        customHeight,
                        imageQualityManager.getMaxResolution(cameraSelector)
                    )
                    config.customPhotoWidth = effectiveSize.width
                    config.customPhotoHeight = effectiveSize.height
                } else {
                    config.customPhotoWidth = 0
                    config.customPhotoHeight = 0
                    mediaSizeStore.storeSize(true, isFrontCameraInUse(), formatIndex.coerceAtLeast(0))
                }
                currentRecording?.stop()
                startCamera()
            }
        }
    }

    private fun showVideoQualityFpsDialog() {
        val qualities = videoQualityManager.getSupportedQualities(cameraSelector)
        val selectedQuality = videoQualityManager.getUserSelectedQuality(cameraSelector)
        val supportedFpsByQuality = qualities.associateWith { quality ->
            videoQualityManager.getSupportedFps(cameraSelector, quality)
        }

        listener.showVideoQualityFpsDialog(
            selectedQuality = selectedQuality,
            qualities = qualities,
            selectedFps = config.videoFps,
            supportedFpsByQuality = supportedFpsByQuality,
        ) { quality, fps, changed ->
            if (changed) {
                mediaSizeStore.storeSize(false, isFrontCameraInUse(), qualities.indexOf(quality))
                config.videoFps = fps
                currentRecording?.stop()
                startCamera()
            }
        }
    }

    override fun toggleFrontBackCamera() {
        val newCameraSelector = if (isFrontCameraInUse()) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }

        cameraSelector = newCameraSelector
        config.lastUsedCameraLens = newCameraSelector.toLensFacing()
        startCamera(switching = true)
    }

    override fun handleFlashlightClick() {
        if (isPhotoCapture) {
            listener.showFlashOptions(true)
        } else {
            toggleFlashlight()
        }
    }

    private fun toggleFlashlight() {
        val newFlashMode = if (isPhotoCapture) {
            when (flashMode) {
                FLASH_MODE_OFF -> FLASH_MODE_ON
                FLASH_MODE_ON -> FLASH_MODE_AUTO
                else -> FLASH_MODE_OFF
            }
        } else {
            when (flashMode) {
                FLASH_MODE_OFF -> FLASH_MODE_ON
                else -> FLASH_MODE_OFF
            }
        }
        setFlashlightState(newFlashMode.toAppFlashMode())
    }

    override fun setFlashlightState(state: Int) {
        var flashState = state
        if (isPhotoCapture) {
            camera?.cameraControl?.enableTorch(flashState == FLASH_ALWAYS_ON)
        } else {
            camera?.cameraControl?.enableTorch(flashState == FLASH_ON || flashState == FLASH_ALWAYS_ON)
            // reset to the FLASH_ON for video capture
            if (flashState == FLASH_ALWAYS_ON) {
                flashState = FLASH_ON
            }
        }
        val newFlashMode = flashState.toCameraXFlashMode()
        flashMode = newFlashMode
        imageCapture?.flashMode = newFlashMode

        config.flashlightState = flashState
        listener.onChangeFlashMode(flashState)
    }

    override fun tryTakePicture() {
        if (imageCapture == null) {
            activity.toast(R.string.camera_open_error)
            return
        }

        if (isPhotoCapture && config.photoEnhancementMode == ENHANCEMENT_NIGHT_FUSION) {
            captureFusionBurst()
            return
        }

        val imageCapture = imageCapture

        val metadata = Metadata().apply {
            isReversedHorizontal = isFrontCameraInUse() && config.flipPhotos
            if (config.savePhotoVideoLocation) {
                location = simpleLocationManager?.getLocation()
            }
        }

        val mediaOutput = mediaOutputHelper.getImageMediaOutput()
        imageCapture!!.takePicture(mainExecutor, object : OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                listener.shutterAnimation()
                playShutterSoundIfEnabled()
                ensureBackgroundThread {
                    image.use {
                        if (mediaOutput is MediaOutput.BitmapOutput) {
                            val imageBytes = ImageUtil.jpegImageToJpegByteArray(image)
                            val bitmap = BitmapUtils.makeBitmap(imageBytes)
                            activity.runOnUiThread {
                                listener.onPhotoCaptureEnd()
                                if (bitmap != null) {
                                    listener.onImageCaptured(bitmap)
                                } else {
                                    cameraErrorHandler.handleImageCaptureError(ERROR_CAPTURE_FAILED)
                                }
                            }
                        } else {
                            ImageSaver.saveImage(
                                contentResolver = contentResolver,
                                image = image,
                                mediaOutput = mediaOutput,
                                metadata = metadata,
                                jpegQuality = config.photoQuality,
                                saveExifAttributes = config.savePhotoMetadata,
                                onImageSaved = { savedUri ->
                                    activity.runOnUiThread {
                                        listener.onPhotoCaptureEnd()
                                        listener.onMediaSaved(savedUri)
                                    }
                                },
                                onError = ::handleImageCaptureError
                            )
                        }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                handleImageCaptureError(exception)
            }
        })
    }

    private fun handleImageCaptureError(exception: ImageCaptureException) {
        listener.onPhotoCaptureEnd()
        cameraErrorHandler.handleImageCaptureError(exception.imageCaptureError)
    }

    private fun captureFusionBurst() {
        if (isFusionCaptureInProgress) {
            return
        }

        val imageCapture = imageCapture ?: return
        isFusionCaptureInProgress = true
        listener.shutterAnimation()
        playShutterSoundIfEnabled()

        val metadata = Metadata().apply {
            isReversedHorizontal = isFrontCameraInUse() && config.flipPhotos
            if (config.savePhotoVideoLocation) {
                location = simpleLocationManager?.getLocation()
            }
        }
        val mediaOutput = mediaOutputHelper.getImageMediaOutput()
        val frames = mutableListOf<ByteArray>()
        captureFusionFrame(imageCapture, frames) {
            finishFusionCapture(frames, mediaOutput, metadata)
        }
    }

    private fun captureFusionFrame(
        imageCapture: ImageCapture,
        frames: MutableList<ByteArray>,
        onFinished: () -> Unit,
    ) {
        imageCapture.takePicture(mainExecutor, object : OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                image.use {
                    frames.add(ImageUtil.jpegImageToJpegByteArray(image))
                }
                if (frames.size < FUSION_FRAME_COUNT) {
                    captureFusionFrame(imageCapture, frames, onFinished)
                } else {
                    onFinished()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                onFinished()
            }
        })
    }

    private fun finishFusionCapture(
        frames: List<ByteArray>,
        mediaOutput: MediaOutput.ImageCaptureOutput,
        metadata: Metadata,
    ) {
        if (frames.size < MIN_FUSION_FRAMES) {
            activity.runOnUiThread {
                endFusionCapture()
                cameraErrorHandler.handleImageCaptureError(ERROR_CAPTURE_FAILED)
            }
            return
        }

        fusionExecutor.execute {
            val fusedBitmap = NightFusionProcessor.fuse(frames, FUSION_MAX_WORKING_PIXELS)
            if (fusedBitmap == null) {
                activity.runOnUiThread {
                    endFusionCapture()
                    cameraErrorHandler.handleImageCaptureError(ERROR_CAPTURE_FAILED)
                }
                return@execute
            }

            if (mediaOutput is MediaOutput.BitmapOutput) {
                activity.runOnUiThread {
                    endFusionCapture()
                    listener.onImageCaptured(fusedBitmap)
                }
            } else {
                FusedImageSaver.save(
                    contentResolver = contentResolver,
                    bitmap = fusedBitmap,
                    mediaOutput = mediaOutput,
                    metadata = metadata,
                    jpegQuality = config.photoQuality,
                    saveExifAttributes = config.savePhotoMetadata,
                    onImageSaved = { savedUri ->
                        activity.runOnUiThread {
                            endFusionCapture()
                            listener.onMediaSaved(savedUri)
                        }
                    },
                    onError = { exception ->
                        activity.runOnUiThread {
                            endFusionCapture()
                            cameraErrorHandler.handleImageCaptureError(exception.imageCaptureError)
                        }
                    },
                )
            }
        }
    }

    private fun endFusionCapture() {
        isFusionCaptureInProgress = false
        listener.onPhotoCaptureEnd()
    }

    override fun initPhotoMode() {
        debounceChangeCameraMode(photoModeRunnable)
    }

    override fun initVideoMode() {
        debounceChangeCameraMode(videoModeRunnable)
    }

    private fun debounceChangeCameraMode(cameraModeRunnable: Runnable) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastCameraStartTime > CAMERA_MODE_SWITCH_WAIT_TIME) {
            cameraModeRunnable.run()
        } else {
            cameraHandler.removeCallbacks(photoModeRunnable)
            cameraHandler.removeCallbacks(videoModeRunnable)
            cameraHandler.postDelayed(cameraModeRunnable, CAMERA_MODE_SWITCH_WAIT_TIME)
        }
        lastCameraStartTime = currentTime
    }

    override fun toggleRecording() {
        if (currentRecording == null || recordingState is VideoRecordEvent.Finalize) {
            if (config.isSoundEnabled) {
                mediaSoundHelper.playStartVideoRecordingSound(onPlayComplete = {
                    startRecording()
                })
                listener.onVideoRecordingStarted()
            } else {
                startRecording()
            }
        } else {
            currentRecording?.stop()
            currentRecording = null
        }
    }

    @SuppressLint("MissingPermission", "NewApi")
    private fun startRecording() {
        if (videoCapture == null) {
            activity.toast(R.string.camera_open_error)
            return
        }

        val videoCapture = videoCapture

        val recording = when (val mediaOutput = mediaOutputHelper.getVideoMediaOutput()) {
            is MediaOutput.FileDescriptorMediaOutput -> {
                FileDescriptorOutputOptions.Builder(mediaOutput.fileDescriptor).apply {
                    if (config.savePhotoVideoLocation) {
                        setLocation(simpleLocationManager?.getLocation())
                    }
                }.build().let { videoCapture!!.output.prepareRecording(activity, it) }
            }

            is MediaOutput.FileMediaOutput -> {
                FileOutputOptions.Builder(mediaOutput.file).apply {
                    if (config.savePhotoVideoLocation) {
                        setLocation(simpleLocationManager?.getLocation())
                    }
                }.build().let { videoCapture!!.output.prepareRecording(activity, it) }
            }

            is MediaOutput.MediaStoreOutput -> {
                MediaStoreOutputOptions.Builder(contentResolver, mediaOutput.contentUri).apply {
                    setContentValues(mediaOutput.contentValues)
                    if (config.savePhotoVideoLocation) {
                        setLocation(simpleLocationManager?.getLocation())
                    }
                }.build().let { videoCapture!!.output.prepareRecording(activity, it) }
            }
        }

        currentRecording = recording.withAudioEnabled()
            .start(mainExecutor) { recordEvent ->
                recordingState = recordEvent
                when (recordEvent) {
                    is VideoRecordEvent.Start -> {
                        listener.onVideoRecordingStarted()
                    }

                    is VideoRecordEvent.Status -> {
                        listener.onVideoDurationChanged(recordEvent.recordingStats.recordedDurationNanos)
                    }

                    is VideoRecordEvent.Finalize -> {
                        playStopVideoRecordingSoundIfEnabled()
                        listener.onVideoRecordingStopped()
                        if (recordEvent.hasError()) {
                            cameraErrorHandler.handleVideoRecordingError(recordEvent.error)
                        } else {
                            listener.onMediaSaved(recordEvent.outputResults.outputUri)
                        }
                    }
                }
            }
    }

    private fun playShutterSoundIfEnabled() {
        if (config.isSoundEnabled) {
            mediaSoundHelper.playShutterSound()
        }
    }

    private fun playStopVideoRecordingSoundIfEnabled() {
        if (config.isSoundEnabled) {
            mediaSoundHelper.playStopVideoRecordingSound()
        }
    }
}
