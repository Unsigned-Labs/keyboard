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

/// What a catalog pack is to someone adding a language, from its kind and catalog fields only.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    /// An input method: one way to type the language.
    WayToType,
    /// A word list with `dictionary.extends`: more words for the word list it extends.
    MoreWords,
    /// Emoji names in the language.
    EmojiSearch,
    Translation,
    Voice,
    /// Base word lists, layouts and schemes: installed with the ways to type that name them.
    Part,
}

impl Role {
    pub fn of(entry: &CatalogEntry) -> Self {
        match entry.kind {
            ResourceKind::InputMethod => Role::WayToType,
            ResourceKind::Dictionary if entry.dictionary.is_some() => Role::MoreWords,
            ResourceKind::EmojiAnnotations => Role::EmojiSearch,
            ResourceKind::Translation => Role::Translation,
            ResourceKind::SpeechToText => Role::Voice,
            _ => Role::Part,
        }
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum InstallStatus {
    NotInstalled,
    UpdateAvailable,
    Installed,
}

/// One catalog pack offered while adding a language.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct SetupOption {
    pub id: String,
    pub version: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub script: Option<String>,
    pub role: Role,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub example: Option<Example>,
    /// The way to type brings word suggestions (it names a word list).
    pub word_suggestions: bool,
    /// The word list of a way to type, or the one an add-on extends.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub word_list: Option<String>,
    pub status: InstallStatus,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub installed_version: Option<String>,
    /// Bytes still to download for this pack and the packs it brings.
    pub download_bytes: u64,
}

impl SetupOption {
    fn on_device(&self) -> bool {
        self.status != InstallStatus::NotInstalled
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum MoreWords {
    /// No add-on extends the word list of a way to type of the language.
    None,
    /// No chosen or installed way to type has word suggestions.
    Inactive,
    Installed,
    Available,
}

/// Everything offered for one language: ways to type, add-on word lists and extras.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct LanguageSetup {
    pub ways_to_type: Vec<SetupOption>,
    pub add_ons: Vec<SetupOption>,
    pub extras: Vec<SetupOption>,
}

impl LanguageSetup {
    /// Add-ons extending the word list of a way to type that is chosen or on the device.
    pub fn applicable_add_ons(&self, chosen: &[&str]) -> Vec<&SetupOption> {
        let bases: Vec<&str> = self
            .ways_to_type
            .iter()
            .filter(|w| chosen.contains(&w.id.as_str()) || w.on_device())
            .filter_map(|w| w.word_list.as_deref())
            .collect();
        self.add_ons.iter().filter(|a| a.word_list.as_deref().is_some_and(|b| bases.contains(&b))).collect()
    }

    pub fn more_words(&self, chosen: &[&str]) -> MoreWords {
        if self.add_ons.is_empty() {
            return MoreWords::None;
        }
        let applicable = self.applicable_add_ons(chosen);
        if applicable.is_empty() {
            MoreWords::Inactive
        } else if applicable.iter().all(|a| a.status == InstallStatus::Installed) {
            MoreWords::Installed
        } else {
            MoreWords::Available
        }
    }

    /// Pack ids to install: the chosen ways to type and extras, and with `more_words` every
    /// applicable add-on not yet installed.
    pub fn install_ids(&self, chosen: &[&str], more_words: bool) -> Vec<String> {
        let mut ids: Vec<String> = self
            .ways_to_type
            .iter()
            .chain(&self.extras)
            .filter(|o| chosen.contains(&o.id.as_str()) && o.status != InstallStatus::Installed)
            .map(|o| o.id.clone())
            .collect();
        if more_words {
            ids.extend(
                self.applicable_add_ons(chosen)
                    .into_iter()
                    .filter(|a| a.status != InstallStatus::Installed)
                    .map(|a| a.id.clone()),
            );
        }
        ids
    }
}

/// The primary language subtag of a BCP 47 tag (`hi-Latn` gives `hi`).
pub fn primary_language(tag: &str) -> String {
    tag.trim().split('-').next().unwrap_or_default().to_ascii_lowercase()
}

impl Catalog {
    /// Size and SHA-256 of a downloaded pack against its catalog entry.
    pub fn check_download(&self, id: &str, version: &str, bytes: &[u8]) -> Result<(), String> {
        let entry = self.entry(id, version).ok_or_else(|| format!("{id} {version} isn't in the catalog"))?;
        if bytes.len() as u64 != entry.size {
            return Err(format!("{id}: got {} bytes, expected {}", bytes.len(), entry.size));
        }
        if crate::container::sha256_hex(bytes) != entry.sha256 {
            return Err(format!("{id}: SHA-256 doesn't match the catalog"));
        }
        Ok(())
    }

