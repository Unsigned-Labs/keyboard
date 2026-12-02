// Shows candidates, autocorrect, and next-word predictions for the word before the caret in text
// inputs and textareas. The engine runs in the background script, so pages never load WASM.

import { DEFAULT_SETTINGS, type Candidate, type ExtensionSettings, type InputStyle } from "./packs";

type Field = HTMLInputElement | HTMLTextAreaElement;

let settings: ExtensionSettings = { ...DEFAULT_SETTINGS };
let field: Field | null = null;
let word: { start: number; end: number; text: string } | null = null;
let mode: "word" | "next" = "word";
let style: InputStyle = "phonetic";
let candidates: Candidate[] = [];
let pendingCorrection: string | undefined;
let request = 0;
let debounce: ReturnType<typeof setTimeout> | undefined;

const box = document.createElement("div");
box.setAttribute("role", "listbox");
box.style.cssText = `
  position: fixed; display: none; z-index: 2147483647; gap: 4px; padding: 4px;
  background: #fff; border: 1px solid #111; border-radius: 6px; box-shadow: 0 2px 8px rgba(0,0,0,.18);
  font: 14px system-ui, sans-serif; color: #111;
`;

function isTextField(el: EventTarget | null): el is Field {
  if (el instanceof HTMLTextAreaElement) return true;
  return el instanceof HTMLInputElement && ["text", "search", ""].includes(el.type);
}

function hide() {
  box.style.display = "none";
  candidates = [];
  pendingCorrection = undefined;
  word = null;
}

function wordBeforeCaret(el: Field) {
  const end = el.selectionStart ?? el.value.length;
  if (end !== el.selectionEnd) return null;
  const before = el.value.slice(0, end);
  const match = /\S+$/.exec(before);
  if (!match) return null;
  return { start: end - match[0].length, end, text: match[0] };
}

const EDGE_PUNCTUATION = /^[.,!?;:'"()[\]{}<>«»“”‘’।॥\-—–]+|[.,!?;:'"()[\]{}<>«»“”‘’।॥\-—–]+$/g;

function previousWordBefore(text: string): string {
  const parts = text.trim().split(/\s+/).filter(Boolean);
  return parts.length ? parts[parts.length - 1].replace(EDGE_PUNCTUATION, "") : "";
}

function render(el: Field) {
  const items: { label: string; onClick: () => void; primary?: boolean }[] = [];
  if (mode === "word" && pendingCorrection && pendingCorrection !== word?.text) {
    items.push({
      label: `${pendingCorrection} ↵`,
      primary: true,
      onClick: () => replaceCurrent(pendingCorrection!, " "),
    });
  }
  candidates.forEach((c, i) => {
    if (mode === "word" && c.text === pendingCorrection) return;
    items.push({
      label: c.text,
      primary: mode === "word" && style === "phonetic" && !pendingCorrection && i === 0,
      onClick: () => (mode === "next" ? insertNextWord(c.text) : replaceCurrent(c.text, " ")),
    });
  });
  if (!items.length) return hide();

  box.replaceChildren(
    ...items.map((entry) => {
      const item = document.createElement("span");
      item.textContent = entry.label;
      item.setAttribute("role", "option");
      item.style.cssText = `padding: 2px 8px; border-radius: 4px; cursor: pointer; ${
        entry.primary ? "background: #111; color: #fff; font-weight: 600;" : "background: #f5f5f5; color: #111;"
      }`;
      item.addEventListener("mousedown", (e) => {
        e.preventDefault();
        entry.onClick();
      });
      return item;
    })
  );
  if (!box.isConnected) document.body.appendChild(box);
  const rect = el.getBoundingClientRect();
  box.style.left = `${Math.max(4, rect.left)}px`;
  box.style.top = `${rect.top > 44 ? rect.top - 40 : rect.bottom + 4}px`;
  box.style.display = "flex";
}

function setValue(el: Field, value: string, caret: number) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, "value")?.set?.call(el, value);
  el.setSelectionRange(caret, caret);
  el.dispatchEvent(new Event("input", { bubbles: true }));
}

function reportLearned(beforeText: string, committedWord: string) {
  if (settings.incognito) return;
  const prev = previousWordBefore(beforeText);
  if (prev && committedWord) {
    chrome.runtime.sendMessage({ action: "learn", previous: prev, word: committedWord });
  }
}

