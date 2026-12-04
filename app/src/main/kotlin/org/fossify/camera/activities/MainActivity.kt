package org.fossify.camera.activities

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.provider.MediaStore
import android.view.*
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.view.*
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.transition.*
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestOptions
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import io.github.g00fy2.quickie.QRResult
import io.github.g00fy2.quickie.ScanCustomCode
import io.github.g00fy2.quickie.config.BarcodeFormat
import io.github.g00fy2.quickie.config.ScannerConfig
import org.fossify.camera.BuildConfig
import org.fossify.camera.R
import org.fossify.camera.databinding.ActivityMainBinding
import org.fossify.camera.extensions.config
import org.fossify.camera.extensions.fadeIn
import org.fossify.camera.extensions.fadeOut
import org.fossify.camera.extensions.setShadowIcon
import org.fossify.camera.extensions.toFlashModeId
import org.fossify.camera.helpers.*
import org.fossify.camera.implementations.CameraXInitializer
import org.fossify.camera.implementations.CameraXPreviewListener
import org.fossify.camera.interfaces.MyPreview
import org.fossify.camera.models.PhotoSensor
import org.fossify.camera.models.ResolutionOption
import org.fossify.camera.models.VideoQuality
import org.fossify.camera.models.TimerMode
import org.fossify.camera.views.FocusCircleView
import org.fossify.camera.views.LevelIndicatorView
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : SimpleActivity(), PhotoProcessor.MediaSavedListener, CameraXPreviewListener {
    private companion object {
        private const val ANIMATION_DURATION = 500L
        private const val PHOTO_MODE_INDEX = 1
        private const val VIDEO_MODE_INDEX = 0
        private const val SCAN_MODE_INDEX = 2
        private const val MIN_SWIPE_DISTANCE_X = 100
        private const val TIMER_2_SECONDS = 2001
        private const val SWITCH_CAMERA_ROTATION_ANGLE = 180f
        private const val BARCODE_URL_PREFIX_HTTP = "http://"
        private const val BARCODE_URL_PREFIX_HTTPS = "https://"
        private const val UNSUPPORTED_OPTION_ALPHA = 0.4f
        private const val SHAKE_TOLERANCE_DEGREES = 1f
        private const val FORMAT_MAX = -2
        private const val FORMAT_CUSTOM = -1
        private const val MIN_CUSTOM_DIMENSION = 1
        private val SHUTTER_DEFAULT_COLOR = Color.WHITE
        private val SHUTTER_LEVEL_GREEN_COLOR = Color.rgb(76, 217, 100)
    }

    private val binding by viewBinding(ActivityMainBinding::inflate)

    private lateinit var defaultScene: Scene
    private lateinit var flashModeScene: Scene
    private lateinit var timerScene: Scene
    private lateinit var mOrientationEventListener: OrientationEventListener
    private lateinit var mFocusCircleView: FocusCircleView
    private var mLevelIndicatorView: LevelIndicatorView? = null
    private var mLevelSensorManager: LevelSensorManager? = null
    private var mIsShutterTintedGreen = false
    private lateinit var mediaSoundHelper: MediaSoundHelper
    private var mPreview: MyPreview? = null
    private var mediaSizeToggleGroup: MaterialButtonToggleGroup? = null
    private var mPreviewUri: Uri? = null
    private var mIsHardwareShutterHandled = false
    private var mLastHandledOrientation = 0
    private var mLastPhotoOrientationDegrees = 0
    private var mLevelStableSinceMillis = 0L
    private var mLastStablePitch = 0f
    private var mLastStableRoll = 0f
    private var countDownTimer: CountDownTimer? = null
    private var mOriginalBrightness: Float? = null
    private var mActiveBarcodeDialogText: String? = null

    private val barcodeScannerLauncher = registerForActivityResult(ScanCustomCode()) { result ->
        handleBarcodeScanResult(result)
    }

    private val tabSelectedListener = object : TabSelectedListener {
        override fun onTabSelected(tab: TabLayout.Tab) {
            if (tab.position == SCAN_MODE_INDEX) {
                launchBarcodeScanner()
                return
            }

            handlePermission(PERMISSION_RECORD_AUDIO) {
                if (it) {
                    when (tab.position) {
                        VIDEO_MODE_INDEX -> mPreview?.initVideoMode()
                        PHOTO_MODE_INDEX -> mPreview?.initPhotoMode()
                        else -> throw IllegalStateException("Unsupported tab position ${tab.position}")
                    }
                } else {
                    toast(org.fossify.commons.R.string.no_audio_permissions)
                    selectPhotoTab()
                    if (isVideoCaptureIntent()) {
                        finish()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        useDynamicTheme = false
        super.onCreate(savedInstanceState)
        appLaunched(BuildConfig.APPLICATION_ID)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        initVariables()
        tryInitCamera()
        supportActionBar?.hide()
        setupOrientationEventListener()

        val windowInsetsController = ViewCompat.getWindowInsetsController(window.decorView)
        windowInsetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController?.hide(WindowInsetsCompat.Type.statusBars())

        if (isOreoMr1Plus()) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_FULLSCREEN
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasStorageAndCameraPermissions()) {
            val isInPhotoMode = isInPhotoMode()
            setupPreviewImage(isInPhotoMode)
            mFocusCircleView.setStrokeColor(getProperPrimaryColor())
            toggleActionButtons(enabled = true)
            mOrientationEventListener.enable()
            updateLevelIndicatorState()
            updateScanTabVisibility()
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mOriginalBrightness = window.updateBrightness(config.maxBrightness, mOriginalBrightness)
        ensureTransparentNavigationBar()
        if (ViewCompat.getWindowInsetsController(window.decorView) == null) {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onPause() {
        super.onPause()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!isAskingPermissions) {
            cancelTimer()
        }

        if (!hasStorageAndCameraPermissions() || isAskingPermissions) {
            return
        }

        mOrientationEventListener.disable()
        mLevelSensorManager?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        mPreview = null
        mLevelSensorManager?.stop()
        mediaSoundHelper.release()
    }

    override fun onBackPressedCompat(): Boolean {
        return if (!closeOptions()) {
            false
        } else {
            true
        }
    }

    private fun selectPhotoTab(triggerListener: Boolean = false) {
        if (!triggerListener) {
            removeTabListener()
        }

        binding.cameraModeTab.getTabAt(PHOTO_MODE_INDEX)?.select()
        setTabListener()
    }

    private fun selectVideoTab(triggerListener: Boolean = false) {
        if (!triggerListener) {
            removeTabListener()
        }
        binding.cameraModeTab.getTabAt(VIDEO_MODE_INDEX)?.select()
        setTabListener()
    }

    private fun selectScanTab(triggerListener: Boolean = false) {
        if (!triggerListener) {
            removeTabListener()
        }
        binding.cameraModeTab.getTabAt(SCAN_MODE_INDEX)?.select()
        setTabListener()
    }

    private fun setTabListener() {
        binding.cameraModeTab.addOnTabSelectedListener(tabSelectedListener)
    }

    private fun removeTabListener() {
        binding.cameraModeTab.removeOnTabSelectedListener(tabSelectedListener)
    }

    private fun ensureTransparentNavigationBar() {
        window.navigationBarColor = ContextCompat.getColor(this, android.R.color.transparent)
    }

    private fun initVariables() {
        mIsHardwareShutterHandled = false
        mediaSoundHelper = MediaSoundHelper(this)
        mediaSoundHelper.loadSounds()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return if (keyCode == KeyEvent.KEYCODE_CAMERA && !mIsHardwareShutterHandled) {
            mIsHardwareShutterHandled = true
            shutterPressed()
            true
        } else if (!mIsHardwareShutterHandled && config.volumeButtonsAsShutter && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            mIsHardwareShutterHandled = true
            shutterPressed()
            true
        } else {
            super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            mIsHardwareShutterHandled = false
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun hideIntentButtons() = binding.apply {
        cameraModeHolder.beGone()
        layoutTop.settings.beGone()
        lastPhotoVideoPreview.beInvisible()
    }

    private fun tryInitCamera() {
        handlePermission(PERMISSION_CAMERA) { grantedCameraPermission ->
            if (grantedCameraPermission) {
                handleStoragePermission {
                    val isInPhotoMode = isInPhotoMode()
                    if (isInPhotoMode) {
                        initializeCamera(true)
                    } else {
                        handlePermission(PERMISSION_RECORD_AUDIO) { grantedRecordAudioPermission ->
                            if (grantedRecordAudioPermission) {
                                initializeCamera(false)
                            } else {
                                toast(org.fossify.commons.R.string.no_audio_permissions)
                                if (isThirdPartyIntent()) {
                                    finish()
                                } else {
                                    // re-initialize in photo mode
                                    config.initPhotoMode = true
                                    tryInitCamera()
                                }
                            }
                        }
                    }
                }
            } else {
                toast(org.fossify.commons.R.string.no_camera_permissions)
                finish()
            }
        }
    }

    private fun isInPhotoMode(): Boolean {
        return mPreview?.isInPhotoMode() ?: if (isVideoCaptureIntent()) {
            false
        } else if (isImageCaptureIntent()) {
            true
        } else {
            config.initPhotoMode
        }
    }

    private fun handleStoragePermission(callback: (granted: Boolean) -> Unit) {
        if (isTiramisuPlus()) {
            val mediaPermissionIds =
                mutableListOf(PERMISSION_READ_MEDIA_IMAGES, PERMISSION_READ_MEDIA_VIDEO)
            if (isUpsideDownCakePlus()) {
                mediaPermissionIds.add(PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED)
            }

            handlePartialMediaPermissions(permissionIds = mediaPermissionIds, callback = callback)
        } else {
            handlePermission(PERMISSION_WRITE_STORAGE, callback)
        }
    }

    private fun isThirdPartyIntent() = isVideoCaptureIntent() || isImageCaptureIntent()

    private fun isImageCaptureIntent(): Boolean =
        intent?.action == MediaStore.ACTION_IMAGE_CAPTURE || intent?.action == MediaStore.ACTION_IMAGE_CAPTURE_SECURE

    private fun isVideoCaptureIntent(): Boolean = intent?.action == MediaStore.ACTION_VIDEO_CAPTURE

    private fun createToggleGroup(): MaterialButtonToggleGroup {
        return MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun initializeCamera(isInPhotoMode: Boolean) {
        setContentView(binding.root)
        initButtons()
        initModeSwitcher()
        binding.apply {
            defaultScene = Scene(topOptions, layoutTop.defaultIcons)
            flashModeScene = Scene(topOptions, layoutFlash.flashToggleGroup)
            timerScene = Scene(topOptions, layoutTimer.timerToggleGroup)
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.viewHolder) { _, windowInsets ->
            val safeInsetBottom = windowInsets.displayCutout?.safeInsetBottom ?: 0
            val safeInsetTop = windowInsets.displayCutout?.safeInsetTop ?: 0

            binding.topOptions.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = safeInsetTop
            }

            val systemBarsInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val marginBottom = systemBarsInsets.bottom +
                    resources.getDimensionPixelSize(org.fossify.commons.R.dimen.bigger_margin)

            binding.shutter.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = marginBottom
            }

            WindowInsetsCompat.CONSUMED
        }

        if (isInPhotoMode) {
            selectPhotoTab()
        } else {
            selectVideoTab()
        }

        val outputUri = intent.extras?.get(MediaStore.EXTRA_OUTPUT) as? Uri
        val isThirdPartyIntent = isThirdPartyIntent()
        mPreview = CameraXInitializer(this).createCameraXPreview(
            binding.previewView,
            listener = this,
            mediaSoundHelper = mediaSoundHelper,
            outputUri = outputUri,
            isThirdPartyIntent = isThirdPartyIntent,
            initInPhotoMode = isInPhotoMode,
        )

        mFocusCircleView = FocusCircleView(this).apply {
            id = View.generateViewId()
        }
        binding.viewHolder.addView(mFocusCircleView)

        mLevelSensorManager = LevelSensorManager(
            this,
            photoOrientationDegrees = {
                when (binding.previewView.display?.rotation) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> -90
                    else -> mLastPhotoOrientationDegrees
                }
            },
            onOrientationChanged = { pitch, roll ->
                mLevelIndicatorView?.onOrientationChanged(pitch, roll)
                updateShutterLevelTint()
                handleLevelAutoCapture(pitch, roll)
            },
        )
        mLevelIndicatorView = binding.levelIndicator

        setupPreviewImage(true)
        initFlashModeTransitionNames()
        initTimerModeTransitionNames()

        if (isThirdPartyIntent) {
            hideIntentButtons()
        }
    }

    private fun initFlashModeTransitionNames() = binding.layoutFlash.apply {
        val baseName = getString(R.string.toggle_flash)
        flashAuto.transitionName = "$baseName$FLASH_AUTO"
        flashOff.transitionName = "$baseName$FLASH_OFF"
        flashOn.transitionName = "$baseName$FLASH_ON"
        flashAlwaysOn.transitionName = "$baseName$FLASH_ALWAYS_ON"
    }

    private fun initTimerModeTransitionNames() = binding.layoutTimer.apply {
        val baseName = getString(R.string.toggle_timer)
        timerOff.transitionName = "$baseName${TimerMode.OFF.name}"
        timer3s.transitionName = "$baseName${TimerMode.TIMER_3.name}"
        timer5s.transitionName = "$baseName${TimerMode.TIMER_5.name}"
        timer10S.transitionName = "$baseName${TimerMode.TIMER_10.name}"
    }

    private fun initButtons() = binding.apply {
        timerText.setFactory { layoutInflater.inflate(R.layout.timer_text, null) }
        toggleCamera.setOnClickListener {
            animateCameraToggle()
            mPreview!!.toggleFrontBackCamera()
        }

        lastPhotoVideoPreview.setOnClickListener { showLastMediaPreview() }

        layoutTop.apply {
            toggleFlash.setOnClickListener { mPreview!!.handleFlashlightClick() }
            toggleTimer.setOnClickListener {
                val transitionSet = createTransition()
                TransitionManager.go(timerScene, transitionSet)
                layoutTimer.timerToggleGroup.beVisible()
                layoutTimer.timerToggleGroup.check(config.timerMode.getTimerModeResId())
                layoutTimer.timerToggleGroup.children.forEach { setButtonColors(it as MaterialButton) }
            }

            settings.setShadowIcon(R.drawable.ic_settings_vector)
            settings.setOnClickListener { launchSettings() }
            changeResolution.setOnClickListener { mPreview?.showChangeResolution() }
            enhancements.setOnClickListener { mPreview?.showEnhancementOptions() }
        }

        shutter.setOnClickListener { shutterPressed() }

        layoutFlash.apply {
            flashOn.setShadowIcon(R.drawable.ic_flash_on_vector)
            flashOn.setOnClickListener { selectFlashMode(FLASH_ON) }

            flashOff.setShadowIcon(R.drawable.ic_flash_off_vector)
            flashOff.setOnClickListener { selectFlashMode(FLASH_OFF) }

            flashAuto.setShadowIcon(R.drawable.ic_flash_auto_vector)
            flashAuto.setOnClickListener { selectFlashMode(FLASH_AUTO) }

            flashAlwaysOn.setShadowIcon(R.drawable.ic_flashlight_vector)
            flashAlwaysOn.setOnClickListener { selectFlashMode(FLASH_ALWAYS_ON) }
        }

        layoutTimer.apply {
            timerOff.setShadowIcon(R.drawable.ic_timer_off_vector)
            timerOff.setOnClickListener { selectTimerMode(TimerMode.OFF) }

            timer3s.setShadowIcon(R.drawable.ic_timer_3_vector)
            timer3s.setOnClickListener { selectTimerMode(TimerMode.TIMER_3) }

            timer5s.setShadowIcon(R.drawable.ic_timer_5_vector)
            timer5s.setOnClickListener { selectTimerMode(TimerMode.TIMER_5) }

            timer10S.setShadowIcon(R.drawable.ic_timer_10_vector)
            timer10S.setOnClickListener { selectTimerMode(TimerMode.TIMER_10) }
        }

        setTimerModeIcon(config.timerMode)
    }

    private fun animateCameraToggle() {
        ObjectAnimator.ofFloat(binding.toggleCamera, "rotation", 0f, SWITCH_CAMERA_ROTATION_ANGLE)
            .apply {
                duration = ANIMATION_DURATION
                interpolator = FastOutSlowInInterpolator()
                start()
            }
    }

    private fun selectTimerMode(timerMode: TimerMode) {
        config.timerMode = timerMode
        setTimerModeIcon(timerMode)
        closeOptions()
    }

    private fun setTimerModeIcon(timerMode: TimerMode) = binding.layoutTop.toggleTimer.apply {
        setShadowIcon(timerMode.getTimerModeDrawableRes())
        transitionName = "${getString(R.string.toggle_timer)}${timerMode.name}"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initModeSwitcher() {
        val gestureDetector = GestureDetectorCompat(this, object : GestureDetectorListener() {
            override fun onDown(e: MotionEvent): Boolean {
                // we have to return true here so ACTION_UP (and onFling) can be dispatched
                return true
            }

            override fun onFling(
                event1: MotionEvent?,
                event2: MotionEvent?,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (event1 == null || event2 == null) {
                    return true
                }

                val deltaX = event1.x - event2.x
                val deltaXAbs = abs(deltaX)

                if (deltaXAbs >= MIN_SWIPE_DISTANCE_X) {
                    if (deltaX > 0) {
                        onSwipeLeft()
                    } else {
                        onSwipeRight()
                    }
                }

                return true
            }
        })

        binding.cameraModeTab.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
        }
    }

    private fun onSwipeLeft() {
        if (!isThirdPartyIntent() && binding.cameraModeHolder.isVisible()) {
            cycleMode(step = 1)
        }
    }

    private fun onSwipeRight() {
        if (!isThirdPartyIntent() && binding.cameraModeHolder.isVisible()) {
            cycleMode(step = -1)
        }
    }

    private fun cycleMode(step: Int) {
        val positions = getVisibleModePositions()
        val currentIndex = positions
            .indexOf(binding.cameraModeTab.selectedTabPosition)
            .takeIf { it != -1 } ?: return

        val nextPosition = positions[(currentIndex + step + positions.size) % positions.size]
        when (nextPosition) {
            VIDEO_MODE_INDEX -> selectVideoTab(triggerListener = true)
            PHOTO_MODE_INDEX -> selectPhotoTab(triggerListener = true)
            SCAN_MODE_INDEX -> selectScanTab(triggerListener = true)
        }
    }

    private fun getVisibleModePositions(): List<Int> = if (config.barcodeScanner) {
        listOf(VIDEO_MODE_INDEX, PHOTO_MODE_INDEX, SCAN_MODE_INDEX)
    } else {
        listOf(VIDEO_MODE_INDEX, PHOTO_MODE_INDEX)
    }

    private fun selectFlashMode(flashMode: Int) {
        closeOptions()
        mPreview?.setFlashlightState(flashMode)
    }


    private fun showLastMediaPreview() {
        if (mPreviewUri != null) {
            val path =
                applicationContext.getRealPathFromURI(mPreviewUri!!) ?: mPreviewUri!!.toString()
            openPathIntent(path, false, BuildConfig.APPLICATION_ID)
        }
    }

    private fun shutterPressed() {
        if (countDownTimer != null) {
            cancelTimer()
        } else if (isInPhotoMode()) {
            val timerMode = config.timerMode
            if (timerMode == TimerMode.OFF) {
                mPreview?.tryTakePicture()
            } else {
                scheduleTimer(timerMode)
            }
        } else {
            mPreview?.toggleRecording()
        }
    }

    private fun cancelTimer() {
        mediaSoundHelper.stopTimerCountdown2SecondsSound()
        countDownTimer?.cancel()
        countDownTimer = null
        resetViewsOnTimerFinish()
    }

    private fun launchSettings() {
        val intent = Intent(applicationContext, SettingsActivity::class.java)
        startActivity(intent)
    }

    override fun onInitPhotoMode() {
        binding.apply {
            shutter.setImageResource(R.drawable.ic_shutter_animated)
            layoutTop.toggleTimer.beVisible()
            layoutTop.toggleTimer.fadeIn()
        }
        updateShutterLevelTint()
        closeOptions()
        setupPreviewImage(true)
        selectPhotoTab()
    }

    override fun onInitVideoMode() {
        binding.apply {
            shutter.setImageResource(R.drawable.ic_video_rec_animated)
            layoutTop.toggleTimer.fadeOut()
            layoutTop.toggleTimer.beGone()
        }
        resetShutterLevelTint()
        closeOptions()
        setupPreviewImage(false)
        selectVideoTab()
    }

    private fun setupPreviewImage(isPhoto: Boolean) {
        val uri =
            if (isPhoto) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val lastMediaId = getLatestMediaId(uri)
        if (lastMediaId == 0L) {
            return
        }

        mPreviewUri = Uri.withAppendedPath(uri, lastMediaId.toString())

        loadLastTakenMedia(mPreviewUri)
    }

    private fun loadLastTakenMedia(uri: Uri?) {
        mPreviewUri = uri
        runOnUiThread {
            if (!isDestroyed) {
                val options = RequestOptions()
                    .circleCrop()
                    .diskCacheStrategy(DiskCacheStrategy.NONE)

                Glide.with(this)
                    .load(uri)
                    .apply(options)
                    .transition(DrawableTransitionOptions.withCrossFade())
                    .into(binding.lastPhotoVideoPreview)
            }
        }
    }

    private fun hasStorageAndCameraPermissions(): Boolean {
        return if (isInPhotoMode()) hasPhotoModePermissions() else hasVideoModePermissions()
    }

    private fun hasPhotoModePermissions(): Boolean {
        return if (isTiramisuPlus()) {
            var hasMediaPermission = hasPermission(PERMISSION_READ_MEDIA_IMAGES) || hasPermission(
                PERMISSION_READ_MEDIA_VIDEO
            )
            if (isUpsideDownCakePlus()) {
                hasMediaPermission =
                    hasMediaPermission || hasPermission(PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED)
            }
            hasMediaPermission && hasPermission(PERMISSION_CAMERA)
        } else {
            hasPermission(PERMISSION_WRITE_STORAGE) && hasPermission(PERMISSION_CAMERA)
        }
    }

    private fun hasVideoModePermissions(): Boolean {
        return if (isTiramisuPlus()) {
            var hasMediaPermission = hasPermission(PERMISSION_READ_MEDIA_VIDEO)
            if (isUpsideDownCakePlus()) {
                hasMediaPermission =
                    hasMediaPermission || hasPermission(PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED)
            }
            hasMediaPermission && hasPermission(PERMISSION_CAMERA) && hasPermission(
                PERMISSION_RECORD_AUDIO
            )
        } else {
            hasPermission(PERMISSION_WRITE_STORAGE) && hasPermission(PERMISSION_CAMERA) && hasPermission(
                PERMISSION_RECORD_AUDIO
            )
        }
    }

    private fun setupOrientationEventListener() {
        mOrientationEventListener = object : OrientationEventListener(
            this, SensorManager.SENSOR_DELAY_NORMAL
        ) {
            override fun onOrientationChanged(orientation: Int) {
                if (isDestroyed) {
                    mOrientationEventListener.disable()
                    return
                }

                val currOrient = when (orientation) {
                    in 75..134 -> ORIENT_LANDSCAPE_RIGHT
                    in 225..289 -> ORIENT_LANDSCAPE_LEFT
                    else -> ORIENT_PORTRAIT
                }

                if (currOrient != mLastHandledOrientation) {
                    val degrees = when (currOrient) {
                        ORIENT_LANDSCAPE_LEFT -> 90
                        ORIENT_LANDSCAPE_RIGHT -> -90
                        else -> 0
                    }

                    animateViews(degrees)
                    mLastHandledOrientation = currOrient
                    mLastPhotoOrientationDegrees = degrees
                }
            }
        }
    }

    private fun animateViews(degrees: Int) = binding.apply {
        val views = arrayOf(
            toggleCamera,
            layoutTop.toggleTimer,
            layoutTop.toggleFlash,
            layoutTop.enhancements,
            layoutTop.changeResolution,
            shutter,
            layoutTop.settings,
            lastPhotoVideoPreview,
            layoutTimer.timerOff,
            layoutTimer.timer3s,
            layoutTimer.timer5s,
            layoutTimer.timer10S,
            layoutFlash.flashOff,
            layoutFlash.flashAuto,
            layoutFlash.flashOn,
            layoutFlash.flashAlwaysOn
        )
        for (view in views) {
            rotate(view, degrees)
        }
        mediaSizeToggleGroup?.children?.forEach { child ->
            rotate(child, degrees)
        }
    }

    private fun rotate(view: View, degrees: Int) =
        view.animate().rotation(degrees.toFloat()).start()

    override fun setHasFrontAndBackCamera(hasFrontAndBack: Boolean) {
        binding.toggleCamera.beVisibleIf(hasFrontAndBack)
    }

    override fun setFlashAvailable(available: Boolean) {
        if (available) {
            binding.layoutTop.toggleFlash.beVisible()
        } else {
            binding.layoutTop.toggleFlash.beGone()
            mPreview?.setFlashlightState(FLASH_OFF)
        }
    }

    override fun onPhotoCaptureStart() {
        toggleActionButtons(enabled = false)
    }

    override fun onPhotoCaptureEnd() {
        toggleActionButtons(enabled = true)
    }

    private fun toggleActionButtons(enabled: Boolean) = binding.apply {
        runOnUiThread {
            shutter.isClickable = enabled
            previewView.isEnabled = enabled
            layoutTop.changeResolution.isEnabled = enabled
            toggleCamera.isClickable = enabled
            layoutTop.toggleFlash.isClickable = enabled
            layoutTop.enhancements.isClickable = enabled
        }
    }

    override fun shutterAnimation() {
        binding.shutterAnimation.alpha = 1.0f
        binding.shutterAnimation.animate().alpha(0f).setDuration(ANIMATION_DURATION).start()
    }

    override fun onMediaSaved(uri: Uri) {
        binding.layoutTop.changeResolution.isEnabled = true
        loadLastTakenMedia(uri)
        if (isImageCaptureIntent()) {
            Intent().apply {
                data = uri
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                setResult(RESULT_OK, this)
            }
            finish()
        } else if (isVideoCaptureIntent()) {
            Intent().apply {
                data = uri
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                setResult(RESULT_OK, this)
            }
            finish()
        }
    }

    override fun onImageCaptured(bitmap: Bitmap) {
        if (isImageCaptureIntent()) {
            Intent().apply {
                putExtra("data", bitmap)
                setResult(RESULT_OK, this)
            }
            finish()
        }
    }

    override fun onChangeFlashMode(flashMode: Int) {
        binding.layoutTop.apply {
            val flashDrawable = when (flashMode) {
                FLASH_OFF -> R.drawable.ic_flash_off_vector
                FLASH_ON -> R.drawable.ic_flash_on_vector
                FLASH_AUTO -> R.drawable.ic_flash_auto_vector
                else -> R.drawable.ic_flashlight_vector
            }
            toggleFlash.setShadowIcon(flashDrawable)
            toggleFlash.transitionName = "${getString(R.string.toggle_flash)}$flashMode"
        }
    }

    override fun onVideoRecordingStarted() {
        binding.apply {
            cameraModeHolder.beInvisible()
            videoRecCurrTimer.beVisible()

            toggleCamera.fadeOut()
            lastPhotoVideoPreview.fadeOut()

            layoutTop.changeResolution.isEnabled = false
            layoutTop.settings.isEnabled = false
            shutter.post {
                if (!isDestroyed) {
                    shutter.isSelected = true
                }
            }
        }
    }

    override fun onVideoRecordingStopped() {
        binding.apply {
            cameraModeHolder.beVisible()

            toggleCamera.fadeIn()
            lastPhotoVideoPreview.fadeIn()

            videoRecCurrTimer.text = 0.getFormattedDuration()
            videoRecCurrTimer.beGone()

            shutter.isSelected = false
            layoutTop.changeResolution.isEnabled = true
            layoutTop.settings.isEnabled = true
        }
    }

    override fun onVideoDurationChanged(durationNanos: Long) {
        val seconds = TimeUnit.NANOSECONDS.toSeconds(durationNanos).toInt()
        binding.videoRecCurrTimer.text = seconds.getFormattedDuration()
    }

    override fun onFocusCamera(xPos: Float, yPos: Float) {
        mFocusCircleView.drawFocusCircle(xPos, yPos)
    }

    override fun onPreviewSwipeLeft() {
        onSwipeLeft()
    }

    override fun onPreviewSwipeRight() {
        onSwipeRight()
    }

    override fun onTouchPreview() {
        closeOptions()
    }

    private fun closeOptions(): Boolean {
        binding.apply {
            if (mediaSizeToggleGroup?.isVisible() == true ||
                layoutFlash.flashToggleGroup.isVisible() || layoutTimer.timerToggleGroup.isVisible()
            ) {
                val transitionSet = createTransition()
                TransitionManager.go(defaultScene, transitionSet)
                mediaSizeToggleGroup?.beGone()
                layoutFlash.flashToggleGroup.beGone()
                layoutTimer.timerToggleGroup.beGone()
                layoutTop.defaultIcons.beVisible()
                return true
            }

            return false
        }
    }

    override fun displaySelectedResolution(resolutionOption: ResolutionOption) {
        binding.layoutTop.changeResolution.apply {
            text = null
            setShadowIcon(resolutionOption.imageDrawableResId)
            transitionName = "${resolutionOption.buttonViewId}"
        }
    }

    override fun displaySelectedVideoQuality(quality: VideoQuality, fps: Int?) {
        val label = if (fps != null) "${quality.label} · $fps" else quality.label
        binding.layoutTop.changeResolution.apply {
            icon = null
            isAllCaps = false
            text = label
            transitionName = "video_quality_$label"
        }
    }

    override fun showImageSizes(
        selectedResolution: ResolutionOption,
        resolutions: List<ResolutionOption>,
        isPhotoCapture: Boolean,
        isFrontCamera: Boolean,
        onSelect: (index: Int, changed: Boolean) -> Unit
    ) {
        binding.topOptions.removeView(mediaSizeToggleGroup)
        val mediaSizeToggleGroup = createToggleGroup().apply {
            mediaSizeToggleGroup = this
        }

        binding.topOptions.addView(mediaSizeToggleGroup)

        val onItemClick = { clickedViewId: Int ->
            closeOptions()
            val index = resolutions.indexOfFirst { it.buttonViewId == clickedViewId }
            onSelect.invoke(index, selectedResolution.buttonViewId != clickedViewId)
        }

        val currentDegrees = when (mLastHandledOrientation) {
            ORIENT_LANDSCAPE_LEFT -> 90
            ORIENT_LANDSCAPE_RIGHT -> -90
            else -> 0
        }

        resolutions.forEach {
            val button = createButton(it, onItemClick)
            button.rotation = currentDegrees.toFloat()
            mediaSizeToggleGroup.addView(button)
        }

        mediaSizeToggleGroup.check(selectedResolution.buttonViewId)

        val transitionSet = createTransition()
        val mediaSizeScene = Scene(binding.topOptions, mediaSizeToggleGroup)
        TransitionManager.go(mediaSizeScene, transitionSet)
        binding.layoutTop.defaultIcons.beGone()
        mediaSizeToggleGroup.beVisible()
        mediaSizeToggleGroup.children.map { it as MaterialButton }.forEach(::setButtonColors)
    }

    private fun createButton(
        resolutionOption: ResolutionOption,
        onClick: (clickedViewId: Int) -> Unit
    ): MaterialButton {
        val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
        }

        return (layoutInflater.inflate(R.layout.layout_button, null) as MaterialButton).apply {
            layoutParams = params
            setShadowIcon(resolutionOption.imageDrawableResId)
            id = resolutionOption.buttonViewId
            transitionName = "${resolutionOption.buttonViewId}"
            setOnClickListener {
                onClick.invoke(id)
            }
        }
    }

    override fun displaySelectedCustomPhotoResolution(width: Int, height: Int) {
        val label = "$width × $height"
        binding.layoutTop.changeResolution.apply {
            icon = null
            isAllCaps = false
            text = label
            transitionName = "photo_custom_$label"
        }
    }

    override fun showEnhancementOptions(
        modes: List<Pair<Int, String>>,
        selectedMode: Int,
        onSelect: (mode: Int) -> Unit,
    ) {
        runOnUiThread {
            if (modes.isEmpty()) {
                toast(R.string.no_enhancements)
                return@runOnUiThread
            }

            val entries = listOf(ENHANCEMENT_OFF to getString(R.string.enhancement_off)) + modes
            val labels = entries.map { (mode, label) ->
                if (mode == selectedMode) "✓ $label" else label
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.enhancements)
                .setItems(labels.toTypedArray()) { _, which ->
                    onSelect(entries[which].first)
                }
                .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                .show()
        }
    }

    override fun showPhotoQualityDialog(
        sensors: List<PhotoSensor>,
        selectedSensorId: String?,
        formatLabels: List<String>,
        maxFormatIndex: Int,
        selectedFormatIndex: Int,
        isCustomSelected: Boolean,
        customWidth: Int,
        customHeight: Int,
        onApply: (sensorId: String?, formatIndex: Int, customWidth: Int, customHeight: Int, changed: Boolean) -> Unit,
    ) {
        var pendingSensorId = selectedSensorId
        var pendingFormatIndex = if (isCustomSelected) FORMAT_CUSTOM else selectedFormatIndex
        var pendingCustomWidth = customWidth
        var pendingCustomHeight = customHeight
        val primaryColor = getProperPrimaryColor()
        val margin = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.medium_margin)
        val spacing = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.small_margin)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin, margin, 0)
        }

        val sensorButtons = linkedMapOf<String, MaterialButton>()
        if (sensors.size > 1) {
            val sensorRow = LinearLayout(this)
            sensors.forEach { sensor ->
                val button = createDialogOptionButton(sensorRow, sensor.label)
                sensorButtons[sensor.cameraId] = button
                sensorRow.addView(button)
            }
            container.addView(createDialogSectionLabel(getString(R.string.sensor), spacing))
            container.addView(sensorRow)
        }

        val formatEntries = buildList {
            if (maxFormatIndex >= 0) {
                add(getString(R.string.max_quality) to FORMAT_MAX)
            }
            formatLabels.forEachIndexed { index, label -> add(label to index) }
            add(getString(R.string.custom_resolution) to FORMAT_CUSTOM)
        }

        val formatButtons = linkedMapOf<Int, MaterialButton>()
        val formatRow = LinearLayout(this)
        formatEntries.forEach { (label, index) ->
            val button = createDialogOptionButton(formatRow, label)
            formatButtons[index] = button
            formatRow.addView(button)
        }
        container.addView(createDialogSectionLabel(getString(R.string.format), spacing))
        container.addView(formatRow)

        fun refreshStates() {
            val defaultSensorId = sensors.firstOrNull()?.cameraId
            sensorButtons.forEach { (cameraId, button) ->
                val isSelected = cameraId == (pendingSensorId ?: defaultSensorId)
                button.setTextColor(if (isSelected) primaryColor else Color.WHITE)
                button.strokeColor =
                    ColorStateList.valueOf(if (isSelected) primaryColor else Color.WHITE)
            }

            formatButtons.forEach { (index, button) ->
                val isSelected = index == pendingFormatIndex
                button.setTextColor(if (isSelected) primaryColor else Color.WHITE)
                button.strokeColor =
                    ColorStateList.valueOf(if (isSelected) primaryColor else Color.WHITE)
            }
        }

        sensorButtons.forEach { (cameraId, button) ->
            button.setOnClickListener {
                pendingSensorId = cameraId
                refreshStates()
            }
        }

        formatButtons.forEach { (index, button) ->
            button.setOnClickListener {
                if (index == FORMAT_CUSTOM) {
                    val previousFormatIndex = pendingFormatIndex
                    showCustomResolutionDialog(
                        width = pendingCustomWidth,
                        height = pendingCustomHeight,
                        onConfirm = { width, height ->
                            pendingFormatIndex = FORMAT_CUSTOM
                            pendingCustomWidth = width
                            pendingCustomHeight = height
                            refreshStates()
                        },
                        onCancel = {
                            pendingFormatIndex = previousFormatIndex
                            refreshStates()
                        },
                    )
                } else {
                    pendingFormatIndex = index
                }
                refreshStates()
            }
        }

        refreshStates()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.photo_quality)
            .setView(container)
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                val pendingFormatKey = if (pendingFormatIndex == FORMAT_MAX) {
                    maxFormatIndex
                } else {
                    pendingFormatIndex
                }
                val selectedFormatKey = if (isCustomSelected) FORMAT_CUSTOM else selectedFormatIndex
                val changed = pendingSensorId != selectedSensorId ||
                        pendingFormatKey != selectedFormatKey ||
                        (pendingFormatIndex == FORMAT_CUSTOM &&
                                (pendingCustomWidth != customWidth || pendingCustomHeight != customHeight))
                onApply(
                    pendingSensorId,
                    pendingFormatKey,
                    pendingCustomWidth,
                    pendingCustomHeight,
                    changed
                )
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    private fun showCustomResolutionDialog(
        width: Int,
        height: Int,
        onConfirm: (Int, Int) -> Unit,
        onCancel: () -> Unit,
    ) {
        val margin = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.medium_margin)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin, margin, 0)
        }

        val widthInput = EditText(this).apply {
            hint = getString(R.string.photo_width)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(width.takeIf { it > 0 }?.toString().orEmpty())
        }
        val heightInput = EditText(this).apply {
            hint = getString(R.string.photo_height)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(height.takeIf { it > 0 }?.toString().orEmpty())
        }
        container.addView(widthInput)
        container.addView(heightInput)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.custom_resolution)
            .setView(container)
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                val parsedWidth = widthInput.text.toString().toIntOrNull()
                val parsedHeight = heightInput.text.toString().toIntOrNull()
                if (parsedWidth == null || parsedHeight == null ||
                    parsedWidth < MIN_CUSTOM_DIMENSION || parsedHeight < MIN_CUSTOM_DIMENSION
                ) {
                    toast(R.string.invalid_resolution)
                    onCancel()
                } else {
                    onConfirm(parsedWidth, parsedHeight)
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel) { _, _ -> onCancel() }
            .show()
    }

    override fun showVideoQualityFpsDialog(
        selectedQuality: VideoQuality,
        qualities: List<VideoQuality>,
        selectedFps: Int,
        supportedFpsByQuality: Map<VideoQuality, Set<Int>>,
        onApply: (quality: VideoQuality, fps: Int, changed: Boolean) -> Unit,
    ) {
        var pendingQuality = selectedQuality
        var pendingFps = selectedFps
        val primaryColor = getProperPrimaryColor()
        val margin = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.medium_margin)
        val spacing = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.small_margin)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin, margin, 0)
        }

        val qualityButtons = linkedMapOf<VideoQuality, MaterialButton>()
        val qualityRow = LinearLayout(this)
        qualities.forEach { quality ->
            val button = createDialogOptionButton(qualityRow, quality.label)
            qualityButtons[quality] = button
            qualityRow.addView(button)
        }
        container.addView(createDialogSectionLabel(getString(R.string.quality), spacing))
        container.addView(qualityRow)

        val fpsButtons = linkedMapOf<Int, MaterialButton>()
        val fpsRow = LinearLayout(this)
        VideoQualityManager.FPS_OPTIONS.forEach { fps ->
            val button = createDialogOptionButton(fpsRow, "$fps")
            fpsButtons[fps] = button
            fpsRow.addView(button)
        }
        container.addView(createDialogSectionLabel(getString(R.string.frame_rate), spacing))
        container.addView(fpsRow)

        fun refreshStates() {
            qualityButtons.forEach { (quality, button) ->
                val isSelected = quality == pendingQuality
                button.setTextColor(if (isSelected) primaryColor else Color.WHITE)
                button.strokeColor = ColorStateList.valueOf(if (isSelected) primaryColor else Color.WHITE)
            }

            val supportedFps = supportedFpsByQuality[pendingQuality].orEmpty()
            fpsButtons.forEach { (fps, button) ->
                val isSelected = fps == pendingFps
                button.setTextColor(if (isSelected) primaryColor else Color.WHITE)
                button.strokeColor = ColorStateList.valueOf(if (isSelected) primaryColor else Color.WHITE)
                button.alpha = if (fps in supportedFps) 1f else UNSUPPORTED_OPTION_ALPHA
            }
        }

        qualityButtons.forEach { (quality, button) ->
            button.setOnClickListener {
                pendingQuality = quality
                val supported = supportedFpsByQuality[quality].orEmpty()
                if (pendingFps !in supported) {
                    pendingFps = supported.filter { it <= pendingFps }.maxOrNull()
                        ?: VideoQualityManager.FPS_OPTIONS.last()
                }
                refreshStates()
            }
        }

        fpsButtons.forEach { (fps, button) ->
            button.setOnClickListener {
                pendingFps = fps
                val isSupported = fps in supportedFpsByQuality[pendingQuality].orEmpty()
                if (!isSupported) {
                    pendingQuality = qualities.firstOrNull { fps in supportedFpsByQuality[it].orEmpty() }
                        ?: pendingQuality
                }
                refreshStates()
            }
        }

        refreshStates()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.video_quality_and_frame_rate)
            .setView(container)
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                val changed = pendingQuality != selectedQuality || pendingFps != selectedFps
                onApply(pendingQuality, pendingFps, changed)
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    private fun createDialogOptionButton(parent: LinearLayout, text: String): MaterialButton {
        return (layoutInflater.inflate(R.layout.view_dialog_option_button, parent, false) as MaterialButton)
            .apply {
                this.text = text
            }
    }

    private fun createDialogSectionLabel(text: String, bottomPadding: Int): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, bottomPadding)
        }
    }

    private fun createTransition(): Transition {
        val fadeTransition = Fade()
        return TransitionSet().apply {
            addTransition(fadeTransition)
            this.duration = resources.getInteger(R.integer.icon_anim_duration).toLong()
        }
    }

    override fun showFlashOptions(photoCapture: Boolean) {
        binding.layoutFlash.apply {
            val transitionSet = createTransition()
            TransitionManager.go(flashModeScene, transitionSet)
            flashAuto.beVisibleIf(photoCapture)
            flashAlwaysOn.beVisibleIf(photoCapture)
            flashToggleGroup.check(config.flashlightState.toFlashModeId())

            flashToggleGroup.beVisible()
            flashToggleGroup.children.forEach { setButtonColors(it as MaterialButton) }
        }
    }

    private fun setButtonColors(button: MaterialButton) {
        val primaryColor = getProperPrimaryColor()
        val states = arrayOf(
            intArrayOf(-android.R.attr.state_checked),
            intArrayOf(android.R.attr.state_checked)
        )
        val iconColors = intArrayOf(
            ContextCompat.getColor(this, org.fossify.commons.R.color.md_grey_white),
            primaryColor
        )
        button.iconTint = ColorStateList(states, iconColors)
    }

    override fun adjustPreviewView(requiresCentering: Boolean) {
        binding.apply {
            val constraintSet = ConstraintSet()
            constraintSet.clone(viewHolder)
            if (requiresCentering) {
                constraintSet.connect(
                    previewView.id,
                    ConstraintSet.TOP,
                    topOptions.id,
                    ConstraintSet.BOTTOM
                )
                constraintSet.connect(
                    previewView.id,
                    ConstraintSet.BOTTOM,
                    cameraModeHolder.id,
                    ConstraintSet.TOP
                )
            } else {
                constraintSet.connect(
                    previewView.id,
                    ConstraintSet.TOP,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.TOP
                )
                constraintSet.connect(
                    previewView.id,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM
                )
            }
            constraintSet.applyTo(viewHolder)
        }
    }

    private fun handleLevelAutoCapture(pitch: Float, roll: Float) {
        val indicator = mLevelIndicatorView
        if (!config.levelAutoCapture || !config.levelIndicator || !isInPhotoMode()
            || indicator == null || !indicator.isVisible || !indicator.isRollLevel()
            || countDownTimer != null
        ) {
            mLevelStableSinceMillis = 0L
            return
        }

        val now = SystemClock.elapsedRealtime()
        val isSteady = abs(pitch - mLastStablePitch) <= SHAKE_TOLERANCE_DEGREES
            && abs(roll - mLastStableRoll) <= SHAKE_TOLERANCE_DEGREES
        mLastStablePitch = pitch
        mLastStableRoll = roll
        if (!isSteady) {
            if (mLevelStableSinceMillis != -1L) {
                mLevelStableSinceMillis = now
            }
            return
        }

        when {
            mLevelStableSinceMillis == -1L -> return
            mLevelStableSinceMillis == 0L -> mLevelStableSinceMillis = now
            now - mLevelStableSinceMillis >= config.levelAutoCaptureDecisecs * 100L -> {
                mLevelStableSinceMillis = -1L
                shutterPressed()
            }
        }
    }

    private fun updateShutterLevelTint() {
        runOnUiThread {
            if (isDestroyed || isFinishing) {
                return@runOnUiThread
            }
            val indicator = mLevelIndicatorView?.takeIf { it.isVisible }
            val isLevel = indicator?.isRollLevel() == true && isInPhotoMode()
            if (mIsShutterTintedGreen == isLevel) {
                return@runOnUiThread
            }
            mIsShutterTintedGreen = isLevel
            binding.shutter.setColorFilter(if (isLevel) SHUTTER_LEVEL_GREEN_COLOR else SHUTTER_DEFAULT_COLOR)
        }
    }

    private fun resetShutterLevelTint() {
        if (!mIsShutterTintedGreen) {
            return
        }
        mIsShutterTintedGreen = false
        binding.shutter.setColorFilter(SHUTTER_DEFAULT_COLOR)
    }

    private fun updateLevelIndicatorState() = binding.apply {
        val isEnabled = config.levelIndicator
        levelIndicator.beVisibleIf(isEnabled)
        if (isEnabled) {
            mLevelSensorManager?.start()
        } else {
            mLevelSensorManager?.stop()
            resetShutterLevelTint()
        }
    }

    private fun updateScanTabVisibility() {
        binding.cameraModeTab.getTabAt(SCAN_MODE_INDEX)?.view?.beVisibleIf(config.barcodeScanner)
        if (!config.barcodeScanner && binding.cameraModeTab.selectedTabPosition == SCAN_MODE_INDEX) {
            selectPhotoTab()
        }
    }

    private fun launchBarcodeScanner() {
        if (isInPhotoMode()) {
            selectPhotoTab()
        } else {
            selectVideoTab()
        }

        barcodeScannerLauncher.launch(
            ScannerConfig.build {
                setBarcodeFormats(listOf(BarcodeFormat.ALL_FORMATS))
                setOverlayStringRes(R.string.scan_mode_notice)
                setHapticSuccessFeedback(true)
                setShowTorchToggle(true)
                setShowCloseButton(true)
                setKeepScreenOn(true)
            }
        )
    }

    private fun handleBarcodeScanResult(result: QRResult) {
        when (result) {
            is QRResult.QRSuccess -> {
                val text = result.content.rawValue
                if (!text.isNullOrBlank() && text != mActiveBarcodeDialogText) {
                    mActiveBarcodeDialogText = text
                    showBarcodeDialog(text)
                }
            }

            is QRResult.QRError -> toast(R.string.scan_failed)
            is QRResult.QRMissingPermission -> toast(org.fossify.commons.R.string.no_camera_permissions)
            QRResult.QRUserCanceled -> Unit
        }
    }

    private fun showBarcodeDialog(text: String) {
        runOnUiThread {
            val isUrl = text.startsWith(BARCODE_URL_PREFIX_HTTP) ||
                    text.startsWith(BARCODE_URL_PREFIX_HTTPS)

            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.barcode_detected)
                .setMessage(text)
                .setCancelable(true)
                .setOnDismissListener {
                    mActiveBarcodeDialogText = null
                }
                .setPositiveButton(if (isUrl) R.string.barcode_open else R.string.barcode_copy) { _, _ ->
                    if (isUrl) {
                        launchActivityIntent(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
                    } else {
                        copyToClipboard(text)
                    }
                }

            if (isUrl) {
                dialog.setNegativeButton(R.string.barcode_copy) { _, _ ->
                    copyToClipboard(text)
                }
            } else {
                dialog.setNegativeButton(org.fossify.commons.R.string.cancel, null)
            }

            dialog.show()
        }
    }

    override fun mediaSaved(path: String) {
        rescanPaths(arrayListOf(path)) {
            setupPreviewImage(true)
            Intent(BROADCAST_REFRESH_MEDIA).apply {
                putExtra(REFRESH_PATH, path)
                `package` = "org.fossify.gallery"
                sendBroadcast(this)
            }
        }

        if (isImageCaptureIntent()) {
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun scheduleTimer(timerMode: TimerMode) {
        hideViewsOnTimerStart()
        binding.shutter.setImageState(intArrayOf(R.attr.state_timer_cancel), true)
        binding.timerText.beVisible()
        var playSound = true
        countDownTimer = object : CountDownTimer(timerMode.millisInFuture, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = (TimeUnit.MILLISECONDS.toSeconds(millisUntilFinished) + 1).toString()
                binding.timerText.setText(seconds)
                if (playSound && config.isSoundEnabled) {
                    if (millisUntilFinished <= TIMER_2_SECONDS) {
                        mediaSoundHelper.playTimerCountdown2SecondsSound()
                        playSound = false
                    } else {
                        mediaSoundHelper.playTimerCountdownSound()
                    }
                }
            }

            override fun onFinish() {
                cancelTimer()
                mPreview!!.tryTakePicture()
            }
        }.start()
    }

    private fun hideViewsOnTimerStart() = binding.apply {
        arrayOf(topOptions, toggleCamera, lastPhotoVideoPreview, cameraModeHolder).forEach {
            it.fadeOut()
            it.beInvisible()
        }
    }

    private fun resetViewsOnTimerFinish() = binding.apply {
        arrayOf(topOptions, toggleCamera, lastPhotoVideoPreview, cameraModeHolder).forEach {
            it.fadeIn()
            it.beVisible()
        }

        timerText.beGone()
        shutter.setImageState(intArrayOf(-R.attr.state_timer_cancel), true)
    }
}
