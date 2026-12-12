//! The static registry catalog (`catalog.json`) written by `packtool registry` and read by every
//! client: which version of a pack to offer, what to download with it and what to update.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::{Example, Requirement, ResourceKind};

pub const CATALOG_SCHEMA_VERSION: u32 = 1;
pub const MAX_CATALOG_PACKS: usize = 512;
pub const MAX_CATALOG_BYTES: usize = 4 * 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Catalog {
    pub schema_version: u32,
    pub packs: Vec<CatalogEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CatalogEntry {
    pub id: String,
    pub version: String,
    pub kind: ResourceKind,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    #[serde(default)]
    pub languages: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub script: Option<String>,
    #[serde(default)]
    pub dependencies: Vec<Requirement>,
    pub size: u64,
    pub sha256: String,
    pub license: String,
    #[serde(default)]
    pub attribution: String,
    /// Every pack (this one included) installed together, pinned to exact versions.
    pub install: Vec<PackRef>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub input_method: Option<CatalogStyle>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dictionary: Option<CatalogWordList>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, PartialOrd, Ord)]
pub struct PackRef {
    pub id: String,
    pub version: String,
}

/// What a typing style is made of, so clients group and describe styles from the catalog alone.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CatalogStyle {
    pub layout: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub transliteration: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub dictionary: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub secondary_dictionaries: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub example: Option<Example>,
}

/// The word list a dictionary pack adds its words to.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CatalogWordList {
    pub extends: String,
}

/// An installed pack compared with the newest stable version in the catalog.
#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct Update {
    pub id: String,
    pub installed: String,
    pub latest: String,
}

fn stable(version: &str) -> Option<semver::Version> {
    semver::Version::parse(version).ok().filter(|v| v.pre.is_empty())
}

impl Catalog {
    pub fn parse(bytes: &[u8]) -> Result<Self, String> {
        if bytes.len() > MAX_CATALOG_BYTES {
            return Err("catalog.json exceeds 4 MiB".into());
        }
        let catalog: Catalog = serde_json::from_slice(bytes).map_err(|e| format!("invalid catalog.json: {e}"))?;
        catalog.check()?;
        Ok(catalog)
    }

