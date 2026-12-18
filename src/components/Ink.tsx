import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { t } from "../i18n";

type Place = [number, number];
interface Style {
  color: string;
  size: number | null;
  fill: string;
  edge: string;
  opacity: number | null;
  dashed: boolean;
  curved: boolean;
  both: boolean;
  round: number | null;
  turn: number;
  width: number | null;
  font: string;
  weight: string;
}
interface Shape {
  id: number;
  kind: "box" | "circle" | "arrow" | "line" | "marker" | "pen" | "poly" | "path" | "label" | "note";
  points: Place[];
  style: Style;
  /** The words, or a path's outline. */
  text: string;
  /** From a path's own numbers to places here: across, down, and the two shifts. */
  map: [number, number, number, number];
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
const FONTS: Record<string, string> = {
  sans: "var(--font)",
  serif: '"New York", "Iowan Old Style", Georgia, "Times New Roman", serif',
  hand: '"Bradley Hand", "Noteworthy", "Segoe Print", "Ink Free", "Comic Sans MS", cursive',
  mono: "var(--mono)",
};
const WEIGHTS: Record<string, number> = { light: 300, regular: 400, bold: 700, black: 900 };
const USUAL = 3.5;

const paint = (said: string, otherwise: string) => (said.startsWith("#") ? said : (COLORS[said] ?? otherwise));
/** Whether something this colour is nearer white than black. */
function pale(color: string): boolean {
  const h = color.length === 4 ? [...color.slice(1)].map((c) => c + c).join("") : color.slice(1);
  const [r, g, b] = [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16));
  return 0.299 * r + 0.587 * g + 0.114 * b > 190;
}

/** A line through all the points, rounded at each. */
function smooth(points: Place[]): string {
  if (points.length < 3) return `M${points.map((p) => p.join(" ")).join("L")}`;
  let path = `M${points[0].join(" ")}`;
  for (let i = 1; i < points.length - 1; i++) {
    const [x, y] = points[i];
    const end = i === points.length - 2 ? points[i + 1] : [(x + points[i + 1][0]) / 2, (y + points[i + 1][1]) / 2];
    path += `Q${x} ${y} ${end.join(" ")}`;
  }
  return path;
}

/** A closed line that passes through every point without a corner. */
function rounded(points: Place[]): string {
  const at = (i: number) => points[(i + points.length) % points.length];
  let path = `M${points[0].join(" ")}`;
  for (let i = 0; i < points.length; i++) {
    const [a, b, c, d] = [at(i - 1), at(i), at(i + 1), at(i + 2)];
    path += `C${b[0] + (c[0] - a[0]) / 6} ${b[1] + (c[1] - a[1]) / 6} ${c[0] - (d[0] - b[0]) / 6} ${c[1] - (d[1] - b[1]) / 6} ${c[0]} ${c[1]}`;
  }
  return path + "Z";
}

/** A shape's outline as one stroke, as a hand would draw it. */
function outline({ kind, points, style, text }: Shape): string {
  const [a, b] = points;
  if (kind === "path") return text;
  if (kind === "pen") return smooth(points);
  if (kind === "poly") return style.curved ? rounded(points) : `M${points.map((p) => p.join(" ")).join("L")}Z`;
  if (kind === "line" || kind === "arrow") return points.length > 2 && (kind === "arrow" || style.curved) ? smooth(points) : `M${points.map((p) => p.join(" ")).join("L")}`;
  const [x1, y1, x2, y2] = [Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])];
  if (kind === "box") {
    const r = Math.min(style.round ?? 10, (x2 - x1) / 2, (y2 - y1) / 2);
    return `M${x1 + r} ${y1}H${x2 - r}A${r} ${r} 0 0 1 ${x2} ${y1 + r}V${y2 - r}A${r} ${r} 0 0 1 ${x2 - r} ${y2}H${x1 + r}A${r} ${r} 0 0 1 ${x1} ${y2 - r}V${y1 + r}A${r} ${r} 0 0 1 ${x1 + r} ${y1}Z`;
  }
  const [rx, ry, cy] = [(x2 - x1) / 2, (y2 - y1) / 2, (y1 + y2) / 2];
  return `M${x1} ${cy}A${rx} ${ry} 0 0 1 ${x2} ${cy}A${rx} ${ry} 0 0 1 ${x1} ${cy}Z`;
}

