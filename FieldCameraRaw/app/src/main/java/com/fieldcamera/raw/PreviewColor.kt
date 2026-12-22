package com.fieldcamera.raw

// A display-referred approximation for the camera's preview stream. The RAW renderer
// supplies the actual scene-referred tone curve, detail and grain after capture.
internal fun previewColorMatrix(look: Look): FloatArray {
    val tuning = when (look) {
        Look.Natural -> PreviewTuning(0.96f, 0.98f, 1.006f, 0.994f, 1f)
        Look.Muted -> PreviewTuning(0.72f, 0.94f, 1.025f, 0.975f, -1.25f)
    }
    val luminance = floatArrayOf(0.213f, 0.715f, 0.072f)
    val channelGain = floatArrayOf(tuning.redGain, 1f, tuning.blueGain)
    return FloatArray(20).apply {
        for (channel in 0..2) {
            val gain = channelGain[channel] * tuning.contrast
            for (input in 0..2) {
                val mix = luminance[input] * (1f - tuning.saturation) +
                    if (input == channel) tuning.saturation else 0f
                this[channel * 5 + input] = mix * gain
            }
            this[channel * 5 + 4] = tuning.offset
        }
        this[18] = 1f
    }
}

private data class PreviewTuning(
    val saturation: Float,
    val contrast: Float,
    val redGain: Float,
    val blueGain: Float,
    val offset: Float,
)
