import { invoke } from "@tauri-apps/api/core";
import { t } from "../i18n";
import { COMPUTER } from "./system";
import { listen } from "@tauri-apps/api/event";
import { create } from "zustand";
import { installedHarnesses, makeId, useStore } from "../store";
import { messageText, onPhone, sendMessage, stopTurn, titleFrom } from "./chat";
import { saysNo, saysYes } from "./confirm";
import { cannotListen, judge } from "./hands";
import { besides, isEchoOf, speakable, transcribeNow } from "./voice";
import { language } from "../i18n";

/** A phone paired with this Mac: see `phone.rs` and PHONE.md. */
export interface Phone {
  device: string;
  name: string;
  connected: boolean;
  /** Connected through George's web app, which has no hands on the phone. */
  web?: boolean;
}
/** `target`: the phone that what's asked here is for, or null for this computer. It isn't
 *  kept for next time: finding it still on days later would be a surprise. */
export const usePhones = create<{ phones: Phone[]; target: string | null }>(() => ({ phones: [], target: null }));

/** The phone requests go to now, if that's where they go. */
export const phoneTarget = () => usePhones.getState().target ?? undefined;

/** This computer, then each connected phone in turn, then this computer again. */
export function nextTarget(): void {
  const { phones, target } = usePhones.getState();
  const ways = [null, ...phones.filter((p) => p.connected).map((p) => p.device)];
  usePhones.setState({ target: ways[(ways.indexOf(target) + 1) % ways.length] });
}

export async function refreshPhones(): Promise<void> {
  const phones = await invoke<Phone[]>("phones").catch(() => null);
  // One that only lost its connection stays the target: what's asked then says so, rather
  // than being done here.
  if (phones) usePhones.setState((s) => ({ phones, target: phones.some((p) => p.device === s.target) ? s.target : null }));
}

interface PhoneRequest {
  device: string;
  name: string;
  id: string | null;
  wav: string | null;
  text: string | null;
  target: "phone" | "mac";
  /** The chat it belongs to, "new" for a fresh one, or null for the last one used. */
  chat: string | null;
}

/** Something a phone overheard with no button held: see PHONE.md. */
interface Overheard {
  device: string;
  id: string;
  wav: string;
  awake: boolean;
  /** It was talking itself meanwhile. */
  speaking: boolean;
  /** A question is on its screen. */
  asking: boolean;
}

/** What each phone was last given to say. */
const givenToSay = new Map<string, string>();

/** Write down what a phone overheard, on this computer only, and tell it what that comes
 *  to. Unless it was for George, neither the sound nor the words are kept. */
async function overheard({ device, id, wav, awake, speaking, asking }: Overheard): Promise<void> {
  const tell = (made: object) => invoke("phone_tell", { device, message: { t: "made", id, ...made } }).catch(() => {});
  if (cannotListen()) return void tell({ as: "cannot" });
  const heard = await transcribeNow(wav).then((s) => s.trim(), () => "");
  // Talked over: what George himself was saying comes in too, and is left out.
  const his = speaking ? (givenToSay.get(device) ?? "") : "";
  const said = his && isEchoOf(heard, his) ? besides(heard, his) : heard;
  if (said.split(/\s+/).filter(Boolean).length < (his ? 2 : 1)) return void tell({ as: "nothing" });
  if (asking && awake) return void tell({ as: saysNo(said) ? "no" : saysYes(said) ? "yes" : "nothing" });
  void tell(judge(said, awake));
}

/** The chat a phone used last. Before it chose one: a chat of its own, not the one open here. */
const usedLast = new Map<string, string>();
const chatOf = (device: string) => usedLast.get(device) ?? `phone-${device}`;
/** Chats whose turn in progress a phone began, and which phone: it gets the answer. */
const begunThere = new Map<string, string>();

/** Once nothing is running or waiting in a chat. */
function atRest(chat: string): Promise<void> {
  return new Promise((done) => {
    let calm = 0;
    const timer = setInterval(() => {
      const { running, waiting } = useStore.getState();
      // A message that waited starts a moment after the turn before it ends.
      calm = running[chat] || waiting[chat]?.length ? 0 : calm + 1;
      if (calm < 3) return;
      clearInterval(timer);
      done();
    }, 200);
  });
}

