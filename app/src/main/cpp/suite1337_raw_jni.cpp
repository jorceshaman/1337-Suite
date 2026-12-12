#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "libraw/libraw.h"

namespace {

int estimateSensorBitDepth(const libraw_data_t* raw) {
    if (!raw) return 14;
    const unsigned int maxVal = raw->color.maximum;
    if (maxVal > 16384u) return 16;
    if (maxVal > 4096u) return 14;
    if (maxVal > 1024u) return 12;
    return 10;
}

std::string safeTrim(const char* src) {
    if (!src) return {};
    std::string s(src);
    while (!s.empty() && (s.back() == ' ' || s.back() == '\t' || s.back() == '\r' || s.back() == '\n')) {
        s.pop_back();
    }
    return s;
}

jstring newSafeJString(JNIEnv* env, const char* text) {
    std::string clean = safeTrim(text);
    return env->NewStringUTF(clean.c_str());
}

void downscaleRgb16LinearBox(
    const uint16_t* src,
    int srcW,
    int srcH,
    uint16_t* dst,
    int dstW,
    int dstH
) {
    for (int y = 0; y < dstH; ++y) {
        const int y0 = (y * srcH) / dstH;
        const int y1 = std::max(y0 + 1, ((y + 1) * srcH) / dstH);
        const int y1Clamped = std::min(y1, srcH);
        for (int x = 0; x < dstW; ++x) {
            const int x0 = (x * srcW) / dstW;
            const int x1 = std::max(x0 + 1, ((x + 1) * srcW) / dstW);
            const int x1Clamped = std::min(x1, srcW);
            uint64_t sumR = 0;
            uint64_t sumG = 0;
            uint64_t sumB = 0;
            uint64_t count = 0;
            for (int sy = y0; sy < y1Clamped; ++sy) {
                const uint16_t* row = src + static_cast<size_t>(sy) * srcW * 3;
                for (int sx = x0; sx < x1Clamped; ++sx) {
                    const size_t off = static_cast<size_t>(sx) * 3;
                    sumR += row[off];
                    sumG += row[off + 1];
                    sumB += row[off + 2];
                    ++count;
                }
            }
            const size_t dstOff = (static_cast<size_t>(y) * dstW + x) * 3;
            if (count > 0) {
                dst[dstOff] = static_cast<uint16_t>(std::min<uint64_t>(65535ULL, (sumR + count / 2) / count));
                dst[dstOff + 1] = static_cast<uint16_t>(std::min<uint64_t>(65535ULL, (sumG + count / 2) / count));
                dst[dstOff + 2] = static_cast<uint16_t>(std::min<uint64_t>(65535ULL, (sumB + count / 2) / count));
            } else {
                dst[dstOff] = 0;
                dst[dstOff + 1] = 0;
                dst[dstOff + 2] = 0;
            }
        }
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_danielsapps_suite1337_core_studio_raw_LibRawNativeBridge_nativeOpenFile(
    JNIEnv* env,
    jobject /* thiz */,
    jstring path
) {
    if (!path) return 0L;
    const char* pathChars = env->GetStringUTFChars(path, nullptr);
    if (!pathChars) return 0L;

    libraw_data_t* raw = libraw_init(0);
    if (!raw) {
        env->ReleaseStringUTFChars(path, pathChars);
        return 0L;
    }

    const int rc = libraw_open_file(raw, pathChars);
    env->ReleaseStringUTFChars(path, pathChars);
    if (rc != LIBRAW_SUCCESS) {
        libraw_close(raw);
        return 0L;
    }
    return reinterpret_cast<jlong>(raw);
}

JNIEXPORT void JNICALL
Java_com_danielsapps_suite1337_core_studio_raw_LibRawNativeBridge_nativeClose(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0L) return;
    auto* raw = reinterpret_cast<libraw_data_t*>(handle);
    libraw_recycle(raw);
    libraw_close(raw);
}

JNIEXPORT jboolean JNICALL
Java_com_danielsapps_suite1337_core_studio_raw_LibRawNativeBridge_nativeReadMetadata(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jintArray outInts,
    jfloatArray outFloats,
    jobjectArray outStrings
) {
    if (handle == 0L || !outInts || !outFloats || !outStrings) return JNI_FALSE;
    auto* raw = reinterpret_cast<libraw_data_t*>(handle);

    const jsize intLen = env->GetArrayLength(outInts);
    const jsize floatLen = env->GetArrayLength(outFloats);
    const jsize strLen = env->GetArrayLength(outStrings);
    if (intLen < 10 || floatLen < 24 || strLen < 2) return JNI_FALSE;

    jint ints[10];
    ints[0] = static_cast<jint>(raw->sizes.raw_width);
    ints[1] = static_cast<jint>(raw->sizes.raw_height);
    ints[2] = static_cast<jint>(raw->sizes.width);
    ints[3] = static_cast<jint>(raw->sizes.height);
    ints[4] = static_cast<jint>(raw->sizes.flip);
    ints[5] = static_cast<jint>(raw->idata.colors);
    ints[6] = static_cast<jint>(raw->idata.filters);
    ints[7] = static_cast<jint>(raw->color.black);
    ints[8] = static_cast<jint>(raw->color.maximum);
    ints[9] = static_cast<jint>(estimateSensorBitDepth(raw));
    env->SetIntArrayRegion(outInts, 0, 10, ints);

    jfloat floats[24];
    std::fill_n(floats, 24, 0.0f);
    // [0..3]: As-Shot camera WB multipliers
    for (int i = 0; i < 4; ++i) {
        floats[i] = raw->color.cam_mul[i];
    }
    // [4..7]: Daylight WB multipliers
    for (int i = 0; i < 4; ++i) {
        floats[4 + i] = raw->color.pre_mul[i];
    }
    // [8..19]: Camera RGB-to-sRGB / XYZ color matrix (3x4), falling back to cmatrix
    bool hasRgbCam = false;
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 4; ++c) {
            if (std::fabs(raw->color.rgb_cam[r][c]) > 1e-6f) {
                hasRgbCam = true;
            }
        }
    }
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 4; ++c) {
            floats[8 + r * 4 + c] = hasRgbCam ? raw->color.rgb_cam[r][c] : raw->color.cmatrix[r][c];
        }
    }
    // [20..23]: ISO, shutter (sec), aperture (f-stop), focal length (mm)
    floats[20] = raw->other.iso_speed;
    floats[21] = raw->other.shutter;
    floats[22] = raw->other.aperture;
    floats[23] = raw->other.focal_len;
    env->SetFloatArrayRegion(outFloats, 0, 24, floats);

    jstring makeStr = newSafeJString(env, raw->idata.make);
    jstring modelStr = newSafeJString(env, raw->idata.model);
    env->SetObjectArrayElement(outStrings, 0, makeStr);
    env->SetObjectArrayElement(outStrings, 1, modelStr);
    env->DeleteLocalRef(makeStr);
    env->DeleteLocalRef(modelStr);
    return JNI_TRUE;
}

