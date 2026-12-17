//! Drawing on the screen: boxes, arrows, highlighting and notes that George lays over
//! whatever is there, to show the user something. And cutting pieces out of the screen.
//!
//! The drawings are shapes in a see-through window that clicks pass through. They're part
//! of pictures of the screen, so George sees where they landed and the user can keep them.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::Mutex;
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD, Engine as _};
use serde::Serialize;
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

use crate::{detect::home_dir, pointer, recorder};

const WINDOW: &str = "ink";
/// More than this at once is a mess, not an explanation.
const MOST: usize = 60;

/// A drawing. Its points are on the screen it's on, from its corner, as the window counts.
#[derive(Clone, Serialize)]
struct Shape {
    id: u64,
    kind: &'static str,
    points: Vec<(f64, f64)>,
    color: String,
    text: String,
}

struct Board {
    /// The screen it lies over: x, y, width, height.
    screen: [f64; 4],
    shapes: Vec<Shape>,
}

static BOARD: Mutex<Board> = Mutex::new(Board { screen: [0.0; 4], shapes: Vec::new() });
static NEXT: AtomicU64 = AtomicU64::new(1);
/// While a picture is kept, the button that clears the drawings isn't part of it.
static QUIET: AtomicBool = AtomicBool::new(false);

/// What a drawing may be, what it's called in a command, and how many points it takes.
pub const KINDS: &[(&str, usize, usize)] = &[("box", 2, 2), ("circle", 2, 2), ("arrow", 2, 2), ("line", 2, 2), ("marker", 2, 2), ("pen", 2, 200), ("note", 1, 1)];
pub const COLORS: &[&str] = &["red", "orange", "yellow", "green", "blue", "purple", "pink", "black", "white"];

fn state() -> Value {
    BOARD.lock().map_or(Value::Null, |b| json!({ "shapes": b.shapes, "quiet": QUIET.load(SeqCst) }))
}

/// How many drawings are up.
pub fn count() -> usize {
    BOARD.lock().map_or(0, |b| b.shapes.len())
}

/// Put a drawing up. `points` are where they are on the desktop, as for a click.
pub fn draw(app: &AppHandle, kind: &'static str, points: &[(f64, f64)], color: &str, text: &str) -> Result<(), String> {
    let first = *points.first().ok_or("no place to draw")?;
    let screen = recorder::screen_bounds(first.0, first.1).ok_or("that's on no screen")?;
    ready(app, screen)?;
    let scale = scale(app);
    {
        let mut board = BOARD.lock().map_err(|e| e.to_string())?;
        if board.screen != screen {
            // One screen at a time: what was on the other goes with the window.
            board.shapes.clear();
            board.screen = screen;
        }
        if board.shapes.len() >= MOST {
            return Err("there are too many drawings up already. Use erase first".into());
        }
        let points = points.iter().map(|(x, y)| ((x - screen[0]) / scale, (y - screen[1]) / scale)).collect();
        let id = NEXT.fetch_add(1, SeqCst);
        board.shapes.push(Shape { id, kind, points, color: color.into(), text: text.chars().take(400).collect() });
    }
    let window = app.get_webview_window(WINDOW).ok_or("nothing to draw on")?;
    if !window.is_visible().unwrap_or(false) {
        window.show().map_err(|e| e.to_string())?;
    }
    let _ = app.emit_to(WINDOW, "ink:state", state());
    Ok(())
}

/// Take all the drawings off. Says whether there were any.
pub fn erase(app: &AppHandle) -> bool {
    let had = BOARD.lock().map_or(0, |mut b| std::mem::take(&mut b.shapes).len());
    if let Some(window) = app.get_webview_window(WINDOW) {
        let _ = app.emit_to(WINDOW, "ink:state", state());
        let _ = window.hide();
    }
    had > 0
}

/// Windows counts the desktop in pixels, and its windows' insides in points.
fn scale(app: &AppHandle) -> f64 {
    if cfg!(windows) { app.get_webview_window(WINDOW).and_then(|w| w.scale_factor().ok()).unwrap_or(1.0) } else { 1.0 }
}

