#include <jni.h>
#include <whisper.h>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <algorithm>
#include <cstdio>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
struct Decoder {
    whisper_context *ctx;
    std::atomic<bool> cancelled{false};
    std::mutex decoding;
    std::vector<float> audio;  // reused across nativeDecode calls under `decoding`
    explicit Decoder(whisper_context *value) : ctx(value) {}
    ~Decoder() { whisper_free(ctx); }
};
std::mutex handles_mutex;
std::unordered_map<jlong, std::shared_ptr<Decoder>> handles;
jlong next_id = 1;

void error(JNIEnv *env, const char *kind, const char *message) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass(kind);
    if (cls) {
        env->ThrowNew(cls, message);
        env->DeleteLocalRef(cls);
    }
}
void failure(JNIEnv *env) {
    try { throw; }
    catch (const std::bad_alloc &) { error(env, "java/lang/OutOfMemoryError", "Not enough memory for offline voice"); }
    catch (const std::invalid_argument &e) { error(env, "java/lang/IllegalArgumentException", e.what()); }
    catch (const std::exception &e) { error(env, "java/lang/IllegalStateException", e.what()); }
    catch (...) { error(env, "java/lang/IllegalStateException", "Offline voice decoder failed"); }
}
std::string string_bytes(JNIEnv *env, jbyteArray bytes, size_t max) {
    if (!bytes) throw std::invalid_argument("Missing string");
    const auto count = env->GetArrayLength(bytes);
    if (count < 0 || static_cast<size_t>(count) > max) throw std::invalid_argument("Voice argument is too long");
    std::string text(static_cast<size_t>(count), '\0');
    if (count > 0) {
        env->GetByteArrayRegion(bytes, 0, count, reinterpret_cast<jbyte *>(text.data()));
        if (env->ExceptionCheck()) throw std::runtime_error("Failed to read voice argument");
    }
    if (text.find('\0') != std::string::npos) throw std::invalid_argument("NUL is not allowed in voice arguments");
    return text;
}
jbyteArray output(JNIEnv *env, const std::string &text) {
    if (text.size() > static_cast<size_t>(INT32_MAX)) {
        throw std::runtime_error("Voice transcript exceeds JNI array limit");
    }
    const auto len = static_cast<jsize>(text.size());
    auto result = env->NewByteArray(len);
    if (result && len > 0) {
        env->SetByteArrayRegion(result, 0, len, reinterpret_cast<const jbyte *>(text.data()));
    }
    return result;
}
std::shared_ptr<Decoder> lookup(jlong id) {
    std::lock_guard<std::mutex> lock(handles_mutex);
    auto found = handles.find(id);
    if (found == handles.end()) throw std::runtime_error("Voice decoder is closed");
    return found->second;
}
bool abort_decode(void *data) { return static_cast<Decoder *>(data)->cancelled.load(); }
bool begin_decode(whisper_context *, whisper_state *, void *data) { return !abort_decode(data); }
bool cancelled(JNIEnv *env, const std::shared_ptr<Decoder> &decoder) {
    if (!decoder->cancelled.load()) return false;
    error(env, "java/util/concurrent/CancellationException", "Voice session cancelled");
    return true;
}
}

// Reads exactly [offset, offset + size) of a file: a plain GGML file or the STORED model.bin
// entry inside a verified speech pack ZIP, so the weights never need a second copy on disk.
struct Region {
    FILE *file;
    uint64_t remaining;
};
size_t region_read(void *data, void *output, size_t size) {
    auto *region = static_cast<Region *>(data);
    const auto wanted = static_cast<size_t>(std::min<uint64_t>(size, region->remaining));
    const auto count = std::fread(output, 1, wanted, region->file);
    region->remaining -= count;
    return count;
}
bool region_eof(void *data) {
    auto *region = static_cast<Region *>(data);
    return region->remaining == 0 || std::feof(region->file);
}
void region_close(void *) {}

