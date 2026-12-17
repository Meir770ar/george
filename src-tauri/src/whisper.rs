//! Local speech-to-text: the Whisper models George can download, and the whisper.cpp
//! server it runs on this Mac to transcribe with them.

use std::io::Write;
use std::path::PathBuf;
use std::process::{Child, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde::Serialize;
use tauri::ipc::Channel;
use tauri::{AppHandle, Manager};

use crate::detect::{data_dir, find_tool};

/// George's own port, so it never collides with another Whisper server on the machine.
pub const SERVER: &str = "http://127.0.0.1:2033";
const PORT: &str = "2033";

pub struct Model {
    pub id: &'static str,
    pub name: &'static str,
    pub note: &'static str,
    pub url: &'static str,
    pub bytes: u64,
}

pub const MODELS: &[Model] = &[
    Model {
        id: "turbo",
        name: "Whisper Turbo",
        note: "Best all-round. Fast and accurate in most languages.",
        url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
        bytes: 574_041_195,
    },
    Model {
        id: "hebrew",
        name: "Whisper Turbo · Hebrew",
        note: "Tuned for Hebrew by ivrit.ai. The most accurate for Hebrew speech.",
        url: "https://huggingface.co/ivrit-ai/whisper-large-v3-turbo-ggml/resolve/main/ggml-model.bin",
        bytes: 1_624_555_275,
    },
    Model {
        id: "small",
        name: "Whisper Small",
        note: "Lighter and quicker, a little less accurate.",
        url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin",
        bytes: 487_601_967,
    },
    Model {
        id: "base",
        name: "Whisper Base",
        note: "Tiny download for older Macs. Fine for clear English.",
        url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
        bytes: 147_951_465,
    },
];

fn models_dir() -> PathBuf {
    data_dir().join("models")
}

fn model_path(id: &str) -> PathBuf {
    models_dir().join(format!("ggml-{id}.bin"))
}

fn model(id: &str) -> Result<&'static Model, String> {
    MODELS.iter().find(|m| m.id == id).ok_or_else(|| format!("Unknown model: {id}"))
}

/// A model counts as here only when the whole file is: a download writes to a
/// `.part` file and renames it at the end.
pub fn has_model(id: &str) -> bool {
    model_path(id).is_file()
}

#[derive(Default)]
pub struct Whisper {
    server: Mutex<Option<Running>>,
    cancel: AtomicBool,
    downloading: AtomicBool,
}

struct Running {
    child: Child,
    model: String,
}

impl Whisper {
    pub fn shutdown(&self) {
        if let Ok(mut slot) = self.server.lock() {
            if let Some(mut running) = slot.take() {
                let _ = running.child.kill();
                let _ = running.child.wait();
            }
        }
    }
}

#[derive(Clone, Serialize)]
pub struct Progress {
    done: u64,
    total: u64,
}

/// Download a model, reporting progress as it goes. Resumable: a second call picks
/// up where a stopped one left off.
#[tauri::command]
pub async fn whisper_download(app: AppHandle, id: String, on_progress: Channel<Progress>) -> Result<(), String> {
    let model = model(&id)?;
    if has_model(&id) {
        return Ok(());
    }
    std::fs::create_dir_all(models_dir()).map_err(|e| e.to_string())?;
    let part = model_path(&id).with_extension("part");
    let have = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
    let state = app.state::<Whisper>();
    // Two at once would write into the same file, and leave a model that looks whole.
    if state.downloading.swap(true, Ordering::SeqCst) {
        return Err("A model is already downloading. Wait for it, or stop it first.".into());
    }
    struct Done<'a>(&'a AtomicBool);
    impl Drop for Done<'_> {
        fn drop(&mut self) {
            self.0.store(false, Ordering::SeqCst);
        }
    }
    let _done = Done(&state.downloading);
    state.cancel.store(false, Ordering::SeqCst);

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(20))
        .build()
        .map_err(|e| e.to_string())?;
    let mut request = client.get(model.url);
    if have > 0 {
        request = request.header("Range", format!("bytes={have}-"));
    }
    let mut response = request
        .send()
        .await
        .map_err(|_| "Couldn't reach the download server. Check the internet connection.".to_string())?;
    let resumed = response.status().as_u16() == 206;
    if !response.status().is_success() {
        return Err(format!("The download server answered {}.", response.status().as_u16()));
    }
    let mut done = if resumed { have } else { 0 };
    let total = response.content_length().map(|n| n + done).unwrap_or(model.bytes);
    let mut file = std::fs::OpenOptions::new()
        .create(true)
        .write(true)
        .append(resumed)
        .truncate(!resumed)
        .open(&part)
        .map_err(|e| e.to_string())?;

    let mut last = Instant::now();
    let _ = on_progress.send(Progress { done, total });
    let mut heard = Instant::now();
    loop {
        // A connection can go quiet without ending, and Stop has to work then too.
        let next = tokio::time::timeout(Duration::from_millis(300), response.chunk()).await;
        if state.cancel.load(Ordering::SeqCst) {
            return Err("cancelled".into());
        }
        let chunk = match next {
            Err(_) if heard.elapsed() < Duration::from_secs(45) => continue,
            Err(_) | Ok(Err(_)) => return Err("The download was cut off. Press download again to continue it.".into()),
            Ok(Ok(None)) => break,
            Ok(Ok(Some(chunk))) => chunk,
        };
        heard = Instant::now();
        file.write_all(&chunk).map_err(|e| e.to_string())?;
        done += chunk.len() as u64;
        if last.elapsed() > Duration::from_millis(120) {
            last = Instant::now();
            let _ = on_progress.send(Progress { done, total });
        }
    }
    file.flush().map_err(|e| e.to_string())?;
    drop(file);
    if done < total {
        return Err("The download was cut off. Press download again to continue it.".into());
    }
    // Every one of these files opens the same way. A sign-in page saved as a model doesn't.
    let mut magic = [0u8; 4];
    let whole = std::fs::File::open(&part).and_then(|mut f| std::io::Read::read_exact(&mut f, &mut magic)).is_ok() && &magic == b"lmgg";
    if !whole {
        let _ = std::fs::remove_file(&part);
        return Err("What came down isn't a model. Check the internet connection and try again.".into());
    }
    std::fs::rename(&part, model_path(&id)).map_err(|e| e.to_string())?;
    let _ = on_progress.send(Progress { done: total, total });
    Ok(())
}

