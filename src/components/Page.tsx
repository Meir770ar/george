import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { listen } from "@tauri-apps/api/event";
import { George } from "./George";
import { IconCheck, IconX } from "./icons";
import { t } from "../i18n";

/** What a page may do: run its own scripts, and reach nothing outside itself. The same
 *  rules as `page::RULES`, which saved pages keep. */
const RULES = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; media-src data: blob:";

/** What every page starts from, so a bare table still reads well. */
const BASE = `<meta http-equiv="Content-Security-Policy" content="${RULES}"><meta charset="utf-8"><style>
html{color-scheme:light}body{margin:0;padding:20px;font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",system-ui,sans-serif;color:#1d1d1f;background:#fff}
table{border-collapse:collapse}th,td{padding:6px 10px;text-align:start}img,svg{max-width:100%}
</style>`;

/** A page George wrote, in a window of its own: move it by its bar, save it, close it.
 *  Its scripts run shut in a frame of no origin, without the network. */
export function Page() {
  const [page, setPage] = useState<{ html: string; title: string; done: boolean } | null>(null);
  const [saved, setSaved] = useState("");
  const [problem, setProblem] = useState("");
  useEffect(() => {
    // While George is still writing it, more comes as it's written.
    // The same window may come back with another page: what was said of the last goes.
    const off = listen<{ html: string; title: string; done: boolean }>("page:html", ({ payload }) => {
      setPage(payload);
      setSaved("");
      setProblem("");
    });
    void invoke<{ html: string; title: string; done: boolean }>("page_get").then((p) => setPage((now) => now ?? p));
    return () => void off.then((f) => f());
  }, []);
  const building = !!page && !page.done;

  const save = () =>
    invoke<string>("page_save").then(
      (path) => {
        setProblem("");
        setSaved(path.split(/[\\/]/).pop() ?? path);
      },
      (e) => setProblem(t(String(e))),
    );

  return (
    <div className="page-card">
      <header className="page-bar" data-tauri-drag-region>
        <span className="page-title" data-tauri-drag-region title={page?.title}>
          {building ? (
            <span className="page-building">
              <George size={18} alive /> <span>{t("Building the page")}<span className="page-dots" /></span>
            </span>
          ) : saved ? (
            <>
              <IconCheck size={13} /> {t("Saved in Documents, George")}
            </>
          ) : (
            problem || page?.title || ""
          )}
        </span>
        <button className="page-save" disabled={building} onClick={() => void save()}>
          {t("Save")}
        </button>
        <button className="page-close" aria-label={t("Close")} onClick={() => void invoke("page_close")}>
          <IconX size={14} />
        </button>
      </header>
      {/* Scripts, but no allow-same-origin: the frame can't reach George or its window.
          While the page is still coming, half a script would only fail: none run yet. */}
      {building && <div className="page-progress" aria-hidden />}
      {page && page.html.trim() ? (
        <iframe className="page-frame" sandbox={building ? "" : "allow-scripts"} srcDoc={BASE + page.html} title={page.title} />
      ) : (
        <div className="page-skeleton" aria-hidden>
          <i style={{ width: "46%", height: 22 }} />
          <i style={{ width: "92%" }} />
          <i style={{ width: "84%" }} />
          <i style={{ width: "88%" }} />
          <i style={{ width: "60%" }} />
        </div>
      )}
      <div className="page-grip" aria-hidden onMouseDown={() => void getCurrentWindow().startResizeDragging("SouthEast")} />
    </div>
  );
}
