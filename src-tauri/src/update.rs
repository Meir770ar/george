//! Restart into a new version that's waiting. Only the Mac has this so far; on Windows a
//! new version comes with its installer.

#[cfg(target_os = "macos")]
#[path = "update_mac.rs"]
mod os;

#[cfg(windows)]
mod os {
    #[tauri::command]
    pub fn update_ready() -> bool {
        false
    }

    #[tauri::command]
    pub fn update_restart() -> Result<(), String> {
        Err("Run the new installer to update George.".into())
    }
}

pub use os::*;