/// The window to draw on, over this screen. Made the first time it's needed: most people
/// may never need it.
fn ready(app: &AppHandle, [x, y, w, h]: [f64; 4]) -> Result<(), String> {
    if app.get_webview_window(WINDOW).is_none() {
        let (tell, told) = std::sync::mpsc::channel();
        let on = app.clone();
        app.run_on_main_thread(move || {
            let built = WebviewWindowBuilder::new(&on, WINDOW, WebviewUrl::App("index.html".into()))
                .title("George")
                .inner_size(400.0, 300.0)
                .decorations(false)
                .transparent(true)
                .always_on_top(true)
                .visible_on_all_workspaces(true)
                .skip_taskbar(true)
                .resizable(false)
                .focused(false)
                .focusable(false)
                .visible(false)
                .shadow(false)
                .accept_first_mouse(true)
                .build();
            let _ = tell.send(built.map_err(|e| e.to_string()).and_then(|window| {
                crate::bar::make_panel(&window)?;
                window.set_ignore_cursor_events(true).map_err(|e| e.to_string())
            }));
        })
        .map_err(|e| e.to_string())?;
        told.recv_timeout(Duration::from_secs(5)).map_err(|_| "couldn't make a window to draw on".to_string())??;
        watch_button(app.clone());
    }
    let window = app.get_webview_window(WINDOW).ok_or("nothing to draw on")?;
    // Windows takes one as large as the screen for an app in full screen, and puts the
    // taskbar away.
    #[cfg(windows)]
    let (at, size) = (tauri::PhysicalPosition::new(x, y), tauri::PhysicalSize::new(w, h - 1.0));
    #[cfg(not(windows))]
    let (at, size) = (tauri::LogicalPosition::new(x, y), tauri::LogicalSize::new(w, h));
    window.set_position(at).map_err(|e| e.to_string())?;
    window.set_size(size).map_err(|e| e.to_string())
}

/// Where the button that clears the drawings is, in the window: told by the window itself.
static BUTTON: Mutex<Option<[f64; 4]>> = Mutex::new(None);

/// Clicks pass through the drawings to what's under them, except over that button.
fn watch_button(app: AppHandle) {
    std::thread::spawn(move || {
        let mut over = false;
        loop {
            let up = count() > 0;
            std::thread::sleep(Duration::from_millis(if up { 40 } else { 400 }));
            let Some(window) = app.get_webview_window(WINDOW) else { return };
            let inside = up
                && BOARD.lock().ok().zip(BUTTON.lock().ok()).zip(pointer::desktop::position().ok()).is_some_and(|((board, button), at)| {
                    let scale = scale(&app);
                    let (px, py) = ((at.x - board.screen[0]) / scale, (at.y - board.screen[1]) / scale);
                    button.is_some_and(|[x, y, w, h]| px >= x && py >= y && px < x + w && py < y + h)
                });
            if inside != over {
                over = inside;
                let _ = window.set_ignore_cursor_events(!inside);
            }
        }
    });
}

/// What's drawn now, for the window as it opens.
#[tauri::command]
pub fn ink_shapes() -> Value {
    state()
}

#[tauri::command]
pub fn ink_button(x: f64, y: f64, w: f64, h: f64) {
    if let Ok(mut button) = BUTTON.lock() {
        *button = (w > 0.0).then_some([x, y, w, h]);
    }
}

#[tauri::command]
pub fn ink_erase(app: AppHandle) {
    erase(&app);
}

/* ── Cutting a piece out of the screen ── */

/// Where pieces are kept: with the user's own pictures.
fn folder() -> PathBuf {
    Path::new(&home_dir()).join("Pictures").join("George")
}

/// Keep part of the screen as a picture, drawings and all, and put it on the clipboard.
/// The corners are where they are on the desktop.
pub fn cut(app: &AppHandle, from: (f64, f64), to: (f64, f64)) -> Result<PathBuf, String> {
    let (x, y) = (from.0.min(to.0).floor(), from.1.min(to.1).floor());
    let (w, h) = ((from.0 - to.0).abs().ceil(), (from.1 - to.1).abs().ceil());
    if w < 8.0 || h < 8.0 {
        return Err("that piece is too small. Give two opposite corners".into());
    }
    std::fs::create_dir_all(folder()).map_err(|e| e.to_string())?;
    let name = recorder::stamp();
    let path = (1..100).map(|i| folder().join(if i == 1 { format!("{name}.png") } else { format!("{name}-{i}.png") })).find(|p| !p.exists()).ok_or("too many pictures at once")?;
    let drawn = count() > 0;
    if drawn {
        QUIET.store(true, SeqCst);
        let _ = app.emit_to(WINDOW, "ink:state", state());
        // Long enough for a drawing just made to be finished, and the button to go.
        std::thread::sleep(Duration::from_millis(650));
    }
    let kept = os::keep([x, y, w, h], &path);
    if drawn {
        QUIET.store(false, SeqCst);
        let _ = app.emit_to(WINDOW, "ink:state", state());
    }
    kept.map(|()| path)
}

