//! Newer versions, from George's releases on GitHub. What's there is described in one
//! signed file, `update.json`, and nothing is believed that isn't signed with the key its
//! releases are made with: not the version, the address or the sum of what's fetched.
//! It's fetched quietly and waits for the user to restart into it: see `update.rs`.

use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD, Engine as _};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::detect::data_dir;

const WHERE: &str = "https://github.com/yoni2528/george/releases/latest/download/update.json";
/// The other half of it is with whoever makes the releases.
const KEY: &str = "eAfsyA0UhuuxOc6qmO+Megbrv0djS6TutD7KQ4LoDnQ=";
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
/// This computer's kind, as the file names it.
const KIND: &str = if cfg!(target_os = "macos") {
    if cfg!(target_arch = "aarch64") { "mac-arm64" } else { "mac-x64" }
} else if cfg!(target_arch = "aarch64") {
    "windows-arm64"
} else {
    "windows-x64"
};

#[derive(Clone, Deserialize, Serialize)]
pub struct File {
    url: String,
    sha256: String,
    /// Who signed the app, as macOS puts it. One signed by someone else can't take its place.
    #[serde(default)]
    signer: String,
}

#[derive(Clone, Deserialize, Serialize)]
pub struct Phone {
    pub name: String,
    pub code: u32,
    pub url: String,
}

#[derive(Clone, Deserialize, Serialize)]
pub struct Release {
    pub version: String,
    #[serde(default)]
    pub notes: String,
    files: std::collections::HashMap<String, File>,
    pub android: Option<Phone>,
}

impl Release {
    fn file(&self) -> Option<&File> {
        self.files.get(KIND)
    }
}

/// What the signed file says, if it's signed as it should be.
fn opened(text: &str, key: &str) -> Option<Release> {
    let sealed: Value = serde_json::from_str(text).ok()?;
    let (said, by) = (sealed["release"].as_str()?, STANDARD.decode(sealed["signature"].as_str()?).ok()?);
    let key = STANDARD.decode(key).ok()?;
    aws_lc_rs::signature::UnparsedPublicKey::new(&aws_lc_rs::signature::ED25519, key).verify(said.as_bytes(), &by).ok()?;
    serde_json::from_str(said).ok()
}

fn newer(a: &str, b: &str) -> bool {
    let parts = |v: &str| v.split('.').map(|p| p.parse().unwrap_or(0)).collect::<Vec<u64>>();
    parts(a) > parts(b)
}

fn folder() -> PathBuf {
    data_dir().join("update")
}
/// What was fetched: an app on the Mac, an installer on Windows.
fn fetched() -> PathBuf {
    folder().join(if cfg!(windows) { "George-setup.exe" } else { "George.app" })
}
/// The signed file it came with, kept beside it.
fn beside() -> PathBuf {
    folder().join("update.json")
}

/// The release waiting to be restarted into, if it's one that was fetched.
pub fn waiting() -> Option<Release> {
    let release = opened(&std::fs::read_to_string(beside()).ok()?, KEY)?;
    fetched().exists().then_some(release)
}

/// Of no use any more: the version it was is this one, or an older one.
pub fn tidy() {
    if waiting().is_some_and(|r| !newer(&r.version, VERSION)) {
        forget();
    }
}

fn forget() {
    let _ = std::fs::remove_file(beside());
    let _ = std::fs::remove_dir_all(fetched());
    let _ = std::fs::remove_file(fetched());
}

/// The phone app's newest version, for the phones that connect.
pub fn for_phones() -> Option<Phone> {
    PHONE.lock().ok()?.clone()
}
static PHONE: std::sync::Mutex<Option<Phone>> = std::sync::Mutex::new(None);

#[derive(Serialize)]
pub struct Found {
    /// The newest there is, which may be this one.
    version: String,
    /// It's here, and waits for a restart.
    ready: bool,
    /// Why a newer one can't be put in place of this one; empty when it can.
    cannot: String,
}

static BUSY: AtomicBool = AtomicBool::new(false);

/// Look for a newer version, and fetch it if there is one.
#[tauri::command]
pub async fn update_check() -> Result<Found, String> {
    if BUSY.swap(true, SeqCst) {
        return Err("It's already looking.".into());
    }
    let found = check().await;
    BUSY.store(false, SeqCst);
    match &found {
        Err(e) => crate::note(&format!("update: {e}")),
        Ok(f) if f.version != VERSION => crate::note(&format!("update: {} is out, ready={} {}", f.version, f.ready, f.cannot)),
        Ok(_) => {}
    }
    found
}

