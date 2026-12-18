import { useEffect, useRef, useState } from "react";
import { George } from "../components/George";
import { setLanguage, t, useLanguage } from "../i18n";
import { cleanCode, forget, isPaired, Link, pair } from "./link";
import { openEar, wav, type Ear } from "./ear";

/* ── What the Mac tells of the chats (PHONE.md) ── */

interface ChatItem {
  id: string;
  title: string;
  at: number;
  busy: boolean;
  last: string;
}
interface Said {
  id: string;
  who: "user" | "george";
  text: string;
  steps: number;
  doing?: string;
  error?: string;
}
interface Chat {
  id: string;
  title: string;
  busy: boolean;
  messages: Said[];
}
interface Question {
  id: string;
  what: string;
  strict: boolean;
  until: number;
}

const id = () => Math.random().toString(36).slice(2, 10);

/** A short rising chime: he heard his name. Made on the spot, so there's no file to load.
 *  Browsers let sound play only after a touch: `unlockChime` is called from one. */
let chimeCtx: AudioContext | null = null;
function unlockChime() {
  const Ctx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
  chimeCtx ??= new Ctx();
  void chimeCtx.resume();
}
function chime() {
  const ctx = chimeCtx;
  if (!ctx) return;
  void ctx.resume();
  const now = ctx.currentTime;
  [
    [880, 0],
    [1318.5, 0.09],
  ].forEach(([freq, at]) => {
    const tone = ctx.createOscillator();
    const gain = ctx.createGain();
    tone.type = "sine";
    tone.frequency.value = freq;
    gain.gain.setValueAtTime(0.0001, now + at);
    gain.gain.exponentialRampToValueAtTime(0.18, now + at + 0.015);
    gain.gain.exponentialRampToValueAtTime(0.0001, now + at + 0.32);
    tone.connect(gain).connect(ctx.destination);
    tone.start(now + at);
    tone.stop(now + at + 0.35);
  });
}
const phoneName = () => {
  const ua = navigator.userAgent;
  const kind = /iPhone/.test(ua) ? "iPhone" : /iPad/.test(ua) ? "iPad" : /Android/.test(ua) ? "Android phone" : "Browser";
  return `${kind} (web)`;
};

/* ── Pairing ── */

