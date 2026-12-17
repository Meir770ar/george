//! Grok, Gemini (Google's `agy`) and OpenCode. All three speak the Agent Client Protocol:
//! JSON lines over stdin and stdout, a session per conversation, and a request back to us
//! whenever they want to do something that needs a yes.

use std::collections::{HashMap, HashSet};
use std::path::{Component, Path};
use std::process::{ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};

use serde_json::{json, Value};

use crate::chat::{bare_command, explain, write_line, LOST};
use crate::sys;
use crate::detect::{about, data_dir, find_tool, home_dir, tools_path, AgentModel};

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Cli {
    Grok,
    Gemini,
    Opencode,
}

/// OpenCode's agent for work on the screen: our instructions and no tools.
const LIVE_AGENT: &str = "george-live";

impl Cli {
    pub fn named(harness: &str) -> Option<Self> {
        match harness {
            "grok" => Some(Cli::Grok),
            "gemini" => Some(Cli::Gemini),
            "opencode" => Some(Cli::Opencode),
            _ => None,
        }
    }

    pub fn id(self) -> &'static str {
        match self {
            Cli::Grok => "grok",
            Cli::Gemini => "gemini",
            Cli::Opencode => "opencode",
        }
    }
}

/// What a session is opened with.
pub struct Opening<'a> {
    pub cwd: &'a str,
    pub instructions: &'a str,
    /// As the CLI names it; empty for its own default.
    pub model: &'a str,
    pub effort: &'a str,
    /// The session to pick up, if the conversation has one.
    pub session: Option<&'a str>,
    /// Its answers are commands for the screen; it does nothing by itself.
    pub live: bool,
    pub full_access: bool,
}

/// The CLI, ready to be started.
pub fn command(cli: Cli, o: &Opening) -> Result<Command, String> {
    let who = about(cli.id());
    let mut cmd = sys::command(find_tool(who.command).ok_or_else(|| format!("{} isn't installed.", who.name))?);
    crate::keys::give(&mut cmd, cli.id());
    match cli {
        Cli::Grok => {
            // An agent of our own: a shared one may be running with other permissions.
            cmd.args(["agent", "--no-leader"]);
            if !o.model.is_empty() {
                cmd.args(["--model", o.model]);
            }
            if !o.effort.is_empty() {
                cmd.args(["--reasoning-effort", o.effort]);
            }
            cmd.arg("stdio");
        }
        Cli::Gemini => {
            cmd.arg("acp");
        }
        Cli::Opencode => {
            cmd.arg("acp").env("OPENCODE_CONFIG_CONTENT", opencode_config(o)?.to_string());
        }
    }
    Ok(cmd)
}

/// OpenCode runs commands without asking unless its settings say otherwise, so for this
/// run they do. They're laid over the user's own, which stay as they are.
fn opencode_config(o: &Opening) -> Result<Value, String> {
    if o.live {
        return Ok(json!({ "agent": { LIVE_AGENT: { "mode": "primary", "prompt": o.instructions, "permission": { "*": "deny" } } } }));
    }
    let mut config = json!({});
    if !o.instructions.is_empty() {
        // It takes added instructions only as files.
        let file = data_dir().join("opencode-instructions.md");
        std::fs::create_dir_all(data_dir()).and_then(|()| std::fs::write(&file, o.instructions)).map_err(|e| e.to_string())?;
        config["instructions"] = json!([file]);
    }
    if !o.full_access {
        let mut rules = json!({ "*": "ask" });
        for harmless in ["read", "glob", "grep", "list", "lsp", "webfetch", "websearch", "todowrite", "todoread", "skill"] {
            rules[harmless] = json!("allow");
        }
        // Named one by one too, in case the user's settings allow them by name.
        for risky in ["bash", "shell", "edit", "write", "patch", "external_directory", "task"] {
            rules[risky] = json!("ask");
        }
        config["permission"] = rules.clone();
        config["agent"] = json!({ "build": { "permission": rules } });
    }
    Ok(config)
}

type Call<'a> = &'a mut dyn FnMut(&str, Value) -> Result<Value, String>;

pub fn initialize(call: Call) -> Result<Value, String> {
    call(
        "initialize",
        json!({ "protocolVersion": 1,
                "clientCapabilities": { "fs": { "readTextFile": false, "writeTextFile": false }, "terminal": false },
                "clientInfo": { "name": "george", "title": "George", "version": env!("CARGO_PKG_VERSION") } }),
    )
}

