// JNI adapter between in.unsigned.keyboard.translate.NativeTranslator and CTranslate2 +
// SentencePiece. Callers verify the pack first (Rust, Engine.translationPack) and pass the
// region of every model file inside the pack ZIP; files are STORED, so they are read in place.
// Text crosses JNI as UTF-8 byte arrays, segments separated by '\n'.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <climits>
#include <cstdint>
#include <fstream>
#include <map>
#include <memory>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#include <ctranslate2/models/model.h>
#include <ctranslate2/models/model_reader.h>
#include <ctranslate2/models/sequence_to_sequence.h>
#include <ctranslate2/utils.h>
#include <sentencepiece_processor.h>

namespace {

constexpr jsize kMaxRegions = 256;
constexpr int64_t kMaxRegionBytes = 512LL * 1024 * 1024;
constexpr int64_t kMaxReadBytes = 64LL * 1024 * 1024;

struct Region {
    int64_t offset;
    int64_t size;
};

// Reads one region of a file through a small buffer, so the 200+ MB model.bin is streamed
// into CTranslate2's own storage instead of being copied into memory twice. Seekable within
// the region (CTranslate2 checks payload sizes against the end of the file).
class RegionBuf : public std::streambuf {
public:
    RegionBuf(const std::string& path, Region region) : region_(region), buffer_(1 << 16) {
        file_.open(path, std::ios::binary);
        if (!file_) throw std::runtime_error("cannot open the model pack");
        file_.seekg(region_.offset);
        if (!file_) throw std::runtime_error("cannot seek to model region");
        file_pos_ = region_.offset;
        setg(buffer_.data(), buffer_.data(), buffer_.data());
    }

protected:
    int_type underflow() override {
        if (gptr() < egptr()) return traits_type::to_int_type(*gptr());
        if (next_ >= region_.size) return traits_type::eof();
        const auto want = static_cast<std::streamsize>(std::min<int64_t>(region_.size - next_, buffer_.size()));
        const int64_t want_pos = region_.offset + next_;
        if (file_pos_ != want_pos || !file_.good()) {
            file_.clear();
            file_.seekg(want_pos);
            if (!file_) return traits_type::eof();
            file_pos_ = want_pos;
        }
        file_.read(buffer_.data(), want);
        const auto got = file_.gcount();
        if (got <= 0) return traits_type::eof();
        file_pos_ += got;
        next_ += got;
        setg(buffer_.data(), buffer_.data(), buffer_.data() + got);
        return traits_type::to_int_type(*gptr());
    }

    pos_type seekoff(off_type off, std::ios_base::seekdir dir, std::ios_base::openmode) override {
        const int64_t current = next_ - (egptr() - gptr());
        int64_t target = dir == std::ios_base::beg ? off : dir == std::ios_base::cur ? current + off : region_.size + off;
        if (target < 0 || target > region_.size) return pos_type(off_type(-1));
        next_ = target;
        setg(buffer_.data(), buffer_.data(), buffer_.data());
        return pos_type(target);
    }

    pos_type seekpos(pos_type pos, std::ios_base::openmode which) override {
        return seekoff(off_type(pos), std::ios_base::beg, which);
    }

private:
    std::ifstream file_;
    Region region_;
    int64_t next_ = 0;      // region offset of the byte after the buffered ones
    int64_t file_pos_ = -1; // current absolute stream position in file_
    std::vector<char> buffer_;
};

class RegionStream : public std::istream {
public:
    RegionStream(const std::string& path, Region region) : std::istream(nullptr), buf_(path, region) { rdbuf(&buf_); }

private:
    RegionBuf buf_;
};

// Serves model files from regions of the pack file.
class RegionReader : public ctranslate2::models::ModelReader {
public:
    RegionReader(std::string path, std::map<std::string, Region> regions)
        : path_(std::move(path)), regions_(std::move(regions)) {}

    std::string get_model_id() const override { return path_; }

    std::unique_ptr<std::istream> get_file(const std::string& filename, const bool) override {
        auto found = regions_.find(filename);
        if (found == regions_.end()) return nullptr;
        return std::make_unique<RegionStream>(path_, found->second);
    }

