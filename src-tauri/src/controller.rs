//! A game controller as George's remote. Read natively, so it works whichever app is
//! in front:
//!
//! - R2 + a button, held: talk to George. Let go and it's sent.
//! - R2 + another: stop the answer and the voice.
//! - In George: one button held dictates, others send, cancel or quiet, move between
//!   chats and start a new one, and the left stick scrolls.
//! - In other apps: the right stick is the mouse, ✕ and ○ its buttons, the left
//!   stick scrolls, and the dictate button types into the field you're in.
//!
//! Which button does what is set in Settings; the defaults are in `Map::default`.

use gilrs::{Axis, Button, EventType, Gilrs};
use tauri::{AppHandle, Emitter, Manager};

use crate::pointer::desktop;

#[cfg(windows)]
fn app_active() -> bool {
    crate::win::frontmost().1
}

#[cfg(target_os = "macos")]
fn app_active() -> bool {
    unsafe {
        let me: *mut objc2::runtime::AnyObject = objc2::msg_send![objc2::class!(NSRunningApplication), currentApplication];
        !me.is_null() && objc2::msg_send![me, isActive]
    }
}

fn focused(app: &AppHandle) -> bool {
    app_active() && app.get_webview_window("main").and_then(|w| w.is_focused().ok()).unwrap_or(false)
}

/// In George with the pointer over it, where its own buttons apply. Over the Dock or
/// another app, even with George in front, ✕ and ○ are mouse buttons.
fn in_app(app: &AppHandle) -> bool {
    focused(app) && app.get_webview_window("main").is_some_and(|w| !crate::pointer::outside(&w.as_ref().window()))
}

/// A button by the name Settings knows it by.
fn button_named(name: &str) -> Option<Button> {
    Some(match name {
        "cross" => Button::South,
        "circle" => Button::East,
        "square" => Button::West,
        "triangle" => Button::North,
        "l1" => Button::LeftTrigger,
        "r1" => Button::RightTrigger,
        "l2" => Button::LeftTrigger2,
        "l3" => Button::LeftThumb,
        "r3" => Button::RightThumb,
        "options" => Button::Start,
        "share" => Button::Select,
        "up" => Button::DPadUp,
        "down" => Button::DPadDown,
        "left" => Button::DPadLeft,
        "right" => Button::DPadRight,
        _ => return None,
    })
}

