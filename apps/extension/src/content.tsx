// Shows candidates, autocorrect, and next-word predictions for the word before the caret in text
// inputs, textareas, and contenteditable elements. The engine runs in the background script, so
// pages never load WASM.

import { previousWordBefore, wordBeforeCaretInText } from "@unsigned/pack-client";
import { DEFAULT_SETTINGS, type Candidate, type ExtensionSettings, type InputStyle } from "./packs";

type TextInputField = HTMLInputElement | HTMLTextAreaElement;
type Field = TextInputField | HTMLElement;

interface WordSpan {
  start: number;
  end: number;
  text: string;
  node?: Text;
}

interface RenderedItem {
  label: string;
  onSelect: () => void;
}

let settings: ExtensionSettings = { ...DEFAULT_SETTINGS };
let field: Field | null = null;
let word: WordSpan | null = null;
let mode: "word" | "next" = "word";
let style: InputStyle = "phonetic";
let candidates: Candidate[] = [];
let pendingCorrection: string | undefined;
let renderedItems: RenderedItem[] = [];
let selectedIndex = 0;
let request = 0;
let debounce: ReturnType<typeof setTimeout> | undefined;

const box = document.createElement("div");
box.setAttribute("role", "listbox");
box.style.cssText = `
  position: fixed; display: none; z-index: 2147483647; gap: 4px; padding: 4px; flex-wrap: wrap;
  background: #fff; border: 1px solid #111; border-radius: 6px; box-shadow: 0 2px 8px rgba(0,0,0,.18);
  font: 14px system-ui, sans-serif; color: #111;
`;

function isTextInput(el: EventTarget | null): el is TextInputField {
  if (el instanceof HTMLTextAreaElement) return !el.readOnly && !el.disabled;
  return el instanceof HTMLInputElement && ["text", "search", ""].includes(el.type) && !el.readOnly && !el.disabled;
}

function isContentEditable(el: EventTarget | null): el is HTMLElement {
  return el instanceof HTMLElement && el.isContentEditable;
}

function isEditableField(el: EventTarget | null): el is Field {
  return isTextInput(el) || isContentEditable(el);
}

function isTargetInField(target: EventTarget | null, activeField: Field): boolean {
  if (target === activeField) return true;
  return isContentEditable(activeField) && target instanceof Node && activeField.contains(target);
}

function hide() {
  box.style.display = "none";
  candidates = [];
  renderedItems = [];
  selectedIndex = 0;
  pendingCorrection = undefined;
  word = null;
}

function getContentEditableCaret(el: HTMLElement): { node: Text; offset: number; textBefore: string } | null {
  const sel = window.getSelection();
  if (!sel || !sel.isCollapsed || sel.rangeCount === 0) return null;
  const range = sel.getRangeAt(0);
  if (!el.contains(range.startContainer)) return null;
  if (range.startContainer.nodeType === Node.TEXT_NODE) {
    const node = range.startContainer as Text;
    return { node, offset: range.startOffset, textBefore: node.data.slice(0, range.startOffset) };
  }
  if (range.startContainer instanceof Element && range.startOffset > 0) {
    const prev = range.startContainer.childNodes[range.startOffset - 1];
    if (prev && prev.nodeType === Node.TEXT_NODE) {
      const node = prev as Text;
      return { node, offset: node.data.length, textBefore: node.data };
    }
  }
  return null;
}

function wordBeforeCaret(el: Field): WordSpan | null {
  if (isTextInput(el)) {
    const end = el.selectionStart ?? el.value.length;
    if (end !== el.selectionEnd) return null;
    return wordBeforeCaretInText(el.value, end);
  }
  const ctx = getContentEditableCaret(el);
  if (!ctx) return null;
  const found = wordBeforeCaretInText(ctx.node.data, ctx.offset);
  if (!found) return null;
  return { ...found, node: ctx.node };
}

function textBeforeCaret(el: Field): string {
  if (isTextInput(el)) {
    const end = el.selectionStart ?? el.value.length;
    return el.value.slice(0, end);
  }
  return getContentEditableCaret(el)?.textBefore ?? "";
}

