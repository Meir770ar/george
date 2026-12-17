//! The macOS side of `recorder.rs`: noticing clicks and keys, and naming what was clicked.
// The same system functions are declared in local_mac.rs with other pointer types.
#![allow(clashing_extern_declarations)]

use super::{Element, Raw};
use core_foundation::base::{CFGetTypeID, CFRelease, CFTypeRef, TCFType};
use core_foundation::string::{CFString, CFStringGetTypeID, CFStringRef};
use std::ffi::c_void;
use std::sync::mpsc::Sender;

type CFMachPortRef = *mut c_void;
type CFRunLoopRef = *mut c_void;
type CFRunLoopSourceRef = *mut c_void;
type CGEventRef = *mut c_void;
type AXUIElementRef = *mut c_void;

#[repr(C)]
#[derive(Clone, Copy)]
struct Point {
    x: f64,
    y: f64,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct Rect {
    origin: Point,
    size: Point,
}

type TapCallback = extern "C" fn(proxy: *mut c_void, kind: u32, event: CGEventRef, info: *mut c_void) -> CGEventRef;

#[link(name = "CoreGraphics", kind = "framework")]
extern "C" {
    fn CGEventTapCreate(tap: u32, place: u32, options: u32, mask: u64, callback: TapCallback, info: *mut c_void) -> CFMachPortRef;
    fn CGEventTapEnable(tap: CFMachPortRef, enable: bool);
    fn CGEventGetLocation(event: *const c_void) -> Point;
    fn CGEventGetIntegerValueField(event: CGEventRef, field: u32) -> i64;
    fn CGEventGetFlags(event: CGEventRef) -> u64;
    fn CGEventKeyboardGetUnicodeString(event: CGEventRef, max: usize, actual: *mut usize, chars: *mut u16);
    fn CGRequestListenEventAccess() -> bool;
    fn CGPreflightScreenCaptureAccess() -> bool;
    fn CGRequestScreenCaptureAccess() -> bool;
    fn CGGetDisplaysWithPoint(point: Point, max: u32, displays: *mut u32, count: *mut u32) -> i32;
    fn CGDisplayBounds(display: u32) -> Rect;
}
#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CFMachPortCreateRunLoopSource(alloc: *const c_void, port: CFMachPortRef, order: isize) -> CFRunLoopSourceRef;
    fn CFRunLoopGetCurrent() -> CFRunLoopRef;
    fn CFRunLoopAddSource(rl: *mut c_void, source: *mut c_void, mode: *const c_void);
    fn CFRunLoopRun();
    fn CFRunLoopStop(rl: CFRunLoopRef);
    static kCFRunLoopCommonModes: CFStringRef;
}
#[link(name = "ApplicationServices", kind = "framework")]
extern "C" {
    fn AXUIElementCreateSystemWide() -> AXUIElementRef;
    fn AXUIElementCopyElementAtPosition(app: AXUIElementRef, x: f32, y: f32, out: *mut AXUIElementRef) -> i32;
    fn AXUIElementCopyAttributeValue(el: AXUIElementRef, attr: CFStringRef, out: *mut CFTypeRef) -> i32;
    fn AXUIElementGetPid(el: AXUIElementRef, pid: *mut i32) -> i32;
    fn AXIsProcessTrusted() -> bool;
}
#[link(name = "Carbon", kind = "framework")]
extern "C" {
    fn IsSecureEventInputEnabled() -> bool;
}

#[link(name = "ApplicationServices", kind = "framework")]
extern "C" {
    static kAXTrustedCheckOptionPrompt: *mut objc2::runtime::AnyObject;
    fn AXIsProcessTrustedWithOptions(options: *mut objc2::runtime::AnyObject) -> bool;
}

/// Have macOS ask for Accessibility, which puts George on its list.
pub fn ask_to_read_names() -> bool {
    unsafe {
        let yes: *mut objc2::runtime::AnyObject = objc2::msg_send![objc2::class!(NSNumber), numberWithBool: true];
        let options: *mut objc2::runtime::AnyObject =
            objc2::msg_send![objc2::class!(NSDictionary), dictionaryWithObject: yes, forKey: kAXTrustedCheckOptionPrompt];
        AXIsProcessTrustedWithOptions(options)
    }
}

