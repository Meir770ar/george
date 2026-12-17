//! The macOS side of `guard.rs`: an event tap, there only while an agent works.

use std::ffi::c_void;
use std::sync::atomic::{AtomicPtr, Ordering::SeqCst};

use core_foundation::string::CFStringRef;

use super::{saw, Hand, ARMED};

static PORT: AtomicPtr<c_void> = AtomicPtr::new(std::ptr::null_mut());
static LOOP: AtomicPtr<c_void> = AtomicPtr::new(std::ptr::null_mut());

type TapCallback = extern "C" fn(*mut c_void, u32, *mut c_void, *mut c_void) -> *mut c_void;
#[allow(clashing_extern_declarations)]
mod sys {
    use super::*;
    #[link(name = "CoreGraphics", kind = "framework")]
    extern "C" {
        pub fn CGEventTapCreate(tap: u32, place: u32, options: u32, mask: u64, callback: TapCallback, info: *mut c_void) -> *mut c_void;
        pub fn CGEventTapEnable(tap: *mut c_void, enable: bool);
        pub fn CGEventGetIntegerValueField(event: *mut c_void, field: u32) -> i64;
        pub fn CGEventGetFlags(event: *mut c_void) -> u64;
    }
    #[link(name = "CoreFoundation", kind = "framework")]
    extern "C" {
        pub fn CFMachPortCreateRunLoopSource(alloc: *const c_void, port: *mut c_void, order: isize) -> *mut c_void;
        pub fn CFRunLoopGetCurrent() -> *mut c_void;
        pub fn CFRunLoopAddSource(rl: *mut c_void, source: *mut c_void, mode: *const c_void);
        pub fn CFRunLoopRun();
        pub fn CFRunLoopStop(rl: *mut c_void);
        pub fn CFRelease(value: *const c_void);
        pub static kCFRunLoopCommonModes: CFStringRef;
    }
}

const KEY_DOWN: u32 = 10;
const ESCAPE: i64 = 53;

extern "C" fn on_event(_: *mut c_void, kind: u32, event: *mut c_void, _: *mut c_void) -> *mut c_void {
    if kind >= 0xFFFF_FFFE {
        // macOS turns a slow tap off; turn it back on.
        unsafe { sys::CGEventTapEnable(PORT.load(SeqCst), true) };
        return event;
    }
    let field = |f: u32| unsafe { sys::CGEventGetIntegerValueField(event, f) };
    // An event some program made carries that program's id; a real hand's has none.
    if field(41) != 0 {
        return event;
    }
    const SHORTCUT: u64 = 1 << 20 | 1 << 19 | 1 << 18;
    saw(match kind {
        KEY_DOWN if field(9) == ESCAPE => Hand::Escape { repeat: field(8) != 0 },
        KEY_DOWN => Hand::Key { shortcut: unsafe { sys::CGEventGetFlags(event) } & SHORTCUT != 0 },
        // Moved, or dragged.
        5..=7 => Hand::Moved(field(4).abs() + field(5).abs()),
        _ => Hand::Pressed,
    });
    event
}

pub fn stop() {
    let running = LOOP.swap(std::ptr::null_mut(), SeqCst);
    if !running.is_null() {
        unsafe { sys::CFRunLoopStop(running) };
    }
}

pub fn start() {
    std::thread::spawn(|| unsafe {
        // Button presses, movement and drags, the wheel, and keys.
        let mask = [1u64, 3, 5, 6, 7, 10, 22, 25].iter().fold(0u64, |m, k| m | 1 << k);
        let port = sys::CGEventTapCreate(1, 0, 1, mask, on_event, std::ptr::null_mut());
        if port.is_null() {
            ARMED.store(false, SeqCst);
            return crate::note("guard: macOS won't let George notice the mouse and keyboard");
        }
        PORT.store(port, SeqCst);
        let source = sys::CFMachPortCreateRunLoopSource(std::ptr::null(), port, 0);
        let me = sys::CFRunLoopGetCurrent();
        sys::CFRunLoopAddSource(me, source, sys::kCFRunLoopCommonModes as *const c_void);
        LOOP.store(me, SeqCst);
        // Turned off again before it got here.
        if ARMED.load(SeqCst) {
            sys::CFRunLoopRun();
        }
        sys::CGEventTapEnable(port, false);
        sys::CFRelease(source);
        sys::CFRelease(port);
    });
}
