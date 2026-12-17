//! Windows: the mouse and keyboard, what's in front and what things are called, pictures
//! of the screen, and voices. The same jobs the `*_mac.rs` files do on a Mac, in the same
//! words: roles are called as macOS calls them, and keys have the codes of a Mac's
//! keyboard, so that everything above this file is one and the same.

use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::path::Path;
use std::sync::mpsc::{channel, Sender};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use windows::core::{BOOL, BSTR, HSTRING, PCWSTR, PWSTR};
use windows::Win32::Foundation::{CloseHandle, HANDLE, HGLOBAL, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Globalization::GetUserDefaultLocaleName;
use windows::Win32::Graphics::Dwm::{DwmGetWindowAttribute, DWMWA_CLOAKED, DWMWA_EXTENDED_FRAME_BOUNDS};
use windows::Win32::Graphics::Gdi::{
    CreateCompatibleBitmap, CreateCompatibleDC, DeleteDC, DeleteObject, GetDC, GetDIBits, GetMonitorInfoW, MonitorFromPoint, ReleaseDC, SelectObject, SetStretchBltMode,
    StretchBlt, BITMAPINFO, BITMAPINFOHEADER, BI_RGB, CAPTUREBLT, DIB_RGB_COLORS, HALFTONE, MONITORINFO, MONITOR_DEFAULTTONULL, ROP_CODE, SRCCOPY,
};
use windows::Win32::Media::Audio::{PlaySoundW, SND_FILENAME, SND_MEMORY, SND_NODEFAULT, SND_SYNC};
use windows::Win32::Storage::FileSystem::{GetFileVersionInfoSizeW, GetFileVersionInfoW, VerQueryValueW};
use windows::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED};
use windows::Win32::System::DataExchange::{CloseClipboard, CountClipboardFormats, EmptyClipboard, GetClipboardData, IsClipboardFormatAvailable, OpenClipboard, RegisterClipboardFormatW, SetClipboardData};
use windows::Win32::System::Memory::{GlobalAlloc, GlobalLock, GlobalUnlock, GMEM_MOVEABLE};
use windows::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_SZ};
use windows::Win32::System::SystemInformation::GetLocalTime;
use windows::Win32::System::Threading::{GetCurrentThreadId, OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION};
use windows::Win32::UI::Accessibility::{
    CUIAutomation8, IUIAutomation, IUIAutomation2, IUIAutomationElement, IUIAutomationTextPattern, IUIAutomationTreeWalker, IUIAutomationValuePattern, UIA_ButtonControlTypeId,
    UIA_CheckBoxControlTypeId, UIA_ComboBoxControlTypeId, UIA_DataItemControlTypeId, UIA_DocumentControlTypeId, UIA_EditControlTypeId, UIA_GroupControlTypeId,
    UIA_HyperlinkControlTypeId, UIA_ImageControlTypeId, UIA_ListControlTypeId, UIA_ListItemControlTypeId, UIA_MenuBarControlTypeId, UIA_MenuControlTypeId,
    UIA_MenuItemControlTypeId, UIA_PaneControlTypeId, UIA_RadioButtonControlTypeId, UIA_SliderControlTypeId, UIA_SplitButtonControlTypeId, UIA_TabItemControlTypeId,
    UIA_TextControlTypeId, UIA_TextPatternId, UIA_TreeItemControlTypeId, UIA_ValuePatternId, UIA_WindowControlTypeId, UIA_CONTROLTYPE_ID,
};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, GetDoubleClickTime, GetKeyboardLayout, MapVirtualKeyW, SendInput, ToUnicodeEx, INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT,
    KEYBD_EVENT_FLAGS, KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, MAPVK_VK_TO_VSC, MOUSEEVENTF_ABSOLUTE, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP,
    MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_VIRTUALDESK, MOUSEEVENTF_WHEEL, MOUSEINPUT, MOUSE_EVENT_FLAGS, VIRTUAL_KEY,
};
use windows::Win32::UI::Shell::ShellExecuteW;
use windows::Win32::UI::WindowsAndMessaging::{
    CallNextHookEx, DispatchMessageW, EnumWindows, GetCursorPos, GetForegroundWindow, GetMessageW, GetSystemMetrics, GetWindowLongW, GetWindowRect, GetWindowTextW,
    GetWindowThreadProcessId, IsIconic, IsWindowVisible, PostThreadMessageW, SetForegroundWindow, SetWindowsHookExW, ShowWindow, UnhookWindowsHookEx, GWL_EXSTYLE,
    KBDLLHOOKSTRUCT, LLKHF_INJECTED, LLKHF_UP, LLMHF_INJECTED, MSG, MSLLHOOKSTRUCT, SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN, SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN,
    SW_RESTORE, SW_SHOWNORMAL, WH_KEYBOARD_LL, WH_MOUSE_LL, WM_LBUTTONDOWN, WM_MBUTTONDOWN, WM_MOUSEHWHEEL, WM_MOUSEMOVE, WM_MOUSEWHEEL, WM_QUIT, WM_RBUTTONDOWN,
    WS_EX_TOOLWINDOW,
};

use crate::local::{Focus, FrontContext};
use crate::recorder::{Element, Raw};

const UNICODE_TEXT: u32 = 13;
const CMD: u64 = 1 << 20;
const ALT: u64 = 1 << 19;
const CTRL: u64 = 1 << 18;
const SHIFT: u64 = 1 << 17;

/* ── The mouse and the keyboard ── */

#[derive(Clone, Copy)]
pub struct Point {
    pub x: f64,
    pub y: f64,
}

pub fn position() -> Result<Point, String> {
    let mut at = POINT::default();
    unsafe { GetCursorPos(&mut at) }.map_err(|_| "Couldn't read where the pointer is.".to_string())?;
    Ok(Point { x: f64::from(at.x), y: f64::from(at.y) })
}

fn send(inputs: &[INPUT]) -> Result<(), String> {
    let taken = unsafe { SendInput(inputs, std::mem::size_of::<INPUT>() as i32) };
    if taken as usize == inputs.len() {
        Ok(())
    } else {
        // A program run as administrator takes nothing from one that isn't.
        Err("Windows didn't let George use the mouse or keyboard there. The app in front may be running as administrator.".into())
    }
}