#[tauri::command]
pub fn whisper_cancel_download(state: tauri::State<Whisper>) {
    state.cancel.store(true, Ordering::SeqCst);
}

#[tauri::command]
pub fn whisper_delete_model(state: tauri::State<Whisper>, id: String) -> Result<(), String> {
    model(&id)?;
    let running = state.server.lock().map_err(|e| e.to_string())?.as_ref().map(|r| r.model.clone());
    if running.as_deref() == Some(id.as_str()) {
        state.shutdown();
    }
    let _ = std::fs::remove_file(model_path(&id).with_extension("part"));
    match std::fs::remove_file(model_path(&id)) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

async fn healthy() -> bool {
    let Ok(client) = reqwest::Client::builder().timeout(Duration::from_secs(2)).build() else {
        return false;
    };
    matches!(client.get(format!("{SERVER}/health")).send().await, Ok(r) if r.status().is_success())
}

/// Make sure the server is up with this model loaded. Loading takes a few seconds
/// the first time; after that the call returns straight away.
#[tauri::command]
pub async fn whisper_start(app: AppHandle, id: String) -> Result<(), String> {
    model(&id)?;
    if !has_model(&id) {
        return Err("That model isn't downloaded yet.".into());
    }
    let binary = find_tool("whisper-server").ok_or_else(|| "whisper.cpp isn't installed.".to_string())?;
    {
        let state = app.state::<Whisper>();
        let mut slot = state.server.lock().map_err(|e| e.to_string())?;
        let alive = match slot.as_mut() {
            Some(running) => running.model == id && matches!(running.child.try_wait(), Ok(None)),
            None => false,
        };
        if !alive {
            if let Some(mut old) = slot.take() {
                let _ = old.child.kill();
                let _ = old.child.wait();
            }
            let threads = std::thread::available_parallelism().map(|n| n.get().min(8)).unwrap_or(4);
            let child = crate::sys::command(binary)
                .arg("-m")
                .arg(model_path(&id))
                .args(["--host", "127.0.0.1", "--port", PORT, "-t", &threads.to_string()])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("Couldn't start whisper.cpp: {e}"))?;
            *slot = Some(Running { child, model: id.clone() });
        }
    }
    let started = Instant::now();
    while started.elapsed() < Duration::from_secs(45) {
        if healthy().await {
            return Ok(());
        }
        // Gone already means it couldn't load the model or take the port.
        {
            let state = app.state::<Whisper>();
            let mut slot = state.server.lock().map_err(|e| e.to_string())?;
            if let Some(running) = slot.as_mut() {
                if !matches!(running.child.try_wait(), Ok(None)) {
                    *slot = None;
                    return Err("whisper.cpp stopped while loading the model.".into());
                }
            }
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
    Err("whisper.cpp took too long to load the model.".into())
}

#[tauri::command]
pub fn whisper_stop(state: tauri::State<Whisper>) {
    state.shutdown();
}
