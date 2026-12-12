#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include <zlib.h>

#include "libopenmpt/libopenmpt_ext.hpp"
#include "gme.h"

// Reuse openmpt_static's compiled stb_vorbis for TinySoundFont .sf3 decompression
#define STB_VORBIS_HEADER_ONLY
#include "stb_vorbis/stb_vorbis.c"

#define TSF_IMPLEMENTATION
#include "tsf.h"

#define TML_IMPLEMENTATION
#include "tml.h"

namespace {

constexpr int kOutputSampleRate = 48000;
constexpr int kDefaultGmeDurationMs = 150000;
constexpr int kGmeFadeMs = 4000;

bool inflateGzipIfNeeded(const uint8_t* data, size_t size, std::vector<uint8_t>& out) {
    if (size < 18 || data[0] != 0x1F || data[1] != 0x8B) {
        return false;
    }
    z_stream zs{};
    if (inflateInit2(&zs, 16 + MAX_WBITS) != Z_OK) {
        return false;
    }
    zs.next_in = const_cast<Bytef*>(data);
    zs.avail_in = static_cast<uInt>(size);
    out.clear();
    uint8_t chunk[32768];
    int status = Z_OK;
    constexpr size_t kMaxInflatedBytes = 64u * 1024u * 1024u;
    do {
        zs.next_out = chunk;
        zs.avail_out = sizeof(chunk);
        status = inflate(&zs, 0);
        if (out.size() < zs.total_out) {
            const size_t have = sizeof(chunk) - zs.avail_out;
            if (out.size() + have > kMaxInflatedBytes) {
                inflateEnd(&zs);
                out.clear();
                return false;
            }
            out.insert(out.end(), chunk, chunk + have);
        }
    } while (status == Z_OK);
    inflateEnd(&zs);
    return status == Z_STREAM_END && !out.empty();
}

class SynthSession {
public:
    virtual ~SynthSession() = default;
    virtual const char* engineName() const = 0;
    virtual int64_t durationMs() const = 0;
    virtual int subSongCount() const = 0;
    virtual std::string subSongName(int index) const = 0;
    virtual bool selectSubSong(int index) = 0;
    virtual int channelCount() const = 0;
    virtual std::string channelName(int index) const = 0;
    virtual bool setChannelMuted(int index, bool muted) = 0;
    virtual bool seekMs(int64_t positionMs) = 0;
    virtual int renderPcm16(int16_t* outStereoInterleaved, int maxFrames) = 0;
    virtual std::string metadataTitle() const { return {}; }
    virtual std::string metadataArtist() const { return {}; }

    std::mutex mutex;
};

// ==============================================================================
// 1. libopenmpt Engine (.mod, .xm, .s3m, .it, .mptm, .med, .669, .mtm, .okt, .far, .umx)
// ==============================================================================
class OpenMptSession final : public SynthSession {
public:
    static std::unique_ptr<OpenMptSession> open(const uint8_t* data, size_t size) {
        try {
            auto mod = std::make_unique<openmpt::module_ext>(data, size);
            mod->ctl_set("play.at_end", "stop");
            mod->ctl_set("render.resampler.emulate_amiga", "1");
            return std::unique_ptr<OpenMptSession>(new OpenMptSession(std::move(mod)));
        } catch (...) {
            return nullptr;
        }
    }

    const char* engineName() const override { return "libopenmpt"; }

    int64_t durationMs() const override {
        return std::max<int64_t>(0, static_cast<int64_t>(std::llround(module_->get_duration_seconds() * 1000.0)));
    }

    int subSongCount() const override {
        return std::max(1, static_cast<int>(module_->get_num_subsongs()));
    }

    std::string subSongName(int index) const override {
        auto names = module_->get_subsong_names();
        if (index >= 0 && index < static_cast<int>(names.size()) && !names[index].empty()) {
            return names[index];
        }
        return "Subsong " + std::to_string(index + 1);
    }

    bool selectSubSong(int index) override {
        if (index < 0 || index >= subSongCount()) return false;
        try {
            module_->select_subsong(index);
            module_->set_position_seconds(0.0);
            return true;
        } catch (...) {
            return false;
        }
    }

    int channelCount() const override {
        return std::max(0, static_cast<int>(module_->get_num_channels()));
    }

