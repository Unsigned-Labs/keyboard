//! The one pack loader every platform uses.
//!
//! Platforms only do file IO: they hand the manager the bytes of their bundled packs (with the
//! removable flag from `index.json`), of the packs the user imported, and the saved `state.json`;
//! they save what the manager returns. The manager decides everything else, the same way on
//! Android (JNI), the web and the extension (wasm), Linux and the CLI:
//!
//! - which copy of an id is used (an imported copy over the bundled one; removed bundled packs and
//!   disabled packs aren't loaded);
//! - which packs can load (every required pack present, enabled and in the required SemVer range;
//!   input methods whose parts fit together);
//! - what an import would do (new, same, upgrade, replace, refused) and with what message;
//! - what may be removed or disabled (never the unremovable bundled packs) and what depends on what.

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use unsigned_resource_format::container::{peek_manifest, sha256_hex, split_packs};
use unsigned_resource_format::index::IndexEntry;
use unsigned_resource_format::{
    compare_versions, version_matches, LayoutInput, Manifest, Pack, PackInfo, Payload, ResourceError, ResourceKind,
};

use crate::store::PackStore;

pub const STATE_FORMAT: &str = "unsigned-keyboard-pack-state";
/// At most this many imported packs.
pub const MAX_IMPORTED: usize = 128;

/// What the user changed about the packs, saved by the platform as `state.json`.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct PackState {
    pub format: String,
    pub version: u32,
    /// Bundled packs the user removed (hidden until restored, also after app updates).
    #[serde(default)]
    pub removed: BTreeSet<String>,
    /// Installed packs the user switched off.
    #[serde(default)]
    pub disabled: BTreeSet<String>,
}

impl PackState {
    pub fn new() -> Self {
        Self { format: STATE_FORMAT.into(), version: 1, removed: BTreeSet::new(), disabled: BTreeSet::new() }
    }
}

#[derive(Clone)]
struct Source {
    bytes: Vec<u8>,
    manifest: Manifest,
    removable: bool,
}

/// A bundled pack whose file can't be read, listed from its `index.json` entry with the reason.
#[derive(Clone)]
struct Unreadable {
    info: PackInfo,
    removable: bool,
    problem: String,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Origin {
    Bundled,
    Imported,
}

impl Origin {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Bundled => "bundled",
            Self::Imported => "imported",
        }
    }
}

/// Explicit lifecycle status of a listed pack.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PackStatus {
    Active,
    Disabled,
    Removed,
    Broken(String),
    Inactive,
}

/// Structured errors from [`PackManager`] operations.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PackManagerError {
    InvalidState(String),
    TooManyImports(usize),
    BackupTooLarge,
    DuplicateImportId(String),
    ProtectedPack(String),
    UnknownPack(String),
    NotRemoved(String),
    RequiredByDependent { id: String, dependent: String, problem: String },
    UnsupportedKind { name: String, kind: ResourceKind },
    KindMismatch { id: String },
    Downgrade { name: String, installed: String },
    UnusablePack { name: String, problem: String },
    ConfirmationRequired,
    InvalidPack(String),
    Problem { id: String, problem: String },
}

impl std::fmt::Display for PackManagerError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidState(msg) => write!(f, "{msg}"),
            Self::TooManyImports(max) => write!(f, "at most {max} packs can be imported"),
            Self::BackupTooLarge => write!(f, "backup packs exceed 128 MiB expanded"),
            Self::DuplicateImportId(id) => write!(f, "the file holds {id} twice"),
            Self::ProtectedPack(msg) => write!(f, "{msg}"),
            Self::UnknownPack(id) => write!(f, "{id} isn't installed"),
            Self::NotRemoved(id) => write!(f, "{id} isn't a removed pack"),
            Self::RequiredByDependent { id, dependent, problem } => {
                write!(f, "{id} is required by {dependent}: {problem}")
            }
            Self::UnsupportedKind { name, kind } => match kind {
                ResourceKind::SpeechToText => {
                    write!(f, "{name} is a voice model; install it from voice typing settings")
                }
                ResourceKind::Translation => {
                    write!(f, "{name} is a translation model; install it from translation settings")
                }
                _ => write!(f, "{name} is not a typing pack"),
            },
            Self::KindMismatch { id } => write!(f, "{id} is already used by a different kind of pack"),
            Self::Downgrade { name, installed } => {
                write!(f, "a newer version ({installed}) of {name} is already installed")
            }
            Self::UnusablePack { name, problem } => write!(f, "{name} can't be used: {problem}"),
            Self::ConfirmationRequired => write!(f, "confirm replacing installed packs"),
            Self::InvalidPack(msg) => write!(f, "{msg}"),
            Self::Problem { id, problem } => write!(f, "{id}: {problem}"),
        }
    }
}