    pub fn check(&self) -> Result<(), String> {
        if self.schema_version != CATALOG_SCHEMA_VERSION {
            return Err(format!("unsupported catalog schema_version {}", self.schema_version));
        }
        if self.packs.is_empty() || self.packs.len() > MAX_CATALOG_PACKS {
            return Err("catalog needs 1–512 packs".into());
        }
        let mut seen = std::collections::BTreeSet::new();
        for p in &self.packs {
            if semver::Version::parse(&p.version).is_err() {
                return Err(format!("{}: invalid version {}", p.id, p.version));
            }
            if !seen.insert((&p.id, &p.version)) {
                return Err(format!("duplicate {} {}", p.id, p.version));
            }
            if p.sha256.len() != 64 || !p.sha256.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')) {
                return Err(format!("{}: invalid sha256", p.id));
            }
            if !p.install.iter().any(|r| r.id == p.id && r.version == p.version) {
                return Err(format!("{} {}: install doesn't include itself", p.id, p.version));
            }
        }
        Ok(())
    }

    /// The newest stable version of every pack, by id.
    pub fn latest(&self) -> Vec<&CatalogEntry> {
        let mut chosen: BTreeMap<&str, (&CatalogEntry, semver::Version)> = BTreeMap::new();
        for p in &self.packs {
            let Some(v) = stable(&p.version) else { continue };
            if chosen.get(p.id.as_str()).is_none_or(|(_, best)| v > *best) {
                chosen.insert(&p.id, (p, v));
            }
        }
        chosen.into_values().map(|(p, _)| p).collect()
    }

    /// The newest stable version of `id`.
    pub fn latest_of(&self, id: &str) -> Option<&CatalogEntry> {
        self.packs
            .iter()
            .filter(|p| p.id == id)
            .filter_map(|p| stable(&p.version).map(|v| (p, v)))
            .max_by(|a, b| a.1.cmp(&b.1))
            .map(|(p, _)| p)
    }

    pub fn entry(&self, id: &str, version: &str) -> Option<&CatalogEntry> {
        self.packs.iter().find(|p| p.id == id && p.version == version)
    }

    /// What to download to install the newest stable version of each of `ids`: their pinned
    /// install closures merged (the newest version wins when two closures pin different ones),
    /// leaving out packs already installed at that version or newer.
    pub fn install_plan(&self, ids: &[&str], installed: &[PackRef]) -> Result<Vec<&CatalogEntry>, String> {
        let mut plan: BTreeMap<&str, &CatalogEntry> = BTreeMap::new();
        for id in ids {
            let pack = self.latest_of(id).ok_or_else(|| format!("{id} isn't in the catalog"))?;
            for r in &pack.install {
                let entry = self
                    .entry(&r.id, &r.version)
                    .ok_or_else(|| format!("catalog has no {} {} that {} needs", r.id, r.version, pack.id))?;
                let newer = plan.get(r.id.as_str()).is_none_or(|old| {
                    crate::compare_versions(&entry.version, &old.version) == std::cmp::Ordering::Greater
                });
                if newer {
                    plan.insert(&r.id, entry);
                }
            }
        }
        plan.retain(|id, entry| {
            !installed.iter().any(|i| {
                i.id == *id && crate::compare_versions(&i.version, &entry.version) != std::cmp::Ordering::Less
            })
        });
        Ok(plan.into_values().collect())
    }

    /// Installed packs with a newer stable version in the catalog.
    pub fn updates(&self, installed: &[PackRef]) -> Vec<Update> {
        installed
            .iter()
            .filter_map(|i| {
                let latest = self.latest_of(&i.id)?;
                (crate::compare_versions(&latest.version, &i.version) == std::cmp::Ordering::Greater).then(|| Update {
                    id: i.id.clone(),
                    installed: i.version.clone(),
                    latest: latest.version.clone(),
                })
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(id: &str, version: &str, install: &[(&str, &str)]) -> serde_json::Value {
        let mut refs: Vec<_> = install.iter().map(|(i, v)| serde_json::json!({"id": i, "version": v})).collect();
        refs.push(serde_json::json!({"id": id, "version": version}));
        serde_json::json!({
            "id": id, "version": version, "kind": "input_method", "name": id,
            "size": 1, "sha256": "0".repeat(64), "license": "MIT", "install": refs
        })
    }

    fn catalog(packs: Vec<serde_json::Value>) -> Catalog {
        Catalog::parse(&serde_json::to_vec(&serde_json::json!({"schema_version": 1, "packs": packs})).unwrap()).unwrap()
    }

    fn two_versions() -> Catalog {
        catalog(vec![
            entry("t.scheme", "1.0.0", &[]),
            entry("t.scheme", "1.2.0", &[]),
            entry("t.input", "1.0.0", &[("t.scheme", "1.0.0")]),
            entry("t.input", "1.10.0", &[("t.scheme", "1.2.0")]),
            entry("t.input", "2.0.0-beta.1", &[("t.scheme", "1.2.0")]),
        ])
    }

    fn ids(plan: &[&CatalogEntry]) -> Vec<String> {
        plan.iter().map(|p| format!("{} {}", p.id, p.version)).collect()
    }

    #[test]
    fn offers_the_newest_stable_version() {
        let c = two_versions();
        assert_eq!(c.latest_of("t.input").unwrap().version, "1.10.0");
        assert_eq!(ids(&c.latest()), ["t.input 1.10.0", "t.scheme 1.2.0"]);
    }

    #[test]
    fn plans_the_closure_of_the_newest_version() {
        let c = two_versions();
        assert_eq!(ids(&c.install_plan(&["t.input"], &[]).unwrap()), ["t.input 1.10.0", "t.scheme 1.2.0"]);
    }

    #[test]
    fn plan_skips_packs_installed_at_that_version_or_newer() {
        let c = two_versions();
        let installed = [PackRef { id: "t.scheme".into(), version: "1.2.0".into() }];
        assert_eq!(ids(&c.install_plan(&["t.input"], &installed).unwrap()), ["t.input 1.10.0"]);
    }

    #[test]
    fn merged_plans_keep_the_newest_pinned_version() {
        let c = catalog(vec![
            entry("t.scheme", "1.0.0", &[]),
            entry("t.scheme", "1.1.0", &[]),
            entry("t.a", "1.0.0", &[("t.scheme", "1.0.0")]),
            entry("t.b", "1.0.0", &[("t.scheme", "1.1.0")]),
        ]);
        assert_eq!(ids(&c.install_plan(&["t.a", "t.b"], &[]).unwrap()), ["t.a 1.0.0", "t.b 1.0.0", "t.scheme 1.1.0"]);
    }

    #[test]
    fn refuses_a_closure_the_catalog_lacks() {
        let c = catalog(vec![entry("t.input", "1.0.0", &[("t.scheme", "1.0.0")])]);
        let err = c.install_plan(&["t.input"], &[]).unwrap_err();
        assert!(err.contains("t.scheme 1.0.0"), "{err}");
    }

    #[test]
    fn reports_updates_against_the_newest_stable_version() {
        let c = two_versions();
        let installed = [
            PackRef { id: "t.input".into(), version: "1.0.0".into() },
            PackRef { id: "t.scheme".into(), version: "1.2.0".into() },
            PackRef { id: "t.gone".into(), version: "1.0.0".into() },
        ];
        assert_eq!(
            c.updates(&installed),
            [Update { id: "t.input".into(), installed: "1.0.0".into(), latest: "1.10.0".into() }]
        );
    }

    #[test]
    fn refuses_entries_that_dont_install_themselves() {
        let mut bad = entry("t.input", "1.0.0", &[]);
        bad["install"] = serde_json::json!([]);
        let raw = serde_json::to_vec(&serde_json::json!({"schema_version": 1, "packs": [bad]})).unwrap();
        assert!(Catalog::parse(&raw).is_err());
    }
}
