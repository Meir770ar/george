import { useEffect, useRef, useState, type ReactNode } from "react";
import { COMPUTER, WINDOWS } from "../lib/system";
import { invoke } from "@tauri-apps/api/core";
import { DEFAULT_PAD_BUTTONS, useStore } from "../store";
import { DesktopPanel, HarnessPanel, ListenPanel, SpeakPanel } from "./SetupPanels";
import { PhonePanel } from "./PhonePanel";
import { George } from "./George";
import { IconKeyboard, IconMic, IconPhone, IconScreen, IconSettings, IconSpeaker, IconX } from "./icons";

const MAC_KEYS: Record<string, string> = { ctrl: "⌃", alt: "⌥", shift: "⇧", super: "⌘", cmd: "⌘" };
const PC_KEYS: Record<string, string> = { ctrl: "Ctrl", alt: "Alt", shift: "Shift", super: "Win", cmd: "Win" };

const TABS = ["Assistant", "Listening", "Voice", "Mac control", "Phone", "Shortcuts", "General"] as const;
type Tab = (typeof TABS)[number];

/** Each page by its name in the list, and a line on what's decided there. */
const PAGES: Record<Tab, { name: string; lead: string; icon: ReactNode }> = {
  Assistant: { name: "Assistant", lead: "The agent that does George's thinking, on your own account.", icon: <George size={19} /> },
  Listening: { name: "Listening", lead: "How you talk to George, and where your voice becomes text.", icon: <IconMic size={18} /> },
  Voice: { name: "Voice", lead: "How George sounds when he answers.", icon: <IconSpeaker size={18} /> },
  "Mac control": { name: `${COMPUTER} control`, lead: `Working in the apps on your ${COMPUTER}, and what George is allowed.`, icon: <IconScreen size={18} /> },
  Phone: { name: "Phone", lead: "George on your phone: the Android app, or the web app over Tailscale.", icon: <IconPhone size={18} /> },
  Shortcuts: { name: "Shortcuts", lead: "The talk key, and a game controller if you have one.", icon: <IconKeyboard size={18} /> },
  General: { name: "General", lead: "Updates, sounds and the rest.", icon: <IconSettings size={18} /> },
};

/** Records a keyboard shortcut: click, press the keys, done. */
function KeyRecorder({ value, onChange }: { value: string; onChange: (keys: string) => void }) {
  const [recording, setRecording] = useState(false);
  useEffect(() => {
    if (!recording) return;
    // While picking, the current shortcut shouldn't fire.
    void invoke("set_talk_shortcut", { keys: "" }).catch(() => {});
    const onKey = (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopPropagation();
      if (e.key === "Escape") return setRecording(false);
      if (["Shift", "Alt", "Meta", "Control"].includes(e.key)) return;
      const mods = [e.ctrlKey && "ctrl", e.altKey && "alt", e.shiftKey && "shift", e.metaKey && "super"].filter(Boolean);
      // A global shortcut with no modifier would swallow that key everywhere.
      if (!mods.length) return;
      onChange([...mods, e.code].join("+"));
      setRecording(false);
    };
    window.addEventListener("keydown", onKey, true);
    return () => {
      window.removeEventListener("keydown", onKey, true);
      void invoke("set_talk_shortcut", { keys: useStore.getState().settings.talkKey }).catch(() => {});
    };
  }, [recording]); // eslint-disable-line react-hooks/exhaustive-deps

  const shown = value
    .split("+")
    .filter(Boolean)
    .map((k) => (WINDOWS ? PC_KEYS : MAC_KEYS)[k] ?? k.replace(/^Key|^Digit/, ""));
  return (
    <span className="inline">
      <button className={"key-box" + (recording ? " recording" : "")} onClick={() => setRecording(!recording)}>
        {recording ? "Press the keys…" : shown.length ? shown.map((k, i) => <kbd key={i}>{k}</kbd>) : "None"}
      </button>
      {value && !recording && (
        <button className="link" onClick={() => onChange("")}>
          Clear
        </button>
      )}
    </span>
  );
}