    std::string channelName(int index) const override {
        auto names = module_->get_channel_names();
        if (index >= 0 && index < static_cast<int>(names.size()) && !names[index].empty()) {
            return names[index];
        }
        return "Ch " + std::to_string(index + 1);
    }

    bool setChannelMuted(int index, bool muted) override {
        if (!interactive_ || index < 0 || index >= channelCount()) return false;
        interactive_->set_channel_mute_status(index, muted);
        return true;
    }

    bool seekMs(int64_t positionMs) override {
        const double sec = std::max(0.0, static_cast<double>(positionMs) / 1000.0);
        module_->set_position_seconds(sec);
        return true;
    }

    int renderPcm16(int16_t* outStereoInterleaved, int maxFrames) override {
        if (maxFrames <= 0) return 0;
        const size_t rendered = module_->read_interleaved_stereo(
            kOutputSampleRate,
            static_cast<size_t>(maxFrames),
            outStereoInterleaved
        );
        return static_cast<int>(rendered);
    }

    std::string metadataTitle() const override {
        return module_->get_metadata("title");
    }

    std::string metadataArtist() const override {
        return module_->get_metadata("artist");
    }

private:
    explicit OpenMptSession(std::unique_ptr<openmpt::module_ext> mod)
        : module_(std::move(mod)),
          interactive_(static_cast<openmpt::ext::interactive*>(
              module_->get_interface(openmpt::ext::interactive_id)
          )) {}

    std::unique_ptr<openmpt::module_ext> module_;
    openmpt::ext::interactive* interactive_;
};

// ==============================================================================
// 2. TinySoundFont + TinyMidiLoader Engine (.mid, .midi, .kar with .sf2 / .sf3)
// ==============================================================================
class TinySoundFontSession final : public SynthSession {
public:
    static std::unique_ptr<TinySoundFontSession> open(
        const uint8_t* midiData,
        size_t midiSize,
        const char* sfPath,
        const uint8_t* fallbackSfBytes,
        size_t fallbackSfSize
    ) {
        if (!midiData || midiSize < 14) return nullptr;
        tml_message* rootMsg = tml_load_memory(midiData, static_cast<int>(midiSize));
        if (!rootMsg) return nullptr;

        tsf* synth = nullptr;
        if (sfPath && sfPath[0] != '\0') {
            synth = tsf_load_filename(sfPath);
        }
        if (!synth && fallbackSfBytes && fallbackSfSize > 64) {
            synth = tsf_load_memory(fallbackSfBytes, static_cast<int>(fallbackSfSize));
        }
        if (!synth) {
            tml_free(rootMsg);
            return nullptr;
        }

        tsf_set_output(synth, TSF_STEREO_INTERLEAVED, kOutputSampleRate, 0.0f);
        tsf_set_max_voices(synth, 256);
        tsf_channel_set_bank_preset(synth, 9, 128, 0);

        // Compute total duration from last MIDI event
        unsigned int lastMs = 0;
        for (tml_message* m = rootMsg; m != nullptr; m = m->next) {
            if (m->time > lastMs) lastMs = m->time;
        }
        return std::unique_ptr<TinySoundFontSession>(
            new TinySoundFontSession(synth, rootMsg, static_cast<int64_t>(lastMs) + 1200)
        );
    }

    ~TinySoundFontSession() override {
        if (tsf_) tsf_close(tsf_);
        if (rootMsg_) tml_free(rootMsg_);
    }

    const char* engineName() const override { return "TinySoundFont"; }
    int64_t durationMs() const override { return durationMs_; }
    int subSongCount() const override { return 1; }
    std::string subSongName(int) const override { return "Main Sequence"; }
    bool selectSubSong(int index) override { return index == 0 ? seekMs(0) : false; }
    int channelCount() const override { return 16; }

    std::string channelName(int index) const override {
        if (index == 9) return "Ch 10 (Drums)";
        return "MIDI Ch " + std::to_string(index + 1);
    }

    bool setChannelMuted(int index, bool muted) override {
        if (index < 0 || index >= 16) return false;
        const uint16_t bit = static_cast<uint16_t>(1u << index);
        if (muted) {
            muteMask_ |= bit;
            tsf_channel_note_off_all(tsf_, index);
        } else {
            muteMask_ &= static_cast<uint16_t>(~bit);
        }
        return true;
    }

