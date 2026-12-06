// publish-nip34 publishes NIP-34 Git repository announcements (kind 30617) and repository state
// events (kind 30618) for Unsigned Keyboard, with GitHub as the git host and Signet NIP-46 bunker
// as the remote signer (so the Unsigned Labs private key never enters CI or leaves Signet).
//
// Usage:
//   SIGN_WITH="bunker://..." NIP34_BUNKER_CLIENT_KEY="<hex>" \
//     go run . announce [--dry-run] [--repo .]
//   SIGN_WITH="bunker://..." NIP34_BUNKER_CLIENT_KEY="<hex>" \
//     go run . state [--dry-run] [--repo .] [--branch main]
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/nbd-wtf/go-nostr"
	"github.com/nbd-wtf/go-nostr/nip19"
	"github.com/nbd-wtf/go-nostr/nip46"
)

const (
	kindRepoAnnouncement = 30617
	kindRepoState        = 30618

	defaultRepoID      = "keyboard"
	defaultName        = "Keyboard by Unsigned"
	defaultDescription = "Offline Indian-language keyboard for Assamese, Bangla, Hindi, and English (Android, Linux, Web, Extension)."
	defaultCloneURL    = "https://github.com/Unsigned-Labs/keyboard.git"
	defaultWebURLs     = "https://github.com/Unsigned-Labs/keyboard,https://keyboard.unsigned.in"
	defaultRelays      = "wss://relay.ngit.dev,wss://gitnostr.com,wss://relay.damus.io,wss://nos.lol,wss://relay.nostr.band"
)

type announceConfig struct {
	repoID      string
	name        string
	description string
	cloneURLs   []string
	webURLs     []string
	relays      []string
	euc         string
	maintainers []string
	topics      []string
}

type stateConfig struct {
	repoID     string
	branch     string
	headCommit string
	tags       map[string]string // tagName -> peeled commit SHA
}

func buildAnnouncementEvent(cfg announceConfig, pubkey string, createdAt int64) nostr.Event {
	tags := nostr.Tags{
		{"d", cfg.repoID},
		{"name", cfg.name},
		{"description", cfg.description},
	}
	if len(cfg.webURLs) > 0 {
		tags = append(tags, append(nostr.Tag{"web"}, cfg.webURLs...))
	}
	if len(cfg.cloneURLs) > 0 {
		tags = append(tags, append(nostr.Tag{"clone"}, cfg.cloneURLs...))
	}
	if len(cfg.relays) > 0 {
		tags = append(tags, append(nostr.Tag{"relays"}, cfg.relays...))
	}
	if cfg.euc != "" {
		tags = append(tags, nostr.Tag{"r", cfg.euc, "euc"})
	}
	maintainers := cfg.maintainers
	if len(maintainers) == 0 && pubkey != "" {
		maintainers = []string{pubkey}
	}
	if len(maintainers) > 0 {
		tags = append(tags, append(nostr.Tag{"maintainers"}, maintainers...))
	}
	for _, topic := range cfg.topics {
		if t := strings.TrimSpace(topic); t != "" {
			tags = append(tags, nostr.Tag{"t", t})
		}
	}
	return nostr.Event{
		PubKey:    pubkey,
		CreatedAt: nostr.Timestamp(createdAt),
		Kind:      kindRepoAnnouncement,
		Tags:      tags,
		Content:   "",
	}
}

func buildStateEvent(cfg stateConfig, pubkey string, createdAt int64) nostr.Event {
	refName := "refs/heads/" + cfg.branch
	tags := nostr.Tags{
		{"d", cfg.repoID},
		{"HEAD", "ref: " + refName},
		{refName, cfg.headCommit},
	}
	names := make([]string, 0, len(cfg.tags))
	for k := range cfg.tags {
		names = append(names, k)
	}
	sort.Strings(names)
	for _, name := range names {
		tags = append(tags, nostr.Tag{"refs/tags/" + name, cfg.tags[name]})
	}
	return nostr.Event{
		PubKey:    pubkey,
		CreatedAt: nostr.Timestamp(createdAt),
		Kind:      kindRepoState,
		Tags:      tags,
		Content:   "",
	}
}

