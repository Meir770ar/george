//! The user comes first. While an agent is working, George notices the user's own mouse
//! and keyboard: touching them pauses what George is doing on screen, and Escape twice
//! stops everything. Nothing is listened to at any other time, and what's typed is
//! never read, only that something was.

use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering::SeqCst};
use std::time::{Duration, Instant};

use tauri::{AppHandle, Emitter};

use crate::now_ms;

#[cfg(target_os = "macos")]
#[path = "guard_mac.rs"]
mod os;
#[cfg(windows)]
#[path = "guard_win.rs"]
mod os;

/// Pressed this close together, two Escapes mean stop.
const DOUBLE_ESCAPE_MS: u64 = 1000;
/// A nudge of the desk isn't the user taking over: this many points is.
const MOVED_ENOUGH: i64 = 14;

static TOUCHED: AtomicU64 = AtomicU64::new(0);
/// When the user last typed anything, expected or not.
static TYPED: AtomicU64 = AtomicU64::new(0);
static STOPPED: AtomicU64 = AtomicU64::new(0);
static ESCAPED: AtomicU64 = AtomicU64::new(0);
static MOVED: AtomicI64 = AtomicI64::new(0);
static MOVED_AT: AtomicU64 = AtomicU64::new(0);
/// Until then the user's hand is expected: they're answering George.
static EXPECTED: AtomicU64 = AtomicU64::new(0);
static ARMED: AtomicBool = AtomicBool::new(false);
static APP: std::sync::OnceLock<AppHandle> = std::sync::OnceLock::new();

/// The user did something themselves.
fn touch() {
    let now = now_ms();
    if now >= EXPECTED.load(SeqCst) {
        TOUCHED.store(now, SeqCst);
    }
}

/// What the user's own hand did, as the system tells it.
enum Hand {
    Escape { repeat: bool },
    /// Any other key. With Cmd, Ctrl or Alt it's a shortcut.
    Key { shortcut: bool },
    /// The mouse moved this many points.
    Moved(i64),
    Pressed,
}

fn saw(hand: Hand) {
    let now = now_ms();
    match hand {
        Hand::Escape { repeat } => {
            if !repeat && now.saturating_sub(ESCAPED.swap(now, SeqCst)) < DOUBLE_ESCAPE_MS {
                STOPPED.store(now, SeqCst);
                if let Some(app) = APP.get() {
                    let _ = app.emit("guard:stop", ());
                }
            }
        }
        // Shortcuts are left be: the talk key is one, and adds to the request.
        Hand::Key { shortcut: true } => {}
        Hand::Moved(by) => {
            if now.saturating_sub(MOVED_AT.swap(now, SeqCst)) > 400 {
                MOVED.store(0, SeqCst);
            }
            if MOVED.fetch_add(by, SeqCst) + by > MOVED_ENOUGH {
                touch();
            }
        }
        Hand::Key { .. } => {
            TYPED.store(now, SeqCst);
            touch();
        }
        Hand::Pressed => touch(),
    }
}

/// Start or stop noticing the user, as agents start and finish.
#[tauri::command]
pub fn guard_arm(app: AppHandle, on: bool) {
    let _ = APP.set(app);
    WORKING.store(on, SeqCst);
    settle();
}

static WORKING: AtomicBool = AtomicBool::new(false);
static ASKING: AtomicBool = AtomicBool::new(false);

/// Noticed while a question is up too, whoever asked it: whether they're typing matters.
pub fn while_asking(on: bool) {
    ASKING.store(on, SeqCst);
    settle();
}

fn settle() {
    static ONE: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _one = ONE.lock();
    let on = WORKING.load(SeqCst) || ASKING.load(SeqCst);
    if on == ARMED.swap(on, SeqCst) {
        return;
    }
    if on {
        os::start();
    } else {
        os::stop();
    }
}

/// The user's hand is about to be on the mouse because George asked something.
pub fn expect_hand(ms: u64) {
    EXPECTED.store(now_ms() + ms, SeqCst);
}

pub fn typed_since(at: u64) -> bool {
    TYPED.load(SeqCst) > at
}

pub fn touched_since(at: u64) -> bool {
    TOUCHED.load(SeqCst) > at
}

pub fn stopped_since(at: u64) -> bool {
    STOPPED.load(SeqCst) > at
}

/// Wait until the user has let go for a moment. False if they don't, in `most`.
pub fn wait_for_quiet(most: Duration) -> bool {
    const QUIET_MS: u64 = 900;
    let since = Instant::now();
    while now_ms().saturating_sub(TOUCHED.load(SeqCst)) < QUIET_MS {
        if since.elapsed() > most {
            return false;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    true
}
