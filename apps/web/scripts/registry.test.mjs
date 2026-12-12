import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import init, { PackStore, Registry } from "@unsigned/transliterator-wasm";
import {
  REGISTRY_ORIGIN,
  installPacks,
  installedLanguages,
  languageSetup,
  loadStoredPacks,
  registrySource,
  removePacks,
  waysWithUpdates,
} from "../../../packages/pack-client/registry.ts";

const repo = path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "..", "..");
await init({ module_or_path: await readFile(path.join(repo, "bindings/wasm/pkg/transliterator_wasm_bg.wasm")) });

// A registry of the synthetic fixture packs, written by packtool like the real one.
const origin = mkdtempSync(path.join(tmpdir(), "registry-"));
test.after(() => rmSync(origin, { recursive: true, force: true }));
execFileSync("cargo", [
  "run", "--quiet", "--release", "--manifest-path", path.join(repo, "crates/packtool/Cargo.toml"), "--",
  "registry", origin, path.join(repo, "fixtures/packs"),
], { stdio: ["ignore", "ignore", "inherit"] });
const catalog = readFileSync(path.join(origin, "catalog.json"));
const source = { origin: "http://registry.test", verified: false };
const fetchFiles = async (url) => {
  const file = path.join(origin, new URL(url).pathname);
  return new Response(readFileSync(file));
};
const hindi = { code: "hi", name: "Hindi", native_name: "हिन्दी", codes: ["hi"], search: [] };

function memoryStorage() {
  const files = new Map();
  return {
    files,
    all: async () => [...files],
    put: async (id, bytes) => void files.set(id, bytes),
    delete: async (id) => void files.delete(id),
  };
}

test("production builds always use the signed registry", () => {
  assert.deepEqual(registrySource("http://127.0.0.1:8765", true), { origin: REGISTRY_ORIGIN, verified: true });
  assert.deepEqual(registrySource(undefined, false), { origin: REGISTRY_ORIGIN, verified: true });
  assert.deepEqual(registrySource("http://127.0.0.1:8765/", false), { origin: "http://127.0.0.1:8765", verified: false });
});

test("a catalog without a valid signature is refused", () => {
  assert.throws(() => Registry.openSigned(catalog, "{}", 0));
});

test("a download that doesn't match the catalog is refused", () => {
  const registry = Registry.openUnverified(catalog);
  assert.throws(() => registry.accept("org.example.input.toy", "1.0.0", new Uint8Array([1, 2, 3])));
});

test("a language offers its ways to type from the catalog", () => {
  const registry = Registry.openUnverified(catalog);
  const setup = languageSetup(registry, hindi, []);
  assert.deepEqual(setup.ways_to_type.map((w) => w.id), ["org.example.input.toy"]);
  assert.equal(setup.ways_to_type[0].word_suggestions, true);
  assert.ok(setup.ways_to_type[0].download_bytes > 0);
});

test("adding a way to type installs it with its packs, keeps them and removes them again", async () => {
  const registry = Registry.openUnverified(catalog);
  const store = new PackStore();
  const storage = memoryStorage();
  const imported = await installPacks(store, registry, source, ["org.example.input.toy"], [], storage, async () => {}, undefined, fetchFiles);
  assert.ok(imported.includes("org.example.input.toy") && imported.includes("org.example.transliteration.toy"));
  assert.deepEqual([...storage.files.keys()].sort(), [...imported].sort());
  const toy = JSON.parse(store.list()).find((p) => p.id === "org.example.input.toy");
  assert.equal(toy.active, true);

  const reloaded = new PackStore();
  await loadStoredPacks(reloaded, storage);
  reloaded.rebuild();
  assert.equal(JSON.parse(reloaded.list()).find((p) => p.id === "org.example.input.toy").active, true);
  assert.deepEqual(installedLanguages(reloaded).map((l) => [l.code, l.ways.map((w) => w.id)]), [["hi", ["org.example.input.toy"]]]);
  const installed = JSON.parse(reloaded.list()).map((p) => ({ id: p.id, version: p.version }));
  assert.deepEqual(waysWithUpdates(registry, ["org.example.input.toy"], installed), []);

  const removed = await removePacks(reloaded, ["org.example.input.toy"], storage);
  assert.equal(removed[0], "org.example.input.toy");
  assert.ok(!JSON.parse(reloaded.list()).some((p) => p.id === "org.example.input.toy"));
  assert.ok(!storage.files.has("org.example.input.toy") && !storage.files.has("org.example.transliteration.toy"));
});
