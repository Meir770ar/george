import type { Conversation, TokenUse } from "../types";

/** What a chat has used, per model. Only what the models report: transcription and
 *  the voice run on this Mac and cost nothing. */
export const NO_TOKENS: TokenUse = { fresh: 0, reused: 0, written: 0 };

export const addUse = (a: TokenUse, b: TokenUse): TokenUse => ({ fresh: a.fresh + b.fresh, reused: a.reused + b.reused, written: a.written + b.written });
export const totalOf = (use: TokenUse): number => use.fresh + use.reused + use.written;

export function chatUse(conversation: Conversation | undefined): TokenUse {
  return Object.values(conversation?.tokens ?? {}).reduce(addUse, NO_TOKENS);
}

/** 950 · 12.4K · 1.2M */
export function short(tokens: number): string {
  if (tokens < 1000) return String(tokens);
  if (tokens < 999_500) return `${(tokens / 1000).toFixed(tokens < 99_950 ? 1 : 0)}K`;
  return `${(tokens / 1_000_000).toFixed(1)}M`;
}