    std::string read(const Region& region) const {
        if (region.offset < 0 || region.size < 0 || region.size > kMaxReadBytes) {
            throw std::runtime_error("model region exceeds read limit");
        }
        std::ifstream in(path_, std::ios::binary);
        if (!in) throw std::runtime_error("cannot open the model pack");
        in.seekg(region.offset);
        if (!in) throw std::runtime_error("cannot seek to model region");
        std::string bytes(static_cast<size_t>(region.size), '\0');
        if (region.size > 0) {
            in.read(bytes.data(), region.size);
            if (in.gcount() != region.size) throw std::runtime_error("model pack is truncated");
        }
        return bytes;
    }

    const Region* region(const std::string& name) const {
        auto found = regions_.find(name);
        return found == regions_.end() ? nullptr : &found->second;
    }

private:
    std::string path_;
    std::map<std::string, Region> regions_;
};

struct Translator {
    std::unique_ptr<ctranslate2::models::SequenceToSequenceReplica> replica;
    sentencepiece::SentencePieceProcessor source_spm;
    std::atomic<bool> cancelled{false};
    std::mutex busy;  // one translation at a time per handle
    int threads = 1;
};

std::mutex handles_lock;
std::mutex ctranslate_threads_lock;  // serializes CTranslate2 process-global thread count updates
std::map<jlong, std::shared_ptr<Translator>> handles;
jlong next_handle = 1;

void set_ctranslate_threads(int threads) {
    std::lock_guard<std::mutex> lock(ctranslate_threads_lock);
    ctranslate2::set_num_threads(static_cast<size_t>(threads));
}

std::shared_ptr<Translator> lookup(jlong handle) {
    std::lock_guard<std::mutex> lock(handles_lock);
    auto found = handles.find(handle);
    return found == handles.end() ? nullptr : found->second;
}

void throw_java(JNIEnv* env, const char* type, const std::string& message) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass(type);
    if (cls != nullptr) {
        env->ThrowNew(cls, message.c_str());
        env->DeleteLocalRef(cls);
    }
}

bool read_jstring(JNIEnv* env, jstring value, std::string& out) {
    if (value == nullptr) {
        throw_java(env, "java/lang/IllegalArgumentException", "null string argument");
        return false;
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        throw_java(env, "java/lang/OutOfMemoryError", "failed to read JNI string");
        return false;
    }
    out.assign(chars);
    env->ReleaseStringUTFChars(value, chars);
    return true;
}

std::string bytes_of(JNIEnv* env, jbyteArray array) {
    const jsize length = env->GetArrayLength(array);
    if (length < 0) throw std::invalid_argument("negative byte array length");
    std::string out(static_cast<size_t>(length), '\0');
    if (length > 0) {
        env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte*>(out.data()));
        if (env->ExceptionCheck()) throw std::runtime_error("failed to read input bytes");
    }
    return out;
}

std::vector<std::string> split_lines(const std::string& text) {
    std::vector<std::string> lines;
    size_t start = 0;
    while (start <= text.size()) {
        size_t end = text.find('\n', start);
        if (end == std::string::npos) end = text.size();
        lines.push_back(text.substr(start, end - start));
        start = end + 1;
    }
    return lines;
}

