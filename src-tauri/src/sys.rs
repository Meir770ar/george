//! What differs between a Mac and a PC in running other programs and keeping files.

use std::ffi::OsStr;
use std::process::{Command, Stdio};

/// A program to run. On Windows without the black window a console program opens.
pub fn command(program: impl AsRef<OsStr>) -> Command {
    #[allow(unused_mut)]
    let mut cmd = Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

/// Started in a group of its own, so `stop_group` takes what it started along with it.
pub fn own_group(cmd: &mut Command) -> &mut Command {
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        cmd.process_group(0);
    }
    cmd
}

/// Stop a program started with `own_group`, and everything it started.
pub fn stop_group(pid: u32) {
    #[cfg(unix)]
    unsafe {
        libc::killpg(pid as i32, libc::SIGTERM);
    }
    #[cfg(windows)]
    {
        let _ = command("taskkill").args(["/T", "/F", "/PID", &pid.to_string()]).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).status();
    }
}

/// Open a file, a folder or an address with whatever the user has for it.
pub fn open(target: &str) -> bool {
    #[cfg(target_os = "macos")]
    return Command::new("/usr/bin/open").arg(target).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).status().is_ok_and(|s| s.success());
    #[cfg(windows)]
    return crate::win::open(target);
}

/// A file only its owner may read. On Windows the user's own folders are that already.
pub fn private(options: &mut std::fs::OpenOptions) -> &mut std::fs::OpenOptions {
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options
}

/// The same for a file or folder that's there, by its Unix permissions.
pub fn set_mode(path: &std::path::Path, mode: u32) -> std::io::Result<()> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(mode))
    }
    #[cfg(not(unix))]
    {
        let _ = (path, mode);
        Ok(())
    }
}

/// What the user calls this computer.
pub fn computer_name() -> String {
    #[cfg(target_os = "macos")]
    {
        let said = Command::new("/usr/sbin/scutil").args(["--get", "ComputerName"]).output();
        said.map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
    }
    #[cfg(windows)]
    std::env::var("COMPUTERNAME").unwrap_or_default()
}
