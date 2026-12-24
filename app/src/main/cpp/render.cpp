#include "render.h"
#include "film.h"
#include "regional_match.h"
#include "dng_decoder.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <setjmp.h>
#include <optional>
#include <stdexcept>
#include <string>
#include <vector>
#include <thread>
extern "C" {
#include <jpeglib.h>
}

DisplayLook displayLook(int look) {
    constexpr DisplayLook styles[] = {
        {0.96f, 0.00f, 0.05f, false},
        {0.68f, 0.025f, -0.15f, false},
        {0.90f, 0.11f, -0.10f, false},
        {0.f, 0.f, 0.24f, true},
    };
    return styles[std::clamp(look, 0, 3)];
}

namespace {
using RGB = LinearRgb;

struct Look {
    float saturation, warmth, shadows, shoulder, chromaSmoothing, detail, grain;
};

// Preserve versions 1–4 for existing DNGs and capture resets.
constexpr Look legacyLooks[] = {
    {0.96f, 0.003f, 0.03f, 0.65f, 0.08f, 0.00f, 0.0f}, // Natural
    {0.72f, 0.025f, 0.15f, 0.56f, 0.16f, 0.03f, 0.65f}, // Muted
};

// Saturation, warmth, toe, shoulder, shadow chroma smoothing, detail, grain.
constexpr Look looks[] = {
    {0.95f, 0.000f, 0.03f, 0.57f, 0.30f, 0.00f, 0.0f}, // Natural
    {0.60f, 0.033f, 0.18f, 0.44f, 0.38f, 0.00f, 1.0f}, // Muted
    {0.88f, 0.145f, 0.06f, 0.46f, 0.32f, 0.01f, 1.5f}, // Warm
    {0.00f, 0.000f, 0.28f, 0.62f, 0.20f, 0.07f, 3.5f}, // Monochrome
};

float luminance(RGB rgb) {
    return 0.2126f * rgb.r + 0.7152f * rgb.g + 0.0722f * rgb.b;
}

float unit(float value) { return std::clamp(value, 0.0f, 1.0f); }

class Image {
public:
    Image(const DngDecoder& raw, const std::array<int, 4>& crop)
        : pixels(raw.imgdata.image), width(raw.imgdata.sizes.width), height(raw.imgdata.sizes.height),
          flip(raw.imgdata.sizes.flip & 7), scale(raw.lensShadingHeadroom) {
        const int left = crop[0] * static_cast<std::int64_t>(width) / 1000000;
        const int top = crop[1] * static_cast<std::int64_t>(height) / 1000000;
        const int right = (crop[2] * static_cast<std::int64_t>(width) + 500000) / 1000000;
        const int bottom = (crop[3] * static_cast<std::int64_t>(height) + 500000) / 1000000;
        if (left >= 0 && top >= 0 && right <= width && bottom <= height &&
            left < right && top < bottom) {
            xOffset = left;
            yOffset = top;
            cropWidth = right - left;
            cropHeight = bottom - top;
        }
    }

    int outputWidth() const { return flip & 4 ? cropHeight : cropWidth; }
    int outputHeight() const { return flip & 4 ? cropWidth : cropHeight; }