impl std::error::Error for PackManagerError {}

impl From<ResourceError> for PackManagerError {
    fn from(err: ResourceError) -> Self {
        Self::InvalidPack(err.to_string())
    }
}

impl From<PackManagerError> for String {
    fn from(err: PackManagerError) -> Self {
        err.to_string()
    }
}

/// A pack as the settings screen lists it.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ListedPack {
    #[serde(flatten)]
    pub info: PackInfo,
    pub origin: Origin,
    /// False for the bundled packs every install keeps.
    pub removable: bool,
    pub disabled: bool,
    /// A removed bundled pack (offer Restore).
    pub removed: bool,
    /// An imported pack that replaces a bundled one with the same id.
    pub replaces_bundled: bool,
    /// Loaded and usable.
    pub active: bool,
    /// Why an enabled pack couldn't be used.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub problem: Option<String>,
}

impl ListedPack {
    pub fn status(&self) -> PackStatus {
        if self.removed {
            PackStatus::Removed
        } else if self.disabled {
            PackStatus::Disabled
        } else if let Some(problem) = &self.problem {
            PackStatus::Broken(problem.clone())
        } else if self.active {
            PackStatus::Active
        } else {
            PackStatus::Inactive
        }
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ImportStatus {
    /// Not installed yet.
    New,
    /// Exactly what is installed; importing changes nothing.
    Same,
    /// A newer version of an installed pack.
    Upgrade,
    /// Same version, different content.
    Replace,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct PlannedPack {
    #[serde(flatten)]
    pub info: PackInfo,
    pub status: ImportStatus,
    /// The installed version this replaces.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub replaces: Option<String>,
}

/// What importing a file would do. `needs_confirmation` when it replaces installed content.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ImportPlan {
    pub packs: Vec<PlannedPack>,
    pub needs_confirmation: bool,
}

/// What removing packs takes with it.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct RemovalPlan {
    /// The targets, the packs that require them, and the added packs only they used, each
    /// before the packs it uses, so every step passes [`PackManager::remove`].
    pub order: Vec<String>,
    /// Packs that are part of the keyboard and would have to go, so nothing can be removed.
    pub blocked_by: Vec<String>,
}

#[derive(Default, Clone)]
pub struct PackManager {
    bundled: BTreeMap<String, Source>,
    unreadable: BTreeMap<String, Unreadable>,
    imported: BTreeMap<String, Source>,
    state: PackState,
    problems: BTreeMap<String, String>,
    active: BTreeSet<String>,
}

impl PackManager {
    /// Validate a complete replacement imported set on an isolated manager. Never mutates live state.
    /// Disabled content is validated too; protected distribution defaults cannot be overridden/hidden.
    pub fn validate_restore(&self, imports: Vec<Vec<u8>>, state_json: &str) -> Result<Vec<PackInfo>, String> {
        self.try_validate_restore(imports, state_json).map_err(Into::into)
    }

    /// Typed variant of [`Self::validate_restore`].
    pub fn try_validate_restore(&self, imports: Vec<Vec<u8>>, state_json: &str) -> Result<Vec<PackInfo>, PackManagerError> {
        if imports.len() > MAX_IMPORTED { return Err(PackManagerError::InvalidState("too many imported packs".into())); }
        let mut proposed = Self::new();
        proposed.bundled = self.bundled.clone();
        proposed.unreadable = self.unreadable.clone();
        proposed.try_set_state_json(state_json)?;
        let raw: serde_json::Value = serde_json::from_str(state_json).map_err(|e| PackManagerError::InvalidState(e.to_string()))?;
        if raw.as_object().is_none_or(|v| v.keys().any(|k| !["format", "version", "removed", "disabled"].contains(&k.as_str()))) {
            return Err(PackManagerError::InvalidState("unknown pack state field".into()));
        }
        let count = imports.len();
        let mut expanded = 0usize;
        for bytes in imports {
            let files = unsigned_resource_format::container::read_zip(&bytes)?;
            expanded = expanded.saturating_add(files.values().map(Vec::len).sum::<usize>());
            if expanded > 128 * 1024 * 1024 { return Err(PackManagerError::BackupTooLarge); }
            drop(files);
            let item = proposed.add_imported(bytes)?;
            if !proposed.removable(&item.id) { return Err(PackManagerError::ProtectedPack(format!("{} is a protected default", item.id))); }
        }
        if proposed.imported.len() != count { return Err(PackManagerError::InvalidState("duplicate imported pack id".into())); }
        for id in proposed.state.removed.iter().chain(&proposed.state.disabled) {
            if !proposed.removable(id) { return Err(PackManagerError::ProtectedPack(format!("{id} is a protected default"))); }
            if !proposed.is_bundled(id) && !proposed.imported.contains_key(id) {
                return Err(PackManagerError::InvalidState(format!("unknown pack state id: {id}")));
            }
        }
        let disabled = std::mem::take(&mut proposed.state.disabled);
        proposed.build_store();
        if let Some((id, problem)) = proposed.problems.iter().next() {
            return Err(PackManagerError::Problem { id: id.clone(), problem: problem.clone() });
        }
        proposed.state.disabled = disabled;
        proposed.build_store();
        Ok(proposed.list().into_iter().filter(|p| p.origin == Origin::Imported).map(|p| p.info).collect())
    }

