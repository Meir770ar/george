// Sums up George's timings: where the time goes, and what's slowest.
//   node scripts/timings.mjs [--days 7] [--build <text>] [--file <path>]
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

const arg = (name) => {
  const at = process.argv.indexOf(`--${name}`);
  return at < 0 ? undefined : process.argv[at + 1];
};
const folder = join(homedir(), "Library/Application Support/George");
const files = arg("file") ? [arg("file")] : [join(folder, "timings.old.jsonl"), join(folder, "timings.jsonl")];
const after = arg("days") ? Date.now() - Number(arg("days")) * 86_400_000 : 0;
const rows = files
  .filter(existsSync)
  .flatMap((f) => readFileSync(f, "utf8").split("\n"))
  .flatMap((line) => {
    try {
      return [JSON.parse(line)];
    } catch {
      return [];
    }
  })
  .filter((r) => Date.parse(r.time) >= after && (!arg("build") || r.build?.startsWith(arg("build"))));
if (!rows.length) {
  console.log("No timings yet.");
  process.exit();
}

const at = (sorted, q) => sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * q))];
const secs = (ms) => (ms / 1000).toFixed(2) + "s";
function stats(values) {
  const v = values.filter((x) => typeof x === "number").sort((a, b) => a - b);
  return v.length ? { n: v.length, mid: at(v, 0.5), slow: at(v, 0.9), sum: v.reduce((a, b) => a + b, 0) } : null;
}
const line = (label, s) => console.log(`  ${label.padEnd(34)} ${String(s.n).padStart(4)}  ${secs(s.mid).padStart(8)}  ${secs(s.slow).padStart(8)}`);
const head = (title) => console.log(`\n${title}\n  ${"".padEnd(34)}    n    typical  slow (90%)`);
const groups = (list, key) => Object.entries(Object.groupBy(list, key));

const STAGES = {
  transcribe: "let go → transcript ready",
  toAgent: "ready → handed to the agent",
  agentStart: "  of it, starting the agent",
  firstSign: "handed over → first sign of life",
  firstStep: "waiting → first step",
  firstWord: "waiting → first word",
  firstSound: "waiting → first sound",
  makeVoice: "  of it, making the voice",
  model: "model's time in all",
  tools: "steps' time in all",
  act: "doing it",
  total: "waiting → finished",
};
const stages = (list) => {
  for (const [key, label] of Object.entries(STAGES)) {
    const s = stats(list.map((r) => r.ms[key]));
    if (s) line(label, s);
  }
};

// Stopped and failed ones would blur what a normal request takes.
const good = rows.filter((r) => r.end === "done");
const agent = good.filter((r) => r.kind === "agent");
console.log(`${rows.length} requests, ${rows[0].time.slice(0, 10)} to ${rows.at(-1).time.slice(0, 10)}; ${rows.length - good.length} stopped or failed, left out below.`);
for (const [name, list] of groups(agent, (r) => `${r.harness} ${r.model} · effort ${r.effort} · ${r.finding ?? "names"} · ${r.spoken ? "spoken" : "typed"}${r.headStart ? ", head start" : ""}`)) {
  head(name);
  stages(list);
}
const local = good.filter((r) => r.kind === "local");
if (local.length) {
  head("Done by George itself");
  stages(local);
}

const steps = agent.flatMap((r) => r.steps);
if (steps.length) {
  head("Steps, by what they cost in all");
  // Shell commands by the program they run, past any variables set for it.
  const kind = (s) => {
    if (!["Bash", "Shell"].includes(s.name)) return s.name;
    const words = s.detail.trim().split(/\s+/).filter((w) => !/^\w+=/.test(w));
    const program = (words[0] ?? "").split("/").at(-1);
    return `${s.name}: ${["agent-desktop", "george-act"].includes(program) ? `${program} ${words[1] ?? ""}` : program}`;
  };
  groups(steps, kind)
    .map(([name, list]) => [name, stats(list.map((s) => s.ms))])
    .sort((a, b) => b[1].sum - a[1].sum)
    .slice(0, 15)
    .forEach(([name, s]) => line(name.slice(0, 34), s));
  console.log("\nSlowest single steps");
  [...steps].sort((a, b) => b.ms - a.ms).slice(0, 8).forEach((s) => console.log(`  ${secs(s.ms).padStart(8)}  ${s.name}: ${s.detail.slice(0, 90)}`));
}
const missed = rows.filter((r) => r.kind === "local" && r.end === "error");
if (missed.length) {
  console.log("\nTried by George itself, and left to the agent");
  for (const r of missed) console.log(`  ${r.action} ${r.detail ?? ""}`);
}
console.log("\nSlowest requests");
[...good].sort((a, b) => b.ms.total - a.ms.total).slice(0, 5).forEach((r) =>
  console.log(`  ${secs(r.ms.total).padStart(8)}  ${r.time.slice(0, 19)}  ${r.kind === "local" ? r.action : `${r.harness}, ${r.steps.length} steps, model ${secs(r.ms.model ?? 0)}, steps ${secs(r.ms.tools)}`}`),
);
