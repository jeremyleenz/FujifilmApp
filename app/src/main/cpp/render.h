#pragma once

#include <array>
#include <cstdint>
#include <cstddef>
#include <vector>

struct Recipe {
    int look;
    int version;
    float colour;
    float tone;
    float strength;
    float exposure;
};

struct RenderStats {
    int width, height;
    std::int64_t elapsedMs;
};

struct DisplayLook {
    float saturation, warmth, contrast;
    bool monochrome;
};
DisplayLook displayLook(int look);

struct CaptureLight {
    int look = 0;
    int boostPercent = 100;
    std::array<int, 9> deciles{};
    bool neutralReference = false;
    std::array<int, 4> crop{0, 0, 1000000, 1000000};
    // Mean linear R/G and B/G from neutral midtones, in thousandths.
    std::array<int, 2> neutralBalance{};
    // R, G, B quantiles of the ungraded preview, in sRGB codes.
    std::array<int, 45> channelLevels{};
    std::vector<int> regions; // 32 x 32 packed RGB means, in stream order.
};

struct ExposureMatch {
    float gain = 1.f;
    float shadows = 0.f;
    float redGain = 1.f;
    float blueGain = 1.f;
    bool calibrated = false;
    bool regional = false;
    float multiplier(float linearY) const {
        if (shadows == 0.f) return gain;
        // Fade the lift into sensor black to keep deep shadows distinct.
        const float lift = shadows * linearY / (linearY + 0.004f);
        return gain + lift / (1.f + lift * linearY / 0.24f);
    }
};

RenderStats renderDng(const char* source, const char* destination, Recipe recipe, int maxEdge,
                      const CaptureLight& light = {});

struct LinearRgb {
    float r, g, b;
};

// The editor retains only display-sized, linear samples. The LibRaw buffers are
// released before drawing the first frame.
class EditorPreview {
public:
    EditorPreview(const char* source, int maxEdge, const CaptureLight& light = {});
    int outputWidth() const { return width; }
    int outputHeight() const { return height; }
    int calibrationMode() const { return match.regional ? 2 : match.calibrated ? 1 : 0; }
    void render(Recipe recipe, std::uint8_t* rgba, std::size_t stride,
                int targetWidth = 0, int targetHeight = 0) const;
    LinearRgb sample(int x, int y) const;

private:
    int width = 0, height = 0;
    float whiteBalanceScale = 1.f;
    ExposureMatch match;
    std::vector<LinearRgb> samples;
};