fn mouse_input(flags: MOUSE_EVENT_FLAGS, x: i32, y: i32, data: i32) -> INPUT {
    INPUT { r#type: INPUT_MOUSE, Anonymous: INPUT_0 { mi: MOUSEINPUT { dx: x, dy: y, mouseData: data as u32, dwFlags: flags, time: 0, dwExtraInfo: 0 } } }
}

/// All the screens together: corner and size.
fn desktop() -> (i32, i32, i32, i32) {
    unsafe { (GetSystemMetrics(SM_XVIRTUALSCREEN), GetSystemMetrics(SM_YVIRTUALSCREEN), GetSystemMetrics(SM_CXVIRTUALSCREEN).max(1), GetSystemMetrics(SM_CYVIRTUALSCREEN).max(1)) }
}

pub fn move_to(x: f64, y: f64) -> Result<(), String> {
    let (left, top, w, h) = desktop();
    // Told in 65536ths of the desktop, and aimed at the middle of the pixel.
    let part = |at: f64, from: i32, size: i32| (((at.round() - f64::from(from)).clamp(0.0, f64::from(size - 1)) + 0.5) * 65536.0 / f64::from(size)) as i32;
    send(&[mouse_input(MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK, part(x, left, w), part(y, top, h), 0)])?;
    // Apps that watch for hovering need a moment to notice the pointer.
    std::thread::sleep(Duration::from_millis(15));
    Ok(())
}

/// Move by this much. With a button held it's a drag; Windows knows that by itself.
pub fn move_by(dx: f64, dy: f64, _held: Option<u32>) -> Result<(), String> {
    let at = position()?;
    let (left, top, w, h) = desktop();
    let part = |at: f64, from: i32, size: i32| (((at.round() - f64::from(from)).clamp(0.0, f64::from(size - 1)) + 0.5) * 65536.0 / f64::from(size)) as i32;
    send(&[mouse_input(MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK, part(at.x + dx, left, w), part(at.y + dy, top, h), 0)])
}

pub fn button(button: u32, down: bool) -> Result<(), String> {
    let flags = match (button, down) {
        (0, true) => MOUSEEVENTF_LEFTDOWN,
        (0, false) => MOUSEEVENTF_LEFTUP,
        (_, true) => MOUSEEVENTF_RIGHTDOWN,
        (_, false) => MOUSEEVENTF_RIGHTUP,
    };
    send(&[mouse_input(flags, 0, 0, 0)])
}

/// Click where the pointer is.
pub fn click_here(right: bool, count: i64) -> Result<(), String> {
    for _ in 0..count {
        button(u32::from(right), true)?;
        std::thread::sleep(Duration::from_millis(20));
        button(u32::from(right), false)?;
        std::thread::sleep(Duration::from_millis(20));
    }
    Ok(())
}

/// Click at a point, and leave the pointer there.
pub fn press_at(x: f64, y: f64, right: bool, count: i64) -> Result<(), String> {
    move_to(x, y)?;
    click_here(right, count)
}

pub fn drag(from: (f64, f64), to: (f64, f64)) -> Result<(), String> {
    const STEPS: i32 = 14;
    move_to(from.0, from.1)?;
    button(0, true)?;
    let mut moved = Ok(());
    for i in 1..=STEPS {
        let part = f64::from(i) / f64::from(STEPS);
        moved = moved.and_then(|()| move_to(from.0 + (to.0 - from.0) * part, from.1 + (to.1 - from.1) * part));
    }
    // Let go whatever happened on the way.
    button(0, false).and(moved)
}

/// Lines of the wheel; up is positive. A notch of a PC's wheel is three.
pub fn scroll(lines: i32) -> Result<(), String> {
    send(&[mouse_input(MOUSEEVENTF_WHEEL, 0, 0, lines * 40)])
}

fn key_input(key: u16, scan: u16, flags: KEYBD_EVENT_FLAGS) -> INPUT {
    INPUT { r#type: INPUT_KEYBOARD, Anonymous: INPUT_0 { ki: KEYBDINPUT { wVk: VIRTUAL_KEY(key), wScan: scan, dwFlags: flags, time: 0, dwExtraInfo: 0 } } }
}

/// One character after another, as if from the keyboard, this long apart.
fn type_keys(text: &str, apart: Duration) -> Result<(), String> {
    for unit in text.encode_utf16() {
        send(&[key_input(0, unit, KEYEVENTF_UNICODE), key_input(0, unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)])?;
        std::thread::sleep(apart);
    }
    Ok(())
}

/// Put text in by way of the clipboard, and leave the clipboard as it was. False if it
/// couldn't be, and nothing was done.
fn paste(text: &str) -> bool {
    unsafe {
        let open = || (0..20).any(|_| OpenClipboard(None).is_ok() || { std::thread::sleep(Duration::from_millis(10)); false });
        if !open() {
            return false;
        }
        // Only text can be put back. Anything else there, such as a picture, is worth more
        // than a quicker way to type.
        let had = IsClipboardFormatAvailable(UNICODE_TEXT).is_ok();
        if !had && CountClipboardFormats() > 0 {
            let _ = CloseClipboard();
            return false;
        }
        let before = if had { GetClipboardData(UNICODE_TEXT).ok().and_then(|data| {
            let at = GlobalLock(HGLOBAL(data.0)) as *const u16;
            let text = (!at.is_null()).then(|| PCWSTR(at).to_string().ok()).flatten();
            let _ = GlobalUnlock(HGLOBAL(data.0));
            text
        }) } else { None };
        let put = |text: Option<&str>| {
            let _ = EmptyClipboard();
            let Some(text) = text else { return true };
            let units: Vec<u16> = text.encode_utf16().chain([0]).collect();
            let Ok(room) = GlobalAlloc(GMEM_MOVEABLE, units.len() * 2) else { return false };
            let at = GlobalLock(room) as *mut u16;
            if at.is_null() {
                return false;
            }
            std::ptr::copy_nonoverlapping(units.as_ptr(), at, units.len());
            let _ = GlobalUnlock(room);
            // Kept out of the history that Win+V shows, and off the user's other computers.
            let hide = RegisterClipboardFormatW(windows::core::w!("ExcludeClipboardContentFromMonitorProcessing"));
            if let Ok(mark) = GlobalAlloc(GMEM_MOVEABLE, 4) {
                let _ = SetClipboardData(hide, Some(HANDLE(mark.0)));
            }
            SetClipboardData(UNICODE_TEXT, Some(HANDLE(room.0))).is_ok()
        };
        let ready = put(Some(text));
        let _ = CloseClipboard();
        let pasted = ready && press(CTRL, 9).is_ok();
        // The app takes it when it gets round to it.
        std::thread::sleep(Duration::from_millis(if pasted { 350 } else { 0 }));
        if open() {
            put(before.as_deref());
            let _ = CloseClipboard();
        }
        pasted
    }
}

/// Type text into whatever has focus, in any language. Typed quickly, some apps lose and
/// repeat letters (Windows 11's Notepad at less than 25 ms a letter), so more than a few
/// are pasted.
pub fn type_text(text: &str) -> Result<(), String> {
    let text = text.replace(['\n', '\r'], " ");
    if text.chars().count() > 3 && paste(&text) {
        return Ok(());
    }
    type_keys(&text, Duration::from_millis(25))
}

pub fn press_return() -> Result<(), String> {
    press(0, 36)
}

/// A Mac's key codes, and the same keys on a PC. Windows' codes for letters go by what the
/// key types, so they're right on any layout.
const KEYS: &[(u16, u16)] = &[
    (0, 0x41), (11, 0x42), (8, 0x43), (2, 0x44), (14, 0x45), (3, 0x46), (5, 0x47), (4, 0x48), (34, 0x49), (38, 0x4A), (40, 0x4B), (37, 0x4C), (46, 0x4D),
    (45, 0x4E), (31, 0x4F), (35, 0x50), (12, 0x51), (15, 0x52), (1, 0x53), (17, 0x54), (32, 0x55), (9, 0x56), (13, 0x57), (7, 0x58), (16, 0x59), (6, 0x5A),
    (29, 0x30), (18, 0x31), (19, 0x32), (20, 0x33), (21, 0x34), (23, 0x35), (22, 0x36), (26, 0x37), (28, 0x38), (25, 0x39),
    (24, 0xBB), (27, 0xBD), (30, 0xDD), (33, 0xDB), (39, 0xDE), (41, 0xBA), (42, 0xDC), (43, 0xBC), (44, 0xBF), (47, 0xBE), (50, 0xC0),
    (36, 0x0D), (48, 0x09), (49, 0x20), (51, 0x08), (53, 0x1B), (117, 0x2E), (123, 0x25), (126, 0x26), (124, 0x27), (125, 0x28), (115, 0x24), (119, 0x23), (116, 0x21), (121, 0x22),
    (122, 0x70), (120, 0x71), (99, 0x72), (118, 0x73), (96, 0x74), (97, 0x75), (98, 0x76), (100, 0x77), (101, 0x78), (109, 0x79), (103, 0x7A), (111, 0x7B),
];

/// Press a key, with the modifiers in `flags` held.
pub fn press(flags: u64, key: u16) -> Result<(), String> {
    let key = KEYS.iter().find(|(mac, _)| *mac == key).map(|(_, pc)| *pc).ok_or("that key isn't on a PC")?;
    let mut keys: Vec<u16> = [(CTRL, 0x11), (ALT, 0x12), (SHIFT, 0x10), (CMD, 0x5B)].iter().filter(|(flag, _)| flags & flag != 0).map(|(_, key)| *key).collect();
    keys.push(key);
    let one = |key: u16, up: bool| {
        // The arrows and their neighbours, and the Windows key, share codes with the number pad.
        let mut how = if matches!(key, 0x21..=0x28 | 0x2E | 0x5B) { KEYEVENTF_EXTENDEDKEY } else { KEYBD_EVENT_FLAGS(0) };
        if up {
            how |= KEYEVENTF_KEYUP;
        }
        key_input(key, unsafe { MapVirtualKeyW(u32::from(key), MAPVK_VK_TO_VSC) } as u16, how)
    };
    let all: Vec<INPUT> = keys.iter().map(|k| one(*k, false)).chain(keys.iter().rev().map(|k| one(*k, true))).collect();
    send(&all)
}

/// Windows works this out by itself.
pub fn learn_layout() {}

pub fn key_typing(_: char) -> Option<u16> {
    None
}

/* ── Noticing the mouse and the keyboard ── */

pub enum Input {
    Key { key: u32, scan: u32, flags: u64, shortcut: bool, repeat: bool, injected: bool },
    Button { x: i32, y: i32, right: bool, middle: bool, injected: bool },
    Move { x: i32, y: i32, injected: bool },
    Wheel { injected: bool },
}

thread_local! {
    static TELL: RefCell<Option<Box<dyn Fn(Input)>>> = const { RefCell::new(None) };
    static HELD: Cell<u32> = const { Cell::new(0) };
}

/// Being told of input, until it's dropped.
pub struct Watch(u32);

impl Drop for Watch {
    fn drop(&mut self) {
        let _ = unsafe { PostThreadMessageW(self.0, WM_QUIT, WPARAM(0), LPARAM(0)) };
    }
}

fn tell(input: Input) {
    TELL.with_borrow(|tell| {
        if let Some(tell) = tell {
            tell(input);
        }
    });
}

unsafe extern "system" fn on_key(code: i32, what: WPARAM, about: LPARAM) -> LRESULT {
    if code >= 0 {
        let about = &*(about.0 as *const KBDLLHOOKSTRUCT);
        if about.flags.contains(LLKHF_UP) {
            HELD.set(0);
        } else {
            let down = |key: i32| GetAsyncKeyState(key) < 0;
            let flags = [(0x11, CTRL), (0x12, ALT), (0x10, SHIFT), (0x5B, CMD), (0x5C, CMD)].iter().filter(|(key, _)| down(*key)).fold(0, |f, (_, flag)| f | flag);
            let repeat = HELD.replace(about.vkCode) == about.vkCode;
            let modifier = matches!(about.vkCode, 0x10..=0x12 | 0x5B | 0x5C | 0xA0..=0xA5);
            tell(Input::Key { key: about.vkCode, scan: about.scanCode, flags, shortcut: modifier || flags & (CTRL | ALT | CMD) != 0, repeat, injected: about.flags.contains(LLKHF_INJECTED) });
        }
    }
    CallNextHookEx(None, code, what, about)
}

unsafe extern "system" fn on_mouse(code: i32, what: WPARAM, about: LPARAM) -> LRESULT {
    if code >= 0 {
        let about = &*(about.0 as *const MSLLHOOKSTRUCT);
        let (POINT { x, y }, injected) = (about.pt, about.flags & LLMHF_INJECTED != 0);
        match what.0 as u32 {
            WM_MOUSEMOVE => tell(Input::Move { x, y, injected }),
            WM_MOUSEWHEEL | WM_MOUSEHWHEEL => tell(Input::Wheel { injected }),
            kind @ (WM_LBUTTONDOWN | WM_RBUTTONDOWN | WM_MBUTTONDOWN) => tell(Input::Button { x, y, right: kind == WM_RBUTTONDOWN, middle: kind == WM_MBUTTONDOWN, injected }),
            _ => {}
        }
    }
    CallNextHookEx(None, code, what, about)
}

/// Be told of every key and every move of the mouse. `with` has to be quick: everything
/// the user does waits for it.
pub fn watch_input(with: impl Fn(Input) + Send + 'static) -> Option<Watch> {
    let (ready, started) = channel();
    std::thread::spawn(move || unsafe {
        TELL.set(Some(Box::new(with)));
        let keys = SetWindowsHookExW(WH_KEYBOARD_LL, Some(on_key), None, 0);
        let mouse = SetWindowsHookExW(WH_MOUSE_LL, Some(on_mouse), None, 0);
        let _ = ready.send((keys.is_ok() && mouse.is_ok()).then(|| GetCurrentThreadId()));
        if keys.is_ok() && mouse.is_ok() {
            let mut message = MSG::default();
            while GetMessageW(&mut message, None, 0, 0).0 > 0 {
                DispatchMessageW(&message);
            }
        }
        for hook in [keys, mouse].into_iter().flatten() {
            let _ = UnhookWindowsHookEx(hook);
        }
    });
    started.recv().ok().flatten().map(Watch)
}

/// For a recording: clicks and keys everywhere. Returns what stops it.
pub fn listen(tx: Sender<Raw>) -> Result<Box<dyn FnOnce() + Send>, String> {
    let (seen, coming) = channel::<Raw>();
    // Asking whether it's a password field takes too long to do while the key waits.
    std::thread::spawn(move || {
        let mut secret = (Instant::now() - Duration::from_secs(1), false);
        for raw in coming {
            if matches!(raw, Raw::Key { .. }) {
                if secret.0.elapsed() > Duration::from_millis(250) {
                    secret = (Instant::now(), typing_is_secret());
                }
                if secret.1 {
                    continue;
                }
            } else {
                // The click may have moved the keyboard elsewhere.
                secret.0 = Instant::now() - Duration::from_secs(1);
            }
            if tx.send(raw).is_err() {
                return;
            }
        }
    });
    let last: Cell<(Option<Instant>, i32, i32, i64)> = Cell::new((None, 0, 0, 0));
    let watch = watch_input(move |input| match input {
        Input::Button { x, y, right, middle: false, .. } => {
            let (at, lx, ly, count) = last.get();
            let again = !right && at.is_some_and(|at| at.elapsed().as_millis() < u128::from(unsafe { GetDoubleClickTime() })) && (x - lx).abs() < 5 && (y - ly).abs() < 5;
            let count = if again { count + 1 } else { 1 };
            last.set((Some(Instant::now()), x, y, count));
            let _ = seen.send(Raw::Click { x: f64::from(x), y: f64::from(y), right, count });
        }
        Input::Key { key, scan, flags, .. } if !matches!(key, 0x10..=0x12 | 0x5B | 0x5C | 0xA0..=0xA5) => {
            let code = KEYS.iter().find(|(_, pc)| u32::from(*pc) == key).map_or(-1, |(mac, _)| i64::from(*mac));
            let _ = seen.send(Raw::Key { code, flags, text: if flags & (CTRL | CMD) == 0 { typed(key, scan, flags) } else { String::new() } });
        }
        _ => {}
    });
    let watch = watch.ok_or("Windows didn't let George see clicks and keys.")?;
    Ok(Box::new(move || drop(watch)))
}

/// What a key types, on the keyboard of the window in front.
fn typed(key: u32, scan: u32, flags: u64) -> String {
    unsafe {
        let layout = GetKeyboardLayout(GetWindowThreadProcessId(GetForegroundWindow(), None));
        let mut state = [0u8; 256];
        if flags & SHIFT != 0 {
            state[0x10] = 0x80;
        }
        state[0x14] = (GetAsyncKeyState(0x14) & 1) as u8;
        let mut text = [0u16; 8];
        // 4: leave the keyboard as it was, so an accent waiting for its letter still gets it.
        let length = ToUnicodeEx(key, scan, &state, &mut text, 4, Some(layout));
        String::from_utf16_lossy(&text[..usize::try_from(length).unwrap_or(0).min(text.len())])
    }
}

/* ── Windows and apps ── */

struct Window {
    handle: HWND,
    pid: u32,
    title: String,
    /// The program's file name, in lower case: "chrome.exe".
    program: String,
    /// What people call it: "Google Chrome".
    app: String,
}

fn text_of(read: impl FnOnce(&mut [u16]) -> i32) -> String {
    let mut text = [0u16; 512];
    let length = read(&mut text);
    String::from_utf16_lossy(&text[..usize::try_from(length).unwrap_or(0).min(text.len())])
}

fn program_path(pid: u32) -> String {
    unsafe {
        let Ok(process) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) else { return String::new() };
        let (mut path, mut length) = ([0u16; 1024], 1024u32);
        let read = QueryFullProcessImageNameW(process, PROCESS_NAME_WIN32, PWSTR(path.as_mut_ptr()), &mut length);
        let _ = CloseHandle(process);
        if read.is_ok() { String::from_utf16_lossy(&path[..length as usize]) } else { String::new() }
    }
}

/// A program's own name for itself, such as "Google Chrome" for chrome.exe.
fn described(path: &str) -> String {
    static KNOWN: Mutex<Option<HashMap<String, String>>> = Mutex::new(None);
    if let Some(name) = KNOWN.lock().ok().and_then(|k| k.as_ref()?.get(path).cloned()) {
        return name;
    }
    let stem = Path::new(path).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let read = || unsafe {
        let file = HSTRING::from(path);
        let size = GetFileVersionInfoSizeW(&file, None);
        if size == 0 {
            return None;
        }
        let mut about = vec![0u8; size as usize];
        GetFileVersionInfoW(&file, None, size, about.as_mut_ptr().cast()).ok()?;
        let find = |what: &str| {
            let (mut at, mut length) = (std::ptr::null_mut(), 0u32);
            VerQueryValueW(about.as_ptr().cast(), &HSTRING::from(what), &mut at, &mut length).as_bool().then_some((at, length as usize)).filter(|(at, n)| !at.is_null() && *n > 0)
        };
        let (language, _) = find("\\VarFileInfo\\Translation")?;
        let [language, page] = *(language as *const [u16; 2]);
        let (name, length) = find(&format!("\\StringFileInfo\\{language:04x}{page:04x}\\FileDescription"))?;
        let name = String::from_utf16_lossy(std::slice::from_raw_parts(name as *const u16, length));
        Some(name.trim_end_matches('\0').trim().to_string()).filter(|n| !n.is_empty())
    };
    let name = read().unwrap_or(stem);
    if let Ok(mut known) = KNOWN.lock() {
        known.get_or_insert_default().insert(path.to_string(), name.clone());
    }
    name
}

fn window(handle: HWND) -> Window {
    let mut pid = 0;
    unsafe { GetWindowThreadProcessId(handle, Some(&mut pid)) };
    let title = text_of(|t| unsafe { GetWindowTextW(handle, t) });
    let path = program_path(pid);
    let program = path.rsplit('\\').next().unwrap_or_default().to_lowercase();
    // Windows' own newer apps all live in one program's windows, named after them.
    let app = if program == "applicationframehost.exe" { title.clone() } else { described(&path) };
    Window { handle, pid, title, program, app }
}

/// The ordinary windows that are open, from the front to the back.
fn windows() -> Vec<Window> {
    unsafe extern "system" fn add(handle: HWND, into: LPARAM) -> BOOL {
        let all = &mut *(into.0 as *mut Vec<HWND>);
        let mut cloaked = 0u32;
        let _ = DwmGetWindowAttribute(handle, DWMWA_CLOAKED, (&mut cloaked as *mut u32).cast(), 4);
        // Cloaked ones are there and can't be seen: on another desktop, or an app asleep.
        if IsWindowVisible(handle).as_bool() && cloaked == 0 && GetWindowLongW(handle, GWL_EXSTYLE) as u32 & WS_EX_TOOLWINDOW.0 == 0 {
            all.push(handle);
        }
        true.into()
    }
    let mut all: Vec<HWND> = Vec::new();
    let _ = unsafe { EnumWindows(Some(add), LPARAM(&mut all as *mut Vec<HWND> as isize)) };
    all.into_iter().map(window).filter(|w| !w.title.is_empty()).collect()
}

fn in_front() -> Option<Window> {
    let handle = unsafe { GetForegroundWindow() };
    (!handle.is_invalid()).then(|| window(handle))
}

/// The app in front, and whether that's George.
pub fn frontmost() -> (String, bool) {
    in_front().map(|w| (w.app, w.pid == std::process::id())).unwrap_or_default()
}

pub fn front_app() -> String {
    frontmost().0
}

/// The apps with a window on screen now, by name and by what their windows are called.
pub fn apps_on_screen() -> Vec<String> {
    windows().into_iter().filter(|w| !unsafe { IsIconic(w.handle) }.as_bool()).map(|w| w.app).collect()
}

/// The middle of the window in front, in pixels.
pub fn front_window_centre() -> Option<(f64, f64)> {
    let front = in_front()?;
    let mut at = RECT::default();
    unsafe {
        // Without the invisible border around it.
        if DwmGetWindowAttribute(front.handle, DWMWA_EXTENDED_FRAME_BOUNDS, (&mut at as *mut RECT).cast(), std::mem::size_of::<RECT>() as u32).is_err() {
            GetWindowRect(front.handle, &mut at).ok()?;
        }
    }
    Some((f64::from(at.left + at.right) / 2.0, f64::from(at.top + at.bottom) / 2.0))
}

fn show(handle: HWND) -> bool {
    let front = || unsafe { GetForegroundWindow() } == handle;
    unsafe {
        if IsIconic(handle).as_bool() {
            let _ = ShowWindow(handle, SW_RESTORE);
        }
    }
    // Windows lets only the program that was last used put a window in front. An empty
    // move of the mouse makes that George; failing that, letting go of Alt does.
    for nudge in [None, Some(0x1B), Some(0x12)] {
        if front() {
            return true;
        }
        match nudge {
            None => drop(send(&[mouse_input(MOUSEEVENTF_MOVE, 0, 0, 0)])),
            // The Start menu stays over everything until it's closed.
            Some(0x1B) if !in_front().is_some_and(|w| matches!(w.program.as_str(), "searchhost.exe" | "startmenuexperiencehost.exe")) => continue,
            Some(key) => drop(send(&[key_input(key, 0, KEYBD_EVENT_FLAGS(0)), key_input(key, 0, KEYEVENTF_KEYUP)])),
        }
        let _ = unsafe { SetForegroundWindow(handle) };
        let since = Instant::now();
        while !front() && since.elapsed() < Duration::from_millis(400) {
            std::thread::sleep(Duration::from_millis(20));
        }
    }
    front()
}

/// A window of the app people mean by this name.
fn window_called(app: &str) -> Option<Window> {
    let wanted = app.trim().to_lowercase();
    let mut open: Vec<Window> = windows().into_iter().filter(|w| w.pid != std::process::id()).collect();
    let exact = |w: &Window| w.app.to_lowercase() == wanted || w.program.trim_end_matches(".exe") == wanted;
    let at = open.iter().position(exact).or_else(|| open.iter().position(|w| wanted.chars().count() > 3 && w.app.to_lowercase().contains(&wanted)))?;
    Some(open.swap_remove(at))
}

/// Bring an app that's running to the front.
pub fn bring_up(app: &str) {
    if let Some(window) = window_called(app) {
        show(window.handle);
    }
}

/// The names said for what comes with a Mac, and what a PC has instead.
fn here(app: &str) -> &str {
    match app.trim().to_lowercase().as_str() {
        "finder" | "explorer" => "File Explorer",
        "system settings" | "system preferences" => "Settings",
        "terminal" => "Terminal",
        "notes" => "Notepad",
        "safari" | "browser" => "Microsoft Edge",
        "messages" => "Phone Link",
        "zoom.us" => "Zoom Workplace",
        "music" => "Media Player",
        _ => app,
    }
}

/// Every app in the Start menu: its name, and the address that opens it.
pub fn installed_apps() -> Vec<(String, String)> {
    static KNOWN: Mutex<Option<(Instant, Vec<(String, String)>)>> = Mutex::new(None);
    let Ok(mut known) = KNOWN.lock() else { return Vec::new() };
    // Asking takes a second. What was installed since is found after a while.
    if let Some((at, apps)) = known.as_ref().filter(|(at, _)| at.elapsed() < Duration::from_secs(600)) {
        let _ = at;
        return apps.clone();
    }
    const ASK: &str = "[Console]::OutputEncoding = [Text.Encoding]::UTF8; Get-StartApps | ForEach-Object { $_.Name + \"`t\" + $_.AppID }";
    let said = crate::sys::command("powershell").args(["-NoProfile", "-NonInteractive", "-Command", ASK]).output();
    let apps: Vec<(String, String)> = said
        .map(|o| String::from_utf8_lossy(&o.stdout).lines().filter_map(|l| l.trim().split_once('\t').map(|(name, id)| (name.to_string(), format!("shell:AppsFolder\\{id}")))).collect())
        .unwrap_or_default();
    if !apps.is_empty() {
        *known = Some((Instant::now(), apps.clone()));
    }
    apps
}

/// Open an app by name, or bring it up if it's running, as opening it on a Mac does.
pub fn open_app(name: &str) -> bool {
    let name = here(name);
    if let Some(window) = window_called(name) {
        return show(window.handle);
    }
    let wanted = name.to_lowercase();
    if !installed_apps().into_iter().find(|(app, _)| app.to_lowercase() == wanted).is_some_and(|(_, at)| open(&at)) {
        return false;
    }
    // It may come up behind whatever is there.
    let since = Instant::now();
    while since.elapsed() < Duration::from_secs(4) {
        if let Some(window) = window_called(name) {
            show(window.handle);
            break;
        }
        std::thread::sleep(Duration::from_millis(80));
    }
    true
}

/// Open an address in a browser of this name; in the usual one if it isn't here.
pub fn open_with(app: &str, address: &str) -> bool {
    let program = match here(app).to_lowercase().as_str() {
        "google chrome" | "chrome" => "chrome.exe",
        "microsoft edge" => "msedge.exe",
        "firefox" => "firefox.exe",
        "brave browser" | "brave" => "brave.exe",
        _ => return open(address),
    };
    execute(program, address) || open(address)
}

fn execute(file: &str, with: &str) -> bool {
    let with = if with.is_empty() { HSTRING::new() } else { HSTRING::from(with) };
    // More than 32 is how it says yes.
    unsafe { ShellExecuteW(None, windows::core::w!("open"), &HSTRING::from(file), &with, PCWSTR::null(), SW_SHOWNORMAL) }.0 as usize > 32
}

/// Open a file, a folder or an address with whatever the user has for it.
pub fn open(target: &str) -> bool {
    // A web address can't hold these; a command line might make something of them.
    let target = if target.contains("://") { target.replace('"', "%22") } else { target.to_string() };
    if target.starts_with("shell:") { execute("explorer.exe", &target) } else { execute(&target, "") }
}

/* ── What things are called ── */

/// Ask about what's on screen. On a thread of its own, and not waited for long: the app
/// that's asked may be busy, or be George.
fn look<T: Send + 'static>(ask: impl FnOnce(&IUIAutomation) -> windows::core::Result<T> + Send + 'static) -> Option<T> {
    let (tell, told) = channel();
    std::thread::spawn(move || unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let Ok(automation) = CoCreateInstance::<_, IUIAutomation2>(&CUIAutomation8, None, CLSCTX_INPROC_SERVER) else { return };
        let _ = automation.SetConnectionTimeout(1200);
        let _ = automation.SetTransactionTimeout(1200);
        if let Ok(found) = ask(&automation) {
            let _ = tell.send(found);
        }
    });
    told.recv_timeout(Duration::from_millis(1500)).ok()
}

