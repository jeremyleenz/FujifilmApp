#include "regional_match.h"

#include <algorithm>
#include <cmath>

namespace {
using RGB = LinearRgb;
using Grid = RegionalMatch::Grid;
constexpr int edge = RegionalMatch::edge;

float luma(RGB p) { return 0.2126f * p.r + 0.7152f * p.g + 0.0722f * p.b; }
float unit(float x) { return std::clamp(x, 0.f, 1.f); }
float square(float x) { return x * x; }

RGB mix(RGB a, RGB b, float t) {
    return {a.r + t * (b.r - a.r), a.g + t * (b.g - a.g), a.b + t * (b.b - a.b)};
}

float signal(float value) {
    const float above = std::max(0.f, value - 0.75f);
    return std::sqrt(std::max(0.f, value - above + above / (1.f + 4.f * above)));
}

float referenceSignal(int code) {
    const float v = code / 255.f;
    return v <= 0.04045f ? std::sqrt(v / 12.92f) : std::pow((v + 0.055f) / 1.055f, 1.2f);
}

struct Alignment {
    int flip = 0, dx = 0, dy = 0;
    float score = 0.f;

    int index(int x, int y) const {
        x += dx;
        y += dy;
        if (x < 0 || x >= edge || y < 0 || y >= edge) return -1;
        if (flip & 4) std::swap(x, y);
        if (flip & 2) y = edge - 1 - y;
        if (flip & 1) x = edge - 1 - x;
        return y * edge + x;
    }
};

// PixelCopy can present the camera transform, while YUV is in sensor order.
// Evaluate all orientations and small hand movements. Do not warp the RAW.
Alignment align(const Grid& source, const Grid& target) {
    Alignment best;
    for (int flip = 0; flip < 8; ++flip) {
        for (int dy = -2; dy <= 2; ++dy) {
            for (int dx = -2; dx <= 2; ++dx) {
                Alignment candidate{flip, dx, dy};
                double a = 0, b = 0, aa = 0, ab = 0, bb = 0;
                int count = 0;
                for (int y = 0; y < edge; ++y) {
                    for (int x = 0; x < edge; ++x) {
                        const int j = candidate.index(x, y);
                        if (j < 0) continue;
                        const float u = luma(source[y * edge + x]), v = luma(target[j]);
                        a += u; b += v; aa += u * u; ab += u * v; bb += v * v;
                        ++count;
                    }
                }
                const double va = aa - a * a / count, vb = bb - b * b / count;
                if (std::min(va, vb) < 0.001 * count) continue;
                candidate.score = static_cast<float>((ab - a * b / count) / std::sqrt(va * vb))
                                  - 0.005f * (std::abs(dx) + std::abs(dy));
                if (candidate.score > best.score) best = candidate;
            }
        }
    }
    return best;
}

float error(RGB a, RGB b) {
    return std::abs(a.r - b.r) + std::abs(a.g - b.g) + std::abs(a.b - b.b);
}

// Multiplicative in linear light, with a smooth limit near black and white.
// This leaves true black, detail and recoverable highlight headroom intact.
float gain(float v, float delta) {
    return 1.f + std::clamp(delta / (v + 0.035f), -0.5f, 0.65f) * unit((1.f - v) * 5.f);
}

bool validation(int x, int y) { return (x + 2 * y) % 4 == 0; }
} // namespace

LinearRgb RegionalMatch::measure(LinearRgb scene) {
    return {signal(scene.r), signal(scene.g), signal(scene.b)};
}