/// Open a session, or pick one up, with the model and effort that were chosen. Returns
/// its id.
pub fn begin(cli: Cli, call: Call, o: &Opening) -> Result<String, String> {
    let mut params = json!({ "cwd": o.cwd, "mcpServers": [] });
    match cli {
        Cli::Grok if o.live => params["_meta"] = json!({ "systemPromptOverride": o.instructions, "yoloMode": false }),
        Cli::Grok => params["_meta"] = json!({ "rules": o.instructions, "yoloMode": o.full_access }),
        Cli::Gemini => params["_meta"] = json!({ "antigravity": { "systemPrompt": { "append": o.instructions } } }),
        Cli::Opencode => {}
    }
    let (id, opened) = match o.session.filter(|s| !s.is_empty()) {
        Some(session) => {
            params["sessionId"] = json!(session);
            let opened = call("session/resume", params).map_err(|e| {
                // Not signed in is another matter: the conversation is still there.
                if explain(cli.id(), &e) == e.trim() { LOST.to_string() } else { e }
            })?;
            (session.to_string(), opened)
        }
        None => {
            let opened = call("session/new", params)?;
            (opened["sessionId"].as_str().ok_or_else(|| format!("{} didn't open a conversation.", about(cli.id()).name))?.to_string(), opened)
        }
    };
    // Grok was told when it was started.
    if cli == Cli::Grok {
        return Ok(id);
    }
    let mut options = opened["configOptions"].clone();
    let mut set = |options: &mut Value, category: &str, value: &str| -> Result<bool, String> {
        let Some(option) = options.as_array().into_iter().flatten().find(|x| x["category"] == category) else { return Ok(false) };
        if option["currentValue"] == value {
            return Ok(true);
        }
        if !option["options"].as_array().into_iter().flatten().any(|x| x["value"] == value) {
            return Ok(false);
        }
        let now = call("session/set_config_option", json!({ "sessionId": id, "configId": option["id"], "value": value }))?;
        // What a model can be set to depends on the model.
        if now["configOptions"].is_array() {
            *options = now["configOptions"].clone();
        }
        Ok(true)
    };
    if !o.model.is_empty() && !set(&mut options, "model", o.model)? {
        return Err(format!("Invalid model: {}", o.model));
    }
    if !o.effort.is_empty() {
        set(&mut options, "thought_level", o.effort)?;
    }
    if o.live && cli == Cli::Opencode && !set(&mut options, "mode", LIVE_AGENT)? {
        return Err("This version of OpenCode can't work on the screen.".into());
    }
    Ok(id)
}

/// An answer's use of tokens, from the result of `session/prompt`.
pub fn usage(result: &Value) -> Option<Value> {
    let usage = result.get("usage")?;
    let count = |k: &str| usage[k].as_u64().unwrap_or(0);
    Some(json!({ "type": "usage", "fresh": count("inputTokens") + count("cachedWriteTokens"), "reused": count("cachedReadTokens"), "written": count("outputTokens") }))
}

/// What went wrong, as said in an error: the detail is often beside the message.
pub fn error_text(error: &Value) -> String {
    let message = error["message"].as_str().unwrap_or("It stopped with an error.");
    match error["data"].as_str().or_else(|| error["data"]["message"].as_str()).or_else(|| error["data"]["details"].as_str()) {
        Some(detail) if !message.contains(detail) => format!("{message}: {detail}"),
        _ => message.to_string(),
    }
}

/// Our answer to something it asks of us, if that's what this is. `allow` decides.
pub fn answer(line: &Value, allow: impl Fn(&Value) -> bool) -> Option<(Value, bool)> {
    let (method, id) = (line["method"].as_str()?, line.get("id")?);
    if method != "session/request_permission" {
        return Some((json!({ "jsonrpc": "2.0", "id": id, "error": { "code": -32601, "message": "George doesn't do that" } }), true));
    }
    let yes = allow(&line["params"]["toolCall"]);
    // For this once, so that nothing said here outlives it.
    let kinds = if yes { ["allow_once", "allow_always"] } else { ["reject_once", "reject_always"] };
    let options = line["params"]["options"].as_array();
    let picked = kinds.iter().find_map(|kind| options?.iter().find(|o| o["kind"] == *kind));
    let outcome = match picked {
        Some(option) => json!({ "outcome": "selected", "optionId": option["optionId"] }),
        None => json!({ "outcome": "cancelled" }),
    };
    Some((json!({ "jsonrpc": "2.0", "id": id, "result": { "outcome": outcome } }), yes && picked.is_some()))
}