/// Whether the names of what's clicked can be read.
pub fn can_read_names() -> bool {
    unsafe { AXIsProcessTrusted() }
}

/// Whether screenshots show the windows. Asks macOS the first time they don't:
/// without this they'd come out as bare wallpaper.
pub fn sees_screen(request: bool) -> bool {
    unsafe { CGPreflightScreenCaptureAccess() || (request && CGRequestScreenCaptureAccess()) }
}

pub fn can_see_screen() -> bool {
    unsafe { CGPreflightScreenCaptureAccess() || CGRequestScreenCaptureAccess() }
}

/// The owners of the ordinary windows on screen.
pub fn apps_on_screen() -> Vec<String> {
    use core_foundation::array::{CFArrayGetCount, CFArrayGetValueAtIndex, CFArrayRef};
    use core_foundation::dictionary::{CFDictionaryGetValue, CFDictionaryRef};
    use core_foundation::number::{kCFNumberSInt32Type, CFNumberGetValue, CFNumberRef};
    #[link(name = "CoreGraphics", kind = "framework")]
    extern "C" {
        fn CGWindowListCopyWindowInfo(options: u32, relative: u32) -> CFArrayRef;
    }
    let mut owners: Vec<String> = Vec::new();
    unsafe {
        // On screen only, without the desktop itself.
        let list = CGWindowListCopyWindowInfo(1 | 16, 0);
        if list.is_null() {
            return owners;
        }
        let (owner_key, layer_key) = (CFString::new("kCGWindowOwnerName"), CFString::new("kCGWindowLayer"));
        for i in 0..CFArrayGetCount(list) {
            let window = CFArrayGetValueAtIndex(list, i) as CFDictionaryRef;
            let layer = CFDictionaryGetValue(window, layer_key.as_CFTypeRef()) as CFNumberRef;
            let mut level = 0i32;
            if !layer.is_null() {
                CFNumberGetValue(layer, kCFNumberSInt32Type, &mut level as *mut i32 as *mut c_void);
            }
            let owner = CFDictionaryGetValue(window, owner_key.as_CFTypeRef()) as CFStringRef;
            // Menu bar extras live on higher levels, and are only icons.
            if level == 0 && !owner.is_null() {
                let name = CFString::wrap_under_get_rule(owner).to_string();
                if !owners.contains(&name) {
                    owners.push(name);
                }
            }
        }
        CFRelease(list as CFTypeRef);
    }
    owners
}

/// The screen a point is on.
pub fn screen_at(x: f64, y: f64) -> Option<[f64; 4]> {
    let (mut id, mut count) = (0u32, 0u32);
    let err = unsafe { CGGetDisplaysWithPoint(Point { x, y }, 1, &mut id, &mut count) };
    (err == 0 && count > 0).then(|| {
        let b = unsafe { CGDisplayBounds(id) };
        [b.origin.x, b.origin.y, b.size.x, b.size.y]
    })
}

const LEFT_DOWN: u32 = 1;
const RIGHT_DOWN: u32 = 3;
const KEY_DOWN: u32 = 10;
const TAP_DISABLED: u32 = 0xFFFF_FFFE;
const TAP_DISABLED_BY_USER: u32 = 0xFFFF_FFFF;

struct Ctx {
    tx: Sender<Raw>,
    port: CFMachPortRef,
}

extern "C" fn on_event(_proxy: *mut c_void, kind: u32, event: CGEventRef, info: *mut c_void) -> CGEventRef {
    let ctx = unsafe { &*(info as *const Ctx) };
    match kind {
        LEFT_DOWN | RIGHT_DOWN => {
            let at = unsafe { CGEventGetLocation(event) };
            let count = unsafe { CGEventGetIntegerValueField(event, 1) };
            let _ = ctx.tx.send(Raw::Click { x: at.x, y: at.y, right: kind == RIGHT_DOWN, count });
        }
        // macOS keeps password fields from us already; this is for good measure.
        KEY_DOWN if unsafe { IsSecureEventInputEnabled() } => {}
        KEY_DOWN => {
            let code = unsafe { CGEventGetIntegerValueField(event, 9) };
            let flags = unsafe { CGEventGetFlags(event) };
            let mut buf = [0u16; 8];
            let mut len = 0usize;
            unsafe { CGEventKeyboardGetUnicodeString(event, buf.len(), &mut len, buf.as_mut_ptr()) };
            let text = String::from_utf16_lossy(&buf[..len.min(buf.len())]);
            let _ = ctx.tx.send(Raw::Key { code, flags, text });
        }
        // macOS turns a slow tap off; turn it back on.
        TAP_DISABLED | TAP_DISABLED_BY_USER => unsafe { CGEventTapEnable(ctx.port, true) },
        _ => {}
    }
    event
}

