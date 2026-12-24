#pragma once

#include <libraw/libraw.h>

class DngDecoder : public LibRaw {
public:
    DngDecoder();
    float lensShadingHeadroom = 1.f;

private:
    static void applyLensShading(void* context);
};