const PAD_BUTTONS: [string, string][] = [
  ["", "None"],
  ["cross", "✕ Cross"],
  ["circle", "○ Circle"],
  ["square", "□ Square"],
  ["triangle", "△ Triangle"],
  ["l1", "L1"],
  ["r1", "R1"],
  ["l2", "L2"],
  ["l3", "L3 (left stick press)"],
  ["r3", "R3 (right stick press)"],
  ["options", "Options"],
  ["share", "Share"],
  ["up", "D-pad up"],
  ["down", "D-pad down"],
  ["left", "D-pad left"],
  ["right", "D-pad right"],
];

/** Actions by where they apply; two in different groups may share a button. */
const PAD_ACTIONS: { group: string; note: string; actions: [string, string][] }[] = [
  {
    group: "Anywhere, with R2 held",
    note: "These work whichever app is in front.",
    actions: [
      ["talk", "Talk to George (hold)"],
      ["stop", "Stop the answer and the voice"],
    ],
  },
  {
    group: "Dictation",
    note: "Hold to speak. In George it's sent; in another app it's typed into the field you're in.",
    actions: [["dictate", "Dictate (hold)"]],
  },
  {
    group: "In George's window",
    note: "The left stick scrolls the conversation.",
    actions: [
      ["send", "Send what's written"],
      ["cancel", "Cancel or quiet"],
      ["prev", "Previous chat"],
      ["next", "Next chat"],
      ["new", "New chat"],
    ],
  },
];

function Shortcuts() {
  const settings = useStore((s) => s.settings);
  const setSetting = useStore((s) => s.setSetting);
  const [error, setError] = useState("");
  const [access, setAccess] = useState<boolean | null>(null);

  const checkAccess = () =>
    void invoke<boolean>("controller_pointer_permission", { prompt: false }).then(setAccess).catch(() => setAccess(null));
  useEffect(() => {
    checkAccess();
    // Granting it happens in System Settings: notice when you come back.
    const onFocus = () => checkAccess();
    window.addEventListener("focus", onFocus);
    return () => window.removeEventListener("focus", onFocus);
  }, []);

  const setKeys = async (keys: string) => {
    try {
      await invoke("set_talk_shortcut", { keys });
      setSetting("talkKey", keys);
      setError("");
    } catch (e) {
      setError(String(e));
    }
  };

  const clash = (group: [string, string][], action: string) => {
    const button = settings.padButtons[action];
    return !!button && group.some(([other]) => other !== action && settings.padButtons[other] === button);
  };

  return (
    <div className="panel">
      <section className="section">
        <h3>Keyboard</h3>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Hold to talk</div>
            <div className="toggle-note">From any app: hold, speak, let go and it's sent. A quick tap just brings George up.</div>
          </div>
          <KeyRecorder value={settings.talkKey} onChange={(keys) => void setKeys(keys)} />
        </div>
        {error && <div className="field-error">{error}</div>}
      </section>

      <section className="section">
        <h3>Game controller</h3>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Use a controller with George</div>
            <div className="toggle-note">Works whichever app is in front, over USB or Bluetooth.</div>
          </div>
          <button
            className={"switch" + (settings.padEnabled ? " on" : "")}
            role="switch"
            aria-checked={settings.padEnabled}
            aria-label="Use a controller with George"
            onClick={() => setSetting("padEnabled", !settings.padEnabled)}
          >
            <span />
          </button>
        </div>
      </section>

      {settings.padEnabled && (
        <>
          {PAD_ACTIONS.map((g) => (
            <section className="section" key={g.group}>
              <h3>{g.group}</h3>
              <div className="toggle-note">{g.note}</div>
              {g.actions.map(([action, label]) => (
                <label className="row" key={action}>
                  <span className="toggle-label plain">{label}</span>
                  <span className="inline">
                    {clash(g.actions, action) && <span className="field-error">Same button twice</span>}
                    <select
                      value={settings.padButtons[action] ?? ""}
                      onChange={(e) => setSetting("padButtons", { ...settings.padButtons, [action]: e.target.value })}
                    >
                      {PAD_BUTTONS.map(([id, name]) => (
                        <option key={id} value={id}>
                          {name}
                        </option>
                      ))}
                    </select>
                  </span>
                </label>
              ))}
            </section>
          ))}

          <section className="section">
            <h3>In other apps</h3>
            <div className="row">
              <div className="toggle-text">
                <div className="toggle-label">Use the controller as a mouse</div>
                <div className="toggle-note">Right stick moves the pointer, ✕ and ○ click, left stick scrolls.</div>
              </div>
              <button
                className={"switch" + (settings.padMouse ? " on" : "")}
                role="switch"
                aria-checked={settings.padMouse}
                aria-label="Use the controller as a mouse"
                onClick={() => setSetting("padMouse", !settings.padMouse)}
              >
                <span />
              </button>
            </div>
            {settings.padMouse && access !== null && (
              <div className="row">
                <div className="perm">
                  <span className={"dot" + (access ? " ok" : "")} />
                  <span className="perm-name">Accessibility</span>
                  <span className="perm-why">{access ? "George may move the pointer and type" : "Needed to move the pointer and type"}</span>
                </div>
                {!access && (
                  <button className="btn small" onClick={() => void invoke("permission_ask", { which: "accessibility" }).catch((e) => setError(String(e)))}>
                    Allow
                  </button>
                )}
              </div>
            )}
          </section>

          <button className="btn subtle" onClick={() => setSetting("padButtons", DEFAULT_PAD_BUTTONS)}>
            Reset buttons to defaults
          </button>
        </>
      )}
    </div>
  );
}

