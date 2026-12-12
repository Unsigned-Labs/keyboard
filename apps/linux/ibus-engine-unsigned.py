#!/usr/bin/env python3
"""IBus Engine for Keyboard by Unsigned Input Method"""

import json
import os
import subprocess
import sys
from gi import require_version
require_version('IBus', '1.0')
from gi.repository import IBus, GLib

# IBus engines are named "unsigned:<input method pack id>"; the Rust engine lists them from the
# installed packs (see `ibus-engine-unsigned --ibus-xml`).
ENGINE_PREFIX = "unsigned:"
ENGINE_VERSION = "1.4.0"

SELECT_KEYS = {getattr(IBus, f"KEY_{n}"): n - 1 for n in range(1, 10)}
WORD_EXTRA_CHARS = {"'", "`"}


def find_engine_binary():
    """Find the Rust engine binary."""
    env_bin = os.environ.get("UNSIGNED_KEYBOARD_BIN")
    if env_bin and os.path.exists(env_bin):
        return env_bin
    here = os.path.dirname(os.path.abspath(__file__))
    paths = [
        os.path.expanduser("~/.local/bin/ibus-engine-unsigned"),
        "/usr/local/bin/ibus-engine-unsigned",
        "/usr/bin/ibus-engine-unsigned",
        os.path.join(here, "target/release/ibus-engine-unsigned"),
        os.path.join(here, "../target/release/ibus-engine-unsigned"),
    ]
    for path in paths:
        if os.path.exists(path):
            return path
    return "ibus-engine-unsigned"