/// Which button does what. `None` leaves an action without a button.
#[derive(Clone, Copy)]
struct Map {
    /// With R2, anywhere.
    talk: Option<Button>,
    stop: Option<Button>,
    /// Held: in George it's sent, elsewhere it's typed.
    dictate: Option<Button>,
    /// In George's window: (button, what the window is told).
    window: [(Option<Button>, &'static str); 5],
    /// Off: George leaves the controller alone altogether.
    enabled: bool,
}

impl Default for Map {
    fn default() -> Self {
        Self {
            talk: Some(Button::East),
            stop: Some(Button::West),
            dictate: Some(Button::North),
            window: [
                (Some(Button::South), "send"),
                (Some(Button::East), "cancel"),
                (Some(Button::LeftTrigger), "prev"),
                (Some(Button::RightTrigger), "next"),
                (Some(Button::Start), "new"),
            ],
            enabled: true,
        }
    }
}

static MAP: std::sync::Mutex<Option<Map>> = std::sync::Mutex::new(None);

fn map() -> Map {
    MAP.lock().ok().and_then(|m| *m).unwrap_or_default()
}

/// Set which button does what, by action name: talk, stop, dictate, send, cancel,
/// prev, next, new. A missing or unknown button leaves that action unbound.
#[tauri::command]
pub fn controller_map(buttons: std::collections::HashMap<String, String>, enabled: bool) {
    let of = |action: &str| buttons.get(action).and_then(|name| button_named(name));
    let map = Map {
        talk: of("talk"),
        stop: of("stop"),
        dictate: of("dictate"),
        window: [(of("send"), "send"), (of("cancel"), "cancel"), (of("prev"), "prev"), (of("next"), "next"), (of("new"), "new")],
        enabled,
    };
    if let Ok(mut slot) = MAP.lock() {
        *slot = Some(map);
    }
}

/// ClaudeNest reads the same controller, and uses it inside its own window. While
/// that window is in front the controller is its, except for the R2 combinations that
/// talk to George and stop it: those are George's everywhere.
#[cfg(target_os = "macos")]
fn claudenest_in_front() -> bool {
    unsafe {
        let workspace: *mut objc2::runtime::AnyObject = objc2::msg_send![objc2::class!(NSWorkspace), sharedWorkspace];
        let front: *mut objc2::runtime::AnyObject = objc2::msg_send![workspace, frontmostApplication];
        if front.is_null() {
            return false;
        }
        let id: *mut objc2::runtime::AnyObject = objc2::msg_send![front, bundleIdentifier];
        if id.is_null() {
            return false;
        }
        let text: *const std::ffi::c_char = objc2::msg_send![id, UTF8String];
        !text.is_null() && std::ffi::CStr::from_ptr(text).to_bytes().starts_with(b"com.claudemanager.desktop")
    }
}

/// ClaudeNest is for the Mac.
#[cfg(windows)]
fn claudenest_in_front() -> bool {
    false
}

pub fn watch(app: AppHandle) {
    std::thread::spawn(move || {
        let mut pads = match Gilrs::new() {
            Ok(pads) => pads,
            Err(e) => {
                eprintln!("[controller] {e}");
                return;
            }
        };
        let mut talking = false;
        let mut typing = false;
        let mut dictating = false;
        let mut mouse_down: Option<u32> = None;
        let mut scroll = desktop::Scroll::default();
        let mut in_front = focused(&app);
        let mut checked = std::time::Instant::now();
        let mut last = std::time::Instant::now();
        let mut theirs = false;
        let mut asked = std::time::Instant::now() - std::time::Duration::from_secs(10);
        loop {
            let map = map();
            // Which app is in front means asking the system: a few times a second is plenty.
            if asked.elapsed() > std::time::Duration::from_millis(300) {
                asked = std::time::Instant::now();
                theirs = claudenest_in_front();
            }
            if !map.enabled || theirs {
                // Not ours right now: drop what comes in, but for talking and stopping.
                while let Some(event) = pads.next_event() {
                    let r2 = map.enabled && pads.gamepad(event.id).is_pressed(Button::RightTrigger2);
                    match event.event {
                        EventType::ButtonPressed(b, _) if r2 && !talking && map.talk == Some(b) => {
                            talking = true;
                            let _ = app.emit("talk:key", true);
                        }
                        EventType::ButtonPressed(b, _) if r2 && map.stop == Some(b) => {
                            let _ = app.emit("pad:stop", ());
                        }
                        EventType::ButtonReleased(b, _) if talking && map.talk == Some(b) => {
                            talking = false;
                            let _ = app.emit("talk:key", false);
                        }
                        EventType::Disconnected if talking => {
                            talking = false;
                            let _ = app.emit("talk:key", false);
                        }
                        _ => {}
                    }
                }
                // Turned off altogether while the button was held.
                if !map.enabled && std::mem::take(&mut talking) {
                    let _ = app.emit("talk:key", false);
                }
                if typing || dictating {
                    let _ = app.emit(if typing { "pad:type" } else { "pad:dictate" }, false);
                    typing = false;
                    dictating = false;
                }
                if let Some(b) = mouse_down.take() {
                    let _ = desktop::button(b, false);
                }
                std::thread::sleep(std::time::Duration::from_millis(20));
                continue;
            }
            while let Some(event) = pads.next_event() {
                let r2 = pads.gamepad(event.id).is_pressed(Button::RightTrigger2);
                let is = |wanted: Option<Button>, got: Button| wanted == Some(got);
                let gone = matches!(event.event, EventType::Disconnected);
                match event.event {
                    // The R2 combos mean the same everywhere.
                    EventType::ButtonPressed(b, _) if r2 && !talking && is(map.talk, b) => {
                        talking = true;
                        let _ = app.emit("talk:key", true);
                        continue;
                    }
                    EventType::ButtonPressed(b, _) if r2 && is(map.stop, b) => {
                        let _ = app.emit("pad:stop", ());
                        continue;
                    }
                    _ => {}
                }
                if talking && (gone || matches!(event.event, EventType::ButtonReleased(b, _) if is(map.talk, b))) {
                    talking = false;
                    let _ = app.emit("talk:key", false);
                    continue;
                }
                // Held: dictate, into George or into the field you're in elsewhere.
                match event.event {
                    EventType::ButtonPressed(b, _) if !r2 && !typing && !dictating && is(map.dictate, b) => {
                        if in_app(&app) {
                            dictating = true;
                            let _ = app.emit("pad:dictate", true);
                        } else {
                            typing = true;
                            let _ = app.emit("pad:type", true);
                        }
                        continue;
                    }
                    EventType::ButtonReleased(..) | EventType::Disconnected
                        if (typing || dictating)
                            && (gone || matches!(event.event, EventType::ButtonReleased(b, _) if is(map.dictate, b))) =>
                    {
                        let _ = app.emit(if typing { "pad:type" } else { "pad:dictate" }, false);
                        typing = false;
                        dictating = false;
                        continue;
                    }
                    _ => {}
                }
                let pressed = matches!(event.event, EventType::ButtonPressed(..));
                let button = match event.event {
                    EventType::ButtonPressed(b, _) | EventType::ButtonReleased(b, _) => Some(b),
                    _ => None,
                };
                let mouse_button = match button {
                    Some(Button::South) => Some(0),
                    Some(Button::East) if !r2 => Some(1),
                    _ => None,
                };
                if let Some(b) = mouse_button {
                    let inside = in_app(&app);
                    // Right after a dictation went into another app, ✕ sends it and ○ lets it be.
                    if pressed && !inside && (b == 0 && desktop::take_typed() || b == 1 && desktop::forget_typed()) {
                        if b == 0 {
                            let _ = desktop::press_return();
                        }
                        continue;
                    }
                    if !pressed && mouse_down == Some(b) {
                        // Let go wherever it is now, even over George.
                        let _ = desktop::button(b, false);
                        mouse_down = None;
                        continue;
                    }
                    if pressed && !inside && mouse_down.is_none() && desktop::enabled() {
                        if desktop::button(b, true).is_ok() {
                            mouse_down = Some(b);
                        }
                        continue;
                    }
                }
                if gone {
                    if let Some(b) = mouse_down.take() {
                        let _ = desktop::button(b, false);
                    }
                }
                if let (true, Some(b)) = (pressed, button) {
                    if !r2 && in_app(&app) {
                        for (wanted, action) in map.window {
                            if wanted == Some(b) {
                                let _ = app.emit("pad:button", action);
                            }
                        }
                    }
                }
            }
            let dt = last.elapsed().as_secs_f64().min(0.05);
            last = std::time::Instant::now();
            let sticks = pads.gamepads().next().map(|(_, pad)| {
                let axis = |a| pad.axis_data(a).map_or(0.0, |d| d.value() as f64);
                (axis(Axis::RightStickX), axis(Axis::RightStickY), axis(Axis::LeftStickY))
            });
            if let Some((rx, ry, ly)) = sticks {
                let (dx, dy) = desktop::pointer_delta(rx, ry, dt);
                let moving = dx != 0.0 || dy != 0.0 || ly.abs() > 0.25;
                // Asking the window costs a trip to the main thread: only while in use, and not every frame.
                if moving && checked.elapsed() > std::time::Duration::from_millis(250) {
                    in_front = focused(&app);
                    checked = std::time::Instant::now();
                }
                if !moving {
                    scroll = Default::default();
                } else if in_front {
                    // In George the left stick scrolls the conversation.
                    let lines = scroll.step(ly, dt);
                    if lines != 0 {
                        let _ = app.emit("pad:scroll", lines);
                    }
                } else if desktop::enabled() {
                    if dx != 0.0 || dy != 0.0 {
                        desktop::forget_typed();
                        let _ = desktop::move_by(dx, dy, mouse_down);
                    }
                    let lines = scroll.step(ly, dt);
                    if lines != 0 {
                        let _ = desktop::scroll(lines);
                    }
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(16));
        }
    });
}