#[allow(non_upper_case_globals)]
fn role(kind: UIA_CONTROLTYPE_ID) -> &'static str {
    match kind {
        UIA_ButtonControlTypeId => "AXButton",
        UIA_SplitButtonControlTypeId => "AXMenuButton",
        UIA_HyperlinkControlTypeId => "AXLink",
        UIA_MenuItemControlTypeId => "AXMenuItem",
        UIA_CheckBoxControlTypeId => "AXCheckBox",
        UIA_RadioButtonControlTypeId | UIA_TabItemControlTypeId => "AXRadioButton",
        UIA_ComboBoxControlTypeId => "AXComboBox",
        UIA_EditControlTypeId => "AXTextField",
        UIA_DocumentControlTypeId => "AXWebArea",
        UIA_TextControlTypeId => "AXStaticText",
        UIA_ImageControlTypeId => "AXImage",
        UIA_ListControlTypeId => "AXList",
        UIA_ListItemControlTypeId | UIA_DataItemControlTypeId | UIA_TreeItemControlTypeId => "AXRow",
        UIA_SliderControlTypeId => "AXSlider",
        UIA_MenuControlTypeId => "AXMenu",
        UIA_MenuBarControlTypeId => "AXMenuBar",
        UIA_WindowControlTypeId => "AXWindow",
        UIA_GroupControlTypeId | UIA_PaneControlTypeId => "AXGroup",
        _ => "AXUnknown",
    }
}