    RGB sample(int x, int y) const {
        x = std::clamp(x, 0, outputWidth() - 1);
        y = std::clamp(y, 0, outputHeight() - 1);
        if (flip & 4) std::swap(x, y);
        if (flip & 2) y = cropHeight - 1 - y;
        if (flip & 1) x = cropWidth - 1 - x;
        const auto& pixel = pixels[static_cast<size_t>(y + yOffset) * width + x + xOffset];
        const float r = pixel[0] / 65535.f * scale;
        const float g = pixel[1] / 65535.f * scale;
        const float b = pixel[2] / 65535.f * scale;
        // Inverse of LibRaw's ProPhoto D65 output matrix, to linear sRGB D65.
        return {2.0341926f * r - 0.7274198f * g - 0.3067655f * b,
               -0.2288108f * r + 1.2317292f * g - 0.0029216f * b,
               -0.0085649f * r - 0.1532726f * g + 1.1618390f * b};
    }

private:
    const unsigned short (*pixels)[4];
    int width, height, flip;
    int xOffset = 0, yOffset = 0, cropWidth = width, cropHeight = height;
    float scale;
};

struct Rendering {
    Look look;
    float gain;
    float midtoneLift;
    bool legacyCurve;
    bool monochrome;
    float filter;
    bool usesDisplayLook = false;
    DisplayLook display{};
    std::optional<film::Profile> filmProfile;
};

Rendering parameters(Recipe recipe, float whiteBalanceScale) {
    const bool current = recipe.version >= 5;
    const float strength = unit(recipe.strength);
    const float tone = std::clamp(recipe.tone, -1.0f, 1.0f);
    const float colour = std::clamp(recipe.colour, -1.0f, 1.0f);
    if (recipe.version >= 6) {
        const bool base = strength == 0.f;
        const Look neutral{1.f, 0.f, 0.05f, 0.72f, 0.34f, 0.f, 0.f};
        const float gain = whiteBalanceScale * std::exp2(std::clamp(recipe.exposure, -4.f, 4.f));
        if (recipe.version == film::version) {
            auto profile = film::profile(recipe.look);
            if (!profile.monochrome) {
                profile.shadows += 0.20f * colour;
                profile.sunlight += 0.32f * colour;
            }
            profile.contrast += 0.42f * tone;
            Rendering result{neutral, gain, 0.12f, false, false, colour, !base, {}, profile};
            if (!base) result.look.grain = profile.grain;
            return result;
        }
        auto display = displayLook(recipe.look);
        if (!display.monochrome) display.warmth += 0.14f * colour;
        display.contrast = std::clamp(display.contrast + 0.35f * tone, -0.6f, 0.6f);
        return {neutral, gain, 0.12f, false, false, colour, !base, display};
    }
    const Look& preset = current ? looks[recipe.look] : legacyLooks[recipe.look];
    if (current) {
        // The version 5 plan evaluates only the two endpoints. Style controls never
        // affect the shared base, including the channel mix used by Monochrome.
        const bool base = strength == 0.0f;
        const bool mono = !base && recipe.look == 3;
        Look look = base ? Look{1.f, 0.f, 0.03f, 0.60f, 0.30f, 0.f, 0.f} : preset;
        if (!base) {
            if (!mono) look.warmth += 0.19f * colour;
            look.shadows += 0.22f * tone;
            look.shoulder += 0.12f * tone;
        }
        const float gain = whiteBalanceScale * std::exp2(std::clamp(recipe.exposure, -4.f, 4.f));
        const float lift = base ? 0.12f : (recipe.look == 1 ? 0.14f : 0.26f);
        return {look, gain, lift, false, mono, colour};
    }
    return {{1.0f + (preset.saturation - 1.0f) * strength,
             preset.warmth * strength + 0.19f * colour,
             0.03f + (preset.shadows - 0.03f) * strength + 0.18f * tone,
             0.65f + (preset.shoulder - 0.65f) * strength + 0.10f * tone,
             0.06f + (preset.chromaSmoothing - 0.06f) * strength,
             preset.detail * strength, preset.grain * strength},
            1.06f * std::exp2(std::clamp(recipe.exposure, -4.0f, 4.0f)),
            recipe.version == 2 ? 0.38f * (1.0f - strength) : 0.0f, true, false, 0.f};
}

struct RenderPlan {
    Rendering selected;
    Rendering neutral;
    float fraction;
    bool symmetricFilter;
    ExposureMatch match;
    float whiteBalanceScale;
};

RenderPlan renderPlan(Recipe recipe, float whiteBalanceScale, ExposureMatch match) {
    if (recipe.version < 1 || recipe.version > film::version || recipe.look < 0 ||
        (recipe.version == film::version
            ? recipe.look < film::firstId || recipe.look >= film::endId
            : recipe.look >= (recipe.version >= 5 ? 4 : 2)) ||
        !std::isfinite(recipe.colour) || !std::isfinite(recipe.tone) ||
        !std::isfinite(recipe.strength) || !std::isfinite(recipe.exposure)) {
        throw std::invalid_argument("Unsupported rendering recipe");
    }
    const bool symmetric = recipe.version >= 5;
    const float fraction = unit(recipe.strength);
    if (recipe.version < 3 || fraction >= 1.0f)
        return {parameters(recipe, whiteBalanceScale), {}, 1.0f, symmetric, match, whiteBalanceScale};

    Recipe base = recipe;
    base.strength = 0.0f;
    // Version 3 kept the Colour/Tone adjustments in the base. Version 4
    // blends the complete style while keeping editing exposure at both ends.
    if (base.version >= 4) {
        base.colour = 0.0f;
        base.tone = 0.0f;
    }
    const Rendering neutral = parameters(base, whiteBalanceScale);
    if (fraction <= 0.0f)
        return {neutral, {}, 1.0f, symmetric, match, whiteBalanceScale};

    recipe.strength = 1.0f;
    return {parameters(recipe, whiteBalanceScale), neutral, fraction, symmetric, match, whiteBalanceScale};
}

RGB renderColor(RGB rgb, const Rendering& style) {
    rgb.r *= 1.0f + style.look.warmth;
    rgb.b *= 1.0f - style.look.warmth;
    // A virtual colour filter changes tonal separation while keeping greys neutral.
    const float y0 = style.monochrome
        ? (0.30f + 0.16f * style.filter) * rgb.r + (0.58f - 0.07f * style.filter) * rgb.g
            + (0.12f - 0.09f * style.filter) * rgb.b
        : luminance(rgb);
    if (y0 <= 0.0f) return {};
    float scene = y0 * style.gain;
    if (!style.legacyCurve) {
        scene += style.midtoneLift * scene / (1.f + 2.f * scene);
    } else if (style.midtoneLift > 0.0f && scene < 1.0f) {
        scene += style.midtoneLift * scene * (1.0f - scene);
    }
    const float knee = style.look.shoulder;
    const float toe = scene * (1.0f - style.look.shadows / (1.0f + 10.0f * scene));
    const float above = std::max(toe - knee, 0.0f);
    const float displayY = toe <= knee ? toe : knee + above / (1.0f + above / (1.0f - knee));
    if (style.monochrome) return {displayY, displayY, displayY};
    const float ratio = displayY / std::max(y0, 1e-6f) * style.look.saturation;
    const RGB chroma{(rgb.r - y0) * ratio, (rgb.g - y0) * ratio, (rgb.b - y0) * ratio};
    const float highest = std::max({chroma.r, chroma.g, chroma.b});
    const float lowest = std::min({chroma.r, chroma.g, chroma.b});
    float gamut = 1.0f;
    if (highest > 0.0f) gamut = std::min(gamut, (1.0f - displayY) / highest);
    if (lowest < 0.0f) gamut = std::min(gamut, -displayY / lowest);
    return {displayY + chroma.r * gamut, displayY + chroma.g * gamut,
            displayY + chroma.b * gamut};
}

// Reproduce the original display transform for saved versions 6–8.
RGB applyDisplayLook(RGB rgb, const DisplayLook& look, float filter) {
    const float warmth = look.warmth * unit((luminance(rgb) - 0.015f) / 0.145f);
    rgb.r *= 1.f + warmth;
    rgb.b *= 1.f - warmth;
    const float y = look.monochrome
        ? (0.30f + 0.16f * filter) * rgb.r + (0.58f - 0.07f * filter) * rgb.g
            + (0.12f - 0.09f * filter) * rgb.b
        : luminance(rgb);
    const float level = unit(y);
    const float tone = level + look.contrast * level * (1.f - level) * (2.f * level - 1.f);
    return {unit(tone + (rgb.r - y) * look.saturation),
            unit(tone + (rgb.g - y) * look.saturation),
            unit(tone + (rgb.b - y) * look.saturation)};
}

inline RGB grade(RGB rgb, const Rendering& style) {
    if (!style.usesDisplayLook) return rgb;
    if (style.filmProfile) return film::grade(rgb, *style.filmProfile, style.filter);
    return applyDisplayLook(rgb, style.display, style.filter);
}

inline RGB developCalibrated(RGB sample, const RenderPlan& plan) {
    // Prepared samples have already been calibrated in linear light. Edit
    // exposure before rolling off highlights, and grade the base only once.
    const auto display = [gain = plan.selected.gain](float v) {
        v *= gain;
        const float excess = std::max(0.f, v - 0.75f);
        return v <= 0.75f ? v : 0.75f + excess / (1.f + 4.f * excess);
    };
    const RGB base{display(sample.r), display(sample.g), display(sample.b)};
    if (!plan.selected.usesDisplayLook) return base;
    const auto styled = grade(base, plan.selected);
    return {base.r + (styled.r - base.r) * plan.fraction,
            base.g + (styled.g - base.g) * plan.fraction,
            base.b + (styled.b - base.b) * plan.fraction};
}

template <typename Source>
RGB develop(const Source& image, int x, int y, const RenderPlan& plan) {
    const RGB sample = image.sample(x, y);
    if (plan.match.calibrated) return developCalibrated(sample, plan);
    const float guide = std::max(0.0f, luminance(sample));
    const float shadowWeight = unit(1.0f - 5.0f * guide);
    const auto needsNeighbors = [shadowWeight](const Rendering& style) {
        return style.look.chromaSmoothing * shadowWeight > 0.0f || style.look.detail > 0.0f;
    };
    const bool blend = plan.fraction < 1.0f;
    RGB mean{};
    float difference = 0.0f;
    float edgeWeight = 0.0f;
    if (needsNeighbors(plan.selected) || (blend && needsNeighbors(plan.neutral))) {
        const RGB left = image.sample(x - 1, y);
        const RGB right = image.sample(x + 1, y);
        mean = {(left.r + right.r) * 0.5f, (left.g + right.g) * 0.5f,
                (left.b + right.b) * 0.5f};
        if (plan.symmetricFilter) {
            const RGB up = image.sample(x, y - 1);
            const RGB down = image.sample(x, y + 1);
            mean = {0.5f * mean.r + 0.25f * (up.r + down.r),
                    0.5f * mean.g + 0.25f * (up.g + down.g),
                    0.5f * mean.b + 0.25f * (up.b + down.b)};
        }
        difference = guide - luminance(mean);
        edgeWeight = unit(1.0f - std::abs(difference) * 14.0f);
    }
    // In lifted shadows attenuate sensor noise before applying the curve.
    // Use the same local luminance correction for both style endpoints.
    const float linearY = guide * plan.whiteBalanceScale;
    const float noiseWeight = unit((plan.match.multiplier(linearY) - 3.f) / 10.f) *
        unit(1.f - 30.f * linearY) * unit(1.f - 100.f * std::abs(difference) * plan.whiteBalanceScale);
    const float noise = 0.8f * difference * noiseWeight;
    // In amplified low-signal areas a single RAW frame has unreliable chroma.
    // Average nearby chroma and fade it smoothly as signal approaches black.
    const float amplified = unit((plan.match.multiplier(linearY) - 2.f) / 6.f);
    const float darkChroma = amplified * unit(1.f - linearY / 0.025f);
    const float keepChroma = 1.f - 0.92f * darkChroma;
    const float correction = plan.match.multiplier(std::max(0.f, guide - noise) * plan.whiteBalanceScale);
    const auto apply = [&](const Rendering& style) {
        RGB rgb = sample;
        if (needsNeighbors(style)) {
            const float smooth = style.look.chromaSmoothing * shadowWeight;
            const float soften = (smooth + (1.f - smooth) * darkChroma) * edgeWeight;
            const float detail = std::clamp(difference, -0.04f, 0.04f) * style.look.detail - noise;
            rgb.r += soften * (mean.r + difference - rgb.r) + detail;
            rgb.g += soften * (mean.g + difference - rgb.g) + detail;
            rgb.b += soften * (mean.b + difference - rgb.b) + detail;
        }
        // Keep the channel mix available to the monochrome colour filter.
        if (!style.monochrome && darkChroma > 0.f) {
            const float y = luminance(rgb);
            rgb.r = y + (rgb.r - y) * keepChroma;
            rgb.g = y + (rgb.g - y) * keepChroma;
            rgb.b = y + (rgb.b - y) * keepChroma;
        }
        const RGB developed = renderColor(
            {rgb.r * correction * plan.match.redGain, rgb.g * correction,
             rgb.b * correction * plan.match.blueGain}, style);
        return grade(developed, style);
    };
    const RGB selected = apply(plan.selected);
    if (!blend) return selected;
    const RGB neutral = apply(plan.neutral);
    return {neutral.r + (selected.r - neutral.r) * plan.fraction,
            neutral.g + (selected.g - neutral.g) * plan.fraction,
            neutral.b + (selected.b - neutral.b) * plan.fraction};
}

const std::array<float, 4097>& srgbTable() {
    static const auto table = [] {
        std::array<float, 4097> values{};
        for (size_t i = 0; i < values.size(); ++i) {
            const float linear = static_cast<float>(i) / 4096.0f;
            values[i] = 255.0f * (linear <= 0.0031308f
                ? 12.92f * linear : 1.055f * std::pow(linear, 1.0f / 2.4f) - 0.055f);
        }
        return values;
    }();
    return table;
}

std::uint8_t encode(float linear, float grain) {
    const auto index = static_cast<int>(unit(linear) * 4096.0f + 0.5f);
    return static_cast<std::uint8_t>(std::clamp(srgbTable()[index] + grain + 0.5f, 0.0f, 255.0f));
}

// Match the capture look once per decode. The finder contributes brightness
// statistics only. Both endpoints of every edit use this same monotone curve.
ExposureMatch matchExposure(const Image& image, float wb, const CaptureLight& light) {
    const auto& target = light.deciles;
    if (light.look < 0 || light.look >= (light.neutralReference ? film::endId : film::firstId) || target.front() < 0 || target.back() > 255 ||
        target.back() - target.front() < 12 || !std::is_sorted(target.begin(), target.end())) {
        return {std::clamp(light.boostPercent, 100, 400) / 100.f, 0.f};
    }
    constexpr int grid = 64;
    std::array<float, grid * grid> levels;
    for (int y = 0; y < grid; ++y) {
        for (int x = 0; x < grid; ++x) {
            const int sx = (2 * x + 1) * image.outputWidth() / (2 * grid);
            const int sy = (2 * y + 1) * image.outputHeight() / (2 * grid);
            levels[y * grid + x] = std::max(0.f, wb * luminance(image.sample(sx, sy)));
        }
    }
    std::sort(levels.begin(), levels.end());
    const Rendering capture = light.neutralReference
        ? parameters({0, 6, 0.f, 0.f, 0.f, 0.f}, 1.f)
        : parameters({light.look, 5, 0.f, 0.f, 1.f, 0.f}, 1.f);
    ExposureMatch best;
    float bestCost = 1e9f;
    // Fit global gain and a bounded shadow lift. The latter adds at most
    // 0.24 linear light, even in bright skies. Ignore large outliers from
    // motion or framing differences with a Huber loss in display levels.
    for (int step = -8; step <= 24; ++step) {
        const float gain = std::exp2(step / 8.f);
        for (float lift = 0; lift + gain <= 40.f; lift += 0.5f) {
            const ExposureMatch candidate{gain, lift};
            float cost = 0.08f * step * step + 0.05f * lift * lift;
            for (size_t i = 0; i < target.size(); ++i) {
                const float scene = levels[(i + 1) * levels.size() / 10];
                const float v = scene * candidate.multiplier(scene);
                const auto code = encode(luminance(renderColor({v, v, v}, capture)), 0.f);
                const float error = std::abs(code - target[i]);
                cost += error <= 24.f ? error * error : 48.f * (error - 12.f);
            }
            if (cost < bestCost) {
                bestCost = cost;
                best = candidate;
            }
        }
    }
    if (light.neutralBalance[0] > 0 && light.neutralBalance[1] > 0) {
        double red = 0.0, blue = 0.0;
        int samples = 0;
        for (int y = 0; y < grid; ++y) {
            for (int x = 0; x < grid; ++x) {
                const auto rgb = image.sample((2 * x + 1) * image.outputWidth() / (2 * grid),
                                              (2 * y + 1) * image.outputHeight() / (2 * grid));
                const float scene = wb * luminance(rgb);
                const float display = scene * best.multiplier(scene);
                if (display < 0.07f || display > 0.55f || rgb.g <= 0.f) continue;
                const float r = rgb.r / rgb.g;
                const float b = rgb.b / rgb.g;
                if (r < 0.80f || r > 1.25f || b < 0.80f || b > 1.25f) continue;
                red += r;
                blue += b;
                ++samples;
            }
        }
        if (samples >= grid * grid / 16) {
            best.redGain = std::clamp(static_cast<float>(light.neutralBalance[0] * samples / (1000.0 * red)),
                                      0.91f, 1.10f);
            best.blueGain = std::clamp(static_cast<float>(light.neutralBalance[1] * samples / (1000.0 * blue)),
                                       0.91f, 1.10f);
        }
    }
    return best;
}

// Fit a monotone response to each channel instead of forcing shadows and
// highlights to follow a single exposure multiplier. No camera pixels survive.
class FinderCurve {
public:
    static constexpr std::array<int, 15> ranks{1, 3, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 97, 99};

