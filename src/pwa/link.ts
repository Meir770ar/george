// The way to George on the Mac, from the browser: the same as the Android app's (PHONE.md).
// A key is shared once by pairing with a code; after that every message both ways is
// sealed with AES-256-GCM under keys made from it. The key never leaves this browser.

const enc = new TextEncoder();
const dec = new TextDecoder();

const b64 = (bytes: ArrayBuffer | Uint8Array) => {
  const a = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = "";
  for (let i = 0; i < a.length; i++) s += String.fromCharCode(a[i]);
  return btoa(s);
};
const unb64 = (text: string) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0));

/** A code as the Mac shows it, however it was typed: case, spaces and dashes don't
 *  matter, O is 0, and I and L are 1. */
export function cleanCode(typed: string): string {
  return typed
    .toUpperCase()
    .replace(/[\s-]/g, "")
    .replace(/O/g, "0")
    .replace(/[IL]/g, "1");
}

/* ── Where the key is kept: IndexedDB, as a key the page itself can't read out ── */

interface Kept {
  device: string;
  key: CryptoKey;
}

function store(): Promise<IDBDatabase> {
  return new Promise((done, fail) => {
    const open = indexedDB.open("george", 1);
    open.onupgradeneeded = () => open.result.createObjectStore("keys");
    open.onsuccess = () => done(open.result);
    open.onerror = () => fail(open.error);
  });
}

async function kept(): Promise<Kept | null> {
  const db = await store();
  return new Promise((done) => {
    const get = db.transaction("keys").objectStore("keys").get("mac");
    get.onsuccess = () => done((get.result as Kept) ?? null);
    get.onerror = () => done(null);
  });
}

async function keep(value: Kept | null): Promise<void> {
  const db = await store();
  return new Promise((done, fail) => {
    const tx = db.transaction("keys", "readwrite");
    if (value) tx.objectStore("keys").put(value, "mac");
    else tx.objectStore("keys").delete("mac");
    tx.oncomplete = () => done();
    tx.onerror = () => fail(tx.error);
  });
}

export const isPaired = async () => !!(await kept());
export const forget = () => keep(null);

const hmacKey = (raw: Uint8Array) => crypto.subtle.importKey("raw", raw as BufferSource, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
const sign = async (key: CryptoKey, text: string) => new Uint8Array(await crypto.subtle.sign("HMAC", key, enc.encode(text)));

/** One direction: each message sealed under the next number. */
class Seal {
  private count = 0n;
  private constructor(private key: CryptoKey) {}
  static async make(k: CryptoKey, who: "mac" | "phone", nonces: string): Promise<Seal> {
    const raw = await sign(k, `${who}-seals:${nonces}`);
    return new Seal(await crypto.subtle.importKey("raw", raw as BufferSource, "AES-GCM", false, ["encrypt", "decrypt"]));
  }
  private number(): Uint8Array {
    const n = new Uint8Array(12);
    new DataView(n.buffer).setBigUint64(4, this.count);
    this.count += 1n;
    return n;
  }
  async close(message: object): Promise<ArrayBuffer> {
    return crypto.subtle.encrypt({ name: "AES-GCM", iv: this.number() as BufferSource }, this.key, enc.encode(JSON.stringify(message)));
  }
  async open(sealed: ArrayBuffer): Promise<Record<string, unknown>> {
    const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv: this.number() as BufferSource }, this.key, sealed);
    return JSON.parse(dec.decode(plain));
  }
}

/** Reads a socket's messages one at a time, in order. */
function reader(ws: WebSocket) {
  const waiting: ((m: MessageEvent | null) => void)[] = [];
  const queue: (MessageEvent | null)[] = [];
  const put = (m: MessageEvent | null) => (waiting.length ? waiting.shift()!(m) : queue.push(m));
  ws.addEventListener("message", put);
  ws.addEventListener("close", () => put(null));
  return {
    next: (): Promise<MessageEvent | null> => (queue.length ? Promise.resolve(queue.shift()!) : new Promise((done) => waiting.push(done))),
    stop: () => ws.removeEventListener("message", put),
  };
}

const where = () => `${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/phone`;

function opened(): Promise<WebSocket> {
  return new Promise((done, fail) => {
    const ws = new WebSocket(where());
    ws.binaryType = "arraybuffer";
    ws.onopen = () => done(ws);
    ws.onerror = () => fail(new Error("George on the Mac didn't answer. Is it open, with the web app turned on?"));
  });
}