    pub fn new() -> Self {
        Self { state: PackState::new(), ..Self::default() }
    }

    /// Add a pack the app ships, as its `index.json` lists it. Only the manifest is read here;
    /// packs are fully checked when the store is built. A file this version can't read (damaged,
    /// or written for a newer pack format) is left out and listed with its problem, so the other
    /// packs still load.
    pub fn add_bundled_entry(&mut self, entry: &IndexEntry, bytes: Vec<u8>) -> PackInfo {
        let problem = match peek_manifest(&bytes) {
            Ok(manifest) if manifest.id == entry.id => {
                self.unreadable.remove(&entry.id);
                let info = info(&manifest);
                self.bundled.insert(manifest.id.clone(), Source { bytes, manifest, removable: entry.removable });
                return info;
            }
            Ok(manifest) => format!("the file holds {}, not {}", manifest.id, entry.id),
            Err(e) => e.to_string(),
        };
        let mut requires: Vec<&unsigned_resource_format::Requirement> = entry.requires.iter().collect();
        requires.sort_by_key(|r| r.optional);
        let info = PackInfo {
            id: entry.id.clone(),
            kind: entry.kind,
            version: entry.version.clone(),
            name: entry.name.clone(),
            language: entry.language.clone(),
            script: entry.script.clone(),
            dependencies: requires.into_iter().map(|r| r.id.clone()).collect(),
        };
        self.bundled.remove(&entry.id);
        self.unreadable.insert(entry.id.clone(), Unreadable { info: info.clone(), removable: entry.removable, problem });
        info
    }

    fn is_bundled(&self, id: &str) -> bool {
        self.bundled.contains_key(id) || self.unreadable.contains_key(id)
    }

    /// Add a pack the user imported earlier (read from the platform's storage). Invalid files are
    /// refused, so a damaged import can't stop the keyboard from starting.
    pub fn add_imported(&mut self, bytes: Vec<u8>) -> Result<PackInfo, ResourceError> {
        let pack = Pack::from_zip(&bytes)?;
        if pack.kind() == ResourceKind::SpeechToText {
            return Err(unsigned_resource_format::ValidationError::new("kind", "voice models are not typing packs").into());
        }
        if pack.kind() == ResourceKind::Translation {
            return Err(unsigned_resource_format::ValidationError::new("kind", "translation models are not typing packs").into());
        }
        let info = pack.info();
        self.imported.insert(pack.manifest.id.clone(), Source { bytes, manifest: pack.manifest, removable: true });
        Ok(info)
    }

    pub fn set_state(&mut self, state: PackState) {
        self.state = state;
    }

    /// Read `state.json`. An unreadable file is treated as no changes, so the keyboard still starts.
    pub fn set_state_json(&mut self, json: &str) -> Result<(), String> {
        self.try_set_state_json(json).map_err(Into::into)
    }

    /// Typed variant of [`Self::set_state_json`].
    pub fn try_set_state_json(&mut self, json: &str) -> Result<(), PackManagerError> {
        let state: PackState = serde_json::from_str(json)
            .map_err(|e| PackManagerError::InvalidState(format!("state.json: {e}")))?;
        if state.format != STATE_FORMAT || state.version != 1 {
            return Err(PackManagerError::InvalidState("state.json: unknown format".into()));
        }
        self.state = state;
        Ok(())
    }

    pub fn state(&self) -> &PackState {
        &self.state
    }

    pub fn state_json(&self) -> String {
        serde_json::to_string_pretty(&self.state).unwrap_or_else(|_| "{}".to_string())
    }

    /// The bytes of an imported pack, for the platform to save.
    pub fn imported_bytes(&self, id: &str) -> Option<&[u8]> {
        self.imported.get(id).map(|s| s.bytes.as_slice())
    }

    pub fn imported_ids(&self) -> Vec<String> {
        self.imported.keys().cloned().collect()
    }

    /// The manifest of an installed pack (the imported copy over the bundled one), switched off or
    /// not; `None` for removed and unknown ids.
    pub fn installed_manifest(&self, id: &str) -> Option<&Manifest> {
        self.chosen().get(id).map(|(source, _)| &source.manifest)
    }