bool RegionalMatch::fit(const Grid& base, const std::vector<int>& reference) {
    field.clear();
    if (base.size() != edge * edge || reference.size() != base.size()) return false;
    Grid target;
    target.reserve(reference.size());
    for (const int pixel : reference) {
        if (pixel < 0 || pixel > 0xffffff) return false;
        target.push_back({referenceSignal(pixel >> 16), referenceSignal((pixel >> 8) & 255),
                          referenceSignal(pixel & 255)});
    }
    const auto transform = align(base, target);
    if (transform.score < 0.84f) return false;

    // Bilateral grid. Samples across a strong luminance edge contribute little
    // to one another. Reject large residuals from moving subjects or parallax.
    field.resize(side * side * bins);
    std::vector<float> weights(field.size(), 0.40f);
    for (int y = 0; y < edge; ++y) {
        for (int x = 0; x < edge; ++x) {
            const int j = transform.index(x, y);
            if (j < 0 || validation(x, y)) continue;
            const RGB a = base[y * edge + x], b = target[j];
            const float confidence = unit((0.22f - std::abs(luma(a) - luma(b))) / 0.12f)
                                   * unit((0.62f - error(a, b)) / 0.32f);
            if (confidence <= 0.f) continue;
            const float fx = (x + 0.5f) * (side - 1) / edge;
            const float fy = (y + 0.5f) * (side - 1) / edge;
            const float fz = luma(a) * (bins - 1);
            for (int v = std::max(0, int(fy) - 1); v <= std::min(side - 1, int(fy) + 2); ++v) {
                for (int u = std::max(0, int(fx) - 1); u <= std::min(side - 1, int(fx) + 2); ++u) {
                    const float dist = square(fx - u) + square(fy - v);
                    for (int k = std::max(0, int(fz) - 1); k <= std::min(bins - 1, int(fz) + 2); ++k) {
                        const float w = confidence * std::exp(-0.85f * dist - 1.3f * square(fz - k));
                        const int idx = (v * side + u) * bins + k;
                        weights[idx] += w;
                        auto& p = field[idx];
                        p.r += w * (b.r - a.r);
                        p.g += w * (b.g - a.g);
                        p.b += w * (b.b - a.b);
                    }
                }
            }
        }
    }
    for (size_t i = 0; i < field.size(); ++i) {
        auto& p = field[i];
        const auto bounded = [w = weights[i]](float v) { return std::clamp(v / w, -0.14f, 0.14f); };
        p = {bounded(p.r), bounded(p.g), bounded(p.b)};
    }

    // Require an improvement on regions excluded from the colour fit.
    double before = 0, after = 0;
    for (int y = 0; y < edge; ++y) {
        for (int x = 0; x < edge; ++x) {
            const int j = transform.index(x, y);
            if (j < 0 || !validation(x, y)) continue;
            const RGB a = base[y * edge + x];
            const auto d = lookup((x + 0.5f) / edge, (y + 0.5f) / edge, luma(a));
            const RGB adjusted{a.r * gain(a.r, d.r), a.g * gain(a.g, d.g), a.b * gain(a.b, d.b)};
            before += error(a, target[j]);
            after += error(adjusted, target[j]);
        }
    }
    if (after >= 0.97 * before) field.clear();
    return active();
}

LinearRgb RegionalMatch::lookup(float x, float y, float brightness) const {
    const float fx = x * (side - 1), fy = y * (side - 1), fz = unit(brightness) * (bins - 1);
    const int i = std::min(int(fx), side - 2), j = std::min(int(fy), side - 2);
    const int k = std::min(int(fz), bins - 2);
    const auto corner = [&](int u, int v) {
        const int idx = (v * side + u) * bins + k;
        return mix(field[idx], field[idx + 1], fz - k);
    };
    return mix(mix(corner(i, j), corner(i+1, j), fx - i),
               mix(corner(i, j+1), corner(i+1, j+1), fx - i), fy - j);
}

LinearRgb RegionalMatch::correct(LinearRgb scene, float x, float y) const {
    if (!active()) return scene;
    const auto p = measure(scene);
    const auto d = lookup(unit(x), unit(y), luma(p));
    return {scene.r * square(gain(p.r, d.r)), scene.g * square(gain(p.g, d.g)),
            scene.b * square(gain(p.b, d.b))};
}
