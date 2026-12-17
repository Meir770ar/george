//! The Windows side of `guard.rs`: hooks on the mouse and keyboard, there only while an
//! agent works.

use std::sync::Mutex;

use super::{saw, Hand, ARMED};
use crate::win::{watch_input, Input, Watch};

static WATCHING: Mutex<Option<Watch>> = Mutex::new(None);

pub fn start() {
    let last = std::cell::Cell::new(None::<(i32, i32)>);
    let watch = watch_input(move |input| {
        // What George or another program does isn't the user's hand.
        saw(match input {
            Input::Key { injected: true, .. } | Input::Button { injected: true, .. } | Input::Wheel { injected: true } => return,
            Input::Move { x, y, injected } => {
                let before = last.replace(Some((x, y)));
                let Some(before) = before.filter(|_| !injected) else { return };
                Hand::Moved(i64::from((x - before.0).abs() + (y - before.1).abs()))
            }
            Input::Key { key: 0x1B, repeat, .. } => Hand::Escape { repeat },
            Input::Key { shortcut, .. } => Hand::Key { shortcut },
            Input::Button { .. } | Input::Wheel { .. } => Hand::Pressed,
        });
    });
    match (watch, WATCHING.lock()) {
        (Some(watch), Ok(mut slot)) => *slot = Some(watch),
        _ => {
            ARMED.store(false, std::sync::atomic::Ordering::SeqCst);
            crate::note("guard: Windows won't let George notice the mouse and keyboard");
        }
    }
}

pub fn stop() {
    if let Ok(mut slot) = WATCHING.lock() {
        *slot = None;
    }
}