    /// The copy of each id that would be used, ignoring disabled state.
    fn chosen(&self) -> BTreeMap<&str, (&Source, Origin)> {
        let mut chosen = BTreeMap::new();
        for (id, source) in &self.bundled {
            if !source.removable || !self.state.removed.contains(id) {
                chosen.insert(id.as_str(), (source, Origin::Bundled));
            }
        }
        for (id, source) in &self.imported {
            chosen.insert(id.as_str(), (source, Origin::Imported));
        }
        chosen
    }

    fn removable(&self, id: &str) -> bool {
        match (self.bundled.get(id), self.unreadable.get(id)) {
            (Some(source), _) => source.removable,
            (None, Some(unreadable)) => unreadable.removable,
            (None, None) => true,
        }
    }

    /// Build the store of packs in use. Packs that can't be used are left out and get a problem
    /// in [`Self::list`].
    pub fn build_store(&mut self) -> PackStore {
        let (store, active, problems) = self.load(&self.chosen_sources(None));
        self.active = active;
        self.problems = problems;
        store
    }

    /// Incrementally synchronize an existing [`PackStore`] with the current pack selection,
    /// reusing already-loaded packs whose manifest hasn't changed instead of re-parsing every ZIP.
    pub fn sync_store(&mut self, store: &mut PackStore) {
        let sources = self.chosen_sources(None);
        let mut problems = BTreeMap::new();
        let mut newly_parsed: BTreeMap<String, Pack> = BTreeMap::new();
        let mut reused_ids: Vec<String> = Vec::new();

        for (&id, source) in &sources {
            if self.state.disabled.contains(id) && self.removable(id) {
                continue;
            }
            if store.get(id).is_some_and(|existing| same_content(&existing.manifest, &source.manifest)) {
                reused_ids.push(id.to_string());
                continue;
            }
            match Pack::from_zip(&source.bytes) {
                Ok(pack) if pack.manifest.id == id => {
                    newly_parsed.insert(id.to_string(), pack);
                }
                Ok(pack) => {
                    problems.insert(id.to_string(), format!("the file holds {}, not {id}", pack.manifest.id));
                }
                Err(e) => {
                    problems.insert(id.to_string(), e.to_string());
                }
            }
        }

        let mut candidates: BTreeMap<&str, &Pack> = BTreeMap::new();
        for id in &reused_ids {
            if let Some(pack) = store.get(id) {
                candidates.insert(id.as_str(), pack);
            }
        }
        for (id, pack) in &newly_parsed {
            candidates.insert(id.as_str(), pack);
        }

        // Drop packs whose required packs are missing, disabled or out of range, until stable.
        loop {
            let mut dropped: Vec<(String, String)> = Vec::new();
            for (&id, &pack) in &candidates {
                if let Some(problem) = self.requirement_problem(pack, &candidates) {
                    dropped.push((id.to_string(), problem));
                }
            }
            if dropped.is_empty() {
                break;
            }
            for (id, problem) in dropped {
                candidates.remove(id.as_str());
                problems.insert(id, problem);
            }
        }

        let active: BTreeSet<String> = candidates.keys().map(|id| (*id).to_string()).collect();
        drop(candidates);

        for id in store.pack_ids() {
            if !active.contains(&id) {
                store.remove(&id);
            }
        }
        for (id, pack) in newly_parsed {
            if active.contains(&id) {
                store.insert(pack);
            }
        }
        self.active = active;
        self.problems = problems;
    }

    fn chosen_sources<'a>(&'a self, extra: Option<&'a BTreeMap<String, Source>>) -> BTreeMap<&'a str, &'a Source> {
        let mut sources: BTreeMap<&'a str, &'a Source> =
            self.chosen().into_iter().map(|(id, (source, _))| (id, source)).collect();
        if let Some(extra) = extra {
            for (id, source) in extra {
                sources.insert(id.as_str(), source);
            }
        }
        sources
    }

    fn load(&self, sources: &BTreeMap<&str, &Source>) -> (PackStore, BTreeSet<String>, BTreeMap<String, String>) {
        let mut problems = BTreeMap::new();
        let mut packs: BTreeMap<String, Pack> = BTreeMap::new();
        for (&id, source) in sources {
            if self.state.disabled.contains(id) && self.removable(id) {
                continue;
            }
            match Pack::from_zip(&source.bytes) {
                Ok(pack) if pack.manifest.id == id => {
                    packs.insert(id.to_string(), pack);
                }
                Ok(pack) => {
                    problems.insert(id.to_string(), format!("the file holds {}, not {id}", pack.manifest.id));
                }
                Err(e) => {
                    problems.insert(id.to_string(), e.to_string());
                }
            }
        }
        // Drop packs whose required packs are missing, disabled or out of range, until stable.
        loop {
            let refs: BTreeMap<&str, &Pack> = packs.iter().map(|(k, v)| (k.as_str(), v)).collect();
            let mut dropped = Vec::new();
            for (&id, &pack) in &refs {
                if let Some(problem) = self.requirement_problem(pack, &refs) {
                    dropped.push((id.to_string(), problem));
                }
            }
            drop(refs);
            if dropped.is_empty() {
                break;
            }
            for (id, problem) in dropped {
                packs.remove(&id);
                problems.insert(id, problem);
            }
        }
        let mut store = PackStore::new();
        let mut active = BTreeSet::new();
        for (id, pack) in packs {
            active.insert(id);
            store.insert(pack);
        }
        (store, active, problems)
    }