// Target pieces to text the way IndicTransTokenizer.convert_tokens_to_string does.
std::string join_pieces(const std::vector<std::string>& pieces) {
    size_t total = 0;
    for (const auto& piece : pieces) total += piece.size();
    std::string joined;
    joined.reserve(total);
    for (const auto& piece : pieces) joined += piece;
    std::string out;
    out.reserve(joined.size());
    const std::string marker = "\xE2\x96\x81";  // U+2581
    for (size_t i = 0; i < joined.size();) {
        if (joined.compare(i, marker.size(), marker) == 0) {
            out += ' ';
            i += marker.size();
        } else {
            out += joined[i++];
        }
    }
    size_t first = out.find_first_not_of(' ');
    if (first == std::string::npos) return "";
    size_t last = out.find_last_not_of(' ');
    return out.substr(first, last - first + 1);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_in_unsigned_keyboard_translate_NativeTranslator_open(JNIEnv* env, jclass, jstring path, jobjectArray names,
                                                          jlongArray offsets, jlongArray sizes, jint threads) {
    if (path == nullptr || names == nullptr || offsets == nullptr || sizes == nullptr) {
        throw_java(env, "java/lang/IllegalArgumentException", "missing argument");
        return 0;
    }
    const jsize count = env->GetArrayLength(names);
    if (count <= 0 || count > kMaxRegions || count != env->GetArrayLength(offsets) ||
        count != env->GetArrayLength(sizes) || threads < 1 || threads > 8) {
        throw_java(env, "java/lang/IllegalArgumentException", "invalid regions or thread count");
        return 0;
    }
    std::vector<jlong> offset(static_cast<size_t>(count)), size(static_cast<size_t>(count));
    env->GetLongArrayRegion(offsets, 0, count, offset.data());
    if (env->ExceptionCheck()) return 0;
    env->GetLongArrayRegion(sizes, 0, count, size.data());
    if (env->ExceptionCheck()) return 0;
    std::map<std::string, Region> regions;
    for (jsize i = 0; i < count; ++i) {
        if (offset[i] < 0 || size[i] < 0 || size[i] > kMaxRegionBytes) {
            throw_java(env, "java/lang/IllegalArgumentException", "invalid region bounds");
            return 0;
        }
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (env->ExceptionCheck()) return 0;
        std::string region_name;
        const bool ok = read_jstring(env, name, region_name);
        if (name != nullptr) env->DeleteLocalRef(name);
        if (!ok) return 0;
        regions[std::move(region_name)] = Region{offset[i], size[i]};
    }
    std::string pack_path;
    if (!read_jstring(env, path, pack_path)) return 0;
    try {
        std::ifstream probe(pack_path, std::ios::binary | std::ios::ate);
        if (!probe) throw std::runtime_error("cannot open the model pack");
        const auto end_pos = probe.tellg();
        if (end_pos < 0) throw std::runtime_error("cannot determine model pack size");
        const int64_t file_length = static_cast<int64_t>(end_pos);
        for (const auto& entry : regions) {
            const Region& r = entry.second;
            if (r.offset > file_length || r.size > file_length - r.offset) {
                throw std::invalid_argument("model pack region exceeds file size");
            }
        }
        RegionReader reader(pack_path, regions);
        const Region* spm = reader.region("source.spm");
        if (spm == nullptr) throw std::runtime_error("source.spm missing");
        auto translator = std::make_shared<Translator>();
        translator->threads = threads;
        set_ctranslate_threads(threads);
        auto model = ctranslate2::models::Model::load(reader, ctranslate2::Device::CPU, 0,
                                                       ctranslate2::ComputeType::INT8);
        translator->replica = ctranslate2::models::SequenceToSequenceReplica::create_from_model(*model);
        const auto status = translator->source_spm.LoadFromSerializedProto(reader.read(*spm));
        if (!status.ok()) throw std::runtime_error("source.spm: " + status.ToString());
        std::lock_guard<std::mutex> lock(handles_lock);
        if (next_handle == INT64_MAX) throw std::runtime_error("translator handle limit reached");
        const jlong handle = next_handle++;
        handles[handle] = translator;
        return handle;
    } catch (const std::bad_alloc&) {
        throw_java(env, "java/lang/OutOfMemoryError", "not enough memory for the translation model");
    } catch (const std::invalid_argument& e) {
        throw_java(env, "java/lang/IllegalArgumentException", e.what());
    } catch (const std::exception& e) {
        throw_java(env, "java/io/IOException", std::string("translation model failed to load: ") + e.what());
    } catch (...) {
        throw_java(env, "java/io/IOException", "translation model failed to load");
    }
    return 0;
}

// Translate '\n'-separated pre-processed segments. Returns '\n'-separated raw target text, or
// null when cancelled. maxTokens bounds both the source (after SentencePiece) and the output.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_in_unsigned_keyboard_translate_NativeTranslator_translate(JNIEnv* env, jclass, jlong handle, jbyteArray text,
                                                               jstring source_tag, jstring target_tag, jint beam,
                                                               jint max_tokens) {
    auto translator = lookup(handle);
    if (!translator) {
        throw_java(env, "java/lang/IllegalStateException", "translator is closed");
        return nullptr;
    }
    if (text == nullptr || source_tag == nullptr || target_tag == nullptr || beam < 1 || beam > 8 ||
        max_tokens < 8 || max_tokens > 256) {
        throw_java(env, "java/lang/IllegalArgumentException", "invalid translation arguments");
        return nullptr;
    }
    std::unique_lock<std::mutex> busy(translator->busy, std::try_to_lock);
    if (!busy.owns_lock()) {
        throw_java(env, "java/lang/IllegalStateException", "translator is busy");
        return nullptr;
    }
    std::string src, tgt;
    if (!read_jstring(env, source_tag, src) || !read_jstring(env, target_tag, tgt)) {
        return nullptr;
    }
    std::string output;
    try {
        const auto segments = split_lines(bytes_of(env, text));
        set_ctranslate_threads(translator->threads);
        ctranslate2::TranslationOptions options;
        options.beam_size = static_cast<size_t>(beam);
        options.max_decoding_length = static_cast<size_t>(max_tokens);
        options.max_input_length = static_cast<size_t>(max_tokens);
        if (beam == 1) {
            options.callback = [translator](ctranslate2::GenerationStepResult) {
                return translator->cancelled.load();
            };
        }
        for (size_t i = 0; i < segments.size(); ++i) {
            if (translator->cancelled.load()) return nullptr;
            if (i > 0) output += '\n';
            if (segments[i].empty()) continue;
            std::vector<std::string> tokens{src, tgt};
            std::vector<std::string> pieces;
            translator->source_spm.Encode(segments[i], &pieces);
            tokens.insert(tokens.end(), pieces.begin(), pieces.end());
            auto results = translator->replica->translate({tokens}, {}, options);
            if (translator->cancelled.load()) return nullptr;
            if (!results.empty() && !results[0].hypotheses.empty()) output += join_pieces(results[0].hypotheses[0]);
        }
    } catch (const std::bad_alloc&) {
        throw_java(env, "java/lang/OutOfMemoryError", "not enough memory to translate");
        return nullptr;
    } catch (const std::invalid_argument& e) {
        throw_java(env, "java/lang/IllegalArgumentException", e.what());
        return nullptr;
    } catch (const std::exception& e) {
        throw_java(env, "java/io/IOException", std::string("translation failed: ") + e.what());
        return nullptr;
    } catch (...) {
        throw_java(env, "java/io/IOException", "translation failed");
        return nullptr;
    }
    if (output.size() > static_cast<size_t>(INT32_MAX)) {
        throw_java(env, "java/io/IOException", "translation output exceeds JNI array limit");
        return nullptr;
    }
    const jsize out_len = static_cast<jsize>(output.size());
    jbyteArray result = env->NewByteArray(out_len);
    if (result != nullptr && out_len > 0) {
        env->SetByteArrayRegion(result, 0, out_len, reinterpret_cast<const jbyte*>(output.data()));
    }
    return result;
}

// Stops a running translation (between segments; per token in greedy search). Permanent.
extern "C" JNIEXPORT void JNICALL
Java_in_unsigned_keyboard_translate_NativeTranslator_cancel(JNIEnv*, jclass, jlong handle) {
    auto translator = lookup(handle);
    if (translator) translator->cancelled.store(true);
}

// Releases the handle. A translation still running keeps its own reference until it returns.
extern "C" JNIEXPORT void JNICALL
Java_in_unsigned_keyboard_translate_NativeTranslator_close(JNIEnv*, jclass, jlong handle) {
    std::shared_ptr<Translator> translator;
    {
        std::lock_guard<std::mutex> lock(handles_lock);
        auto found = handles.find(handle);
        if (found == handles.end()) return;
        translator = found->second;
        handles.erase(found);
    }
    translator->cancelled.store(true);
}
