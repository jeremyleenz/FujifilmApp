#include "render.h"
#include "film.h"
#include <android/bitmap.h>
#include <jni.h>
#include <exception>
#include <memory>
#include <stdexcept>

namespace {
CaptureLight captureLight(JNIEnv* env, jint look, jint boost, jintArray levels, jintArray reference) {
    CaptureLight light{look, boost};
    if (env->GetArrayLength(levels) == light.deciles.size())
        env->GetIntArrayRegion(levels, 0, light.deciles.size(), light.deciles.data());
    std::array<jint, 7> values{};
    const auto count = env->GetArrayLength(reference);
    const auto globalSize = values.size() + light.channelLevels.size();
    if (count == globalSize + 32 * 32) {
        light.regions.resize(32 * 32);
        env->GetIntArrayRegion(reference, globalSize, light.regions.size(), light.regions.data());
    }
    const bool hasChannels = count == globalSize || !light.regions.empty();
    if (hasChannels) {
        env->GetIntArrayRegion(reference, values.size(), light.channelLevels.size(), light.channelLevels.data());
    }
    if (count == values.size() || hasChannels) {
        env->GetIntArrayRegion(reference, 0, values.size(), values.data());
        light.neutralReference = values[0] != 0;
        light.crop = {values[1], values[2], values[3], values[4]};
        light.neutralBalance = {values[5], values[6]};
    }
    return light;
}

class UtfChars {
public:
    UtfChars(JNIEnv* e, jstring s) : env(e), string(s), chars(e->GetStringUTFChars(s, nullptr)) {}
    ~UtfChars() { if (chars) env->ReleaseStringUTFChars(string, chars); }
    JNIEnv* env;
    jstring string;
    const char* chars;
};
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_fieldcamera_raw_RawRenderer_develop(
    JNIEnv* env, jobject, jstring source, jstring output, jint look, jint version,
    jfloat colour, jfloat tone, jfloat strength, jfloat exposure, jint maxEdge,
    jint captureLook, jint boost, jintArray levels, jintArray reference) {
    const UtfChars input(env, source);
    if (!input.chars) return nullptr;
    const UtfChars destination(env, output);
    if (!destination.chars) return nullptr;
    try {
        const auto stats = renderDng(input.chars, destination.chars,
            {look, version, colour, tone, strength, exposure}, maxEdge,
            captureLight(env, captureLook, boost, levels, reference));
        jlong values[] = {stats.width, stats.height, stats.elapsedMs};
        auto result = env->NewLongArray(3);
        if (result) env->SetLongArrayRegion(result, 0, 3, values);
        return result;
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_fieldcamera_raw_RawRenderer_openEditorPreview(
    JNIEnv* env, jobject, jstring source, jint maxEdge,
    jint captureLook, jint boost, jintArray levels, jintArray reference) {
    const UtfChars input(env, source);
    if (!input.chars) return nullptr;
    try {
        auto preview = std::make_unique<EditorPreview>(input.chars, maxEdge,
            captureLight(env, captureLook, boost, levels, reference));
        jlong values[] = {reinterpret_cast<jlong>(preview.get()), preview->outputWidth(),
                          preview->outputHeight(), preview->calibrationMode()};
        auto result = env->NewLongArray(4);
        if (!result) return nullptr;
        env->SetLongArrayRegion(result, 0, 4, values);
        if (env->ExceptionCheck()) return nullptr;
        preview.release();
        return result;
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_fieldcamera_raw_RawRenderer_drawEditorPreview(
    JNIEnv* env, jobject, jlong handle, jobject bitmap, jint look, jint version,
    jfloat colour, jfloat tone, jfloat strength, jfloat exposure) {
    try {
        const auto* preview = reinterpret_cast<const EditorPreview*>(handle);
        AndroidBitmapInfo info{};
        if (!preview || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
            info.width == 0 || info.width > static_cast<uint32_t>(preview->outputWidth()) ||
            info.height == 0 || info.height > static_cast<uint32_t>(preview->outputHeight())) {
            throw std::runtime_error("Could not create the editor preview bitmap");
        }
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("Could not access the editor preview pixels");
        try {
            preview->render({look, version, colour, tone, strength, exposure},
                static_cast<std::uint8_t*>(pixels), info.stride, info.width, info.height);
        } catch (...) {
            AndroidBitmap_unlockPixels(env, bitmap);
            throw;
        }
        if (AndroidBitmap_unlockPixels(env, bitmap) != ANDROID_BITMAP_RESULT_SUCCESS)
            throw std::runtime_error("Could not publish the editor preview pixels");
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_fieldcamera_raw_RawRenderer_closeEditorPreview(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<EditorPreview*>(handle);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_fieldcamera_raw_RawRenderer_displayLook(JNIEnv* env, jobject, jint look) {
    if (look < film::firstId || look >= film::endId) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Unknown finder look");
        return nullptr;
    }
    const auto p = film::profile(look);
    const jfloat values[] = {
        p.saturation, p.shadows, p.sunlight, p.monochrome,
        p.contrast, p.lift, p.shoulder, p.midtones,
        p.reds, p.greens, p.blues, p.shadowDenoise,
    };
    auto result = env->NewFloatArray(12);
    if (result) env->SetFloatArrayRegion(result, 0, 12, values);
    return result;
}
