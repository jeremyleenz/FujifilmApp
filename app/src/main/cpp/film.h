#pragma once

#include "render.h"
#include <algorithm>
#include <cmath>
#include <stdexcept>

namespace film {
constexpr int version = 9;
constexpr int firstId = 4;
struct Profile {
    float saturation, shadows, sunlight, monochrome;
    float contrast, lift, shoulder, midtones;
    float reds, greens, blues, shadowDenoise;
    float grain;
};

// Native IDs are stable recipe keys. The finder reads the first three
// groups of four coefficients through JNI. Grain is added after capture.
constexpr Profile profiles[] = {
    // sat    shadow  sun  mono   slope   floor    roll   mids    red   green  blue  NR   grain
    {0.98f,  0.00f, 0.00f, 0,    0.07f, 0.000f, 0.015f, 0.01f,  0.00f, 0.00f, 0.00f, .10f, 0.0f}, // Daylight
    {1.00f,  0.02f, 0.21f, 0,    0.09f, 0.004f, 0.045f, 0.10f,  0.06f,-0.14f,-0.12f, .20f, 2.8f}, // Marigold
    {0.82f,  0.00f, 0.07f, 0,   -0.18f, 0.003f, 0.075f, 0.08f,  0.12f,-0.06f,-0.05f, .28f, 1.2f}, // Linen
    {1.03f, -0.07f, 0.04f, 0,    0.40f, 0.000f, 0.025f, 0.00f,  0.25f,-0.18f, 0.19f, .16f, 1.5f}, // Postcard
    {0.68f, -0.17f, 0.01f, 0,    0.27f, 0.001f, 0.055f,-0.04f,  0.23f,-0.09f,-0.10f, .22f, 2.0f}, // Slate
    {1.10f, -0.02f, 0.00f, 0,    0.30f, 0.000f, 0.010f, 0.04f, -0.08f, 0.32f, 0.24f, .18f, 0.8f}, // Alpine
    {0.00f,  0.00f, 0.00f, 1,    0.52f, 0.001f, 0.035f, 0.07f,  0.00f, 0.00f, 0.00f, .00f, 4.2f}, // Silver
};
constexpr int endId = firstId + sizeof(profiles) / sizeof(Profile);

inline Profile profile(int id) {
    if (id < firstId || id >= endId) throw std::invalid_argument("Unknown film look");
    return profiles[id - firstId];
}

// Keep the same operations in PreviewLookShader. Input is developed linear
// sRGB. Balance shadows and sunlit areas independently, fading tint at white.
inline LinearRgb grade(LinearRgb c, const Profile& p, float filter) {
    const auto clamp = [](float v) { return std::clamp(v, 0.f, 1.f); };
    const float y = clamp(p.monochrome
        ? (.30f + .16f * filter) * c.r + (.58f - .07f * filter) * c.g + (.12f - .09f * filter) * c.b
        : .2126f * c.r + .7152f * c.g + .0722f * c.b);
    const float tone = clamp(y + (1.f - y) * (p.lift + y * (p.midtones +
        p.contrast * (y - .22f) / (y + .28f))) - p.shoulder * y * y);
    if (p.monochrome) return {tone, tone, tone};

    const float sun = clamp((y - .025f) / .38f);
    const float warmth = (p.shadows + (p.sunlight - p.shadows) * sun) * y * (1.f - y);
    // Primary dominance masks fade into neutrals. Distinguish reds from
    // peach/orange skin tones, and treat foliage independently of blue sky.
    const float scale = 1.f / (.035f + std::max({c.r, c.g, c.b}));
    const float red = std::max(0.f, c.r - std::max(c.g, c.b)) * scale;
    const float green = std::max(0.f, c.g - std::max(c.r, c.b)) * scale;
    const float blue = std::max(0.f, c.b - std::max(c.r, c.g)) * scale;
    const float sat = (p.saturation + p.reds * red * red + p.greens * green + p.blues * blue) *
        (1.f - p.shadowDenoise * clamp(1.f - 18.f * y));
    const float r = (c.r - y) * sat + .87f * warmth;
    const float g = (c.g - y) * sat - .13f * warmth;
    const float b = (c.b - y) * sat - 1.13f * warmth;
    // Compress all three channels together near the gamut boundary.
    const float pressure = std::max(std::max({r, g, b}) / std::max(1.f - tone, 1e-6f),
                                    std::max({-r, -g, -b}) / std::max(tone, 1e-6f));
    const float k = pressure <= .85f ? 1.f : (1.f - .0225f / (pressure - .70f)) / pressure;
    return {tone + k * r, tone + k * g, tone + k * b};
}
} // namespace film
