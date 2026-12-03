// sign-registry signs a static registry catalog.json as a Nostr kind 30078 (NIP-78) event
// and writes catalog.json.sig alongside it. Supports Signet / NIP-46 bunker:// URLs (so the
// private key never leaves the signer) as well as local nsec/hex keys for QA.
//
// Usage:
//   SIGN_WITH="bunker://<hex>?relay=wss://..." go run ./tools/sign-registry <path/to/catalog.json>
//   (or pass --out <path/to/catalog.json.sig>, --client-key <hex-or-file>)
package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/nbd-wtf/go-nostr"
	"github.com/nbd-wtf/go-nostr/nip19"
	"github.com/nbd-wtf/go-nostr/nip46"
)

const (
	eventKind = 30078
	dTag      = "unsigned-keyboard-registry-catalog"
)

type catalogHeader struct {
	SchemaVersion int               `json:"schema_version"`
	Packs         []json.RawMessage `json:"packs"`
}

func main() {
	outFlag := flag.String("out", "", "output signature file (default: <catalog>.sig)")
	clientKeyFlag := flag.String("client-key", "", "NIP-46 client private key hex (or path to .key file; defaults to ~/.config/zsp/bunker-keys/<pubkey>.key)")
	timeoutFlag := flag.Duration("timeout", 90*time.Second, "signing timeout")
	flag.Parse()

	if flag.NArg() != 1 {
		fmt.Fprintf(os.Stderr, "usage: SIGN_WITH=\"bunker://...\" go run ./tools/sign-registry [--out catalog.json.sig] <catalog.json>\n")
		os.Exit(2)
	}
	catalogPath := flag.Arg(0)
	outPath := *outFlag
	if outPath == "" {
		outPath = catalogPath + ".sig"
	}

	signWith := strings.TrimSpace(os.Getenv("SIGN_WITH"))
	if signWith == "" {
		fmt.Fprintln(os.Stderr, "error: set SIGN_WITH to a NIP-46 bunker:// URL (recommended, e.g. Signet) or nsec1...")
		os.Exit(2)
	}

	catalogBytes, err := os.ReadFile(catalogPath)
	if err != nil {
		fatalf("read %s: %v", catalogPath, err)
	}
	var hdr catalogHeader
	if err := json.Unmarshal(catalogBytes, &hdr); err != nil || hdr.SchemaVersion != 1 {
		fatalf("invalid catalog.json (expected schema_version 1): %v", err)
	}

	sum := sha256.Sum256(catalogBytes)
	catalogSHA := hex.EncodeToString(sum[:])

	contentMap := map[string]any{
		"catalog_sha256": catalogSHA,
		"schema_version": hdr.SchemaVersion,
		"packs":          len(hdr.Packs),
	}
	contentBytes, err := json.Marshal(contentMap)
	if err != nil {
		fatalf("marshal content: %v", err)
	}

	evt := nostr.Event{
		CreatedAt: nostr.Timestamp(time.Now().Unix()),
		Kind:      eventKind,
		Tags: nostr.Tags{
			{"d", dTag},
			{"x", catalogSHA},
			{"v", "1"},
		},
		Content: string(contentBytes),
	}

	ctx, cancel := context.WithTimeout(context.Background(), *timeoutFlag)
	defer cancel()

	switch {
	case strings.HasPrefix(signWith, "bunker://"):
		if err := signWithBunker(ctx, signWith, *clientKeyFlag, &evt); err != nil {
			fatalf("bunker sign failed: %v", err)
		}
	case strings.HasPrefix(signWith, "nsec1"):
		_, val, err := nip19.Decode(signWith)
		if err != nil {
			fatalf("decode nsec: %v", err)
		}
		sk, ok := val.(string)
		if !ok {
			fatalf("unexpected nsec payload")
		}
		if err := evt.Sign(sk); err != nil {
			fatalf("local sign failed: %v", err)
		}
	default:
		if len(signWith) == 64 {
			if err := evt.Sign(signWith); err != nil {
				fatalf("local hex sign failed: %v", err)
			}
		} else {
			fatalf("unsupported SIGN_WITH value (expected bunker://... or nsec1...)")
		}
	}

	ok, err := evt.CheckSignature()
	if err != nil || !ok {
		fatalf("self-verification failed: ok=%v err=%v", ok, err)
	}

	pretty, err := json.MarshalIndent(evt, "", "  ")
	if err != nil {
		fatalf("marshal event: %v", err)
	}
	pretty = append(pretty, '\n')
	if err := os.WriteFile(outPath, pretty, 0o644); err != nil {
		fatalf("write %s: %v", outPath, err)
	}

	fmt.Printf("Signed %s -> %s\n", catalogPath, outPath)
	fmt.Printf("  kind:           %d\n", evt.Kind)
	fmt.Printf("  pubkey:         %s\n", evt.PubKey)
	fmt.Printf("  event id:       %s\n", evt.ID)
	fmt.Printf("  created_at:     %d\n", evt.CreatedAt)
	fmt.Printf("  catalog_sha256: %s\n", catalogSHA)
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
		// Signet rejects repeated connect calls on an already-paired client key; fall back to
		// direct session without secret and let get_public_key / sign_event confirm pairing.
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
	cfgDir, err := os.UserConfigDir()
	if err == nil {
		zspKey := filepath.Join(cfgDir, "zsp", "bunker-keys", targetPubkey+".key")
		if data, err := os.ReadFile(zspKey); err == nil {
			if k := strings.TrimSpace(string(data)); len(k) == 64 {
				return k, nil
			}
		}
	}
	// Generate and persist a new client key next to zsp's bunker keys for future Signet reuse.
	sk := nostr.GeneratePrivateKey()
	if cfgDir != "" {
		dir := filepath.Join(cfgDir, "zsp", "bunker-keys")
		if err := os.MkdirAll(dir, 0o700); err == nil {
			_ = os.WriteFile(filepath.Join(dir, targetPubkey+".key"), []byte(sk+"\n"), 0o600)
		}
	}
	return sk, nil
}

func fatalf(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "sign-registry: "+format+"\n", args...)
	os.Exit(1)
}
