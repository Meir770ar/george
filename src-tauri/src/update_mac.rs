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
  if mv "$new" "$app/Contents"; then rm -rf "$old" "$staged"; echo "updated"; else mv "$old" "$app/Contents"; echo "put back the old one"; fi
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
#[tauri::command]
pub fn update_ready() -> bool {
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