/// Without full access: whether it may do this. Looking is fine, and so is editing the
/// user's files, but not running commands, nor touching files that run by themselves.
fn harmless(tool: &Value, home: &str) -> bool {
    match tool["kind"].as_str().unwrap_or_default() {
        "read" | "search" | "fetch" | "think" => true,
        "edit" | "delete" | "move" => {
            let paths = paths_of(tool);
            !paths.is_empty() && paths.iter().all(|p| is_users_file(p, home))
        }
        _ => false,
    }
}

/// Every file a tool call says it touches.
fn paths_of(tool: &Value) -> Vec<String> {
    let mut paths: Vec<String> = Vec::new();
    for list in ["locations", "content"] {
        paths.extend(tool[list].as_array().into_iter().flatten().filter_map(|x| x["path"].as_str().map(str::to_string)));
    }
    for (key, value) in tool["rawInput"].as_object().into_iter().flatten() {
        let Some(text) = value.as_str() else { continue };
        let key = key.to_lowercase();
        if key.contains("path") || key.contains("targetfile") || key == "file" {
            paths.push(text.to_string());
        }
        // A patch names its files inside.
        for line in text.lines() {
            for mark in ["*** Add File: ", "*** Update File: ", "*** Delete File: ", "*** Move to: "] {
                paths.extend(line.strip_prefix(mark).map(|p| p.trim().to_string()));
            }
        }
    }
    paths
}

/// A file of the user's own, as opposed to one that makes programs run or behave.
fn is_users_file(path: &str, home: &str) -> bool {
    let path = path.strip_prefix("file://").unwrap_or(path);
    let path = match path.strip_prefix("~/") {
        Some(rest) => Path::new(home).join(rest),
        None => Path::new(path).to_path_buf(),
    };
    if !path.is_absolute() || path.components().any(|c| c == Component::ParentDir) {
        return false;
    }
    // Where it really is: a link can lead anywhere.
    let mut real = path.as_path();
    while !real.exists() {
        match real.parent() {
            Some(up) => real = up,
            None => return false,
        }
    }
    let rest = path.strip_prefix(real).unwrap_or(Path::new("")).to_path_buf();
    let real = real.canonicalize().unwrap_or_else(|_| real.to_path_buf()).join(rest);
    let home = Path::new(home).canonicalize().unwrap_or_else(|_| home.into());
    let Ok(inside) = real.strip_prefix(&home) else { return false };
    if inside.starts_with(".george/routines") {
        return true;
    }
    let names: Vec<String> = inside.components().map(|c| c.as_os_str().to_string_lossy().to_lowercase()).collect();
    match names.first() {
        None => false,
        Some(first) => !first.starts_with('.') && !["appdata", "library", "applications", "bin"].contains(&first.as_str()) && !names.iter().any(|n| n == ".git" || n == ".git-hooks"),
    }
}

pub type Pipe = Arc<Mutex<ChildStdin>>;

/// Reads a turn's `session/update`s into chat events, and answers what it asks.
pub struct AcpReader {
    pub cli: Cli,
    /// The prompt's id: the answer to it ends the turn.
    pub request: u64,
    pub session: String,
    pub full_access: bool,
    pub pipe: Pipe,
    wrote_text: bool,
    /// The message being written, and whether it did anything since the last words.
    message: String,
    worked: bool,
    /// What its steps are called, and the ones that were refused.
    steps: HashMap<String, String>,
    refused: HashSet<String>,
}

impl AcpReader {
    pub fn new(cli: Cli, request: u64, session: String, full_access: bool, pipe: Pipe) -> Self {
        AcpReader { cli, request, session, full_access, pipe, wrote_text: false, message: String::new(), worked: false, steps: HashMap::new(), refused: HashSet::new() }
    }

