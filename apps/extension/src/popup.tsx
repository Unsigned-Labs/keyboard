import React, { useState, useEffect } from "react";
import { Github, Twitter, Moon, Sun, ArrowUpRight } from "lucide-react";
import { Switch } from "@/components/ui/switch";
import { Button } from "@/components/ui/button";
import "@/styles/globals.css";
import keyboardIcon from "@/assets/keyboard-icon.svg";
import { createRoot } from "react-dom/client";
import { ThemeProvider, useTheme } from "@/components/app/ThemeProvider";
import LanguageSelector from "@/components/LanguageSelector";
import {
  DEFAULT_SETTINGS,
  nativeLanguageName,
  packIndex,
  typingInputMethods,
  type ExtensionSettings,
} from "./packs";

type Language = { id: string; name: string; nativeName: string };

const PopupContent: React.FC = () => {
  const [settings, setSettings] = useState<ExtensionSettings>(DEFAULT_SETTINGS);
  const [clearedNote, setClearedNote] = useState("");
  const { theme, toggleTheme } = useTheme();

  const [languages, setLanguages] = useState<Language[]>([]);
  const [selectedId, setSelectedId] = useState("");
  const selectedLanguage = languages.find((l) => l.id === selectedId) ??
    languages[0] ?? { id: "", name: "Loading languages…", nativeName: "" };

  useEffect(() => {
    chrome.storage.sync.get(["isEnabled", "autocorrect", "nextWord", "incognito", "inputMethod"], (data) => {
      setSettings({
        isEnabled: data.isEnabled ?? DEFAULT_SETTINGS.isEnabled,
        autocorrect: data.autocorrect ?? DEFAULT_SETTINGS.autocorrect,
        nextWord: data.nextWord ?? DEFAULT_SETTINGS.nextWord,
        incognito: data.incognito ?? DEFAULT_SETTINGS.incognito,
      });
      if (data.inputMethod) setSelectedId(data.inputMethod);
    });
    Promise.all([typingInputMethods(), packIndex()])
      .then(([ims, index]) => {
        setLanguages(ims.map((im) => ({ id: im.id, name: im.name, nativeName: nativeLanguageName(im) })));
        setSelectedId((id) =>
          ims.some((im) => im.id === id)
            ? id
            : ims.find((im) => im.id === index.default_input_method)?.id ?? ims[0]?.id ?? ""
        );
      })
      .catch(() => setLanguages([]));
  }, []);

  const broadcastToAllTabs = (message: Record<string, unknown>) => {
    chrome.tabs.query({}, (tabs) => {
      for (const tab of tabs) {
        if (tab.id !== undefined) {
          chrome.tabs.sendMessage(tab.id, message, () => {
            void chrome.runtime.lastError;
          });
        }
      }
    });
  };

  const handleLanguageChange = (language: Language) => {
    setSelectedId(language.id);
    chrome.storage.sync.set({ inputMethod: language.id });
    broadcastToAllTabs({ action: "inputMethodChanged", inputMethod: language.id });
  };

  const updateSetting = (key: keyof ExtensionSettings, checked: boolean) => {
    const next = { ...settings, [key]: checked };
    setSettings(next);
    chrome.storage.sync.set({ [key]: checked });
    broadcastToAllTabs({ action: "settingsChanged", settings: next });
  };

  const clearLearned = () => {
    chrome.runtime.sendMessage({ action: "clearLearned" }, () => {
      setClearedNote("Learned words cleared.");
      setTimeout(() => setClearedNote(""), 2500);
    });
  };

  return (
    <div className="w-full min-h-[440px] bg-white dark:bg-neutral-950 text-neutral-950 dark:text-white">
      <div className="p-5 w-full flex flex-col gap-4">
        <header className="flex justify-between items-center border-b border-neutral-200 dark:border-neutral-800 pb-3">
          <div className="flex items-center gap-2">
            <img src={keyboardIcon} alt="" width={22} height={22} />
            <span className="whitespace-nowrap text-sm font-semibold">Keyboard by Unsigned</span>
          </div>
          <div className="flex items-center space-x-2">
            <Button
              variant="outline"
              size="icon"
              onClick={toggleTheme}
              className="h-8 w-8 border-neutral-300 dark:border-neutral-700"
            >
              {theme === "dark" ? <Sun className="h-4 w-4" /> : <Moon className="h-4 w-4" />}
            </Button>
            <a
              href="https://github.com/Unsigned-Labs/keyboard"
              target="_blank"
              rel="noopener noreferrer"
              className="text-neutral-600 dark:text-neutral-300 hover:text-black dark:hover:text-white"
            >
              <Github className="w-5 h-5" />
            </a>
            <a
              href="https://twitter.com/UnsignedLabs"
              target="_blank"
              rel="noopener noreferrer"
              className="text-neutral-600 dark:text-neutral-300 hover:text-black dark:hover:text-white"
            >
              <Twitter className="w-5 h-5" />
            </a>
          </div>
        </header>

        <main className="flex-1 flex flex-col gap-4">
          <div className="flex items-center justify-between">
            <span className="text-sm font-medium">Keyboard active</span>
            <Switch
              id="keyboard-toggle"
              checked={settings.isEnabled}
              onCheckedChange={(v) => updateSetting("isEnabled", v)}
            />
          </div>

          <div className="w-full">
            <LanguageSelector
              languages={languages}
              selectedLanguage={selectedLanguage}
              onLanguageChange={handleLanguageChange}
            />
            <button
              type="button"
              onClick={() => chrome.runtime.openOptionsPage()}
              className="mt-2 text-xs underline underline-offset-4 text-neutral-600 dark:text-neutral-400 hover:text-black dark:hover:text-white"
            >
              Add or remove languages
            </button>
          </div>

          <div className="space-y-2.5 border-t border-neutral-200 dark:border-neutral-800 pt-3 text-sm">
            <div className="flex items-center justify-between">
              <span>Autocorrect on Space</span>
              <Switch
                id="autocorrect-toggle"
                checked={settings.autocorrect}
                onCheckedChange={(v) => updateSetting("autocorrect", v)}
              />
            </div>
            <div className="flex items-center justify-between">
              <span>Next-word suggestions</span>
              <Switch
                id="nextword-toggle"
                checked={settings.nextWord}
                onCheckedChange={(v) => updateSetting("nextWord", v)}
              />
            </div>
            <div className="flex items-center justify-between">
              <span>Private mode (don’t learn)</span>
              <Switch
                id="incognito-toggle"
                checked={settings.incognito}
                onCheckedChange={(v) => updateSetting("incognito", v)}
              />
            </div>
            <div className="flex items-center justify-between pt-1">
              <button
                type="button"
                onClick={clearLearned}
                className="text-xs underline underline-offset-4 text-neutral-600 dark:text-neutral-400 hover:text-black dark:hover:text-white"
              >
                Clear learned words
              </button>
              {clearedNote && <span className="text-xs text-neutral-500">{clearedNote}</span>}
            </div>
          </div>

          <div className="flex items-center justify-center pt-1">
            <a
              href="https://keyboard.unsigned.in/try"
              target="_blank"
              rel="noopener noreferrer"
              className="text-xs underline underline-offset-4 flex items-center gap-1"
            >
              Open web editor &amp; Pack Studio
              <ArrowUpRight className="w-3.5 h-3.5" />
            </a>
          </div>
        </main>

        <footer className="text-xs text-neutral-500 border-t border-neutral-200 dark:border-neutral-800 pt-2.5 text-center">
          Offline by default ·{" "}
          <a
            href="https://unsigned.in"
            target="_blank"
            rel="noopener noreferrer"
            className="underline underline-offset-4"
          >
            Unsigned Labs
          </a>
        </footer>
      </div>
    </div>
  );
};

const Popup: React.FC = () => {
  return (
    <ThemeProvider>
      <PopupContent />
    </ThemeProvider>
  );
};

createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <Popup />
  </React.StrictMode>
);