fn said(text: windows::core::Result<BSTR>) -> String {
    text.map(|t| t.to_string().trim().chars().take(200).collect()).unwrap_or_default()
}

unsafe fn kind(of: &IUIAutomationElement) -> &'static str {
    of.CurrentControlType().map_or("AXUnknown", role)
}

unsafe fn value(of: &IUIAutomationElement) -> String {
    of.GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId).map(|p| said(p.CurrentValue())).unwrap_or_default()
}

unsafe fn secret(it: &IUIAutomationElement) -> bool {
    it.CurrentIsPassword().is_ok_and(|yes| yes.as_bool())
}

unsafe fn label(of: &IUIAutomationElement, secret: bool) -> String {
    let mut names = vec![said(of.CurrentName())];
    if !secret && names[0].is_empty() {
        names.push(value(of));
        names.push(said(of.CurrentHelpText()));
    }
    names.into_iter().find(|n| !n.is_empty()).unwrap_or_default().chars().take(80).collect()
}

/// What's at a point on screen.
pub fn element_at(x: f64, y: f64) -> Element {
    let found = look(move |automation| unsafe {
        let it = automation.ElementFromPoint(POINT { x: x as i32, y: y as i32 })?;
        let pid = it.CurrentProcessId()?;
        let mut found = Element { pid, ours: pid as u32 == std::process::id(), ..Default::default() };
        if found.ours {
            return Ok(found);
        }
        found.app = described(&program_path(pid as u32));
        found.role = kind(&it).into();
        found.secret = secret(&it);
        found.label = label(&it, found.secret);
        let (id, class) = (said(it.CurrentAutomationId()), said(it.CurrentClassName()));
        if found.role == "AXButton" && (matches!(id.as_str(), "Close" | "Minimize" | "Maximize" | "Restore" | "close-button" | "minimize-button") || class.contains("CaptionButton")) {
            found.subrole = if found.label.to_lowercase().contains("min") || id.starts_with("Min") { "AXMinimizeButton" } else { "AXCloseButton" }.into();
        }
        // Around it: the nearest one with a name of its own says what an unnamed icon or
        // cell is, and all of them say what a press here would really press.
        let up = automation.ControlViewWalker()?;
        let mut at = it;
        for step in 0..14 {
            let Ok(parent) = up.GetParentElement(&at) else { break };
            at = parent;
            let (role, name) = (kind(&at), label(&at, false));
            if role == "AXWindow" {
                found.window = name;
                break;
            }
            // Past the page itself it's only the window that's wanted.
            if role == "AXWebArea" || step >= 6 || found.around.last().is_some_and(|(r, _)| r == "AXWebArea") {
                continue;
            }
            if found.inside.is_empty() && !name.is_empty() && name != found.label {
                found.inside = format!("{role} \"{name}\"");
            }
            found.around.push((role.to_string(), name));
        }
        Ok(found)
    });
    found.unwrap_or_else(|| Element { app: front_app(), ..Default::default() })
}

