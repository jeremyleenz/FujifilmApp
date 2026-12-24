package com.fieldcamera.raw

// A display-referred approximation for the camera's preview stream. The RAW renderer
// supplies the actual scene-referred tone curve, detail and grain after capture.
internal fun previewColorMatrix(look: Look): FloatArray {
    val tuning = when (look) {
        Look.Natural -> PreviewTuning(0.95f, 0.98f, 1f, 1f, 2f)
        Look.Muted -> PreviewTuning(0.60f, 0.93f, 1.016f, 0.984f, 0f)
        Look.Warm -> PreviewTuning(0.88f, 0.93f, 1.065f, 0.93f, 5f)
        Look.Monochrome -> PreviewTuning(0f, 1.04f, 1f, 1f, -6f)
    }
    val luminance = if (look == Look.Monochrome) {
        floatArrayOf(0.30f, 0.58f, 0.12f)
    } else {
        floatArrayOf(0.213f, 0.715f, 0.072f)
    }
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

/** Companion to applyDisplayLook in render.cpp. The coefficients come from the RAW engine. */
internal const val PreviewLookShader = """
    uniform shader finder;
    uniform float4 look;

    half4 main(float2 xy) {
        half4 src = finder.eval(xy);
        if (src.a <= 0.0) return half4(0.0);
        float3 rgb = toLinearSrgb(src.rgb / src.a);
        const float3 luma = float3(0.2126, 0.7152, 0.0722);
        float warmth = look.y * clamp((dot(rgb, luma) - 0.015) / 0.145, 0.0, 1.0);
        rgb *= float3(1.0 + warmth, 1.0, 1.0 - warmth);
        float y = dot(rgb, mix(luma, float3(0.30, 0.58, 0.12), look.w));
        float level = clamp(y, 0.0, 1.0);
        float tone = level + look.z * level * (1.0 - level) * (2.0 * level - 1.0);
        float3 result = clamp(tone + (rgb - y) * look.x, 0.0, 1.0);
        return half4(fromLinearSrgb(result) * src.a, src.a);
    }
"""