/** An arrow's head, as large as its line is thick. */
function head(from: Place, to: Place, thick: number, long: number): string {
  const way = Math.atan2(to[1] - from[1], to[0] - from[0]);
  const size = Math.min(9 + thick * 2.6, long * 0.45);
  const side = (turn: number) => `${to[0] - size * Math.cos(way + turn)} ${to[1] - size * Math.sin(way + turn)}`;
  return `M${side(0.5)}L${to.join(" ")}L${side(-0.5)}`;
}

function Drawing({ shape }: { shape: Shape }) {
  const { kind, points, style, map } = shape;
  const [a, b] = points;
  const opacity = style.opacity ?? undefined;
  const middle = points.length ? [0, 1].map((i) => (Math.min(...points.map((p) => p[i])) + Math.max(...points.map((p) => p[i]))) / 2) : [0, 0];
  const turned = style.turn && kind !== "path" ? `rotate(${style.turn} ${middle.join(" ")})` : undefined;
  if (kind === "marker") {
    const tall = style.size ?? 22;
    const flat = Math.abs(a[1] - b[1]) < 6;
    const [top, height] = flat ? [(a[1] + b[1]) / 2 - tall / 2, tall] : [Math.min(a[1], b[1]), Math.abs(a[1] - b[1])];
    return (
      <g transform={turned}>
        <rect className="ink-marker" x={Math.min(a[0], b[0])} y={top} width={Math.abs(a[0] - b[0])} height={height} rx="4" fill={paint(style.color, COLORS.yellow)} style={{ opacity: style.opacity ?? 0.42 }} />
      </g>
    );
  }
  const color = paint(style.color || (style.fill !== "soft" ? style.fill : ""), COLORS.red);
  const thick = style.size ?? USUAL;
  const inside = style.fill === "soft" ? color : style.fill ? paint(style.fill, color) : "none";
  // Filled and with no line asked for, it's the fill that's wanted.
  const lined = !style.fill || style.fill === "soft" || !!style.color || style.size !== null;
  // A pale edge under the colour, so a mark shows on anything. A drawing has its own colours.
  const edge = style.edge === "none" ? "" : style.edge ? paint(style.edge, "") : style.size === null && !style.fill && kind !== "path" ? (pale(color) ? "rgba(0,0,0,.45)" : "rgba(255,255,255,.85)") : "";
  const paths = [outline(shape)];
  // Dashes, and lines whose numbers are stretched to the screen, can't be drawn out by length.
  const still = style.dashed || kind === "path";
  if (kind === "arrow") {
    const long = points.slice(1).reduce((sum, p, i) => sum + Math.hypot(p[0] - points[i][0], p[1] - points[i][1]), 0);
    paths.push(head(points[points.length - 2], points[points.length - 1], thick, long));
    if (style.both) paths.push(head(points[1], points[0], thick, long));
  }
  return (
    <g className={"ink-stroke" + (still ? " still" : "")} transform={kind === "path" ? `matrix(${map[0]} 0 0 ${map[1]} ${map[2]} ${map[3]})` : turned} opacity={opacity} fill="none" strokeLinecap="round" strokeLinejoin="round">
      {inside !== "none" && <path className="ink-fill" d={paths[0]} fill={inside} fillRule="evenodd" fillOpacity={style.fill === "soft" ? 0.18 : 1} />}
      {lined &&
        paths.map((d, i) => (
          <g key={i} className={i ? "late" : undefined}>
            {edge && <path d={d} pathLength={still ? undefined : 1} stroke={edge} strokeWidth={thick + Math.max(3.5, thick * 0.35)} vectorEffect={kind === "path" ? "non-scaling-stroke" : undefined} />}
            <path
              d={d}
              pathLength={still ? undefined : 1}
              stroke={color}
              strokeWidth={thick}
              strokeDasharray={style.dashed && !i ? `${thick * 2.4} ${thick * 2.6}` : undefined}
              vectorEffect={kind === "path" ? "non-scaling-stroke" : undefined}
            />
          </g>
        ))}
    </g>
  );
}