/** Phones that asked to be told of changes as they happen, and the chat each has open. */
const following = new Map<string, string | null>();
/** What each was told last, so the same isn't sent twice. */
const toldList = new Map<string, string>();
const toldChat = new Map<string, string>();

/** The chats, or (with an id) what was said in one, as a phone is told them. */
function chatsMessage(id: string | null): object {
  const { conversations, running } = useStore.getState();
  if (!id) {
    const list = [...conversations]
      .sort((a, b) => b.updatedAt - a.updatedAt)
      .slice(0, 100)
      .map((c) => {
        const last = [...c.messages].reverse().find((m) => messageText(m).trim());
        return { id: c.id, title: c.title, at: c.updatedAt, busy: !!running[c.id], last: last ? messageText(last).trim().slice(0, 140) : "" };
      });
    return { t: "chats", list };
  }
  const chat = conversations.find((c) => c.id === id);
  if (!chat) return { t: "chat", id, gone: true };
  const busy = !!running[id];
  const messages = chat.messages.slice(-80).map((m, i, all) => {
    // What it's doing this moment, for the last message while it works.
    const step = busy && i === all.length - 1 ? [...m.parts].reverse().find((p) => p.kind === "tool") : undefined;
    return {
      id: m.id,
      who: m.role === "user" ? "user" : "george",
      text: messageText(m).slice(0, 8000),
      steps: m.parts.filter((p) => p.kind === "tool").length,
      ...(step?.kind === "tool" && step.status === "running" ? { doing: `${step.name} ${step.detail}`.trim().slice(0, 100) } : {}),
      ...(m.error ? { error: m.error } : {}),
    };
  });
  return { t: "chat", id, title: chat.title, busy, messages };
}

/** Tell a phone about the chats, or (with an id) what was said in one. */
function tellChats(device: string, id: string | null): void {
  const tell = (message: object) => void invoke("phone_tell", { device, message }).catch(() => {});
  const message = chatsMessage(id);
  if (following.has(device)) {
    if (id) following.set(device, id);
    (id ? toldChat : toldList).set(device, JSON.stringify(message));
  }
  tell(message);
}

/** Tell the phones that follow along what changed, a few times a second at most. */
let pushing: ReturnType<typeof setTimeout> | undefined;
function pushChanges(): void {
  if (pushing || !following.size) return;
  pushing = setTimeout(() => {
    pushing = undefined;
    for (const [device, open] of following) {
      if (!usePhones.getState().phones.some((p) => p.device === device && p.connected)) continue;
      for (const [id, told] of [[null, toldList], [open, toldChat]] as const) {
        if (id === undefined || (id === null && told === toldChat)) continue;
        const text = JSON.stringify(chatsMessage(id));
        if (told.get(device) === text) continue;
        told.set(device, text);
        void invoke("phone_tell", { device, message: JSON.parse(text) }).catch(() => {});
      }
    }
  }, 300);
}

/** Stop what's being done on a phone, other than in one chat. */
function stopOn(device: string, but?: string): void {
  for (const [chat, on] of [...onPhone]) if (on.device === device && chat !== but) stopTurn(chat);
}

