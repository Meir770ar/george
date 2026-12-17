import { useEffect, useState, type ReactNode } from "react";
import { COMPUTER } from "../lib/system";
import { installedHarnesses, useStore } from "../store";
import { DesktopPanel, HarnessPanel, ListenPanel, SpeakPanel, refreshMachine } from "./SetupPanels";
import { IconCheck } from "./icons";
import { George } from "./George";

function Found({ ok, name, detail }: { ok: boolean; name: string; detail: string }) {
  return (
    <div className="found">
      <span className={"found-mark" + (ok ? " ok" : "")}>{ok ? <IconCheck size={13} /> : null}</span>
      <span className="found-name">{name}</span>
      <span className="found-detail">{detail}</span>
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
  return (
    <div className="found-list">
      {machine.harnesses.map((h) => (
        <Found key={h.id} ok={h.installed} name={h.name} detail={h.installed ? h.version || "Installed" : "Not installed"} />
      ))}
      <Found
        ok={machine.whisper_server}
        name="Local transcription"
        detail={machine.whisper_server ? (ready ? `whisper.cpp · ${ready} model${ready > 1 ? "s" : ""} ready` : "whisper.cpp · no model yet") : "Not installed"}
      />
      <Found ok={machine.voices.length > 0} name="Voices" detail={`${machine.voices.length} on this ${COMPUTER}`} />
      <Found ok={!!machine.agent_desktop} name="agent-desktop" detail={machine.agent_desktop || "Not installed"} />
    </div>
  );
}

const STEPS: { title: string; lead: string; body: () => ReactNode }[] = [
  {
    title: "Meet George",
    lead: `A personal assistant for your ${COMPUTER}, running on the agents you already have. Here's what it found.`,
    body: () => <Welcome />,
  },
  { title: "How should George hear you?", lead: "Talk instead of typing. Pick where your voice gets turned into text.", body: () => <ListenPanel /> },
  { title: "Should George talk back?", lead: "Pick a voice for reading answers aloud, or keep them in writing.", body: () => <SpeakPanel /> },
  { title: "Who does the thinking?", lead: `George works through an agent installed on your ${COMPUTER}, using your own account.`, body: () => <HarnessPanel /> },
  { title: "Should it use your screen?", lead: "George can work inside your apps the way you do: look, click and type. It's off until you turn it on.", body: () => <DesktopPanel /> },
];

export function Onboarding() {
  const [step, setStep] = useState(0);
  const machine = useStore((s) => s.machine);
  const setSetting = useStore((s) => s.setSetting);
  const last = step === STEPS.length - 1;

  // Sensible starting choices from what's on the machine.
  useEffect(() => {
    void refreshMachine().then((m) => {
      if (!m) return;
      const st = useStore.getState();
      const here = installedHarnesses(m);
      if (here.length && !here.includes(st.settings.harness)) st.setSetting("harness", here[0]);
      const ready = m.models.find((x) => x.downloaded);
      if (m.whisper_server && ready) {
        st.setSetting("stt", "local");
        st.setSetting("sttModel", ready.id);
      }
      if (m.language === "he") st.setSetting("sttModel", ready?.id ?? "hebrew");
    });
  }, []);

  const blocked = !machine || (step === 3 && installedHarnesses(machine).length === 0);
  const current = STEPS[step];
  return (
    <div className="onboarding" data-tauri-drag-region>
      <div className="onboard-card">
        <div className="onboard-mark">
          <George size={84} alive />
        </div>
        <h1>{current.title}</h1>
        <p className="onboard-lead">{current.lead}</p>
        <div className="onboard-body">{current.body()}</div>
        <div className="onboard-foot">
          <div className="dots" aria-label={`Step ${step + 1} of ${STEPS.length}`}>
            {STEPS.map((_, i) => (
              <span key={i} className={i === step ? "on" : i < step ? "past" : ""} />
            ))}
          </div>
          <div className="onboard-actions">
            {step > 0 && (
              <button className="btn ghost" onClick={() => setStep(step - 1)}>
                Back
              </button>
            )}
            <button
              className="btn primary"
              disabled={blocked}
              onClick={() => (last ? setSetting("onboarded", true) : setStep(step + 1))}
            >
              {last ? "Start chatting" : "Continue"}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
