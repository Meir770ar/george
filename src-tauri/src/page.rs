//! A page George writes, in HTML, CSS and JavaScript, shown in a small window of its own
//! over the screen: a table, a chart, a little site. Its scripts run shut in: they can't
//! reach George, the computer or the internet. The user can move it, resize it, close
//! it, and save it as a file to keep.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::Mutex;
use std::time::Duration;

use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

use crate::detect::home_dir;

/// Window label → the page in it.
static PAGES: Mutex<Option<HashMap<String, String>>> = Mutex::new(None);
static NEXT: AtomicU64 = AtomicU64::new(1);
/// The window of a page that's still being written: it fills as the words come.
static DRAFT: Mutex<Option<String>> = Mutex::new(None);
/// Windows of closed pages, hidden and kept for the next. A page's window is a panel,
/// and macOS ends George if a window made into one is destroyed, so none ever is.
static IDLE: Mutex<Vec<String>> = Mutex::new(Vec::new());

/// Take a page off the screen: its window is hidden and kept for another.
fn put_away(app: &AppHandle, label: &str) {
    if let Ok(mut pages) = PAGES.lock() {
        if let Some(pages) = pages.as_mut() {
            pages.remove(label);
        }
    }
    if let Some(window) = app.get_webview_window(label) {
        let _ = window.hide();
        let _ = app.emit_to(label, "page:html", json!({ "html": "", "title": "", "done": false }));
        if let Ok(mut idle) = IDLE.lock() {
            if !idle.iter().any(|l| l == label) {
                idle.push(label.to_string());
            }
        }
    }
}
/// The most a page may be.
const MOST: usize = 200_000;
/// Pages up at once.
const MOST_UP: usize = 8;

/// The page's title: its <title>, or else its first heading.
pub fn title_of(html: &str) -> String {
    let lower = html.to_lowercase();
    for tag in ["title", "h1", "h2"] {
        if let Some(start) = lower.find(&format!("<{tag}")) {
            let Some(open_end) = lower[start..].find('>').map(|i| start + i + 1) else { continue };
            let Some(end) = lower[open_end..].find(&format!("</{tag}")).map(|i| open_end + i) else { continue };
            let mut text = String::new();
            let mut inside = false;
            for c in html[open_end..end].chars() {
                match c {
                    '<' => inside = true,
                    '>' => inside = false,
                    c if !inside => text.push(c),
                    _ => {}
                }
            }
            let text = text.split_whitespace().collect::<Vec<_>>().join(" ");
            if !text.is_empty() {
                return text.chars().take(80).collect();
            }
        }
    }
    "George page".into()
}

fn keep(label: &str, html: &str) {
    if let Ok(mut pages) = PAGES.lock() {
        pages.get_or_insert_with(HashMap::new).insert(label.to_string(), html.to_string());
    }
}

/// The page as far as it's been written, so the user sees it being made: the window
/// opens at once, and fills as more comes.
pub fn draft(app: &AppHandle, place: [f64; 4], html: &str) -> Result<(), String> {
    let label = DRAFT.lock().map_err(|e| e.to_string())?.clone().filter(|l| app.get_webview_window(l).is_some());
    let label = match label {
        Some(label) => label,
        None => {
            let label = open(app, place, "", "Building the page…", false)?;
            *DRAFT.lock().map_err(|e| e.to_string())? = Some(label.clone());
            label
        }
    };
    let html: String = html.chars().take(MOST).collect();
    keep(&label, &html);
    let _ = app.emit_to(&label, "page:html", json!({ "html": html, "title": "", "done": false }));
    Ok(())
}

/// A page begun and never finished goes: it was cut short.
pub fn abandon(app: &AppHandle) {
    if let Some(label) = DRAFT.lock().ok().and_then(|mut d| d.take()) {
        put_away(app, &label);
    }
}

/// Show a page with its top left corner at (x, y) on the desktop, that size. If it was
/// being drawn as it came, that window is where it's finished.
pub fn show(app: &AppHandle, place: [f64; 4], html: &str) -> Result<String, String> {
    if html.trim().is_empty() {
        abandon(app);
        return Err("the page is empty".into());
    }
    if html.len() > MOST {
        abandon(app);
        return Err(format!("the page is too long: at most {MOST} characters"));
    }
    let title = title_of(html);
    let drafted = DRAFT.lock().ok().and_then(|mut d| d.take()).filter(|l| app.get_webview_window(l).is_some());
    if let Some(label) = drafted {
        keep(&label, html);
        if let Some(window) = app.get_webview_window(&label) {
            let _ = window.set_title(&title);
        }
        let _ = app.emit_to(&label, "page:html", json!({ "html": html, "title": title, "done": true }));
        return Ok(title);
    }
    open(app, place, html, &title, true)?;
    Ok(title)
}