async function answer(request: PhoneRequest): Promise<void> {
  const { device, target } = request;
  const tell = (message: object) => invoke("phone_tell", { device, message }).catch(() => {});
  const reply = (text: string) => {
    givenToSay.set(device, text);
    return invoke("phone_answer", { device, id: request.id ?? "", text, speech: speakable(text), voice: useStore.getState().settings.voice }).catch(() => {});
  };
  let text = request.text?.trim() ?? "";
  if (request.wav) {
    void tell({ t: "status", phase: "thinking", text: "" });
    try {
      text = (await transcribeNow(request.wav)).trim();
    } catch (e) {
      return void reply(t(String(e)));
    }
    void tell({ t: "heard", id: request.id, text });
  }
  if (!text) return void tell({ t: "status", phase: "idle", text: "" });

  const st = useStore.getState();
  const known = request.chat && st.conversations.some((c) => c.id === request.chat);
  const chat = known ? request.chat! : request.chat === "new" ? makeId() : chatOf(device);
  usedLast.set(device, chat);
  if (target === "phone" && !installedHarnesses(st.machine).includes(st.settings.harness)) {
    return void reply(t("George on the {computer} has no agent to work with. Open its Settings, Assistant.", { computer: COMPUTER }));
  }
  if (!st.conversations.some((c) => c.id === chat)) {
    const open = st.activeId;
    st.addConversation({ id: chat, title: request.chat === "new" ? titleFrom(text) : request.name, updatedAt: Date.now(), messages: [], sessions: {}, seen: {} });
    // Made quietly: whatever is open on the Mac stays open.
    useStore.setState({ activeId: open });
  }
  void tell({ t: "in", id: request.id, chat, title: useStore.getState().conversations.find((c) => c.id === chat)?.title ?? "" });
  // Said while it's still at work: it joins that request, and its answer covers both.
  const joining = !!useStore.getState().running[chat];
  // Whoever holds the phone comes before whoever sits here.
  if (target === "phone") stopOn(device, chat);
  if (!joining) await invoke("phone_asking", { device: target === "mac" ? device : null }).catch(() => {});
  // Begun at this computer, it has no answer on its way to the phone yet.
  const covered = joining && begunThere.has(chat);
  begunThere.set(chat, device);
  await sendMessage(text, { chat, phone: target === "phone" ? device : undefined, elsewhere: true });
  if (covered) return;
  if (joining) await atRest(chat);
  begunThere.delete(chat);
  await invoke("phone_asking", { device: null }).catch(() => {});
  const last = useStore.getState().conversations.find((c) => c.id === chat)?.messages.slice(-1)[0];
  void reply((last && (messageText(last) || (last.error ? t(last.error) : ""))) || "");
  void tell({ t: "status", phase: "idle", text: "" });
}

/** Answer the phones, for as long as the window lives. */
export function followPhones(): () => void {
  void refreshPhones();
  const offs = [
    listen("phone:state", () => void refreshPhones()),
    listen<PhoneRequest>("phone:request", ({ payload }) => void answer({ ...payload, id: payload.id ?? makeId() })),
    listen<{ device: string; id: string | null }>("phone:chats", ({ payload }) => tellChats(payload.device, payload.id)),
    listen<{ device: string; on: boolean }>("phone:follow", ({ payload }) => {
      if (payload.on) following.set(payload.device, following.get(payload.device) ?? null);
      else following.delete(payload.device);
      // The web app shows itself in the language this window is shown in.
      if (payload.on) void invoke("phone_tell", { device: payload.device, message: { t: "language", ui: language() } }).catch(() => {});
    }),
    listen<Overheard>("phone:hear", ({ payload }) => void overheard(payload)),
    listen<{ device: string }>("phone:stop", ({ payload }) => {
      // What it began itself, in whichever chat, and what was begun here on its screen.
      for (const [chat, device] of [...begunThere]) if (device === payload.device) stopTurn(chat);
      stopOn(payload.device);
    }),
  ];
  // What it's doing, for the phone's floating button.
  let told = "";
  const offPush = useStore.subscribe((s, before) => {
    if (s.conversations !== before.conversations || s.running !== before.running) pushChanges();
    if (s.settings.uiLanguage !== before.settings.uiLanguage) {
      for (const device of following.keys()) void invoke("phone_tell", { device, message: { t: "language", ui: language() } }).catch(() => {});
    }
  });
  const off = useStore.subscribe((s) => {
    for (const { device, connected } of usePhones.getState().phones) {
      const chat = [...onPhone].find(([, on]) => on.device === device)?.[0] ?? [...begunThere].find(([chat, by]) => by === device && s.running[chat])?.[0] ?? chatOf(device);
      if (!connected || !s.running[chat]) continue;
      const parts = s.conversations.find((c) => c.id === chat)?.messages.slice(-1)[0]?.parts ?? [];
      const step = [...parts].reverse().find((p) => p.kind === "tool");
      const busy = step?.kind === "tool" && step.status === "running";
      const message = { t: "status", phase: busy ? "working" : "thinking", text: busy ? `${step.name} ${step.detail}`.trim().slice(0, 80) : "" };
      const packed = device + JSON.stringify(message);
      if (packed === told) continue;
      told = packed;
      void invoke("phone_tell", { device, message }).catch(() => {});
    }
  });
  return () => {
    off();
    offPush();
    offs.forEach((o) => void o.then((f) => f()));
  };
}
