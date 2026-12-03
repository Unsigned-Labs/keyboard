package main

import (
	"testing"

	"github.com/nbd-wtf/go-nostr"
)

func TestBuildAnnouncementEvent(t *testing.T) {
	pub := "573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e"
	euc := "97dd742491c8ad2668d7a696584153438a08658f"
	evt := buildAnnouncementEvent(announceConfig{
		repoID:      "keyboard",
		name:        "Keyboard by Unsigned",
		description: "Offline Indian-language keyboard.",
		cloneURLs:   []string{"https://github.com/Unsigned-Labs/keyboard.git"},
		webURLs:     []string{"https://github.com/Unsigned-Labs/keyboard", "https://keyboard.unsigned.in"},
		relays:      []string{"wss://relay.ngit.dev", "wss://gitnostr.com"},
		euc:         euc,
		topics:      []string{"keyboard", "assamese"},
	}, pub, 1796300000)

	if evt.Kind != kindRepoAnnouncement {
		t.Fatalf("expected kind %d, got %d", kindRepoAnnouncement, evt.Kind)
	}
	assertTag(t, evt, "d", "keyboard")
	assertTag(t, evt, "clone", "https://github.com/Unsigned-Labs/keyboard.git")
	assertTag(t, evt, "r", euc)
	assertTag(t, evt, "maintainers", pub)
}

func TestBuildStateEvent(t *testing.T) {
	pub := "573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e"
	tip := "db04c54000000000000000000000000000000000"
	evt := buildStateEvent(stateConfig{
		repoID:     "keyboard",
		branch:     "main",
		headCommit: tip,
		tags: map[string]string{
			"v1.1.0": "1111111111111111111111111111111111111111",
			"v1.2.0": tip,
		},
	}, pub, 1796300001)

	if evt.Kind != kindRepoState {
		t.Fatalf("expected kind %d, got %d", kindRepoState, evt.Kind)
	}
	assertTag(t, evt, "d", "keyboard")
	assertTag(t, evt, "HEAD", "ref: refs/heads/main")
	assertTag(t, evt, "refs/heads/main", tip)
	assertTag(t, evt, "refs/tags/v1.1.0", "1111111111111111111111111111111111111111")
	assertTag(t, evt, "refs/tags/v1.2.0", tip)
}

func assertTag(t *testing.T, evt nostr.Event, key, want string) {
	t.Helper()
	for _, tag := range evt.Tags {
		if len(tag) >= 2 && tag[0] == key && tag[1] == want {
			return
		}
	}
	t.Fatalf("missing tag [%q, %q] in %v", key, want, evt.Tags)
}