pub fn typing_is_secret() -> bool {
    look(|automation| unsafe { Ok(secret(&automation.GetFocusedElement()?)) }).unwrap_or(false)
}

/// What the keyboard is in.
pub fn focus() -> Focus {
    let bundle = in_front().map(|w| if w.pid == std::process::id() { "app.george.desktop".into() } else { w.program }).unwrap_or_default();
    let (role, names) = look(|automation| unsafe {
        let it = automation.GetFocusedElement()?;
        let names = [said(it.CurrentName()), said(it.CurrentHelpText()), said(it.CurrentAutomationId())];
        Ok((kind(&it).to_string(), names.into_iter().filter(|n| !n.is_empty()).collect::<Vec<_>>().join(" ")))
    })
    .unwrap_or_default();
    Focus { bundle, role, names }
}

pub fn front_context() -> FrontContext {
    let Some(front) = in_front() else { return FrontContext::default() };
    let (selected, focused) = look(|automation| unsafe {
        let it = automation.GetFocusedElement()?;
        let selected = if secret(&it) { None } else { it.GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId).ok() };
        let selected = selected.and_then(|p| p.GetSelection().ok()?.GetElement(0).ok()?.GetText(2000).ok()).map(|t| t.to_string()).unwrap_or_default();
        let (role, name) = (kind(&it), label(&it, true));
        Ok((selected, if name.is_empty() { role.to_string() } else { format!("{role} \"{name}\"") }))
    })
    .unwrap_or_default();
    FrontContext { app: front.app, window: front.title, selected, focused }
}

