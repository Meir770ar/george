//! Controller mouse input: from the webview while our window is focused, and
//! from the native watcher (`desktop`) while another app is in front.
#[cfg(target_os = "macos")]
mod mac {
    use std::{ffi::c_void, ptr::null};

    #[derive(Clone, Copy)]
    #[repr(C)]
    pub struct Point { pub x: f64, pub y: f64 }
    #[derive(Clone, Copy)]
    #[repr(C)]
    struct Size { width: f64, height: f64 }
    #[derive(Clone, Copy)]
    #[repr(C)]
    struct Rect { origin: Point, size: Size }

    #[link(name = "CoreGraphics", kind = "framework")]
    extern "C" {
        fn CGEventCreate(source: *const c_void) -> *mut c_void;
        fn CGEventGetLocation(event: *const c_void) -> Point;
        fn CGEventCreateMouseEvent(source: *const c_void, kind: u32, point: Point, button: u32) -> *mut c_void;
        fn CGEventPost(tap: u32, event: *const c_void);
        fn CGPreflightPostEventAccess() -> bool;
        fn CGRequestPostEventAccess() -> bool;
        fn CGGetActiveDisplayList(max: u32, displays: *mut u32, count: *mut u32) -> i32;
        fn CGDisplayBounds(display: u32) -> Rect;
        fn CGEventCreateKeyboardEvent(source: *const c_void, key: u16, down: bool) -> *mut c_void;
        fn CGEventSetFlags(event: *mut c_void, flags: u64);
        fn CGEventKeyboardSetUnicodeString(event: *mut c_void, length: usize, string: *const u16);
        fn CGEventCreateScrollWheelEvent2(source: *const c_void, units: u32, count: u32, wheel1: i32, wheel2: i32, wheel3: i32) -> *mut c_void;
    }
    #[link(name = "CoreFoundation", kind = "framework")]
    extern "C" { fn CFRelease(value: *const c_void); }

    pub fn permission(prompt: bool) -> bool {
        unsafe { if prompt { CGRequestPostEventAccess() } else { CGPreflightPostEventAccess() } }
    }
    pub fn position() -> Result<Point, String> {
        unsafe {
            let event = CGEventCreate(null());
            if event.is_null() { return Err("Couldn't read where the pointer is.".into()); }
            let point = CGEventGetLocation(event);
            CFRelease(event);
            Ok(point)
        }
    }
    fn post(kind: u32, point: Point) -> Result<(), String> {
        unsafe {
            let event = CGEventCreateMouseEvent(null(), kind, point, 0);
            if event.is_null() { return Err("Couldn't move the pointer.".into()); }
            CGEventPost(0, event);
            CFRelease(event);
        }
        Ok(())
    }
    fn clamp_to_screens(point: Point) -> Point {
        let mut displays = [0u32; 32];
        let mut count = 0;
        if unsafe { CGGetActiveDisplayList(32, displays.as_mut_ptr(), &mut count) } != 0 { return point; }
        displays[..(count as usize).min(displays.len())].iter().filter_map(|id| {
            let rect = unsafe { CGDisplayBounds(*id) };
            if rect.size.width < 1.0 || rect.size.height < 1.0 { return None; }
            let candidate = Point {
                x: point.x.clamp(rect.origin.x, rect.origin.x + rect.size.width - 1.0),
                y: point.y.clamp(rect.origin.y, rect.origin.y + rect.size.height - 1.0),
            };
            Some(candidate)
        }).min_by(|a, b| {
            let distance = |p: &Point| (p.x - point.x).powi(2) + (p.y - point.y).powi(2);
            distance(a).total_cmp(&distance(b))
        }).unwrap_or(point)
    }
    /// Mouse buttons for the desktop: 0 left, 1 right.
    const DOWN: [u32; 2] = [1, 3];
    const UP: [u32; 2] = [2, 4];
    const DRAGGED: [u32; 2] = [6, 7];