    /// Says whether the turn is over.
    pub fn read(&mut self, line: &Value, send: &dyn Fn(Value)) -> bool {
        if let Some((reply, yes)) = answer(line, |tool| self.full_access || harmless(tool, &home_dir())) {
            if !yes {
                let tool = &line["params"]["toolCall"];
                self.refused.insert(tool["toolCallId"].as_str().unwrap_or_default().to_string());
                self.step(tool, send);
            }
            if let Ok(mut pipe) = self.pipe.lock() {
                let _ = write_line(&mut pipe, &reply);
            }
            return false;
        }
        if line.get("method").is_none() {
            if line["id"].as_u64() != Some(self.request) {
                return false;
            }
            if let Some(error) = line.get("error") {
                send(json!({ "type": "error", "message": explain(self.cli.id(), &error_text(error)) }));
                return true;
            }
            let result = &line["result"];
            if let Some(usage) = usage(result) {
                send(usage);
            }
            let cut_short = match result["stopReason"].as_str().unwrap_or_default() {
                "refusal" => Some("The model declined to answer this."),
                "max_tokens" => Some("The answer was cut off: it reached the model's limit."),
                "max_turn_requests" => Some("It stopped after too many steps. Say “go on” to continue."),
                _ => None,
            };
            if let Some(message) = cut_short {
                send(json!({ "type": "error", "message": message }));
            }
            return true;
        }
        // What a subagent does has a session of its own.
        if line["method"] != "session/update" || line["params"]["sessionId"] != self.session.as_str() {
            return false;
        }
        let update = &line["params"]["update"];
        match update["sessionUpdate"].as_str().unwrap_or_default() {
            "agent_message_chunk" => {
                let Some(text) = update["content"]["text"].as_str().filter(|t| !t.is_empty()) else { return false };
                let message = update["messageId"].as_str().unwrap_or_default();
                // A new message, or words after doing something, start a new paragraph.
                let gap = if self.wrote_text && (self.worked || message != self.message) { "\n\n" } else { "" };
                self.message = message.to_string();
                self.worked = false;
                self.wrote_text = true;
                send(json!({ "type": "delta", "text": format!("{gap}{text}") }));
            }
            "agent_thought_chunk" => send(json!({ "type": "thinking" })),
            "tool_call" | "tool_call_update" => {
                self.worked = true;
                self.step(update, send);
            }
            _ => {}
        }
        false
    }

    fn step(&mut self, tool: &Value, send: &dyn Fn(Value)) {
        let id = tool["toolCallId"].as_str().unwrap_or_default().to_string();
        let status = if self.refused.contains(&id) {
            "error"
        } else {
            match tool["status"].as_str().unwrap_or("in_progress") {
                "completed" => "done",
                "failed" => "error",
                _ => "running",
            }
        };
        let mut event = json!({ "type": "tool", "id": id, "status": status });
        if let Some(name) = tool["kind"].as_str().map(|kind| step_name(kind, tool["name"].as_str().unwrap_or_default())) {
            self.steps.insert(id.clone(), name.to_string());
        }
        event["name"] = json!(self.steps.entry(id).or_insert_with(|| "Tool".into()));
        event["detail"] = json!(step_detail(tool));
        send(event);
    }
}

fn step_name(kind: &str, name: &str) -> &'static str {
    match kind {
        "execute" => "Shell",
        "read" => "Read",
        "edit" | "delete" | "move" => "Edit",
        "search" if name.contains("web") => "WebSearch",
        "search" => "Grep",
        "fetch" if name.contains("search") => "WebSearch",
        "fetch" => "WebFetch",
        _ => "Tool",
    }
}

/// One line of what a step is doing. Empty while it's still being written: the first
/// news of a step may have no more than the tool's name.
fn step_detail(tool: &Value) -> String {
    let input = &tool["rawInput"];
    if let Some(command) = ["command", "CommandLine", "cmd"].iter().find_map(|k| input[*k].as_str()) {
        return bare_command(command);
    }
    if matches!(tool["kind"].as_str(), Some("read" | "edit" | "delete" | "move")) {
        if let Some(path) = paths_of(tool).into_iter().next() {
            return path;
        }
    }
    if let Some(said) = ["query", "pattern", "url"].iter().find_map(|k| input[*k].as_str()) {
        return said.to_string();
    }
    let title = tool["title"].as_str().unwrap_or_default();
    if title == tool["name"].as_str().unwrap_or_default() { String::new() } else { title.to_string() }
}

/* ── The models each can use ── */

