mod candidates;
pub mod gesture;
mod gesture_readings;
pub mod clipboard;
mod correction;
pub mod authoring;
pub mod dictionary;
mod engine;
mod direct;
pub mod latin;
pub mod emoji;
mod manager;
mod store;
mod spelling;
pub mod text;
pub mod translation;
mod transliterator;
mod types;
pub mod unicode;

pub use candidates::{Candidate, CandidateKind, CandidateModel};
pub use dictionary::Dictionary;
pub use engine::{Engine, EngineError};
pub use manager::{
    ImportPlan, ImportStatus, ListedPack, Origin, PackManager, PackManagerError, PackState,
    PackStatus, PlannedPack,
};
pub use store::PackStore;
pub use transliterator::{transliterate, Transliterator};
pub use types::{CharCategory, Exceptions, MatchResult, TransliterationSchema};
pub use unsigned_resource_format as format;
pub use unsigned_resource_format::{Pack, PackInfo, ResourceKind};

#[cfg(test)]
pub(crate) mod testing;
