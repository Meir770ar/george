import { create } from "zustand";
import { t } from "../i18n";

/** Something being fetched or installed. It's kept here rather than on the page that began
 *  it: that goes when Settings is closed, and the download doesn't. */
export interface Job {
  running: boolean;
  done: number;
  total: number;
  /** What it's at now, when there's more to it than downloading. */
  what: string;
  /** What an installer printed. */
  lines: string[];
  error: string;
}
const IDLE: Job = { running: false, done: 0, total: 0, what: "", lines: [], error: "" };
const useJobs = create<Record<string, Job>>(() => ({}));

export const useJob = (name: string): Job => useJobs((s) => s[name]) ?? IDLE;
/** Whether one of these is under way: some can't be done two at a time. */
export const useAnyRunning = (prefix: string): boolean => useJobs((s) => Object.entries(s).some(([name, job]) => name.startsWith(prefix) && job.running));

export function tellJob(name: string, more: Partial<Job>): void {
  useJobs.setState((s) => ({ [name]: { ...(s[name] ?? IDLE), ...more } }));
}

/** Run a job by its name, once at a time. */
export async function runJob(name: string, work: () => Promise<void>, total = 0): Promise<void> {
  if (useJobs.getState()[name]?.running) return;
  tellJob(name, { ...IDLE, running: true, total });
  try {
    await work();
    tellJob(name, IDLE);
  } catch (e) {
    const why = e instanceof Error ? e.message : String(e);
    tellJob(name, { running: false, error: why === "cancelled" ? "" : t(why) });
  }
}
