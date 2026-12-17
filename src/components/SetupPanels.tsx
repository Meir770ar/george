import { useEffect, useRef, useState, type ReactNode } from "react";
import { COMPUTER, WINDOWS } from "../lib/system";
import { cannotListen, useEar } from "../lib/hands";
import { Channel, invoke } from "@tauri-apps/api/core";
import { companyOf, HARNESS_NAMES, signedOut, useStore } from "../store";
import type { HarnessId, Machine, Offer } from "../types";
import { runJob, tellJob, useAnyRunning, useJob } from "../lib/downloads";
import { speak, stopSpeaking, useVoice } from "../lib/voice";
import { IconCheck, IconCopy, IconDownload, IconPlay, IconStop } from "./icons";

/** Look the machine over again, e.g. after something was installed. */
export async function refreshMachine(): Promise<Machine | null> {
  try {
    const machine = await invoke<Machine>("detect_machine");
    useStore.getState().setMachine(machine);
    // Some agents take seconds to say which models they have: not waited for.
    void invoke<Offer[]>("agent_models").then((offers) => useStore.setState({ offers }), () => {});
    return machine;
  } catch {
    return null;
  }
}

const mb = (bytes: number) =>
  bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1)} GB` : `${Math.round(bytes / 1e6)} MB`;

const percent = (done: number, total: number) => Math.min(100, Math.round((done / Math.max(1, total)) * 100));

function Badge({ ok, children }: { ok: boolean; children: ReactNode }) {
  return <span className={"badge" + (ok ? " ok" : "")}>{children}</span>;
}

/** A row you pick one of: radio-style, the whole row clickable. */
function Choice({
  chosen,
  disabled,
  onPick,
  title,
  note,
  right,
  children,
}: {
  chosen: boolean;
  disabled?: boolean;
  onPick: () => void;
  title: ReactNode;
  note?: ReactNode;
  right?: ReactNode;
  children?: ReactNode;
}) {
  return (
    <div className={"choice" + (chosen ? " chosen" : "") + (disabled ? " disabled" : "")}>
      <button className="choice-main" onClick={onPick} disabled={disabled} aria-pressed={chosen}>
        <span className="choice-radio">{chosen && <IconCheck size={13} />}</span>
        <span className="choice-text">
          <span className="choice-title">{title}</span>
          {note && <span className="choice-note">{note}</span>}
        </span>
        {right && <span className="choice-right">{right}</span>}
      </button>
      {children && <div className="choice-body">{children}</div>}
    </div>
  );
}

function Toggle({ on, onChange, label, note }: { on: boolean; onChange: (on: boolean) => void; label: string; note?: string }) {
  return (
    <div className="toggle-row">
      <div className="toggle-text">
        <div className="toggle-label">{label}</div>
        {note && <div className="toggle-note">{note}</div>}
      </div>
      <button className={"switch" + (on ? " on" : "")} role="switch" aria-checked={on} aria-label={label} onClick={() => onChange(!on)}>
        <span />
      </button>
    </div>
  );
}

function CopyLine({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="copy-line">
      <code>{text}</code>
      <button
        title="Copy"
        onClick={() => {
          void navigator.clipboard.writeText(text);
          setCopied(true);
          setTimeout(() => setCopied(false), 1400);
        }}
      >
        {copied ? <IconCheck size={14} /> : <IconCopy size={14} />}
      </button>
    </div>
  );
}

/** Runs one of the installers and shows what it prints. */
function Installer({ tool, label, onDone }: { tool: "whisper" | "agent-desktop"; label: string; onDone: () => void }) {
  const job = `install:${tool}`;
  const { running, lines, error } = useJob(job);
  const log = useRef<HTMLPreElement>(null);

  useEffect(() => {
    if (log.current) log.current.scrollTop = log.current.scrollHeight;
  }, [lines]);

  const run = () =>
    runJob(job, async () => {
      let all: string[] = [];
      const onLine = new Channel<string>();
      onLine.onmessage = (line) => tellJob(job, { lines: (all = [...all.slice(-200), line]) });
      await invoke("install_tool", { tool, onLine });
      await refreshMachine();
      onDone();
    });

  return (
    <div className="installer">
      <button className="btn" onClick={() => void run()} disabled={running}>
        {running ? <span className="spinner" /> : <IconDownload size={15} />}
        {running ? "Installing…" : label}
      </button>
      {lines.length > 0 && (
        <pre className="install-log" ref={log}>
          {lines.join("\n")}
        </pre>
      )}
      {error && <div className="field-error">{error}</div>}
    </div>
  );
}

/* ── Which agent answers ─────────────────────────────────────────────── */

type KeptKey = { set: boolean; ending: string };
type Checked = { ok: boolean; rejected: boolean; text: string };

/** Whose key each agent takes. OpenCode takes all of them. */
const KEY_COMPANY: Record<string, string> = { claude: "Anthropic", codex: "OpenAI", grok: "xAI", gemini: "Google" };

/** An API key of the user's own for an agent, instead of its sign-in. George keeps it on
 *  this computer and never shows it again: only how it ends. */
function ApiKey({ harness, company, bare }: { harness: HarnessId; company: string; bare?: boolean }) {
  const [kept, setKept] = useState<KeptKey | null>(null);
  const [typed, setTyped] = useState("");
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<{ ok: boolean; text: string } | null>(null);
  useEffect(() => void invoke<KeptKey>("key_status", { harness }).then(setKept, () => setKept(null)), [harness]);

  const check = (key?: string) =>
    invoke<Checked>("key_check", { harness, key }).then((c) => {
      setSaid({ ok: c.ok, text: c.text });
      return c;
    });
  const run = (work: () => Promise<unknown>) => {
    setBusy(true);
    setSaid(null);
    void work()
      .catch((e) => setSaid({ ok: false, text: String(e) }))
      .finally(() => setBusy(false));
  };
  const save = () =>
    run(async () => {
      // Checked before it's kept: one the company turns down isn't kept at all.
      const checked = await check(typed);
      if (checked.rejected) return;
      setKept(await invoke<KeptKey>("key_set", { harness, key: typed }));
      setTyped("");
      // Which models there are, and who counts as signed in, may have changed with it.
      void refreshMachine();
    });
  const remove = () =>
    run(async () => {
      setKept(await invoke<KeptKey>("key_set", { harness, key: "" }));
      void refreshMachine();
    });

  if (!kept) return null;
  return (
    <div className="api-key">
      {kept.set ? (
        <div className="api-key-line">
          <span className="hint">
            {bare ? `${company}: your API key ending in ${kept.ending}.` : `Using your ${company} API key ending in ${kept.ending}, instead of its sign-in.`}
          </span>
          <button className="btn small" disabled={busy} onClick={() => run(() => check())}>
            Check
          </button>
          <button className="btn small" disabled={busy} onClick={remove}>
            Remove
          </button>
        </div>
      ) : (
        <>
          {!bare && <div className="hint">Or use an API key from {company}. What George does is then billed to that key.</div>}
          {harness === "grok" && <div className="hint">Grok uses the key only while it isn't signed in: its own sign-in comes first.</div>}
          <form
            className="api-key-line"
            onSubmit={(e) => {
              e.preventDefault();
              if (typed.trim()) save();
            }}
          >
            <input
              className="field"
              type="password"
              placeholder={`${company} API key`}
              aria-label={`${company} API key`}
              spellCheck={false}
              autoComplete="off"
              value={typed}
              onChange={(e) => setTyped(e.target.value)}
            />
            <button className="btn small" type="submit" disabled={busy || !typed.trim()}>
              {busy ? <span className="spinner" /> : null} Save
            </button>
          </form>
        </>
      )}
      {said && <div className={said.ok ? "ok-line" : "field-error"}>{said.text}</div>}
    </div>
  );
}

export function HarnessPanel() {
  const machine = useStore((s) => s.machine);
  const settings = useStore((s) => s.settings);
  const setSetting = useStore((s) => s.setSetting);
  const [checking, setChecking] = useState(false);
  const harnesses = machine?.harnesses ?? [];
  const offers = useStore((s) => s.offers);
  const none = harnesses.length > 0 && !harnesses.some((h) => h.installed);

  // Start on one that's actually here.
  useEffect(() => {
    const here = harnesses.filter((h) => h.installed).map((h) => h.id);
    if (here.length && !here.includes(settings.harness)) setSetting("harness", here[0]);
  }, [machine]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <div className="panel">
      <div className="choices side-by-side">
        {harnesses.map((h) => (
          <Choice
            key={h.id}
            chosen={settings.harness === h.id && h.installed}
            disabled={!h.installed}
            onPick={() => setSetting("harness", h.id as HarnessId)}
            title={h.name}
            note={h.installed ? h.version || h.path : `Not found on this ${COMPUTER}`}
            right={<Badge ok={h.installed && !signedOut({ offers }, h.id)}>{!h.installed ? "Missing" : signedOut({ offers }, h.id) ? "Not signed in" : "Detected"}</Badge>}
          >
            {h.installed && signedOut({ offers }, h.id) && (
              <>
                <div className="hint">Run this in Terminal and sign in, then check again:</div>
                <CopyLine text={h.sign_in} />
              </>
            )}
            {!h.installed && (
              <>
                <div className="hint">Install it from Terminal, sign in, then check again:</div>
                <CopyLine text={h.install} />
              </>
            )}
            {h.installed && h.id in KEY_COMPANY && <ApiKey harness={h.id as HarnessId} company={KEY_COMPANY[h.id]} />}
            {h.installed && h.id === "opencode" && (
              <>
                <div className="hint">OpenCode can use an API key from any of these. A key saved here is the same one that company's own agent uses.</div>
                {Object.entries(KEY_COMPANY).map(([id, company]) => (
                  <ApiKey key={id} harness={id as HarnessId} company={company} bare />
                ))}
              </>
            )}
          </Choice>
        ))}
      </div>
      {harnesses.some((h) => !h.installed || signedOut({ offers }, h.id)) && (
        <button
          className="btn subtle"
          disabled={checking}
          onClick={() => {
            setChecking(true);
            void refreshMachine().finally(() => setChecking(false));
          }}
        >
          {checking ? <span className="spinner" /> : null} Check again
        </button>
      )}
      {none && <div className="field-error">George needs at least one of these to answer.</div>}
      <p className="hint">You can switch between them at any time from the top of the chat, even in the middle of a conversation.</p>
      <Toggle
        on={settings.fullAccess}
        onChange={(on) => setSetting("fullAccess", on)}
        label="Act without asking"
        note={`Lets the agent run any command on this ${COMPUTER} with no confirmation. Off, it can read files and edit yours, and commands are refused: a card in the chat offers to turn this on when that gets in the way. George asks before sending, paying or deleting in apps, but an agent that can run commands could get around it, so turn this on only if you trust it with your ${COMPUTER}.`}
      />
    </div>
  );
}

/* ── What macOS lets George do ───────────────────────────────────────── */

type Permissions = { microphone: boolean; accessibility: boolean; screen: boolean };

const PERMISSIONS: Record<keyof Permissions, [string, string]> = {
  microphone: ["Microphone", "to hear you"],
  accessibility: ["Accessibility", "to click and type"],
  screen: ["Screen Recording", "to see the screen"],
};

/** Each permission, with a button of its own to ask macOS for it. */
function PermissionList({ of }: { of: (keyof Permissions)[] }) {
  const [allowed, setAllowed] = useState<Permissions | null>(null);
  const [problem, setProblem] = useState("");
  const missing = !!allowed && of.some((which) => !allowed[which]);
  const check = () => void invoke<Permissions>("permissions").then(setAllowed, () => setAllowed(null));
  const ask = (which: keyof Permissions) =>
    void invoke("permission_ask", { which }).then(
      () => {
        setProblem("");
        check();
      },
      (e) => setProblem(String(e)),
    );
  useEffect(() => {
    check();
    window.addEventListener("focus", check);
    return () => window.removeEventListener("focus", check);
  }, []);
  // Switched on in System Settings, which may be beside this window: show it right away.
  useEffect(() => {
    if (!missing) return;
    const again = setInterval(check, 1500);
    return () => clearInterval(again);
  }, [missing]);

  if (!allowed) return null;
  return (
    <div className="perms">
      {of.map((which) => {
        const [name, why] = PERMISSIONS[which];
        return (
          <div key={which} className="perm">
            <span className={"dot" + (allowed[which] ? " ok" : "")} />
            <span className="perm-name">{name}</span>
            <span className="perm-why">{why}</span>
            {allowed[which] ? (
              <span className="perm-state">Allowed</span>
            ) : (
              <button className="btn small" aria-label={`Allow ${name}`} onClick={() => ask(which)}>
                Allow
              </button>
            )}
          </div>
        );
      })}
      {missing && (
        <div className="hint">
          {WINDOWS
            ? "Switch the microphone on for desktop apps in the Settings page that opens."
            : "Agree when macOS asks, or switch George on in the System Settings page that opens. If it still says Allow here afterwards, quit George and open it again."}
        </div>
      )}
      {problem && <div className="hint">{problem}</div>}
    </div>
  );
}

/* ── Hearing you ─────────────────────────────────────────────────────── */

const LANGUAGES: [string, string][] = [
  ["auto", "Detect automatically"],
  ["en", "English"],
  ["he", "עברית"],
  ["ar", "العربية"],
  ["es", "Español"],
  ["fr", "Français"],
  ["de", "Deutsch"],
  ["ru", "Русский"],
  ["pt", "Português"],
  ["it", "Italiano"],
  ["ja", "日本語"],
  ["zh", "中文"],
];

/** `recommended`: the one to get first, marked so. */
function ModelRow({ id, recommended = false }: { id: string; recommended?: boolean }) {
  const model = useStore((s) => s.machine?.models.find((m) => m.id === id));
  const chosen = useStore((s) => s.settings.sttModel === id);
  const setSetting = useStore((s) => s.setSetting);
  const job = `model:${id}`;
  const { running, done, total, error } = useJob(job);
  const another = useAnyRunning("model:") && !running;
  if (!model) return null;

  const download = () =>
    runJob(
      job,
      async () => {
        const onProgress = new Channel<{ done: number; total: number }>();
        onProgress.onmessage = (at) => tellJob(job, at);
        await invoke("whisper_download", { id, onProgress });
        await refreshMachine();
        setSetting("sttModel", id);
      },
      model.bytes,
    );

  const pct = percent(done, total);
  return (
    <div className={"model-row" + (chosen && model.downloaded ? " chosen" : "")}>
      <button className="model-pick" disabled={!model.downloaded} onClick={() => setSetting("sttModel", id)}>
        <span className="choice-radio">{chosen && model.downloaded && <IconCheck size={13} />}</span>
        <span className="choice-text">
          <span className="choice-title">
            {model.name}
            {recommended && !model.downloaded && <Badge ok>Recommended</Badge>}
          </span>
          <span className="choice-note">{model.note}</span>
        </span>
      </button>
      <div className="model-side">
        {running ? (
          <>
            <div className="progress" aria-label={`Downloading, ${pct}%`}>
              <div style={{ width: `${pct}%` }} />
            </div>
            <span className="model-size">{pct}%</span>
            <button className="icon-btn" title="Stop the download" onClick={() => void invoke("whisper_cancel_download")}>
              <IconStop size={15} />
            </button>
          </>
        ) : model.downloaded ? (
          <>
            <Badge ok>Ready</Badge>
            <button
              className="link"
              onClick={() => void invoke("whisper_delete_model", { id }).then(() => void refreshMachine())}
            >
              Remove
            </button>
          </>
        ) : (
          <button className={"btn small" + (recommended ? " primary" : "")} disabled={another} title={another ? "Another model is downloading" : undefined} onClick={() => void download()}>
            <IconDownload size={14} /> {mb(model.bytes)}
          </button>
        )}
      </div>
      {error && <div className="field-error wide">{error}</div>}
    </div>
  );
}

/** With a key held, or just by talking. */
function HowToTalk() {
  const handsFree = useStore((s) => s.settings.handsFree);
  const setSetting = useStore((s) => s.setSetting);
  // Read again whenever anything it depends on changes.
  const why = useStore(() => cannotListen());
  const problem = useEar((s) => s.problem);
  return (
    <div className="choices side-by-side">
      <Choice chosen={!handsFree} onPick={() => setSetting("handsFree", false)} title="Hold a key" note="George listens only while the talk key is down." />
      <Choice
        chosen={handsFree}
        disabled={!!why && !handsFree}
        onPick={() => setSetting("handsFree", true)}
        title="Say “Hey George”"
        note={why || "Then just talk, also while he works or answers. After twenty quiet seconds, or “thanks, that's all”, he waits for his name again."}
      >
        {handsFree && (
          <div className="hint">
            The microphone stays on, and {COMPUTER === "PC" ? "Windows" : "macOS"} shows that it does. What's heard is written down on this {COMPUTER}, and
            anything not meant for George is forgotten at once. Once he's awake, whatever he hears is a request, from anyone in the room. Headphones keep him from
            hearing himself. The talk key still works.
          </div>
        )}
        {handsFree && problem && <div className="field-error">{problem}</div>}
      </Choice>
    </div>
  );
}

/** `few`: only the two models worth starting with, for setting up. Settings shows them all. */
/** Turbo for any language, and the one tuned for Hebrew. */
export const FIRST_MODELS = ["turbo", "hebrew"];

export function ListenPanel({ few = false }: { few?: boolean }) {
  const machine = useStore((s) => s.machine);
  const settings = useStore((s) => s.settings);
  const setSetting = useStore((s) => s.setSetting);
  const local = settings.stt === "local";

  return (
    <div className="panel">
      {settings.stt !== "off" && <PermissionList of={["microphone"]} />}
      {settings.stt !== "off" && <HowToTalk />}
      <div className="choices">
        <Choice
          chosen={local}
          onPick={() => setSetting("stt", "local")}
          title={`On this ${COMPUTER}`}
          note="Whisper runs locally. Private, free, and works offline."
          right={<Badge ok>Recommended</Badge>}
        >
          {local && (
            <>
              {!machine?.whisper_server ? (
                <div className="need">
                  <div className="hint">
                    Local transcription runs on whisper.cpp, which isn't installed yet.
                    {machine?.homebrew ? "" : " It installs with Homebrew, which is missing too: get it from brew.sh first."}
                  </div>
                  {machine?.homebrew ? (
                    <Installer tool="whisper" label="Install whisper.cpp" onDone={() => {}} />
                  ) : (
                    <button className="btn subtle" onClick={() => void refreshMachine()}>
                      Check again
                    </button>
                  )}
                </div>
              ) : (
                <div className="hint ok-line">
                  <IconCheck size={14} /> whisper.cpp is installed
                </div>
              )}
              {few && !machine?.models.some((m) => m.downloaded && FIRST_MODELS.includes(m.id)) && (
                <div className="hint">
                  Download the recommended model to talk to George. It turns your voice into text right here on this {COMPUTER}, so nothing you say is sent anywhere.
                </div>
              )}
              <div className="models">
                {(machine?.models ?? []).filter((m) => !few || FIRST_MODELS.includes(m.id)).map((m) => (
                  <ModelRow key={m.id} id={m.id} recommended={few && m.id === settings.sttModel} />
                ))}
              </div>
            </>
          )}
        </Choice>
        <Choice
          chosen={settings.stt === "gemini"}
          onPick={() => setSetting("stt", "gemini")}
          title="In the cloud"
          note="Google Gemini transcribes your recordings. Nothing to download; needs an API key."
        >
          {settings.stt === "gemini" && (
            <input
              className="field"
              type="password"
              placeholder="Gemini API key"
              spellCheck={false}
              autoComplete="off"
              value={settings.geminiKey}
              onChange={(e) => setSetting("geminiKey", e.target.value)}
            />
          )}
        </Choice>
        <Choice chosen={settings.stt === "off"} onPick={() => setSetting("stt", "off")} title="No voice input" note="Type only. You can turn this on later." />
      </div>
      {local && (
        <label className="select-row">
          <span>Language you speak</span>
          <select value={settings.language} onChange={(e) => setSetting("language", e.target.value)}>
            {LANGUAGES.map(([code, name]) => (
              <option key={code} value={code}>
                {name}
              </option>
            ))}
          </select>
        </label>
      )}
    </div>
  );
}

/* ── Talking back ────────────────────────────────────────────────────── */

const SAMPLES: Record<string, string> = {
  he: "היי, אני מיילו. במה אפשר לעזור?",
  en: "Hi, I'm George. What can I help with?",
  es: "Hola, soy George. ¿En qué puedo ayudar?",
  fr: "Bonjour, je suis George. Comment puis-je aider ?",
  de: "Hallo, ich bin George. Wobei kann ich helfen?",
  ru: "Привет, я Майло. Чем помочь?",
  ar: "مرحباً، أنا مايلو. كيف أساعدك؟",
};

const BLUE = "blue";

/** Getting BlueTTS, and removing it. */
function BlueRow({ onChange }: { onChange: () => void }) {
  const [status, setStatus] = useState<{ installed: boolean; cannot: string; bytes: number } | null>(null);
  const { running, done, total, what, error } = useJob(BLUE);
  const look = () => void invoke<typeof status>("blue_status").then(setStatus).catch(() => {});
  useEffect(look, [running]);
  if (!status) return null;

  const download = () =>
    runJob(
      BLUE,
      async () => {
        const onProgress = new Channel<{ done: number; total: number; what: string }>();
        onProgress.onmessage = (at) => tellJob(BLUE, at);
        await invoke("blue_install", { onProgress });
        // The reason it was wanted. Another voice picked meanwhile is left alone.
        const { settings, setSetting } = useStore.getState();
        if (!settings.voice || settings.voice.startsWith("blue:")) setSetting("voice", settings.voice || "blue:noa");
      },
      status.bytes,
    );
  const remove = async () => {
    stopSpeaking();
    await invoke("blue_remove").catch((e) => tellJob(BLUE, { error: String(e) }));
    const { settings, setSetting } = useStore.getState();
    const left = await invoke<string[]>("blue_voices").catch(() => [] as string[]);
    if (!left.length && settings.voice.startsWith("blue:")) setSetting("voice", "");
    look();
    onChange();
  };
  const pct = percent(done, total);
  return (
    <div className="model-row">
      <div className="model-pick">
        <span className="choice-text">
          <span className="choice-title">BlueTTS</span>
          <span className="choice-note">
            {status.cannot || (running ? `${what || "Downloading"}… You can close this, it goes on.` : "Four voices that speak Hebrew, English, Spanish, Italian and German, offline on this computer.")}
          </span>
        </span>
      </div>
      <div className="model-side">
        {running ? (
          <>
            <div className="progress" aria-label={`${what || "Downloading"}, ${pct}%`}>
              <div style={{ width: `${pct}%` }} />
            </div>
            <span className="model-size">{pct}%</span>
            <button className="icon-btn" title="Stop the download" onClick={() => void invoke("blue_cancel")}>
              <IconStop size={15} />
            </button>
          </>
        ) : status.installed ? (
          <>
            <Badge ok>Ready</Badge>
            <button className="link" onClick={() => void remove()}>
              Remove
            </button>
          </>
        ) : (
          !status.cannot && (
            <button className="btn small" onClick={() => void download()}>
              <IconDownload size={14} /> {mb(status.bytes)}
            </button>
          )
        )}
      </div>
      {error && <div className="field-error wide">{error}</div>}
    </div>
  );
}

export function SpeakPanel() {
  const machine = useStore((s) => s.machine);
  const settings = useStore((s) => s.settings);
  const setSetting = useStore((s) => s.setSetting);
  const speaking = useVoice((s) => s.speaking);
  const voices = machine?.voices ?? [];
  const mine = machine?.language ?? "en";
  const [all, setAll] = useState(false);
  const [blue, setBlue] = useState<string[]>([]);
  const { running: fetchingBlue } = useJob(BLUE);
  // Looked for again when its download ends, whether or not this page was open for it.
  useEffect(() => {
    void invoke<string[]>("blue_voices").then(setBlue).catch(() => {});
  }, [fetchingBlue]);
  // The Mac's own language and English first: that's what most answers are in.
  const close = voices.filter(([, locale]) => locale.startsWith(mine) || locale.startsWith("en_US") || locale.startsWith("en_GB"));
  const shown = all || close.length === 0 ? voices : close;

  const preview = (name: string, locale: string) => {
    const id = `preview:${name}`;
    if (speaking === id) return stopSpeaking();
    void speak(SAMPLES[locale.slice(0, 2)] ?? SAMPLES.en, id, name);
  };

  return (
    <div className="panel">
      <div className="choices">
        <Choice chosen={!settings.voice} onPick={() => setSetting("voice", "")} title="No voice" note="Answers stay in writing." />
      </div>
      <div className="list-label">BlueTTS · natural voices</div>
      <div className="models">
        <BlueRow onChange={() => void invoke<string[]>("blue_voices").then(setBlue).catch(() => {})} />
      </div>
      {blue.length > 0 && (
        <>
          <div className="voice-list">
            {blue.map((name) => {
              const id = `blue:${name}`;
              return (
                <div key={id} className={"voice" + (settings.voice === id ? " chosen" : "")}>
                  <button className="voice-pick" onClick={() => setSetting("voice", id)}>
                    <span className="choice-radio">{settings.voice === id && <IconCheck size={13} />}</span>
                    <span className="choice-title">{name[0].toUpperCase() + name.slice(1)}</span>
                    <span className="voice-locale">Hebrew, English and more</span>
                  </button>
                  <button className="icon-btn" title="Listen" onClick={() => preview(id, "he_IL")}>
                    {speaking === `preview:${id}` ? <IconStop size={15} /> : <IconPlay size={15} />}
                  </button>
                </div>
              );
            })}
          </div>
        </>
      )}
      <div className="list-label">Voices of your {COMPUTER}</div>
      <div className="voice-list">
        {shown.map(([name, locale]) => (
          <div key={name + locale} className={"voice" + (settings.voice === name ? " chosen" : "")}>
            <button className="voice-pick" onClick={() => setSetting("voice", name)}>
              <span className="choice-radio">{settings.voice === name && <IconCheck size={13} />}</span>
              <span className="choice-title">{name}</span>
              <span className="voice-locale">{locale.replace("_", "-")}</span>
            </button>
            <button className="icon-btn" title="Listen" onClick={() => preview(name, locale)}>
              {speaking === `preview:${name}` ? <IconStop size={15} /> : <IconPlay size={15} />}
            </button>
          </div>
        ))}
      </div>
      {!all && close.length > 0 && close.length < voices.length && (
        <button className="link" onClick={() => setAll(true)}>
          Show all {voices.length} voices
        </button>
      )}
      <p className="hint">
        {WINDOWS
          ? "These are the voices Windows has. More languages can be added in its Settings, under Time & language, Speech."
          : "These are your Mac's voices. Better-sounding ones can be added in System Settings → Accessibility → Spoken Content → System Voice → Manage Voices."}
      </p>
      {settings.voice && (
        <Toggle
          on={settings.autoSpeak}
          onChange={(on) => setSetting("autoSpeak", on)}
          label="Read answers aloud"
          note="Off, an answer is read only when you press the speaker under it."
        />
      )}
    </div>
  );
}

/* ── Operating the Mac ───────────────────────────────────────────────── */

export function DesktopPanel() {
  const machine = useStore((s) => s.machine);
  const settings = useStore((s) => s.settings);
  const setSetting = useStore((s) => s.setSetting);
  const company = useStore(companyOf);

  return (
    <div className="panel">
      <Toggle
        on={settings.desktop}
        onChange={(on) => setSetting("desktop", on)}
        label="Let George work on the screen"
        note={`It looks at your whole screen, and clicks and types for you when you ask, with the same model as the rest of the chat. While it works, pictures of the screen go to ${company} (you're using ${HARNESS_NAMES[settings.harness]}), so close what you don't want seen. Move the mouse and it waits; press Escape twice and it stops.`}
      />
      <PermissionList of={settings.desktop && !WINDOWS ? ["microphone", "accessibility", "screen"] : ["microphone"]} />
      {settings.desktop && (
        <>
          <div className="status-card">
            <div className="status-head">
              <div>
                <div className="choice-title">agent-desktop</div>
                <div className="choice-note">{machine?.agent_desktop || "Optional. Finds open browser tabs and named buttons without a picture, and lets the agent finish a job inside an app."}</div>
              </div>
              <Badge ok={!!machine?.agent_desktop}>{machine?.agent_desktop ? "Detected" : "Missing"}</Badge>
            </div>
            {machine && !machine.agent_desktop &&
              (machine.npm ? (
                <Installer tool="agent-desktop" label="Install agent-desktop" onDone={() => {}} />
              ) : (
                <>
                  <div className="hint">It installs with npm, which isn't on this {COMPUTER}. Install Node.js from nodejs.org, then check again.</div>
                  <button className="btn subtle" onClick={() => void refreshMachine()}>
                    Check again
                  </button>
                </>
              ))}
          </div>
        </>
      )}
    </div>
  );
}
