package com.fieldcamera.raw

import android.content.Context
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.annotation.RequiresApi

/** The camera feeds this texture directly. The selected look only changes how it is drawn. */
internal class LookPreviewView(
    context: Context,
    private val bufferSize: Size,
    private val renderer: RawRenderer,
    private val onSurfaceAvailable: (Surface) -> Unit,
    private val onSurfaceReleased: (Surface) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var cameraSurface: Surface? = null
    private var appliedLook: Look? = null
    private var displayRotation = Surface.ROTATION_0

    init {
        surfaceTextureListener = this
    }

    fun updateAppearance(look: Look, rotation: Int) {
        if (look != appliedLook) {
            val applied = Build.VERSION.SDK_INT >= 33 && runCatching {
                applySharedLook(look)
            }.isSuccess
            if (!applied) {
                if (Build.VERSION.SDK_INT >= 31) setRenderEffect(null)
                setLayerPaint(Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(previewColorMatrix(look))
                })
            }
            appliedLook = look
        }
        if (rotation != displayRotation) {
            displayRotation = rotation
            orientTexture(width, height)
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        texture.setDefaultBufferSize(bufferSize.width, bufferSize.height)
        orientTexture(width, height)
        val surface = Surface(texture)
        cameraSurface = surface
        onSurfaceAvailable(surface)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        // TextureView resets the default buffer size to its layout size before this callback.
        texture.setDefaultBufferSize(bufferSize.width, bufferSize.height)
        orientTexture(width, height)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releaseCameraSurface()
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    @RequiresApi(33)
    private fun applySharedLook(look: Look) {
        val shader = RuntimeShader(PreviewLookShader)
        val values = renderer.displayLook(look.nativeId)
        shader.setFloatUniform("look", values.copyOfRange(0, 4))
        shader.setFloatUniform("curve", values.copyOfRange(4, 8))
        shader.setFloatUniform("hues", values.copyOfRange(8, 12))
        setLayerPaint(null)
        setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "finder"))
    }

    fun releaseCameraSurface() {
        val surface = cameraSurface ?: return
        cameraSurface = null
        onSurfaceReleased(surface)
        surface.release()
    }

    private fun orientTexture(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val turn = when (displayRotation) {
            Surface.ROTATION_90 -> -90f
            Surface.ROTATION_180 -> -180f
            Surface.ROTATION_270 -> -270f
            else -> 0f
        }
        // The camera buffer transform already applies the sensor orientation. Rotate
        // normalized texture coordinates only for display rotation, then fit the view.
        setTransform(Matrix().apply {
            setScale(1f / width, 1f / height)
            postRotate(turn, 0.5f, 0.5f)
            postScale(width.toFloat(), height.toFloat())
        })
    }
}