/// What a CLI prints, if it's done in time. Into a file: OpenCode leaves before a pipe has
/// taken all of a long answer.
fn output(cli: Cli, args: &[&str]) -> Option<String> {
    let path = std::env::temp_dir().join(format!("george-{}-{}.txt", cli.id(), std::process::id()));
    let file = std::fs::File::create(&path).ok()?;
    let mut cmd = sys::command(find_tool(about(cli.id()).command)?);
    // With a key of the user's own it has models to offer, signed in or not.
    crate::keys::give(&mut cmd, cli.id());
    let mut child = cmd
        .args(args)
        .env("PATH", tools_path())
        .current_dir(home_dir())
        .stdin(Stdio::null())
        .stdout(file)
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let since = std::time::Instant::now();
    while matches!(child.try_wait(), Ok(None)) && since.elapsed() < std::time::Duration::from_secs(20) {
        std::thread::sleep(std::time::Duration::from_millis(30));
    }
    let _ = child.kill();
    let _ = child.wait();
    let text = std::fs::read_to_string(&path).ok();
    let _ = std::fs::remove_file(&path);
    text.filter(|t| !t.trim().is_empty())
}

/// The first line it answers one question with. It would go on running after that.
fn first_answer(cli: Cli, args: &[&str], question: &str) -> Option<String> {
    use std::io::{BufRead, Write};
    let mut cmd = sys::command(find_tool(about(cli.id()).command)?);
    // With a key of the user's own it has models to offer, signed in or not.
    crate::keys::give(&mut cmd, cli.id());
    let mut child = cmd
        .args(args)
        .env("PATH", tools_path())
        .current_dir(home_dir())
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let (mut stdin, stdout) = (child.stdin.take()?, child.stdout.take()?);
    let (tell, told) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let mut line = String::new();
        let _ = std::io::BufReader::new(stdout).read_line(&mut line);
        let _ = tell.send(line);
    });
    let _ = writeln!(stdin, "{question}");
    let line = told.recv_timeout(std::time::Duration::from_secs(15)).ok();
    // On Windows it may be a script, with the program itself under it.
    #[cfg(windows)]
    sys::stop_group(child.id());
    let _ = child.kill();
    let _ = child.wait();
    line
}

/// The models this user can pick with a CLI, and whether it's signed in.
pub fn models(cli: Cli) -> (Vec<AgentModel>, bool) {
    match cli {
        Cli::Grok => {
            let hello = json!({ "jsonrpc": "2.0", "id": 1, "method": "initialize", "params": { "protocolVersion": 1, "clientCapabilities": {} } });
            let known = first_answer(cli, &["agent", "--no-leader", "stdio"], &hello.to_string()).and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|v| grok_models(&v["result"]));
            let signed_in = !output(cli, &["models"]).unwrap_or_default().to_lowercase().contains("not authenticated");
            (known.unwrap_or_default(), signed_in)
        }
        Cli::Gemini => {
            let models = gemini_models(&output(cli, &["models"]).unwrap_or_default());
            let signed_in = !models.is_empty();
            (models, signed_in)
        }
        Cli::Opencode => {
            let full = output(cli, &["api", "GET", "/api/model"]).and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|v| opencode_models(&v)).unwrap_or_default();
            // It has none of its own accounts to sign in to: no models means none is set up.
            let models = if full.is_empty() { plain_models(&output(cli, &["models"]).unwrap_or_default()) } else { full };
            let signed_in = !models.is_empty();
            (models, signed_in)
        }
    }
}

fn grok_models(hello: &Value) -> Vec<AgentModel> {
    let list = hello["_meta"]["modelState"]["availableModels"].as_array();
    list.into_iter()
        .flatten()
        .filter_map(|m| {
            let id = m["modelId"].as_str()?;
            let efforts = m["_meta"]["reasoningEfforts"].as_array().into_iter().flatten().filter_map(|e| e["value"].as_str().map(str::to_string));
            Some(AgentModel { id: id.into(), name: m["name"].as_str().unwrap_or(id).into(), efforts: efforts.collect::<Vec<_>>().into_iter().rev().collect(), ..Default::default() })
        })
        .collect()
}