/// The address of the page in front, when it's a browser's: what its address bar says.
pub fn front_address() -> String {
    const BROWSERS: &[&str] = &["chrome.exe", "msedge.exe", "brave.exe", "firefox.exe", "opera.exe", "vivaldi.exe", "arc.exe"];
    let Some(front) = in_front().filter(|w| BROWSERS.contains(&w.program.as_str())) else { return String::new() };
    let handle = front.handle.0 as isize;
    /// The address bar, by what the browsers call it in their own code. Never what's inside
    /// the page: that's the site's, and could say anything. Nor just any field outside it: a
    /// little window asking about translation or passwords has fields too.
    unsafe fn field(walk: &IUIAutomationTreeWalker, of: &IUIAutomationElement, depth: u32, left: &mut u32) -> Option<String> {
        let mut next = walk.GetFirstChildElement(of).ok();
        while let Some(it) = next {
            *left = left.checked_sub(1)?;
            match kind(&it) {
                "AXWebArea" => {}
                "AXTextField" | "AXComboBox" if said(it.CurrentAutomationId()) == "urlbar-input" || said(it.CurrentClassName()).contains("Omnibox") => return Some(value(&it)),
                _ if depth < 14 => {
                    if let Some(found) = field(walk, &it, depth + 1, left) {
                        return Some(found);
                    }
                }
                _ => {}
            }
            next = walk.GetNextSiblingElement(&it).ok();
        }
        None
    }
    let said = look(move |automation| unsafe {
        let window = automation.ElementFromHandle(HWND(handle as *mut _))?;
        Ok(field(&automation.ControlViewWalker()?, &window, 0, &mut 600).unwrap_or_default())
    })
    .unwrap_or_default();
    if said.starts_with("http") {
        said
    } else if said.contains('.') && !said.contains(' ') && !said.contains("://") {
        // Browsers leave the beginning out.
        format!("https://{said}")
    } else {
        String::new()
    }
}

/* ── Pictures of the screen ── */

/// The screen a point is on: x, y, width, height in pixels.
pub fn screen_at(x: f64, y: f64) -> Option<[f64; 4]> {
    let mut about = MONITORINFO { cbSize: std::mem::size_of::<MONITORINFO>() as u32, ..Default::default() };
    unsafe {
        let monitor = MonitorFromPoint(POINT { x: x as i32, y: y as i32 }, MONITOR_DEFAULTTONULL);
        GetMonitorInfoW(monitor, &mut about).as_bool().then(|| {
            let r = about.rcMonitor;
            [r.left, r.top, r.right - r.left, r.bottom - r.top].map(f64::from)
        })
    }
}

/// Part of the screen, as a JPEG of this size.
pub fn shoot(part: [f64; 4], width: i32, height: i32) -> Result<Vec<u8>, String> {
    let colours: Vec<u8> = pixels(part, width, height)?.chunks_exact(4).flat_map(|p| [p[2], p[1], p[0]]).collect();
    let mut jpeg = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 75)
        .encode(&colours, width as u32, height as u32, image::ExtendedColorType::Rgb8)
        .map_err(|e| e.to_string())?;
    Ok(jpeg)
}

/// Part of the screen at this size, four bytes to a pixel: blue, green, red and nothing.
pub fn pixels([x, y, w, h]: [f64; 4], width: i32, height: i32) -> Result<Vec<u8>, String> {
    let mut pixels = vec![0u8; (width * height * 4) as usize];
    let copied = unsafe {
        let screen = GetDC(None);
        let memory = CreateCompatibleDC(Some(screen));
        let bitmap = CreateCompatibleBitmap(screen, width, height);
        let before = SelectObject(memory, bitmap.into());
        SetStretchBltMode(memory, HALFTONE);
        let drawn = StretchBlt(memory, 0, 0, width, height, Some(screen), x as i32, y as i32, w as i32, h as i32, ROP_CODE(SRCCOPY.0 | CAPTUREBLT.0)).as_bool();
        SelectObject(memory, before);
        // Upside down is how a bitmap is kept unless its height is given as negative.
        let mut about = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER { biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32, biWidth: width, biHeight: -height, biPlanes: 1, biBitCount: 32, biCompression: BI_RGB.0, ..Default::default() },
            ..Default::default()
        };
        let lines = GetDIBits(memory, bitmap, 0, height as u32, Some(pixels.as_mut_ptr().cast()), &mut about, DIB_RGB_COLORS);
        let _ = DeleteObject(bitmap.into());
        let _ = DeleteDC(memory);
        ReleaseDC(None, screen);
        drawn && lines == height
    };
    // While it's locked, or asking for an administrator's yes, there's nothing to copy.
    if !copied {
        return Err("George can't see the screen now. It may be locked.".into());
    }
    Ok(pixels)
}

