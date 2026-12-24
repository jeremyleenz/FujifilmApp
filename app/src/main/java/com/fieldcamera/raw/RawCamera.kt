package com.fieldcamera.raw

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import com.fieldcamera.app.ExposureScale
import com.fieldcamera.app.FocusLock
import com.fieldcamera.app.R
import java.io.FileOutputStream
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CameraPlan(
    val openId: String,
    val physicalId: String?,
    val sensor: CameraCharacteristics,
    val controls: CameraCharacteristics,
    val raw: Size,
    val preview: Size,
    val equivalentMm: Double,
    val reference: Size?,
) {
    val sensorId = physicalId ?: openId
    val distortionOff: Boolean
        get() = controls.availableCaptureRequestKeys.contains(CaptureRequest.DISTORTION_CORRECTION_MODE) &&
            sensor.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
                ?.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_OFF) == true
    val exposureRange: IntRange
        get() = controls.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            ?.let { it.lower..it.upper } ?: 0..0
    val exposureStep: Double
        get() = controls.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toDouble() ?: 0.0
    val exposureScale: ExposureScale?
        get() {
            val step = controls.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: return null
            val range = exposureRange
            return if (0 in range && range.first < range.last && step.numerator > 0 && step.denominator > 0) {
                ExposureScale(range, step.numerator, step.denominator)
            } else {
                null
            }
        }
    val supportsFocusLock: Boolean
        get() = controls.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true &&
            (controls.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0 &&
            (controls.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0 &&
            controls.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true

    fun rotation(displayRotation: Int): Int {
        val degrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return ((sensor.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) - degrees + 360) % 360
    }
}

internal fun rearRawCamera(manager: CameraManager): CameraPlan? {
    val plans = manager.cameraIdList.flatMap { id ->
        val parent = manager.getCameraCharacteristics(id)
        if (parent.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) {
            return@flatMap emptyList()
        }
        val physicalIds = parent.physicalCameraIds
        if (physicalIds.isEmpty()) {
            listOfNotNull(cameraPlan(id, null, parent, parent))
        } else {
            physicalIds.sorted().mapNotNull { physical ->
                runCatching { manager.getCameraCharacteristics(physical) }.getOrNull()
                    ?.let { cameraPlan(id, physical, it, parent) }
            }
        }
    }
    return plans.minWithOrNull(
        compareBy<CameraPlan> { abs(it.equivalentMm - 24.0) }
            .thenBy { it.physicalId != null }
            .thenBy { it.sensorId },
    )
}

private fun cameraPlan(
    parent: String, physical: String?, sensor: CameraCharacteristics, controls: CameraCharacteristics,
): CameraPlan? {
    val capabilities = sensor.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
    if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW !in capabilities) return null
    val map = sensor.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
    val raw = (map.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty().asList() +
        map.getHighResolutionOutputSizes(ImageFormat.RAW_SENSOR).orEmpty().asList())
        .maxByOrNull { it.width.toLong() * it.height }
        ?: return null
    val options = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        .filter { it.width <= 1920 && it.height <= 1440 }
    val preview = options.minWithOrNull(
        compareBy<Size> { abs(it.width.toDouble() / it.height - raw.width.toDouble() / raw.height) }
            .thenByDescending { it.width * it.height },
    ) ?: return null
    val focal = sensor.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
    val size = sensor.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    val equivalent = if (focal != null && size != null) {
        43.27 * focal / hypot(size.width.toDouble(), size.height.toDouble())
    } else {
        Double.POSITIVE_INFINITY
    }
    val aspect = preview.width.toDouble() / preview.height
    val reference = map.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        .filter { it.width <= 1280 && it.height <= 960 && abs(it.width.toDouble() / it.height - aspect) < 0.015 }
        .minByOrNull { abs(it.width * it.height - 640 * 480) }
    return CameraPlan(parent, physical, sensor, controls, raw, preview, equivalent, reference)
}

internal data class CameraState(
    val ready: Boolean = false,
    val busy: Boolean = false,
    val exposureIndex: Int = 0,
    val error: String? = null,
    val focusLock: FocusLock = FocusLock.Unlocked,
    val focusNotice: Int? = null,
) {
    val canShoot: Boolean get() = ready && !busy && focusLock != FocusLock.Locking
}

