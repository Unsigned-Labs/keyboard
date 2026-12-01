pub mod candidates;
pub mod gesture;
mod gesture_readings;
pub mod clipboard;
mod correction;
pub mod authoring;
pub mod dictionary;
pub mod engine;
pub mod direct;
pub mod latin;
pub mod emoji;
pub mod manager;
pub mod store;
mod spelling;
pub mod text;
pub mod translation;
pub mod transliterator;
pub mod types;
pub mod unicode;

pub use candidates::{Candidate, CandidateKind, CandidateModel};
pub use dictionary::Dictionary;
pub use engine::Engine;
pub use manager::{ImportPlan, ImportStatus, ListedPack, Origin, PackManager, PackState};
pub use store::PackStore;
pub use transliterator::{transliterate, Transliterator};
pub use types::{CharCategory, Exceptions, MatchResult, TransliterationSchema};
pub use unsigned_resource_format as format;
pub use unsigned_resource_format::{Pack, PackInfo, ResourceKind};

#[cfg(test)]
pub(crate) mod testing;
