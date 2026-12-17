import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

interface Shape {
  id: number;
  kind: "box" | "circle" | "arrow" | "line" | "marker" | "pen" | "note";
  points: [number, number][];
  color: string;
  text: string;
}
interface State {
  shapes: Shape[];
  /** A picture is being kept: no buttons in it. */
  quiet: boolean;
}

const COLORS: Record<string, string> = {
  red: "#ff3b30",
  orange: "#ff9500",
  yellow: "#ffd60a",
  green: "#30c15c",
  blue: "#2f7bff",
  purple: "#a259ff",
  pink: "#ff4fa0",
  black: "#151515",
  white: "#ffffff",
};

/** A line through all the points, rounded at each. */
function smooth(points: [number, number][]): string {
  if (points.length < 3) return `M${points.map((p) => p.join(" ")).join("L")}`;
  let path = `M${points[0].join(" ")}`;
  for (let i = 1; i < points.length - 1; i++) {
    const [x, y] = points[i];
    const end = i === points.length - 2 ? points[i + 1] : [(x + points[i + 1][0]) / 2, (y + points[i + 1][1]) / 2];
    path += `Q${x} ${y} ${end.join(" ")}`;
  }
  return path;
}

/** A shape's outline as one stroke, as a hand would draw it. */
function outline({ kind, points }: Shape): string {
  const [a, b] = points;
  if (kind === "pen") return smooth(points);
  const [x1, y1, x2, y2] = [Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])];
  if (kind === "box") {
    const r = Math.min(10, (x2 - x1) / 3, (y2 - y1) / 3);
    return `M${x1 + r} ${y1}H${x2 - r}Q${x2} ${y1} ${x2} ${y1 + r}V${y2 - r}Q${x2} ${y2} ${x2 - r} ${y2}H${x1 + r}Q${x1} ${y2} ${x1} ${y2 - r}V${y1 + r}Q${x1} ${y1} ${x1 + r} ${y1}Z`;
  }
  if (kind === "circle") {
    const [rx, ry, cy] = [(x2 - x1) / 2, (y2 - y1) / 2, (y1 + y2) / 2];
    return `M${x1} ${cy}A${rx} ${ry} 0 0 1 ${x2} ${cy}A${rx} ${ry} 0 0 1 ${x1} ${cy}Z`;
  }
  return `M${a.join(" ")}L${b.join(" ")}`;
}

function Drawing({ shape }: { shape: Shape }) {
  const { kind, points } = shape;
  const [a, b] = points;
  if (kind === "marker") {
    const flat = Math.abs(a[1] - b[1]) < 6;
    const [top, tall] = flat ? [(a[1] + b[1]) / 2 - 11, 22] : [Math.min(a[1], b[1]), Math.abs(a[1] - b[1])];
    return <rect className="ink-marker" x={Math.min(a[0], b[0])} y={top} width={Math.abs(a[0] - b[0])} height={tall} rx="4" fill={COLORS[shape.color] ?? COLORS.yellow} />;
  }
  const color = COLORS[shape.color] ?? COLORS.red;
  const path = outline(shape);
  let head = "";
  if (kind === "arrow") {
    const way = Math.atan2(b[1] - a[1], b[0] - a[0]);
    const size = Math.min(18, Math.hypot(b[0] - a[0], b[1] - a[1]) * 0.45);
    const side = (turn: number) => `${b[0] - size * Math.cos(way + turn)} ${b[1] - size * Math.sin(way + turn)}`;
    head = `M${side(0.5)}L${b.join(" ")}L${side(-0.5)}`;
  }
  // A pale edge under the colour, so it shows on anything.
  return (
    <g className="ink-stroke" fill="none" strokeLinecap="round" strokeLinejoin="round">
      {[path, head].filter(Boolean).map((d, i) => (
        <g key={i} className={i ? "late" : undefined}>
          <path d={d} pathLength={1} stroke={shape.color === "white" ? "rgba(0,0,0,.45)" : "rgba(255,255,255,.85)"} strokeWidth="7" />
          <path d={d} pathLength={1} stroke={color} strokeWidth="3.5" />
        </g>
      ))}
    </g>
  );
}

/** A card with words, kept inside the screen. */
function Note({ shape }: { shape: Shape }) {
  const box = useRef<HTMLDivElement>(null);
  const [x, y] = shape.points[0];
  const [at, setAt] = useState({ left: x, top: y });
  useLayoutEffect(() => {
    const { offsetWidth: w, offsetHeight: h } = box.current!;
    setAt({ left: Math.max(8, Math.min(x, window.innerWidth - w - 8)), top: Math.max(8, Math.min(y, window.innerHeight - h - 8)) });
  }, [x, y, shape.text]);
  return (
    <div className="ink-note" ref={box} style={at} dir="auto">
      {shape.text}
    </div>
  );
}

/** What George draws over the screen. Its own window, as large as the screen, that clicks
 *  go through but for the one button. */
export function Ink() {
  const [state, setState] = useState<State>({ shapes: [], quiet: false });
  useEffect(() => {
    const off = listen<State>("ink:state", (e) => setState(e.payload));
    // Asked for once it's listening: the first drawing is why this window was made.
    void off.then(() => invoke<State>("ink_shapes")).then(setState);
    return () => void off.then((f) => f());
  }, []);
  const button = useRef<HTMLButtonElement>(null);
  const shown = state.shapes.length > 0 && !state.quiet;
  useEffect(() => {
    const tell = () => {
      const r = shown ? button.current?.getBoundingClientRect() : undefined;
      void invoke("ink_button", { x: r?.x ?? 0, y: r?.y ?? 0, w: r?.width ?? 0, h: r?.height ?? 0 });
    };
    tell();
    window.addEventListener("resize", tell);
    return () => window.removeEventListener("resize", tell);
  }, [shown]);
  return (
    <div className="ink">
      <svg width="100%" height="100%">
        {state.shapes.filter((s) => s.kind !== "note").map((s) => (
          <Drawing key={s.id} shape={s} />
        ))}
      </svg>
      {state.shapes.filter((s) => s.kind === "note").map((s) => (
        <Note key={s.id} shape={s} />
      ))}
      {shown && (
        <button className="ink-clear" ref={button} onClick={() => void invoke("ink_erase")}>
          Clear drawings
        </button>
      )}
    </div>
  );
}