/// Put a picture on the clipboard: as a PNG, and plainly for programs that don't know it.
pub fn copy_picture(png: &[u8], width: u32, height: u32, rgba: &[u8]) -> Result<(), String> {
    const PLAIN: u32 = 8;
    let about = BITMAPINFOHEADER { biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32, biWidth: width as i32, biHeight: height as i32, biPlanes: 1, biBitCount: 32, biCompression: BI_RGB.0, ..Default::default() };
    let mut plain = unsafe { std::slice::from_raw_parts((&about as *const BITMAPINFOHEADER).cast::<u8>(), std::mem::size_of::<BITMAPINFOHEADER>()) }.to_vec();
    // From the bottom up, which every program understands.
    for row in rgba.chunks_exact(width as usize * 4).rev() {
        plain.extend(row.chunks_exact(4).flat_map(|p| [p[2], p[1], p[0], 255]));
    }
    unsafe {
        if !(0..20).any(|_| OpenClipboard(None).is_ok() || { std::thread::sleep(Duration::from_millis(10)); false }) {
            return Err("another program is using the clipboard".into());
        }
        let _ = EmptyClipboard();
        let put = |kind: u32, data: &[u8]| {
            let Ok(room) = GlobalAlloc(GMEM_MOVEABLE, data.len()) else { return false };
            let at = GlobalLock(room) as *mut u8;
            if at.is_null() {
                return false;
            }
            std::ptr::copy_nonoverlapping(data.as_ptr(), at, data.len());
            let _ = GlobalUnlock(room);
            SetClipboardData(kind, Some(HANDLE(room.0))).is_ok()
        };
        let done = put(PLAIN, &plain);
        put(RegisterClipboardFormatW(windows::core::w!("PNG")), png);
        let _ = CloseClipboard();
        if done { Ok(()) } else { Err("couldn't copy it".into()) }
    }
}

/// The screen at a point, written to `path`.
pub fn take_shot(path: &Path, x: f64, y: f64) {
    let Some(part) = screen_at(x, y) else { return };
    let scale = (1600.0 / part[2].max(part[3])).min(1.0);
    if let Ok(jpeg) = shoot(part, (part[2] * scale) as i32, (part[3] * scale) as i32) {
        let _ = std::fs::write(path, jpeg);
    }
}

/// Windows lets any program look at the screen, and ask what things are called.
pub fn can_see_screen() -> bool {
    true
}
pub fn sees_screen(_: bool) -> bool {
    true
}
pub fn can_read_names() -> bool {
    true
}
pub fn ask_to_read_names() -> bool {
    true
}

/* ── Sound ── */

/// Whether the user has turned the microphone off for programs, in Windows' settings.
pub fn microphone_off() -> bool {
    const PLACE: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone";
    [PLACE.to_string(), format!("{PLACE}\\NonPackaged")].iter().any(|place| {
        let (mut text, mut size) = ([0u16; 16], 32u32);
        let read = unsafe { RegGetValueW(HKEY_CURRENT_USER, &HSTRING::from(place.as_str()), &HSTRING::from("Value"), RRF_RT_REG_SZ, None, Some(text.as_mut_ptr().cast()), Some(&mut size)) };
        read.is_ok() && String::from_utf16_lossy(&text).trim_end_matches('\0') == "Deny"
    })
}

/// The voices Windows has: name and language.
pub fn voices() -> Vec<(String, String)> {
    let all = windows::Media::SpeechSynthesis::SpeechSynthesizer::AllVoices();
    all.map(|all| all.into_iter().filter_map(|v| Some((v.DisplayName().ok()?.to_string(), v.Language().ok()?.to_string().replace('-', "_")))).collect()).unwrap_or_default()
}

/// Read text aloud, and return when it has been. `rate` is words a minute; 0 for the
/// voice's own pace.
pub fn say(text: &str, voice: &str, rate: u32) -> Result<(), String> {
    let wav = spoken(text, voice, rate)?;
    unsafe { PlaySoundW(PCWSTR(wav.as_ptr().cast()), None, SND_MEMORY | SND_SYNC | SND_NODEFAULT) }.ok().map_err(|e| e.to_string())
}

/// Text in one of Windows' voices, as a WAV file.
fn spoken(text: &str, voice: &str, rate: u32) -> Result<Vec<u8>, String> {
    use windows::Media::SpeechSynthesis::SpeechSynthesizer;
    use windows::Storage::Streams::DataReader;
    let wav = || -> windows::core::Result<Vec<u8>> {
        let speaker = SpeechSynthesizer::new()?;
        if let Some(wanted) = SpeechSynthesizer::AllVoices()?.into_iter().find(|v| v.DisplayName().is_ok_and(|n| n == voice)) {
            speaker.SetVoice(&wanted)?;
        }
        if rate > 0 {
            speaker.Options()?.SetSpeakingRate((f64::from(rate) / 180.0).clamp(0.5, 3.0))?;
        }
        let stream = speaker.SynthesizeTextToStreamAsync(&HSTRING::from(text))?.join()?;
        let size = stream.Size()? as u32;
        let reader = DataReader::CreateDataReader(&stream.GetInputStreamAt(0)?)?;
        reader.LoadAsync(size)?.join()?;
        let mut wav = vec![0u8; size as usize];
        reader.ReadBytes(&mut wav)?;
        Ok(wav)
    };
    wav().map_err(|e| e.to_string())
}

/// Play a sound file, and return when it's over.
pub fn play(path: &Path) -> Result<(), String> {
    unsafe { PlaySoundW(&HSTRING::from(path), None, SND_FILENAME | SND_SYNC | SND_NODEFAULT) }.ok().map_err(|e| e.to_string())
}

/* ── The computer ── */

/// The language Windows is in, e.g. "he" or "en".
pub fn language() -> String {
    let name = text_of(|t| unsafe { GetUserDefaultLocaleName(t) });
    name.trim_end_matches('\0').split('-').next().unwrap_or("en").to_lowercase()
}

/// Local time as 2026-12-15_15-02-11.
pub fn stamp() -> Option<String> {
    let t = unsafe { GetLocalTime() };
    Some(format!("{:04}-{:02}-{:02}_{:02}-{:02}-{:02}", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond))
}

