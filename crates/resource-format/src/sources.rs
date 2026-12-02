//! Where the pack sources live. They are not in the app repository: one directory outside git,
//! named by the environment variable [`ENV`], holds `default/` (the packs every app build bundles,
//! with `catalog.json`) and `extras/` (optional packs no default build includes). packtool's
//! default source and the tests that need real packs resolve it here, so every build reads the
//! same setting and fails with the same message when it is missing.

use std::path::PathBuf;

/// The one setting: the pack sources directory.
pub const ENV: &str = "UNSIGNED_PACK_SOURCES";

/// `$UNSIGNED_PACK_SOURCES`, checked to contain `default/catalog.json`.
pub fn root() -> Result<PathBuf, String> {
    let value = std::env::var_os(ENV).filter(|v| !v.is_empty()).ok_or_else(|| {
        format!("{ENV} is not set: set it to the pack sources directory (the one containing default/catalog.json); see docs/packs.md")
    })?;
    let root = PathBuf::from(value);
    if !root.join("default").join("catalog.json").is_file() {
        return Err(format!(
            "{ENV}={} has no default/catalog.json: set it to the pack sources directory; see docs/packs.md",
            root.display()
        ));
    }
    Ok(root)
}

/// The packs every app build bundles (`$UNSIGNED_PACK_SOURCES/default`).
pub fn default_packs() -> Result<PathBuf, String> {
    Ok(root()?.join("default"))
}

/// Optional packs outside every default build (`$UNSIGNED_PACK_SOURCES/extras`).
pub fn extra_packs() -> Result<PathBuf, String> {
    let extras = root()?.join("extras");
    if !extras.is_dir() {
        return Err(format!("{ENV}={} has no extras/ directory; see docs/packs.md", extras.parent().unwrap().display()));
    }
    Ok(extras)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One test owns the variable: tests run in parallel and the environment is process-wide.
    #[test]
    fn missing_or_wrong_directories_name_the_setting() {
        let dir = std::env::temp_dir().join(format!("pack-sources-test-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("default")).unwrap();

        std::env::remove_var(ENV);
        assert_eq!(
            default_packs().unwrap_err(),
            "UNSIGNED_PACK_SOURCES is not set: set it to the pack sources directory (the one containing default/catalog.json); see docs/packs.md"
        );
        std::env::set_var(ENV, "");
        assert!(root().unwrap_err().starts_with("UNSIGNED_PACK_SOURCES is not set"));

        std::env::set_var(ENV, &dir);
        assert_eq!(
            root().unwrap_err(),
            format!("UNSIGNED_PACK_SOURCES={} has no default/catalog.json: set it to the pack sources directory; see docs/packs.md", dir.display())
        );

        std::fs::write(dir.join("default/catalog.json"), "{}").unwrap();
        assert_eq!(default_packs().unwrap(), dir.join("default"));
        assert_eq!(extra_packs().unwrap_err(), format!("UNSIGNED_PACK_SOURCES={} has no extras/ directory; see docs/packs.md", dir.display()));
        std::fs::create_dir(dir.join("extras")).unwrap();
        assert_eq!(extra_packs().unwrap(), dir.join("extras"));

        std::env::remove_var(ENV);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