/// A window for a page, placed and shown. Says what it's called.
fn open(app: &AppHandle, [x, y, w, h]: [f64; 4], html: &str, title: &str, done: bool) -> Result<String, String> {
    // A window a closed page left, if there is one.
    let spare = IDLE.lock().ok().and_then(|mut idle| {
        while let Some(label) = idle.pop() {
            if app.get_webview_window(&label).is_some() {
                return Some(label);
            }
        }
        None
    });
    let label = spare.clone().unwrap_or_else(|| format!("page-{}", NEXT.fetch_add(1, SeqCst)));
    {
        let mut pages = PAGES.lock().map_err(|e| e.to_string())?;
        let pages = pages.get_or_insert_with(HashMap::new);
        pages.retain(|label, _| app.get_webview_window(label).is_some());
        if pages.len() >= MOST_UP {
            if let (Some(label), Ok(mut idle)) = (spare, IDLE.lock()) {
                idle.push(label);
            }
            return Err("there are too many pages up already: the user can close some".into());
        }
        pages.insert(label.clone(), html.to_string());
    }
    let title = title.to_string();
    // Room for the bar on top, and never smaller than can be read.
    let (w, h) = (w.max(320.0), h.max(220.0) + 40.0);
    if let Some(window) = app.get_webview_window(&label).filter(|_| IDLE.lock().is_ok_and(|i| !i.contains(&label))).filter(|w| !w.is_visible().unwrap_or(true)) {
        let (tell, told) = std::sync::mpsc::channel();
        let heading = title.clone();
        app.run_on_main_thread(move || {
            let _ = window.set_title(&heading);
            #[cfg(windows)]
            let placed = window.set_position(tauri::PhysicalPosition::new(x, y - 40.0)).and_then(|()| window.set_size(tauri::PhysicalSize::new(w, h)));
            #[cfg(not(windows))]
            let placed = window.set_position(tauri::LogicalPosition::new(x, y - 40.0)).and_then(|()| window.set_size(tauri::LogicalSize::new(w, h)));
            let _ = tell.send(placed.and_then(|()| window.show()).map_err(|e| e.to_string()));
        })
        .map_err(|e| e.to_string())?;
        told.recv_timeout(Duration::from_secs(5)).map_err(|_| "couldn't show the page".to_string())??;
        let _ = app.emit_to(&label, "page:html", json!({ "html": html, "title": if done { title.as_str() } else { "" }, "done": done }));
        return Ok(label);
    }
    let (tell, told) = std::sync::mpsc::channel();
    let (on, name, heading) = (app.clone(), label.clone(), title.clone());
    app.run_on_main_thread(move || {
        let built = WebviewWindowBuilder::new(&on, &name, WebviewUrl::App("index.html".into()))
            .title(&heading)
            .decorations(false)
            .transparent(true)
            .shadow(true)
            .always_on_top(true)
            .skip_taskbar(true)
            .resizable(true)
            .focused(false)
            .accept_first_mouse(true)
            .visible(false)
            .build()
            .map_err(|e| e.to_string())
            .and_then(|window| {
                // A panel, like the drawings: showing it or pressing in it doesn't bring
                // George's own window in front of what the user was doing.
                crate::bar::make_panel(&window)?;
                #[cfg(windows)]
                let placed = window.set_position(tauri::PhysicalPosition::new(x, y - 40.0)).and_then(|()| window.set_size(tauri::PhysicalSize::new(w, h)));
                #[cfg(not(windows))]
                let placed = window.set_position(tauri::LogicalPosition::new(x, y - 40.0)).and_then(|()| window.set_size(tauri::LogicalSize::new(w, h)));
                placed.and_then(|()| window.show()).map_err(|e| e.to_string())
            });
        let _ = tell.send(built);
    })
    .map_err(|e| e.to_string())?;
    told.recv_timeout(Duration::from_secs(5)).map_err(|_| "couldn't open a window for the page".to_string())??;
    Ok(label)
}

