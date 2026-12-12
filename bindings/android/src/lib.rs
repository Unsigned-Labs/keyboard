//! JNI bindings for `in.unsigned.keyboard.Engine`.
//!
//! One core [`transliterator::Engine`] per process (the keyboard service and the settings screen
//! share it): the app hands it the bundled pack ZIPs from assets, the imported ZIPs and state.json
//! from its files, and saves what it returns. Every rule about packs lives in the core.

mod catalog;
mod clipboard;
mod emoji;
mod jni_helpers;
mod packs;
mod personal;
mod text;
mod translate;

use std::sync::{OnceLock, RwLock, RwLockReadGuard, RwLockWriteGuard};

use transliterator::Engine;

use crate::personal::PersonalCandidates;

#[derive(Default)]
pub(crate) struct EngineState {
    pub(crate) engine: Engine,
    pub(crate) personal: Option<PersonalCandidates>,
}

fn state_lock() -> &'static RwLock<EngineState> {
    static STATE: OnceLock<RwLock<EngineState>> = OnceLock::new();
    STATE.get_or_init(|| {
        RwLock::new(EngineState {
            engine: Engine::new(),
            personal: None,
        })
    })
}

pub(crate) fn read_state() -> RwLockReadGuard<'static, EngineState> {
    state_lock()
        .read()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

pub(crate) fn write_state() -> RwLockWriteGuard<'static, EngineState> {
    state_lock()
        .write()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}
