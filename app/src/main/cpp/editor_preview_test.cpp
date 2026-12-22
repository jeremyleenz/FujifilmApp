#include "render.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <stdexcept>
#include <vector>

int main(int argc, char* argv[]) {
    if (argc < 2) return 2;
    try {
        const auto start = std::chrono::steady_clock::now();
        const EditorPreview preview(argv[1], argc > 2 ? std::atoi(argv[2]) : 960);
        const auto prepared = std::chrono::steady_clock::now();
        const auto width = static_cast<std::size_t>(preview.outputWidth());
        const auto height = static_cast<std::size_t>(preview.outputHeight());
        std::vector<std::uint8_t> baseline(width * height * 4);
        auto frame = baseline;
        const Recipe muted{1, 1, 0.f, 0.f, 1.f, 0.f};
        preview.render(muted, baseline.data(), width * 4);
        const auto firstFrame = std::chrono::steady_clock::now();
        const Recipe changes[] = {
            {1, 1, 0.55f, 0.f, 1.f, 0.f},
            {1, 1, 0.f, -0.45f, 1.f, 0.f},
            {1, 1, 0.f, 0.f, 0.25f, 0.f},
            {1, 1, 0.f, 0.f, 1.f, 0.6f},
        };
        for (const auto recipe : changes) {
            preview.render(recipe, frame.data(), width * 4);
            if (frame == baseline) throw std::runtime_error("Editor frame did not respond to a recipe change");
        }
        preview.render(muted, frame.data(), width * 4);
        if (frame != baseline) throw std::runtime_error("Editor preview failed to restore the original look");
        for (std::size_t i = 3; i < frame.size(); i += 4) {
            if (frame[i] != 255) throw std::runtime_error("Unexpected preview alpha");
        }
        const auto done = std::chrono::steady_clock::now();
        const auto render = [&](Recipe recipe) {
            std::vector<std::uint8_t> pixels(width * height * 4);
            preview.render(recipe, pixels.data(), width * 4);
            return pixels;
        };
        const auto linear = [](std::uint8_t encoded) {
            const double srgb = encoded / 255.0;
            return srgb <= 0.04045 ? srgb / 12.92 : std::pow((srgb + 0.055) / 1.055, 2.4);
        };
        const auto encode = [](double linear) {
            const double srgb = linear <= 0.0031308
                ? 12.92 * linear : 1.055 * std::pow(linear, 1.0 / 2.4) - 0.055;
            return static_cast<int>(std::round(255.0 * srgb));
        };
        const auto adjustedBase = render({1, 3, -1.f, 1.f, 0.f, 1.6f});
        if (adjustedBase != render({0, 1, -1.f, 1.f, 0.f, 1.6f}))
            throw std::runtime_error("Legacy zero strength should preserve the adjusted neutral base");
        const auto neutral = render({0, 4, 0.f, 0.f, 0.f, 1.6f});
        if (neutral != render({1, 4, -1.f, 1.f, 0.f, 1.6f}) ||
            neutral != render({0, 4, 1.f, -1.f, 0.f, 1.6f}))
            throw std::runtime_error("Style changed the version 4 preview at zero strength");
        if (neutral == adjustedBase || neutral == render({0, 4, 0.f, 0.f, 0.f, 0.f}))
            throw std::runtime_error("Version 4 base must exclude Colour/Tone and retain editing exposure");
        for (int look : {0, 1}) {
            const auto full = render({look, 4, -1.f, 1.f, 1.f, 1.6f});
            const auto half = render({look, 4, -1.f, 1.f, 0.5f, 1.6f});
            if (full == neutral || half == neutral || half == full)
                throw std::runtime_error("The preview did not respond to strength");
            if (full != render({look, 3, -1.f, 1.f, 1.f, 1.6f}))
                throw std::runtime_error("Full strength no longer matches the original look");
            int greatestError = 0;
            for (std::size_t i = 0; i < half.size(); ++i) {
                if (i % 4 == 3) continue;
                const int expected = encode((linear(neutral[i]) + linear(full[i])) * 0.5);
                greatestError = std::max(greatestError, std::abs(expected - half[i]));
            }
            // Output quantization and scaled Muted grain can move a channel by a few codes.
            if (greatestError > 3)
                throw std::runtime_error("The strength midpoint is not a linear-light mix of the endpoints");
            std::cout << (look == 0 ? "Natural" : "Muted")
                      << " strength midpoint: matched linear mix within " << greatestError
                      << " RGB levels\n";
        }
        using Ms = std::chrono::duration<double, std::milli>;
        std::cout << "Reusable preview " << width << "x" << height
                  << ": " << Ms(prepared - start).count() << " ms decode, "
                  << Ms(done - firstFrame).count() / 5 << " ms per adjustment on average\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