/// `agy models` has a line for each model at each effort: `gemini-x-high	Gemini X (High)`.
fn gemini_models(text: &str) -> Vec<AgentModel> {
    const EFFORTS: [&str; 6] = ["minimal", "low", "medium", "high", "xhigh", "max"];
    let mut models: Vec<AgentModel> = Vec::new();
    for (id, name) in text.lines().filter_map(|l| l.split_once('\t')) {
        let (id, name) = (id.trim(), name.trim());
        let (base, effort) = match id.rsplit_once('-') {
            Some((base, effort)) if EFFORTS.contains(&effort) => (base, Some(effort.to_string())),
            _ => (id, None),
        };
        let name = if effort.is_some() { name.rsplit_once(" (").map_or(name, |(n, _)| n) } else { name };
        match models.iter_mut().find(|m| m.id == base) {
            Some(known) => known.efforts.extend(effort),
            None => models.push(AgentModel { id: base.into(), name: name.into(), efforts: effort.into_iter().collect(), ..Default::default() }),
        }
    }
    for model in &mut models {
        model.efforts.sort_by_key(|e| EFFORTS.iter().position(|x| x == e));
    }
    models
}

fn opencode_models(answer: &Value) -> Vec<AgentModel> {
    answer["data"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|m| m["enabled"] != false && m["capabilities"]["tools"] != false)
        .filter_map(|m| {
            let (id, provider) = (m["id"].as_str()?, m["providerID"].as_str()?);
            Some(AgentModel {
                id: format!("{provider}/{id}"),
                name: m["name"].as_str().unwrap_or(id).into(),
                efforts: m["variants"].as_array().into_iter().flatten().filter_map(|v| v["id"].as_str().map(str::to_string)).collect(),
                provider: provider.into(),
                blind: m["capabilities"]["input"].as_array().is_some_and(|i| !i.iter().any(|x| x == "image")),
            })
        })
        .collect()
}

