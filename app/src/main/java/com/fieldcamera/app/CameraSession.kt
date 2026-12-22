package com.fieldcamera.app

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class FocusMarker(val position: Offset, val confirmed: Boolean? = null)

/** Main-thread state for a single shooting screen. */
internal class CameraSession(
    private val context: Context,
    initialEv: Double,
    private val onExposureChanged: (Double) -> Unit,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val mainHandler = Handler(Looper.getMainLooper())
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
    var notice by mutableStateOf<Int?>(null)
        private set
    var shutterBusy by mutableStateOf(false)
        private set

    private var streaming by mutableStateOf(false)
    private var cameraOpen by mutableStateOf(false)
    private var generation = 0
    private var binding: Binding? = null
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
            .setTargetRotation(view.display?.rotation ?: Surface.ROTATION_0)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    .build(),
            )
            .build()

        val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, still)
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

    fun unbind() {
        generation++
        preferences.unregisterOnSharedPreferenceChangeListener(photoListener)
        val active = binding
        binding = null
        if (active != null) {
            active.orientation.disable()
            active.view.previewStreamState.removeObservers(active.owner)
            active.camera.cameraInfo.cameraState.removeObservers(active.owner)
            active.preview.setSurfaceProvider(null)
            active.provider.unbind(active.preview, active.still)
        }
        mainHandler.removeCallbacks(exposureTimeout)
        streaming = false
        cameraOpen = false
        shutterBusy = false
        exposurePending = false
        exposure = null
        focusMarker = null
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
        if (!ready || shutterBusy || setting == exposure) return false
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

    fun focusAt(position: Offset) {
        val active = binding ?: return
        if (!ready) return
        val point = active.view.meteringPointFactory.createPoint(position.x, position.y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        if (!active.camera.cameraInfo.isFocusMeteringSupported(action)) return
        val marker = FocusMarker(position)
        focusMarker = marker
        val future = active.camera.cameraControl.startFocusAndMetering(action)
        future.addListener({
            if (binding === active && focusMarker === marker) {
                val focused = runCatching { future.get().isFocusSuccessful }.getOrDefault(false)
                focusMarker = marker.copy(confirmed = focused)
            }
        }, mainExecutor)
    }

    fun dismissFocus(marker: FocusMarker) {
        if (focusMarker === marker) focusMarker = null
    }

    fun capture(): Boolean {
        val active = binding ?: return false
        if (!ready || shutterBusy) return false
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
