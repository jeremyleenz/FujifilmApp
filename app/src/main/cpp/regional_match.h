#pragma once

#include "render.h"

// A sparse field of bounded colour corrections, indexed by position and
// brightness. DNG samples provide all spatial detail, at every output size.
class RegionalMatch {
public:
    static constexpr int edge = 32;
    using Grid = std::vector<LinearRgb>;
    // Input consists of display-linear averages in perceptual (sqrt) coordinates.
    bool fit(const Grid& base, const std::vector<int>& reference);
    bool active() const { return !field.empty(); }
    LinearRgb correct(LinearRgb scene, float x, float y) const;
    static LinearRgb measure(LinearRgb scene);

private:
    static constexpr int side = 12;
    static constexpr int bins = 9;
    Grid field;
    LinearRgb lookup(float x, float y, float brightness) const;
};
