package org.fossify.camera.helpers

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

class LevelSensorManager(
    context: Context,
    private val photoOrientationDegrees: () -> Int,
    private val onOrientationChanged: (pitch: Float, roll: Float) -> Unit,
) {
    private companion object {
        private const val GIMBAL_LOCK_COSINE = 0.999f
        private val RAD_TO_DEG = 180f / PI.toFloat()
    }

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationVectorSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelerometerSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magneticFieldSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val rotationMatrix = FloatArray(9)
    private val accelerometerReading = FloatArray(3)
    private val magnetometerReading = FloatArray(3)
    private var hasAccelerometerReading = false
    private var hasMagnetometerReading = false

    private val sensorEventListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                    publishOrientation()
                }

                Sensor.TYPE_ACCELEROMETER -> {
                    System.arraycopy(event.values, 0, accelerometerReading, 0, event.values.size)
                    hasAccelerometerReading = true
                    publishOrientationFromLegacySensors()
                }

                Sensor.TYPE_MAGNETIC_FIELD -> {
                    System.arraycopy(event.values, 0, magnetometerReading, 0, event.values.size)
                    hasMagnetometerReading = true
                    publishOrientationFromLegacySensors()
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start() {
        if (rotationVectorSensor != null) {
            sensorManager.registerListener(
                sensorEventListener,
                rotationVectorSensor,
                SensorManager.SENSOR_DELAY_GAME,
            )
        } else {
            accelerometerSensor?.let {
                sensorManager.registerListener(
                    sensorEventListener,
                    it,
                    SensorManager.SENSOR_DELAY_GAME,
                )
            }
            magneticFieldSensor?.let {
                sensorManager.registerListener(
                    sensorEventListener,
                    it,
                    SensorManager.SENSOR_DELAY_GAME,
                )
            }
        }
    }

    fun stop() {
        sensorManager.unregisterListener(sensorEventListener)
    }

    private fun publishOrientationFromLegacySensors() {
        if (rotationVectorSensor != null || !hasAccelerometerReading || !hasMagnetometerReading) {
            return
        }

        if (!SensorManager.getRotationMatrix(
                rotationMatrix,
                null,
                accelerometerReading,
                magnetometerReading,
            )
        ) {
            return
        }

        publishOrientation()
    }

    private fun publishOrientation() {
        val forwardX = -rotationMatrix[2]
        val forwardY = -rotationMatrix[5]
        val forwardZ = -rotationMatrix[8]

        val pitch = asin(forwardZ.coerceIn(-1f, 1f)) * RAD_TO_DEG

        val roll = if (abs(forwardZ) > GIMBAL_LOCK_COSINE) {
            0f
        } else {
            val upInPlaneX = -forwardZ * forwardX
            val upInPlaneY = -forwardZ * forwardY
            val upInPlaneZ = 1f - forwardZ * forwardZ
            val expectedRightX = forwardY * upInPlaneZ - forwardZ * upInPlaneY
            val expectedRightY = forwardZ * upInPlaneX - forwardX * upInPlaneZ
            val expectedRightZ = forwardX * upInPlaneY - forwardY * upInPlaneX
            val (axisIndex, axisSign) = when (photoOrientationDegrees()) {
                90 -> 1 to 1f
                -90 -> 1 to -1f
                180 -> 0 to -1f
                else -> 0 to 1f
            }
            val rightX = axisSign * rotationMatrix[axisIndex]
            val rightY = axisSign * rotationMatrix[axisIndex + 3]
            val rightZ = axisSign * rotationMatrix[axisIndex + 6]
            val verticalComponent = rightX * upInPlaneX + rightY * upInPlaneY + rightZ * upInPlaneZ
            val horizontalComponent =
                rightX * expectedRightX + rightY * expectedRightY + rightZ * expectedRightZ
            atan2(verticalComponent, horizontalComponent) * RAD_TO_DEG
        }

        val normalizedRoll = ((roll + 90f) % 180f + 180f) % 180f - 90f
        onOrientationChanged(pitch, normalizedRoll)
    }
}
