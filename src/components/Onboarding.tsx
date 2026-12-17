import { useEffect, useRef, useState, type ReactNode } from "react";
import { COMPUTER, WINDOWS } from "../lib/system";
import { installedHarnesses, useStore } from "../store";
import { DesktopPanel, FIRST_MODELS, HarnessPanel, ListenPanel, SpeakPanel, refreshMachine } from "./SetupPanels";
import { useTrial } from "../lib/trial";
import { useFlash } from "../lib/local";
import { useVoice } from "../lib/voice";
import { useEar } from "../lib/hands";
import { IconArrowUp, IconCheck, IconMic, IconScreen, IconSpeaker } from "./icons";
import { George } from "./George";
import { Listening } from "./Listening";

const KEYS: Record<string, string> = WINDOWS
  ? { ctrl: "Ctrl", alt: "Alt", shift: "Shift", super: "Win", cmd: "Win" }
  : { ctrl: "⌃", alt: "⌥", shift: "⇧", super: "⌘", cmd: "⌘" };
const keysOf = (combo: string) =>
  combo
    .split("+")
    .filter(Boolean)
    .map((k) => KEYS[k] ?? k.replace(/^Key|^Digit/, ""));

/** One thing found on the computer, as a tile. */
function Found({ ok, name, detail }: { ok: boolean; name: string; detail: string }) {
  return (
    <div className={"found" + (ok ? " ok" : "")}>
      <span className="found-mark">{ok ? <IconCheck size={13} /> : null}</span>
      <span className="found-text">
        <span className="found-name">{name}</span>
        <span className="found-detail">{detail}</span>
      </span>
    </div>
  );
}

/** First look at the machine: what's here already, before any choices. */
function Welcome() {
  const machine = useStore((s) => s.machine);
  if (!machine) {
    return (
      <div className="scanning">
        <span className="spinner" /> Looking at what's on this {COMPUTER}…
      </div>
    );
  }
  const ready = machine.models.filter((m) => m.downloaded).length;
  const agents = machine.harnesses.filter((h) => h.installed).length;
  return (
    <>
      <div className="found-head">
        {agents ? `${agents} agent${agents > 1 ? "s" : ""} found on this ${COMPUTER}` : `No agent on this ${COMPUTER} yet. The next step says how to get one.`}
      </div>
      <div className="found-grid">
        {machine.harnesses.map((h) => (
          <Found key={h.id} ok={h.installed} name={h.name} detail={h.installed ? h.version || "Installed" : "Not installed"} />
        ))}
        <Found
          ok={machine.whisper_server}
          name="Speech to text"
          detail={machine.whisper_server ? (ready ? `Whisper · ${ready} model${ready > 1 ? "s" : ""}` : "Whisper · no model yet") : "Not installed"}
        />
        <Found ok={machine.voices.length > 0} name="Voices" detail={`${machine.voices.length} on this ${COMPUTER}`} />
      </div>
    </>
  );
}

/** Try it once, for real: call him the way that was chosen and give a short command,
 *  and see each stage as it happens. */