/// Only what George cut itself is read or shown by name.
fn ours(path: &str) -> Result<PathBuf, String> {
    let path = Path::new(path).canonicalize().map_err(|_| "That picture isn't there any more.".to_string())?;
    let folder = folder().canonicalize().map_err(|e| e.to_string())?;
    if path.starts_with(folder) && path.extension().is_some_and(|e| e == "png") { Ok(path) } else { Err("not one of George's pictures".into()) }
}

/// A piece, for the chat to show.
#[tauri::command]
pub async fn cut_read(path: String) -> Result<String, String> {
    let data = std::fs::read(ours(&path)?).map_err(|e| e.to_string())?;
    Ok(format!("data:image/png;base64,{}", STANDARD.encode(data)))
}

#[tauri::command]
pub async fn cut_copy(path: String) -> Result<(), String> {
    os::copy(&ours(&path)?)
}

/// Show a piece where it's kept.
#[tauri::command]
pub async fn cut_reveal(path: String) -> Result<(), String> {
    os::reveal(&ours(&path)?)
}

#[cfg(target_os = "macos")]
mod os {
    use std::path::Path;
    use std::process::Command;

    pub fn keep([x, y, w, h]: [f64; 4], path: &Path) -> Result<(), String> {
        let done = Command::new("/usr/sbin/screencapture").args(["-x", "-t", "png"]).arg(format!("-R{x},{y},{w},{h}")).arg(path).status();
        if !done.is_ok_and(|s| s.success()) || !path.exists() {
            return Err("the picture couldn't be taken".into());
        }
        copy(path)
    }

    pub fn copy(path: &Path) -> Result<(), String> {
        use objc2::runtime::{AnyObject, Bool};
        let data = std::fs::read(path).map_err(|e| e.to_string())?;
        unsafe {
            let data: *mut AnyObject = objc2::msg_send![objc2::class!(NSData), dataWithBytes: data.as_ptr().cast::<std::ffi::c_void>(), length: data.len()];
            let kind: *mut AnyObject = objc2::msg_send![objc2::class!(NSString), stringWithUTF8String: c"public.png".as_ptr()];
            let board: *mut AnyObject = objc2::msg_send![objc2::class!(NSPasteboard), generalPasteboard];
            let _: isize = objc2::msg_send![board, clearContents];
            let put: Bool = objc2::msg_send![board, setData: data, forType: kind];
            if put.as_bool() { Ok(()) } else { Err("couldn't copy it".into()) }
        }
    }

    pub fn reveal(path: &Path) -> Result<(), String> {
        Command::new("/usr/bin/open").arg("-R").arg(path).status().map(|_| ()).map_err(|e| e.to_string())
    }
}

#[cfg(windows)]
mod os {
    use std::path::Path;

    pub fn keep(part: [f64; 4], path: &Path) -> Result<(), String> {
        let (width, height) = (part[2] as u32, part[3] as u32);
        let pixels = crate::win::pixels(part, width as i32, height as i32)?;
        let colours: Vec<u8> = pixels.chunks_exact(4).flat_map(|p| [p[2], p[1], p[0]]).collect();
        image::save_buffer(path, &colours, width, height, image::ExtendedColorType::Rgb8).map_err(|e| e.to_string())?;
        copy(path)
    }

    pub fn copy(path: &Path) -> Result<(), String> {
        let png = std::fs::read(path).map_err(|e| e.to_string())?;
        let picture = image::load_from_memory(&png).map_err(|e| e.to_string())?.to_rgba8();
        crate::win::copy_picture(&png, picture.width(), picture.height(), picture.as_raw())
    }

    pub fn reveal(path: &Path) -> Result<(), String> {
        use std::os::windows::process::CommandExt;
        // What `canonicalize` puts before a path means nothing to Explorer, which also has
        // its own idea of quoting.
        let path = path.display().to_string();
        let path = path.strip_prefix(r"\\?\").unwrap_or(&path);
        crate::sys::command("explorer.exe").raw_arg(format!("/select,\"{path}\"")).spawn().map(|_| ()).map_err(|e| e.to_string())
    }
}