struct SendPtr(*mut c_void);
unsafe impl Send for SendPtr {}

/// Listen (only listen) to clicks and keys everywhere, on a thread of its own.
/// Returns what stops it.
pub fn listen(tx: Sender<Raw>) -> Result<Box<dyn FnOnce() + Send>, String> {
    let (ready_tx, ready_rx) = std::sync::mpsc::channel::<Result<SendPtr, String>>();
    std::thread::spawn(move || unsafe {
        let ctx = Box::into_raw(Box::new(Ctx { tx, port: std::ptr::null_mut() }));
        let mask = (1u64 << LEFT_DOWN) | (1u64 << RIGHT_DOWN) | (1u64 << KEY_DOWN);
        // Session tap, at the head, listen-only.
        let port = CGEventTapCreate(1, 0, 1, mask, on_event, ctx as *mut c_void);
        if port.is_null() {
            drop(Box::from_raw(ctx));
            // Puts George on the list in System Settings, to be switched on there.
            CGRequestListenEventAccess();
            let _ = ready_tx.send(Err(
                "macOS has to let George see clicks and keys first: turn George on under Privacy & Security, Input Monitoring. Then try again.".into(),
            ));
            let _ = std::process::Command::new("open")
                .arg("x-apple.systempreferences:com.apple.preference.security?Privacy_ListenEvent")
                .status();
            return;
        }
        (*ctx).port = port;
        let source = CFMachPortCreateRunLoopSource(std::ptr::null(), port, 0);
        let rl = CFRunLoopGetCurrent();
        CFRunLoopAddSource(rl, source, kCFRunLoopCommonModes as *const c_void);
        CGEventTapEnable(port, true);
        let _ = ready_tx.send(Ok(SendPtr(rl)));
        CFRunLoopRun();
        CGEventTapEnable(port, false);
        CFRelease(source as CFTypeRef);
        CFRelease(port as CFTypeRef);
        drop(Box::from_raw(ctx));
    });
    let rl = ready_rx.recv().map_err(|e| e.to_string())??;
    Ok(Box::new(move || {
        let rl = rl;
        unsafe { CFRunLoopStop(rl.0) };
    }))
}

fn attr(el: AXUIElementRef, name: &str) -> Option<CFTypeRef> {
    let key = CFString::new(name);
    let mut out: CFTypeRef = std::ptr::null();
    let err = unsafe { AXUIElementCopyAttributeValue(el, key.as_concrete_TypeRef(), &mut out) };
    (err == 0 && !out.is_null()).then_some(out)
}

fn text(el: AXUIElementRef, name: &str) -> String {
    let Some(value) = attr(el, name) else { return String::new() };
    unsafe {
        if CFGetTypeID(value) == CFStringGetTypeID() {
            CFString::wrap_under_create_rule(value as CFStringRef).to_string()
        } else {
            CFRelease(value);
            String::new()
        }
    }
}

fn label_of(el: AXUIElementRef, secret: bool) -> String {
    for key in ["AXTitle", "AXDescription", "AXValue", "AXHelp", "AXIdentifier"] {
        if secret && key == "AXValue" {
            continue;
        }
        let t = text(el, key);
        let t = t.trim();
        if !t.is_empty() {
            return t.chars().take(80).collect();
        }
    }
    String::new()
}

