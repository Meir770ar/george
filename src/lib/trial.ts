import { create } from "zustand";

/** The first try, at the end of setting up: talking works before George is fully set up,
 *  and what was heard is shown there as it happens. */
export const useTrial = create<{ on: boolean; heard: string; at: number }>(() => ({ on: false, heard: "", at: 0 }));


export function heardInTrial(text: string): void {
  if (useTrial.getState().on) useTrial.setState({ heard: text, at: Date.now() });
}
