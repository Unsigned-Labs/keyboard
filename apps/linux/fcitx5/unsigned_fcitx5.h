#ifndef UNSIGNED_FCITX5_H
#define UNSIGNED_FCITX5_H

#include <fcitx-utils/key.h>
#include <fcitx/addonfactory.h>
#include <fcitx/addoninstance.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputcontext.h>
#include <fcitx/inputcontextproperty.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/instance.h>

#include <cstdio>
#include <memory>
#include <string>
#include <sys/types.h>
#include <unordered_map>
#include <vector>

namespace unsigned_ime {

struct InputMethodInfo {
    std::string id;
    std::string name;
    std::string short_label;
    std::string language;
    std::string style; // "phonetic" or "latin"
};

class BackendClient {
public:
    BackendClient() = default;
    ~BackendClient();

    BackendClient(const BackendClient &) = delete;
    BackendClient &operator=(const BackendClient &) = delete;

    std::string findBinary() const;
    bool ensureStarted();
    void stop();

    bool setInputMethod(const std::string &id);
    std::string ask(const std::string &command);
    std::vector<InputMethodInfo> listInputMethods();
    std::vector<std::string> candidates(const std::string &buffer);
    std::string correct(const std::string &buffer);
    std::vector<std::string> nextWords(const std::string &prev);
    void learn(const std::string &prev, const std::string &word);

private:
    std::string sendRaw(const std::string &command);

    pid_t pid_ = -1;
    FILE *to_child_ = nullptr;
    FILE *from_child_ = nullptr;
    std::string current_im_;
};

class UnsignedEngine;

class UnsignedState : public fcitx::InputContextProperty {
public:
    UnsignedState(UnsignedEngine *engine, fcitx::InputContext *ic);

    void activate(const std::string &im_id);
    void deactivate();
    void reset();
    void keyEvent(fcitx::KeyEvent &event);
    void selectCandidate(int index);

private:
    void refresh();
    void showNextWords();
    void learnAndPredict(const std::string &committed);
    void commitText(const std::string &text, bool learn_word);
    void commitCurrent(const std::string &suffix);
    void clearBuffer(bool clear_next_words);
    void updateUI();
    bool isLatinStyle() const;
    bool isWordChar(uint32_t ch) const;

    UnsignedEngine *engine_;
    fcitx::InputContext *ic_;
    std::string im_id_;
    std::string buffer_;
    std::string prev_word_;
    std::vector<std::string> candidates_;
    int cursor_ = 0;
    bool showing_next_words_ = false;
};

class UnsignedEngine : public fcitx::InputMethodEngineV2 {
public:
    explicit UnsignedEngine(fcitx::Instance *instance);
    ~UnsignedEngine() override = default;

    std::vector<fcitx::InputMethodEntry> listInputMethods() override;
    void activate(const fcitx::InputMethodEntry &entry,
                  fcitx::InputContextEvent &event) override;
    void deactivate(const fcitx::InputMethodEntry &entry,
                    fcitx::InputContextEvent &event) override;
    void keyEvent(const fcitx::InputMethodEntry &entry,
                  fcitx::KeyEvent &keyEvent) override;
    void reset(const fcitx::InputMethodEntry &entry,
               fcitx::InputContextEvent &event) override;
    void reloadConfig() override;

    BackendClient &backend() { return backend_; }
    std::string styleFor(const std::string &im_id) const;
    static std::string stripPrefix(const std::string &unique_name);

private:
    fcitx::Instance *instance_;
    BackendClient backend_;
    std::unordered_map<std::string, std::string> styles_;
    fcitx::FactoryFor<UnsignedState> factory_;
};

class UnsignedEngineFactory : public fcitx::AddonFactory {
public:
    fcitx::AddonInstance *create(fcitx::AddonManager *manager) override {
        return new UnsignedEngine(manager->instance());
    }
};

} // namespace unsigned_ime

#endif // UNSIGNED_FCITX5_H