fn app_name(pid: i32) -> String {
    use objc2::runtime::{AnyClass, AnyObject};
    unsafe {
        let Some(cls) = AnyClass::get(c"NSRunningApplication") else { return String::new() };
        let app: *mut AnyObject = objc2::msg_send![cls, runningApplicationWithProcessIdentifier: pid];
        if app.is_null() {
            return String::new();
        }
        nsstring(objc2::msg_send![app, localizedName])
    }
}

unsafe fn nsstring(s: *mut objc2::runtime::AnyObject) -> String {
    if s.is_null() {
        return String::new();
    }
    let c: *const std::ffi::c_char = objc2::msg_send![s, UTF8String];
    if c.is_null() {
        String::new()
    } else {
        std::ffi::CStr::from_ptr(c).to_string_lossy().into_owned()
    }
}

/// The app in front, and whether that's George.
pub fn frontmost() -> (String, bool) {
    use objc2::runtime::{AnyClass, AnyObject};
    unsafe {
        let Some(cls) = AnyClass::get(c"NSWorkspace") else { return Default::default() };
        let ws: *mut AnyObject = objc2::msg_send![cls, sharedWorkspace];
        let app: *mut AnyObject = objc2::msg_send![ws, frontmostApplication];
        if app.is_null() {
            return Default::default();
        }
        let pid: i32 = objc2::msg_send![app, processIdentifier];
        (nsstring(objc2::msg_send![app, localizedName]), pid == std::process::id() as i32)
    }
}

pub fn element_at(x: f64, y: f64) -> Element {
    let mut found = Element::default();
    unsafe {
        let system = AXUIElementCreateSystemWide();
        let mut el: AXUIElementRef = std::ptr::null_mut();
        let err = AXUIElementCopyElementAtPosition(system, x as f32, y as f32, &mut el);
        CFRelease(system as CFTypeRef);
        if err != 0 || el.is_null() {
            found.app = frontmost().0;
            return found;
        }
        let mut pid = 0;
        AXUIElementGetPid(el, &mut pid);
        found.pid = pid;
        if pid == std::process::id() as i32 {
            CFRelease(el as CFTypeRef);
            found.ours = true;
            return found;
        }
        found.app = app_name(pid);
        found.role = text(el, "AXRole");
        found.subrole = text(el, "AXSubrole");
        found.secret = found.subrole == "AXSecureTextField";
        found.label = label_of(el, found.secret);
        if let Some(window) = attr(el, "AXWindow") {
            found.window = label_of(window as AXUIElementRef, false);
            CFRelease(window);
        }
        // Around it: the nearest one with a name of its own says what an unnamed icon
        // or cell is, and all of them say what a press here would really press.
        let mut cur = el;
        for _ in 0..6 {
            let Some(parent) = attr(cur, "AXParent") else { break };
            if cur != el {
                CFRelease(cur as CFTypeRef);
            }
            cur = parent as AXUIElementRef;
            let (role, name) = (text(cur, "AXRole"), label_of(cur, false));
            if matches!(role.as_str(), "AXWebArea" | "AXWindow" | "AXApplication") {
                break;
            }
            if found.inside.is_empty() && !name.is_empty() && name != found.label && name != found.window {
                found.inside = format!("{role} \"{name}\"");
            }
            found.around.push((role, name));
        }
        if cur != el {
            CFRelease(cur as CFTypeRef);
        }
        CFRelease(el as CFTypeRef);
    }
    found
}

/// The screen at a point, written to `path` as a JPEG.
pub fn take_shot(path: &std::path::Path, x: f64, y: f64) {
    let mut cmd = std::process::Command::new("screencapture");
    cmd.args(["-x", "-t", "jpg"]);
    match screen_at(x, y) {
        Some([x, y, w, h]) => cmd.arg(format!("-R{x},{y},{w},{h}")),
        None => cmd.arg("-m"),
    };
    if cmd.arg(path).status().is_ok_and(|s| s.success()) {
        let _ = std::process::Command::new("sips").args(["-Z", "1600"]).arg(path).output();
    }
}

/// Local time as 2026-12-15_15-02-11, without a date crate.
pub fn stamp() -> Option<String> {
    let said = std::process::Command::new("date").arg("+%Y-%m-%d_%H-%M-%S").output().ok().filter(|o| o.status.success())?;
    Some(String::from_utf8_lossy(&said.stdout).trim().to_string())
}
