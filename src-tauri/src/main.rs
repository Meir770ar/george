// Without this Windows opens a black window beside George's own.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    let mut args = std::env::args().skip(1);
    match args.next().as_deref() {
        // The same program is the agent's `george-act` tool: see act.rs.
        Some("act") => std::process::exit(george_lib::act_main(args.collect())),
        #[cfg(windows)]
        Some(what @ ("say" | "play")) => std::process::exit(george_lib::sound_main(what, &args.collect::<Vec<_>>())),
        _ => george_lib::run(),
    }
}