class Backend:
    """One long-running Rust engine process, restarted if it dies."""

    def __init__(self):
        self.proc = None
        self.active_im = None

    def _start(self):
        self.proc = subprocess.Popen(
            [find_engine_binary()],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        self.active_im = None
        self.proc.stdout.readline()  # READY

    def set_input_method(self, im):
        if im and self.active_im != im:
            self.ask(f"SET_INPUT_METHOD {im}")
            self.active_im = im

    def ask(self, line):
        for _ in range(2):
            try:
                if self.proc is None or self.proc.poll() is not None:
                    self._start()
                self.proc.stdin.write(line + "\n")
                self.proc.stdin.flush()
                return self.proc.stdout.readline().rstrip("\n")
            except (OSError, ValueError) as e:
                print(f"engine error: {e}", file=sys.stderr)
                self.proc = None
                self.active_im = None
        return ""


BACKEND = Backend()


def input_methods():
    """Installed typing methods, from the engine."""
    reply = BACKEND.ask("LIST")
    try:
        return json.loads(reply.split(" ", 1)[1])
    except (IndexError, ValueError):
        return []


def read_settings():
    reply = BACKEND.ask("SETTINGS")
    try:
        return json.loads(reply.split(" ", 1)[1])
    except (IndexError, ValueError):
        return {"autocorrect": True, "next_word": True, "incognito": False}


class UnsignedEngine(IBus.Engine):
    """Phonetic and Romanized Latin input method with autocorrect, next-word predictions, and learning."""

    def __init__(self):
        super().__init__()
        self.buffer = ""
        self.candidates = []
        self.mode = "compose"  # "compose" | "predict"
        self.last_word = ""
        self.style_cache = {}
        self.table = IBus.LookupTable.new(9, 0, True, True)
        self.table.set_orientation(IBus.Orientation.HORIZONTAL)
        self.prop_list = self._build_properties()

    def _build_properties(self):
        settings = read_settings()
        props = IBus.PropList()
        specs = [
            ("unsigned.autocorrect", "Autocorrect on Space", settings.get("autocorrect", True)),
            ("unsigned.next_word", "Next-word predictions", settings.get("next_word", True)),
            ("unsigned.incognito", "Private mode (don't learn)", settings.get("incognito", False)),
        ]
        for key, label, checked in specs:
            prop = IBus.Property.new(
                key,
                IBus.PropType.TOGGLE,
                IBus.Text.new_from_string(label),
                "",
                IBus.Text.new_from_string(label),
                True,
                True,
                IBus.PropState.CHECKED if checked else IBus.PropState.UNCHECKED,
                None,
            )
            props.append(prop)
        return props

    def _input_method(self):
        try:
            name = self.get_name()
        except Exception:
            name = ""
        return name[len(ENGINE_PREFIX):] if name.startswith(ENGINE_PREFIX) else ""

    def _style(self):
        im = self._input_method()
        if im not in self.style_cache:
            for item in input_methods():
                self.style_cache[item["id"]] = item.get("style", "phonetic")
        return self.style_cache.get(im, "phonetic")

    def _refresh(self):
        self.mode = "compose"
        if not self.buffer:
            self.candidates = []
            self.hide_preedit_text()
            self.hide_lookup_table()
            return
        BACKEND.set_input_method(self._input_method())
        reply = BACKEND.ask(f"CANDIDATES {self.buffer}")
        try:
            items = [c["text"] for c in json.loads(reply.split(" ", 1)[1])]
        except (IndexError, ValueError, KeyError):
            items = []

        if self._style() == "latin":
            # In Latin style, keep what the user typed first, followed by completions.
            self.candidates = [self.buffer] + [w for w in items if w != self.buffer]
        else:
            self.candidates = items if items else [self.buffer]

        self.table.clear()
        for text in self.candidates:
            self.table.append_candidate(IBus.Text.new_from_string(text))
        self.table.set_cursor_pos(0)
        self.update_lookup_table(self.table, len(self.candidates) > 1)
        self._show_preedit()

    def _show_next_words(self, previous):
        if not previous:
            return
        BACKEND.set_input_method(self._input_method())
        reply = BACKEND.ask(f"NEXT_WORDS {previous}")
        try:
            preds = json.loads(reply.split(" ", 1)[1])
        except (IndexError, ValueError):
            preds = []
        if not preds:
            self.hide_lookup_table()
            return
        self.mode = "predict"
        self.candidates = preds
        self.table.clear()
        for text in self.candidates:
            self.table.append_candidate(IBus.Text.new_from_string(text))
        self.table.set_cursor_pos(0)
        self.update_lookup_table(self.table, True)

    def _show_preedit(self):
        text = self.candidates[self.table.get_cursor_pos()] if self.candidates else self.buffer
        preedit = IBus.Text.new_from_string(text)
        attrs = IBus.AttrList()
        attrs.append(IBus.attr_underline_new(IBus.AttrUnderline.SINGLE, 0, len(text)))
        preedit.set_attributes(attrs)
        self.update_preedit_text(preedit, len(text), True)

    def _commit(self, index=None, allow_autocorrect=False, append_space=False):
        if self.mode == "predict":
            if index is not None and 0 <= index < len(self.candidates):
                chosen = self.candidates[index]
                self.commit_text(IBus.Text.new_from_string(chosen + " "))
                self._clear()
                self._learn_and_predict(chosen)
                return
            self._clear()
            return

        if not self.buffer:
            return
        if index is None:
            index = self.table.get_cursor_pos()
        text = self.candidates[index] if 0 <= index < len(self.candidates) else self.buffer
        if allow_autocorrect and index == 0:
            BACKEND.set_input_method(self._input_method())
            reply = BACKEND.ask(f"CORRECT {self.buffer}")
            parts = reply.split(" ", 1)
            if len(parts) == 2 and parts[0] == "CORRECTION" and parts[1]:
                text = parts[1]
        self.commit_text(IBus.Text.new_from_string(text + (" " if append_space else "")))
        self._clear()
        if append_space:
            self._learn_and_predict(text)
        else:
            self.last_word = text

    def _learn_and_predict(self, committed):
        word = committed.strip()
        if self.last_word and word:
            BACKEND.set_input_method(self._input_method())
            BACKEND.ask(f"LEARN {self.last_word}\t{word}")
        self.last_word = word
        self._show_next_words(word)

    def _clear(self):
        self.buffer = ""
        self.candidates = []
        self.mode = "compose"
        self.hide_preedit_text()
        self.hide_lookup_table()

    def do_process_key_event(self, keyval, keycode, state):
        if state & IBus.ModifierType.RELEASE_MASK:
            return False
        if state & (IBus.ModifierType.CONTROL_MASK | IBus.ModifierType.MOD1_MASK):
            return False

        # Handle selection in next-word prediction popup
        if self.mode == "predict" and self.candidates:
            if keyval in SELECT_KEYS and SELECT_KEYS[keyval] < len(self.candidates):
                self._commit(SELECT_KEYS[keyval])
                return True
            if keyval in (IBus.KEY_Return, IBus.KEY_KP_Enter, IBus.KEY_space):
                self._commit(self.table.get_cursor_pos())
                return True
            if keyval in (IBus.KEY_Right, IBus.KEY_Down, IBus.KEY_Tab):
                self.table.cursor_down()
                self.update_lookup_table(self.table, True)
                return True
            if keyval in (IBus.KEY_Left, IBus.KEY_Up, IBus.KEY_ISO_Left_Tab):
                self.table.cursor_up()
                self.update_lookup_table(self.table, True)
                return True
            if keyval == IBus.KEY_Escape:
                self._clear()
                return True
            # Any other key dismisses the prediction popup and proceeds normally
            self._clear()

        if self.buffer:
            if keyval in SELECT_KEYS and SELECT_KEYS[keyval] < len(self.candidates):
                self._commit(SELECT_KEYS[keyval], append_space=True)
                return True
            if keyval in (IBus.KEY_Right, IBus.KEY_Down, IBus.KEY_Tab):
                self.table.cursor_down()
                self.update_lookup_table(self.table, True)
                self._show_preedit()
                return True
            if keyval in (IBus.KEY_Left, IBus.KEY_Up, IBus.KEY_ISO_Left_Tab):
                self.table.cursor_up()
                self.update_lookup_table(self.table, True)
                self._show_preedit()
                return True

        if keyval == IBus.KEY_BackSpace:
            if self.buffer:
                self.buffer = self.buffer[:-1]
                self._refresh()
                return True
            return False

        if keyval == IBus.KEY_space:
            if self.buffer:
                self._commit(allow_autocorrect=True, append_space=True)
                return True
            return False

        if keyval in (IBus.KEY_Return, IBus.KEY_KP_Enter):
            if self.buffer:
                self._commit()
                self.last_word = ""
                return True
            self.last_word = ""
            return False

        if keyval == IBus.KEY_Escape:
            if self.buffer:
                self._clear()
                return True
            return False

        if 0x21 <= keyval <= 0x7E:
            ch = chr(keyval)
            if ch.isalpha() or ch in WORD_EXTRA_CHARS:
                self.buffer += ch
                self._refresh()
                return True
            if self.buffer:
                self._commit(allow_autocorrect=True)
            if ch in ".!?;:":
                self.last_word = ""
            return False

        if self.buffer:
            self._commit()
        return False

    def do_candidate_clicked(self, index, button, state):
        self._commit(self.table.get_cursor_pos() // 9 * 9 + index, append_space=True)

    def do_property_activate(self, prop_name, prop_state):
        key_map = {
            "unsigned.autocorrect": "autocorrect",
            "unsigned.next_word": "next_word",
            "unsigned.incognito": "incognito",
        }
        setting_key = key_map.get(prop_name)
        if not setting_key:
            return
        on = prop_state == IBus.PropState.CHECKED
        BACKEND.ask(f"SET_SETTING {setting_key} {'on' if on else 'off'}")
        self.prop_list = self._build_properties()
        self.register_properties(self.prop_list)

    def do_focus_in(self):
        self._clear()
        self.prop_list = self._build_properties()
        self.register_properties(self.prop_list)

    def do_focus_out(self):
        self._commit()
        self.last_word = ""

    def do_reset(self):
        self._clear()
        self.last_word = ""

    def do_enable(self):
        self.prop_list = self._build_properties()
        self.register_properties(self.prop_list)

    def do_disable(self):
        self._commit()
        self.last_word = ""


class IMApp:
    """Main IBus application"""

    def __init__(self, exec_by_ibus):
        self.mainloop = GLib.MainLoop()
        self.bus = IBus.Bus()
        self.bus.connect("disconnected", self._bus_disconnected_cb)
        self.factory = IBus.Factory.new(self.bus.get_connection())

        for im in input_methods():
            self.factory.add_engine(ENGINE_PREFIX + im["id"], UnsignedEngine.__gtype__)

        if exec_by_ibus:
            self.bus.request_name("in.unsigned.IBus.Unsigned", 0)
        else:
            self.bus.register_component(self._get_component())

    def _get_component(self):
        """Component for running outside ibus-daemon (development)."""
        component = IBus.Component.new(
            "in.unsigned.IBus.Unsigned",
            "Keyboard by Unsigned",
            ENGINE_VERSION,
            "MIT",
            "Unsigned Labs",
            "https://keyboard.unsigned.in",
            sys.argv[0],
            "unsigned-keyboard"
        )
        for im in input_methods():
            component.add_engine(IBus.EngineDesc.new(
                ENGINE_PREFIX + im["id"], f"{im['name']} (Keyboard by Unsigned)", im["id"],
                im.get("language") or "", "MIT", "Unsigned Labs", "input-keyboard", "us"))
        return component

    def _bus_disconnected_cb(self, bus):
        """Handle bus disconnection"""
        self.mainloop.quit()

    def run(self):
        """Run the main loop"""
        self.mainloop.run()


if __name__ == "__main__":
    IBus.init()
    exec_by_ibus = "--ibus" in sys.argv
    app = IMApp(exec_by_ibus)
    app.run()
