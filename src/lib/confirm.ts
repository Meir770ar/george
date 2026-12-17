import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { create } from "zustand";

/** A step that can't be taken back, waiting for the user in the bar: see `confirm.rs`. */
export interface Asking {
  id: number;
  what: string;
  /** Money or a deletion: only a press lets it through, never the clock. */
  strict: boolean;
  /** When the countdown ends, in epoch milliseconds. */
  until: number;
  /** Return says yes now. It doesn't while the user is typing something else. */
  enter?: boolean;
}
export const useConfirm = create<{ asking: Asking | null }>(() => ({ asking: null }));

export function followConfirm(): () => void {
  const offs = [
    listen<Asking>("confirm:ask", ({ payload }) => useConfirm.setState({ asking: payload })),
    listen<{ id: number; on: boolean }>("confirm:enter", ({ payload }) =>
      useConfirm.setState(({ asking }) => ({ asking: asking?.id === payload.id ? { ...asking, enter: payload.on } : asking })),
    ),
    listen<{ id: number }>("confirm:over", ({ payload }) => {
      if (useConfirm.getState().asking?.id === payload.id) useConfirm.setState({ asking: null });
    }),
  ];
  return () => offs.forEach((off) => void off.then((f) => f()));
}

/** `id` is the question the button belonged to: by now there may be another. */
export function answerConfirm(id: number, yes: boolean): void {
  const asking = useConfirm.getState().asking;
  if (asking?.id === id) void invoke("confirm_answer", { id: asking.id, yes }).catch(() => {});
}

const YES =
  /^(yes|yeah|yep|sure|ok|okay|go|go ahead|go for it|do it|send|send it|confirm|approved?|כן|תשלח|תשלחי|שלח|שלחי|אישור|מאשר|מאשרת|קדימה|יאללה|סבבה|בסדר|אוקיי|אוקי|תעשה את זה|oui|ja|s[ií]|да)( (yes|please|thanks|send|send it|do it|go ahead|כן|בבקשה|תודה|תשלח|שלח|את זה|אותו|אותה|מאשר|מאשרת))*$/;

/** "I approve", in so many words: nobody says that by the way, so it's enough for any step. */
const APPROVE =
  /^(אני |כן |אז |ג'?ורג )*(מאשר|מאשרת|מאושר|מאשרים)( (את|זה|לך|לשלוח|את השליחה|השליחה|תשלח|שלח|תמשיך|בבקשה|תודה|גורג|כן))*$|^(yes |ok |okay )?(i |we )?(approve|approved|confirm|confirmed)( (it|that|this|the|message|send|please|george|yes|go|ahead|payment))*$/;

const wordsOf = (said: string) =>
  said
    .toLowerCase()
    .replace(/['’׳]/g, "")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();

export function approves(said: string): boolean {
  return APPROVE.test(wordsOf(said));
}

/** Whether this is plainly a yes. Everything else is a no: "no, don't", "wait, not him",
 *  a half-heard word. A step that can't be taken back isn't taken on a guess. */
export function saysYes(said: string): boolean {
  const t = said.toLowerCase().replace(/[^\p{L}\p{N}']+/gu, " ").trim();
  return YES.test(t) || approves(said);
}

const NO = /^(no|nope|אני לא|i dont|i do not|not approved|dont|do not|cancel|stop|wait|never mind|not|לא|אל|בטל|תבטל|תבטלי|עצור|תעצור|רגע|חכה|תחכה|עזוב)( |$)/;

/** Plainly a no, where not being sure has to mean waiting rather than no. */
export function saysNo(said: string): boolean {
  return NO.test(wordsOf(said));
}

/** The user has begun to speak while a question waits: the clock stops, and what they
 *  say is the answer. Says which question, if there is one. */
export function beginAnswer(): number | null {
  const asking = useConfirm.getState().asking;
  if (!asking) return null;
  void invoke("confirm_hold").catch(() => {});
  return asking.id;
}

export function answerAloud(id: number, said: string): void {
  void invoke("confirm_answer", { id, yes: saysYes(said) }).catch(() => {});
}
