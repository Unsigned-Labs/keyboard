#!/usr/bin/env python3
"""
Fcitx5 bridge helper for Unsigned Keyboard.
Talks to the same `ibus-engine-unsigned` / `unsigned-keyboard` line protocol as the IBus wrapper,
allowing Fcitx5 frontends or scripted tests to query candidates, autocorrect, next words, and settings.
"""

import json
import os
import shutil
import subprocess
import sys


def find_engine():
    for candidate in (
        os.path.join(os.path.dirname(os.path.abspath(__file__)), "ibus-engine-unsigned"),
        os.path.expanduser("~/.local/bin/unsigned-keyboard"),
        os.path.expanduser("~/.local/bin/ibus-engine-unsigned"),
        "/usr/local/bin/unsigned-keyboard",
        "/usr/local/bin/ibus-engine-unsigned",
        shutil.which("unsigned-keyboard"),
        shutil.which("ibus-engine-unsigned"),
    ):
        if candidate and os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return candidate
    raise FileNotFoundError("Could not find unsigned-keyboard / ibus-engine-unsigned binary")


class UnsignedFcitx5Bridge:
    def __init__(self, method_id=None):
        self.proc = subprocess.Popen(
            [find_engine()],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        ready = self.proc.stdout.readline().strip()
        if ready != "READY":
            raise RuntimeError(f"Unexpected engine startup line: {ready!r}")
        if method_id:
            self.set_input_method(method_id)

    def _cmd(self, line):
        self.proc.stdin.write(line + "\n")
        self.proc.stdin.flush()
        return self.proc.stdout.readline().rstrip("\n")

    def list_methods(self):
        reply = self._cmd("LIST")
        return json.loads(reply.split(" ", 1)[1]) if reply.startswith("INPUT_METHODS ") else []

    def set_input_method(self, method_id):
        return self._cmd(f"SET_INPUT_METHOD {method_id}") == "OK"

    def candidates(self, text):
        reply = self._cmd(f"CANDIDATES {text}")
        return json.loads(reply.split(" ", 1)[1]) if reply.startswith("CANDIDATES ") else []

    def correct(self, text):
        reply = self._cmd(f"CORRECT {text}")
        return reply[len("CORRECTION "):] if reply.startswith("CORRECTION ") else None

    def next_words(self, previous):
        reply = self._cmd(f"NEXT_WORDS {previous}")
        return json.loads(reply.split(" ", 1)[1]) if reply.startswith("NEXT_WORDS ") else []

    def close(self):
        try:
            self._cmd("QUIT")
        finally:
            self.proc.wait(timeout=2)


if __name__ == "__main__":
    bridge = UnsignedFcitx5Bridge()
    try:
        print(json.dumps(bridge.list_methods(), indent=2))
    finally:
        bridge.close()