extern "C" JNIEXPORT jlong JNICALL
Java_in_unsigned_keyboard_voice_NativeWhisper_nativeOpen(JNIEnv *env, jclass, jbyteArray path_bytes,
    jlong offset, jlong size) {
    try {
        const auto path = string_bytes(env, path_bytes, 4096);
        if (offset < 0 || size < 64 || size > 512LL * 1024 * 1024)
            throw std::invalid_argument("Voice model region is invalid or exceeds this decoder's 512 MiB limit");
        struct Closer { void operator()(FILE *f) const { std::fclose(f); } };
        std::unique_ptr<FILE, Closer> file(std::fopen(path.c_str(), "rb"));
        if (!file) throw std::invalid_argument("Voice model file is missing");
        if (fseeko(file.get(), 0, SEEK_END) != 0) throw std::invalid_argument("Voice model file is unreadable");
        const auto length = static_cast<int64_t>(ftello(file.get()));
        if (length < 0 || offset > length || size > length - offset)
            throw std::invalid_argument("Voice model is truncated");
        if (fseeko(file.get(), static_cast<off_t>(offset), SEEK_SET) != 0)
            throw std::invalid_argument("Voice model file is unreadable");
        uint32_t magic = 0;
        if (std::fread(&magic, sizeof(magic), 1, file.get()) != 1 || magic != 0x67676d6c)
            throw std::invalid_argument("Not a whisper.cpp GGML model");
        if (fseeko(file.get(), static_cast<off_t>(offset), SEEK_SET) != 0)
            throw std::invalid_argument("Voice model file is unreadable");
        Region region{file.get(), static_cast<uint64_t>(size)};
        whisper_model_loader loader{&region, region_read, region_eof, region_close};
        auto params = whisper_context_default_params();
        params.use_gpu = false;
        params.flash_attn = false;
        whisper_context *ctx = whisper_init_with_params(&loader, params);
        if (!ctx) throw std::invalid_argument("Cannot load voice model: damaged, incompatible, or insufficient memory");
        // Own immediately, including if map allocation fails.
        std::unique_ptr<whisper_context, decltype(&whisper_free)> owner(ctx, whisper_free);
        auto decoder = std::make_shared<Decoder>(ctx);
        owner.release();
        std::lock_guard<std::mutex> lock(handles_mutex);
        if (next_id == INT64_MAX) throw std::runtime_error("Voice handle limit reached");
        const auto id = next_id++;
        handles.emplace(id, std::move(decoder));
        return id;
    } catch (...) { failure(env); return 0; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_in_unsigned_keyboard_voice_NativeWhisper_nativeDecode(JNIEnv *env, jclass, jlong id,
    jfloatArray samples, jbyteArray language_bytes, jbyteArray prompt_bytes, jint threads) {
    try {
        auto decoder = lookup(id);
        // Never wait on a second inference call. Each context has exactly one owner at a time.
        std::unique_lock<std::mutex> lock(decoder->decoding, std::try_to_lock);
        if (!lock.owns_lock()) throw std::runtime_error("Voice decoder is already busy");
        if (cancelled(env, decoder)) return nullptr;
        if (!samples || threads < 1 || threads > 4) throw std::invalid_argument("Voice needs audio and 1–4 CPU threads");
        const auto count = env->GetArrayLength(samples);
        if (count < 0 || count > 480000) throw std::invalid_argument("Voice segments must not exceed 30 seconds at 16 kHz");
        auto language = string_bytes(env, language_bytes, 16);
        auto prompt = string_bytes(env, prompt_bytes, 1024);
        if (language.empty() || whisper_lang_id(language.c_str()) < 0)
            throw std::invalid_argument("Unsupported explicit Whisper language");
        if (!whisper_is_multilingual(decoder->ctx) && language != "en")
            throw std::invalid_argument("This English-only voice model cannot transcribe the selected language");
        auto &audio = decoder->audio;
        audio.resize(static_cast<size_t>(count));
        if (count > 0) {
            env->GetFloatArrayRegion(samples, 0, count, audio.data());
            if (env->ExceptionCheck()) return nullptr;
        }
        double energy = 0;
        for (const auto value : audio) {
            if (!std::isfinite(value) || std::abs(value) > 1.0f)
                throw std::invalid_argument("Voice PCM must contain finite samples in [-1, 1]");
            energy += static_cast<double>(value) * value;
        }
        // No invented transcript for zero/near-zero audio or sub-quarter-second fragments.
        // This is a conservative energy gate, NOT a speech/VAD or language quality claim.
        if (count < 4000 || energy < count * 1e-8) return output(env, "");
        auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.n_threads = threads;
        params.translate = false;
        params.no_context = true;
        params.no_timestamps = true;
        params.print_special = false;
        params.print_progress = false;
        params.print_realtime = false;
        params.print_timestamps = false;
        params.language = language.c_str();
        params.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
        params.suppress_nst = true;
        params.temperature_inc = 0.0f;
        params.abort_callback = abort_decode;
        params.abort_callback_user_data = decoder.get();
        params.encoder_begin_callback = begin_decode;
        params.encoder_begin_callback_user_data = decoder.get();
        const auto status = whisper_full(decoder->ctx, params, audio.data(), count);
        if (cancelled(env, decoder)) return nullptr;
        if (status != 0) throw std::runtime_error("Offline voice inference failed; stop and retry with a compatible model");
        std::string text;
        const auto segments = whisper_full_n_segments(decoder->ctx);
        for (int i = 0; i < segments; ++i) {
            if (const char *seg = whisper_full_get_segment_text(decoder->ctx, i)) text += seg;
        }
        if (cancelled(env, decoder)) return nullptr;
        return output(env, text);
    } catch (...) { failure(env); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_in_unsigned_keyboard_voice_NativeWhisper_nativeCancel(JNIEnv *, jclass, jlong id) {
    std::lock_guard<std::mutex> lock(handles_mutex);
    auto found = handles.find(id);
    if (found != handles.end()) found->second->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_in_unsigned_keyboard_voice_NativeWhisper_nativeClose(JNIEnv *, jclass, jlong id) {
    std::shared_ptr<Decoder> removed;
    {
        std::lock_guard<std::mutex> lock(handles_mutex);
        auto found = handles.find(id);
        if (found == handles.end()) return;
        removed = found->second;
        removed->cancelled.store(true);
        handles.erase(found);
    }
    // Destruction takes place outside the global lock. In-flight decode retains ownership.
}
