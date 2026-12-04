package org.fossify.camera.helpers

const val ORIENT_PORTRAIT = 0
const val ORIENT_LANDSCAPE_LEFT = 1
const val ORIENT_LANDSCAPE_RIGHT = 2

// shared preferences
const val SAVE_PHOTOS = "save_photos"
const val SOUND = "sound"
const val VOLUME_BUTTONS_AS_SHUTTER = "volume_buttons_as_shutter"
const val FLIP_PHOTOS = "flip_photos"
const val LAST_USED_CAMERA = "last_used_camera_3"
const val LAST_USED_CAMERA_LENS = "last_used_camera_lens"
const val FLASHLIGHT_STATE = "flashlight_state"
const val INIT_PHOTO_MODE = "init_photo_mode"
const val BACK_PHOTO_RESOLUTION_INDEX = "back_photo_resolution_index_3"
const val BACK_VIDEO_RESOLUTION_INDEX = "back_video_resolution_index_3"
const val FRONT_PHOTO_RESOLUTION_INDEX = "front_photo_resolution_index_3"
const val FRONT_VIDEO_RESOLUTION_INDEX = "front_video_resolution_index_3"
const val SAVE_PHOTO_METADATA = "save_photo_metadata"
const val SAVE_PHOTO_VIDEO_LOCATION = "save_photo_video_location"
const val PHOTO_QUALITY = "photo_quality"
const val CAPTURE_MODE = "capture_mode"
const val TIMER_MODE = "timer_mode"
const val MAX_BRIGHTNESS = "max_brightness"
const val LEVEL_INDICATOR = "level_indicator"
const val LEVEL_AUTO_CAPTURE = "level_auto_capture"
const val LEVEL_AUTO_CAPTURE_DELAY = "level_auto_capture_delay"
const val BARCODE_SCANNER = "barcode_scanner"
const val VIDEO_FPS = "video_fps"
const val PHOTO_SENSOR_ID = "photo_sensor_id"
const val CUSTOM_PHOTO_WIDTH = "custom_photo_width"
const val CUSTOM_PHOTO_HEIGHT = "custom_photo_height"
const val PHOTO_ENHANCEMENT_MODE = "photo_enhancement_mode"

const val ENHANCEMENT_OFF = -1
const val ENHANCEMENT_NIGHT_FUSION = 100

const val FUSION_FRAME_COUNT = 4
const val MIN_FUSION_FRAMES = 2
const val FUSION_MAX_WORKING_PIXELS = 6000000

const val FLASH_OFF = 0
const val FLASH_ON = 1
const val FLASH_AUTO = 2
const val FLASH_ALWAYS_ON = 3

fun compensateDeviceRotation(orientation: Int) = when (orientation) {
    ORIENT_LANDSCAPE_LEFT -> 270
    ORIENT_LANDSCAPE_RIGHT -> 90
    else -> 0
}
