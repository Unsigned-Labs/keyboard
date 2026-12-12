#include "unsigned_fcitx5.h"

#include <fcitx-utils/capabilityflags.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/keysym.h>
#include <fcitx-utils/utf8.h>
#include <fcitx/candidatelist.h>
#include <fcitx/event.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodentry.h>
#include <fcitx/inputpanel.h>
#include <fcitx/text.h>

#include <algorithm>
#include <cctype>
#include <csignal>
#include <cstdlib>
#include <cstring>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

namespace unsigned_ime {

namespace {

constexpr const char *kUniquePrefix = "unsigned-";
constexpr int kPageSize = 9;

bool fileExists(const std::string &path) {
    struct stat st {};
    return !path.empty() && stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

std::string trimLine(std::string s) {
    while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) {
        s.pop_back();
    }
    return s;
}

void skipWs(const std::string &s, size_t &i) {
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) {
        ++i;
    }
}

void appendUtf8(std::string &out, uint32_t cp) {
    if (cp <= 0x7F) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FF) {
        out.push_back(static_cast<char>(0xC0 | ((cp >> 6) & 0x1F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp <= 0xFFFF) {
        out.push_back(static_cast<char>(0xE0 | ((cp >> 12) & 0x0F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp <= 0x10FFFF) {
        out.push_back(static_cast<char>(0xF0 | ((cp >> 18) & 0x07)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

bool parseJsonString(const std::string &s, size_t &i, std::string &out) {
    skipWs(s, i);
    if (i >= s.size() || s[i] != '"') {
        return false;
    }
    ++i;
    out.clear();
    while (i < s.size()) {
        char c = s[i++];
        if (c == '"') {
            return true;
        }
        if (c == '\\' && i < s.size()) {
            char e = s[i++];
            switch (e) {
            case '"': out.push_back('"'); break;
            case '\\': out.push_back('\\'); break;
            case '/': out.push_back('/'); break;
            case 'b': out.push_back('\b'); break;
            case 'f': out.push_back('\f'); break;
            case 'n': out.push_back('\n'); break;
            case 'r': out.push_back('\r'); break;
            case 't': out.push_back('\t'); break;
            case 'u': {
                if (i + 4 <= s.size()) {
                    uint32_t cp = 0;
                    bool ok = true;
                    for (int k = 0; k < 4; ++k) {
                        char h = s[i + k];
                        cp <<= 4;
                        if (h >= '0' && h <= '9') cp |= static_cast<uint32_t>(h - '0');
                        else if (h >= 'a' && h <= 'f') cp |= static_cast<uint32_t>(h - 'a' + 10);
                        else if (h >= 'A' && h <= 'F') cp |= static_cast<uint32_t>(h - 'A' + 10);
                        else { ok = false; break; }
                    }
                    if (ok) {
                        i += 4;
                        if (cp >= 0xD800 && cp <= 0xDBFF && i + 6 <= s.size() &&
                            s[i] == '\\' && s[i + 1] == 'u') {
                            uint32_t low = 0;
                            bool low_ok = true;
                            for (int k = 0; k < 4; ++k) {
                                char h = s[i + 2 + k];
                                low <<= 4;
                                if (h >= '0' && h <= '9') low |= static_cast<uint32_t>(h - '0');
                                else if (h >= 'a' && h <= 'f') low |= static_cast<uint32_t>(h - 'a' + 10);
                                else if (h >= 'A' && h <= 'F') low |= static_cast<uint32_t>(h - 'A' + 10);
                                else { low_ok = false; break; }
                            }
                            if (low_ok && low >= 0xDC00 && low <= 0xDFFF) {
                                i += 6;
                                cp = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
                            }
                        }
                        appendUtf8(out, cp);
                    }
                }
                break;
            }
            default:
                out.push_back(e);
                break;
            }
        } else {
            out.push_back(c);
        }
    }
    return false;
}

void skipJsonValue(const std::string &s, size_t &i) {
    skipWs(s, i);
    if (i >= s.size()) return;
    if (s[i] == '"') {
        std::string dummy;
        parseJsonString(s, i, dummy);
        return;
    }
    if (s[i] == '{' || s[i] == '[') {
        char open = s[i];
        char close = (open == '{') ? '}' : ']';
        int depth = 1;
        ++i;
        while (i < s.size() && depth > 0) {
            if (s[i] == '"') {
                std::string dummy;
                parseJsonString(s, i, dummy);
                continue;
            }
            if (s[i] == open) ++depth;
            else if (s[i] == close) --depth;
            ++i;
        }
        return;
    }
    while (i < s.size() && s[i] != ',' && s[i] != '}' && s[i] != ']' &&
           !std::isspace(static_cast<unsigned char>(s[i]))) {
        ++i;
    }
}

std::vector<std::string> parseStringArray(const std::string &json) {
    std::vector<std::string> result;
    size_t i = 0;
    skipWs(json, i);
    if (i >= json.size() || json[i] != '[') return result;
    ++i;
    while (i < json.size()) {
        skipWs(json, i);
        if (i >= json.size() || json[i] == ']') break;
        std::string val;
        if (parseJsonString(json, i, val)) {
            if (!val.empty()) result.push_back(std::move(val));
        } else {
            skipJsonValue(json, i);
        }
        skipWs(json, i);
        if (i < json.size() && json[i] == ',') ++i;
    }
    return result;
}

std::vector<std::string> parseCandidateTexts(const std::string &json) {
    std::vector<std::string> result;
    size_t i = 0;
    skipWs(json, i);
    if (i >= json.size() || json[i] != '[') return result;
    ++i;
    while (i < json.size()) {
        skipWs(json, i);
        if (i >= json.size() || json[i] == ']') break;
        if (json[i] == '{') {
            ++i;
            std::string text;
            while (i < json.size()) {
                skipWs(json, i);
                if (i >= json.size() || json[i] == '}') {
                    if (i < json.size()) ++i;
                    break;
                }
                std::string key;
                if (!parseJsonString(json, i, key)) break;
                skipWs(json, i);
                if (i < json.size() && json[i] == ':') ++i;
                skipWs(json, i);
                if (key == "text" && i < json.size() && json[i] == '"') {
                    parseJsonString(json, i, text);
                } else {
                    skipJsonValue(json, i);
                }
                skipWs(json, i);
                if (i < json.size() && json[i] == ',') ++i;
            }
            if (!text.empty()) result.push_back(std::move(text));
        } else {
            skipJsonValue(json, i);
        }
        skipWs(json, i);
        if (i < json.size() && json[i] == ',') ++i;
    }
    return result;
}

std::vector<InputMethodInfo> parseInputMethods(const std::string &json) {
    std::vector<InputMethodInfo> result;
    size_t i = 0;
    skipWs(json, i);
    if (i >= json.size() || json[i] != '[') return result;
    ++i;
    while (i < json.size()) {
        skipWs(json, i);
        if (i >= json.size() || json[i] == ']') break;
        if (json[i] == '{') {
            ++i;
            InputMethodInfo info;
            while (i < json.size()) {
                skipWs(json, i);
                if (i >= json.size() || json[i] == '}') {
                    if (i < json.size()) ++i;
                    break;
                }
                std::string key;
                if (!parseJsonString(json, i, key)) break;
                skipWs(json, i);
                if (i < json.size() && json[i] == ':') ++i;
                skipWs(json, i);
                if (i < json.size() && json[i] == '"') {
                    std::string val;
                    parseJsonString(json, i, val);
                    if (key == "id") info.id = std::move(val);
                    else if (key == "name") info.name = std::move(val);
                    else if (key == "short_label") info.short_label = std::move(val);
                    else if (key == "language") info.language = std::move(val);
                    else if (key == "style") info.style = std::move(val);
                } else {
                    skipJsonValue(json, i);
                }
                skipWs(json, i);
                if (i < json.size() && json[i] == ',') ++i;
            }
            if (!info.id.empty()) {
                if (info.name.empty()) info.name = info.id;
                if (info.short_label.empty()) info.short_label = "UN";
                if (info.language.empty()) info.language = "en";
                if (info.style.empty()) info.style = "phonetic";
                result.push_back(std::move(info));
            }
        } else {
            skipJsonValue(json, i);
        }
        skipWs(json, i);
        if (i < json.size() && json[i] == ',') ++i;
    }
    return result;
}

class UnsignedCandidateWord : public fcitx::CandidateWord {
public:
    UnsignedCandidateWord(UnsignedState *state, int index, std::string text)
        : fcitx::CandidateWord(fcitx::Text(text)),
          state_(state),
          index_(index) {}

    void select(fcitx::InputContext * /*inputContext*/) const override {
        if (state_) {
            state_->selectCandidate(index_);
        }
    }

private:
    UnsignedState *state_;
    int index_;
};

} // namespace

// ---------------------------------------------------------------------------
// BackendClient
// ---------------------------------------------------------------------------

BackendClient::~BackendClient() {
    stop();
}

std::string BackendClient::findBinary() const {
    if (const char *env_bin = std::getenv("UNSIGNED_KEYBOARD_BIN")) {
        if (fileExists(env_bin)) return env_bin;
    }
    const char *home = std::getenv("HOME");
    std::vector<std::string> candidates;
    if (home && *home) {
        candidates.emplace_back(std::string(home) + "/.local/bin/ibus-engine-unsigned");
        candidates.emplace_back(std::string(home) + "/.local/bin/unsigned-keyboard");
    }
    candidates.emplace_back("/usr/local/bin/ibus-engine-unsigned");
    candidates.emplace_back("/usr/bin/ibus-engine-unsigned");
    candidates.emplace_back("/usr/local/bin/unsigned-keyboard");
    candidates.emplace_back("/usr/bin/unsigned-keyboard");
    for (const auto &path : candidates) {
        if (fileExists(path)) return path;
    }
    return "ibus-engine-unsigned";
}

bool BackendClient::ensureStarted() {
    if (pid_ > 0 && to_child_ && from_child_) {
        int status = 0;
        pid_t r = waitpid(pid_, &status, WNOHANG);
        if (r == 0) {
            return true;
        }
        stop();
    }

    int in_pipe[2] = {-1, -1};
    int out_pipe[2] = {-1, -1};
    if (pipe(in_pipe) != 0) return false;
    if (pipe(out_pipe) != 0) {
        close(in_pipe[0]);
        close(in_pipe[1]);
        return false;
    }

    std::string bin = findBinary();
    pid_t pid = fork();
    if (pid < 0) {
        close(in_pipe[0]);
        close(in_pipe[1]);
        close(out_pipe[0]);
        close(out_pipe[1]);
        return false;
    }
    if (pid == 0) {
        dup2(in_pipe[0], STDIN_FILENO);
        dup2(out_pipe[1], STDOUT_FILENO);
        close(in_pipe[0]);
        close(in_pipe[1]);
        close(out_pipe[0]);
        close(out_pipe[1]);
        execlp(bin.c_str(), bin.c_str(), static_cast<char *>(nullptr));
        _exit(127);
    }

    close(in_pipe[0]);
    close(out_pipe[1]);
    pid_ = pid;
    to_child_ = fdopen(in_pipe[1], "w");
    from_child_ = fdopen(out_pipe[0], "r");
    if (!to_child_ || !from_child_) {
        stop();
        return false;
    }

    char line[4096];
    if (!std::fgets(line, sizeof(line), from_child_)) {
        stop();
        return false;
    }
    std::string ready = trimLine(line);
    if (ready != "READY") {
        stop();
        return false;
    }
    if (!current_im_.empty()) {
        sendRaw("SET_INPUT_METHOD " + current_im_);
    }
    return true;
}

void BackendClient::stop() {
    if (to_child_) {
        std::fclose(to_child_);
        to_child_ = nullptr;
    }
    if (from_child_) {
        std::fclose(from_child_);
        from_child_ = nullptr;
    }
    if (pid_ > 0) {
        int status = 0;
        if (waitpid(pid_, &status, WNOHANG) == 0) {
            kill(pid_, SIGTERM);
            waitpid(pid_, &status, 0);
        }
        pid_ = -1;
    }
}

std::string BackendClient::sendRaw(const std::string &command) {
    if (!to_child_ || !from_child_) return {};
    if (std::fprintf(to_child_, "%s\n", command.c_str()) < 0 ||
        std::fflush(to_child_) != 0) {
        return {};
    }
    std::string response;
    char buf[4096];
    while (std::fgets(buf, sizeof(buf), from_child_)) {
        response.append(buf);
        if (!response.empty() && response.back() == '\n') {
            break;
        }
    }
    return trimLine(response);
}

std::string BackendClient::ask(const std::string &command) {
    for (int attempt = 0; attempt < 2; ++attempt) {
        if (!ensureStarted()) return {};
        std::string resp = sendRaw(command);
        if (!resp.empty()) return resp;
        stop();
    }
    return {};
}

bool BackendClient::setInputMethod(const std::string &id) {
    if (id.empty()) return false;
    current_im_ = id;
    std::string resp = ask("SET_INPUT_METHOD " + id);
    return resp.rfind("OK", 0) == 0;
}

std::vector<InputMethodInfo> BackendClient::listInputMethods() {
    std::string resp = ask("LIST");
    const std::string prefix = "INPUT_METHODS ";
    if (resp.rfind(prefix, 0) != 0) return {};
    return parseInputMethods(resp.substr(prefix.size()));
}

std::vector<std::string> BackendClient::candidates(const std::string &buffer) {
    std::string resp = ask("CANDIDATES " + buffer);
    const std::string prefix = "CANDIDATES ";
    if (resp.rfind(prefix, 0) != 0) return {};
    return parseCandidateTexts(resp.substr(prefix.size()));
}

std::string BackendClient::correct(const std::string &buffer) {
    std::string resp = ask("CORRECT " + buffer);
    const std::string prefix = "CORRECTION ";
    if (resp.rfind(prefix, 0) != 0) return {};
    return resp.substr(prefix.size());
}

std::vector<std::string> BackendClient::nextWords(const std::string &prev) {
    std::string resp = ask("NEXT_WORDS " + prev);
    const std::string prefix = "NEXT_WORDS ";
    if (resp.rfind(prefix, 0) != 0) return {};
    return parseStringArray(resp.substr(prefix.size()));
}

void BackendClient::learn(const std::string &prev, const std::string &word) {
    if (word.empty()) return;
    ask("LEARN " + prev + "\t" + word);
}

// ---------------------------------------------------------------------------
// UnsignedState
// ---------------------------------------------------------------------------

UnsignedState::UnsignedState(UnsignedEngine *engine, fcitx::InputContext *ic)
    : engine_(engine), ic_(ic) {}

bool UnsignedState::isLatinStyle() const {
    return engine_->styleFor(im_id_) == "latin";
}

bool UnsignedState::isWordChar(uint32_t ch) const {
    if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) return true;
    if (ch == '\'' || ch == '`') return true;
    return false;
}

void UnsignedState::activate(const std::string &im_id) {
    im_id_ = im_id;
    engine_->backend().setInputMethod(im_id_);
    reset();
}

void UnsignedState::deactivate() {
    if (!buffer_.empty()) {
        commitCurrent("");
    } else {
        clearBuffer(true);
    }
}

void UnsignedState::reset() {
    buffer_.clear();
    prev_word_.clear();
    candidates_.clear();
    cursor_ = 0;
    showing_next_words_ = false;
    updateUI();
}

void UnsignedState::clearBuffer(bool clear_next_words) {
    buffer_.clear();
    if (clear_next_words) {
        candidates_.clear();
        cursor_ = 0;
        showing_next_words_ = false;
    }
    updateUI();
}

void UnsignedState::refresh() {
    showing_next_words_ = false;
    if (buffer_.empty()) {
        candidates_.clear();
        cursor_ = 0;
        updateUI();
        return;
    }
    engine_->backend().setInputMethod(im_id_);
    auto cands = engine_->backend().candidates(buffer_);
    if (isLatinStyle()) {
        if (cands.empty() || cands.front() != buffer_) {
            cands.erase(std::remove(cands.begin(), cands.end(), buffer_), cands.end());
            cands.insert(cands.begin(), buffer_);
        }
    }
    candidates_ = std::move(cands);
    cursor_ = 0;
    updateUI();
}

void UnsignedState::showNextWords() {
    if (prev_word_.empty()) {
        candidates_.clear();
        cursor_ = 0;
        showing_next_words_ = false;
        updateUI();
        return;
    }
    engine_->backend().setInputMethod(im_id_);
    auto next = engine_->backend().nextWords(prev_word_);
    candidates_ = std::move(next);
    cursor_ = 0;
    showing_next_words_ = !candidates_.empty();
    updateUI();
}

void UnsignedState::learnAndPredict(const std::string &committed) {
    if (!committed.empty()) {
        engine_->backend().learn(prev_word_, committed);
        prev_word_ = committed;
    }
    showNextWords();
}

void UnsignedState::commitText(const std::string &text, bool learn_word) {
    ic_->commitString(text);
    buffer_.clear();
    candidates_.clear();
    cursor_ = 0;
    showing_next_words_ = false;
    if (learn_word) {
        learnAndPredict(text);
    } else {
        updateUI();
    }
}

void UnsignedState::commitCurrent(const std::string &suffix) {
    std::string chosen;
    if (!candidates_.empty() && cursor_ >= 0 &&
        cursor_ < static_cast<int>(candidates_.size())) {
        chosen = candidates_[cursor_];
    } else {
        chosen = buffer_;
    }
    if (suffix == " " && isLatinStyle() && cursor_ == 0 && !buffer_.empty()) {
        std::string corr = engine_->backend().correct(buffer_);
        if (!corr.empty()) {
            chosen = corr;
        }
    }
    ic_->commitString(chosen + suffix);
    buffer_.clear();
    candidates_.clear();
    cursor_ = 0;
    showing_next_words_ = false;
    if (suffix == " ") {
        learnAndPredict(chosen);
    } else {
        if (!chosen.empty()) {
            engine_->backend().learn(prev_word_, chosen);
            prev_word_.clear();
        }
        updateUI();
    }
}

void UnsignedState::selectCandidate(int index) {
    if (index < 0 || index >= static_cast<int>(candidates_.size())) return;
    std::string chosen = candidates_[index];
    if (showing_next_words_) {
        ic_->commitString(chosen + " ");
        candidates_.clear();
        cursor_ = 0;
        showing_next_words_ = false;
        learnAndPredict(chosen);
    } else {
        commitText(chosen, true);
    }
}

void UnsignedState::updateUI() {
    auto &panel = ic_->inputPanel();
    panel.reset();

    if (!buffer_.empty()) {
        fcitx::Text preedit(buffer_);
        preedit.setCursor(static_cast<int>(buffer_.size()));
        if (ic_->capabilityFlags().test(fcitx::CapabilityFlag::Preedit)) {
            panel.setClientPreedit(preedit);
        } else {
            panel.setPreedit(preedit);
        }
    }

    if (!candidates_.empty()) {
        auto list = std::make_unique<fcitx::CommonCandidateList>();
        list->setPageSize(kPageSize);
        list->setLayoutHint(fcitx::CandidateLayoutHint::Horizontal);
        fcitx::KeyList sel_keys;
        for (int n = 1; n <= kPageSize; ++n) {
            sel_keys.emplace_back(static_cast<fcitx::KeySym>(FcitxKey_0 + n));
        }
        list->setSelectionKey(sel_keys);
        for (size_t i = 0; i < candidates_.size(); ++i) {
            list->append<UnsignedCandidateWord>(this, static_cast<int>(i),
                                                candidates_[i]);
        }
        if (cursor_ >= 0 && cursor_ < static_cast<int>(candidates_.size())) {
            list->setGlobalCursorIndex(cursor_);
        }
        panel.setCandidateList(std::move(list));
    }

    ic_->updatePreedit();
    ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

void UnsignedState::keyEvent(fcitx::KeyEvent &event) {
    if (event.isRelease()) return;

    const auto key = event.key();
    const auto sym = key.sym();

    if (key.states().testAny(fcitx::KeyStates{
            fcitx::KeyState::Ctrl, fcitx::KeyState::Alt,
            fcitx::KeyState::Super})) {
        if (!buffer_.empty()) {
            commitCurrent("");
        } else if (showing_next_words_) {
            clearBuffer(true);
        }
        return;
    }

    if (!candidates_.empty() && sym >= FcitxKey_1 && sym <= FcitxKey_9 &&
        !key.states().test(fcitx::KeyState::Shift)) {
        int digit = static_cast<int>(sym - FcitxKey_1);
        int page_start = (cursor_ / kPageSize) * kPageSize;
        int idx = page_start + digit;
        if (idx < static_cast<int>(candidates_.size())) {
            selectCandidate(idx);
            event.filterAndAccept();
            return;
        }
    }

    if (showing_next_words_ && buffer_.empty()) {
        if (sym == FcitxKey_Escape) {
            clearBuffer(true);
            event.filterAndAccept();
            return;
        }
        if (sym == FcitxKey_Right || sym == FcitxKey_Down || sym == FcitxKey_Tab) {
            cursor_ = (cursor_ + 1) % static_cast<int>(candidates_.size());
            updateUI();
            event.filterAndAccept();
            return;
        }
        if (sym == FcitxKey_Left || sym == FcitxKey_Up) {
            cursor_ = (cursor_ - 1 + static_cast<int>(candidates_.size())) %
                      static_cast<int>(candidates_.size());
            updateUI();
            event.filterAndAccept();
            return;
        }
        if (sym == FcitxKey_Return || sym == FcitxKey_KP_Enter) {
            selectCandidate(cursor_);
            event.filterAndAccept();
            return;
        }
    }

    uint32_t ch = fcitx::Key::keySymToUnicode(sym);
    if (isWordChar(ch)) {
        buffer_.push_back(static_cast<char>(ch));
        refresh();
        event.filterAndAccept();
        return;
    }

    if (buffer_.empty()) {
        if (showing_next_words_) {
            clearBuffer(true);
        }
        if (sym == FcitxKey_Return || sym == FcitxKey_KP_Enter ||
            sym == FcitxKey_BackSpace || ch == '.' || ch == '!' || ch == '?') {
            prev_word_.clear();
        }
        return;
    }

    if (sym == FcitxKey_BackSpace) {
        buffer_.pop_back();
        refresh();
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Escape) {
        clearBuffer(true);
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_space) {
        commitCurrent(" ");
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Return || sym == FcitxKey_KP_Enter) {
        commitCurrent("");
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Tab || sym == FcitxKey_Down || sym == FcitxKey_Right) {
        if (!candidates_.empty()) {
            cursor_ = (cursor_ + 1) % static_cast<int>(candidates_.size());
            updateUI();
        }
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Up || sym == FcitxKey_Left) {
        if (!candidates_.empty()) {
            cursor_ = (cursor_ - 1 + static_cast<int>(candidates_.size())) %
                      static_cast<int>(candidates_.size());
            updateUI();
        }
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Page_Down) {
        if (!candidates_.empty()) {
            int next = cursor_ + kPageSize;
            if (next < static_cast<int>(candidates_.size())) {
                cursor_ = next;
                updateUI();
            }
        }
        event.filterAndAccept();
        return;
    }
    if (sym == FcitxKey_Page_Up) {
        if (!candidates_.empty()) {
            int prev = cursor_ - kPageSize;
            cursor_ = std::max(0, prev);
            updateUI();
        }
        event.filterAndAccept();
        return;
    }

    if (ch >= 0x20 && ch <= 0x7E) {
        std::string s(1, static_cast<char>(ch));
        commitCurrent(s);
        event.filterAndAccept();
        return;
    }

    commitCurrent("");
}

// ---------------------------------------------------------------------------
// UnsignedEngine
// ---------------------------------------------------------------------------

UnsignedEngine::UnsignedEngine(fcitx::Instance *instance)
    : instance_(instance),
      factory_([this](fcitx::InputContext &ic) {
          return new UnsignedState(this, &ic);
      }) {
    instance_->inputContextManager().registerProperty("unsignedState",
                                                      &factory_);
}

std::string UnsignedEngine::stripPrefix(const std::string &unique_name) {
    const std::string prefix(kUniquePrefix);
    if (unique_name.rfind(prefix, 0) == 0) {
        return unique_name.substr(prefix.size());
    }
    return unique_name;
}

std::string UnsignedEngine::styleFor(const std::string &im_id) const {
    auto it = styles_.find(im_id);
    if (it != styles_.end()) return it->second;
    return "phonetic";
}

std::vector<fcitx::InputMethodEntry> UnsignedEngine::listInputMethods() {
    std::vector<fcitx::InputMethodEntry> entries;
    styles_.clear();
    auto methods = backend_.listInputMethods();
    for (const auto &m : methods) {
        styles_[m.id] = m.style;
        fcitx::InputMethodEntry entry(std::string(kUniquePrefix) + m.id,
                                      m.name + " (Keyboard by Unsigned)", m.language,
                                      "unsigned");
        entry.setLabel(m.short_label)
            .setIcon("input-keyboard")
            .setConfigurable(false);
        entries.push_back(std::move(entry));
    }
    return entries;
}

void UnsignedEngine::activate(const fcitx::InputMethodEntry &entry,
                              fcitx::InputContextEvent &event) {
    auto *state = event.inputContext()->propertyFor(&factory_);
    state->activate(stripPrefix(entry.uniqueName()));
}

void UnsignedEngine::deactivate(const fcitx::InputMethodEntry &entry,
                                fcitx::InputContextEvent &event) {
    (void)entry;
    auto *state = event.inputContext()->propertyFor(&factory_);
    state->deactivate();
}

void UnsignedEngine::keyEvent(const fcitx::InputMethodEntry &entry,
                              fcitx::KeyEvent &keyEvent) {
    (void)entry;
    auto *state = keyEvent.inputContext()->propertyFor(&factory_);
    state->keyEvent(keyEvent);
}

void UnsignedEngine::reset(const fcitx::InputMethodEntry &entry,
                           fcitx::InputContextEvent &event) {
    (void)entry;
    auto *state = event.inputContext()->propertyFor(&factory_);
    state->reset();
}

void UnsignedEngine::reloadConfig() {
    backend_.stop();
}

} // namespace unsigned_ime

#if defined(FCITX_ADDON_FACTORY_V2_BACKWARDS)
FCITX_ADDON_FACTORY_V2_BACKWARDS(unsigned, unsigned_ime::UnsignedEngineFactory)
#elif defined(FCITX_ADDON_FACTORY_V2)
FCITX_ADDON_FACTORY_V2(unsigned, unsigned_ime::UnsignedEngineFactory)
FCITX_ADDON_FACTORY(unsigned_ime::UnsignedEngineFactory)
#else
FCITX_ADDON_FACTORY(unsigned_ime::UnsignedEngineFactory)
extern "C" {
FCITXCORE_EXPORT
::fcitx::AddonFactory *fcitx_addon_factory_instance_unsigned() {
    return fcitx_addon_factory_instance();
}
}
#endif
