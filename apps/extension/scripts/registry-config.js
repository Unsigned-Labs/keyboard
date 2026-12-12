const REGISTRY_ORIGIN = "https://registry.keyboard.unsigned.in";

/**
 * Build-time registry settings. Only a development build (NODE_ENV=development) reads a local
 * test registry from REGISTRY_TEST_URL; every other build uses the signed registry only.
 */
function registryConfig(env) {
  const production = env.NODE_ENV !== "development";
  const testUrl = production ? "" : (env.REGISTRY_TEST_URL || "").replace(/\/+$/, "");
  return { production, testUrl };
}

/**
 * The manifest with registry access: the registry host is an optional permission, asked for when
 * downloads are allowed. A development build's test registry is granted up front.
 */
function withRegistryPermissions(manifest, config) {
  const mv3 = manifest.manifest_version === 3;
  const out = { ...manifest, [mv3 ? "optional_host_permissions" : "optional_permissions"]: [`${REGISTRY_ORIGIN}/*`] };
  if (config.testUrl) {
    const key = mv3 ? "host_permissions" : "permissions";
    out[key] = [...(manifest[key] ?? []), `${config.testUrl}/*`];
  }
  return out;
}

module.exports = { REGISTRY_ORIGIN, registryConfig, withRegistryPermissions };