function getAnchorRect(el: Field): DOMRect {
  if (isContentEditable(el)) {
    const sel = window.getSelection();
    if (sel && sel.rangeCount > 0) {
      const rect = sel.getRangeAt(0).getBoundingClientRect();
      if (rect.width > 0 || rect.height > 0 || rect.left > 0 || rect.top > 0) return rect;
    }
  }
  return el.getBoundingClientRect();
}

function buildItems(): RenderedItem[] {
  const items: RenderedItem[] = [];
  if (mode === "word" && pendingCorrection && pendingCorrection !== word?.text) {
    items.push({
      label: `${pendingCorrection} ↵`,
      onSelect: () => replaceCurrent(pendingCorrection!, " "),
    });
  }
  candidates.forEach((c) => {
    if (mode === "word" && c.text === pendingCorrection) return;
    items.push({
      label: c.text,
      onSelect: () => (mode === "next" ? insertNextWord(c.text) : replaceCurrent(c.text, " ")),
    });
  });
  return items;
}

function render(el: Field, resetSelection = true) {
  renderedItems = buildItems();
  if (!renderedItems.length) return hide();
  if (resetSelection || selectedIndex >= renderedItems.length) {
    selectedIndex = 0;
  }

  box.replaceChildren(
    ...renderedItems.map((entry, idx) => {
      const item = document.createElement("span");
      item.textContent = idx < 9 ? `${idx + 1}. ${entry.label}` : entry.label;
      item.setAttribute("role", "option");
      item.setAttribute("aria-selected", String(idx === selectedIndex));
      const highlighted = idx === selectedIndex;
      item.style.cssText = `padding: 2px 8px; border-radius: 4px; cursor: pointer; ${
        highlighted ? "background: #111; color: #fff; font-weight: 600;" : "background: #f5f5f5; color: #111;"
      }`;
      item.addEventListener("mousedown", (e) => {
        e.preventDefault();
        entry.onSelect();
      });
      return item;
    })
  );
  if (!box.isConnected) document.body.appendChild(box);
  const rect = getAnchorRect(el);
  box.style.left = `${Math.max(4, Math.min(rect.left, window.innerWidth - 360))}px`;
  box.style.top = `${rect.top > 44 ? rect.top - 40 : rect.bottom + 4}px`;
  box.style.display = "flex";
}

function setValue(el: TextInputField, value: string, caret: number) {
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
    render(el, true);
  });
}

function replaceCurrent(text: string, suffix: string) {
  const el = field;
  const w = word;
  if (!el || !w) return;
  if (isTextInput(el)) {
    const before = el.value.slice(0, w.start);
    const value = before + text + suffix + el.value.slice(w.end);
    hide();
    setValue(el, value, w.start + text.length + suffix.length);
    reportLearned(before, text);
    if (suffix === " ") fetchNextWords(el, text);
    return;
  }
  if (!w.node) return;
  const before = w.node.data.slice(0, w.start);
  const inserted = text + suffix;
  hide();
  w.node.replaceData(w.start, w.end - w.start, inserted);
  const sel = window.getSelection();
  if (sel) {
    const nextRange = document.createRange();
    nextRange.setStart(w.node, w.start + inserted.length);
    nextRange.collapse(true);
    sel.removeAllRanges();
    sel.addRange(nextRange);
  }
  el.dispatchEvent(new Event("input", { bubbles: true }));
  reportLearned(before, text);
  if (suffix === " ") fetchNextWords(el, text);
}

