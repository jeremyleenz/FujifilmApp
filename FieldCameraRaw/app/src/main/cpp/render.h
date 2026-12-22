#pragma once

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

RenderStats renderDng(const char* source, const char* destination, Recipe recipe, int maxEdge);

struct LinearRgb {
    float r, g, b;
};

// The editor retains only display-sized, linear samples. The LibRaw buffers are
// released before drawing the first frame.
class EditorPreview {
public:
    EditorPreview(const char* source, int maxEdge);
    int outputWidth() const { return width; }
    int outputHeight() const { return height; }
    void render(Recipe recipe, std::uint8_t* rgba, std::size_t stride) const;
    LinearRgb sample(int x, int y) const;

private:
    int width = 0, height = 0;
    std::vector<LinearRgb> samples;
};