    bool fit(std::vector<float>& samples, const int* codes) {
        if (codes[0] < 0 || codes[14] > 255 || !std::is_sorted(codes, codes + ranks.size()))
            return false;
        std::sort(samples.begin(), samples.end());
        for (size_t i = 0; i < ranks.size(); ++i) {
            const float x = samples[ranks[i] * samples.size() / 100];
            const float dx = x - input[last];
            if (dx < 0.00025f) continue;
            const float s = codes[i] / 255.f;
            const float y = s <= 0.04045f ? s / 12.92f : std::pow((s + 0.055f) / 1.055f, 2.4f);
            // Avoid vertical segments in noisy or clipped patches. Keep a
            // positive slope through repeated target codes to preserve detail.
            const float delta = std::clamp(y - output[last], 0.015f * dx, 40.f * dx);
            slope[last] = delta / dx;
            output[last + 1] = output[last] + delta;
            input[++last] = x;
        }
        if (last < 3) return false;
        slope[last] = std::clamp(slope[last - 1], 0.05f, 4.f);
        return true;
    }

    float apply(float value) const {
        if (value <= 0.f) return 0.f;
        size_t i = 0;
        while (i < last && input[i + 1] < value) ++i;
        const float y = output[i] + (value - input[i]) * slope[i];
        // Invert the display shoulder before applying editing EV. Continue
        // linearly above 95% to keep finite headroom for clipped references.
        if (y <= 0.75f) return y;
        if (y >= 0.95f) return 1.75f + 25.f * (y - 0.95f);
        return 0.75f + (y - 0.75f) / (1.f - 4.f * (y - 0.75f));
    }

private:
    size_t last = 0;
    std::array<float, ranks.size() + 1> input{}, output{}, slope{};
};

// Filter once while preparing the interactive buffer, or on demand when
// streaming an export. The same filter feeds the fit and the rendered image.
class PreparedImage : public Image {
public:
    PreparedImage(const DngDecoder& raw, const CaptureLight& light, float wb, int maxEdge)
        : Image(raw, light.crop), wb(wb) {
        if (light.channelLevels == std::array<int, 45>{}) return;
        downsampling = maxEdge > 0 && std::max(outputWidth(), outputHeight()) > maxEdge * 1.5f;
        prepareMeans(raw.imgdata.params.half_size);
        constexpr int grid = 96;
        std::array<std::vector<float>, 3> channels;
        for (auto& values : channels) values.reserve(grid * grid);
        for (int row = 0; row < grid; ++row) {
            for (int col = 0; col < grid; ++col) {
                const auto rgb = filtered((2 * col + 1) * outputWidth() / (2 * grid),
                                          (2 * row + 1) * outputHeight() / (2 * grid));
                channels[0].push_back(rgb.r);
                channels[1].push_back(rgb.g);
                channels[2].push_back(rgb.b);
            }
        }
        for (size_t i = 0; i < curves.size(); ++i) {
            if (!curves[i].fit(channels[i], light.channelLevels.data() + i * FinderCurve::ranks.size()))
                return;
        }
        calibrated = true;
        if (!light.regions.empty()) fitRegions(light.regions);
    }