    /// Move by this much; with a button held it's a drag, so things can be dragged.
    pub fn move_by(dx: f64, dy: f64, held: Option<u32>) -> Result<(), String> {
        let next = clamp_to_screens({
            let p = position()?;
            Point { x: p.x + dx, y: p.y + dy }
        });
        match held {
            Some(b) => post_button(DRAGGED[b as usize], next, b),
            None => post(5, next),
        }
    }
    pub fn button(button: u32, down: bool) -> Result<(), String> {
        let at = position()?;
        let b = button.min(1);
        post_button(if down { DOWN[b as usize] } else { UP[b as usize] }, at, b)
    }
    fn post_button(kind: u32, point: Point, button: u32) -> Result<(), String> {
        unsafe {
            let event = CGEventCreateMouseEvent(null(), kind, point, button);
            if event.is_null() { return Err("Couldn't click.".into()); }
            CGEventPost(0, event);
            CFRelease(event);
        }
        Ok(())
    }
    /// Type text into whatever has focus, in any language, as if from the keyboard.
    pub fn type_text(text: &str) -> Result<(), String> {
        // A keyboard event can carry 20 characters, but a terminal in a web view takes only
        // the first of them. So each goes by itself, as from a keyboard.
        for letter in text.replace(['\n', '\r'], " ").chars() {
            let mut units = [0u16; 2];
            let chunk: &[u16] = letter.encode_utf16(&mut units);
            for down in [true, false] {
                unsafe {
                    let event = CGEventCreateKeyboardEvent(null(), 0, down);
                    if event.is_null() { return Err("Couldn't type.".into()); }
                    // A new event takes on whatever modifiers were last held, even by a
                    // shortcut just pressed. With ⌘ on it, every letter is a shortcut too.
                    CGEventSetFlags(event, 0);
                    CGEventKeyboardSetUnicodeString(event, chunk.len(), chunk.as_ptr());
                    CGEventPost(0, event);
                    CFRelease(event);
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(3));
        }
        Ok(())
    }
    pub fn press_return() -> Result<(), String> {
        for down in [true, false] {
            unsafe {
                let event = CGEventCreateKeyboardEvent(null(), 36, down);
                if event.is_null() { return Err("Couldn't press Return.".into()); }
                CGEventSetFlags(event, 0);
                CGEventPost(0, event);
                CFRelease(event);
            }
        }
        Ok(())
    }
    /// Lines of the wheel; up is positive.
    pub fn scroll(lines: i32) -> Result<(), String> {
        unsafe {
            let event = CGEventCreateScrollWheelEvent2(null(), 1, 1, lines, 0, 0);
            if event.is_null() { return Err("Couldn't scroll.".into()); }
            CGEventPost(0, event);
            CFRelease(event);
        }
        Ok(())
    }

}

/// Whether the pointer is off this window, over the Dock or another app: there the
/// controller's ✕ and ○ are mouse buttons, as they are outside the app.
pub fn outside(window: &tauri::Window) -> bool {
    #[cfg(target_os = "macos")]
    {
        let (Ok(at), Ok(size), Ok(scale), Ok(p)) = (window.outer_position(), window.outer_size(), window.scale_factor(), mac::position()) else {
            return false;
        };
        let (at, size) = (at.to_logical::<f64>(scale), size.to_logical::<f64>(scale));
        p.x < at.x || p.y < at.y || p.x >= at.x + size.width || p.y >= at.y + size.height
    }
    #[cfg(windows)]
    {
        let (Ok(at), Ok(size), Ok(p)) = (window.outer_position(), window.outer_size(), crate::win::position()) else { return false };
        let (x, y) = (p.x as i32, p.y as i32);
        x < at.x || y < at.y || x >= at.x + size.width as i32 || y >= at.y + size.height as i32
    }
}

#[tauri::command]
pub fn controller_pointer_permission(prompt: bool) -> bool {
    #[cfg(target_os = "macos")]
    { mac::permission(prompt) }
    // Windows lets any program move the pointer and type.
    #[cfg(not(target_os = "macos"))]
    { let _ = prompt; true }
}

/// The controller as the mouse while another app is in front, as the webview can't
/// see it then. Off until the app turns it on, following its settings.
pub mod desktop {
    use std::sync::atomic::{AtomicBool, Ordering};

    static ENABLED: AtomicBool = AtomicBool::new(false);

    #[tauri::command]
    pub fn controller_desktop_mouse(enabled: bool) {
        ENABLED.store(enabled, Ordering::Relaxed);
    }

    /// When a dictation was last typed into another app: ✕ soon after sends it.
    static TYPED_AT: std::sync::Mutex<Option<std::time::Instant>> = std::sync::Mutex::new(None);
    pub const TYPED_SENDS: std::time::Duration = std::time::Duration::from_secs(10);