    /// Bytes to download for `ids` beyond what is installed.
    pub fn download_bytes(&self, ids: &[&str], installed: &[PackRef]) -> u64 {
        self.install_plan(ids, installed).map(|plan| plan.iter().map(|p| p.size).sum()).unwrap_or(0)
    }

    /// The catalog's packs for a language (any of `codes`, its code and aliases), grouped the
    /// way language setup offers them, each by name.
    pub fn language_setup(&self, codes: &[&str], installed: &[PackRef]) -> LanguageSetup {
        let codes: Vec<String> = codes.iter().map(|c| primary_language(c)).collect();
        let matched: Vec<&CatalogEntry> = self
            .latest()
            .into_iter()
            .filter(|p| p.languages.iter().any(|l| codes.contains(&primary_language(l))))
            .collect();
        let option = |p: &CatalogEntry| {
            let installed_version = installed.iter().find(|i| i.id == p.id).map(|i| i.version.clone());
            let status = match &installed_version {
                None => InstallStatus::NotInstalled,
                Some(v) if crate::compare_versions(&p.version, v) == std::cmp::Ordering::Greater => {
                    InstallStatus::UpdateAvailable
                }
                Some(_) => InstallStatus::Installed,
            };
            SetupOption {
                id: p.id.clone(),
                version: p.version.clone(),
                name: p.name.clone(),
                description: p.description.clone(),
                script: p.script.clone(),
                role: Role::of(p),
                example: p.input_method.as_ref().and_then(|m| m.example.clone()),
                word_suggestions: p.input_method.as_ref().is_some_and(|m| m.dictionary.is_some()),
                word_list: p
                    .input_method
                    .as_ref()
                    .and_then(|m| m.dictionary.clone())
                    .or_else(|| p.dictionary.as_ref().map(|d| d.extends.clone())),
                status,
                installed_version,
                download_bytes: self.download_bytes(&[&p.id], installed),
            }
        };
        let by_name = |a: &&CatalogEntry, b: &&CatalogEntry| {
            a.name.to_lowercase().cmp(&b.name.to_lowercase()).then(a.id.cmp(&b.id))
        };
        let mut ways: Vec<&CatalogEntry> = matched.iter().copied().filter(|p| Role::of(p) == Role::WayToType).collect();
        if ways.is_empty() {
            return LanguageSetup { ways_to_type: vec![], add_ons: vec![], extras: vec![] };
        }
        ways.sort_by(by_name);
        let bases: Vec<&str> = ways.iter().filter_map(|w| w.input_method.as_ref()?.dictionary.as_deref()).collect();
        let mut add_ons: Vec<&CatalogEntry> = matched
            .iter()
            .copied()
            .filter(|p| Role::of(p) == Role::MoreWords)
            .filter(|p| p.dictionary.as_ref().is_some_and(|d| bases.contains(&d.extends.as_str())))
            .collect();
        add_ons.sort_by(by_name);
        let extra_roles = [Role::EmojiSearch, Role::Translation, Role::Voice];
        let mut extras: Vec<&CatalogEntry> = matched.iter().copied().filter(|p| extra_roles.contains(&Role::of(p))).collect();
        extras.sort_by(|a, b| {
            let rank = |p: &CatalogEntry| extra_roles.iter().position(|r| *r == Role::of(p));
            rank(a).cmp(&rank(b)).then_with(|| by_name(a, b))
        });
        LanguageSetup {
            ways_to_type: ways.into_iter().map(option).collect(),
            add_ons: add_ons.into_iter().map(option).collect(),
            extras: extras.into_iter().map(option).collect(),
        }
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

    fn hindi() -> Catalog {
        let mut way = entry("t.input.hi.phonetic", "1.0.0", &[("t.scheme.hi", "1.0.0"), ("t.dict.hi", "1.0.0")]);
        way["languages"] = serde_json::json!(["hi"]);
        way["name"] = serde_json::json!("Hindi · Phonetic");
        way["size"] = serde_json::json!(10);
        way["input_method"] = serde_json::json!({"layout": "t.layout", "transliteration": "t.scheme.hi",
            "dictionary": "t.dict.hi", "example": {"input": "namaste", "output": "नमस्ते"}});
        let mut native = entry("t.input.hi.native", "1.0.0", &[]);
        native["languages"] = serde_json::json!(["hi"]);
        native["name"] = serde_json::json!("Hindi · Native");
        native["input_method"] = serde_json::json!({"layout": "t.layout.hi"});
        let mut scheme = entry("t.scheme.hi", "1.0.0", &[]);
        scheme["kind"] = serde_json::json!("transliteration");
        scheme["languages"] = serde_json::json!(["hi"]);
        scheme["size"] = serde_json::json!(5);
        let mut dict = entry("t.dict.hi", "1.0.0", &[]);
        dict["kind"] = serde_json::json!("dictionary");
        dict["languages"] = serde_json::json!(["hi"]);
        dict["size"] = serde_json::json!(100);
        let mut more = entry("t.dict.hi.wiki", "1.0.0", &[("t.dict.hi", "1.0.0")]);
        more["kind"] = serde_json::json!("dictionary");
        more["languages"] = serde_json::json!(["hi"]);
        more["dictionary"] = serde_json::json!({"extends": "t.dict.hi"});
        let mut emoji = entry("t.emoji.hi", "1.0.0", &[]);
        emoji["kind"] = serde_json::json!("emoji_annotations");
        emoji["languages"] = serde_json::json!(["hi"]);
        let mut other = entry("t.input.bn", "1.0.0", &[]);
        other["languages"] = serde_json::json!(["bn"]);
        catalog(vec![way, native, scheme, dict, more, emoji, other])
    }

    #[test]
    fn groups_a_language_into_ways_to_type_add_ons_and_extras() {
        let setup = hindi().language_setup(&["hi"], &[]);
        let ids = |o: &[SetupOption]| o.iter().map(|o| o.id.clone()).collect::<Vec<_>>();
        assert_eq!(ids(&setup.ways_to_type), ["t.input.hi.native", "t.input.hi.phonetic"]);
        assert_eq!(ids(&setup.add_ons), ["t.dict.hi.wiki"]);
        assert_eq!(ids(&setup.extras), ["t.emoji.hi"]);
        let phonetic = &setup.ways_to_type[1];
        assert!(phonetic.word_suggestions && !setup.ways_to_type[0].word_suggestions);
        assert_eq!(phonetic.example.as_ref().unwrap().output, "नमस्ते");
        assert_eq!(phonetic.download_bytes, 115);
    }

    #[test]
    fn offers_more_words_only_for_a_way_with_word_suggestions() {
        let setup = hindi().language_setup(&["hi"], &[]);
        assert_eq!(setup.more_words(&[]), MoreWords::Inactive);
        assert_eq!(setup.more_words(&["t.input.hi.native"]), MoreWords::Inactive);
        assert_eq!(setup.more_words(&["t.input.hi.phonetic"]), MoreWords::Available);
        assert_eq!(setup.install_ids(&["t.input.hi.phonetic"], true), ["t.input.hi.phonetic", "t.dict.hi.wiki"]);
        assert_eq!(setup.install_ids(&["t.input.hi.phonetic"], false), ["t.input.hi.phonetic"]);
    }

    #[test]
    fn marks_installed_and_updatable_packs() {
        let installed = [
            PackRef { id: "t.input.hi.phonetic".into(), version: "1.0.0".into() },
            PackRef { id: "t.scheme.hi".into(), version: "1.0.0".into() },
            PackRef { id: "t.dict.hi".into(), version: "0.9.0".into() },
        ];
        let setup = hindi().language_setup(&["hi-Latn"], &installed);
        let phonetic = setup.ways_to_type.iter().find(|w| w.id == "t.input.hi.phonetic").unwrap();
        assert_eq!(phonetic.status, InstallStatus::Installed);
        assert_eq!(phonetic.download_bytes, 100);
        assert_eq!(setup.more_words(&[]), MoreWords::Available);
        assert!(setup.install_ids(&["t.input.hi.phonetic"], false).is_empty());
    }

    #[test]
    fn a_language_setup_reads_back_what_it_writes() {
        let setup = hindi().language_setup(&["hi"], &[]);
        let back: LanguageSetup = serde_json::from_str(&serde_json::to_string(&setup).unwrap()).unwrap();
        assert_eq!(back, setup);
    }

    #[test]
    fn a_language_without_a_way_to_type_offers_nothing() {
        let setup = hindi().language_setup(&["ta"], &[]);
        assert!(setup.ways_to_type.is_empty() && setup.add_ons.is_empty() && setup.extras.is_empty());
    }

    #[test]
    fn checks_downloads_by_size_and_hash() {
        let bytes = b"zip";
        let mut e = entry("t.input", "1.0.0", &[]);
        e["size"] = serde_json::json!(3);
        e["sha256"] = serde_json::json!(crate::container::sha256_hex(bytes));
        let c = catalog(vec![e]);
        assert!(c.check_download("t.input", "1.0.0", bytes).is_ok());
        assert!(c.check_download("t.input", "1.0.0", b"zap").is_err());
        assert!(c.check_download("t.input", "1.0.0", b"zips").is_err());
    }
}
