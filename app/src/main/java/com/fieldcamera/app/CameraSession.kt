package com.fieldcamera.app

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.Rational
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class FocusMarker(val position: Offset, val confirmed: Boolean? = null)

internal enum class FocusLock {
    Unlocked,
    Locking,
    Locked,
    Releasing,
    ReleaseFailed,
}

/** Main-thread state for a single shooting screen. */
internal class CameraSession(
    private val context: Context,
    initialEv: Double,
    private val onExposureChanged: (Double) -> Unit,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val preferences = context.getSharedPreferences("captures", Context.MODE_PRIVATE)
    private val photoListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LAST_PHOTO) latestPhoto = readLastPhoto()
    }

    var latestPhoto by mutableStateOf(readLastPhoto())
        private set
    var exposure by mutableStateOf<ExposureSetting?>(null)
        private set
    var cameraUnavailable by mutableStateOf(false)
        private set
    var focusMarker by mutableStateOf<FocusMarker?>(null)
        private set
    var focusLock by mutableStateOf(FocusLock.Unlocked)
        private set
    var notice by mutableStateOf<Int?>(null)
        private set
    var shutterBusy by mutableStateOf(false)
        private set

    private var streaming by mutableStateOf(false)
    private var cameraOpen by mutableStateOf(false)
    private var generation = 0
    private var binding: Binding? = null
    private var cameraClosed = CompletableDeferred(Unit)
    private var focusJob: Job? = null
    private var desiredEv = initialEv
        set(value) {
            field = value
            onExposureChanged(value)
        }
    private var exposurePending = false

    private val exposureTimeout = Runnable {
        if (exposurePending && shutterBusy) {
            shutterBusy = false
            notice = R.string.exposure_settling
        }
    }

    val ready: Boolean get() = streaming && cameraOpen && !cameraUnavailable

    val shootingControlsEnabled: Boolean
        get() = ready && !shutterBusy &&
            (focusLock == FocusLock.Unlocked || focusLock == FocusLock.Locked)

    fun bind(view: PreviewView, owner: LifecycleOwner) {
        val request = ++generation
        cameraUnavailable = false
        notice = null
        latestPhoto = readLastPhoto()
        preferences.registerOnSharedPreferenceChangeListener(photoListener)

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (request == generation) {
                try {
                    attach(providerFuture.get(), view, owner)
                } catch (error: Exception) {
                    Log.e(TAG, "Could not bind the rear camera", error)
                    unbind()
                    cameraUnavailable = true
                }
            }
        }, mainExecutor)
    }

    private fun attach(provider: ProcessCameraProvider, view: PreviewView, owner: LifecycleOwner) {
        val rotation = view.display?.rotation ?: Surface.ROTATION_0
        val preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build(),
            )
            .build()
        val still = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(100)
            .setTargetRotation(rotation)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    .build(),
            )
            .build()

        // FIT keeps the largest sensor area shared by the streams, regardless of screen aspect.
        val viewPort = ViewPort.Builder(Rational(4, 3), rotation)
            .setScaleType(ViewPort.FIT)
            .build()
        val useCases = UseCaseGroup.Builder()
            .setViewPort(viewPort)
            .addUseCase(preview)
            .addUseCase(still)
            .build()
        val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, useCases)
        val active = Binding(provider, view, owner, preview, still, camera)
        binding = active
        exposure = camera.cameraInfo.exposureState.let { state ->
            if (state.isExposureCompensationSupported) {
                val range = state.exposureCompensationRange
                val step = state.exposureCompensationStep
                if (0 in range && range.lower < range.upper && step.numerator > 0 && step.denominator > 0) {
                    val scale = ExposureScale(range.lower..range.upper, step.numerator, step.denominator)
                    ExposureSetting(scale, scale.indexForEv(desiredEv))
                } else {
                    null
                }
            } else {
                null
            }
        }

        view.previewStreamState.observe(owner) { state ->
            streaming = state == PreviewView.StreamState.STREAMING
            restoreExposureWhenReady(active)
        }
        camera.cameraInfo.cameraState.observe(owner) { state ->
            cameraOpen = state.type == CameraState.Type.OPEN
            cameraUnavailable = state.error != null
            if (!cameraOpen) clearFocusState(active)
            restoreExposureWhenReady(active)
        }
        preview.setSurfaceProvider(view.surfaceProvider)
        active.orientation.enable()
    }

    private fun restoreExposureWhenReady(active: Binding) {
        val setting = exposure ?: return
        if (ready && !exposurePending && !shutterBusy && setting.index != active.appliedExposure) {
            applyExposure(active, setting)
        }
    }

    fun unbind(): Deferred<Unit> {
        generation++
        preferences.unregisterOnSharedPreferenceChangeListener(photoListener)
        val active = binding
        binding = null
        if (active != null) {
            clearFocusState(active)
            active.orientation.disable()
            active.view.previewStreamState.removeObservers(active.owner)
            val state = active.camera.cameraInfo.cameraState
            state.removeObservers(active.owner)
            active.preview.setSurfaceProvider(null)
            active.provider.unbind(active.preview, active.still)
            val closed = CompletableDeferred<Unit>()
            cameraClosed = closed
            state.observeForever(object : Observer<CameraState> {
                override fun onChanged(value: CameraState) {
                    if (value.type == CameraState.Type.CLOSED) {
                        state.removeObserver(this)
                        closed.complete(Unit)
                    }
                }
            })
        }
        mainHandler.removeCallbacks(exposureTimeout)
        streaming = false
        cameraOpen = false
        shutterBusy = false
        exposurePending = false
        exposure = null
        return cameraClosed
    }

    fun setExposureIndex(index: Int): Boolean {
        val current = exposure ?: return false
        return changeExposure(current.adjustedTo(index))
    }

    fun resetExposure(): Boolean {
        val current = exposure ?: return false
        return changeExposure(current.reset())
    }

    private fun changeExposure(setting: ExposureSetting): Boolean {
        val active = binding ?: return false
        if (!shootingControlsEnabled || setting == exposure) return false
        desiredEv = setting.ev
        notice = null
        applyExposure(active, setting)
        return true
    }

    private fun applyExposure(active: Binding, setting: ExposureSetting) {
        exposure = setting
        exposurePending = true
        val request = ++active.exposureRequest
        val future = active.camera.cameraControl.setExposureCompensationIndex(setting.index)
        future.addListener({
            if (binding === active && request == active.exposureRequest) {
                exposurePending = false
                mainHandler.removeCallbacks(exposureTimeout)
                try {
                    active.appliedExposure = future.get()
                    if (shutterBusy) savePhoto(active)
                } catch (error: Exception) {
                    Log.w(TAG, "Could not apply exposure compensation", error)
                    val restored = setting.adjustedTo(active.appliedExposure)
                    desiredEv = restored.ev
                    exposure = restored
                    shutterBusy = false
                    notice = R.string.exposure_failed
                }
            }
        }, mainExecutor)
    }

    fun focusAt(position: Offset, lock: Boolean = false): Boolean {
        val active = binding ?: return false
        if (!ready || shutterBusy || !active.isInViewfinder(position)) return false
        if (lock && !active.supportsFocusLock) {
            notice = R.string.focus_lock_unavailable
            return false
        }

        val point = active.view.meteringPointFactory.createPoint(position.x, position.y)
        val focusAndExposure = FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        val action = FocusMeteringAction.Builder(point, focusAndExposure).apply {
            if (lock) {
                setLockingMode(focusAndExposure)
                disableAutoCancel()
            } else {
                setAutoCancelDuration(4, TimeUnit.SECONDS)
            }
        }.build()
        if (!active.camera.cameraInfo.isFocusMeteringSupported(action)) {
            if (lock) notice = R.string.focus_lock_unavailable
            return false
        }

        val releasePreviousLock = focusLock != FocusLock.Unlocked
        focusJob?.cancel()
        val marker = FocusMarker(position)
        focusMarker = marker
        notice = null
        focusLock = when {
            lock -> FocusLock.Locking
            releasePreviousLock -> FocusLock.Releasing
            else -> FocusLock.Unlocked
        }
        focusJob = scope.launch {
            val control = active.camera.cameraControl
            if (releasePreviousLock && !releaseMetering(active)) {
                focusLock = FocusLock.ReleaseFailed
                focusMarker = marker.copy(confirmed = false)
                return@launch
            }
            if (!lock) focusLock = FocusLock.Unlocked

            val focused = try {
                withTimeoutOrNull(6_000) {
                    control.startFocusAndMetering(action).await().isFocusSuccessful
                } ?: false
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not focus and meter", error)
                false
            }

            if (lock) {
                if (focused) {
                    focusLock = FocusLock.Locked
                } else {
                    focusLock = FocusLock.Releasing
                    focusLock = if (releaseMetering(active)) {
                        notice = R.string.focus_lock_failed
                        FocusLock.Unlocked
                    } else {
                        FocusLock.ReleaseFailed
                    }
                }
            }
            focusMarker = marker.copy(confirmed = focused)
        }
        return true
    }

    private suspend fun releaseMetering(active: Binding): Boolean = try {
        withTimeoutOrNull(2_000) {
            active.camera.cameraControl.cancelFocusAndMetering().await()
            true
        } ?: false
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "Could not release focus and metering", error)
        false
    }

    private fun clearFocusState(active: Binding) {
        focusJob?.cancel()
        focusJob = null
        if (focusLock != FocusLock.Unlocked) active.camera.cameraControl.cancelFocusAndMetering()
        focusLock = FocusLock.Unlocked
        focusMarker = null
    }

    fun dismissFocus(marker: FocusMarker) {
        if (focusMarker === marker) focusMarker = null
    }

    fun capture(): Boolean {
        val active = binding ?: return false
        if (!shootingControlsEnabled) return false
        shutterBusy = true
        notice = null
        if (exposurePending) {
            mainHandler.postDelayed(exposureTimeout, 3_000)
        } else {
            savePhoto(active)
        }
        return true
    }

    private fun savePhoto(active: Binding) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FIELD_" + LocalDateTime.now().format(FILE_TIME) + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Field Camera")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
        }
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            values,
        ).build()

        active.still.takePicture(output, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                val uri = outputFileResults.savedUri
                if (uri != null) {
                    latestPhoto = uri
                    preferences.edit { putString(LAST_PHOTO, uri.toString()) }
                }
                if (binding === active) {
                    shutterBusy = false
                    if (uri == null) notice = R.string.capture_failed
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "Could not save photo", exception)
                if (binding === active) {
                    shutterBusy = false
                    notice = R.string.capture_failed
                }
            }
        })
    }

    fun dismissNotice() {
        notice = null
    }

    private fun readLastPhoto(): Uri? = preferences.getString(LAST_PHOTO, null)?.let(Uri::parse)

    private class Binding(
        val provider: ProcessCameraProvider,
        val view: PreviewView,
        val owner: LifecycleOwner,
        val preview: Preview,
        val still: ImageCapture,
        val camera: Camera,
    ) {
        var exposureRequest = 0
        var appliedExposure = 0

        val supportsFocusLock: Boolean
            get() = Camera2Interop.getCameraCharacteristics(camera.cameraInfo).let { characteristics ->
                characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true &&
                    (characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0 &&
                    (characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0 &&
                    characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        ?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true
            }

        fun isInViewfinder(point: Offset): Boolean {
            val crop = preview.resolutionInfo?.cropRect ?: return false
            val rotation = view.display?.rotation ?: Surface.ROTATION_0
            val swapAxes = camera.cameraInfo.getSensorRotationDegrees(rotation) % 180 != 0
            return point in fittedFrame(
                view.width,
                view.height,
                if (swapAxes) crop.height() else crop.width(),
                if (swapAxes) crop.width() else crop.height(),
            )
        }

        val orientation = object : OrientationEventListener(view.context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                still.targetRotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
    }

    private companion object {
        const val TAG = "FieldCamera"
        const val LAST_PHOTO = "latest_media_uri"
        val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT)
    }
}