    ExposureMatch calibration(const CaptureLight& light) const {
        if (!calibrated) return matchExposure(*this, wb, light);
        ExposureMatch result;
        result.calibrated = true;
        result.regional = regional.active();
        return result;
    }

    // The editor integrates the actual source footprint before applying
    // the colour curves. Do not blur the result a second time with filtered().
    RGB previewSample(int x, int y, RGB mean) const {
        if (!calibrated) return mean;
        const auto rgb = smoothColour(x, y, mean);
        const auto base = mapColour({rgb.r * wb, rgb.g * wb, rgb.b * wb});
        return regional.correct(base, (x + 0.5f) / outputWidth(), (y + 0.5f) / outputHeight());
    }

    RGB sample(int x, int y) const {
        if (!calibrated) return Image::sample(x, y);
        const RGB base = globalSample(x, y);
        return regional.correct(base, (x + 0.5f) / outputWidth(), (y + 0.5f) / outputHeight());
    }

private:
    RegionalMatch regional;

    void fitRegions(const std::vector<int>& reference) {
        constexpr int edge = RegionalMatch::edge;
        constexpr int steps = 4;
        RegionalMatch::Grid base(edge * edge);
        for (int y = 0; y < edge * steps; ++y) {
            for (int x = 0; x < edge * steps; ++x) {
                const int sx = (2 * x + 1) * outputWidth() / (2 * edge * steps);
                const int sy = (2 * y + 1) * outputHeight() / (2 * edge * steps);
                const auto rgb = RegionalMatch::measure(globalSample(sx, sy));
                auto& avg = base[(y / steps) * edge + x / steps];
                avg.r += rgb.r / (steps * steps);
                avg.g += rgb.g / (steps * steps);
                avg.b += rgb.b / (steps * steps);
            }
        }
        regional.fit(base, reference);
    }

