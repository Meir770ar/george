//! Restart into a new version. `scripts/stage.sh` leaves a build waiting in George's
//! data folder; the app offers it, and a small script swaps it in once this process
//! is gone and opens it again. Chats live on disk, so nothing is lost on the way.

use std::path::PathBuf;
use std::process::{Command, Stdio};

use tauri::AppHandle;

use crate::detect::data_dir;

/// Waits for the app to end, swaps in the staged build (putting the old one back if
/// that fails), and opens whichever is there. Args: pid, staged app, installed app.
/// It swaps what's inside the bundle rather than the bundle: the .app is the user's,
/// but the folder it sits in may not be writable. How it went goes to update.log.
const SWAP_SCRIPT: &str = r#"
pid=$1; staged=$2; app=$3
exec >>"$(dirname "$staged")/../update.log" 2>&1
echo "== $(date) updating $app"
while kill -0 "$pid" 2>/dev/null; do sleep 0.2; done
sleep 0.5
new="$app/.Contents.new"; old="$app/.Contents.old"
rm -rf "$new" "$old"
if ditto "$staged/Contents" "$new" && mv "$app/Contents" "$old"; then
  if mv "$new" "$app/Contents"; then rm -rf "$old" "$staged" "$(dirname "$staged")/update.json"; echo "updated"; else mv "$old" "$app/Contents"; echo "put back the old one"; fi
else
  echo "could not copy the new version in"
fi
rm -rf "$new"
touch "$app"
open "$app"
"#;

fn staged_app() -> PathBuf {
    data_dir().join("update/George.app")
}

/// The .app this process runs from.
fn running_app() -> Result<PathBuf, String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    exe.ancestors()
        .find(|p| p.extension().is_some_and(|e| e == "app"))
        .map(PathBuf::from)
        .ok_or_else(|| "George isn't running from an app bundle.".to_string())
}

/// A new version is waiting. Dev builds reload themselves, and never ask.
pub fn is_waiting() -> bool {
    !cfg!(debug_assertions) && staged_app().join("Contents/Info.plist").exists()
}

/// Who signed an app, as a rule that only their apps meet. None for one that's unsigned
/// or signed for this Mac alone, where each build is its own.
fn signer(app: &std::path::Path) -> Option<String> {
    let out = Command::new("/usr/bin/codesign").args(["-d", "-r-"]).arg(app).output().ok()?;
    let rule = String::from_utf8_lossy(&out.stdout).lines().find_map(|l| l.split_once("=> ").map(|(_, r)| r.trim().to_string()))?;
    (!rule.contains("cdhash")).then_some(rule)
}

/// The waiting build has to come from whoever made this one: the folder it waits in can
/// be written to by other programs, and what's installed from it can use the microphone,
/// the screen and the keyboard.
fn same_maker(staged: &std::path::Path, installed: &std::path::Path) -> Result<(), String> {
    let Some(ours) = signer(installed) else { return Ok(()) };
    let whole = Command::new("/usr/bin/codesign").args(["--verify", "--deep", "--strict"]).arg(staged).status().is_ok_and(|s| s.success());
    if whole && signer(staged).as_deref() == Some(ours.as_str()) {
        return Ok(());
    }
    Err("The waiting update isn't signed by whoever made this George, so it wasn't installed.".into())
}

/// Whether an app signed like that could take this one's place. One that's signed for this
/// Mac alone, as a build without a certificate is, takes any release.
pub fn can_take(signer_of_new: &str) -> bool {
    running_app().ok().and_then(|app| signer(&app)).is_none_or(|ours| ours == signer_of_new)
}

/// Out of its archive, and signed as it was said to be.
pub fn unpack(packed: &std::path::Path, to: &std::path::Path, by: &str) -> Result<(), String> {
    let folder = packed.with_extension("new");
    let _ = std::fs::remove_dir_all(&folder);
    std::fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
    let app = folder.join("George.app");
    let out = Command::new("/usr/bin/tar").arg("-xzf").arg(packed).arg("-C").arg(&folder).status().is_ok_and(|s| s.success());
    let whole = out && Command::new("/usr/bin/codesign").args(["--verify", "--deep", "--strict"]).arg(&app).status().is_ok_and(|s| s.success());
    let moved = if whole && signer(&app).as_deref() == Some(by) {
        let _ = std::fs::remove_dir_all(to);
        std::fs::rename(&app, to).map_err(|e| e.to_string())
    } else {
        Err("The new version that came isn't signed as it should be, so it was thrown away.".into())
    };
    let _ = std::fs::remove_dir_all(&folder);
    let _ = std::fs::remove_file(packed);
    moved
}

/// Hand over to the swap script and quit; it brings the new version up.
#[tauri::command]
pub fn update_restart(app: AppHandle) -> Result<(), String> {
    let installed = running_app()?;
    same_maker(&staged_app(), &installed)?;
    let mut swap = Command::new("/bin/sh");
    swap.args(["-c", SWAP_SCRIPT, "swap"])
        .arg(std::process::id().to_string())
        .arg(staged_app())
        .arg(&installed)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    {
        // Its own group, so it outlives the app it's waiting on.
        use std::os::unix::process::CommandExt;
        swap.process_group(0);
    }
    swap.spawn().map_err(|e| e.to_string())?;
    app.exit(0);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Fetches a release and puts it in place of an app, as a restart would, without opening
    /// it. `TRY_HOME` is an empty folder and `TRY_APP` the older app:
    /// `GEORGE_UPDATE_URL=… TRY_HOME=… TRY_APP=… cargo test -- --ignored --nocapture an_app_is_replaced`
    #[test]
    #[ignore]
    fn an_app_is_replaced_by_a_release() {
        let (home, app) = (std::env::var("TRY_HOME").unwrap(), PathBuf::from(std::env::var("TRY_APP").unwrap()));
        std::env::set_var("HOME", &home);
        std::fs::create_dir_all(data_dir()).unwrap();
        let before = signer(&app).expect("signed with a certificate");
        let found = tauri::async_runtime::block_on(crate::release::update_check()).unwrap();
        println!("{}", serde_json::to_string(&found).unwrap());
        assert!(crate::release::waiting().is_some());
        same_maker(&staged_app(), &app).unwrap();
        let bin = PathBuf::from(&home).join("bin");
        std::fs::create_dir_all(&bin).unwrap();
        std::fs::write(bin.join("open"), "#!/bin/sh\necho \"would open $1\"\n").unwrap();
        crate::sys::set_mode(&bin.join("open"), 0o755).unwrap();
        let path = format!("{}:/usr/bin:/bin", bin.display());
        assert!(Command::new("/bin/sh").args(["-c", SWAP_SCRIPT, "swap", "999999"]).arg(staged_app()).arg(&app).env("PATH", path).status().unwrap().success());
        println!("{}", std::fs::read_to_string(data_dir().join("update.log")).unwrap());
        // The same signature: what the user allowed it stays allowed.
        assert_eq!(signer(&app).unwrap(), before);
        assert!(!staged_app().exists() && crate::release::waiting().is_none());
        assert!(Command::new("/usr/bin/codesign").args(["--verify", "--deep", "--strict"]).arg(&app).status().unwrap().success());
    }
}
