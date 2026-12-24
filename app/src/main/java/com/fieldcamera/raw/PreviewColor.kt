package com.fieldcamera.raw

// A display-referred approximation for the camera's preview stream. The RAW renderer
// supplies the actual scene-referred tone curve, detail and grain after capture.
internal fun previewColorMatrix(look: Look): FloatArray {
    val tuning = when (look) {
        Look.Natural -> PreviewTuning(0.95f, 0.98f, 1f, 1f, 2f)
        Look.Muted -> PreviewTuning(0.60f, 0.93f, 1.016f, 0.984f, 0f)
        Look.Warm -> PreviewTuning(0.88f, 0.93f, 1.065f, 0.93f, 5f)
        Look.Monochrome -> PreviewTuning(0f, 1.04f, 1f, 1f, -6f)
        Look.Daylight -> PreviewTuning(.98f, 1.01f, 1f, 1f, -1f)
        Look.Marigold -> PreviewTuning(.99f, .97f, 1.055f, .925f, 6f)
        Look.Linen -> PreviewTuning(.82f, .89f, 1.021f, .976f, 15f)
        Look.Postcard -> PreviewTuning(1.07f, 1.10f, 1.014f, .99f, -14f)
        Look.Slate -> PreviewTuning(.68f, 1.06f, 1.008f, .99f, -10f)
        Look.Alpine -> PreviewTuning(1.19f, 1.08f, 1f, 1.005f, -9f)
        Look.Silver -> PreviewTuning(0f, 1.14f, 1f, 1f, -16f)
    }
    val luminance = if (look.monochrome) {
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
            this[channel * 5 + 4] = tuning.offset + if (look == Look.Slate) (channel - 1) * 3f else 0f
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

/** Linear sRGB companion to film::grade. Coefficients come from the native profile. */
internal const val PreviewLookShader = """
    uniform shader finder;
    uniform float4 look;
    uniform float4 curve;
    uniform float4 hues;

    half4 main(float2 xy) {
        half4 src = finder.eval(xy);
        if (src.a <= 0.0) return half4(0.0);
        float3 rgb = toLinearSrgb(src.rgb / src.a);
        const float3 luma = float3(0.2126, 0.7152, 0.0722);
        float y = clamp(dot(rgb, mix(luma, float3(0.30, 0.58, 0.12), look.w)), 0.0, 1.0);
        float tone = clamp(y + (1.0 - y) * (curve.y + y * (curve.w +
            curve.x * (y - 0.22) / (y + 0.28))) - curve.z * y * y, 0.0, 1.0);
        float sun = clamp((y - 0.025) / 0.38, 0.0, 1.0);
        float warmth = mix(look.y, look.z, sun) * y * (1.0 - y);
        float3 masks = max(rgb - max(rgb.gbr, rgb.brg), float3(0.0)) /
            (0.035 + max(rgb.r, max(rgb.g, rgb.b)));
        float sat = (look.x + dot(hues.xyz, masks * float3(masks.r, 1.0, 1.0))) *
            (1.0 - hues.w * clamp(1.0 - 18.0 * y, 0.0, 1.0));
        float3 d = (rgb - y) * sat + float3(0.87, -0.13, -1.13) * warmth;
        float pressure = max(max(d.r, max(d.g, d.b)) / max(1.0 - tone, 0.000001),
                             -min(d.r, min(d.g, d.b)) / max(tone, 0.000001));
        float k = pressure <= 0.85 ? 1.0 : (1.0 - 0.0225 / (pressure - 0.70)) / pressure;
        return half4(fromLinearSrgb(tone + k * d) * src.a, src.a);
    }
"""