function fetchNextWords(el: Field, previous: string) {
  if (!settings.nextWord || !previous) return;
  const id = ++request;
  chrome.runtime.sendMessage({ action: "nextWords", previous }, (response?: { predictions?: string[] }) => {
    if (id !== request || chrome.runtime.lastError) return;
    const preds = response?.predictions ?? [];
    if (!preds.length) return hide();
    field = el;
    word = null;
    mode = "next";
    pendingCorrection = undefined;
    candidates = preds.map((text) => ({ text, kind: "word" }));
    render(el);
  });
}

function replaceCurrent(text: string, suffix: string) {
  const el = field;
  const w = word;
  if (!el || !w) return;
  const before = el.value.slice(0, w.start);
  const value = before + text + suffix + el.value.slice(w.end);
  hide();
  setValue(el, value, w.start + text.length + suffix.length);
  reportLearned(before, text);
  if (suffix === " ") fetchNextWords(el, text);
}

function insertNextWord(nextWord: string) {
  const el = field;
  if (!el) return;
  const caret = el.selectionStart ?? el.value.length;
  const before = el.value.slice(0, caret);
  const needsSpace = before.length > 0 && !/\s$/.test(before);
  const insert = (needsSpace ? " " : "") + nextWord + " ";
  const value = before + insert + el.value.slice(caret);
  hide();
  setValue(el, value, caret + insert.length);
  reportLearned(before, nextWord);
  fetchNextWords(el, nextWord);
}

function refresh(el: Field) {
  const w = wordBeforeCaret(el);
  if (!w) {
    const end = el.selectionStart ?? el.value.length;
    const before = el.value.slice(0, end);
    if (settings.nextWord && /\s$/.test(before)) {
      const prev = previousWordBefore(before);
      if (prev) return fetchNextWords(el, prev);
    }
    return hide();
  }
  const id = ++request;
  chrome.runtime.sendMessage(
    { action: "candidates", text: w.text },
    (response?: { candidates?: Candidate[]; style?: InputStyle; correction?: string }) => {
      if (id !== request || chrome.runtime.lastError) return;
      field = el;
      word = w;
      mode = "word";
      style = response?.style ?? "phonetic";
      candidates = response?.candidates ?? [];
      pendingCorrection = response?.correction;
      if (candidates.length || pendingCorrection) render(el);
      else hide();
    }
  );
}

document.addEventListener("input", (event) => {
  if (!settings.isEnabled || !isTextField(event.target) || !(event as InputEvent).inputType) return;
  const el = event.target;
  clearTimeout(debounce);
  debounce = setTimeout(() => refresh(el), 40);
});

document.addEventListener(
  "keydown",
  (event) => {
    const activeField = field;
    if (!settings.isEnabled || !activeField || event.target !== activeField) return;
    if (event.key === "Escape") {
      hide();
      return;
    }
    if (event.key === " " && !event.ctrlKey && !event.altKey && !event.metaKey && mode === "word") {
      const current = wordBeforeCaret(activeField);
      if (current && word && current.text === word.text && current.end === word.end) {
        if (pendingCorrection && pendingCorrection !== word.text) {
          event.preventDefault();
          replaceCurrent(pendingCorrection, " ");
          return;
        }
        if (style === "phonetic" && candidates.length) {
          event.preventDefault();
          replaceCurrent(candidates[0].text, " ");
          return;
        }
        // Latin mode without correction: keep typed word as-is and learn it
        const before = activeField.value.slice(0, word.start);
        reportLearned(before, word.text);
        hide();
      } else {
        hide();
      }
    }
  },
  true
);

document.addEventListener("focusout", () => hide());
document.addEventListener("click", (event) => {
  if (event.target !== field) hide();
});

chrome.runtime.onMessage.addListener((message: { action: string; settings?: ExtensionSettings; isEnabled?: boolean }) => {
  if (message.action === "settingsChanged" && message.settings) {
    settings = message.settings;
    if (!settings.isEnabled) hide();
  } else if (message.action === "stateChanged" && typeof message.isEnabled === "boolean") {
    settings = { ...settings, isEnabled: message.isEnabled };
    if (!settings.isEnabled) hide();
  }
});

chrome.runtime.sendMessage({ action: "getSettings" }, (response?: Partial<ExtensionSettings>) => {
  if (response) settings = { ...DEFAULT_SETTINGS, ...response };
});