/** Which version this is, and whether newer ones are looked for. */
function Updates() {
  const on = useStore((s) => s.settings.updates);
  const setSetting = useStore((s) => s.setSetting);
  const [version, setVersion] = useState("");
  const [said, setSaid] = useState("");
  const [looking, setLooking] = useState(false);
  useEffect(() => void invoke<string>("version").then(setVersion).catch(() => {}), []);
  const look = async () => {
    setLooking(true);
    setSaid("");
    try {
      const found = await invoke<{ version: string; ready: boolean; cannot: string }>("update_check");
      setSaid(found.ready ? `George ${found.version} is ready. Press Restart to update, in the sidebar.` : found.cannot ? `George ${found.version} is out, but ${found.cannot}.` : "This is the newest version.");
    } catch (e) {
      setSaid(String(e));
    }
    setLooking(false);
  };
  return (
    <section className="section">
      <h3>Updates</h3>
      <div className="row">
        <div className="toggle-text">
          <div className="toggle-label">Get new versions</div>
          <div className="toggle-note">George looks on GitHub a few times a day, fetches a new version quietly, and waits for you to restart. Nothing about you is sent.</div>
        </div>
        <button className={"switch" + (on ? " on" : "")} role="switch" aria-checked={on} aria-label="Get new versions" onClick={() => setSetting("updates", !on)}>
          <span />
        </button>
      </div>
      <div className="row">
        <div className="toggle-text">
          <div className="toggle-label">George {version}</div>
          {said && <div className="toggle-note" role="status">{said}</div>}
        </div>
        <button className="btn small" disabled={looking} onClick={() => void look()}>
          {looking ? "Looking…" : "Look now"}
        </button>
      </div>
    </section>
  );
}