    fn requirement_problem(&self, pack: &Pack, packs: &BTreeMap<&str, &Pack>) -> Option<String> {
        for requirement in &pack.manifest.requires {
            match packs.get(requirement.id.as_str()) {
                Some(found) if !version_matches(&requirement.version, &found.manifest.version) => {
                    return Some(format!(
                        "needs {} {}, but version {} is installed",
                        requirement.id, requirement.version, found.manifest.version
                    ))
                }
                Some(_) => {}
                None if requirement.optional => {}
                None if self.state.disabled.contains(&requirement.id) => {
                    return Some(format!("needs {}, which is switched off", requirement.id))
                }
                None => return Some(format!("needs {}, which isn't installed", requirement.id)),
            }
        }
        if let Payload::InputMethod(method) = &pack.payload {
            return method_problem(pack, method, packs);
        }
        None
    }

    /// Every installed, removed or imported pack, sorted by name.
    pub fn list(&self) -> Vec<ListedPack> {
        let mut out = Vec::new();
        for (id, source) in &self.bundled {
            let removed = source.removable && self.state.removed.contains(id);
            let shadowed = self.imported.contains_key(id);
            if shadowed && !removed {
                continue;
            }
            out.push(self.listed(source, Origin::Bundled, removed, false));
        }
        for (id, unreadable) in &self.unreadable {
            let removed = unreadable.removable && self.state.removed.contains(id);
            if self.imported.contains_key(id) && !removed {
                continue;
            }
            let disabled = unreadable.removable && self.state.disabled.contains(id);
            out.push(ListedPack {
                info: unreadable.info.clone(),
                origin: Origin::Bundled,
                removable: unreadable.removable,
                disabled,
                removed,
                replaces_bundled: false,
                active: false,
                problem: if removed || disabled { None } else { Some(unreadable.problem.clone()) },
            });
        }
        for (id, source) in &self.imported {
            out.push(self.listed(source, Origin::Imported, false, self.is_bundled(id)));
        }
        out.sort_by(|a, b| a.info.name.cmp(&b.info.name).then(a.info.id.cmp(&b.info.id)));
        out
    }

    fn listed(&self, source: &Source, origin: Origin, removed: bool, replaces_bundled: bool) -> ListedPack {
        let id = &source.manifest.id;
        let disabled = self.state.disabled.contains(id) && self.removable(id);
        ListedPack {
            info: info(&source.manifest),
            origin,
            removable: origin == Origin::Imported || source.removable,
            disabled,
            removed,
            replaces_bundled,
            active: !removed && self.active.contains(id),
            problem: if removed || disabled { None } else { self.problems.get(id).cloned() },
        }
    }

    /// Packs in use that need `id` (required or optional), e.g. to warn before switching it off.
    pub fn dependents(&self, id: &str) -> Vec<PackInfo> {
        let mut out: Vec<PackInfo> = self
            .chosen()
            .values()
            .filter(|(s, _)| s.manifest.requires.iter().any(|r| r.id == id))
            .filter(|(s, _)| !self.state.disabled.contains(&s.manifest.id))
            .map(|(s, _)| info(&s.manifest))
            .collect();
        out.sort_by(|a, b| a.name.cmp(&b.name));
        out
    }

