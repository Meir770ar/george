//! The companion: a second, coloured cursor that trails the pointer in every app, so
//! there's always something to show that George is there, and what it's doing.
//! Its own click-through window, moved here. It follows with a little lag, easing
//! toward the pointer rather than sticking to it, which is what makes it feel alive.

use std::sync::atomic::{AtomicBool, Ordering};

#[cfg(target_os = "macos")]
use tauri::LogicalPosition as Place;
// On Windows the pointer is told in pixels.
#[cfg(windows)]
use tauri::PhysicalPosition as Place;
use tauri::{AppHandle, Manager, WebviewUrl, WebviewWindowBuilder};

/// Its window, and where it sits from the tip of the pointer: below and to the
/// right, clear of what's being pointed at.
const SIZE: f64 = 34.0;
const OFFSET: (f64, f64) = (10.0, 12.0);
/// How much of the remaining distance it covers each frame: lower trails further.
const EASE: f64 = 0.16;
const FRAME: std::time::Duration = std::time::Duration::from_millis(8);

static ENABLED: AtomicBool = AtomicBool::new(false);

pub fn create(app: &AppHandle) {
    let built = WebviewWindowBuilder::new(app, "buddy", WebviewUrl::App("index.html".into()))
        .title("George")
        .inner_size(SIZE, SIZE)
        .decorations(false)
        .transparent(true)
        .always_on_top(true)
        .visible_on_all_workspaces(true)
        .skip_taskbar(true)
        // Left out of pictures of the screen: agents would take it for part of the app.
        .content_protected(true)
        .resizable(false)
        .focused(false)
        .focusable(false)
        .visible(false)
        .shadow(false)
        .build();
    let window = match built {
        Ok(window) => window,
        Err(e) => return crate::note(&format!("buddy window: {e}")),
    };
    // Never in the way: it takes no clicks and never activates George.
    if let Err(e) = crate::bar::make_panel(&window) {
        crate::note(&format!("buddy panel: {e}"));
    }
    let _ = window.set_ignore_cursor_events(true);

    let app = app.clone();
    std::thread::spawn(move || {
        // Where it is now, which lags behind where the pointer says it should be.
        let mut at_now: Option<(f64, f64)> = None;
        let mut last: Option<(f64, f64)> = None;
        let mut shown = false;
        let mut still = 0u32;
        loop {
            // Smooth while it's moving; once it has caught up, a slower look is enough.
            std::thread::sleep(if !shown {
                std::time::Duration::from_millis(150)
            } else if still > 40 {
                std::time::Duration::from_millis(40)
            } else {
                FRAME
            });
            let Some(window) = app.get_webview_window("buddy") else { return };
            if !ENABLED.load(Ordering::Relaxed) {
                if std::mem::take(&mut shown) {
                    let _ = window.hide();
                    last = None;
                    at_now = None;
                }
                continue;
            }
            let Ok(at) = crate::pointer::desktop::position() else { continue };
            let target = (at.x + OFFSET.0, at.y + OFFSET.1);
            // Starts where the pointer is, then eases after it.
            let from = at_now.unwrap_or(target);
            let (dx, dy) = (target.0 - from.0, target.1 - from.1);
            let near = dx.abs() < 0.4 && dy.abs() < 0.4;
            let place = if near { target } else { (from.0 + dx * EASE, from.1 + dy * EASE) };
            at_now = Some(place);
            still = if near { still.saturating_add(1) } else { 0 };
            // Whole half-points only: the window can't sit finer than that anyway.
            let snapped = ((place.0 * 2.0).round() / 2.0, (place.1 * 2.0).round() / 2.0);
            if last != Some(snapped) {
                last = Some(snapped);
                let _ = window.set_position(Place::new(snapped.0, snapped.1));
            }
            if !shown {
                shown = true;
                let _ = window.show();
            }
        }
    });
}

/// Turn the companion on or off.
#[tauri::command]
pub fn buddy_enabled(on: bool) {
    ENABLED.store(on, Ordering::Relaxed);
}