    bool seekMs(int64_t positionMs) override {
        const double target = std::max(0.0, static_cast<double>(positionMs));
        tsf_reset(tsf_);
        tsf_channel_set_bank_preset(tsf_, 9, 128, 0);
        currentTimeMs_ = 0.0;
        cursor_ = rootMsg_;
        // Fast-forward non-note state events so programs/pan/volume stay accurate after seek
        while (cursor_ && cursor_->time <= target) {
            if (cursor_->type != TML_NOTE_ON && cursor_->type != TML_NOTE_OFF) {
                dispatchMessage(cursor_, /* triggerNotes = */ false);
            }
            cursor_ = cursor_->next;
        }
        currentTimeMs_ = target;
        return true;
    }

    int renderPcm16(int16_t* outStereoInterleaved, int maxFrames) override {
        if (maxFrames <= 0) return 0;
        if (currentTimeMs_ >= static_cast<double>(durationMs_) && !cursor_) {
            return 0;
        }
        const int blockFrames = 64;
        int framesWritten = 0;
        while (framesWritten < maxFrames) {
            const int chunk = std::min(blockFrames, maxFrames - framesWritten);
            const double chunkMs = (static_cast<double>(chunk) * 1000.0) / static_cast<double>(kOutputSampleRate);
            currentTimeMs_ += chunkMs;
            while (cursor_ && cursor_->time <= currentTimeMs_) {
                dispatchMessage(cursor_, /* triggerNotes = */ true);
                cursor_ = cursor_->next;
            }
            tsf_render_short(tsf_, outStereoInterleaved + framesWritten * 2, chunk, 0);
            framesWritten += chunk;
            if (!cursor_ && currentTimeMs_ >= static_cast<double>(durationMs_)) {
                break;
            }
        }
        return framesWritten;
    }

private:
    TinySoundFontSession(tsf* synth, tml_message* rootMsg, int64_t durationMs)
        : tsf_(synth), rootMsg_(rootMsg), cursor_(rootMsg), durationMs_(durationMs) {}

    void dispatchMessage(const tml_message* msg, bool triggerNotes) {
        const int ch = msg->channel & 0x0F;
        const bool isMuted = (muteMask_ & (1u << ch)) != 0;
        switch (msg->type) {
            case TML_PROGRAM_CHANGE:
                tsf_channel_set_presetnumber(tsf_, ch, msg->program, (ch == 9));
                break;
            case TML_NOTE_ON:
                if (triggerNotes && !isMuted) {
                    if (msg->velocity > 0) {
                        tsf_channel_note_on(tsf_, ch, msg->key, msg->velocity / 127.0f);
                    } else {
                        tsf_channel_note_off(tsf_, ch, msg->key);
                    }
                }
                break;
            case TML_NOTE_OFF:
                if (triggerNotes) {
                    tsf_channel_note_off(tsf_, ch, msg->key);
                }
                break;
            case TML_PITCH_BEND:
                tsf_channel_set_pitchwheel(tsf_, ch, msg->pitch_bend);
                break;
            case TML_CONTROL_CHANGE:
                tsf_channel_midi_control(tsf_, ch, msg->control, msg->control_value);
                break;
            default:
                break;
        }
    }

    tsf* tsf_;
    tml_message* rootMsg_;
    tml_message* cursor_;
    int64_t durationMs_;
    double currentTimeMs_ = 0.0;
    uint16_t muteMask_ = 0;
};

// ==============================================================================
// 3. libgme Engine (.spc, .nsf, .nsfe, .vgm, .vgz, .gbs, .hes, .ay, .kss, .sap)
// ==============================================================================
class GmeSession final : public SynthSession {
public:
    static std::unique_ptr<GmeSession> open(const uint8_t* rawBytes, size_t rawSize) {
        std::vector<uint8_t> inflated;
        const uint8_t* data = rawBytes;
        size_t size = rawSize;
        if (inflateGzipIfNeeded(rawBytes, rawSize, inflated)) {
            data = inflated.data();
            size = inflated.size();
        }
        Music_Emu* emu = nullptr;
        const gme_err_t err = gme_open_data(data, static_cast<long>(size), &emu, kOutputSampleRate);
        if (err != nullptr || !emu) {
            if (emu) gme_delete(emu);
            return nullptr;
        }
        auto session = std::unique_ptr<GmeSession>(new GmeSession(emu));
        session->selectSubSong(0);
        return session;
    }