    /// What removing `targets` takes with it: installed packs that require one of them, and added
    /// packs nothing else uses once those are gone.
    pub fn removal_plan(&self, targets: &[String]) -> RemovalPlan {
        let chosen = self.chosen();
        let required = |id: &str| -> BTreeSet<&str> {
            chosen.get(id).map_or_else(BTreeSet::new, |(s, _)| {
                s.manifest.requires.iter().filter(|r| !r.optional).map(|r| r.id.as_str()).collect()
            })
        };
        let uses = |id: &str| -> BTreeSet<&str> {
            chosen.get(id).map_or_else(BTreeSet::new, |(s, _)| s.manifest.requires.iter().map(|r| r.id.as_str()).collect())
        };
        let mut going: BTreeSet<&str> = targets.iter().filter_map(|t| chosen.get_key_value(t.as_str()).map(|(k, _)| *k)).collect();
        loop {
            let more: Vec<&str> = chosen
                .keys()
                .copied()
                .filter(|id| !going.contains(id))
                .filter(|id| required(id).iter().any(|r| going.contains(r)))
                .chain(chosen.iter().filter_map(|(id, (_, origin))| {
                    let used_by_going = going.iter().any(|g| uses(g).contains(id));
                    let used_by_staying = chosen.keys().any(|other| !going.contains(other) && other != id && uses(other).contains(id));
                    (*origin == Origin::Imported && !going.contains(id) && used_by_going && !used_by_staying).then_some(*id)
                }))
                .collect();
            if more.is_empty() {
                break;
            }
            going.extend(more);
        }
        let blocked_by = going
            .iter()
            .filter(|id| !self.imported.contains_key(**id) && !self.removable(id))
            .map(|id| id.to_string())
            .collect();
        let mut order = Vec::new();
        let mut remaining = going.clone();
        while !remaining.is_empty() {
            let mut next: Vec<&str> =
                remaining.iter().copied().filter(|id| !remaining.iter().any(|o| o != id && uses(o).contains(id))).collect();
            if next.is_empty() {
                next = remaining.iter().copied().collect();
            }
            for id in next {
                remaining.remove(id);
                order.push(id.to_string());
            }
        }
        RemovalPlan { order, blocked_by }
    }