/** Prove who we are with `k`. What comes after is sealed both ways. */
async function wayIn(ws: WebSocket, read: ReturnType<typeof reader>, device: string, k: CryptoKey) {
  const a = b64(crypto.getRandomValues(new Uint8Array(32)));
  ws.send(JSON.stringify({ t: "hello", v: 2, device, nonce: a }));
  const first = await read.next();
  if (!first || typeof first.data !== "string") throw new Error("The Mac closed the door.");
  const challenge = JSON.parse(first.data);
  if (challenge.t === "unpaired") throw new Unpaired();
  if (challenge.t === "refused") throw new Error(challenge.why || "The Mac said no.");
  if (challenge.t !== "challenge") throw new Error("The Mac said something unexpected.");
  const nonces = `${a}:${challenge.nonce}`;
  if (b64(await sign(k, `mac:${nonces}`)) !== challenge.proof) throw new Error("That isn't your Mac.");
  ws.send(JSON.stringify({ t: "proof", proof: b64(await sign(k, `phone:${nonces}`)) }));
  return { ours: await Seal.make(k, "phone", nonces), theirs: await Seal.make(k, "mac", nonces) };
}

export class Unpaired extends Error {
  constructor() {
    super("This phone isn't paired with the Mac any more.");
  }
}

/** Pair with the code on the Mac's screen, and keep the key it gives. */
export async function pair(code: string, name: string): Promise<void> {
  const ws = await opened();
  const read = reader(ws);
  try {
    const { ours, theirs } = await wayIn(ws, read, "new", await hmacKey(enc.encode(cleanCode(code))));
    ws.send(await ours.close({ t: "pair", name }));
    const got = await read.next();
    if (!got || !(got.data instanceof ArrayBuffer)) throw new Error("The Mac didn't take that code. Show a new one and try again.");
    const answer = await theirs.open(got.data);
    if (answer.t !== "paired") throw new Error(String(answer.why || "The Mac didn't pair."));
    await keep({ device: String(answer.device), key: await hmacKey(unb64(String(answer.key))) });
  } finally {
    read.stop();
    ws.close();
  }
}

export type Heard = (message: Record<string, unknown>) => void;

/** A connection to the Mac that comes back by itself when it's lost. */
export class Link {
  private ws: WebSocket | null = null;
  private ours: Seal | null = null;
  private wait = 1000;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private ended = false;
  /** Messages are sealed in order, so they're sent one after the other. */
  private sending: Promise<unknown> = Promise.resolve();

  constructor(
    private heard: Heard,
    private state: (s: "connecting" | "connected" | "away", why?: string) => void,
    private unpaired: () => void,
  ) {
    void this.connect();
    document.addEventListener("visibilitychange", () => document.visibilityState === "visible" && this.soon(0));
    addEventListener("online", () => this.soon(0));
  }

  get up() {
    return !!this.ours && this.ws?.readyState === WebSocket.OPEN;
  }

  send(message: object): boolean {
    const ws = this.ws;
    const ours = this.ours;
    if (!ws || !ours || ws.readyState !== WebSocket.OPEN) return false;
    this.sending = this.sending.then(async () => ws.send(await ours.close(message))).catch(() => {});
    return true;
  }

  end() {
    this.ended = true;
    clearTimeout(this.timer);
    this.ws?.close();
  }

  private soon(ms: number) {
    if (this.ended || this.up) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.connect(), ms);
  }

  private async connect() {
    if (this.ended) return;
    const me = await kept();
    if (!me) return this.unpaired();
    this.state("connecting");
    let ws: WebSocket;
    try {
      ws = await opened();
    } catch (e) {
      this.state("away", (e as Error).message);
      this.wait = Math.min(this.wait * 2, 30_000);
      return this.soon(this.wait);
    }
    this.ws = ws;
    const read = reader(ws);
    try {
      const { ours, theirs } = await wayIn(ws, read, me.device, me.key);
      const first = await read.next();
      if (!first || !(first.data instanceof ArrayBuffer)) throw new Error("The Mac closed the door.");
      const ready = await theirs.open(first.data);
      if (ready.t !== "ready") throw new Error("The Mac said something unexpected.");
      read.stop();
      this.ours = ours;
      this.wait = 1000;
      this.state("connected");
      this.heard(ready);
      // From here on, one message at a time and in order, as they were sealed.
      let opening: Promise<unknown> = Promise.resolve();
      ws.onmessage = (event) => {
        if (!(event.data instanceof ArrayBuffer)) return ws.close();
        const data = event.data;
        opening = opening.then(async () => this.heard(await theirs.open(data))).catch(() => ws.close());
      };
      ws.onclose = () => {
        this.ours = null;
        if (this.ended) return;
        this.state("away");
        this.soon(this.wait);
      };
    } catch (e) {
      read.stop();
      ws.close();
      this.ours = null;
      if (e instanceof Unpaired) {
        await forget();
        return this.unpaired();
      }
      this.state("away", (e as Error).message);
      this.wait = Math.min(this.wait * 2, 30_000);
      this.soon(this.wait);
    }
  }
}
