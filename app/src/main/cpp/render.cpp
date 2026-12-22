#include "render.h"
#include <libraw/libraw.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <setjmp.h>
#include <stdexcept>
#include <string>
#include <vector>
extern "C" {
#include <jpeglib.h>
}

namespace {
using RGB = LinearRgb;

struct Look {
    float saturation, warmth, shadows, shoulder, chromaSmoothing, detail, grain;
};

// Full-strength look parameters are shared across recipe versions.
constexpr Look looks[] = {
    {0.96f, 0.003f, 0.03f, 0.65f, 0.08f, 0.00f, 0.0f}, // Natural
    {0.72f, 0.025f, 0.15f, 0.56f, 0.16f, 0.03f, 0.65f}, // Muted
};

float luminance(RGB rgb) {
    return 0.2126f * rgb.r + 0.7152f * rgb.g + 0.0722f * rgb.b;
}

float unit(float value) { return std::clamp(value, 0.0f, 1.0f); }

class Image {
public:
    explicit Image(const libraw_data_t& data)
        : pixels(data.image), width(data.sizes.width), height(data.sizes.height),
          flip(data.sizes.flip & 7) {}

    int outputWidth() const { return flip & 4 ? height : width; }
    int outputHeight() const { return flip & 4 ? width : height; }

