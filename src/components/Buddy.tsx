import { useEffect, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import type { BarState } from "../lib/bar";

/** The cursor that trails the pointer. Its own window, moved by the native side; here
 *  it only shows what George is doing, from the same news the bar gets. */
export function Buddy() {
  const [state, setState] = useState<BarState | null>(null);
  useEffect(() => {
    const off = listen<BarState>("bar:state", (e) => setState(e.payload));
    return () => void off.then((f) => f());
  }, []);
  const look = state?.speaking ? "speaking" : state && state.phase !== "answer" ? state.phase : state?.busy ? "thinking" : "idle";
  return (
    <div className={`buddy ${look}`}>
      {/* An arrow like the system's, rounder and in George's colour. */}
      <svg className="buddy-cursor" width="26" height="26" viewBox="0 0 26 26" aria-hidden>
        <path
          d="M5.2 3.6 20.6 10.4c1 .45.92 1.9-.13 2.23l-5.6 1.78a1.2 1.2 0 0 0-.78.78l-1.78 5.6c-.33 1.05-1.78 1.13-2.23.13L3.3 5.5C2.86 4.4 4.1 3.16 5.2 3.6Z"
          fill="currentColor"
          stroke="#fff"
          strokeWidth="1.6"
          strokeLinejoin="round"
        />
      </svg>
    </div>
  );
}