    ~GmeSession() override {
        if (emu_) gme_delete(emu_);
    }

    const char* engineName() const override { return "libgme"; }
    int64_t durationMs() const override { return activeDurationMs_; }
    int subSongCount() const override { return std::max(1, gme_track_count(emu_)); }

    std::string subSongName(int index) const override {
        gme_info_t* info = nullptr;
        if (gme_track_info(emu_, &info, index) == nullptr && info) {
            std::string name = (info->song && info->song[0] != '\0') ? info->song : "";
            gme_free_info(info);
            if (!name.empty()) return name;
        }
        return "Track " + std::to_string(index + 1);
    }

    bool selectSubSong(int index) override {
        if (index < 0 || index >= subSongCount()) return false;
        if (gme_start_track(emu_, index) != nullptr) return false;
        gme_info_t* info = nullptr;
        int64_t durMs = kDefaultGmeDurationMs;
        if (gme_track_info(emu_, &info, index) == nullptr && info) {
            if (info->play_length > 0) {
                durMs = info->play_length;
            } else if (info->length > 0) {
                durMs = info->length;
            } else if (info->intro_length > 0 || info->loop_length > 0) {
                durMs = std::max(0, info->intro_length) + std::max(0, info->loop_length) * 2;
            }
            if (info->game && info->game[0] != '\0') title_ = info->game;
            if (info->song && info->song[0] != '\0') title_ = info->song;
            if (info->author && info->author[0] != '\0') artist_ = info->author;
            gme_free_info(info);
        }
        if (durMs <= 0) durMs = kDefaultGmeDurationMs;
        activeDurationMs_ = durMs;
        gme_set_fade(emu_, static_cast<int>(durMs));
        gme_mute_voices(emu_, muteMask_);
        return true;
    }

    int channelCount() const override { return std::max(0, gme_voice_count(emu_)); }

    std::string channelName(int index) const override {
        const char* name = gme_voice_name(emu_, index);
        if (name && name[0] != '\0') return name;
        return "Voice " + std::to_string(index + 1);
    }

    bool setChannelMuted(int index, bool muted) override {
        if (index < 0 || index >= channelCount() || index >= 31) return false;
        const int bit = (1 << index);
        if (muted) muteMask_ |= bit;
        else muteMask_ &= ~bit;
        gme_mute_voice(emu_, index, muted ? 1 : 0);
        return true;
    }

    bool seekMs(int64_t positionMs) override {
        const int clamped = static_cast<int>(std::clamp<int64_t>(positionMs, 0, activeDurationMs_));
        return gme_seek(emu_, clamped) == nullptr;
    }

    int renderPcm16(int16_t* outStereoInterleaved, int maxFrames) override {
        if (maxFrames <= 0 || gme_track_ended(emu_)) return 0;
        const gme_err_t err = gme_play(emu_, maxFrames * 2, outStereoInterleaved);
        if (err != nullptr) return 0;
        return maxFrames;
    }