async fn check() -> Result<Found, String> {
    let client = reqwest::Client::builder().connect_timeout(Duration::from_secs(15)).user_agent("George").build().map_err(|e| e.to_string())?;
    // Another place can be named for trying it out. It's signed or it's nothing, there too.
    let from = std::env::var("GEORGE_UPDATE_URL").unwrap_or(WHERE.into());
    let answer = client.get(from).timeout(Duration::from_secs(30)).send().await.map_err(|_| "Couldn't reach GitHub. Check the internet connection.".to_string())?;
    if answer.status().as_u16() == 404 {
        return Err("There are no releases to update to yet.".into());
    }
    if !answer.status().is_success() {
        return Err(format!("GitHub answered {}.", answer.status().as_u16()));
    }
    let text = answer.text().await.map_err(|_| "The answer from GitHub was cut off.".to_string())?;
    let release = opened(&text, KEY).ok_or("What GitHub has isn't signed as George's releases are, so it was left alone.")?;
    if let Ok(mut phone) = PHONE.lock() {
        phone.clone_from(&release.android);
    }
    crate::phone::tell_of_newer();
    let found = |ready: bool, cannot: &str| Found { version: release.version.clone(), ready, cannot: cannot.into() };
    if !newer(&release.version, VERSION) {
        return Ok(found(false, ""));
    }
    if waiting().is_some_and(|w| w.version == release.version) {
        return Ok(found(true, ""));
    }
    // A build put there by `stage.sh` is the maker's own, and stays.
    if fetched().exists() && !beside().exists() {
        return Ok(found(false, "a build of your own is waiting"));
    }
    let Some(file) = release.file() else { return Ok(found(false, "there's none for this kind of computer")) };
    if !crate::update::can_take(&file.signer) {
        return Ok(found(false, "this George was signed by someone else. Download the new one from its releases page"));
    }
    forget();
    std::fs::create_dir_all(folder()).map_err(|e| e.to_string())?;
    let packed = folder().join("fetching");
    fetch(&client, file, &packed).await?;
    let (signer, to) = (file.signer.clone(), fetched());
    tauri::async_runtime::spawn_blocking(move || crate::update::unpack(&packed, &to, &signer)).await.map_err(|e| e.to_string())??;
    // Last: what's there counts only once this is.
    std::fs::write(beside(), text).map_err(|e| e.to_string())?;
    Ok(found(true, ""))
}

async fn fetch(client: &reqwest::Client, file: &File, to: &std::path::Path) -> Result<(), String> {
    const CUT: &str = "The download was cut off. It will be tried again later.";
    let mut answer = client.get(&file.url).send().await.map_err(|_| CUT.to_string())?;
    if !answer.status().is_success() {
        return Err(format!("GitHub answered {} for the new version.", answer.status().as_u16()));
    }
    let mut out = std::fs::File::create(to).map_err(|e| e.to_string())?;
    let mut hash = Sha256::new();
    loop {
        match tokio::time::timeout(Duration::from_secs(60), answer.chunk()).await {
            Ok(Ok(Some(chunk))) => {
                hash.update(&chunk);
                out.write_all(&chunk).map_err(|e| e.to_string())?;
            }
            Ok(Ok(None)) => break,
            _ => return Err(CUT.into()),
        }
    }
    if hex(&hash.finalize()) != file.sha256 {
        let _ = std::fs::remove_file(to);
        return Err("The new version that came isn't the one that was released, so it was thrown away.".into());
    }
    Ok(())
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Checked again right before it's run: it has been lying in a folder other programs can
/// write to.
#[cfg(windows)]
pub fn still_whole() -> bool {
    let Some(release) = waiting() else { return false };
    let Some(file) = release.file() else { return false };
    std::fs::read(fetched()).is_ok_and(|bytes| hex(&Sha256::digest(&bytes)) == file.sha256) && newer(&release.version, VERSION)
}

#[cfg(windows)]
pub fn installer() -> PathBuf {
    fetched()
}

#[tauri::command]
pub fn version() -> &'static str {
    VERSION
}

#[cfg(test)]
mod tests {
    use super::*;
    use aws_lc_rs::signature::{Ed25519KeyPair, KeyPair};

    fn sealed(pair: &Ed25519KeyPair, said: &str) -> String {
        serde_json::json!({ "release": said, "signature": STANDARD.encode(pair.sign(said.as_bytes())) }).to_string()
    }

    #[test]
    fn only_what_is_signed_is_believed() {
        let pair = Ed25519KeyPair::generate().unwrap();
        let key = STANDARD.encode(pair.public_key().as_ref());
        let said = r#"{"version":"9.0.0","notes":"New","files":{},"android":null}"#;
        assert_eq!(opened(&sealed(&pair, said), &key).unwrap().version, "9.0.0");
        // Changed after it was signed, signed by another, or not at all.
        assert!(opened(&sealed(&pair, said).replace("9.0.0", "9.0.1"), &key).is_none());
        assert!(opened(&sealed(&Ed25519KeyPair::generate().unwrap(), said), &key).is_none());
        assert!(opened(said, &key).is_none());
        assert!(opened(&sealed(&pair, said), KEY).is_none());
    }

    #[test]
    fn versions_are_compared_as_numbers() {
        assert!(newer("0.10.0", "0.9.9") && newer("1.0.0", "0.99.0") && newer("0.1.3", "0.1.2"));
        assert!(!newer("0.1.2", "0.1.2") && !newer("0.1.2", "0.1.10") && !newer("", "0.1.0"));
    }
}