func splitCSV(raw string) []string {
	var out []string
	for _, part := range strings.Split(raw, ",") {
		if s := strings.TrimSpace(part); s != "" {
			out = append(out, s)
		}
	}
	return out
}

func gitOutput(repoDir string, args ...string) (string, error) {
	cmd := exec.Command("git", append([]string{"-C", repoDir}, args...)...)
	out, err := cmd.Output()
	if err != nil {
		return "", fmt.Errorf("git %s: %w", strings.Join(args, " "), err)
	}
	return strings.TrimSpace(string(out)), nil
}

func earliestUniqueCommit(repoDir string) (string, error) {
	out, err := gitOutput(repoDir, "rev-list", "--max-parents=0", "HEAD")
	if err != nil {
		return "", err
	}
	lines := strings.Split(out, "\n")
	for _, line := range lines {
		if s := strings.TrimSpace(line); len(s) == 40 {
			return s, nil
		}
	}
	return "", fmt.Errorf("no 40-char root commit found")
}

func collectReleaseTags(repoDir string, pattern string) (map[string]string, error) {
	patterns := splitCSV(pattern)
	if len(patterns) == 0 {
		return make(map[string]string), nil
	}
	args := append([]string{"tag", "-l"}, patterns...)
	out, err := gitOutput(repoDir, args...)
	if err != nil {
		return nil, err
	}
	result := make(map[string]string)
	if out == "" {
		return result, nil
	}
	for _, tag := range strings.Split(out, "\n") {
		tag = strings.TrimSpace(tag)
		if tag == "" {
			continue
		}
		commit, err := gitOutput(repoDir, "rev-parse", tag+"^{commit}")
		if err != nil || len(commit) != 40 {
			continue
		}
		result[tag] = commit
	}
	return result, nil
}

