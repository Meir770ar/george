import { useEffect, useRef } from "react";
import { invoke } from "@tauri-apps/api/core";
import { George } from "./George";
import { t } from "../i18n";

/** George's outline (the same as in George.tsx), as points around his middle. */
const MIDDLE = { x: 50, y: 59 };
const CURVES = [
  [50, 26, 75, 26, 91, 41, 91, 61],
  [91, 61, 91, 81, 76, 89, 50, 89],
  [50, 89, 24, 89, 9, 81, 9, 61],
  [9, 61, 9, 41, 25, 26, 50, 26],
];
const STEPS = 12;
const OUTLINE = CURVES.flatMap(([ax, ay, bx, by, cx, cy, dx, dy]) =>
  Array.from({ length: STEPS }, (_, i) => {
    const t = i / STEPS;
    const at = (a: number, b: number, c: number, d: number) => (1 - t) ** 3 * a + 3 * (1 - t) ** 2 * t * b + 3 * (1 - t) * t * t * c + t ** 3 * d;
    const x = at(ax, bx, cx, dx) - MIDDLE.x;
    const y = at(ay, by, cy, dy) - MIDDLE.y;
    return { angle: Math.atan2(y, x), far: Math.hypot(x, y) };
  }),
);

const round = (n: number) => Math.round(n * 10) / 10;

/** Points joined by one smooth closed line. */
function smooth(points: [number, number][]): string {
  const at = (i: number) => points[(i + points.length) % points.length];
  let path = `M${round(points[0][0])} ${round(points[0][1])}`;
  for (let i = 0; i < points.length; i++) {
    const [a, b, c, d] = [at(i - 1), at(i), at(i + 1), at(i + 2)];
    path += `C${round(b[0] + (c[0] - a[0]) / 6)} ${round(b[1] + (c[1] - a[1]) / 6)} ${round(c[0] - (d[0] - b[0]) / 6)} ${round(c[1] - (d[1] - b[1]) / 6)} ${round(c[0])} ${round(c[1])}`;
  }
  return path + "Z";
}

/** An eye as a hole in him, so that whatever is behind shows through. */
function eye(x: number, y: number, wide: number, high: number): string {
  return `M${round(x - wide)} ${round(y)}a${round(wide)} ${round(high)} 6 1 0 ${round(wide * 2)} 0a${round(wide)} ${round(high)} 6 1 0 ${round(-wide * 2)} 0Z`;
}

/** Him at a moment. `time` is how far the waves around him have travelled, and `voice`
 *  (0 to 1) how high they are: at rest he's himself, and the louder the further from it. */
export function pose(time: number, voice: number): { body: string; stalk: string; tip: [number, number] } {
  const high = 0.022 + voice * 0.15;
  const tall = 1 + voice * 0.07 * Math.sin(time * 2.3);
  const body = OUTLINE.map(({ angle, far }): [number, number] => {
    const wave = Math.sin(angle * 3 + time * 1.7) * 0.5 + Math.sin(angle * 2 - time * 1.15) * 0.36 + Math.sin(angle * 5 + time * 2.6) * 0.24 * voice;
    const r = far * (1 + wave * high);
    return [MIDDLE.x + (Math.cos(angle) * r) / tall, MIDDLE.y + Math.sin(angle) * r * tall];
  });
  // The feeler stands on top of him, wherever that is now.
  const top = body.reduce((a, b) => (b[1] < a[1] ? b : a));
  const sway = Math.sin(time * 1.9) * (3 + voice * 9);
  const tip: [number, number] = [round(61 + sway), round(top[1] - 16 - voice * 5 * (1 + Math.sin(time * 3.1)))];
  const stalk = `M50 ${round(top[1] + 8)}C${round(49 - sway * 0.2)} ${round(top[1] - 4)} ${round(51 + sway * 0.5)} ${round(top[1] - 11)} ${round(tip[0] - 3)} ${tip[1]}`;
  const look = Math.sin(time * 0.6) * 3.5;
  const blink = time % 9 > 8.75 ? 0.12 : 1;
  const open = (9 + voice * 2.5) * blink;
  const rise = -voice * 2.5;
  return { body: smooth(body) + eye(42 + look, 57 + rise, 5.4 + voice, open) + eye(65 + look, 57 + rise, 5.4 + voice, open), stalk, tip };
}

const STILL = () => window.matchMedia("(prefers-reduced-motion: reduce)").matches;

/** George while he listens: he bends and ripples with the voice he hears. `hearing` is off
 *  once he has heard it all, and is only writing it down. */
export function Listening({ size, hearing = true }: { size: number; hearing?: boolean }) {
  const body = useRef<SVGPathElement>(null);
  const stalk = useRef<SVGPathElement>(null);
  const tip = useRef<SVGCircleElement>(null);
  const hears = useRef(hearing);
  hears.current = hearing;

  useEffect(() => {
    if (STILL()) return;
    let over = false;
    let heard = 0;
    // Microphones and rooms differ, so loud and quiet are told from what was heard lately.
    let floor = 0.01;
    let peak = 0.03;
    const ask = async () => {
      while (!over) {
        const level = hears.current ? await invoke<number>("voice_level").catch(() => 0) : 0;
        floor = level < floor ? level : floor + (level - floor) * 0.01;
        peak = Math.max(peak * 0.985, level, floor + 0.015);
        heard = hears.current ? Math.min(1, Math.max(0, (level - floor * 1.3) / (peak - floor))) : 0;
        await new Promise((r) => setTimeout(r, 45));
      }
    };
    void ask();
    let voice = 0;
    let time = Math.random() * 6;
    let last = performance.now();
    let frame = requestAnimationFrame(function draw(now) {
      const passed = Math.min(0.06, (now - last) / 1000);
      last = now;
      // Quick to rise to a word, slower to settle after it.
      voice += (heard - voice) * Math.min(1, passed * (heard > voice ? 16 : 5));
      time += passed * (1.1 + voice * 3.2);
      const now_ = pose(time, voice);
      body.current?.setAttribute("d", now_.body);
      stalk.current?.setAttribute("d", now_.stalk);
      tip.current?.setAttribute("cx", String(now_.tip[0]));
      tip.current?.setAttribute("cy", String(now_.tip[1]));
      frame = requestAnimationFrame(draw);
    });
    return () => {
      over = true;
      cancelAnimationFrame(frame);
    };
  }, []);

  const words = hearing ? t("Listening") : t("Transcribing");
  if (STILL())
    return (
      <span className="listening-george still" role="status">
        <George size={size} /> {words}…
      </span>
    );
  const first = pose(0, 0);
  return (
    <svg className="listening-george" width={size} height={size} viewBox="0 0 100 100" role="img" aria-label={words}>
      <path ref={stalk} d={first.stalk} fill="none" stroke="currentColor" strokeWidth="6" strokeLinecap="round" />
      <circle ref={tip} cx={first.tip[0]} cy={first.tip[1]} r="7" fill="currentColor" />
      <path ref={body} d={first.body} fill="currentColor" fillRule="evenodd" />
    </svg>
  );
}
