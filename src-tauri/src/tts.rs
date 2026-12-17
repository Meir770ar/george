//! Reading answers aloud with the Mac's own voices.

use std::process::{Command, Stdio};

use crate::sys;
use std::sync::Mutex;

use tauri::{AppHandle, Emitter, Manager};

/// The `say` that's talking now, if any.
#[derive(Default)]
pub struct Speaker(Mutex<Option<u32>>, std::sync::atomic::AtomicU64);

impl Speaker {
    /// How many times speech has been cut off. Something still being prepared when
    /// that happens must not start playing afterwards.
    fn cuts(&self) -> u64 {
        self.1.load(std::sync::atomic::Ordering::SeqCst)
    }

    /// Stop what's playing, and whatever is on its way to being played.
    pub fn silence(&self) {
        self.1.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        self.hush();
    }

    pub fn hush(&self) {
        if let Ok(mut slot) = self.0.lock() {
            if let Some(pid) = slot.take() {
                #[cfg(unix)]
                unsafe {
                    libc::kill(pid as i32, libc::SIGTERM);
                }
                #[cfg(windows)]
                sys::stop_group(pid);
            }
        }
    }
}

/// BlueTTS is far more natural than the computer's own voices. George can install it (see
/// `blue.rs`), and also uses a server of it that some Macs run. Its voices are named
/// `blue:<voice>` in the settings.
const BLUE_URL: &str = "http://127.0.0.1:4620";
/// An unknown voice takes that server down, so only these get through.
const BLUE_VOICES: &[&str] = crate::blue::VOICES;

/// The BlueTTS voices, if it's installed or its server is running here; empty otherwise.
#[tauri::command]
pub async fn blue_voices() -> Vec<String> {
    if crate::blue::installed() {
        return BLUE_VOICES.iter().map(|v| v.to_string()).collect();
    }
    let Ok(client) = reqwest::Client::builder().timeout(std::time::Duration::from_secs(2)).build() else {
        return Vec::new();
    };
    // It only answers its own page, so say we are it.
    match client.get(BLUE_URL).header("Origin", "http://localhost:4620").send().await {
        Ok(r) if r.status().is_success() => BLUE_VOICES.iter().map(|v| v.to_string()).collect(),
        _ => Vec::new(),
    }
}

/// A WAV of the text in a BlueTTS voice.
pub(crate) async fn blue_wav(text: &str, voice: &str) -> Result<Vec<u8>, String> {
    use base64::{engine::general_purpose::STANDARD, Engine as _};
    const DOWN: &str = "The BlueTTS voice server isn't running.";
    if !BLUE_VOICES.contains(&voice) {
        return Err(format!("Unknown voice: {voice}"));
    }
    if crate::blue::installed() {
        return crate::blue::wav(text, voice).await;
    }
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|_| DOWN.to_string())?;
    let response = client
        .post(format!("{BLUE_URL}/tts"))
        .header("Origin", "http://localhost:4620")
        .json(&serde_json::json!({ "engine": "blue", "voice": voice, "text": text }))
        .send()
        .await
        .map_err(|_| DOWN.to_string())?;
    if !response.status().is_success() {
        return Err(DOWN.into());
    }
    // It answers in JSON lines; the audio is on the first.
    let body = response.text().await.map_err(|_| DOWN.to_string())?;
    let line: serde_json::Value = body.lines().next().and_then(|l| serde_json::from_str(l).ok()).ok_or(DOWN)?;
    let wav = line.get("wav").and_then(|w| w.as_str()).ok_or(DOWN)?;
    STANDARD.decode(wav).map_err(|_| DOWN.to_string())
}