/// `opencode models`: one `provider/model` to a line.
fn plain_models(text: &str) -> Vec<AgentModel> {
    text.lines()
        .filter_map(|l| {
            let (provider, name) = l.trim().split_once('/')?;
            (!provider.contains(' ')).then(|| AgentModel { id: l.trim().into(), name: name.into(), provider: provider.into(), ..Default::default() })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    #[cfg(unix)]
    #[test]
    fn commands_and_files_that_run_by_themselves_are_refused() {
        let home = std::env::temp_dir().join(format!("george-acp-{}", std::process::id()));
        std::fs::create_dir_all(home.join("Documents")).unwrap();
        std::fs::create_dir_all(home.join("Library")).unwrap();
        std::os::unix::fs::symlink(home.join("Library"), home.join("Documents/shortcut")).ok();
        let h = home.to_string_lossy().into_owned();
        let edit = |path: &str| harmless(&json!({ "kind": "edit", "locations": [{ "path": path }] }), &h);
        assert!(edit(&format!("{h}/Documents/notes.txt")));
        assert!(edit("~/Documents/new/notes.txt"));
        assert!(edit("~/.george/routines/x/ROUTINE.md"));
        for no in ["~/.zshrc", "~/Library/LaunchAgents/x.plist", "~/Documents/../.zshrc", "/etc/hosts", "notes.txt", "~/library/x", "~/code/.git/hooks/pre-commit", "~/Documents/shortcut/x.plist", "~/.george/bin/george-act"] {
            assert!(!edit(no), "{no}");
        }
        assert!(!harmless(&json!({ "kind": "execute", "rawInput": { "command": "ls" } }), &h));
        assert!(!harmless(&json!({ "kind": "edit" }), &h));
        assert!(!harmless(&json!({ "kind": "other", "title": "send_email" }), &h));
        // One patch, two files: both count.
        let patch = format!("*** Begin Patch\n*** Add File: {h}/Documents/a.txt\n+hi\n*** Update File: {h}/.zshrc\n+x");
        assert!(!harmless(&json!({ "kind": "edit", "locations": [{ "path": format!("{h}/Documents/a.txt") }], "rawInput": { "patchText": patch } }), &h));
        let _ = std::fs::remove_dir_all(&home);
    }

    #[test]
    fn a_yes_is_for_once() {
        let ask = json!({ "id": 7, "method": "session/request_permission", "params": { "toolCall": {}, "options": [
            { "optionId": "a", "kind": "allow_always" }, { "optionId": "o", "kind": "allow_once" }, { "optionId": "r", "kind": "reject_once" }] } });
        assert_eq!(answer(&ask, |_| true).unwrap().0["result"]["outcome"]["optionId"], "o");
        assert_eq!(answer(&ask, |_| false).unwrap().0["result"]["outcome"]["optionId"], "r");
        assert!(answer(&json!({ "method": "session/update", "params": {} }), |_| true).is_none());
        assert!(answer(&json!({ "id": 3, "result": {} }), |_| true).is_none());
        assert!(answer(&json!({ "id": 3, "method": "fs/read_text_file" }), |_| true).unwrap().0.get("error").is_some());
    }

    #[cfg(unix)]
    #[test]
    fn a_turn_becomes_events() {
        let mut child = Command::new("/bin/cat").stdin(Stdio::piped()).stdout(Stdio::null()).spawn().unwrap();
        let pipe = Arc::new(Mutex::new(child.stdin.take().unwrap()));
        let mut reader = AcpReader::new(Cli::Opencode, 12, "s1".into(), false, pipe);
        let seen = RefCell::new(Vec::new());
        let send = |event: Value| seen.borrow_mut().push(event);
        let update = |u: Value| json!({ "method": "session/update", "params": { "sessionId": "s1", "update": u } });
        for line in [
            update(json!({ "sessionUpdate": "agent_message_chunk", "messageId": "m1", "content": { "type": "text", "text": "Look" } })),
            update(json!({ "sessionUpdate": "agent_message_chunk", "messageId": "m1", "content": { "type": "text", "text": "ing." } })),
            update(json!({ "sessionUpdate": "tool_call", "toolCallId": "c1", "name": "shell", "title": "shell", "kind": "execute", "status": "pending", "rawInput": {} })),
            json!({ "id": 0, "method": "session/request_permission", "params": { "toolCall": { "toolCallId": "c1", "kind": "execute", "rawInput": { "command": "ls" } }, "options": [] } }),
            update(json!({ "sessionUpdate": "tool_call_update", "toolCallId": "c1", "status": "completed" })),
            json!({ "method": "session/update", "params": { "sessionId": "other", "update": { "sessionUpdate": "agent_message_chunk", "content": { "text": "inner" } } } }),
            update(json!({ "sessionUpdate": "agent_message_chunk", "messageId": "m2", "content": { "type": "text", "text": "No." } })),
        ] {
            assert!(!reader.read(&line, &send));
        }
        assert!(reader.read(&json!({ "id": 12, "result": { "stopReason": "end_turn", "usage": { "inputTokens": 5, "cachedReadTokens": 7, "outputTokens": 2 } } }), &send));
        let _ = child.kill();
        let _ = child.wait();
        let seen = seen.into_inner();
        assert_eq!(seen[1]["text"], "ing.");
        assert_eq!((&seen[2]["name"], &seen[2]["detail"], &seen[2]["status"]), (&json!("Shell"), &json!(""), &json!("running")));
        assert_eq!((&seen[3]["detail"], &seen[3]["status"]), (&json!("ls"), &json!("error")));
        // Refused stays refused, whatever it says afterwards.
        assert_eq!(seen[4]["status"], "error");
        assert_eq!(seen[5]["text"], "\n\nNo.");
        assert_eq!(seen[6], json!({ "type": "usage", "fresh": 5, "reused": 7, "written": 2 }));
        assert_eq!(seen.len(), 7);
    }

    #[test]
    fn model_lists_are_read() {
        let gemini = gemini_models("Fetching available models...\ngemini-4-hydrogen-high\tGemini 4 Hydrogen (High)\ngemini-4-hydrogen-low\tGemini 4 Hydrogen (Low)\nother\tOther One\n");
        assert_eq!((gemini.len(), gemini[0].id.as_str(), gemini[0].name.as_str()), (2, "gemini-4-hydrogen", "Gemini 4 Hydrogen"));
        assert_eq!(gemini[0].efforts, ["low", "high"]);
        let open = opencode_models(&json!({ "data": [{ "id": "a/b", "providerID": "openrouter", "name": "B", "enabled": true, "capabilities": { "tools": true, "input": ["text"] }, "variants": [{ "id": "low" }] }] }));
        assert_eq!((open[0].id.as_str(), open[0].blind), ("openrouter/a/b", true));
        assert_eq!(plain_models("openai/gpt-x\nnot a model\n").len(), 1);
    }
}
