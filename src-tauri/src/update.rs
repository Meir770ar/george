//! Restart into a new version that's waiting: one that was fetched (see `release.rs`), or on
//! the Mac one that `scripts/stage.sh` built.

#[cfg(target_os = "macos")]
#[path = "update_mac.rs"]
mod os;

#[cfg(windows)]
mod os {
    use std::path::Path;

    use tauri::AppHandle;

    use crate::release;

    pub fn can_take(_signer: &str) -> bool {
        true
    }

    /// It's the installer itself.
    pub fn unpack(packed: &Path, to: &Path, _signer: &str) -> Result<(), String> {
        std::fs::rename(packed, to).map_err(|e| e.to_string())
    }

    pub fn is_waiting() -> bool {
        !cfg!(debug_assertions) && release::waiting().is_some()
    }

    /// The installer waits for George to be gone, shows how far along it is, and opens the
    /// new one.
    #[tauri::command]
    pub fn update_restart(app: AppHandle) -> Result<(), String> {
        if !release::still_whole() {
            return Err("The update that was fetched has changed since, so it wasn't installed.".into());
        }
        crate::sys::command(release::installer()).args(["/P", "/R", "/UPDATE"]).spawn().map_err(|e| e.to_string())?;
        app.exit(0);
        Ok(())
    }
}

pub use os::*;

#[derive(serde::Serialize)]
pub struct Waiting {
    /// Empty for a build of the user's own.
    version: String,
    notes: String,
}

/// What a restart would bring, if anything is waiting.
#[tauri::command]
pub fn update_ready() -> Option<Waiting> {
    if !is_waiting() {
        return None;
    }
    let release = crate::release::waiting();
    Some(release.map_or(Waiting { version: String::new(), notes: String::new() }, |r| Waiting { version: r.version, notes: r.notes }))
}
