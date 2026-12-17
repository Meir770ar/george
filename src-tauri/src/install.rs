//! Getting the optional pieces onto the Mac: whisper.cpp for local transcription,
//! and agent-desktop so the agent can operate other apps.

use std::io::{BufRead, BufReader};
use std::process::Stdio;

use tauri::ipc::Channel;

use crate::detect::{find_tool, tools_path};

#[cfg(all(windows, target_arch = "aarch64"))]
macro_rules! if_arm {
    ($arm:literal, $other:literal) => {
        $arm
    };
}
#[cfg(all(windows, not(target_arch = "aarch64")))]
macro_rules! if_arm {
    ($arm:literal, $other:literal) => {
        $other
    };
}

/// Stands for ~/.george/npm in the recipes, filled in when one is run.
const NPM_HOME: &str = "{george-npm}";

/// Windows has no Homebrew: whisper.cpp's own build is fetched, checked to be the one this
/// was written for, and put in a folder of George's.
#[cfg(windows)]
const FETCH_WHISPER: &str = concat!(
    "$ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'; $name = '",
    if_arm!("whisper-bin-win-cpu-arm64.zip", "whisper-bin-x64.zip"),
    "'; $zip = Join-Path $env:TEMP $name; $to = Join-Path $env:USERPROFILE '.george\\whisper'; ",
    "Write-Output \"Downloading $name\"; Invoke-WebRequest -UseBasicParsing \"https://github.com/ggml-org/whisper.cpp/releases/download/b5907/$name\" -OutFile $zip; ",
    "if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne '",
    if_arm!("4e522946827dcbc517d3cd7ee8d6cfe760e8143076924ac8513622694aa3ccfd", "ecca07b277d943e9b9f4712856a144b857271a6b333104e511e1988e80db582b"),
    "') { Remove-Item $zip; throw 'The file that came is not the one that was expected.' }; ",
    "Write-Output 'Unpacking'; $new = \"$to.new\"; if (Test-Path $new) { Remove-Item -Recurse $new }; Expand-Archive $zip $new; Remove-Item $zip; ",
    "$server = Get-ChildItem $new -Recurse -Filter whisper-server.exe | Select-Object -First 1; if (Test-Path $to) { Remove-Item -Recurse $to }; ",
    "Move-Item $server.DirectoryName $to; if (Test-Path $new) { Remove-Item -Recurse $new }; ",
    // It's built with Microsoft's C++, whose library a new Windows doesn't have. Windows
    // itself asks the user about installing it.
    "if (-not (Test-Path \"$env:SystemRoot\\System32\\msvcp140.dll\")) { Write-Output 'Installing the Visual C++ library from Microsoft. Windows will ask you to agree.'; ",
    "$lib = Join-Path $env:TEMP 'vc_redist.exe'; Invoke-WebRequest -UseBasicParsing 'https://aka.ms/vs/17/release/vc_redist.",
    if_arm!("arm64", "x64"),
    ".exe' -OutFile $lib; $by = Get-AuthenticodeSignature $lib; ",
    "if ($by.Status -ne 'Valid' -or $by.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation') { Remove-Item $lib; throw 'The library that came is not signed by Microsoft.' }; ",
    "Start-Process $lib -ArgumentList '/install', '/quiet', '/norestart' -Verb RunAs -Wait; Remove-Item $lib }; ",
    "$test = Start-Process (Join-Path $to 'whisper-server.exe') -ArgumentList '--help' -WindowStyle Hidden -PassThru -Wait; ",
    "if ($test.ExitCode -lt 0) { throw 'It was installed, but does not start on this PC.' }; Write-Output 'Done'"
);