    /// A dictation from △, into the field you're in, in the app in front.
    #[tauri::command]
    pub fn controller_type_text(text: String) -> Result<(), String> {
        if !super::controller_pointer_permission(false) {
            return Err("Typing into another app needs the Accessibility permission for George.".into());
        }
        type_text(&text)?;
        *TYPED_AT.lock().unwrap() = Some(std::time::Instant::now());
        Ok(())
    }

    /// Whether ✕ now sends what was just typed, taking that chance.
    pub fn take_typed() -> bool {
        TYPED_AT.lock().unwrap().take().is_some_and(|at| at.elapsed() < TYPED_SENDS)
    }

    /// Moved on: ✕ is a click again. Says whether there was anything to forget.
    pub fn forget_typed() -> bool {
        TYPED_AT.lock().unwrap().take().is_some()
    }

    pub fn enabled() -> bool {
        ENABLED.load(Ordering::Relaxed) && super::controller_pointer_permission(false)
    }

    /// Screen points a second at full tilt, as in the app.
    const POINTER_SPEED: f64 = 900.0;
    const POINTER_DEAD_ZONE: f64 = 0.18;
    const SCROLL_DEAD_ZONE: f64 = 0.25;
    /// Wheel lines a second at full tilt, and how holding speeds it up.
    const SCROLL_SPEED: f64 = 18.0;
    const SCROLL_ACCEL_AFTER: f64 = 0.5;
    const SCROLL_ACCEL_SECONDS: f64 = 2.5;
    const SCROLL_ACCEL_MAX: f64 = 6.0;

    /// Pointer movement for a stick position (y up), as the app does it: a dead
    /// zone against drift, gentle near the center, fast at full tilt.
    pub fn pointer_delta(x: f64, y: f64, dt: f64) -> (f64, f64) {
        let magnitude = x.hypot(y);
        if !magnitude.is_finite() || magnitude <= POINTER_DEAD_ZONE || dt <= 0.0 {
            return (0.0, 0.0);
        }
        let gain = ((magnitude.min(1.0) - POINTER_DEAD_ZONE) / (1.0 - POINTER_DEAD_ZONE)).powi(2);
        let distance = gain * POINTER_SPEED * dt.min(0.032);
        (x / magnitude * distance, -y / magnitude * distance)
    }

    /// The wheel from the other stick, faster the longer it's held one way.
    #[derive(Default)]
    pub struct Scroll {
        debt: f64,
        held: f64,
        way: f64,
    }

    impl Scroll {
        /// Whole lines to scroll now (up positive), for the stick's y (up positive).
        pub fn step(&mut self, y: f64, dt: f64) -> i32 {
            if y.abs() <= SCROLL_DEAD_ZONE {
                *self = Self::default();
                return 0;
            }
            if y.signum() != self.way {
                *self = Self { way: y.signum(), ..Self::default() };
            }
            self.held += dt;
            let tilt = (y.abs() - SCROLL_DEAD_ZONE) / (1.0 - SCROLL_DEAD_ZONE);
            let ramp = ((self.held - SCROLL_ACCEL_AFTER).max(0.0) / SCROLL_ACCEL_SECONDS).min(1.0);
            self.debt += y.signum() * tilt * tilt * SCROLL_SPEED * (1.0 + ramp * (SCROLL_ACCEL_MAX - 1.0)) * dt;
            let lines = self.debt.trunc();
            self.debt -= lines;
            lines as i32
        }
    }

    #[cfg(target_os = "macos")]
    pub use super::mac::{button, move_by, position, press_return, scroll, type_text};
    #[cfg(windows)]
    pub use crate::win::{button, move_by, position, press_return, scroll, type_text};

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn pointer_ignores_drift_and_goes_up_for_up() {
            assert_eq!(pointer_delta(0.1, 0.1, 0.016), (0.0, 0.0));
            let (dx, dy) = pointer_delta(0.0, 1.0, 0.016);
            assert!(dx.abs() < 1e-9 && dy < -14.0);
        }

        #[test]
        fn scroll_speeds_up_while_held() {
            let mut s = Scroll::default();
            let first: i32 = (0..30).map(|_| s.step(1.0, 1.0 / 60.0)).sum();
            for _ in 0..180 { s.step(1.0, 1.0 / 60.0); }
            let later: i32 = (0..30).map(|_| s.step(1.0, 1.0 / 60.0)).sum();
            assert!(first > 0 && later > first * 4, "{first} then {later}");
            assert_eq!(s.step(0.0, 0.016), 0);
            assert!(Scroll::default().step(-1.0, 0.5) < 0);
        }
    }
}