func main() {
	if len(os.Args) < 2 || (os.Args[1] != "announce" && os.Args[1] != "state") {
		fmt.Fprintf(os.Stderr, "usage: publish-nip34 <announce|state> [flags]\n")
		os.Exit(2)
	}
	sub := os.Args[1]
	fs := flag.NewFlagSet(sub, flag.ExitOnError)

	repoDir := fs.String("repo", ".", "path to git repository")
	repoID := fs.String("id", defaultRepoID, "NIP-34 repository d-tag identifier")
	name := fs.String("name", defaultName, "repository display name (announce)")
	desc := fs.String("description", defaultDescription, "repository description (announce)")
	cloneURLs := fs.String("clone", defaultCloneURL, "comma-separated git clone URLs (announce)")
	webURLs := fs.String("web", defaultWebURLs, "comma-separated web URLs (announce)")
	relaysFlag := fs.String("relays", defaultRelays, "comma-separated NIP-34 relay URLs")
	eucFlag := fs.String("euc", "", "earliest unique commit SHA (auto-detected if empty)")
	branchFlag := fs.String("branch", "main", "branch name to publish in state event")
	commitFlag := fs.String("commit", "", "override branch tip commit SHA (defaults to git rev-parse HEAD)")
	tagPattern := fs.String("tag-pattern", "v*,android-v*,linux-v*", "comma-separated git tag globs to include in state event")
	clientKeyFlag := fs.String("client-key", "", "NIP-46 client key hex or path (defaults to NIP34_BUNKER_CLIENT_KEY or ~/.config/unsigned-nip34/bunker-keys/<pubkey>.key)")
	dryRun := fs.Bool("dry-run", false, "build (and sign if SIGN_WITH is set) without publishing to relays")
	minRelays := fs.Int("min-relays", 1, "minimum number of relays that must accept the event")
	timeout := fs.Duration("timeout", 60*time.Second, "signing and publishing timeout")

	_ = fs.Parse(os.Args[2:])
	relays := splitCSV(*relaysFlag)
	if len(relays) == 0 {
		fatalf("at least one relay URL is required")
	}

	now := time.Now().Unix()
	var evt nostr.Event

	switch sub {
	case "announce":
		euc := strings.TrimSpace(*eucFlag)
		if euc == "" {
			var err error
			euc, err = earliestUniqueCommit(*repoDir)
			if err != nil {
				fatalf("detect earliest unique commit: %v", err)
			}
		}
		evt = buildAnnouncementEvent(announceConfig{
			repoID:      *repoID,
			name:        *name,
			description: *desc,
			cloneURLs:   splitCSV(*cloneURLs),
			webURLs:     splitCSV(*webURLs),
			relays:      relays,
			euc:         euc,
			topics:      []string{"keyboard", "indian-languages", "assamese", "bangla", "hindi", "android", "linux", "offline"},
		}, "", now)
	case "state":
		head := strings.TrimSpace(*commitFlag)
		if head == "" {
			var err error
			head, err = gitOutput(*repoDir, "rev-parse", "HEAD")
			if err != nil {
				fatalf("resolve HEAD commit: %v", err)
			}
		}
		tags, err := collectReleaseTags(*repoDir, *tagPattern)
		if err != nil {
			fatalf("collect release tags: %v", err)
		}
		evt = buildStateEvent(stateConfig{
			repoID:     *repoID,
			branch:     *branchFlag,
			headCommit: head,
			tags:       tags,
		}, "", now)
	}

	signWith := strings.TrimSpace(os.Getenv("SIGN_WITH"))
	if signWith == "" {
		if *dryRun {
			printEvent(evt)
			fmt.Println("Dry run complete (unsigned — set SIGN_WITH to test signing).")
			return
		}
		fatalf("set SIGN_WITH to a NIP-46 bunker:// URL (recommended, e.g. Signet)")
	}

	ctx, cancel := context.WithTimeout(context.Background(), *timeout)
	defer cancel()

	if err := signEvent(ctx, signWith, *clientKeyFlag, &evt); err != nil {
		fatalf("sign failed: %v", err)
	}
	if sub == "announce" {
		// Ensure maintainers tag includes the actual signing pubkey if not already set.
		hasMaintainers := false
		for _, t := range evt.Tags {
			if len(t) >= 2 && t[0] == "maintainers" {
				hasMaintainers = true
				break
			}
		}
		if !hasMaintainers && evt.PubKey != "" {
			evt.Tags = append(evt.Tags, nostr.Tag{"maintainers", evt.PubKey})
			if err := signEvent(ctx, signWith, *clientKeyFlag, &evt); err != nil {
				fatalf("re-sign with maintainers failed: %v", err)
			}
		}
	}

	ok, err := evt.CheckSignature()
	if err != nil || !ok {
		fatalf("signature verification failed: ok=%v err=%v", ok, err)
	}
	printEvent(evt)

	if *dryRun {
		fmt.Println("Dry run complete (signed and verified; not published to relays).")
		return
	}

	accepted := publishToRelays(ctx, relays, evt)
	if accepted < *minRelays {
		fatalf("only %d/%d relays accepted the event (minimum required: %d)", accepted, len(relays), *minRelays)
	}
	fmt.Printf("Published NIP-34 kind %d event %s to %d/%d relays.\n", evt.Kind, evt.ID, accepted, len(relays))
}

func signEvent(ctx context.Context, signWith, clientKeyArg string, evt *nostr.Event) error {
	switch {
	case strings.HasPrefix(signWith, "bunker://"):
		return signWithBunker(ctx, signWith, clientKeyArg, evt)
	case strings.HasPrefix(signWith, "nsec1"):
		_, val, err := nip19.Decode(signWith)
		if err != nil {
			return fmt.Errorf("decode nsec: %w", err)
		}
		sk, ok := val.(string)
		if !ok {
			return fmt.Errorf("unexpected nsec payload")
		}
		return evt.Sign(sk)
	default:
		if len(signWith) == 64 {
			return evt.Sign(signWith)
		}
		return fmt.Errorf("unsupported SIGN_WITH value (expected bunker://... or nsec1...)")
	}
}