function insertNextWord(nextWord: string) {
  const el = field;
  if (!el) return;
  if (isTextInput(el)) {
    const caret = el.selectionStart ?? el.value.length;
    const before = el.value.slice(0, caret);
    const needsSpace = before.length > 0 && !/\s$/.test(before);
    const insert = (needsSpace ? " " : "") + nextWord + " ";
    const value = before + insert + el.value.slice(caret);
    hide();
    setValue(el, value, caret + insert.length);
    reportLearned(before, nextWord);
    fetchNextWords(el, nextWord);
    return;
  }
  const sel = window.getSelection();
  if (!sel || sel.rangeCount === 0) return;
  const ctx = getContentEditableCaret(el);
  const before = ctx?.textBefore ?? "";
  const needsSpace = before.length > 0 && !/\s$/.test(before);
  const insert = (needsSpace ? " " : "") + nextWord + " ";
  hide();
  if (ctx) {
    ctx.node.insertData(ctx.offset, insert);
    const nextRange = document.createRange();
    nextRange.setStart(ctx.node, ctx.offset + insert.length);
    nextRange.collapse(true);
    sel.removeAllRanges();
    sel.addRange(nextRange);
  } else {
    const range = sel.getRangeAt(0);
    range.deleteContents();
    const textNode = document.createTextNode(insert);
    range.insertNode(textNode);
    const nextRange = document.createRange();
    nextRange.setStartAfter(textNode);
    nextRange.collapse(true);
    sel.removeAllRanges();
    sel.addRange(nextRange);
  }
  el.dispatchEvent(new Event("input", { bubbles: true }));
  reportLearned(before, nextWord);
  fetchNextWords(el, nextWord);
}

function refresh(el: Field) {
  const w = wordBeforeCaret(el);
  if (!w) {
    const before = textBeforeCaret(el);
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
      if (candidates.length || pendingCorrection) render(el, true);
      else hide();
    }
  );
}

document.addEventListener("input", (event) => {
  if (!settings.isEnabled || !isEditableField(event.target) || !(event as InputEvent).inputType) return;
  const el = event.target;
  clearTimeout(debounce);
  debounce = setTimeout(() => refresh(el), 40);
});

document.addEventListener(
  "keydown",
  (event) => {
    const activeField = field;
    if (!settings.isEnabled || !activeField || !isTargetInField(event.target, activeField)) return;
    if (event.key === "Escape") {
      if (renderedItems.length) {
        event.preventDefault();
        hide();
      }
      return;
    }
    if (renderedItems.length && !event.ctrlKey && !event.altKey && !event.metaKey) {
      if (event.key === "ArrowRight" || event.key === "ArrowDown" || (event.key === "Tab" && !event.shiftKey)) {
        event.preventDefault();
        selectedIndex = (selectedIndex + 1) % renderedItems.length;
        render(activeField, false);
        return;
      }
      if (event.key === "ArrowLeft" || event.key === "ArrowUp" || (event.key === "Tab" && event.shiftKey)) {
        event.preventDefault();
        selectedIndex = (selectedIndex - 1 + renderedItems.length) % renderedItems.length;
        render(activeField, false);
        return;
      }
      if (event.key === "Enter" && !event.shiftKey) {
        event.preventDefault();
        renderedItems[selectedIndex]?.onSelect();
        return;
      }
      if (/^[1-9]$/.test(event.key)) {
        const idx = Number(event.key) - 1;
        if (idx < renderedItems.length) {
          event.preventDefault();
          renderedItems[idx].onSelect();
          return;
        }
      }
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
          const chosen = renderedItems[selectedIndex];
          if (chosen) chosen.onSelect();
          else replaceCurrent(candidates[0].text, " ");
          return;
        }
        // Latin mode without correction: keep typed word as-is and learn it
        const before = isTextInput(activeField)
          ? activeField.value.slice(0, word.start)
          : word.node?.data.slice(0, word.start) ?? "";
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
  if (field && !isTargetInField(event.target, field)) hide();
});

chrome.runtime.onMessage.addListener(
  (message: { action: string; settings?: ExtensionSettings; isEnabled?: boolean; inputMethod?: string }) => {
    if (message.action === "settingsChanged" && message.settings) {
      settings = message.settings;
      if (!settings.isEnabled) hide();
    } else if (message.action === "stateChanged" && typeof message.isEnabled === "boolean") {
      settings = { ...settings, isEnabled: message.isEnabled };
      if (!settings.isEnabled) hide();
    } else if (message.action === "inputMethodChanged" && message.inputMethod) {
      hide();
    }
  }
);

chrome.runtime.sendMessage({ action: "getSettings" }, (response?: Partial<ExtensionSettings>) => {
  if (response) settings = { ...DEFAULT_SETTINGS, ...response };
});
