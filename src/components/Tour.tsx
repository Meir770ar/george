import { useEffect, useLayoutEffect, useState } from "react";
import { useStore } from "../store";
import { keysOf } from "../lib/keys";

interface Stop {
  /** The `data-tour` of what's shown; the next one along if it isn't there. */
  at: string[];
  title: string;
  text: (talk: string[]) => string;
}

const STOPS: Stop[] = [
  { at: ["ask"], title: "Ask for anything", text: () => "Write what you want done, in any language, and press Return. George does it, or answers." },
  {
    at: ["talk", "ask"],
    title: "Or just talk",
    text: (talk) => (talk.length ? `Hold ${talk.join(" ")} in any app and speak; let go and it's sent. This button dictates into the box instead.` : "This button turns what you say into text in the box."),
  },
  { at: ["screen"], title: "Your screen", text: () => "On, George sees your screen and clicks, types and draws for you. Off, he only talks." },
  { at: ["model"], title: "Who does the thinking", text: () => "The model, and how hard it thinks. Lighter is quicker for simple things; deeper is for hard ones." },
  { at: ["settings"], title: "Settings", text: () => "Voices, the talk key, “Hey George”, your phone and the rest are here." },
];

const PAD = 8;

/** Five stops around the main screen, the first time it's seen: each lights up a part
 *  of it and says what it's for. */
export function Tour() {
  const toured = useStore((s) => !!s.settings.toured);
  const talkKey = useStore((s) => s.settings.talkKey);
  const setSetting = useStore((s) => s.setSetting);
  const [step, setStep] = useState(0);
  const [box, setBox] = useState<DOMRect | null>(null);

  // The stops whose part is on the screen now.
  const target = () => {
    const stop = STOPS[step];
    for (const name of stop?.at ?? []) {
      const el = document.querySelector<HTMLElement>(`[data-tour="${name}"]`);
      if (el && el.offsetParent) return el;
    }
    return null;
  };

  useLayoutEffect(() => {
    if (toured) return;
    const measure = () => setBox(target()?.getBoundingClientRect() ?? null);
    measure();
    // The screen settles, and the window may be resized.
    const again = setInterval(measure, 300);
    window.addEventListener("resize", measure);
    return () => {
      clearInterval(again);
      window.removeEventListener("resize", measure);
    };
  }, [step, toured]); // eslint-disable-line react-hooks/exhaustive-deps

  // A stop whose part isn't there is passed.
  useEffect(() => {
    if (toured || step >= STOPS.length) return;
    const t = setTimeout(() => !target() && setStep((s) => s + 1), 600);
    return () => clearTimeout(t);
  }, [step, box, toured]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!toured && step >= STOPS.length) setSetting("toured", true);
  }, [step, toured, setSetting]);

  useEffect(() => {
    if (toured) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setSetting("toured", true);
      if (e.key === "ArrowRight" || e.key === "Enter") {
        e.preventDefault();
        e.stopPropagation();
        setStep((s) => s + 1);
      }
      if (e.key === "ArrowLeft") setStep((s) => Math.max(0, s - 1));
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [toured, setSetting]);

  if (toured || step >= STOPS.length || !box) return null;
  const stop = STOPS[step];
  const last = step === STOPS.length - 1;
  const hole = { left: box.left - PAD, top: box.top - PAD, width: box.width + PAD * 2, height: box.height + PAD * 2 };
  // The card goes where there's more room: above the part or below it.
  const below = box.top + box.height / 2 < window.innerHeight / 2;
  const cardWidth = 300;
  const left = Math.min(Math.max(12, box.left + box.width / 2 - cardWidth / 2), window.innerWidth - cardWidth - 12);
  const card = below ? { left, top: hole.top + hole.height + 14 } : { left, bottom: window.innerHeight - hole.top + 14 };

  return (
    <div className="tour" role="dialog" aria-label="A short tour">
      <div className="tour-hole" style={hole} />
      <div className={"tour-card" + (below ? " below" : " above")} style={{ ...card, width: cardWidth }} key={step}>
        <div className="tour-count">
          {step + 1} of {STOPS.length}
        </div>
        <div className="tour-title">{stop.title}</div>
        <p className="tour-text">{stop.text(keysOf(talkKey))}</p>
        <div className="tour-actions">
          <div className="tour-dots" aria-hidden>
            {STOPS.map((_, i) => (
              <i key={i} className={i === step ? "on" : ""} />
            ))}
          </div>
          {!last && (
            <button className="btn ghost small" onClick={() => setSetting("toured", true)}>
              Skip
            </button>
          )}
          <button className="btn primary small" onClick={() => setStep(step + 1)}>
            {last ? "Got it" : "Next"}
          </button>
        </div>
      </div>
    </div>
  );
}