    RGB globalSample(int x, int y) const {
        return mapColour(filtered(x, y));
    }

    RGB mapColour(RGB rgb) const {
        const RGB mapped{curves[0].apply(rgb.r), curves[1].apply(rgb.g), curves[2].apply(rgb.b)};
        // Below the sensor noise floor independent channel gains can turn
        // tiny black-level errors into colourful blotches. Protect bright colours.
        const float gray = luminance(mapped);
        const float fade = 0.65f * unit(1.f - luminance(rgb) / 0.025f) *
                           unit(1.f - std::max({mapped.r, mapped.g, mapped.b}) / 0.08f);
        return {mapped.r + fade * (gray - mapped.r), mapped.g + fade * (gray - mapped.g),
                mapped.b + fade * (gray - mapped.b)};
    }

private:
    float wb;
    bool downsampling = false, calibrated = false;
    std::array<FinderCurve, 3> curves;

    // A small grid of local RAW averages lets us estimate colour over a
    // wider area than detail without another full-resolution float image.
    int tile = 0, columns = 0, rows = 0;
    std::vector<RGB> means;

    void prepareMeans(bool halfSize) {
        tile = halfSize ? 4 : 8;
        columns = (outputWidth() + tile - 1) / tile;
        rows = (outputHeight() + tile - 1) / tile;
        means.resize(static_cast<size_t>(columns) * rows);
        for (int j = 0; j < rows; ++j) {
            for (int i = 0; i < columns; ++i) {
                RGB v{};
                for (int y = j * tile; y < (j + 1) * tile; ++y) {
                    for (int x = i * tile; x < (i + 1) * tile; ++x) {
                        const auto p = Image::sample(x, y);
                        v.r += p.r;
                        v.g += p.g;
                        v.b += p.b;
                    }
                }
                const float k = 1.f / (tile * tile);
                means[j * columns + i] = {v.r * k, v.g * k, v.b * k};
            }
        }
    }