    std::string metadataTitle() const override { return title_; }
    std::string metadataArtist() const override { return artist_; }

private:
    explicit GmeSession(Music_Emu* emu) : emu_(emu) {}
    Music_Emu* emu_;
    int64_t activeDurationMs_ = kDefaultGmeDurationMs;
    int muteMask_ = 0;
    std::string title_;
    std::string artist_;
};

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeOpen(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray moduleBytes,
    jint preferredEngine, // 0=auto, 1=openmpt, 2=tinysoundfont, 3=gme
    jstring soundFontPath,
    jbyteArray fallbackSoundFontBytes
) {
    if (!moduleBytes) return 0L;
    const jsize modLen = env->GetArrayLength(moduleBytes);
    if (modLen <= 0) return 0L;
    std::vector<uint8_t> modVec(static_cast<size_t>(modLen));
    env->GetByteArrayRegion(moduleBytes, 0, modLen, reinterpret_cast<jbyte*>(modVec.data()));

    const std::string sfPath = jstringToStd(env, soundFontPath);
    std::vector<uint8_t> fallbackSf;
    if (fallbackSoundFontBytes) {
        const jsize sfLen = env->GetArrayLength(fallbackSoundFontBytes);
        if (sfLen > 0) {
            fallbackSf.resize(static_cast<size_t>(sfLen));
            env->GetByteArrayRegion(fallbackSoundFontBytes, 0, sfLen, reinterpret_cast<jbyte*>(fallbackSf.data()));
        }
    }

    std::unique_ptr<SynthSession> session;
    auto tryMidi = [&]() {
        if (!session) {
            session = TinySoundFontSession::open(
                modVec.data(), modVec.size(),
                sfPath.empty() ? nullptr : sfPath.c_str(),
                fallbackSf.empty() ? nullptr : fallbackSf.data(),
                fallbackSf.size()
            );
        }
    };
    auto tryGme = [&]() {
        if (!session) session = GmeSession::open(modVec.data(), modVec.size());
    };
    auto tryOpenMpt = [&]() {
        if (!session) session = OpenMptSession::open(modVec.data(), modVec.size());
    };

    if (preferredEngine == 1) {
        tryOpenMpt();
    } else if (preferredEngine == 2) {
        tryMidi();
    } else if (preferredEngine == 3) {
        tryGme();
    } else {
        tryMidi();
        tryGme();
        tryOpenMpt();
    }

    return session ? reinterpret_cast<jlong>(session.release()) : 0L;
}

JNIEXPORT void JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeClose(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return;
    delete reinterpret_cast<SynthSession*>(handle);
}

JNIEXPORT jstring JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetEngineName(
    JNIEnv* env, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return env->NewStringUTF("");
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return env->NewStringUTF(s->engineName());
}

JNIEXPORT jlong JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetDurationMs(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return 0L;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->durationMs();
}

JNIEXPORT jint JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetSubSongCount(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return 0;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->subSongCount();
}

JNIEXPORT jstring JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetSubSongName(
    JNIEnv* env, jobject /* thiz */, jlong handle, jint index
) {
    if (handle == 0L) return env->NewStringUTF("");
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return env->NewStringUTF(s->subSongName(index).c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeSelectSubSong(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle, jint index
) {
    if (handle == 0L) return JNI_FALSE;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->selectSubSong(index) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetChannelCount(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return 0;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->channelCount();
}

JNIEXPORT jstring JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetChannelName(
    JNIEnv* env, jobject /* thiz */, jlong handle, jint index
) {
    if (handle == 0L) return env->NewStringUTF("");
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return env->NewStringUTF(s->channelName(index).c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeSetChannelMuted(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle, jint index, jboolean muted
) {
    if (handle == 0L) return JNI_FALSE;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->setChannelMuted(index, muted == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeSeekMs(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle, jlong positionMs
) {
    if (handle == 0L) return JNI_FALSE;
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return s->seekMs(positionMs) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeRenderPcm16(
    JNIEnv* env, jobject /* thiz */, jlong handle, jshortArray outStereoBuffer, jint maxFrames
) {
    if (handle == 0L || !outStereoBuffer || maxFrames <= 0) return 0;
    const jsize arrLen = env->GetArrayLength(outStereoBuffer);
    const int safeFrames = std::min<int>(maxFrames, arrLen / 2);
    if (safeFrames <= 0) return 0;

    std::vector<int16_t> pcm(static_cast<size_t>(safeFrames) * 2);
    int rendered = 0;
    {
        auto* s = reinterpret_cast<SynthSession*>(handle);
        std::lock_guard<std::mutex> lock(s->mutex);
        rendered = s->renderPcm16(pcm.data(), safeFrames);
    }
    if (rendered > 0) {
        env->SetShortArrayRegion(outStereoBuffer, 0, rendered * 2, reinterpret_cast<const jshort*>(pcm.data()));
    }
    return rendered;
}

JNIEXPORT jstring JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetTitle(
    JNIEnv* env, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return env->NewStringUTF("");
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return env->NewStringUTF(s->metadataTitle().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_danielsapps_suite1337_core_music_synth_SuiteSynthNativeBridge_nativeGetArtist(
    JNIEnv* env, jobject /* thiz */, jlong handle
) {
    if (handle == 0L) return env->NewStringUTF("");
    auto* s = reinterpret_cast<SynthSession*>(handle);
    std::lock_guard<std::mutex> lock(s->mutex);
    return env->NewStringUTF(s->metadataArtist().c_str());
}

} // extern "C"