/// What to run for each thing George can install: (installer, its arguments, the
/// command that should exist afterwards, what to say when the installer is missing).
fn recipe(tool: &str) -> Result<(&'static str, &'static [&'static str], &'static str, &'static str), String> {
    match tool {
        #[cfg(windows)]
        "whisper" => Ok(("powershell", &["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", FETCH_WHISPER], "whisper-server", "PowerShell isn't here.")),
        #[cfg(not(windows))]
        "whisper" => Ok((
            "brew",
            &["install", "whisper-cpp"],
            "whisper-server",
            "Homebrew isn't installed. Install it from brew.sh, or pick cloud transcription instead.",
        )),
        "agent-desktop" => Ok((
            "npm",
            // A folder of George's own: npm's usual one belongs to root with Node's installer.
            &["install", "-g", "--prefix", NPM_HOME, "agent-desktop"],
            "agent-desktop",
            "npm isn't installed. Install Node.js from nodejs.org first.",
        )),
        other => Err(format!("Don't know how to install {other}.")),
    }
}

/// Install one of the optional pieces, passing the installer's output along line by
/// line. Only the fixed recipes above can run: the name picks one, nothing more.
#[tauri::command]
pub async fn install_tool(tool: String, on_line: Channel<String>) -> Result<(), String> {
    let (installer, args, provides, missing) = recipe(&tool)?;
    let installer = find_tool(installer).ok_or_else(|| missing.to_string())?;
    tauri::async_runtime::spawn_blocking(move || {
        let npm_home = crate::recorder::george_home().join("npm").display().to_string();
        let mut child = crate::sys::command(installer)
            .args(args.iter().map(|a| if *a == NPM_HOME { npm_home.clone() } else { (*a).to_string() }))
            .env("PATH", tools_path())
            .env("HOMEBREW_NO_AUTO_UPDATE", "1")
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| e.to_string())?;
        // Installers report progress on stderr; both streams are worth showing.
        let err = child.stderr.take();
        let lines = on_line.clone();
        let err_reader = std::thread::spawn(move || {
            if let Some(err) = err {
                for line in BufReader::new(err).lines().map_while(Result::ok) {
                    let _ = lines.send(line);
                }
            }
        });
        if let Some(out) = child.stdout.take() {
            for line in BufReader::new(out).lines().map_while(Result::ok) {
                let _ = on_line.send(line);
            }
        }
        let _ = err_reader.join();
        let status = child.wait().map_err(|e| e.to_string())?;
        if status.success() && find_tool(provides).is_some() {
            if provides == "agent-desktop" {
                // Set up at launch otherwise, and it wasn't here then.
                crate::act::install_script();
            }
            Ok(())
        } else {
            Err("The install didn't finish. The lines above say why.".into())
        }
    })
    .await
    .map_err(|e| e.to_string())?
}

#[derive(serde::Serialize)]
pub struct Permissions {
    /// Hear the user.
    microphone: bool,
    /// Press and type in other apps, and read what things are called.
    accessibility: bool,
    /// See the screen.
    screen: bool,
}

/// What macOS lets George do.
#[tauri::command]
pub fn permissions() -> Permissions {
    Permissions { microphone: crate::stt::microphone_allowed(), accessibility: crate::pointer::controller_pointer_permission(false), screen: crate::recorder::sees_screen(false) }
}

/// Ask for one of them. macOS shows its own question only the first time, so the page
/// with the switch is opened too: asking is also what puts George on that page's list.
#[tauri::command]
pub fn permission_ask(which: String) -> Result<(), String> {
    let (allowed, page) = match which.as_str() {
        // Not asked yet: macOS puts its question up, and there's nothing to switch on.
        "microphone" if !crate::stt::microphone_refused() => {
            crate::stt::ask_for_microphone();
            return Ok(());
        }
        "microphone" => (false, "Privacy_Microphone"),
        "accessibility" => (crate::recorder::ask_for_accessibility(), "Privacy_Accessibility"),
        "screen" => (crate::recorder::sees_screen(true), "Privacy_ScreenCapture"),
        _ => return Err("no such permission".into()),
    };
    if allowed {
        return Ok(());
    }
    let address = if cfg!(windows) { "ms-settings:privacy-microphone".to_string() } else { format!("x-apple.systempreferences:com.apple.preference.security?{page}") };
    if crate::sys::open(&address) { Ok(()) } else { Err("Couldn't open the settings.".into()) }
}

#[cfg(test)]
mod tests {
    /// Fetches and installs it for real.
    #[test]
    #[ignore]
    fn whisper_installs() {
        let lines = tauri::ipc::Channel::new(|body| {
            println!("{body:?}");
            Ok(())
        });
        tauri::async_runtime::block_on(super::install_tool("whisper".into(), lines)).unwrap();
        println!("{:?}", crate::detect::find_tool("whisper-server"));
    }
}
