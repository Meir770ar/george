import { useEffect, useState } from "react";
import { COMPUTER } from "../lib/system";
import { invoke } from "@tauri-apps/api/core";
import qrcode from "qrcode-generator";
import { refreshPhones, usePhones } from "../lib/phone";

interface Invitation {
  link: string;
  hosts: string[];
  port: number;
  code: string;
  until: number;
}

/** A QR code as one path, so it stays sharp at any size. */
function Qr({ text }: { text: string }) {
  const qr = qrcode(0, "M");
  qr.addData(text);
  qr.make();
  const n = qr.getModuleCount();
  let path = "";
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (qr.isDark(y, x)) path += `M${x} ${y}h1v1h-1z`;
  return (
    <svg className="qr" viewBox={`-2 -2 ${n + 4} ${n + 4}`} role="img" aria-label="Pairing code">
      <rect x="-2" y="-2" width={n + 4} height={n + 4} fill="#fff" />
      <path d={path} fill="#000" />
    </svg>
  );
}

interface WebState {
  on: boolean;
  url: string;
  problem: string;
}
interface WebInvitation {
  link: string;
  code: string;
  until: number;
}

/** George in a phone's browser, over Tailscale only: see web.rs. */
function FromABrowser() {
  const [state, setState] = useState<WebState | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [invitation, setInvitation] = useState<WebInvitation | null>(null);
  const phones = usePhones((s) => s.phones.length);
  const [, tick] = useState(0);
  useEffect(() => void invoke<WebState>("web_state").then(setState), []);
  useEffect(() => {
    if (!invitation) return;
    const timer = setInterval(() => (Date.now() > invitation.until ? setInvitation(null) : tick((n) => n + 1)), 1000);
    return () => clearInterval(timer);
  }, [invitation]);
  // A new phone in the list: the code did its job.
  useEffect(() => setInvitation(null), [phones]);

  const serve = async (on: boolean) => {
    setBusy(true);
    setError("");
    try {
      setState(await invoke<WebState>("web_serve", { on }));
      if (!on) setInvitation(null);
    } catch (e) {
      setError(String(e));
    } finally {
      setBusy(false);
    }
  };
  const invite = async () => {
    setError("");
    try {
      setInvitation(await invoke<WebInvitation>("web_invite"));
    } catch (e) {
      setError(String(e));
    }
  };
  const left = invitation ? Math.max(0, Math.round((invitation.until - Date.now()) / 1000)) : 0;
  if (!state) return null;
  return (
    <section className="section">
      <h3>From a browser</h3>
      <div className="row">
        <div className="toggle-text">
          <div className="toggle-label">George's web app, over Tailscale</div>
          <div className="toggle-note">
            On an iPhone or any phone with Tailscale: talk to George, say “Hey George”, type, follow every chat as it happens, and see this {COMPUTER}'s screen. It can't use the phone itself. Only your own devices on your tailnet can open it, and only after pairing.
          </div>
        </div>
        <button className={"switch" + (state.on ? " on" : "")} role="switch" aria-checked={state.on} aria-label="George's web app" disabled={busy || (!state.on && !!state.problem)} onClick={() => void serve(!state.on)}>
          <span />
        </button>
      </div>
      {state.problem && <div className="field-error">{state.problem}</div>}
      {state.on && (
        <>
          <p className="toggle-note">
            At <b>{state.url}</b>. Open it on the phone, then add it to the home screen.
          </p>
          {invitation ? (
            <div className="invitation">
              <Qr text={invitation.link} />
              <div>
                <p>Point the phone's camera at the code and open the link.</p>
                <p>
                  Or open the address and type the code: <b>{invitation.code.match(/.{4}/g)?.join("-")}</b>
                </p>
                <p className="toggle-note">
                  Good for {Math.floor(left / 60)}:{String(left % 60).padStart(2, "0")}, once. Whoever pairs can control this {COMPUTER}.
                </p>
              </div>
            </div>
          ) : (
            <button className="btn" onClick={() => void invite()}>
              Pair a browser
            </button>
          )}
        </>
      )}
      {error && <div className="field-error">{error}</div>}
    </section>
  );
}

/** Pairing an Android phone, and the ones already paired. */
export function PhonePanel() {
  const phones = usePhones((s) => s.phones);
  const [invitation, setInvitation] = useState<Invitation | null>(null);
  const [error, setError] = useState("");
  const [, tick] = useState(0);

  useEffect(() => {
    void refreshPhones();
    // A code left on screen shouldn't outlive the page it was on.
    return () => void invoke("phone_uninvite").catch(() => {});
  }, []);
  useEffect(() => {
    if (!invitation) return;
    const timer = setInterval(() => (Date.now() > invitation.until ? setInvitation(null) : tick((n) => n + 1)), 1000);
    return () => clearInterval(timer);
  }, [invitation]);
  // A new phone in the list: the code did its job.
  useEffect(() => setInvitation(null), [phones.length]);

  const invite = async () => {
    setError("");
    try {
      setInvitation(await invoke<Invitation>("phone_invite"));
    } catch (e) {
      setError(String(e));
    }
  };
  const left = invitation ? Math.max(0, Math.round((invitation.until - Date.now()) / 1000)) : 0;

  return (
    <div className="panel">
      <section className="section">
        <div className="toggle-note">
          Talk to George from your phone, and let it work in the phone's apps. Or turn on the phone by the message box, and what you ask here is done there. It needs the George app on the phone, and both
          on the same Wi-Fi. With Tailscale on both, it works from anywhere. What passes between them is encrypted. This {COMPUTER} has to be awake. While George works on the phone, pictures of its screen go to the model's company, as they do from the {COMPUTER}.
        </div>
        {phones.map((p) => (
          <div className="row" key={p.device}>
            <div className="perm">
              <span className={"dot" + (p.connected ? " ok" : "")} />
              <span className="perm-name">{p.name}</span>
              <span className="perm-why">{p.connected ? (p.web ? "Connected, in the browser" : "Connected") : "Not connected now"}</span>
            </div>
            <button className="btn small" onClick={() => void invoke("phone_unpair", { device: p.device }).then(refreshPhones, (e) => setError(String(e)))}>
              Unpair
            </button>
          </div>
        ))}
        {invitation ? (
          <div className="invitation">
            <Qr text={invitation.link} />
            <div>
              <p>Point the phone's camera at the code, and open the link in George.</p>
              <p>
                Or type it in: <b>{invitation.hosts.join(" or ")}</b>, port <b>{invitation.port}</b>, code <b>{invitation.code.match(/.{4}/g)?.join("-")}</b>
              </p>
              <p className="toggle-note">
                Good for {Math.floor(left / 60)}:{String(left % 60).padStart(2, "0")}, once. Whoever pairs can control this {COMPUTER}.
              </p>
            </div>
          </div>
        ) : (
          <button className="btn" onClick={() => void invite()}>
            Pair a phone
          </button>
        )}
        {error && <div className="field-error">{error}</div>}
      </section>
      <FromABrowser />
    </div>
  );
}