/// A soft two-note chime, for the moment you stop talking: you know you were heard
/// before anything else has had time to happen. Made here rather than recorded, so
/// it's instant and needs nothing installed.
fn chime_wav() -> Vec<u8> {
    const RATE: u32 = 24_000;
    // (frequency, start, length) in seconds: a little rising "bloop-bip".
    const NOTES: &[(f32, f32, f32)] = &[(1046.5, 0.0, 0.16), (1568.0, 0.085, 0.22)];
    let total = (RATE as f32 * 0.32) as usize;
    let mut samples = vec![0f32; total];
    for &(freq, at, len) in NOTES {
        let from = (at * RATE as f32) as usize;
        let count = (len * RATE as f32) as usize;
        for i in 0..count.min(total - from) {
            let t = i as f32 / RATE as f32;
            let attack = (t / 0.006).min(1.0);
            let decay = (-t * 18.0).exp();
            // A touch of the octave makes it a bell rather than a beep.
            let phase = std::f32::consts::TAU * freq * t;
            let tone = phase.sin() + 0.25 * (2.0 * phase).sin() + 0.08 * (3.0 * phase).sin();
            samples[from + i] += tone * attack * decay * 0.2;
        }
    }
    let data_len = (samples.len() * 2) as u32;
    let mut wav = Vec::with_capacity(44 + data_len as usize);
    wav.extend_from_slice(b"RIFF");
    wav.extend_from_slice(&(36 + data_len).to_le_bytes());
    wav.extend_from_slice(b"WAVEfmt ");
    wav.extend_from_slice(&16u32.to_le_bytes());
    wav.extend_from_slice(&1u16.to_le_bytes());
    wav.extend_from_slice(&1u16.to_le_bytes());
    wav.extend_from_slice(&RATE.to_le_bytes());
    wav.extend_from_slice(&(RATE * 2).to_le_bytes());
    wav.extend_from_slice(&2u16.to_le_bytes());
    wav.extend_from_slice(&16u16.to_le_bytes());
    wav.extend_from_slice(b"data");
    wav.extend_from_slice(&data_len.to_le_bytes());
    for s in samples {
        wav.extend_from_slice(&((s.clamp(-1.0, 1.0) * i16::MAX as f32) as i16).to_le_bytes());
    }
    wav
}

/// What plays a sound file. On Windows that's George itself, as a program of its own so
/// that it can be cut off.
fn player(path: &std::path::Path) -> Command {
    #[cfg(target_os = "macos")]
    let mut cmd = sys::command("/usr/bin/afplay");
    #[cfg(windows)]
    let mut cmd = {
        let mut cmd = sys::command(std::env::current_exe().unwrap_or_default());
        cmd.arg("play");
        cmd
    };
    cmd.arg(path);
    cmd
}

/// What reads text aloud in one of the computer's voices.
fn reader(text: &str, voice: &str, rate: u32) -> Command {
    #[cfg(target_os = "macos")]
    {
        let mut cmd = sys::command("/usr/bin/say");
        if !voice.is_empty() {
            cmd.args(["-v", voice]);
        }
        if rate > 0 {
            cmd.args(["-r", &rate.to_string()]);
        }
        // After `--`, text starting with a dash can't be taken for an option.
        cmd.arg("--").arg(text);
        cmd
    }
    #[cfg(windows)]
    {
        let mut cmd = sys::command(std::env::current_exe().unwrap_or_default());
        cmd.args(["say", voice, &rate.to_string(), text]);
        cmd
    }
}

/// Play the chime. On its own, apart from speech: it neither cuts an answer off nor
/// gets cut off by one.
#[tauri::command]
pub fn chime() {
    std::thread::spawn(|| {
        let path = std::env::temp_dir().join("george-chime-v1.wav");
        if !path.exists() && std::fs::write(&path, chime_wav()).is_err() {
            return;
        }
        let _ = player(&path).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).status();
    });
}

/// Speak the text, cutting off whatever was being said. Returns when it's finished
/// or was stopped. `rate` is words per minute; 0 for the voice's own pace.
#[tauri::command]
pub async fn tts_speak(app: AppHandle, text: String, voice: String, rate: u32) -> Result<(), String> {
    let cuts = app.state::<Speaker>().cuts();
    let asked = crate::now_ms();
    // A BlueTTS voice is made into a file first, then played like any other sound.
    let blue = match voice.strip_prefix("blue:") {
        Some(name) => {
            let path = std::env::temp_dir().join("george-voice.wav");
            std::fs::write(&path, blue_wav(&text, name).await?).map_err(|e| e.to_string())?;
            Some(path)
        }
        None => None,
    };
    tauri::async_runtime::spawn_blocking(move || {
        let speaker = app.state::<Speaker>();
        // Cut off while the voice was being made: it stays unsaid.
        if speaker.cuts() != cuts {
            return Ok(());
        }
        speaker.hush();
        let mut cmd = match &blue {
            Some(path) => player(path),
            None => reader(&text, &voice, rate),
        };
        let mut child = cmd
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| e.to_string())?;
        // For the timings: when it began to play, and how long the voice took to make.
        let began = crate::now_ms();
        let _ = app.emit("tts:playing", serde_json::json!({ "at": began, "madeIn": began.saturating_sub(asked) }));
        let pid = child.id();
        *speaker.0.lock().map_err(|e| e.to_string())? = Some(pid);
        let _ = child.wait();
        // Only clear it if a newer one hasn't taken the slot.
        if let Ok(mut slot) = speaker.0.lock() {
            if *slot == Some(pid) {
                *slot = None;
            }
        }
        Ok(())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn tts_stop(speaker: tauri::State<Speaker>) {
    speaker.silence();
}