/// The page for the window asking.
#[tauri::command]
pub fn page_get(window: tauri::WebviewWindow) -> Value {
    let html = PAGES.lock().ok().and_then(|p| p.as_ref().and_then(|p| p.get(window.label()).cloned())).unwrap_or_default();
    let done = DRAFT.lock().ok().is_none_or(|d| d.as_deref() != Some(window.label()));
    json!({ "html": html, "title": if done { title_of(&html) } else { String::new() }, "done": done })
}

/// Where saved pages go: with the user's documents.
fn folder() -> PathBuf {
    PathBuf::from(home_dir()).join("Documents").join("George")
}

/// A name for a file from the page's title.
fn file_name(title: &str) -> String {
    let bare: String = title.chars().map(|c| if c.is_alphanumeric() || c == ' ' || c == '-' { c } else { ' ' }).collect();
    let bare = bare.split_whitespace().collect::<Vec<_>>().join(" ");
    let bare = if bare.is_empty() { "George page".to_string() } else { bare.chars().take(60).collect() };
    format!("{bare} {}.html", chrono_like_now())
}

fn chrono_like_now() -> String {
    // Seconds are enough to keep two saves apart.
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    let output = crate::sys::command(if cfg!(windows) { "powershell" } else { "date" })
        .args(if cfg!(windows) { vec!["-NoProfile", "-Command", "Get-Date -Format 'yyyy-MM-dd HH.mm.ss'"] } else { vec!["+%Y-%m-%d %H.%M.%S"] })
        .output();
    output.ok().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).filter(|s| !s.is_empty()).unwrap_or_else(|| now.to_string())
}

/// What a page may do: run its own scripts and styles, show its own pictures, and reach
/// nothing outside itself. Kept in the saved file too, so it's the same in a browser.
pub const RULES: &str = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; media-src data: blob:";

/// A whole document, as a browser opens it on its own.
fn document(html: &str, title: &str) -> String {
    let rules = format!("<meta http-equiv=\"Content-Security-Policy\" content=\"{RULES}\">");
    let lower = html.to_lowercase();
    if lower.contains("<html") {
        // Its own head comes after the rules: a page can add rules, never take one away.
        return match lower.find("<head").and_then(|at| lower[at..].find('>').map(|end| at + end + 1)) {
            Some(at) => format!("{}\n{rules}{}", &html[..at], &html[at..]),
            None => format!("{rules}\n{html}"),
        };
    }
    let title = title.replace('&', "&amp;").replace('<', "&lt;");
    format!("<!doctype html>\n<html>\n<head>\n<meta charset=\"utf-8\">\n{rules}\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title>{title}</title>\n</head>\n<body>\n{html}\n</body>\n</html>\n")
}

/// Save the page in this window as a file, and show it where it is.
#[tauri::command]
pub fn page_save(window: tauri::WebviewWindow) -> Result<String, String> {
    let html = PAGES.lock().ok().and_then(|p| p.as_ref().and_then(|p| p.get(window.label()).cloned())).ok_or("That page isn't here any more.")?;
    let title = title_of(&html);
    std::fs::create_dir_all(folder()).map_err(|e| e.to_string())?;
    let path = folder().join(file_name(&title));
    std::fs::write(&path, document(&html, &title)).map_err(|e| e.to_string())?;
    let _ = crate::ink::os::reveal(&path);
    crate::note(&format!("page saved: {}", path.display()));
    Ok(path.display().to_string())
}

#[tauri::command]
pub fn page_close(window: tauri::WebviewWindow) {
    put_away(window.app_handle(), window.label());
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_page_is_called_by_its_title_or_heading() {
        assert_eq!(title_of("<style>h1{}</style><h1 class=x>Sales <b>2026</b></h1>"), "Sales 2026");
        assert_eq!(title_of("<title>Summary</title><h1>Other</h1>"), "Summary");
        assert_eq!(title_of("<p>hi</p>"), "George page");
        assert!(document("<p>x</p>", "A<b").contains("<title>A&lt;b</title>"));
        let whole = document("<html><head><title>T</title></head><body><script>1</script></body></html>", "T");
        assert!(whole.find("Content-Security-Policy").unwrap() < whole.find("<title>").unwrap());
        assert!(file_name("Sales: Q1/Q2").starts_with("Sales Q1 Q2 "));
    }
}
