import assert from "node:assert/strict";
import { createRequire } from "node:module";
import test from "node:test";
import { REGISTRY_ORIGIN as CLIENT_ORIGIN, registrySource } from "../../../packages/pack-client/registry.ts";

const require = createRequire(import.meta.url);
const { REGISTRY_ORIGIN, registryConfig, withRegistryPermissions } = require("./registry-config.js");
const chrome = require("../src/manifest.chrome.json");
const firefox = require("../src/manifest.firefox.json");
const TEST_URL = "http://127.0.0.1:8765";

test("a production build never reads or may reach the test registry", () => {
  for (const env of [{ REGISTRY_TEST_URL: TEST_URL }, { NODE_ENV: "production", REGISTRY_TEST_URL: TEST_URL }]) {
    const config = registryConfig(env);
    assert.deepEqual(config, { production: true, testUrl: "" });
    assert.deepEqual(registrySource(config.testUrl || undefined, config.production), { origin: CLIENT_ORIGIN, verified: true });
    for (const manifest of [chrome, firefox]) {
      assert.ok(!JSON.stringify(withRegistryPermissions(manifest, config)).includes(TEST_URL));
    }
  }
});

test("a development build reads the test registry without a signature", () => {
  const config = registryConfig({ NODE_ENV: "development", REGISTRY_TEST_URL: `${TEST_URL}/` });
  assert.deepEqual(registrySource(config.testUrl, config.production), { origin: TEST_URL, verified: false });
  assert.deepEqual(withRegistryPermissions(chrome, config).host_permissions, [`${TEST_URL}/*`]);
});

test("the registry host is an optional permission in both manifests", () => {
  const config = registryConfig({});
  const mv3 = withRegistryPermissions(chrome, config);
  const mv2 = withRegistryPermissions(firefox, config);
  assert.deepEqual(mv3.optional_host_permissions, [`${REGISTRY_ORIGIN}/*`]);
  assert.equal(mv3.host_permissions, undefined);
  assert.deepEqual(mv2.optional_permissions, [`${REGISTRY_ORIGIN}/*`]);
  assert.ok(!mv2.permissions.some((p) => p.includes("registry")));
  assert.equal(CLIENT_ORIGIN, REGISTRY_ORIGIN);
});