    RGB smoothColour(int x, int y, RGB pixel) const {
        const float guide = std::max(0.f, luminance(pixel));
        const float shadow = unit(1.f - 5.f * guide * wb);
        if (shadow == 0.f) return pixel;
        const float tolerance = 0.004f / wb + 0.15f * guide;
        const float tx = (x + 0.5f) / tile, ty = (y + 0.5f) / tile;
        RGB sum{};
        float total = 0.f;
        for (int j = std::max(0, y / tile - 1); j <= std::min(rows - 1, y / tile + 1); ++j) {
            for (int i = std::max(0, x / tile - 1); i <= std::min(columns - 1, x / tile + 1); ++i) {
                const auto avg = means[j * columns + i];
                const float delta = (luminance(avg) - guide) / tolerance;
                const float spatial = (1.5f - std::abs(i + 0.5f - tx)) * (1.5f - std::abs(j + 0.5f - ty));
                const float weight = spatial / ((1.f + delta * delta) * (1.f + delta * delta));
                sum.r += weight * avg.r;
                sum.g += weight * avg.g;
                sum.b += weight * avg.b;
                total += weight;
            }
        }
        // Thin lines and strong edges may have no representative tile.
        if (total < 0.001f) return pixel;
        const float blend = shadow * unit(total * 2.f);
        const float meanY = luminance(sum) / total;
        const float detail = (guide - meanY) * (1.f - 0.42f * shadow);
        const auto channel = [&](float v, float weighted) {
            return v + blend * (weighted / total + detail - v);
        };
        return {channel(pixel.r, sum.r), channel(pixel.g, sum.g), channel(pixel.b, sum.b)};
    }