    /// Switch a pack off or on. The packs every install keeps can't be switched off.
    pub fn set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), String> {
        self.try_set_disabled(id, disabled).map_err(Into::into)
    }

    /// Typed variant of [`Self::set_disabled`].
    pub fn try_set_disabled(&mut self, id: &str, disabled: bool) -> Result<(), PackManagerError> {
        if !self.chosen().contains_key(id) {
            return Err(PackManagerError::UnknownPack(id.to_string()));
        }
        if disabled && !self.removable(id) {
            return Err(PackManagerError::ProtectedPack(format!("{id} is part of the keyboard and can't be switched off")));
        }
        if disabled {
            self.state.disabled.insert(id.to_string());
        } else {
            self.state.disabled.remove(id);
        }
        Ok(())
    }

    /// Remove an imported pack (a bundled copy, if any, is used again) or hide a removable bundled
    /// pack until it is restored.
    pub fn remove(&mut self, id: &str) -> Result<Origin, String> {
        self.try_remove(id).map_err(Into::into)
    }

    /// Typed variant of [`Self::remove`].
    pub fn try_remove(&mut self, id: &str) -> Result<Origin, PackManagerError> {
        if !self.imported.contains_key(id) && !self.removable(id) {
            return Err(PackManagerError::ProtectedPack(format!("{id} is part of the keyboard and can't be removed")));
        }
        // Validate the proposed installed set before mutating files/state. Optional dictionaries
        // may disappear; required dependencies of an active method may not.
        let sources = self.chosen_sources(None);
        let mut remaining = sources.clone();
        remaining.remove(id);
        if self.imported.contains_key(id) {
            if let Some(bundled) = self.bundled.get(id).filter(|s| !s.removable || !self.state.removed.contains(id)) {
                remaining.insert(bundled.manifest.id.as_str(), bundled);
            }
        }
        let (_, before, _) = self.load(&sources);
        let (_, after, problems) = self.load(&remaining);
        if let Some(dependent) = before.difference(&after).find(|dependent| dependent.as_str() != id) {
            return Err(PackManagerError::RequiredByDependent {
                id: id.to_string(),
                dependent: dependent.clone(),
                problem: problems.get(dependent).cloned().unwrap_or_else(|| "unavailable".to_string()),
            });
        }
        if self.imported.remove(id).is_some() {
            if !self.is_bundled(id) {
                self.state.disabled.remove(id);
            }
            return Ok(Origin::Imported);
        }
        match self.is_bundled(id).then(|| self.removable(id)) {
            None => Err(PackManagerError::UnknownPack(id.to_string())),
            Some(false) => {
                Err(PackManagerError::ProtectedPack(format!("{id} is part of the keyboard and can't be removed")))
            }
            Some(true) => {
                self.state.removed.insert(id.to_string());
                self.state.disabled.remove(id);
                Ok(Origin::Bundled)
            }
        }
    }

    /// Bring back a removed bundled pack.
    pub fn restore(&mut self, id: &str) -> Result<(), String> {
        self.try_restore(id).map_err(Into::into)
    }

    /// Typed variant of [`Self::restore`].
    pub fn try_restore(&mut self, id: &str) -> Result<(), PackManagerError> {
        if !self.is_bundled(id) || !self.state.removed.remove(id) {
            return Err(PackManagerError::NotRemoved(id.to_string()));
        }
        Ok(())
    }

    fn incoming(&self, bytes: &[u8]) -> Result<Vec<(Pack, Vec<u8>)>, PackManagerError> {
        let files = split_packs(bytes)?;
        let mut packs: Vec<(Pack, Vec<u8>)> = Vec::new();
        for file in files {
            let pack = Pack::from_zip(&file)?;
            if matches!(pack.kind(), ResourceKind::SpeechToText | ResourceKind::Translation) {
                // Models stay out of the typing store: it would hold their bytes in memory.
                return Err(PackManagerError::UnsupportedKind {
                    name: pack.manifest.name.clone(),
                    kind: pack.kind(),
                });
            }
            if packs.iter().any(|(p, _)| p.manifest.id == pack.manifest.id) {
                return Err(PackManagerError::DuplicateImportId(pack.manifest.id.clone()));
            }
            packs.push((pack, file));
        }
        if self.imported.len() + packs.len() > MAX_IMPORTED {
            return Err(PackManagerError::TooManyImports(MAX_IMPORTED));
        }
        Ok(packs)
    }

    fn plan_import_incoming(&self, incoming: &[(Pack, Vec<u8>)]) -> Result<ImportPlan, PackManagerError> {
        let chosen = self.chosen();
        let mut planned = Vec::new();
        for (pack, file) in incoming {
            let id = &pack.manifest.id;
            let info = pack.info();
            let current = chosen.get(id.as_str()).map(|(s, _)| *s).or_else(|| self.bundled.get(id));
            let (status, replaces) = match current {
                None => (ImportStatus::New, None),
                Some(existing) if existing.manifest.kind != pack.manifest.kind => {
                    return Err(PackManagerError::KindMismatch { id: id.clone() });
                }
                Some(existing) => match compare_versions(&pack.manifest.version, &existing.manifest.version) {
                    std::cmp::Ordering::Less => {
                        return Err(PackManagerError::Downgrade {
                            name: existing.manifest.name.clone(),
                            installed: existing.manifest.version.clone(),
                        });
                    }
                    std::cmp::Ordering::Greater => (ImportStatus::Upgrade, Some(existing.manifest.version.clone())),
                    std::cmp::Ordering::Equal if same_content(&existing.manifest, &pack.manifest) || sha256_hex(&existing.bytes) == sha256_hex(file) => {
                        (ImportStatus::Same, None)
                    }
                    std::cmp::Ordering::Equal => (ImportStatus::Replace, Some(existing.manifest.version.clone())),
                },
            };
            planned.push(PlannedPack { info, status, replaces });
        }
        // Would the incoming packs load next to what is installed?
        let extra: BTreeMap<String, Source> = incoming
            .iter()
            .map(|(pack, file)| (pack.manifest.id.clone(), Source { bytes: file.clone(), manifest: pack.manifest.clone(), removable: true }))
            .collect();
        let (_, _, problems) = self.load(&self.chosen_sources(Some(&extra)));
        for (pack, _) in incoming {
            if let Some(problem) = problems.get(&pack.manifest.id) {
                if !self.state.disabled.contains(&pack.manifest.id) {
                    return Err(PackManagerError::UnusablePack {
                        name: pack.manifest.name.clone(),
                        problem: problem.clone(),
                    });
                }
            }
        }
        let needs_confirmation = planned.iter().any(|p| matches!(p.status, ImportStatus::Upgrade | ImportStatus::Replace));
        Ok(ImportPlan { packs: planned, needs_confirmation })
    }

    /// What importing a file (one pack, or a ZIP of packs) would do, or why it is refused:
    /// unreadable or changed files (SHA-256), unsupported kinds, a pack id used by another kind, a
    /// downgrade, a required pack that is neither in the file nor installed, or an input method
    /// whose parts don't fit together.
    pub fn plan_import(&self, bytes: &[u8]) -> Result<ImportPlan, String> {
        self.try_plan_import(bytes).map_err(Into::into)
    }

    /// Typed variant of [`Self::plan_import`].
    pub fn try_plan_import(&self, bytes: &[u8]) -> Result<ImportPlan, PackManagerError> {
        let incoming = self.incoming(bytes)?;
        self.plan_import_incoming(&incoming)
    }

    /// Import a file after [`Self::plan_import`] (and the user's confirmation when it asked for
    /// one). Returns the ids to save with [`Self::imported_bytes`].
    pub fn import(&mut self, bytes: &[u8], confirmed: bool) -> Result<Vec<String>, String> {
        self.try_import(bytes, confirmed).map_err(Into::into)
    }

    /// Typed variant of [`Self::import`].
    pub fn try_import(&mut self, bytes: &[u8], confirmed: bool) -> Result<Vec<String>, PackManagerError> {
        let incoming = self.incoming(bytes)?;
        let plan = self.plan_import_incoming(&incoming)?;
        if plan.needs_confirmation && !confirmed {
            return Err(PackManagerError::ConfirmationRequired);
        }
        let mut ids = Vec::new();
        for (pack, file) in incoming {
            let id = pack.manifest.id.clone();
            let status = plan.packs.iter().find(|p| p.info.id == id).map(|p| p.status);
            if status == Some(ImportStatus::Same) {
                continue;
            }
            self.imported.insert(id.clone(), Source { bytes: file, manifest: pack.manifest, removable: true });
            ids.push(id);
        }
        Ok(ids)
    }
}