/** Letters straight on the screen, in whatever size. */
function Label({ shape }: { shape: Shape }) {
  const { style, text, points } = shape;
  const color = paint(style.color, COLORS.red);
  const size = style.size ?? 28;
  const edge = style.edge === "none" ? "" : paint(style.edge, pale(color) ? "rgba(0,0,0,.55)" : "rgba(255,255,255,.9)");
  const [left, top] = points[0];
  return (
    <div
      className="ink-label"
      dir="auto"
      style={{
        left,
        top,
        color,
        fontSize: size,
        fontFamily: FONTS[style.font] ?? FONTS.sans,
        fontWeight: WEIGHTS[style.weight] ?? (style.font === "hand" ? 600 : 700),
        maxWidth: style.width ?? Math.max(size * 2, window.innerWidth - left - 8),
        opacity: style.opacity ?? undefined,
        rotate: style.turn ? `${style.turn}deg` : undefined,
        // Behind the letters rather than over them, as thick as suits their size.
        WebkitTextStroke: edge ? `${Math.max(3, size * 0.11)}px ${edge}` : undefined,
        paintOrder: "stroke fill",
      }}
    >
      {text}
    </div>
  );
}

/** A card with words, kept inside the screen. */
function Note({ shape }: { shape: Shape }) {
  const box = useRef<HTMLDivElement>(null);
  const { style } = shape;
  const [x, y] = shape.points[0];
  const [at, setAt] = useState({ left: x, top: y });
  useLayoutEffect(() => {
    const { offsetWidth: w, offsetHeight: h } = box.current!;
    setAt({ left: Math.max(8, Math.min(x, window.innerWidth - w - 8)), top: Math.max(8, Math.min(y, window.innerHeight - h - 8)) });
  }, [x, y, shape.text, style.size]);
  const card = style.color ? paint(style.color, "#fffdf3") : "";
  return (
    <div
      className="ink-note"
      ref={box}
      dir="auto"
      style={{
        ...at,
        fontSize: style.size ?? undefined,
        maxWidth: style.width ?? (style.size ? Math.max(320, style.size * 18) : undefined),
        fontFamily: FONTS[style.font],
        fontWeight: WEIGHTS[style.weight],
        opacity: style.opacity ?? undefined,
        rotate: style.turn ? `${style.turn}deg` : undefined,
        ...(card ? { background: card, color: pale(card) ? "#1b1b1b" : "#fff" } : {}),
      }}
    >
      {shape.text}
    </div>
  );
}

/** Later ones lie over earlier ones. Those drawn in a row share a sheet. */
function sheets(shapes: Shape[]): (Shape | Shape[])[] {
  const all: (Shape | Shape[])[] = [];
  for (const shape of shapes) {
    const last = all[all.length - 1];
    if (shape.kind === "label" || shape.kind === "note") all.push(shape);
    else if (Array.isArray(last)) last.push(shape);
    else all.push([shape]);
  }
  return all;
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
      {sheets(state.shapes).map((sheet) =>
        Array.isArray(sheet) ? (
          <svg key={sheet[0].id} width="100%" height="100%">
            {sheet.map((s) => (
              <Drawing key={s.id} shape={s} />
            ))}
          </svg>
        ) : sheet.kind === "label" ? (
          <Label key={sheet.id} shape={sheet} />
        ) : (
          <Note key={sheet.id} shape={sheet} />
        ),
      )}
      {shown && (
        <button className="ink-clear" ref={button} onClick={() => void invoke("ink_erase")}>
          {t("Clear drawings")}
        </button>
      )}
    </div>
  );
}