/// This computer's addresses on Wi-Fi, Ethernet and Tailscale, with the adapter each is on.
pub fn addresses() -> Vec<(std::net::Ipv4Addr, String)> {
    use windows::Win32::NetworkManagement::IpHelper::{GetAdaptersAddresses, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, IP_ADAPTER_ADDRESSES_LH};
    use windows::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};
    let mut size = 32 * 1024u32;
    // Of eight bytes each, so that it's aligned for what's put in it.
    let mut room: Vec<u64> = Vec::new();
    let mut found = Vec::new();
    unsafe {
        for _ in 0..3 {
            room.resize(size as usize / 8 + 1, 0);
            let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
            match GetAdaptersAddresses(u32::from(AF_INET.0), flags, None, Some(room.as_mut_ptr().cast()), &mut size) {
                0 => break,
                // Not enough room: `size` now says how much is.
                111 => continue,
                _ => return found,
            }
        }
        let mut at = room.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
        while let Some(adapter) = at.as_ref() {
            let name = adapter.Description.to_string().unwrap_or_default();
            let (ethernet, wifi) = (adapter.IfType == 6, adapter.IfType == 71);
            // Virtual machines and the like have adapters that go nowhere a phone is.
            let virtual_one = ["Hyper-V", "VirtualBox", "VMware Virtual Ethernet", "WSL"].iter().any(|v| name.contains(v));
            if adapter.OperStatus == IfOperStatusUp && !virtual_one && (ethernet || wifi || name.contains("Tailscale")) {
                let mut address = adapter.FirstUnicastAddress;
                while let Some(one) = address.as_ref() {
                    let socket = one.Address.lpSockaddr as *const SOCKADDR_IN;
                    if let Some(socket) = socket.as_ref().filter(|s| s.sin_family == AF_INET) {
                        found.push((std::net::Ipv4Addr::from(u32::from_be(socket.sin_addr.S_un.S_addr)), name.clone()));
                    }
                    address = one.Next;
                }
            }
            at = adapter.Next;
        }
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What the window in front is made of, as far as a browser's page.
    #[test]
    #[ignore]
    fn outline() {
        std::thread::sleep(Duration::from_secs(2));
        unsafe fn walk(up: &IUIAutomationTreeWalker, of: &IUIAutomationElement, depth: usize, left: &mut u32, out: &mut String) {
            let mut next = up.GetFirstChildElement(of).ok();
            while let Some(it) = next {
                if *left == 0 { return; }
                *left -= 1;
                out.push_str(&format!("{}{} {:?} value {:?} id {:?} class {:?}\n", "  ".repeat(depth), kind(&it), said(it.CurrentName()), value(&it), said(it.CurrentAutomationId()), said(it.CurrentClassName())));
                if kind(&it) != "AXWebArea" && depth < 16 { walk(up, &it, depth + 1, left, out); }
                next = up.GetNextSiblingElement(&it).ok();
            }
        }
        let front = in_front().unwrap();
        println!("{} {:?}", front.program, front.title);
        let began = Instant::now();
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let automation: IUIAutomation2 = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER).unwrap();
            let mut out = String::new();
            walk(&automation.ControlViewWalker().unwrap(), &automation.ElementFromHandle(front.handle).unwrap(), 0, &mut 150, &mut out);
            println!("{out}{:?}", began.elapsed());
        }
        let began = Instant::now();
        println!("address {:?} in {:?}", front_address(), began.elapsed());
    }

    /// Everything typed has to arrive. With Notepad open and in front, again and again.
    #[test]
    #[ignore]
    fn typing_arrives_whole() {
        let wait = |ms| std::thread::sleep(Duration::from_millis(ms));
        assert!(open_app("Notepad"));
        wait(2500);
        press(CTRL, 45).unwrap();
        wait(800);
        let mut lost = 0;
        for how in ["25", "type_text"] {
            let (mut bad, began) = (0, Instant::now());
            for i in 0..12 {
                let text = format!("{i}: hello from the agent, שלום לכולם, the quick brown fox jumps over 13 lazy dogs?");
                match how {
                    "paste" => assert!(paste(&text)),
                    "type_text" => type_text(&text).unwrap(),
                    ms => type_keys(&text, Duration::from_millis(ms.parse().unwrap())).unwrap(),
                }
                wait(250);
                press(CTRL, 0).unwrap();
                wait(150);
                bad += i32::from(front_context().selected.trim() != text);
                press(0, 51).unwrap();
                wait(60);
            }
            println!("{how}: {bad} of 12 wrong, {:?} each", began.elapsed() / 12);
            lost = bad;
        }
        press(CTRL, 13).unwrap();
        assert_eq!(lost, 0, "of 12");
    }

    /// Works real apps, so it needs a desktop that's signed in to, and nobody at it.
    #[test]
    #[ignore]
    fn on_a_real_desktop() {
        let wait = |ms| std::thread::sleep(Duration::from_millis(ms));
        println!("language {}, name {:?}, stamp {:?}", language(), crate::sys::computer_name(), stamp());
        println!("voices {:?}", voices());
        println!("addresses {:?}", addresses());
        println!("microphone off: {}", microphone_off());
        let apps = installed_apps();
        println!("{} apps, such as {:?}", apps.len(), apps.iter().take(12).map(|a| &a.0).collect::<Vec<_>>());

        // The pointer goes where it's told, to the pixel.
        for (x, y) in [(10.0, 10.0), (333.0, 222.0), (700.0, 500.0)] {
            move_to(x, y).unwrap();
            let at = position().unwrap();
            assert!((at.x - x).abs() <= 1.0 && (at.y - y).abs() <= 1.0, "{},{} for {x},{y}", at.x, at.y);
        }

        assert!(open_app("Notepad"), "Notepad didn't open");
        wait(4000);
        println!("in front: {:?}, on screen: {:?}", frontmost(), apps_on_screen());
        assert!(front_app().contains("Notepad"), "{} is in front", front_app());
        press(CTRL, 45).unwrap();
        wait(800);
        type_text("Hello from George. שלום!").unwrap();
        wait(500);
        let it = focus();
        println!("focus {it:?}");
        assert_eq!(it.bundle, "notepad.exe");
        press(CTRL, 0).unwrap();
        wait(400);
        let context = front_context();
        println!("selected {:?} in {:?}, {:?}", context.selected, context.window, context.focused);
        assert!(context.selected.contains("Hello from George. שלום!"), "{:?}", context.selected);
        assert!(!typing_is_secret());

        let (x, y) = front_window_centre().unwrap();
        let there = element_at(x, y);
        println!("at the middle: {} {:?} in {:?} of {}, around {:?}", there.role, there.label, there.window, there.app, there.around);
        assert!(there.app.contains("Notepad"));
        let part = screen_at(x, y).unwrap();
        let picture = shoot(part, part[2] as i32, part[3] as i32).unwrap();
        println!("screen {part:?}, picture of {} bytes", picture.len());
        std::fs::write("george-shot.jpg", &picture).unwrap();
        assert!(picture.len() > 10_000);

        // What a program does isn't taken for the user's hand, and is still noticed.
        let (tell, told) = channel();
        let watch = watch_input(move |input| {
            let _ = tell.send(match input {
                Input::Key { key, injected, .. } => format!("key {key} injected {injected}"),
                Input::Move { injected, .. } => format!("move injected {injected}"),
                _ => "other".into(),
            });
        });
        assert!(watch.is_some());
        press(0, 123).unwrap();
        move_to(400.0, 400.0).unwrap();
        wait(300);
        drop(watch);
        let seen: Vec<String> = told.try_iter().collect();
        println!("noticed {seen:?}");
        assert!(seen.iter().any(|s| s == "key 37 injected true") && seen.iter().any(|s| s == "move injected true"));

        // Emptied before it's closed, so nothing is asked.
        press(CTRL, 0).unwrap();
        press(0, 51).unwrap();
        wait(300);
        press(CTRL, 13).unwrap();
        wait(800);

        assert!(open("https://example.com"));
        wait(9000);
        let address = front_address();
        println!("in front {:?}, address {address:?}", frontmost());
        assert_eq!(address.trim_end_matches('/'), "https://example.com");
        std::fs::write("spoken.wav", spoken("George can hear you on Windows.", "Microsoft Zira", 0).unwrap()).unwrap();
        println!("spoken: {:?}", say("George works on Windows.", "", 0));
    }
}