function Pairing({ done }: { done: () => void }) {
  const fromLink = new URLSearchParams(location.hash.slice(1)).get("pair") ?? "";
  const [code, setCode] = useState(fromLink);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState("");
  const go = async () => {
    setBusy(true);
    setProblem("");
    try {
      await pair(code, phoneName());
      history.replaceState(null, "", "/");
      done();
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  // Opened from the Mac's code: pair at once, the code is right there.
  useEffect(() => {
    if (fromLink) void go();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="pair">
      <George size={96} alive />
      <h1>{t("Hi, I'm George.")}</h1>
      <p>
        {t("Pair this phone with George on your computer. There, open Settings, Phone, and under From a browser press Pair a browser. Scan the code with this phone, or type it here.")}
      </p>
      <input
        className="code"
        inputMode="text"
        autoCapitalize="characters"
        autoComplete="off"
        spellCheck={false}
        placeholder="XXXX-XXXX-XXXX-XXXX"
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />
      <button className="primary" disabled={busy || cleanCode(code).length !== 16} onClick={() => void go()}>
        {busy ? t("Pairing…") : t("Pair")}
      </button>
      {problem && <p className="problem">{t(problem)}</p>}
      {/* An iPhone keeps a home-screen app's storage apart from Safari's: paired in
          Safari, the app on the home screen wouldn't know the key. */}
      {iPhoneInSafari && (
        <p className="hint">
          {t("To keep George on your home screen: tap Share, then Add to Home Screen, and pair in the app it adds.")}
        </p>
      )}
    </div>
  );
}

const iPhoneInSafari =
  /iPhone|iPad/.test(navigator.userAgent) && !(navigator as unknown as { standalone?: boolean }).standalone && !matchMedia("(display-mode: standalone)").matches;

/* ── The screen of the computer, small and then large ── */

function Mirror({ frame, problem, onClose }: { frame: string; problem: string; onClose: () => void }) {
  const [zoom, setZoom] = useState(1);
  return (
    <div className="mirror-full" role="dialog" aria-label={t("The computer's screen")}>
      <header>
        <span>{t("Your computer's screen")}</span>
        <button onClick={() => setZoom(zoom === 1 ? 2.5 : 1)}>{zoom === 1 ? t("Zoom in") : t("Fit")}</button>
        <button onClick={onClose} aria-label={t("Close")}>
          ✕
        </button>
      </header>
      <div className="mirror-scroll">{frame ? <img src={frame} alt="" style={{ width: `${zoom * 100}%` }} onDoubleClick={() => setZoom(zoom === 1 ? 2.5 : 1)} /> : <p className="hint">{problem ? t(problem) : t("Waiting for a picture…")}</p>}</div>
    </div>
  );
}

/* ── The app ── */

/** `?demo` while developing: the app with made-up chats and screen, and no Mac at all,
 *  to see its design from a phone (see vite.config.ts, GEORGE_TUNNEL). */
const DEMO = import.meta.env.DEV && new URLSearchParams(location.search).has("demo");

const DEMO_SCREEN =
  "data:image/svg+xml;utf8," +
  encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1440 900"><rect width="1440" height="900" fill="#3a6ea5"/><rect width="1440" height="28" fill="#e9e9ea"/><rect x="180" y="110" width="1080" height="660" rx="14" fill="#fff"/><rect x="180" y="110" width="1080" height="44" rx="14" fill="#f2f2f3"/><circle cx="210" cy="132" r="7" fill="#ff5f57"/><circle cx="234" cy="132" r="7" fill="#febc2e"/><circle cx="258" cy="132" r="7" fill="#28c840"/><rect x="240" y="200" width="420" height="34" rx="6" fill="#1d1d1f"/><rect x="240" y="260" width="940" height="16" rx="8" fill="#d9d9dc"/><rect x="240" y="292" width="860" height="16" rx="8" fill="#d9d9dc"/><rect x="240" y="324" width="900" height="16" rx="8" fill="#d9d9dc"/><rect x="240" y="390" width="440" height="300" rx="10" fill="#eef3fa"/><rect x="720" y="390" width="460" height="300" rx="10" fill="#f4f0fa"/><rect x="1180" y="840" width="40" height="40" rx="10" fill="#fff"/></svg>`);

const DEMO_CHAT: Chat = {
  id: "demo",
  title: "Weather in Haifa",
  busy: true,
  messages: [
    { id: "1", who: "user", text: "What's the weather in Haifa tomorrow?", steps: 0 },
    { id: "2", who: "george", text: "Tomorrow in Haifa: partly cloudy, 11° to 15°, with a 10% chance of rain.", steps: 3 },
    { id: "3", who: "user", text: "And open my calendar for Friday", steps: 0 },
    { id: "4", who: "george", text: "", steps: 2, doing: "Click Friday" },
  ],
};
const DEMO_CHATS: ChatItem[] = [
  { id: "demo", title: "Weather in Haifa", at: Date.now(), busy: true, last: "Tomorrow in Haifa: partly cloudy…" },
  { id: "b", title: "Shopping list", at: Date.now() - 3600_000, busy: false, last: "Saved on the Desktop as george-test." },
  { id: "c", title: "Calculator", at: Date.now() - 7200_000, busy: false, last: "1248 times 37 is 46,176." },
];

export function App() {
  useLanguage();
  const [paired, setPaired] = useState<boolean | null>(DEMO ? true : null);
  useEffect(() => void (DEMO || isPaired().then(setPaired)), []);
  if (paired === null) return null;
  if (!DEMO && (!paired || location.hash.includes("pair="))) return <Pairing done={() => setPaired(true)} />;
  return <Talk unpaired={() => setPaired(false)} />;
}

function Talk({ unpaired }: { unpaired: () => void }) {
  const link = useRef<Link | null>(null);
  const ear = useRef<Ear | null>(null);
  const [state, setState] = useState<"connecting" | "connected" | "away">("connecting");
  const [why, setWhy] = useState("");
  const [mac, setMac] = useState("");
  const [chats, setChats] = useState<ChatItem[]>([]);
  const [chat, setChat] = useState<Chat | null>(null);
  const chatId = useRef<string | null>(null);
  const [drawer, setDrawer] = useState(false);
  const [typing, setTyping] = useState(false);
  const [text, setText] = useState("");
  const [status, setStatus] = useState<{ phase: string; text: string }>({ phase: "idle", text: "" });
  const [question, setQuestion] = useState<Question | null>(null);
  const [frame, setFrame] = useState("");
  const [frameProblem, setFrameProblem] = useState("");
  const [watching, setWatching] = useState(localStorage.getItem("george.mirror") !== "off");
  const [bigMirror, setBigMirror] = useState(false);
  const [holding, setHolding] = useState(false);
  const holdingRef = useRef(false);
  holdingRef.current = holding;
  const [handsFree, setHandsFree] = useState(localStorage.getItem("george.handsFree") === "on");
  const handsFreeRef = useRef(handsFree);
  handsFreeRef.current = handsFree;
  const [awake, setAwake] = useState(false);
  const [aloud, setAloud] = useState(localStorage.getItem("george.aloud") !== "off");
  const [micProblem, setMicProblem] = useState("");
  const [level, setLevel] = useState(0);
  /** What he heard last, and his answer, shown for a moment in the floating George. */
  const [heardWords, setHeardWords] = useState("");
  const [answerWords, setAnswerWords] = useState("");
  const answerTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const speaking = useRef(false);
  const aloudRef = useRef(aloud);
  aloudRef.current = aloud;
  const player = useRef<HTMLAudioElement | null>(null);
  const asleepAt = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const awaitingMade = useRef(new Set<string>());
  const list = useRef<HTMLDivElement>(null);
  const questionRef = useRef<Question | null>(null);
  questionRef.current = question;
  const awakeRef = useRef(awake);
  awakeRef.current = awake;

  const send = (message: object) => link.current?.send(message) ?? false;

  /* Talking back */
  const say = (text: string, sound?: string) => {
    if (!aloudRef.current || !text) return;
    // Not a word while the user is talking to him: the answer stays written in the chat.
    if (holdingRef.current || ear.current?.recording()) return;
    stopSaying();
    speaking.current = true;
    const done = () => {
      speaking.current = false;
      if (awakeRef.current) keepAwake();
    };
    // Through the microphone's own sound when it's open: any other way, an iPhone turns
    // the microphone off for good, and he stops hearing.
    if (sound && ear.current?.alive()) {
      void ear.current.play(sound).then(done, done);
    } else if (sound) {
      const audio = new Audio(`data:audio/wav;base64,${sound}`);
      player.current = audio;
      audio.onended = done;
      audio.onerror = done;
      void audio.play().catch(done);
    } else if ("speechSynthesis" in window) {
      const words = new SpeechSynthesisUtterance(text.slice(0, 600));
      words.onend = done;
      words.onerror = done;
      speechSynthesis.speak(words);
    } else done();
  };
  const stopSaying = () => {
    ear.current?.stopPlaying();
    player.current?.pause();
    player.current = null;
    if ("speechSynthesis" in window) speechSynthesis.cancel();
    speaking.current = false;
  };

  /* Awake: after "Hey George", for twenty quiet seconds. */
  const ringChime = () => (ear.current?.alive() ? ear.current.chime() : chime());
  const keepAwake = () => {
    clearTimeout(asleepAt.current);
    setAwake(true);
    asleepAt.current = setTimeout(() => setAwake(false), 20_000);
  };

  const ask = (words: string) => {
    const request = id();
    send({ t: "say", id: request, text: words, target: "mac", chat: chatId.current ?? "new" });
    setStatus({ phase: "thinking", text: "" });
  };

  /* What the Mac says */
  const heard = (m: Record<string, unknown>) => {
    switch (m.t) {
      case "ready":
        setMac(String(m.mac ?? ""));
        send({ t: "follow", on: true });
        send({ t: "chats" });
        if (chatId.current) send({ t: "chat", id: chatId.current });
        break;
      // The computer's interface language: this app follows it, and keeps it for next time.
      case "language":
        if (m.ui === "en" || m.ui === "he") {
          localStorage.setItem("george.settings", JSON.stringify({ uiLanguage: m.ui }));
          setLanguage(String(m.ui));
        }
        break;
      case "chats":
        setChats((m.list as ChatItem[]) ?? []);
        break;
      case "chat":
        if (m.id !== chatId.current) break;
        if (m.gone) {
          chatId.current = null;
          setChat(null);
        } else setChat(m as unknown as Chat);
        break;
      case "in":
        chatId.current = String(m.chat);
        send({ t: "chat", id: m.chat });
        break;
      case "status":
        setStatus({ phase: String(m.phase), text: String(m.text ?? "") });
        break;
      case "answer":
        setStatus({ phase: "idle", text: "" });
        setHeardWords("");
        setAnswerWords(String(m.text ?? ""));
        clearTimeout(answerTimer.current);
        answerTimer.current = setTimeout(() => setAnswerWords(""), 8000);
        say(String(m.text ?? ""), m.wav ? String(m.wav) : undefined);
        break;
      case "confirm":
        setQuestion({ id: String(m.id), what: String(m.what), strict: !!m.strict, until: Date.now() + Number(m.ms ?? 6000) });
        if (navigator.vibrate) navigator.vibrate(60);
        break;
      case "frame":
        if (m.error) setFrameProblem(String(m.error));
        else {
          setFrameProblem("");
          setFrame(`data:image/jpeg;base64,${m.jpeg}`);
        }
        break;
      case "made": {
        const was = String(m.id);
        if (!awaitingMade.current.delete(was)) break;
        const as = String(m.as);
        if (as === "wake") {
          if (!awakeRef.current) ringChime();
          keepAwake();
          setAnswerWords("");
          if (navigator.vibrate) navigator.vibrate(30);
        } else if (as === "request") {
          if (!awakeRef.current) ringChime();
          keepAwake();
          setAnswerWords("");
          setHeardWords(String(m.text ?? ""));
          ask(String(m.text ?? ""));
        } else if (as === "stop") {
          send({ t: "stop" });
          stopSaying();
        } else if (as === "bye") {
          clearTimeout(asleepAt.current);
          setAwake(false);
        } else if (as === "yes" || as === "no") {
          const q = questionRef.current;
          if (q) answerQuestion(as === "yes");
        } else if (as === "cannot") {
          setMicProblem("George on the computer has no model of its own to listen with. Turn on listening on the computer, in Settings, Listening.");
        }
        break;
      }
      // It has no hands on the phone: everything asked of the phone itself is refused.
      case "do":
        send({ t: "result", id: m.id, ok: false, error: "no_access", say: "George's web app can't use the phone." });
        break;
      case "begin":
        send({ t: "begun", id: m.id, ok: false, why: "no_access", say: "George's web app can't use the phone." });
        break;
      case "unpaired":
        void forget().then(unpaired);
        break;
    }
  };

  useEffect(() => {
    if (DEMO) {
      // ?demo&lang=he: as the computer would tell it.
      const lang = new URLSearchParams(location.search).get("lang");
      if (lang) setLanguage(lang);
      setState("connected");
      setMac("Demo Mac");
      setChats(DEMO_CHATS);
      chatId.current = "demo";
      setChat(DEMO_CHAT);
      setFrame(DEMO_SCREEN);
      return;
    }
    link.current = new Link(
      (m) => heard(m),
      (s, reason) => {
        setState(s);
        setWhy(reason ?? "");
      },
      unpaired,
    );
    return () => link.current?.end();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  /* Pictures of the computer's screen, while wanted and the app is in front. */
  useEffect(() => {
    const want = () => watching && state === "connected" && document.visibilityState === "visible";
    const tell = () => send({ t: "watch", on: want(), width: bigMirror ? 1400 : 720 });
    tell();
    // The Mac stops by itself after ten minutes: asked again well before.
    const again = setInterval(() => want() && tell(), 5 * 60_000);
    document.addEventListener("visibilitychange", tell);
    return () => {
      clearInterval(again);
      document.removeEventListener("visibilitychange", tell);
    };
  }, [watching, state, bigMirror]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => localStorage.setItem("george.mirror", watching ? "on" : "off"), [watching]);
  useEffect(() => localStorage.setItem("george.aloud", aloud ? "on" : "off"), [aloud]);

  /* The microphone, opened on first use (browsers want a touch first). */
  const opening = useRef<Promise<Ear | null> | null>(null);
  const openMic = async (): Promise<Ear | null> => {
    if (ear.current?.alive()) return ear.current;
    if (opening.current) return opening.current;
    // The phone took it (a call, another app's sound, its own playback): a new one.
    ear.current?.close();
    ear.current = null;
    opening.current = openEarNow().finally(() => (opening.current = null));
    return opening.current;
  };
  const openEarNow = async (): Promise<Ear | null> => {
    try {
      ear.current = await openEar(
        (samples) => {
          // Hands free: each utterance goes to the Mac to be written down and judged.
          const h = id();
          awaitingMade.current.add(h);
          send({ t: "hear", id: h, wav: wav(samples), awake: awakeRef.current, speaking: speaking.current, asking: !!questionRef.current });
        },
        // Someone talks while he speaks: he stops at once, and says nothing until they're done.
        () => speaking.current && stopSaying(),
      );
      if (handsFreeRef.current) ear.current.handsFree(true);
      setMicProblem("");
      return ear.current;
    } catch {
      setMicProblem("The microphone isn't allowed. Allow it for this page in the browser's settings.");
      return null;
    }
  };
  useEffect(() => {
    localStorage.setItem("george.handsFree", handsFree ? "on" : "off");
    if (!handsFree) {
      ear.current?.handsFree(false);
      setAwake(false);
      return;
    }
    void openMic().then((e) => e?.handsFree(true));
  }, [handsFree]); // eslint-disable-line react-hooks/exhaustive-deps
  // Sound is allowed after the first touch, wherever it is: the chime is ready from then.
  useEffect(() => {
    const first = () => unlockChime();
    document.addEventListener("pointerdown", first, { once: true });
    return () => document.removeEventListener("pointerdown", first);
  }, []);
  useEffect(() => {
    const t = setInterval(() => setLevel(ear.current?.level() ?? 0), 120);
    return () => clearInterval(t);
  }, []);
  // Listening for his name: a microphone the phone took away is opened again.
  useEffect(() => {
    if (!handsFree) return;
    const check = () => {
      if (document.visibilityState !== "visible" || opening.current) return;
      if (!ear.current?.alive()) void openMic();
    };
    const t = setInterval(check, 1500);
    document.addEventListener("visibilitychange", check);
    return () => {
      clearInterval(t);
      document.removeEventListener("visibilitychange", check);
    };
  }, [handsFree]); // eslint-disable-line react-hooks/exhaustive-deps

  const startHold = async () => {
    stopSaying();
    const e = await openMic();
    if (!e) return;
    e.hold();
    holdingRef.current = true;
    stopSaying();
    setHolding(true);
    if (navigator.vibrate) navigator.vibrate(15);
  };
  const endHold = () => {
    if (!holding) return;
    setHolding(false);
    const samples = ear.current?.finish();
    if (!samples || samples.length < 16_000 * 0.4) return;
    send({ t: "audio", id: id(), wav: wav(samples), target: "mac", chat: chatId.current ?? "new" });
    setStatus({ phase: "thinking", text: "" });
  };

  const answerQuestion = (yes: boolean) => {
    const q = questionRef.current;
    if (!q) return;
    send({ t: "confirm_answer", id: q.id, yes });
    setQuestion(null);
  };
  // Not strict: running out means yes. Strict: no.
  useEffect(() => {
    if (!question) return;
    const t = setTimeout(() => answerQuestion(!question.strict), Math.max(0, question.until - Date.now()));
    return () => clearTimeout(t);
  }, [question]); // eslint-disable-line react-hooks/exhaustive-deps

  const submit = () => {
    const words = text.trim();
    if (!words) return;
    setText("");
    ask(words);
  };

  const openChat = (which: string | null) => {
    chatId.current = which;
    setChat(null);
    setDrawer(false);
    if (which) send({ t: "chat", id: which });
  };

  // New words in view as they come.
  useEffect(() => {
    list.current?.scrollTo({ top: list.current.scrollHeight, behavior: "smooth" });
  }, [chat]);

  const busy = !!chat?.busy || status.phase !== "idle";
  const doing = chat?.messages.slice(-1)[0]?.doing || status.text;

  return (
    <div className="app">
      <header className="top">
        <button className="icon" aria-label={t("Chats")} onClick={() => setDrawer(true)}>
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
            <path d="M4 7h16M4 12h16M4 17h10" />
          </svg>
        </button>
        <div className="title">
          <span dir="auto">{chat?.title || t("New chat")}</span>
          <small className={state}>{state === "connected" ? mac || t("Connected") : state === "connecting" ? t("Connecting…") : why ? t(why) : t("Not connected")}</small>
        </div>
        <button className="icon" aria-label={t("New chat")} onClick={() => openChat(null)}>
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
            <path d="M12 5v14M5 12h14" />
          </svg>
        </button>
      </header>

      {watching && (
        <div className="mirror-row">
          <button className="mirror-small" onClick={() => setBigMirror(true)} aria-label={t("Show the computer's screen")}>
            {frame ? <img src={frame} alt="" /> : <span>{frameProblem ? t(frameProblem) : t("Screen…")}</span>}
          </button>
        </div>
      )}

      <main className="messages" ref={list}>
        {!chat?.messages.length && (
          <div className="empty">
            <George size={72} alive />
            <p>{handsFree ? t("Say “Hey George”, then what you want done on your computer.") : t("Hold the button and say what you want done on your computer.")}</p>
          </div>
        )}
        {chat?.messages.map((m) => (
          <div key={m.id} className={"bubble " + m.who}>
            {m.text && <div className="text" dir="auto">{m.text}</div>}
            {m.who === "george" && m.steps > 0 && <div className="steps">{m.steps === 1 ? t("1 step") : t("{n} steps", { n: m.steps })}</div>}
            {m.error && <div className="error" dir="auto">{m.error}</div>}
          </div>
        ))}
        {busy && (
          <div className="working">
            <span className="dots" />
            <span dir="auto">{doing ? t(doing) : status.phase === "working" ? t("Working…") : t("Thinking…")}</span>
          </div>
        )}
      </main>

      <footer className="bottom">
        {typing ? (
          <form
            className="typing"
            onSubmit={(e) => {
              e.preventDefault();
              submit();
            }}
          >
            <button type="button" className="icon" onClick={() => setTyping(false)} aria-label={t("Back")}>
              <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M15 5l-7 7 7 7" />
              </svg>
            </button>
            <input autoFocus dir="auto" placeholder={t("Ask George…")} value={text} onChange={(e) => setText(e.target.value)} enterKeyHint="send" />
            <button type="submit" className="send" disabled={!text.trim()} aria-label={t("Send")}>
              ↑
            </button>

          </form>
        ) : (
          <>
            {!handsFree && (
              <>
                <div className="controls">
                  {busy && (
                    <button className="stop-float" onClick={() => send({ t: "stop" })}>
                      <span className="square" /> {t("Stop")}
                    </button>
                  )}
                  <button
                    className={"talk" + (holding ? " holding" : "") + (awake ? " awake" : "")}
                    aria-label={t("Hold to talk")}
                    style={{ ["--level" as string]: String(holding || awake ? level : 0) }}
                    onPointerDown={(e) => {
                      e.currentTarget.setPointerCapture(e.pointerId);
                      void startHold();
                    }}
                    onPointerUp={endHold}
                    onPointerCancel={() => {
                      ear.current?.cancel();
                      setHolding(false);
                    }}
                    onContextMenu={(e) => e.preventDefault()}
                  >
                    <George size={46} alive />
                  </button>
                </div>
                <p className="hint small">{holding ? t("Let go to send") : t("Hold to talk")}</p>
              </>
            )}
            <div className="above">
              {busy && handsFree && (
                <button className="stop-float" onClick={() => send({ t: "stop" })}>
                  <span className="square" /> {t("Stop")}
                </button>
              )}

              <button className="round-btn type-btn" onClick={() => setTyping(true)} aria-label={t("Type")}>
                <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <rect x="2.5" y="6" width="19" height="12" rx="2.5" />
                  <path d="M6.5 10h.01M10 10h.01M13.5 10h.01M17 10h.01M6.5 13.5h.01M17 13.5h.01M9.5 14h5" />
                </svg>
              </button>
              <button
                className={"chip" + (handsFree ? " on" : "")}
                onClick={() => {
                  unlockChime();
                  // While he talks, a tap only stops him.
                  if (speaking.current) return stopSaying();
                  setHandsFree(!handsFree);
                }}
              >
                <span className="dot" /> {handsFree && awake ? t("Listening…") : "Hey George"}
              </button>
              <button
                className={"round-btn speaker" + (aloud ? "" : " off")}
                role="switch"
                aria-checked={aloud}
                aria-label={t("Answer aloud")}
                onClick={() => {
                  if (aloud) stopSaying();
                  setAloud(!aloud);
                }}
              >
                <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                  <path d="M4 9.5h3.5L12 5.5v13l-4.5-4H4z" />
                  {aloud ? <path d="M15.5 9a4.5 4.5 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11" /> : <path d="M16 9.5l5 5M21 9.5l-5 5" />}
                </svg>
              </button>
            </div>
          </>
        )}
        {micProblem && <p className="problem">{t(micProblem)}</p>}
      </footer>

      {question && (
        <div className="sheet" role="alertdialog" aria-label={t("George asks")}>
          <p className="ask">{t("Go ahead?")}</p>
          <p className="what" dir="auto">{question.what}</p>
          <div className="row">
            <button onClick={() => answerQuestion(false)}>{t("No")}</button>
            <button className="primary" onClick={() => answerQuestion(true)}>
              {t("Yes")}
            </button>
          </div>
        </div>
      )}

      {drawer && (
        <div className="drawer-wrap" onClick={() => setDrawer(false)}>
          <aside className="drawer" onClick={(e) => e.stopPropagation()}>
            <button className="new" onClick={() => openChat(null)}>
              + {t("New chat")}
            </button>
            <div className="chat-list">
              {chats.map((c) => (
                <button key={c.id} className={"chat-item" + (c.id === chatId.current ? " on" : "")} onClick={() => openChat(c.id)}>
                  <span className="name" dir="auto">
                    {c.busy && <span className="busy" />}
                    {c.title || t("Chat")}
                  </span>
                  <span className="last" dir="auto">{c.last}</span>
                </button>
              ))}
            </div>
            <div className="settings">
              <button className="setting" role="switch" aria-checked={watching} onClick={() => setWatching(!watching)}>
                <span className="setting-icon" aria-hidden>
                  <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                    <rect x="3" y="4.5" width="18" height="12" rx="2" />
                    <path d="M8.5 20h7M12 16.5V20" />
                  </svg>
                </span>
                <span className="setting-text">
                  <span className="setting-name">{t("Computer's screen")}</span>
                  <span className="setting-note">{watching ? t("Shown above the chat") : t("Hidden")}</span>
                </span>
                <span className={"switch" + (watching ? " on" : "")} aria-hidden>
                  <span />
                </span>
              </button>
              <button
                className="link"
                onClick={() => {
                  if (confirm(t("Unpair this phone? You'll need a new code from the computer to pair again."))) void forget().then(unpaired);
                }}
              >
                {t("Unpair this phone")}
              </button>
            </div>
          </aside>
        </div>
      )}

      {handsFree && (awake || busy || !!answerWords) && !question && (
        <div className={"floating" + (awake && !busy && !answerWords ? " listening" : "")} role="status" style={{ ["--level" as string]: String(awake ? level : 0) }}>
          <span className="floating-george">
            <George size={30} alive />
          </span>
          <span className="floating-text" dir="auto">
            {busy ? doing || (heardWords ? `“${heardWords}”` : t("Thinking…")) : answerWords || (heardWords ? `“${heardWords}”` : t("Listening…"))}
          </span>
        </div>
      )}

      {bigMirror && <Mirror frame={frame} problem={frameProblem} onClose={() => setBigMirror(false)} />}
    </div>
  );
}
