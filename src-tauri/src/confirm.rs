//! "About to send. Go ahead?" Asked in the bar, with a countdown, right before a step
//! that can't be taken back. A plain message goes when the time is up unless it's cancelled;
//! everything else goes only if the user says so: with the button, with Return, or by saying
//! that they approve. `george-act` asks
//! through a socket, so saying "the user agreed" isn't enough. It's a guard against
//! mistakes, not a wall: an agent allowed to run any command can press buttons without it.

use std::io::{BufRead, BufReader, Write};
#[cfg(unix)]
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::mpsc::{channel, Sender};
use std::sync::Mutex;
use std::time::Duration;

use serde_json::{json, Value};
use tauri::{AppHandle, Emitter};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Shortcut};

use crate::{detect::data_dir, guard, now_ms};

/// How long a message waits before it goes, and how long a payment waits for a press.
const SENDING_MS: u64 = 6_000;
const STRICT_MS: u64 = 30_000;

static NEXT: AtomicU64 = AtomicU64::new(1);
/// One question at a time; the rest wait their turn.
static TURN: Mutex<()> = Mutex::new(());
static WAITING: Mutex<Option<(u64, Sender<bool>)>> = Mutex::new(None);
/// When everything was last told to stop: no question asked before that gets a yes.
static CANCELLED: AtomicU64 = AtomicU64::new(0);
/// The question the bar has on screen, and until when the clock is held because the
/// user has begun to answer aloud.
static SHOWN: AtomicU64 = AtomicU64::new(0);
static HELD: AtomicU64 = AtomicU64::new(0);
/// A question nobody can see isn't answered by silence.
const SHOW_WITHIN_MS: u64 = 4_000;
/// A press this soon was meant for whatever was there before.
const TOO_SOON_MS: u64 = 450;

/// Return says yes while a question is up, whichever app is in front, and goes no further
/// than George. It's taken only once the question has been there to read, and never from
/// someone in the middle of typing: their Return is meant for what they're writing.
struct Enter<'a> {
    app: &'a AppHandle,
    id: u64,
    on: bool,
}
const READ_MS: u64 = 800;
const TYPING_MS: u64 = 1_200;

/// The one by the numbers is a key of its own on a Mac. To Windows both are the same.
fn enter_keys() -> Vec<Shortcut> {
    let keys: &[Code] = if cfg!(windows) { &[Code::Enter] } else { &[Code::Enter, Code::NumpadEnter] };
    keys.iter().map(|key| Shortcut::new(None, *key)).collect()
}

/// Whether a shortcut that was pressed is this one.
pub fn is_enter(shortcut: &Shortcut) -> bool {
    enter_keys().contains(shortcut)
}

/// Return was pressed while it was George's.
pub fn entered() {
    if let Ok(waiting) = WAITING.lock() {
        if let Some((_, tell)) = waiting.as_ref() {
            let _ = tell.send(true);
        }
    }
}

impl Enter<'_> {
    fn take(&mut self, wanted: bool) {
        if wanted == self.on {
            return;
        }
        let shortcuts = self.app.global_shortcut();
        for key in enter_keys() {
            let done = if wanted { shortcuts.register(key) } else { shortcuts.unregister(key) };
            if let Err(e) = done {
                crate::note(&format!("confirm: return key: {e}"));
            }
        }
        self.on = wanted;
        let _ = self.app.emit("confirm:enter", json!({ "id": self.id, "on": wanted }));
    }
}

/// Let go before anything else is done: the step itself may be a press of Return.
impl Drop for Enter<'_> {
    fn drop(&mut self) {
        self.take(false);
        guard::while_asking(false);
    }
}

/// George was told to stop: whatever is being asked, the answer is no.
pub fn cancel() {
    CANCELLED.store(now_ms(), SeqCst);
}

/// Ask, and wait for the answer. `what` is a few words on what is about to happen.
pub fn ask(app: &AppHandle, what: &str, strict: bool) -> bool {
    // Taken before waiting for a turn: a stop in the meantime counts too.
    let began = now_ms();
    let called_off = || CANCELLED.load(SeqCst) >= began || guard::stopped_since(began);
    let Ok(_turn) = TURN.lock() else { return false };
    if called_off() {
        return false;
    }
    let (tell, told) = channel();
    let id = NEXT.fetch_add(1, SeqCst);
    let ms = if strict { STRICT_MS } else { SENDING_MS };
    if let Ok(mut waiting) = WAITING.lock() {
        *waiting = Some((id, tell));
    }
    HELD.store(0, SeqCst);
    guard::expect_hand(ms + 700);
    let asked = now_ms();
    let _ = app.emit("confirm:ask", json!({ "id": id, "what": what, "strict": strict, "until": asked + ms }));
    let on_phone = crate::phone::relay_confirm(id, what, strict, ms);
    let mut end = asked + ms;
    let mut held = false;
    guard::while_asking(true);
    let mut enter = Enter { app, id, on: false };
    let mut seen = None;
    let yes = loop {
        let now = now_ms();
        if SHOWN.load(SeqCst) == id {
            let seen = *seen.get_or_insert(now);
            enter.take(now > seen + READ_MS && !guard::typed_since(now.saturating_sub(TYPING_MS)));
        }
        if called_off() || (!on_phone && SHOWN.load(SeqCst) != id && now > asked + SHOW_WITHIN_MS) {
            break false;
        }
        // Answering aloud takes longer than the clock allows. Once they've begun to
        // speak, only their words say yes.
        let hold = HELD.load(SeqCst);
        if hold > asked {
            held = true;
            end = end.max(hold + 20_000);
        }
        if now >= end {
            break !strict && !held;
        }
        if let Ok(answer) = told.recv_timeout(Duration::from_millis(60)) {
            if !answer || now_ms() > asked + TOO_SOON_MS {
                break answer;
            }
        }
    };
    drop(enter);
    if let Ok(mut waiting) = WAITING.lock() {
        *waiting = None;
    }
    // Their hand may still be leaving the button.
    guard::expect_hand(700);
    let _ = app.emit("confirm:over", json!({ "id": id }));
    crate::note(&format!("confirm: strict={strict} {} after {} ms", if yes { "yes" } else { "no" }, now_ms() - asked));
    // Stopped in the very last moment is still stopped.
    yes && !called_off()
}