function General() {
  const setSetting = useStore((s) => s.setSetting);
  const buddy = useStore((s) => s.settings.buddy);
  const headStart = useStore((s) => s.settings.headStart);
  const chime = useStore((s) => s.settings.chime);
  return (
    <div className="panel">
      <section className="section">
        <h3>Voice</h3>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Start while I'm still talking</div>
            <div className="toggle-note">
              At each pause, George hands the agent what you've said so far, so it's already working by the time you finish. It holds
              anything that can't be undone until you're done. Needs transcription on this {COMPUTER}.
            </div>
          </div>
          <button
            className={"switch" + (headStart ? " on" : "")}
            role="switch"
            aria-checked={headStart}
            aria-label="Start while I'm still talking"
            onClick={() => setSetting("headStart", !headStart)}
          >
            <span />
          </button>
        </div>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Sound when I stop talking</div>
            <div className="toggle-note">A short chime the moment you let go of the key, so you know you were heard.</div>
          </div>
          <button
            className={"switch" + (chime ? " on" : "")}
            role="switch"
            aria-checked={chime}
            aria-label="Sound when I stop talking"
            onClick={() => setSetting("chime", !chime)}
          >
            <span />
          </button>
        </div>
      </section>
      <section className="section">
        <h3>On screen</h3>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Companion by the pointer</div>
            <div className="toggle-note">
              A small George mark that follows your pointer in every app, and shows when George is listening, working or answering.
            </div>
          </div>
          <button
            className={"switch" + (buddy ? " on" : "")}
            role="switch"
            aria-checked={buddy}
            aria-label="Companion by the pointer"
            onClick={() => setSetting("buddy", !buddy)}
          >
            <span />
          </button>
        </div>
      </section>
      <Updates />
      <section className="section">
        <h3>Setup</h3>
        <div className="row">
          <div className="toggle-text">
            <div className="toggle-label">Run the setup again</div>
            <div className="toggle-note">Goes back through the first-run steps. Your chats stay.</div>
          </div>
          <button className="btn small" onClick={() => setSetting("onboarded", false)}>
            Start
          </button>
        </div>
      </section>
    </div>
  );
}

export function Settings() {
  const open = useStore((s) => s.settingsOpen);
  const [tab, setTab] = useState<Tab>("Assistant");
  const at = useStore((s) => s.settingsAt);
  useEffect(() => {
    if (!open || !at) return;
    setTab(at as Tab);
    useStore.setState({ settingsAt: null });
  }, [open, at]);
  const close = () => useStore.setState({ settingsOpen: false });

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && close();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open]);

  // Each page begins at its top.
  const pane = useRef<HTMLDivElement>(null);
  useEffect(() => void pane.current?.scrollTo(0, 0), [tab]);

  if (!open) return null;
  const page = PAGES[tab];
  return (
    <div className="scrim" onMouseDown={(e) => e.target === e.currentTarget && close()}>
      <div className="settings" role="dialog" aria-label="Settings">
        <nav className="settings-nav" aria-label="Settings pages">
          <h2>Settings</h2>
          {TABS.map((t) => (
            <button key={t} className={t === tab ? "on" : ""} aria-current={t === tab ? "page" : undefined} title={PAGES[t].name} onClick={() => setTab(t)}>
              {PAGES[t].icon}
              <span>{PAGES[t].name}</span>
            </button>
          ))}
        </nav>
        <div className="settings-pane" ref={pane}>
          <button className="icon-btn settings-close" title="Close" onClick={close}>
            <IconX size={18} />
          </button>
          <div className="settings-page" key={tab}>
            <header>
              <h1>{page.name}</h1>
              <p>{page.lead}</p>
            </header>
            {tab === "Assistant" && <HarnessPanel />}
            {tab === "Listening" && <ListenPanel />}
            {tab === "Voice" && <SpeakPanel />}
            {tab === "Mac control" && <DesktopPanel />}
            {tab === "Phone" && <PhonePanel />}
            {tab === "Shortcuts" && <Shortcuts />}
            {tab === "General" && <General />}
          </div>
        </div>
      </div>
    </div>
  );
}