function TryIt() {
  const talkKey = useStore((s) => s.settings.talkKey);
  const keys = keysOf(talkKey);
  const settings = useStore((s) => s.settings);
  const canHear = useStore((s) => s.settings.stt !== "off" && (s.settings.stt !== "local" || (!!s.machine?.whisper_server && s.machine.models.some((m) => m.id === s.settings.sttModel && m.downloaded))));
  const handsFree = settings.handsFree && settings.stt === "local";
  const mic = useVoice((v) => v.mic);
  const ear = useEar((e) => e.state);
  const heard = useTrial((t) => t.heard);
  const heardAt = useTrial((t) => t.at);
  const flash = useFlash((f) => f);
  const [flashBefore] = useState(() => useFlash.getState().id);
  // An answer the agent wrote, if it was something only the agent could do.
  const answer = useStore((s) => {
    if (!heardAt) return "";
    const c = s.conversations.find((x) => x.updatedAt >= heardAt);
    if (!c || s.running[c.id]) return "";
    const last = c.messages[c.messages.length - 1];
    return last?.role === "assistant" ? last.parts.map((p) => (p.kind === "text" ? p.text : "")).join(" ").trim() || last.error || "" : "";
  });

  useEffect(() => {
    useTrial.setState({ on: true, heard: "", at: 0 });
    return () => useTrial.setState({ on: false });
  }, []);

  const done = heardAt ? (flash.id > flashBefore ? flash.text : answer) : "";
  const stage = done ? "done" : heard ? "doing" : mic === "transcribing" ? "writing" : mic === "recording" || ear === "awake" ? "listening" : "waiting";
  const say = "Open Calculator";

  if (!canHear) {
    return (
      <div className="tryit">
        <p className="hint">Listening isn't set up, so there's nothing to try yet. Go back to Listening, or carry on and type to George instead.</p>
      </div>
    );
  }
  return (
    <div className="tryit">
      <div className="tryit-how">
        <div className="tryit-way">
          <span className="ready-label">Hold</span>
          <span className="ready-keys">{keys.map((k, i) => <kbd key={i}>{k}</kbd>)}</span>
          <span className="ready-label">and say</span>
          <span className="tryit-said">“{say}”</span>
        </div>
        {handsFree && (
          <div className="tryit-way">
            <span className="ready-label">or just say</span>
            <span className="tryit-said">“Hey George, {say[0].toLowerCase() + say.slice(1)}”</span>
          </div>
        )}
      </div>
      <div className={"tryit-live " + stage}>
        <Listening size={64} hearing={stage === "listening"} />
        <ol className="tryit-stages">
          <li className={stage !== "waiting" ? "on" : ""}>{stage === "waiting" ? "Waiting for you…" : "Listening"}</li>
          <li className={heard || stage === "writing" ? "on" : ""}>{heard ? <>Heard “{heard}”</> : "Writing down what you said"}</li>
          <li className={heard ? "on" : ""}>{done ? <>{done}</> : "Doing it"}</li>
        </ol>
        {done && (
          <div className="tryit-ok">
            <IconCheck size={16} /> It works. Press Continue.
          </div>
        )}
      </div>
    </div>
  );
}

/** The last step: how to call him, and things to try. */
function Ready() {
  const talkKey = useStore((s) => s.settings.talkKey);
  const keys = keysOf(talkKey);
  return (
    <div className="ready">
      <div className="ready-key">
        <span className="ready-label">Hold to talk, from any app</span>
        <span className="ready-keys">
          {keys.length ? keys.map((k, i) => <kbd key={i}>{k}</kbd>) : <span className="hint">Choose a key in Settings, Shortcuts</span>}
        </span>
      </div>
      <div className="ready-label">Things to try</div>
      <div className="tries">
        {[
          ["Open the calculator and work out 37 times 24", "He clicks the keys himself"],
          ["Mark the total on this page and explain it", "He draws on the screen"],
          ["Write to Dana that I'm on my way", "He asks before anything is sent"],
        ].map(([said, what]) => (
          <div className="try" key={said}>
            <span className="try-said">“{said}”</span>
            <span className="try-what">{what}</span>
          </div>
        ))}
      </div>
    </div>
  );
}

interface Step {
  id: string;
  name: string;
  title: string;
  lead: string;
  icon: ReactNode;
  body: () => ReactNode;
}
const STEPS: Step[] = [
  {
    id: "hello",
    name: "Hello",
    title: "Hi, I'm George.",
    lead: `Say what you want, and I do it in the apps on your ${COMPUTER}: I look at the screen, then click, type and scroll while you watch. I think with the AI agent you already have, on your own account.`,
    icon: <George size={18} />,
    body: () => <Welcome />,
  },
  {
    id: "agent",
    name: "Thinking",
    title: "Who does the thinking?",
    lead: `Pick the agent I work through. You can switch at any time, even in the middle of a conversation.`,
    icon: <IconArrowUp size={17} />,
    body: () => <HarnessPanel />,
  },
  {
    id: "listen",
    name: "Listening",
    title: "How will you talk to me?",
    lead: "Hold a key while you speak, or just say “Hey George”. Your voice can become text right here, offline.",
    icon: <IconMic size={17} />,
    body: () => <ListenPanel few />,
  },
  { id: "voice", name: "Voice", title: "Should I answer aloud?", lead: "Pick a voice for reading answers, or keep them in writing.", icon: <IconSpeaker size={17} />, body: () => <SpeakPanel /> },
  {
    id: "screen",
    name: "Your screen",
    title: "May I use your screen?",
    lead: "To work in your apps I need to see the screen and use the mouse and keyboard. It's off until you turn it on.",
    icon: <IconScreen size={17} />,
    body: () => <DesktopPanel />,
  },
  {
    id: "try",
    name: "Try it",
    title: "Let's try it once.",
    lead: "Call me the way you chose, give a short command, and watch it happen.",
    icon: <IconMic size={17} />,
    body: () => <TryIt />,
  },
  { id: "ready", name: "Ready", title: "You're all set.", lead: "Everything here can be changed later, in Settings.", icon: <IconCheck size={17} />, body: () => <Ready /> },
];