#[tauri::command]
pub fn confirm_answer(id: u64, yes: bool) {
    if let Ok(waiting) = WAITING.lock() {
        if let Some((asked, tell)) = waiting.as_ref() {
            if *asked == id {
                let _ = tell.send(yes);
            }
        }
    }
}

/// The bar has the question on screen.
#[tauri::command]
pub fn confirm_shown(id: u64) {
    SHOWN.store(id, SeqCst);
}

/// The user has begun to answer aloud.
#[tauri::command]
pub fn confirm_hold() {
    HELD.store(now_ms(), SeqCst);
}

fn address() -> PathBuf {
    data_dir().join(if cfg!(unix) { "george.sock" } else { "george.port" })
}

#[cfg(unix)]
type Line = UnixStream;
/// Windows has no sockets in the file system that Rust knows of. A port on this computer
/// does, with a password in a file only the user can read.
#[cfg(windows)]
type Line = std::net::TcpStream;

#[cfg(unix)]
fn listen() -> std::io::Result<impl FnMut() -> Option<Line>> {
    let _ = std::fs::remove_file(address());
    let listener = UnixListener::bind(address())?;
    let _ = crate::sys::set_mode(&address(), 0o600);
    Ok(move || listener.accept().ok().map(|(line, _)| line))
}

#[cfg(windows)]
fn listen() -> std::io::Result<impl FnMut() -> Option<Line>> {
    let listener = std::net::TcpListener::bind(("127.0.0.1", 0))?;
    let mut secret = [0u8; 24];
    getrandom::fill(&mut secret).map_err(|e| std::io::Error::other(e.to_string()))?;
    let secret: String = secret.iter().map(|b| format!("{b:02x}")).collect();
    std::fs::write(address(), format!("{} {secret}", listener.local_addr()?.port()))?;
    Ok(move || {
        let (mut line, _) = listener.accept().ok()?;
        // The password comes first. Whoever hasn't got it isn't waited for.
        let mut said = vec![0u8; secret.len()];
        line.set_read_timeout(Some(Duration::from_secs(2))).ok()?;
        std::io::Read::read_exact(&mut line, &mut said).ok()?;
        (said == secret.as_bytes()).then_some(line)
    })
}

#[cfg(unix)]
fn reach() -> Option<Line> {
    UnixStream::connect(address()).ok()
}

#[cfg(windows)]
fn reach() -> Option<Line> {
    let said = std::fs::read_to_string(address()).ok()?;
    let (port, secret) = said.split_once(' ')?;
    let mut line = std::net::TcpStream::connect(("127.0.0.1", port.parse().ok()?)).ok()?;
    line.write_all(secret.as_bytes()).ok()?;
    Some(line)
}

/// Answer `george-act`: {"confirm": what, "strict": bool} or {"quiet_since": ms}.
pub fn serve(app: AppHandle) {
    std::thread::spawn(move || {
        let _ = std::fs::create_dir_all(data_dir());
        let mut next = match listen() {
            Ok(next) => next,
            Err(e) => return crate::note(&format!("confirm socket: {e}")),
        };
        loop {
            let Some(stream) = next() else {
                std::thread::sleep(Duration::from_millis(50));
                continue;
            };
            let app = app.clone();
            std::thread::spawn(move || {
                let mut line = String::new();
                let Ok(half) = stream.try_clone() else { return };
                if BufReader::new(half).read_line(&mut line).is_err() {
                    return;
                }
                let Ok(question) = serde_json::from_str::<Value>(&line) else { return };
                let answer = if let Some(what) = question["confirm"].as_str() {
                    json!({ "yes": ask(&app, what, question["strict"].as_bool().unwrap_or(true)) })
                } else {
                    let since = question["quiet_since"].as_u64().unwrap_or(u64::MAX);
                    json!({ "quiet": guard::wait_for_quiet(Duration::from_secs(20)), "touched": guard::touched_since(since), "stopped": guard::stopped_since(since) })
                };
                let mut stream = stream;
                let _ = stream.write_all(format!("{answer}\n").as_bytes());
            });
        }
    });
}

/// Put a question to the running George, from `george-act`. None if it can't be reached.
pub fn put(question: &Value) -> Option<Value> {
    let mut stream = reach()?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(STRICT_MS * 3)));
    stream.write_all(format!("{question}\n").as_bytes()).ok()?;
    let mut line = String::new();
    BufReader::new(stream).read_line(&mut line).ok()?;
    serde_json::from_str(&line).ok()
}