fn info(manifest: &Manifest) -> PackInfo {
    let mut requires: Vec<&unsigned_resource_format::Requirement> = manifest.requires.iter().collect();
    requires.sort_by_key(|r| r.optional);
    PackInfo {
        id: manifest.id.clone(),
        kind: manifest.kind,
        version: manifest.version.clone(),
        name: manifest.name.clone(),
        language: manifest.language.clone(),
        script: manifest.script.clone(),
        dependencies: requires.into_iter().map(|r| r.id.clone()).collect(),
    }
}

/// Same manifest (which lists every payload file's SHA-256) means same content, however the ZIP
/// was compressed.
fn same_content(a: &Manifest, b: &Manifest) -> bool {
    a == b
}

fn same_language(a: &Manifest, b: &Manifest) -> bool {
    let primary = |m: &Manifest| m.language.as_deref().map(|l| l.split('-').next().unwrap_or(l).to_ascii_lowercase());
    primary(a) == primary(b) && a.script.as_deref().map(str::to_ascii_lowercase) == b.script.as_deref().map(str::to_ascii_lowercase)
}

/// Whether an input method's parts fit together (the checks Android used to do alone).
fn method_problem(pack: &Pack, method: &unsigned_resource_format::InputMethod, packs: &BTreeMap<&str, &Pack>) -> Option<String> {
    let layout = match packs.get(method.layout.as_str()) {
        Some(p) if p.kind() == ResourceKind::KeyboardLayout => p,
        Some(_) => return Some(format!("{} isn't a keyboard layout", method.layout)),
        None => return Some(format!("needs the layout {}", method.layout)),
    };
    let Payload::KeyboardLayout(projection) = &layout.payload else {
        return Some(format!("{} isn't a keyboard layout", method.layout));
    };
    if projection.role != unsigned_resource_format::LayoutRole::Letters {
        return Some(format!("{} is a {:?} layout, not a letters layout", method.layout, projection.role));
    }
    match method.transliteration.as_deref() {
        Some(id) => {
            if projection.input == LayoutInput::Direct {
                return Some("a native-script layout can't use a transliteration scheme".into());
            }
            match packs.get(id) {
                Some(scheme) if scheme.kind() == ResourceKind::Transliteration => {
                    if !same_language(&scheme.manifest, &pack.manifest) {
                        return Some(format!("the scheme {id} is for another language or script"));
                    }
                }
                Some(_) => return Some(format!("{id} isn't a transliteration scheme")),
                None => return Some(format!("needs the scheme {id}")),
            }
        }
        None => match projection.input {
            LayoutInput::Direct => {
                if layout.manifest.language.is_some() && !same_language(&layout.manifest, &pack.manifest) {
                    return Some(format!("the layout {} is for another language or script", method.layout));
                }
            }
            LayoutInput::Latin if !pack.manifest.script.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("Latn")) => {
                return Some("a Latin layout without a scheme must type Latin script".into())
            }
            LayoutInput::Latin => {}
        },
    }
    if let Some(id) = method.dictionary.as_deref() {
        match packs.get(id) {
            Some(d) if d.kind() == ResourceKind::Dictionary && !same_language(&d.manifest, &pack.manifest) => {
                return Some(format!("the word list {id} is for another language or script"))
            }
            Some(d) if d.kind() != ResourceKind::Dictionary => return Some(format!("{id} isn't a word list")),
            _ => {}
        }
    }
    // Other languages' lists are fine, other scripts are not.
    let script = |m: &Manifest| m.script.as_deref().map(str::to_ascii_lowercase);
    for id in &method.secondary_dictionaries {
        match packs.get(id.as_str()) {
            Some(d) if d.kind() != ResourceKind::Dictionary => return Some(format!("{id} isn't a word list")),
            Some(d) if script(&d.manifest) != script(&pack.manifest) => {
                return Some(format!("the secondary word list {id} is in another script"))
            }
            _ => {}
        }
    }
    None
}

#[cfg(test)]
#[path = "manager_tests.rs"]
mod tests;
