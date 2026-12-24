#include "dng_decoder.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace {

struct BigEndianReader {
    const std::uint8_t* bytes;
    std::size_t remaining;

    std::uint32_t integer() {
        std::uint32_t value = 0;
        for (int i = 0; i < 4; ++i) value = (value << 8) | *bytes++;
        remaining -= 4;
        return value;
    }

    double real() {
        const std::uint64_t high = integer();
        const std::uint64_t bits = (high << 32) | integer();
        double value;
        std::memcpy(&value, &bits, sizeof(value));
        return value;
    }
};

struct GainMap {
    unsigned top, left, bottom, right, rowPitch, colPitch, rows, cols;
    double ySpacing, xSpacing, yOrigin, xOrigin;
    std::vector<float> gains;
};

std::vector<GainMap> readMaps(const libraw_dng_rawopcode_t& opcode, const libraw_image_sizes_t& size) {
    if (!opcode.data || opcode.len < 4) return {};
    BigEndianReader list{static_cast<const std::uint8_t*>(opcode.data), opcode.len};
    const auto count = list.integer();
    if (count > 64) return {};

    std::vector<GainMap> maps;
    for (unsigned i = 0; i < count; ++i) {
        if (list.remaining < 16) return {};
        const auto id = list.integer();
        list.integer(); // DNG version
        list.integer(); // Flags
        const auto length = list.integer();
        if (length > list.remaining) return {};
        BigEndianReader payload{list.bytes, length};
        list.bytes += length;
        list.remaining -= length;
        // DNG OpcodeList2 GainMap, one plane in a Bayer mosaic.
        if (id != 9) continue;
        if (length < 76) return {};
        GainMap map{};
        map.top = payload.integer();
        map.left = payload.integer();
        map.bottom = payload.integer();
        map.right = payload.integer();
        const auto plane = payload.integer();
        const auto planes = payload.integer();
        map.rowPitch = payload.integer();
        map.colPitch = payload.integer();
        map.rows = payload.integer();
        map.cols = payload.integer();
        map.ySpacing = payload.real();
        map.xSpacing = payload.real();
        map.yOrigin = payload.real();
        map.xOrigin = payload.real();
        const auto mapPlanes = payload.integer();
        if (plane != 0 || planes != 1 || mapPlanes != 1 ||
            map.bottom <= map.top || map.right <= map.left ||
            map.bottom > size.raw_height || map.right > size.raw_width ||
            !map.rowPitch || !map.colPitch || map.rowPitch > 2 || map.colPitch > 2 ||
            !map.rows || !map.cols || map.rows > 256 || map.cols > 256 ||
            map.rows * map.cols * 4u != payload.remaining ||
            !std::isfinite(map.ySpacing) || map.ySpacing < 1e-6 ||
            !std::isfinite(map.xSpacing) || map.xSpacing < 1e-6 ||
            !std::isfinite(map.yOrigin) || !std::isfinite(map.xOrigin)) return {};

        map.gains.resize(map.rows * map.cols);
        for (auto& gain : map.gains) {
            const auto bits = payload.integer();
            std::memcpy(&gain, &bits, sizeof(gain));
            if (!std::isfinite(gain) || gain < 0.125f || gain > 8.f) return {};
        }
        maps.push_back(std::move(map));
        if (maps.size() > 4) return {};
    }
    return maps;
}

struct Interpolation {
    unsigned cell, next;
    float fraction;
};

Interpolation coordinate(unsigned pixel, unsigned extent, double origin, double spacing, unsigned cells) {
    const auto position = std::clamp(((pixel + 0.5) / extent - origin) / spacing, 0.0, cells - 1.0);
    const auto cell = static_cast<unsigned>(position);
    return {cell, std::min(cell + 1, cells - 1), static_cast<float>(position - cell)};
}

} // namespace

DngDecoder::DngDecoder() {
    callbacks.pre_scalecolors_cb = applyLensShading;
}

void DngDecoder::applyLensShading(void* context) {
    auto& decoder = *static_cast<DngDecoder*>(static_cast<LibRaw*>(context));
    auto& data = decoder.imgdata;
    const auto& size = data.sizes;
    if (data.idata.filters < 1000 || !data.image || !data.color.maximum) return;
    const auto maps = readMaps(data.color.dng_levels.rawopcodes[1], size);
    if (maps.empty()) return;

    // LibRaw has subtracted black. Every CFA site is still in a separate
    // channel, including both greens in half-size Bayer development.
    const auto shift = data.params.half_size ? 1 : 0;
    unsigned brightest = data.color.maximum;
    for (const auto& map : maps) {
        const unsigned left = std::max<unsigned>(map.left, size.left_margin);
        const unsigned top = std::max<unsigned>(map.top, size.top_margin);
        const unsigned right = std::min<unsigned>(map.right, size.left_margin + size.width);
        const unsigned bottom = std::min<unsigned>(map.bottom, size.top_margin + size.height);
        if (left >= right || top >= bottom) continue;
        const unsigned xStart = left + (map.colPitch - (left - map.left) % map.colPitch) % map.colPitch;
        const unsigned yStart = top + (map.rowPitch - (top - map.top) % map.rowPitch) % map.rowPitch;
        std::vector<Interpolation> horizontal;
        for (unsigned x = xStart; x < right; x += map.colPitch) {
            horizontal.push_back(coordinate(x, size.raw_width, map.xOrigin, map.xSpacing, map.cols));
        }

        for (unsigned y = yStart; y < bottom; y += map.rowPitch) {
            const auto v = coordinate(y, size.raw_height, map.yOrigin, map.ySpacing, map.rows);
            const auto row = y - size.top_margin;
            for (unsigned x = xStart; x < right; x += map.colPitch) {
                const auto col = x - size.left_margin;
                const auto u = horizontal[(x - xStart) / map.colPitch];
                const float g00 = map.gains[v.cell * map.cols + u.cell];
                const float g01 = map.gains[v.cell * map.cols + u.next];
                const float g10 = map.gains[v.next * map.cols + u.cell];
                const float g11 = map.gains[v.next * map.cols + u.next];
                const float gain0 = g00 + (g01 - g00) * u.fraction;
                const float gain1 = g10 + (g11 - g10) * u.fraction;
                const float gain = gain0 + (gain1 - gain0) * v.fraction;
                auto& pixel = data.image[(row >> shift) * size.iwidth + (col >> shift)][decoder.COLOR(row, col)];
                pixel = static_cast<unsigned short>(std::min(65535.f, pixel * gain + 0.5f));
                brightest = std::max<unsigned>(brightest, pixel);
            }
        }
    }
    // Reserve space for corrected highlights in LibRaw's 16-bit output.
    // Restore this normalization in floating point after conversion.
    decoder.lensShadingHeadroom = static_cast<float>(brightest) / data.color.maximum;
    data.color.maximum = brightest;
}
