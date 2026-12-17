//! The bar: a small strip of glass at the top of the screen where George shows what
//! it hears, does and answers while you're in another app. Its own window, always
//! on top, sized to what it says.

use std::sync::Mutex;

#[cfg(target_os = "macos")]
use tauri::window::{Effect, EffectState, EffectsBuilder};
use tauri::{AppHandle, LogicalPosition, LogicalSize, Manager, WebviewUrl, WebviewWindowBuilder};

#[cfg(target_os = "macos")]
const RADIUS: f64 = 20.0;
/// Below the menu bar, with a little air.
const TOP_GAP: f64 = 8.0;

/// Where its centre sits across the screen, once it's been dragged; None for the middle.
#[derive(Default)]
pub struct BarPlace(Mutex<Option<f64>>);

pub fn create(app: &AppHandle) {
    let built = WebviewWindowBuilder::new(app, "bar", WebviewUrl::App("index.html".into()))
        .title("George")
        .inner_size(320.0, 44.0)
        .decorations(false)
        .transparent(true)
        .always_on_top(true)
        .visible_on_all_workspaces(true)
        .skip_taskbar(true)
        // Left out of pictures of the screen: agents would take it for part of the app.
        .content_protected(true)
        .resizable(false)
        .focused(false)
        // Showing it must never take the keyboard from the window you're typing in:
        // that would also make George think you'd looked away from its own window.
        .focusable(false)
        .visible(false)
        // On Windows a shadow comes with a square frame around the rounded glass.
        .shadow(cfg!(target_os = "macos"))
        .accept_first_mouse(true);
    #[cfg(target_os = "macos")]
    let built = built.effects(EffectsBuilder::new().effect(Effect::Popover).state(EffectState::Active).radius(RADIUS).build());
    let built = built.build();
    match built {
        Ok(window) => {
            if let Err(e) = make_panel(&window) {
                crate::note(&format!("bar panel: {e}"));
            }
        }
        Err(e) => crate::note(&format!("bar window: {e}")),
    }
}

/// Turn the bar into a panel that doesn't activate George when clicked. As a plain
/// window, pressing its mute button would bring the whole app, chat and all, in
/// front of what you were doing. Also lets it sit over apps in full screen.
/// Must run on the main thread, which `create` does.
#[cfg(target_os = "macos")]
pub(crate) fn make_panel(window: &tauri::WebviewWindow) -> Result<(), String> {
    use objc2::runtime::AnyObject;
    const NONACTIVATING_PANEL: usize = 1 << 7;
    const CAN_JOIN_ALL_SPACES: usize = 1 << 0;
    const FULL_SCREEN_AUXILIARY: usize = 1 << 8;
    let ns_window = window.ns_window().map_err(|e| e.to_string())? as *mut AnyObject;
    if ns_window.is_null() {
        return Err("no native window".into());
    }
    unsafe {
        // The style only means something on an NSPanel, so the window becomes one.
        objc2::ffi::object_setClass(ns_window.cast(), (objc2::class!(NSPanel) as *const objc2::runtime::AnyClass).cast());
        let mask: usize = objc2::msg_send![ns_window, styleMask];
        let _: () = objc2::msg_send![ns_window, setStyleMask: mask | NONACTIVATING_PANEL];
        let _: () = objc2::msg_send![ns_window, setFloatingPanel: true];
        let _: () = objc2::msg_send![ns_window, setHidesOnDeactivate: false];
        let _: () = objc2::msg_send![ns_window, setCollectionBehavior: CAN_JOIN_ALL_SPACES | FULL_SCREEN_AUXILIARY];
    }
    Ok(())
}

/// On Windows a window that takes no focus is enough.
#[cfg(windows)]
pub(crate) fn make_panel(_: &tauri::WebviewWindow) -> Result<(), String> {
    Ok(())
}

/// Size the bar to its content and show or hide it. Keeps its centre where it is,
/// so text growing or shrinking doesn't make it wander.
#[tauri::command]
pub fn bar_frame(app: AppHandle, width: f64, height: f64, shown: bool) -> Result<(), String> {
    let window = app.get_webview_window("bar").ok_or("no bar window")?;
    if !shown {
        // Remember where it was dragged to before it goes.
        if window.is_visible().unwrap_or(false) {
            if let (Ok(at), Ok(size), Ok(scale)) = (window.outer_position(), window.outer_size(), window.scale_factor()) {
                let centre = at.to_logical::<f64>(scale).x + size.to_logical::<f64>(scale).width / 2.0;
                *app.state::<BarPlace>().0.lock().map_err(|e| e.to_string())? = Some(centre);
            }
        }
        return window.hide().map_err(|e| e.to_string());
    }
    let monitor = window
        .current_monitor()
        .ok()
        .flatten()
        .or_else(|| window.primary_monitor().ok().flatten())
        .ok_or("no screen")?;
    let scale = monitor.scale_factor();
    let area = monitor.work_area();
    let (left, top) = (area.position.x as f64 / scale, area.position.y as f64 / scale);
    let across = area.size.width as f64 / scale;
    let visible = window.is_visible().unwrap_or(false);
    let centre = if visible {
        window
            .outer_position()
            .ok()
            .zip(window.outer_size().ok())
            .map(|(at, size)| at.to_logical::<f64>(scale).x + size.to_logical::<f64>(scale).width / 2.0)
    } else {
        *app.state::<BarPlace>().0.lock().map_err(|e| e.to_string())?
    }
    .unwrap_or(left + across / 2.0);
    let (width, height) = (width.clamp(80.0, across - 24.0), height.clamp(36.0, 400.0));
    // Kept on the screen, whatever it was dragged to and however wide it's grown.
    let x = (centre - width / 2.0).clamp(left + 12.0, left + across - width - 12.0);
    window.set_size(LogicalSize::new(width, height)).map_err(|e| e.to_string())?;
    window.set_position(LogicalPosition::new(x, top + TOP_GAP)).map_err(|e| e.to_string())?;
    if !visible {
        window.show().map_err(|e| e.to_string())?;
    }
    Ok(())
}
