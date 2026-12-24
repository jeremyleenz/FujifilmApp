#include "render.h"
#include "film.h"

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
        // The generated fixture decodes at full resolution at both sizes.
        // Each 2:1 output sample must include all four source values.
        if (width == 640 && height == 480) {
            const EditorPreview smaller(argv[1], 320);
            if (smaller.outputWidth() != 320 || smaller.outputHeight() != 240)
                throw std::runtime_error("Wrong downsampled editor dimensions");
            for (int y = 0; y < 240; ++y) {
                for (int x = 0; x < 320; ++x) {
                    LinearRgb mean{};
                    for (int dy = 0; dy < 2; ++dy) for (int dx = 0; dx < 2; ++dx) {
                        const auto pixel = preview.sample(2*x + dx, 2*y + dy);
                        mean.r += pixel.r * 0.25f;
                        mean.g += pixel.g * 0.25f;
                        mean.b += pixel.b * 0.25f;
                    }
                    const auto output = smaller.sample(x, y);
                    if (std::abs(mean.r - output.r) + std::abs(mean.g - output.g) +
                        std::abs(mean.b - output.b) > 1e-5f)
                        throw std::runtime_error("Editor lost source coverage during resampling");
                }
            }
        }
        std::vector<std::uint8_t> baseline(width * height * 4);
        auto frame = baseline;
        const Recipe muted{1, 5, 0.f, 0.f, 1.f, 0.f};
        preview.render(muted, baseline.data(), width * 4);
        const auto firstFrame = std::chrono::steady_clock::now();
        const Recipe changes[] = {
            {1, 5, 0.55f, 0.f, 1.f, 0.f},
            {1, 5, 0.f, -0.45f, 1.f, 0.f},
            {1, 5, 0.f, 0.f, 0.25f, 0.f},
            {1, 5, 0.f, 0.f, 1.f, 0.6f},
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
        const auto checkBlend = [&](int look, int version) {
            const auto base = render({version == film::version ? film::firstId : 0, version, 0.f, 0.f, 0.f, 1.6f});
            if (base != render({look, version, -1.f, 1.f, 0.f, 1.6f}))
                throw std::runtime_error("Look or style pad affected zero strength");
            const auto full = render({look, version, -1.f, 1.f, 1.f, 1.6f});
            const auto half = render({look, version, -1.f, 1.f, 0.5f, 1.6f});
            if (full == base || half == base || half == full)
                throw std::runtime_error("The preview did not respond to strength");
            if (version == 4 && full != render({look, 3, -1.f, 1.f, 1.f, 1.6f}))
                throw std::runtime_error("Full strength no longer matches the original look");
            int greatestError = 0;
            for (std::size_t i = 0; i < half.size(); ++i) {
                if (i % 4 == 3) continue;
                const int expected = encode((linear(base[i]) + linear(full[i])) * 0.5);
                greatestError = std::max(greatestError, std::abs(expected - half[i]));
            }
            // Output quantization and scaled grain can move a channel by a few codes.
            if (greatestError > 3)
                throw std::runtime_error("The strength midpoint is not a linear-light mix of the endpoints");
            std::cout << "Version " << version << " look " << look
                      << " midpoint error: " << greatestError << " RGB levels\n";
        };
        for (int look : {0, 1}) checkBlend(look, 4);
        for (int look : {0, 1, 2, 3}) {
            checkBlend(look, 5);
            checkBlend(look, 6);
            checkBlend(look, 7);
        }
        for (int id = film::firstId; id < film::endId; ++id) {
            checkBlend(id, film::version);
            const auto profile = film::profile(id);
            float last = -1.f;
            for (int i = 0; i <= 256; ++i) {
                const float v = i / 256.f;
                const auto pixel = film::grade({v,v,v}, profile, 0.f);
                const float y = .2126f * pixel.r + .7152f * pixel.g + .0722f * pixel.b;
                if (!(y > last && y <= 1.f))
                    throw std::runtime_error("Non-monotonic neutral wedge");
                last = y;
            }
        }
        const auto silverBlue = render({10, 9, -1.f, 0.f, 1.f, 0.f});
        const auto silverRed = render({10, 9, 1.f, 0.f, 1.f, 0.f});
        if (silverBlue == silverRed) throw std::runtime_error("Silver filter had no effect");
        const auto blue = render({3, 5, -1.f, 0.f, 1.f, 0.f});
        const auto red = render({3, 5, 1.f, 0.f, 1.f, 0.f});
        if (red == blue) throw std::runtime_error("Monochrome filter had no effect");
        for (const auto* pixels : {&blue, &red, &silverBlue, &silverRed}) {
            for (std::size_t i = 0; i < pixels->size(); i += 4) {
                if ((*pixels)[i] != (*pixels)[i+1] || (*pixels)[i] != (*pixels)[i+2])
                    throw std::runtime_error("Colour leaked into Monochrome");
            }
        }
        // Model a brighter display stream using the test DNG's own distribution.
        const auto deciles = [](const std::vector<std::uint8_t>& rgba) {
            std::vector<int> codes;
            for (size_t i = 0; i < rgba.size(); i += 4) codes.push_back(rgba[i]);
            std::sort(codes.begin(), codes.end());
            std::array<int, 9> result;
            for (size_t i = 0; i < result.size(); ++i) result[i] = codes[(i + 1) * codes.size() / 10];
            return result;
        };
        const Recipe mono{3, 5, 0.f, 0.f, 1.f, 0.f};
        const auto before = deciles(render(mono));
        CaptureLight light{3, 100, before};
        for (int& level : light.deciles) level = std::min(level + 25, 255);
        const EditorPreview matched(argv[1], std::max(width, height), light);
        const auto adjusted = [&](Recipe recipe) {
            auto pixels = frame;
            matched.render(recipe, pixels.data(), width * 4);
            return pixels;
        };
        const auto brighter = adjusted(mono);
        {
            // The editor decodes the same DNG and capture metadata again
            // after the shutter keeps the displayed RAW viewfinder frame.
            const EditorPreview reopened(argv[1], std::max(width, height), light);
            auto reopenedFrame = frame;
            reopened.render(mono, reopenedFrame.data(), width * 4);
            if (reopenedFrame != brighter)
                throw std::runtime_error("Kept RAW frame and editor rendered different pixels");
        }
        const auto after = deciles(brighter);
        const auto distance = [&](const std::array<int, 9>& levels) {
            int sum = 0;
            for (size_t i = 0; i < levels.size(); ++i) sum += std::abs(levels[i] - light.deciles[i]);
            return sum;
        };
        if (distance(after) >= distance(before)) throw std::runtime_error("Missed finder exposure");
        if (adjusted({2, 5, 1.f, -1.f, 0.f, 0.f}) != adjusted({3, 5, 0.f, 0.f, 0.f, 0.f}) ||
            adjusted(mono) != brighter)
            throw std::runtime_error("Style edits changed the capture calibration");
        if (adjusted({3, 5, 0.f, 0.f, 1.f, 2.f}) == adjusted({3, 5, 0.f, 0.f, 1.f, 4.f}))
            throw std::runtime_error("Editing exposure still limited to two stops");
        const EditorPreview fallback(argv[1], std::max(width, height), {3, 200, {}});
        fallback.render(mono, frame.data(), width * 4);
        if (frame != render({3, 5, 0.f, 0.f, 1.f, 1.f}))
            throw std::runtime_error("Post-RAW boost should apply once when finder levels are missing");
        std::cout << "Finder decile error " << distance(before) << " -> " << distance(after) << '\n';
        // Simulate a finder with a deeper toe, brighter highlights and
        // different colour balance. Supply measurements only, never RGB pixels.
        const Recipe baseRecipe{0, 7, 0.f, 0.f, 0.f, 0.f};
        auto initial = render(baseRecipe);
        const auto measure = [](const std::vector<std::uint8_t>& pixels) {
            std::array<int, 45> levels{};
            int position = 0;
            for (int channel = 0; channel < 3; ++channel) {
                std::vector<int> codes;
                for (size_t i = channel; i < pixels.size(); i += 4) codes.push_back(pixels[i]);
                std::sort(codes.begin(), codes.end());
                for (int rank : {1,3,5,10,20,30,40,50,60,70,80,90,95,97,99})
                    levels[position++] = codes[rank * codes.size() / 100];
            }
            return levels;
        };
        CaptureLight reference;
        reference.neutralReference = true;
        auto target = initial;
        auto targetLuma = initial;
        for (size_t i = 0; i < target.size(); i += 4) {
            for (int c = 0; c < 3; ++c) {
                const int offset = c == 0 ? 20 : c == 1 ? 13 : 26;
                target[i+c] = std::clamp(static_cast<int>(1.13 * target[i+c]) - offset, 1, 251);
            }
            targetLuma[i] = encode(0.2126 * linear(target[i]) + 0.7152 * linear(target[i+1]) +
                                   0.0722 * linear(target[i+2]));
        }
        reference.deciles = deciles(targetLuma);
        reference.channelLevels = measure(target);
        const auto error = [&](const std::vector<std::uint8_t>& pixels) {
            const auto levels = measure(pixels);
            double sum = 0;
            for (size_t i = 0; i < levels.size(); ++i) sum += std::abs(levels[i] - reference.channelLevels[i]);
            return sum / levels.size();
        };
        auto legacy = reference;
        legacy.channelLevels = {};
        const EditorPreview oldPreview(argv[1], std::max(width, height), legacy);
        oldPreview.render({0,6,0,0,0,0}, frame.data(), width * 4);
        const auto oldError = error(frame);
        const EditorPreview updated(argv[1], std::max(width, height), reference);
        updated.render(baseRecipe, baseline.data(), width * 4);
        const auto newError = error(baseline);
        std::cout << "Simulated reference RGB quantile MAE " << oldError << " -> " << newError << std::endl;
        if (newError >= oldError || newError > 4.0) throw std::runtime_error("Reference curve missed target");
        updated.render({3,7,1,-1,0,0}, frame.data(), width * 4);
        if (frame != baseline) throw std::runtime_error("Style changed the calibrated base at zero strength");
        updated.render({3,7,0,0,1,0}, frame.data(), width * 4);
        if (frame == baseline) throw std::runtime_error("Calibrated style was ignored");
        for (size_t i = 0; i < frame.size(); i += 4) {
            if (frame[i] != frame[i+1] || frame[i] != frame[i+2])
                throw std::runtime_error("Calibrated monochrome contains colour");
        }
        updated.render({0,7,0,0,0,1}, frame.data(), width * 4);
        if (frame == baseline) throw std::runtime_error("Calibrated EV edit was ignored");
        updated.render(baseRecipe, frame.data(), width * 4);
        if (frame != baseline) throw std::runtime_error("Calibration changed after edits");
        // Use spatially opposite colour errors that cannot be removed by
        // changing the global white balance. Evaluate every output pixel,
        // including locations between the reference cells.
        const auto regionalTest = [&] {
            constexpr int n = 32;
            auto expected = baseline;
            for (size_t y = 0; y < height; ++y) {
                const float amount = std::cos((y + 0.5f) * 3.141593f / height);
                for (size_t x = 0; x < width; ++x) {
                    const int i = 4 * (y * width + x);
                    const int tint = static_cast<int>(amount * std::min({19.f, baseline[i+1] * 0.4f,
                                                                         (255 - baseline[i+1]) * 0.4f}));
                    expected[i] = std::clamp(baseline[i] + tint, 0, 255);
                    expected[i+1] = std::clamp(baseline[i+1] - tint, 0, 255);
                    expected[i+2] = std::clamp(baseline[i+2] + tint, 0, 255);
                }
            }
            auto local = reference;
            local.regions.resize(n * n);
            for (int j = 0; j < n; ++j) {
                for (int i = 0; i < n; ++i) {
                    int count = 0;
                    int sums[3]{};
                    for (size_t y = height*j/n; y < height*(j+1)/n; ++y) {
                        for (size_t x = width*i/n; x < width*(i+1)/n; ++x) {
                            for (int c = 0; c < 3; ++c) sums[c] += expected[4*(y*width+x)+c];
                            ++count;
                        }
                    }
                    if (!count) throw std::runtime_error("Regional test needs a larger frame");
                    local.regions[j*n+i] = ((sums[0]/count)<<16) | ((sums[1]/count)<<8) | (sums[2]/count);
                }
            }
            const auto distance = [&](const std::vector<std::uint8_t>& pixels) {
                double sum = 0;
                for (size_t i = 0; i < pixels.size(); ++i) sum += std::abs(expected[i] - pixels[i]);
                return sum / (width * height * 3);
            };
            const auto initialError = distance(baseline);
            const Recipe neutral8{0,8,0,0,0,0};
            const EditorPreview corrected(argv[1], std::max(width, height), local);
            corrected.render(neutral8, frame.data(), width*4);
            const auto correctedError = distance(frame);
            std::cout << "Simulated regional RGB pixel MAE " << initialError << " -> " << correctedError << std::endl;
            if (corrected.calibrationMode() != 2 || correctedError >= 0.7 * initialError)
                throw std::runtime_error("Failed to reduce spatial colour errors");
            const auto first = frame;
            for (int id = film::firstId; id < film::endId; ++id) {
                corrected.render({id,9,1,-1,0,0}, frame.data(), width*4);
                if (first != frame) throw std::runtime_error("Film look changed calibrated Base");
                corrected.render({id,9,0,0,1,0}, frame.data(), width*4);
                if (first == frame) throw std::runtime_error("Calibrated film look had no effect");
            }
            const int w = width / 2, h = height / 2, stride = 4 * w + 8;
            std::vector<std::uint8_t> quick(stride * h, 77);
            corrected.render(neutral8, quick.data(), stride, w, h);
            for (int row = 0; row < h; ++row) {
                const auto sy = (2 * row + 1) * height / (2 * h);
                for (int col = 0; col < w; ++col) {
                    const auto sx = (2 * col + 1) * width / (2 * w);
                    const auto pos = row * stride + col * 4;
                    if (!std::equal(quick.data() + pos, quick.data() + pos + 4,
                                    first.data() + (sy * width + sx) * 4))
                        throw std::runtime_error("Live preview changed calibration or framing");
                }
                if (quick[(row + 1) * stride - 1] != 77)
                    throw std::runtime_error("Live preview exceeded its bitmap stride");
            }
            corrected.render({3,8,1,-1,0,0}, frame.data(), width*4);
            if (first != frame) throw std::runtime_error("Regional correction changed at zero strength");
            corrected.render({3,8,0,0,1,0}, frame.data(), width*4);
            if (first == frame) throw std::runtime_error("Regional correction hid the look");
            corrected.render(neutral8, frame.data(), width*4);
            if (first != frame) throw std::runtime_error("Regional correction changed after editing");

            // Rotate the reference, shift by one grid cell and add a moving
            // patch. The renderer must leave the DNG geometry untouched.
            const auto originalGrid = local.regions;
            for (int y = 0; y < n; ++y) for (int x = 0; x < n; ++x) {
                local.regions[x*n + n-1-y] = x >= 8 && x <= 11 && y >= 10 && y <= 13 ?
                    0xff00ff : originalGrid[y*n + std::max(0, x-1)];
            }
            const EditorPreview moved(argv[1], std::max(width,height), local);
            moved.render(neutral8, frame.data(), width*4);
            std::cout << "Rotated and shifted RGB pixel MAE " << distance(frame) << std::endl;
            if (moved.calibrationMode() != 2 || distance(frame) >= 0.75 * initialError)
                throw std::runtime_error("Reference alignment failed");

            std::uint32_t seed = 103;
            for (auto& pixel : local.regions) {
                seed = seed * 1664525u + 1013904223u;
                pixel = seed >> 8;
            }
            const EditorPreview unrelated(argv[1], std::max(width,height), local);
            unrelated.render(neutral8, frame.data(), width*4);
            if (unrelated.calibrationMode() != 1 || frame != baseline)
                throw std::runtime_error("Applied an unrelated regional reference");
        };
        if (std::min(width, height) >= 32) regionalTest();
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