    RGB sample(int x, int y) const {
        x = std::clamp(x, 0, outputWidth() - 1);
        y = std::clamp(y, 0, outputHeight() - 1);
        if (flip & 4) std::swap(x, y);
        if (flip & 2) y = height - 1 - y;
        if (flip & 1) x = width - 1 - x;
        const auto& pixel = pixels[static_cast<size_t>(y) * width + x];
        const float r = pixel[0] / 65535.0f;
        const float g = pixel[1] / 65535.0f;
        const float b = pixel[2] / 65535.0f;
        // Inverse of LibRaw's ProPhoto D65 output matrix, to linear sRGB D65.
        return {2.0341926f * r - 0.7274198f * g - 0.3067655f * b,
               -0.2288108f * r + 1.2317292f * g - 0.0029216f * b,
               -0.0085649f * r - 0.1532726f * g + 1.1618390f * b};
    }

private:
    const unsigned short (*pixels)[4];
    int width, height, flip;
};

struct Rendering {
    Look look;
    float gain;
    float baseMidtoneLift;
};

Rendering parameters(Recipe recipe) {
    if (recipe.version < 1 || recipe.version > 4 || recipe.look < 0 || recipe.look >= 2 ||
        !std::isfinite(recipe.colour) || !std::isfinite(recipe.tone) ||
        !std::isfinite(recipe.strength) || !std::isfinite(recipe.exposure)) {
        throw std::invalid_argument("Unsupported rendering recipe");
    }
    const Look& preset = looks[recipe.look];
    const float strength = unit(recipe.strength);
    const float tone = std::clamp(recipe.tone, -1.0f, 1.0f);
    const float colour = std::clamp(recipe.colour, -1.0f, 1.0f);
    return {{1.0f + (preset.saturation - 1.0f) * strength,
             preset.warmth * strength + 0.19f * colour,
             0.03f + (preset.shadows - 0.03f) * strength + 0.18f * tone,
             0.65f + (preset.shoulder - 0.65f) * strength + 0.10f * tone,
             0.06f + (preset.chromaSmoothing - 0.06f) * strength,
             preset.detail * strength, preset.grain * strength},
            1.06f * std::exp2(std::clamp(recipe.exposure, -2.0f, 2.0f)),
            recipe.version == 2 ? 0.38f * (1.0f - strength) : 0.0f};
}

struct RenderPlan {
    Rendering selected;
    Rendering neutral;
    float fraction;
};

RenderPlan renderPlan(Recipe recipe) {
    const Rendering direct = parameters(recipe);
    const float fraction = unit(recipe.strength);
    if (recipe.version < 3 || fraction >= 1.0f)
        return {direct, {}, 1.0f};

    Recipe base = recipe;
    base.strength = 0.0f;
    // Version 3 kept the Colour/Tone adjustments in the base. Version 4
    // blends the complete style while keeping editing exposure at both ends.
    if (base.version >= 4) {
        base.colour = 0.0f;
        base.tone = 0.0f;
    }
    const Rendering neutral = parameters(base);
    if (fraction <= 0.0f)
        return {neutral, {}, 1.0f};

    recipe.strength = 1.0f;
    return {parameters(recipe), neutral, fraction};
}

RGB renderColor(RGB rgb, const Rendering& style) {
    rgb.r *= 1.0f + style.look.warmth;
    rgb.b *= 1.0f - style.look.warmth;
    const float y0 = luminance(rgb);
    if (y0 <= 0.0f) return {};
    float scene = y0 * style.gain;
    // Keep the original midtone treatment for saved version 2 recipes.
    if (style.baseMidtoneLift > 0.0f && scene < 1.0f) {
        scene += style.baseMidtoneLift * scene * (1.0f - scene);
    }
    const float knee = style.look.shoulder;
    const float toe = scene * (1.0f - style.look.shadows / (1.0f + 10.0f * scene));
    const float above = std::max(toe - knee, 0.0f);
    const float displayY = toe <= knee ? toe : knee + above / (1.0f + above / (1.0f - knee));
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

template <typename Source>
RGB develop(const Source& image, int x, int y, const RenderPlan& plan) {
    const RGB sample = image.sample(x, y);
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
        difference = guide - luminance(mean);
        edgeWeight = unit(1.0f - std::abs(difference) * 14.0f);
    }
    const auto apply = [&](const Rendering& style) {
        RGB rgb = sample;
        if (needsNeighbors(style)) {
            const float soften = style.look.chromaSmoothing * shadowWeight * edgeWeight;
            const float detail = std::clamp(difference, -0.04f, 0.04f) * style.look.detail;
            rgb.r += soften * (mean.r + difference - rgb.r) + detail;
            rgb.g += soften * (mean.g + difference - rgb.g) + detail;
            rgb.b += soften * (mean.b + difference - rgb.b) + detail;
        }
        return renderColor(rgb, style);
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

float grainAt(int x, int y, float amount) {
    if (amount == 0.0f) return 0.0f;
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
bool writeJpeg(FILE* file, const Image& image, int width, int height, const RenderPlan& plan,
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
            const float grain = grainAt(sx, sy, grainAmount);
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

void decodeDng(LibRaw& raw, const char* source, int maxEdge) {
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
}

float fittingScale(const Image& image, int maxEdge) {
    return maxEdge > 0
        ? std::min(1.0f, static_cast<float>(maxEdge) / std::max(image.outputWidth(), image.outputHeight()))
        : 1.0f;
}

int sampleCoordinate(int index, int sourceSize, int targetSize) {
    return static_cast<int>((static_cast<std::int64_t>(2 * index + 1) * sourceSize) / (2 * targetSize));
}
} // namespace

RenderStats renderDng(const char* source, const char* destination, Recipe recipe, int maxEdge) {
    const auto started = std::chrono::steady_clock::now();
    const RenderPlan plan = renderPlan(recipe);
    if (maxEdge < 0 || std::strcmp(source, destination) == 0)
        throw std::invalid_argument("Render output must be separate from its source");
    LibRaw raw;
    decodeDng(raw, source, maxEdge);
    const Image image(raw.imgdata);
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

EditorPreview::EditorPreview(const char* source, int maxEdge) {
    if (maxEdge <= 0 || maxEdge > 1280) throw std::invalid_argument("Invalid editor preview size");
    LibRaw raw;
    decodeDng(raw, source, maxEdge);
    const Image image(raw.imgdata);
    const float scale = fittingScale(image, maxEdge);
    width = std::max(1, static_cast<int>(image.outputWidth() * scale + 0.5f));
    height = std::max(1, static_cast<int>(image.outputHeight() * scale + 0.5f));
    samples.resize(static_cast<std::size_t>(width) * height);
    for (int y = 0; y < height; ++y) {
        const int sy = sampleCoordinate(y, image.outputHeight(), height);
        for (int x = 0; x < width; ++x) {
            const int sx = sampleCoordinate(x, image.outputWidth(), width);
            samples[static_cast<std::size_t>(y) * width + x] = image.sample(sx, sy);
        }
    }
}

LinearRgb EditorPreview::sample(int x, int y) const {
    const auto row = std::clamp(y, 0, height - 1);
    const auto col = std::clamp(x, 0, width - 1);
    return samples[static_cast<std::size_t>(row) * width + col];
}

void EditorPreview::render(Recipe recipe, std::uint8_t* rgba, std::size_t stride) const {
    if (!rgba || stride < static_cast<std::size_t>(width) * 4)
        throw std::invalid_argument("Invalid preview bitmap");
    const RenderPlan plan = renderPlan(recipe);
    const float grainAmount = plan.selected.look.grain * plan.fraction;
    for (int y = 0; y < height; ++y) {
        auto* row = rgba + static_cast<std::size_t>(y) * stride;
        for (int x = 0; x < width; ++x) {
            const RGB rgb = develop(*this, x, y, plan);
            const float grain = grainAt(x, y, grainAmount);
            row[4 * x] = encode(rgb.r, grain);
            row[4 * x + 1] = encode(rgb.g, grain);
            row[4 * x + 2] = encode(rgb.b, grain);
            row[4 * x + 3] = 255;
        }
    }
}