/** All camera resources and pending Image/TotalCaptureResult pairs belong to the camera thread. */
internal class RawCamera(
    private val context: Context,
    private val manager: CameraManager,
    val plan: CameraPlan,
    private val store: AssetStore,
    initialEv: Double,
    private val onPicture: (Asset) -> Unit,
) {
    private val thread = HandlerThread("FieldRawCamera").apply { start() }
    private val cameraThread = Handler(thread.looper)
    private val callbacks = Executor { cameraThread.post(it) }
    private val main = ContextCompat.getMainExecutor(context)
    private val mutableState = MutableStateFlow(
        CameraState(exposureIndex = plan.exposureScale?.indexForEv(initialEv) ?: 0),
    )
    val state = mutableState.asStateFlow()

    private var generation = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var referenceReader: ImageReader? = null
    private var preview: Surface? = null
    private var repeating: CaptureRequest.Builder? = null
    private var pending: Pending? = null
    private var lastExposureChange = 0L
    private var focusGeneration = 0
    private var focusCallback: CameraCaptureSession.CaptureCallback? = null
    private var opening = false
    private var disposed = false
    private val closing = mutableSetOf<CameraDevice>()
    private val closeListeners = mutableListOf<() -> Unit>()

    fun start(surface: Surface) {
        cameraThread.post {
            if (disposed) return@post
            mutableState.value = mutableState.value.copy(error = null)
            if (surface.isValid) open(surface, ++generation)
        }
    }

    fun stop(onClosed: () -> Unit) {
        if (!cameraThread.post {
                closeListeners.add(onClosed)
                closeCamera()
            }) {
            // A disposed camera quits its thread only after the device closes.
            onClosed()
        }
    }

    fun dispose() {
        cameraThread.post {
            disposed = true
            closeCamera()
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(surface: Surface, token: Int) {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            opening = true
            manager.openCamera(plan.openId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    if (token != generation || !surface.isValid) {
                        closeDevice(camera)
                        return
                    }
                    device = camera
                    configure(camera, surface, token)
                }

                override fun onDisconnected(camera: CameraDevice) = cameraError(camera, token, "Rear camera disconnected.")
                override fun onError(camera: CameraDevice, error: Int) =
                    cameraError(camera, token, "Rear camera unavailable (error $error).")

                override fun onClosed(camera: CameraDevice) {
                    closing.remove(camera)
                    notifyClosed()
                }
            }, cameraThread)
        } catch (error: Exception) {
            opening = false
            failSession("Could not open the RAW camera.", error)
        }
    }

    private fun cameraError(camera: CameraDevice, token: Int, message: String) {
        opening = false
        closeDevice(camera)
        if (token == generation) failSession(message)
    }

    private fun configure(camera: CameraDevice, surface: Surface, token: Int, includeReference: Boolean = true) {
        val referenceSize = plan.reference.takeIf { includeReference }
        fun retryWithoutReference(error: Exception? = null) {
            if (token != generation) return
            if (referenceSize == null) {
                failSession("This camera could not start preview and full-size RAW together (sensor ${plan.sensorId}).", error)
            } else {
                android.util.Log.w(TAG, "Camera reference stream unavailable, retrying RAW session", error)
                session?.close()
                session = null
                closeReaders()
                configure(camera, surface, token, includeReference = false)
            }
        }
        try {
            val rawReader = ImageReader.newInstance(plan.raw.width, plan.raw.height, ImageFormat.RAW_SENSOR, 2)
            reader = rawReader
            preview = surface
            rawReader.setOnImageAvailableListener({ source ->
                if (token == generation && source === reader) receiveImage(source)
            }, cameraThread)
            val reference = referenceSize?.let { size ->
                ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).also { target ->
                    referenceReader = target
                    target.setOnImageAvailableListener({ source ->
                        if (token == generation && source === referenceReader) receiveReference(source)
                    }, cameraThread)
                }
            }
            val outputs = listOfNotNull(surface, rawReader.surface, reference?.surface).map { target ->
                OutputConfiguration(target).apply {
                    plan.physicalId?.let(::setPhysicalCameraId)
                    if (target === reference?.surface && Build.VERSION.SDK_INT >= 33) {
                        timestampBase = OutputConfiguration.TIMESTAMP_BASE_SENSOR
                    }
                }
            }
            camera.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                callbacks,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(configured: CameraCaptureSession) {
                        if (token != generation || reader !== rawReader) { configured.close(); return }
                        try {
                            session = configured
                            repeating = request(camera, CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }
                            repeatPreview()
                            mutableState.value = mutableState.value.copy(ready = true, error = null)
                        } catch (error: Exception) {
                            retryWithoutReference(error)
                        }
                    }

                    override fun onConfigureFailed(failed: CameraCaptureSession) {
                        failed.close()
                        if (token == generation && reader === rawReader) retryWithoutReference()
                    }
                },
            ))
        } catch (error: Exception) {
            retryWithoutReference(error)
        }
    }

    private fun request(camera: CameraDevice, template: Int): CaptureRequest.Builder =
        camera.createCaptureRequest(template).apply {
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            if (plan.distortionOff) {
                set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
            }
            if (plan.controls.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                    ?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF) == true) {
                set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            if (plan.sensor.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            ) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            applyExposure(this, mutableState.value.exposureIndex)
        }

    private fun applyExposure(builder: CaptureRequest.Builder, index: Int) {
        if (plan.exposureRange.first != plan.exposureRange.last) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, index)
        }
    }

    fun setExposure(index: Int) {
        cameraThread.post {
            val current = mutableState.value
            if (!current.canShoot) return@post
            try {
                val next = index.coerceIn(plan.exposureRange)
                repeating?.let { applyExposure(it, next) }
                repeatPreview()
                if (current.exposureIndex != next) lastExposureChange = SystemClock.elapsedRealtime()
                mutableState.value = current.copy(exposureIndex = next, error = null)
            } catch (error: CameraAccessException) {
                failSession("Could not adjust capture exposure.", error)
            }
        }
    }

    fun focus(x: Float, y: Float, rotation: Int, lock: Boolean = false) {
        cameraThread.post {
            if (!mutableState.value.ready || pending != null) return@post
            val capturing = session ?: return@post
            val camera = device ?: return@post
            val surface = preview ?: return@post
            val rect = meteringRect(x, y, rotation) ?: return@post
            if (lock && !plan.supportsFocusLock) {
                showFocusNotice(R.string.focus_lock_unavailable)
                return@post
            }
            val token = ++focusGeneration
            focusCallback = null
            mutableState.value = mutableState.value.copy(
                focusLock = if (lock) FocusLock.Locking else FocusLock.Unlocked,
                focusNotice = null,
                error = null,
            )
            try {
                cancelAutofocus()
                val builder = request(camera, CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }
                if ((plan.controls.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0)
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(rect))
                val modes = plan.controls.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                if (modes?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true) {
                    if ((plan.controls.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0)
                        builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(rect))
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                    capturing.capture(builder.build(), null, cameraThread)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                }
                repeating = builder
                if (lock) focusCallback = focusLockCallback(token)
                repeatPreview()
                cameraThread.postDelayed({
                    if (token == focusGeneration) {
                        if (!lock) resetFocus()
                        else if (mutableState.value.focusLock == FocusLock.Locking) failFocusLock()
                    }
                }, 4_000)
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Tap metering failed", error)
                if (lock) failFocusLock() else resetFocus()
            }
        }
    }

    private fun focusLockCallback(token: Int) = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            if (token != focusGeneration || mutableState.value.focusLock != FocusLock.Locking) return
            val builder = repeating ?: return
            val af = result.get(CaptureResult.CONTROL_AF_STATE)
            val ae = result.get(CaptureResult.CONTROL_AE_STATE)
            try {
                when {
                    af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> failFocusLock()
                    af != CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> Unit
                    request.get(CaptureRequest.CONTROL_AE_LOCK) == true &&
                        ae == CaptureResult.CONTROL_AE_STATE_LOCKED -> {
                        focusCallback = null
                        repeatPreview()
                        mutableState.value = mutableState.value.copy(focusLock = FocusLock.Locked)
                    }
                    builder.get(CaptureRequest.CONTROL_AE_LOCK) != true &&
                        (ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED) -> {
                        builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
                        repeatPreview()
                    }
                }
            } catch (error: CameraAccessException) {
                android.util.Log.w(TAG, "Could not hold exposure and focus", error)
                failFocusLock()
            }
        }
    }

    private fun failFocusLock() {
        resetFocus()
        showFocusNotice(R.string.focus_lock_failed)
    }

    private fun showFocusNotice(message: Int) {
        mutableState.value = mutableState.value.copy(focusNotice = message)
        val token = focusGeneration
        cameraThread.postDelayed({
            if (token == focusGeneration && mutableState.value.focusNotice == message) {
                mutableState.value = mutableState.value.copy(focusNotice = null)
            }
        }, 3_200)
    }

    private fun cancelAutofocus() {
        val builder = repeating ?: return
        if (builder.get(CaptureRequest.CONTROL_AF_MODE) == CaptureRequest.CONTROL_AF_MODE_AUTO) {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            try {
                session?.capture(builder.build(), null, cameraThread)
            } finally {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
        }
    }

    private fun resetFocus() {
        val camera = device ?: return
        val activeSurface = preview ?: return
        if (pending != null) {
            val token = focusGeneration
            cameraThread.postDelayed({ if (token == focusGeneration) resetFocus() }, 500)
            return
        }
        runCatching {
            focusGeneration++
            focusCallback = null
            cancelAutofocus()
            repeating = request(camera, CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(activeSurface) }
            repeatPreview()
            mutableState.value = mutableState.value.copy(focusLock = FocusLock.Unlocked)
        }.onFailure { failSession("Could not restore continuous focus.", it as? Exception) }
    }

    private fun meteringRect(x: Float, y: Float, rotation: Int): MeteringRectangle? {
        val active = plan.sensor.get(if (plan.distortionOff)
            CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE
        else CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val (sx, sy) = when (rotation) {
            90 -> y to (1 - x)
            180 -> (1 - x) to (1 - y)
            270 -> (1 - y) to x
            else -> x to y
        }
        val imageRatio = plan.preview.width.toFloat() / plan.preview.height
        val areaWidth = min(active.width().toFloat(), active.height() * imageRatio)
        val areaHeight = min(active.height().toFloat(), active.width() / imageRatio)
        val targetX = active.exactCenterX() + (sx - 0.5f) * areaWidth
        val targetY = active.exactCenterY() + (sy - 0.5f) * areaHeight
        val radius = (min(areaWidth, areaHeight) * 0.06f).roundToInt().coerceAtLeast(1)
        return MeteringRectangle(Rect(
            (targetX - radius).roundToInt().coerceAtLeast(active.left),
            (targetY - radius).roundToInt().coerceAtLeast(active.top),
            (targetX + radius).roundToInt().coerceAtMost(active.right),
            (targetY + radius).roundToInt().coerceAtMost(active.bottom),
        ), MeteringRectangle.METERING_WEIGHT_MAX)
    }

    fun capture(recipe: Recipe, rotation: Int, meter: ViewfinderMeter.Shot, saveJpeg: Boolean) {
        val started = SystemClock.elapsedRealtime()
        cameraThread.post {
            val camera = device
            val activeSession = session
            val output = reader
            val current = mutableState.value
            if (camera == null || activeSession == null || output == null || !current.canShoot) {
                return@post
            }
            val shot = Pending(recipe, rotation, started, System.currentTimeMillis(), current.exposureIndex,
                meter, started - lastExposureChange >= 200L, saveJpeg)
            pending = shot
            mutableState.value = current.copy(busy = true, error = null)
            try {
                submitStill(shot, camera, activeSession, output, referenceReader?.surface)
            } catch (error: Exception) {
                failCapture("The RAW capture request failed.", error)
                return@post
            }
            cameraThread.postDelayed({
                if (pending === shot) {
                    failCapture("Timed out waiting for a matching RAW buffer and sensor metadata.")
                }
            }, 6_000)
        }
    }

    private fun submitStill(
        shot: Pending,
        camera: CameraDevice,
        activeSession: CameraCaptureSession,
        output: ImageReader,
        reference: Surface?,
    ) {
        val attempt = ++shot.attempt
        fun isCurrent() = pending === shot && shot.attempt == attempt
        fun retryRawOnly(error: Exception? = null) {
            if (!isCurrent()) return
            shot.image?.close()
            shot.image = null
            shot.result = null
            if (reference == null) {
                failCapture("The RAW capture request failed.", error)
            } else {
                shot.reference.reject()
                submitStill(shot, camera, activeSession, output, reference = null)
            }
        }
        if (reference != null) shot.reference.request()
        try {
            val still = request(camera, CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(output.surface)
                reference?.let(::addTarget)
                repeating?.let { settings ->
                    set(CaptureRequest.CONTROL_AF_MODE, settings.get(CaptureRequest.CONTROL_AF_MODE))
                    set(CaptureRequest.CONTROL_AF_REGIONS, settings.get(CaptureRequest.CONTROL_AF_REGIONS))
                    set(CaptureRequest.CONTROL_AE_REGIONS, settings.get(CaptureRequest.CONTROL_AE_REGIONS))
                    if (mutableState.value.focusLock == FocusLock.Locked) set(CaptureRequest.CONTROL_AE_LOCK, true)
                }
            }
            activeSession.capture(still.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    if (!isCurrent()) return
                    val physical = plan.physicalId
                    @Suppress("DEPRECATION")
                    val metadata = when {
                        physical == null -> result
                        Build.VERSION.SDK_INT >= 31 -> result.physicalCameraTotalResults[physical]
                            ?: result.physicalCameraResults[physical]
                        else -> result.physicalCameraResults[physical]
                    }
                    if (metadata == null) {
                        retryRawOnly()
                        return
                    }
                    shot.result = metadata
                    saveWhenPaired(shot)
                }

                override fun onCaptureBufferLost(session: CameraCaptureSession, request: CaptureRequest, target: Surface, frameNumber: Long) {
                    if (!isCurrent()) return
                    when (target) {
                        reference -> {
                            shot.reference.reject()
                            saveWhenPaired(shot)
                        }
                        output.surface -> retryRawOnly(IllegalStateException("Camera lost the RAW buffer."))
                    }
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    retryRawOnly(IllegalStateException("Capture reason ${failure.reason}"))
                }
            }, cameraThread)
        } catch (error: Exception) {
            retryRawOnly(error)
        }
    }

    private fun cropAtCapture(metadata: CaptureResult): SensorBounds {
        val rawArea = plan.sensor.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
            ?: plan.sensor.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: return FullSensor
        val distortion = metadata.get(CaptureResult.DISTORTION_CORRECTION_MODE)
        // Crop coordinates with distortion correction enabled are in a different space.
        val region = metadata.get(CaptureResult.SCALER_CROP_REGION)
            ?.takeIf { distortion == CameraMetadata.DISTORTION_CORRECTION_MODE_OFF ||
                distortion == null && plan.distortionOff }
            ?: rawArea
        return finderCrop(
            SensorBounds(rawArea.left, rawArea.top, rawArea.right, rawArea.bottom),
            SensorBounds(region.left, region.top, region.right, region.bottom),
            plan.preview.width.toDouble() / plan.preview.height,
        )
    }

    private fun receiveImage(source: ImageReader) {
        val image = source.acquireNextImage() ?: return
        val shot = pending
        if (shot == null) { image.close(); return }
        shot.image?.close()
        shot.image = image
        saveWhenPaired(shot)
    }

    private fun receiveReference(source: ImageReader) {
        val image = source.acquireNextImage() ?: return
        val shot = pending
        if (shot == null) { image.close(); return }
        val timestamp = image.timestamp
        val stats = image.use {
            runCatching { sampleReference(it) }.getOrElse { error ->
                android.util.Log.w(TAG, "Could not sample the processed reference frame", error)
                null
            }
        }
        shot.reference.offer(timestamp, stats)
        saveWhenPaired(shot)
    }

    private fun saveWhenPaired(shot: Pending) {
        val image = shot.image ?: return
        val metadata = shot.result ?: return
        val timestamp = metadata.get(CaptureResult.SENSOR_TIMESTAMP)
        if (timestamp != null && image.timestamp < timestamp) {
            image.close()
            shot.image = null
            return
        }
        if (timestamp == null || image.timestamp != timestamp) {
            failCapture("RAW buffer timestamp does not match the selected sensor metadata.")
            return
        }
        if (!shot.referenceWaitElapsed && shot.reference.shouldWait(timestamp)) {
            if (!shot.referenceWaitScheduled) {
                shot.referenceWaitScheduled = true
                cameraThread.postDelayed({
                    if (pending === shot) {
                        shot.referenceWaitElapsed = true
                        saveWhenPaired(shot)
                    }
                }, REFERENCE_WAIT_MS)
            }
            return
        }
        var staging: Asset? = null
        try {
            check(image.format == ImageFormat.RAW_SENSOR && image.width == plan.raw.width && image.height == plan.raw.height)
            val directory = store.begin()
            staging = directory
            val orientation = when (shot.rotation) {
                90 -> 6
                180 -> 3
                270 -> 8
                else -> 1
            }
            DngCreator(plan.sensor, metadata).use { creator ->
                creator.setOrientation(orientation)
                FileOutputStream(directory.master).use { output ->
                    creator.writeImage(output, image)
                    output.fd.sync()
                }
            }
            val matched = shot.reference.matching(timestamp)?.stats
            val reading = chooseReference(shot.meter.before, matched, shot.exposureSettled)
            val capture = CaptureMetadata(
                shot.time, SystemClock.elapsedRealtime() - shot.start, plan.sensorId,
                image.width, image.height, shot.exposureIndex, plan.exposureStep,
                reading?.levels.orEmpty(),
                metadata.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100,
                pairedReference = matched != null && reading === matched,
                referenceStatus = shot.reference.status(timestamp),
                finderCrop = cropAtCapture(metadata),
                neutralBalance = reading?.neutralBalance.orEmpty(),
                channelLevels = reading?.channelLevels.orEmpty(),
                regions = reading?.regions.orEmpty(),
            )
            val asset = store.commit(directory, shot.recipe, capture, saveJpeg = shot.saveJpeg)
            main.execute { onPicture(asset) }
        } catch (error: Exception) {
            staging?.let(store::discard)
            failCapture("Could not save the original DNG.", error)
        } finally {
            if (pending === shot) finishCapture()
        }
    }

    private fun repeatPreview() {
        val builder = repeating ?: return
        session?.setRepeatingRequest(builder.build(), focusCallback, cameraThread)
    }

    private fun failCapture(message: String, error: Exception? = null) {
        android.util.Log.w(TAG, message, error)
        finishCapture()
        mutableState.value = mutableState.value.copy(error = message)
    }

    private fun finishCapture() {
        pending?.image?.close()
        pending = null
        mutableState.value = mutableState.value.copy(busy = false)
    }

    private fun failSession(message: String, error: Exception? = null) {
        android.util.Log.w(TAG, message, error)
        closeCamera()
        mutableState.value = mutableState.value.copy(error = message)
    }

    private fun closeCamera() {
        generation++
        focusGeneration++
        focusCallback = null
        finishCapture()
        session?.close()
        session = null
        device?.let(::closeDevice)
        device = null
        closeReaders()
        preview = null
        repeating = null
        mutableState.value = mutableState.value.copy(ready = false, focusLock = FocusLock.Unlocked, focusNotice = null)
        notifyClosed()
    }

    private fun closeReaders() {
        reader?.close()
        reader = null
        referenceReader?.close()
        referenceReader = null
    }

    private fun closeDevice(camera: CameraDevice) {
        if (closing.add(camera)) camera.close()
    }

    private fun notifyClosed() {
        if (opening || device != null || closing.isNotEmpty()) return
        closeListeners.forEach { listener -> main.execute(listener) }
        closeListeners.clear()
        if (disposed) thread.quitSafely()
    }

    private class Pending(
        val recipe: Recipe, val rotation: Int, val start: Long, val time: Long, val exposureIndex: Int,
        val meter: ViewfinderMeter.Shot,
        val exposureSettled: Boolean,
        val saveJpeg: Boolean,
    ) {
        var result: CaptureResult? = null
        var image: Image? = null
        val reference = StillReference()
        var attempt = 0
        var referenceWaitScheduled = false
        var referenceWaitElapsed = false
    }

    private companion object {
        const val TAG = "FieldRawCamera"
        const val REFERENCE_WAIT_MS = 150L
    }
}
