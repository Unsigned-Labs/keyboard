pub mod candidates;
pub mod clipboard;
mod correction;
pub mod dictionary;
pub mod emoji;
pub mod kaomoji;
pub mod resources;
pub mod schemas;
pub mod text;
pub mod transliterator;
pub mod types;

pub use candidates::{Candidate, CandidateKind, CandidateModel};
pub use dictionary::Dictionary;
pub use resources::{load_transliteration_module, Pack, PackInfo, PackStore};
pub use schemas::{assamese_schema, bangla_schema, hindi_schema};
pub use transliterator::{transliterate, Transliterator};
pub use types::{CharCategory, Exceptions, MatchResult, TransliterationSchema};