export function Onboarding() {
  const [step, setStep] = useState(0);
  const machine = useStore((s) => s.machine);
  const setSetting = useStore((s) => s.setSetting);
  const page = useRef<HTMLDivElement>(null);
  const last = step === STEPS.length - 1;
  const current = STEPS[step];

  // Sensible starting choices from what's on the machine.
  useEffect(() => {
    void refreshMachine().then((m) => {
      if (!m) return;
      const st = useStore.getState();
      const here = installedHarnesses(m);
      if (here.length && !here.includes(st.settings.harness)) st.setSetting("harness", here[0]);
      const ready = m.models.find((x) => x.downloaded && FIRST_MODELS.includes(x.id));
      if (m.whisper_server && ready) {
        st.setSetting("stt", "local");
        st.setSetting("sttModel", ready.id);
      }
      if (m.language === "he") st.setSetting("sttModel", ready?.id ?? "hebrew");
      else if (!ready) st.setSetting("sttModel", "turbo");
    });
  }, []);
  useEffect(() => void page.current?.scrollTo(0, 0), [step]);

  const blocked = !machine || (current.id === "agent" && installedHarnesses(machine).length === 0);
  const go = (to: number) => to <= step && setStep(to);
  return (
    <div className="onboarding">
      <aside className="onboard-rail" data-tauri-drag-region>
        <div className="onboard-brand" data-tauri-drag-region>
          {current.id === "hello" || current.id === "ready" ? <George size={44} alive /> : <Listening size={44} hearing={false} />}
          <span>George</span>
        </div>
        <ol className="onboard-steps">
          {STEPS.map((s, i) => (
            <li key={s.id}>
              <button className={i === step ? "on" : i < step ? "past" : ""} disabled={i > step} aria-current={i === step ? "step" : undefined} onClick={() => go(i)}>
                <span className="onboard-num">{i < step ? <IconCheck size={13} /> : i + 1}</span>
                {s.name}
              </button>
            </li>
          ))}
        </ol>
        <p className="onboard-note">Nothing is sent anywhere while you set up.</p>
      </aside>
      <main className="onboard-main" ref={page}>
        <div className={"onboard-page" + (current.id === "hello" ? " hello" : "")} key={current.id}>
          {current.id === "hello" && (
            <div className="onboard-hero">
              <George size={132} alive />
            </div>
          )}
          <div className="onboard-kicker">
            Step {step + 1} of {STEPS.length}
          </div>
          <h1>{current.title}</h1>
          <p className="onboard-lead">{current.lead}</p>
          <div className="onboard-body">{current.body()}</div>
        </div>
        <footer className="onboard-foot">
          <div className="onboard-progress" aria-hidden>
            <span style={{ width: `${((step + 1) / STEPS.length) * 100}%` }} />
          </div>
          <div className="onboard-actions">
            {step > 0 && (
              <button className="btn ghost" onClick={() => setStep(step - 1)}>
                Back
              </button>
            )}
            <button className="btn primary big" disabled={blocked} onClick={() => (last ? setSetting("onboarded", true) : setStep(step + 1))}>
              {last ? "Start" : step === 0 ? "Let's set up" : "Continue"}
            </button>
          </div>
        </footer>
      </main>
    </div>
  );
}