JNIEXPORT jshortArray JNICALL
Java_com_danielsapps_suite1337_core_studio_raw_LibRawNativeBridge_nativeDecodeLinear16(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jboolean halfSize,
    jint demosaicQuality,
    jint wbMode,
    jfloatArray customWbMul,
    jint highlightMode,
    jint outputColorSpace,
    jint maxDimensionPx,
    jintArray outDims
) {
    if (handle == 0L || !outDims || env->GetArrayLength(outDims) < 2) {
        return nullptr;
    }
    auto* raw = reinterpret_cast<libraw_data_t*>(handle);

    if (libraw_unpack(raw) != LIBRAW_SUCCESS) {
        return nullptr;
    }

    auto& p = raw->params;
    // True linear 16-bit sensor response (gamma 1.0, zero auto-bright clipping)
    p.output_bps = 16;
    p.gamm[0] = 1.0;
    p.gamm[1] = 1.0;
    p.no_auto_bright = 1;
    p.bright = 1.0f;
    p.use_camera_matrix = 1;
    p.output_color = std::clamp<int>(outputColorSpace, 0, 6);
    p.highlight = std::clamp<int>(highlightMode, 0, 9);
    p.half_size = halfSize ? 1 : 0;
    p.user_qual = std::clamp<int>(demosaicQuality, 0, 12);
    p.user_flip = -1; // Honor camera orientation tag

    // Reset WB flags before applying selected mode
    p.use_camera_wb = 0;
    p.use_auto_wb = 0;
    std::fill_n(p.user_mul, 4, 0.0f);

    if (wbMode == 0) {
        p.use_camera_wb = 1;
    } else if (wbMode == 1) {
        p.use_auto_wb = 1;
    } else if (wbMode == 2) {
        // Daylight multipliers (use pre_mul when available)
        p.use_camera_wb = 0;
        p.use_auto_wb = 0;
    } else if (wbMode == 3 && customWbMul && env->GetArrayLength(customWbMul) >= 4) {
        jfloat userMul[4];
        env->GetFloatArrayRegion(customWbMul, 0, 4, userMul);
        for (int i = 0; i < 4; ++i) {
            p.user_mul[i] = (std::isfinite(userMul[i]) && userMul[i] > 0.0f) ? userMul[i] : 1.0f;
        }
    } else {
        p.use_camera_wb = 1;
    }

    if (libraw_dcraw_process(raw) != LIBRAW_SUCCESS) {
        return nullptr;
    }

    int err = 0;
    libraw_processed_image_t* img = libraw_dcraw_make_mem_image(raw, &err);
    if (!img || err != 0 || img->type != LIBRAW_IMAGE_BITMAP || img->bits != 16 || img->colors < 3) {
        if (img) libraw_dcraw_clear_mem(img);
        return nullptr;
    }

    const int srcW = static_cast<int>(img->width);
    const int srcH = static_cast<int>(img->height);
    const int colors = static_cast<int>(img->colors);
    if (srcW <= 0 || srcH <= 0) {
        libraw_dcraw_clear_mem(img);
        return nullptr;
    }

    const auto* rawPixels = reinterpret_cast<const uint16_t*>(img->data);
    std::vector<uint16_t> rgb16Full;
    const uint16_t* srcRgb = rawPixels;
    if (colors != 3) {
        rgb16Full.resize(static_cast<size_t>(srcW) * srcH * 3);
        const size_t total = static_cast<size_t>(srcW) * srcH;
        for (size_t i = 0; i < total; ++i) {
            rgb16Full[i * 3] = rawPixels[i * colors];
            rgb16Full[i * 3 + 1] = rawPixels[i * colors + 1];
            rgb16Full[i * 3 + 2] = rawPixels[i * colors + 2];
        }
        srcRgb = rgb16Full.data();
    }

    int dstW = srcW;
    int dstH = srcH;
    const int maxDim = std::max(1, static_cast<int>(maxDimensionPx));
    const int srcMax = std::max(srcW, srcH);
    std::vector<uint16_t> downscaled;
    const uint16_t* finalRgb = srcRgb;

    if (srcMax > maxDim) {
        const double scale = static_cast<double>(maxDim) / static_cast<double>(srcMax);
        dstW = std::max(1, static_cast<int>(std::llround(srcW * scale)));
        dstH = std::max(1, static_cast<int>(std::llround(srcH * scale)));
        downscaled.resize(static_cast<size_t>(dstW) * dstH * 3);
        downscaleRgb16LinearBox(srcRgb, srcW, srcH, downscaled.data(), dstW, dstH);
        finalRgb = downscaled.data();
    }

    const jsize outLen = static_cast<jsize>(static_cast<size_t>(dstW) * dstH * 3);
    jshortArray result = env->NewShortArray(outLen);
    if (result) {
        env->SetShortArrayRegion(result, 0, outLen, reinterpret_cast<const jshort*>(finalRgb));
        jint dims[2] = { static_cast<jint>(dstW), static_cast<jint>(dstH) };
        env->SetIntArrayRegion(outDims, 0, 2, dims);
    }

    libraw_dcraw_clear_mem(img);
    return result;
}

} // extern "C"