func signWithBunker(ctx context.Context, bunkerURL, clientKeyArg string, evt *nostr.Event) error {
	parsed, err := url.Parse(bunkerURL)
	if err != nil || len(parsed.Host) != 64 {
		return fmt.Errorf("invalid bunker URL")
	}
	targetPubkey := strings.ToLower(parsed.Host)
	clientKey, err := resolveClientKey(targetPubkey, clientKeyArg)
	if err != nil {
		return err
	}

	bunker, err := nip46.ConnectBunker(ctx, clientKey, bunkerURL, nil, func(authURL string) {
		fmt.Fprintf(os.Stderr, "Signer requested auth URL: %s\n", authURL)
	})
	if err != nil {
		if strings.Contains(err.Error(), "Not authorized") || strings.Contains(err.Error(), "already connected") {
			q := parsed.Query()
			q.Del("secret")
			parsed.RawQuery = q.Encode()
			bunker, err = nip46.ConnectBunker(ctx, clientKey, parsed.String(), nil, nil)
		}
		if err != nil {
			return fmt.Errorf("connect bunker: %w", err)
		}
	}

	pub, err := bunker.GetPublicKey(ctx)
	if err != nil {
		return fmt.Errorf("get_public_key: %w", err)
	}
	evt.PubKey = pub
	return bunker.SignEvent(ctx, evt)
}

func resolveClientKey(targetPubkey, arg string) (string, error) {
	if arg != "" {
		if data, err := os.ReadFile(arg); err == nil {
			return strings.TrimSpace(string(data)), nil
		}
		return strings.TrimSpace(arg), nil
	}
	if envKey := strings.TrimSpace(os.Getenv("NIP34_BUNKER_CLIENT_KEY")); envKey != "" {
		return envKey, nil
	}
	cfgDir, err := os.UserConfigDir()
	if err == nil {
		path := filepath.Join(cfgDir, "unsigned-nip34", "bunker-keys", targetPubkey+".key")
		if data, err := os.ReadFile(path); err == nil {
			if k := strings.TrimSpace(string(data)); len(k) == 64 {
				return k, nil
			}
		}
	}
	sk := nostr.GeneratePrivateKey()
	if cfgDir != "" {
		dir := filepath.Join(cfgDir, "unsigned-nip34", "bunker-keys")
		if err := os.MkdirAll(dir, 0o700); err == nil {
			_ = os.WriteFile(filepath.Join(dir, targetPubkey+".key"), []byte(sk+"\n"), 0o600)
		}
	}
	return sk, nil
}

func publishToRelays(ctx context.Context, relays []string, evt nostr.Event) int {
	var (
		wg       sync.WaitGroup
		mu       sync.Mutex
		accepted int
	)
	for _, r := range relays {
		wg.Add(1)
		go func(relayURL string) {
			defer wg.Done()
			rctx, cancel := context.WithTimeout(ctx, 15*time.Second)
			defer cancel()
			relay, err := nostr.RelayConnect(rctx, relayURL)
			if err != nil {
				fmt.Fprintf(os.Stderr, "  [FAIL] %s: connect: %v\n", relayURL, err)
				return
			}
			defer relay.Close()
			if err := relay.Publish(rctx, evt); err != nil {
				fmt.Fprintf(os.Stderr, "  [FAIL] %s: publish: %v\n", relayURL, err)
				return
			}
			fmt.Printf("  [OK]   %s\n", relayURL)
			mu.Lock()
			accepted++
			mu.Unlock()
		}(r)
	}
	wg.Wait()
	return accepted
}

func printEvent(evt nostr.Event) {
	out, _ := json.MarshalIndent(evt, "", "  ")
	fmt.Println(string(out))
}

func fatalf(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "publish-nip34: "+format+"\n", args...)
	os.Exit(1)
}