    RGB filtered(int x, int y) const {
        const auto centre = Image::sample(x, y);
        const float guide = std::max(0.f, luminance(centre));
        const float shadow = unit(1.f - 5.f * guide * wb);
        if (!downsampling && shadow == 0.f) return {centre.r * wb, centre.g * wb, centre.b * wb};

        // Average a small footprint before decimation. Weight neighbours by
        // luminance distance to avoid bleeding the bright side of an edge.
        const float tolerance = 0.006f / wb + guide * (downsampling ? 0.35f : 0.16f);
        const float variance = tolerance * tolerance;
        RGB sum{};
        float total = 0.f;
        for (int j = -1; j <= 1; ++j) {
            for (int i = -1; i <= 1; ++i) {
                const auto v = Image::sample(x + i, y + j);
                const float delta = luminance(v) - guide;
                const float spatial = (i == 0 ? 2.f : 1.f) * (j == 0 ? 2.f : 1.f);
                const float weight = spatial * variance / (variance + delta * delta);
                sum.r += weight * v.r;
                sum.g += weight * v.g;
                sum.b += weight * v.b;
                total += weight;
            }
        }
        const float meanY = luminance(sum) / total;
        const float retainLuma = downsampling ? 0.f : 1.f - 0.65f * shadow;
        const float retainChroma = downsampling ? 0.f : (1.f - shadow) * (1.f - shadow);
        const float detail = (retainLuma - retainChroma) * (guide - meanY);
        const auto channel = [&](float value, float weighted) {
            return retainChroma * value + (1.f - retainChroma) * weighted / total + detail;
        };
        const RGB avg{channel(centre.r, sum.r), channel(centre.g, sum.g), channel(centre.b, sum.b)};
        const auto rgb = smoothColour(x, y, avg);
        return {rgb.r * wb, rgb.g * wb, rgb.b * wb};
    }
};

float grainAt(int x, int y, float amount, const RGB& rgb, const RenderPlan& plan) {
    if (amount == 0.0f) return 0.0f;
    if (plan.selected.filmProfile) {
        const float y = unit(luminance(rgb));
        amount *= (1.f - y) * unit(14.f * y);
    }
    std::uint32_t value = (static_cast<std::uint32_t>(x) * 0x9e3779b9u) ^
                          (static_cast<std::uint32_t>(y) * 0x85ebca6bu);
    value ^= value >> 16;
    value *= 0x7feb352du;
    value ^= value >> 15;
    return (static_cast<float>(value & 255u) / 127.5f - 1.0f) * amount;
}

struct JpegError {
    jpeg_error_mgr base;
    jmp_buf jump;
};

void jpegError(j_common_ptr jpg) {
    auto* error = reinterpret_cast<JpegError*>(jpg->err);
    longjmp(error->jump, 1);
}

// Keep only one encoded row alive. All objects with destructors are allocated by the caller.
bool writeJpeg(FILE* file, const PreparedImage& image, int width, int height, const RenderPlan& plan,
               std::uint8_t* row) {
    jpeg_compress_struct jpg{};
    JpegError error{};
    jpg.err = jpeg_std_error(&error.base);
    error.base.error_exit = jpegError;
    if (setjmp(error.jump)) {
        jpeg_destroy_compress(&jpg);
        return false;
    }
    jpeg_create_compress(&jpg);
    jpeg_stdio_dest(&jpg, file);
    jpg.image_width = width;
    jpg.image_height = height;
    jpg.input_components = 3;
    jpg.in_color_space = JCS_RGB;
    jpeg_set_defaults(&jpg);
    jpeg_set_quality(&jpg, 96, TRUE);
    for (int i = 0; i < 3; ++i) {
        jpg.comp_info[i].h_samp_factor = 1;
        jpg.comp_info[i].v_samp_factor = 1;
    }
    jpeg_start_compress(&jpg, TRUE);
    const float grainAmount = plan.selected.look.grain * plan.fraction;
    for (int y = 0; y < height; ++y) {
        int sy = static_cast<int>((static_cast<std::int64_t>(2 * y + 1) * image.outputHeight()) / (2 * height));
        for (int x = 0; x < width; ++x) {
            int sx = static_cast<int>((static_cast<std::int64_t>(2 * x + 1) * image.outputWidth()) / (2 * width));
            const RGB rgb = develop(image, sx, sy, plan);
            const float grain = grainAt(sx, sy, grainAmount, rgb, plan);
            row[3 * x] = encode(rgb.r, grain);
            row[3 * x + 1] = encode(rgb.g, grain);
            row[3 * x + 2] = encode(rgb.b, grain);
        }
        JSAMPROW scan = row;
        jpeg_write_scanlines(&jpg, &scan, 1);
    }
    jpeg_finish_compress(&jpg);
    jpeg_destroy_compress(&jpg);
    return true;
}

void requireRaw(int result, const char* stage) {
    if (result != LIBRAW_SUCCESS) {
        throw std::runtime_error(std::string(stage) + " - " + libraw_strerror(result));
    }
}

float decodeDng(DngDecoder& raw, const char* source, int maxEdge) {
    requireRaw(raw.open_file(source), "DNG open");
    if (!raw.imgdata.idata.dng_version || !raw.imgdata.idata.filters ||
        raw.imgdata.idata.colors != 3 || raw.imgdata.sizes.raw_width == 0 ||
        raw.imgdata.sizes.raw_height == 0 ||
        static_cast<std::uint64_t>(raw.imgdata.sizes.raw_width) * raw.imgdata.sizes.raw_height > 100000000u)
        throw std::runtime_error("Expected a supported CFA DNG under 100 megapixels");

    auto& p = raw.imgdata.params;
    p.use_camera_matrix = 1;
    p.use_camera_wb = 1;
    p.use_auto_wb = 0;
    p.output_color = 4;
    p.output_bps = 16;
    p.gamm[0] = p.gamm[1] = 1.0;
    p.no_auto_bright = 1;
    p.adjust_maximum_thr = 0.0f;
    p.highlight = 2;
    p.user_qual = 3; // AHD for full-size Bayer development.
    p.half_size = maxEdge > 0 && std::max(raw.imgdata.sizes.width, raw.imgdata.sizes.height) > 2 * maxEdge;
    requireRaw(raw.unpack(), "RAW unpack");
    requireRaw(raw.dcraw_process(), "RAW development");
    if (!raw.imgdata.image || raw.imgdata.idata.colors != 3)
        throw std::runtime_error("RAW development did not produce RGB");

    // Highlight blending normalizes WB multipliers to the largest channel.
    // Restore green-referenced exposure in float, before rolling highlights off.
    const float green = raw.imgdata.color.pre_mul[1];
    const float greenScale = std::isfinite(green) && green > 0.f ? 1.f / std::clamp(green, 0.25f, 1.f) : 1.f;
    return greenScale;
}

float fittingScale(const Image& image, int maxEdge) {
    return maxEdge > 0
        ? std::min(1.0f, static_cast<float>(maxEdge) / std::max(image.outputWidth(), image.outputHeight()))
        : 1.0f;
}

// Overlap of an output pixel with consecutive pixels of the decoded DNG.
// Integer endpoints avoid drift at the last column and after rotation.
struct Footprint {
    int first, last, centre;
    float firstWeight, lastWeight, interiorWeight;

    float weight(int index) const {
        return index == first ? firstWeight : index == last ? lastWeight : interiorWeight;
    }
};

std::vector<Footprint> footprints(int source, int output) {
    std::vector<Footprint> spans(output);
    for (int i = 0; i < output; ++i) {
        const int begin = i * source, end = begin + source;
        const int first = begin / output, last = (end - 1) / output;
        const float inverse = 1.f / source;
        spans[i] = {first, last, (begin + end) / (2 * output),
                    first == last ? 1.f : ((first + 1) * output - begin) * inverse,
                    (end - last * output) * inverse, output * inverse};
    }
    return spans;
}

// Rows share read-only source data and have disjoint output. Bound work on
// large frames to three cores, with a serial fallback on constrained devices.
template<typename Operation>
void previewRows(int width, int height, Operation op) {
    int start = 0;
    std::array<std::thread, 2> helpers;
    if (width * height > 500000) {
        for (auto& helper : helpers) {
            const int end = start + height / 3;
            try {
                helper = std::thread(op, start, end);
            } catch (const std::system_error&) {
                break;
            }
            start = end;
        }
    }
    op(start, height);
    for (auto& helper : helpers) if (helper.joinable()) helper.join();
}
} // namespace

RenderStats renderDng(const char* source, const char* destination, Recipe recipe, int maxEdge,
                      const CaptureLight& light) {
    const auto started = std::chrono::steady_clock::now();
    if (maxEdge < 0 || std::strcmp(source, destination) == 0)
        throw std::invalid_argument("Render output must be separate from its source");
    DngDecoder raw;
    const float wb = decodeDng(raw, source, maxEdge);
    const PreparedImage image(raw, light, wb, maxEdge);
    const auto match = image.calibration(light);
    const RenderPlan plan = renderPlan(recipe, match.calibrated ? 1.f : wb, match);
    const float scale = fittingScale(image, maxEdge);
    const int width = std::max(1, static_cast<int>(image.outputWidth() * scale + 0.5f));
    const int height = std::max(1, static_cast<int>(image.outputHeight() * scale + 0.5f));
    std::vector<std::uint8_t> row(static_cast<size_t>(width) * 3);
    FILE* file = std::fopen(destination, "wbx");
    if (!file) throw std::runtime_error("Could not create a fresh JPEG output");
    const bool written = writeJpeg(file, image, width, height, plan, row.data());
    const int closed = std::fclose(file);
    if (!written || closed != 0) {
        std::remove(destination);
        throw std::runtime_error("JPEG write failed");
    }

    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started);
    return {width, height, elapsed.count()};
}

EditorPreview::EditorPreview(const char* source, int maxEdge, const CaptureLight& light) {
    if (maxEdge <= 0 || maxEdge > 1728) throw std::invalid_argument("Invalid editor preview size");
    DngDecoder raw;
    whiteBalanceScale = decodeDng(raw, source, maxEdge);
    // Preserve the original editor calibration across display sizes.
    const PreparedImage image(raw, light, whiteBalanceScale, 960);
    match = image.calibration(light);
    if (match.calibrated) whiteBalanceScale = 1.f;
    const float scale = fittingScale(image, maxEdge);
    width = std::max(1, static_cast<int>(image.outputWidth() * scale + 0.5f));
    height = std::max(1, static_cast<int>(image.outputHeight() * scale + 0.5f));
    samples.resize(static_cast<std::size_t>(width) * height);
    const Image& sourceImage = image;
    const auto cols = footprints(image.outputWidth(), width);
    const auto rows = footprints(image.outputHeight(), height);
    previewRows(width, height, [&](int start, int end) {
        for (int y = start; y < end; ++y) {
            const auto& row = rows[y];
            for (int x = 0; x < width; ++x) {
                const auto& col = cols[x];
                RGB mean{};
                for (int sy = row.first; sy <= row.last; ++sy) {
                    for (int sx = col.first; sx <= col.last; ++sx) {
                        const float weight = row.weight(sy) * col.weight(sx);
                        const auto rgb = sourceImage.sample(sx, sy);
                        mean.r += weight * rgb.r;
                        mean.g += weight * rgb.g;
                        mean.b += weight * rgb.b;
                    }
                }
                samples[static_cast<std::size_t>(y) * width + x] =
                    image.previewSample(col.centre, row.centre, mean);
            }
        }
    });
}

LinearRgb EditorPreview::sample(int x, int y) const {
    const auto row = std::clamp(y, 0, height - 1);
    const auto col = std::clamp(x, 0, width - 1);
    return samples[static_cast<std::size_t>(row) * width + col];
}

void EditorPreview::render(Recipe recipe, std::uint8_t* rgba, std::size_t stride,
                           int targetWidth, int targetHeight) const {
    if (targetWidth == 0 && targetHeight == 0) {
        targetWidth = width;
        targetHeight = height;
    }
    if (!rgba || targetWidth <= 0 || targetHeight <= 0 || targetWidth > width ||
        targetHeight > height || stride < static_cast<std::size_t>(targetWidth) * 4)
        throw std::invalid_argument("Invalid preview bitmap");
    const RenderPlan plan = renderPlan(recipe, whiteBalanceScale, match);
    const float grainAmount = plan.selected.look.grain * plan.fraction;
    const bool quick = targetWidth != width || targetHeight != height;
    previewRows(targetWidth, targetHeight, [&](int start, int end) {
        for (int y = start; y < end; ++y) {
            auto* row = rgba + static_cast<std::size_t>(y) * stride;
            const int sy = quick ? (2 * y + 1) * height / (2 * targetHeight) : y;
            for (int x = 0; x < targetWidth; ++x) {
                const int sx = quick ? (2 * x + 1) * width / (2 * targetWidth) : x;
                const RGB rgb = plan.match.calibrated
                    ? developCalibrated(samples[static_cast<std::size_t>(sy) * width + sx], plan)
                    : develop(*this, sx, sy, plan);
                const float grain = grainAt(sx, sy, grainAmount, rgb, plan);
                row[4 * x] = encode(rgb.r, grain);
                row[4 * x + 1] = encode(rgb.g, grain);
                row[4 * x + 2] = encode(rgb.b, grain);
                row[4 * x + 3] = 255;
            }
        }
    });
}
