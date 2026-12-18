// The phone's microphone, in the browser. It hears in two ways: while the talk button is
// down, all of it; and with "Hey George" on, it cuts what it hears into utterances by how
// loud they are, as ear.rs does on the Mac. Either way the sound goes to the Mac, which
// writes it down with its own model. Nothing is written down here.

const RATE = 16_000;

/** Samples at 16 kHz, mono, as a WAV file in base64. */
export function wav(samples: Float32Array): string {
  const data = new DataView(new ArrayBuffer(44 + samples.length * 2));
  const text = (at: number, s: string) => [...s].forEach((c, i) => data.setUint8(at + i, c.charCodeAt(0)));
  text(0, "RIFF");
  data.setUint32(4, 36 + samples.length * 2, true);
  text(8, "WAVE");
  text(12, "fmt ");
  data.setUint32(16, 16, true);
  data.setUint16(20, 1, true);
  data.setUint16(22, 1, true);
  data.setUint32(24, RATE, true);
  data.setUint32(28, RATE * 2, true);
  data.setUint16(32, 2, true);
  data.setUint16(34, 16, true);
  text(36, "data");
  data.setUint32(40, samples.length * 2, true);
  for (let i = 0; i < samples.length; i++) data.setInt16(44 + i * 2, Math.max(-1, Math.min(1, samples[i])) * 0x7fff, true);
  const bytes = new Uint8Array(data.buffer);
  let s = "";
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

/** From the microphone's rate down to 16 kHz, averaging what falls between. */
function down(input: Float32Array, from: number): Float32Array {
  if (from === RATE) return input.slice();
  const step = from / RATE;
  const out = new Float32Array(Math.floor(input.length / step));
  for (let i = 0; i < out.length; i++) {
    const a = Math.floor(i * step);
    const b = Math.min(input.length, Math.floor((i + 1) * step));
    let sum = 0;
    for (let j = a; j < b; j++) sum += input[j];
    out[i] = sum / Math.max(1, b - a);
  }
  return out;
}

const join = (parts: Float32Array[]) => {
  const out = new Float32Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
};

export interface Ear {
  /** Everything until `finish`, for the talk button. */
  hold(): void;
  finish(): Float32Array | null;
  cancel(): void;
  /** Cut what's heard into utterances, and hand each one over. */
  handsFree(on: boolean): void;
  /** How loud it is now, 0 to 1, for showing it. */
  level(): number;
  /** Something is being said now: held, or an utterance under way with no key held. */
  recording(): boolean;
  /** Whether the microphone still hears. The phone can take it away, for one. */
  alive(): boolean;
  /** Say a WAV (base64) through the same sound as the microphone's: on an iPhone, playing
   *  any other way turns the microphone off. Ends when it's been said, or stopped. */
  play(wavBase64: string): Promise<void>;
  stopPlaying(): void;
  /** Quieter while someone talks over it, and back. */
  duck(on: boolean): void;
  /** A short rising chime: he heard his name. In the same sound as the rest, for the same
   *  reason as `play`. */
  chime(): void;
  close(): void;
}

/** Open the microphone. `utterance` gets each thing said, in hands-free listening. */
export async function openEar(utterance: (samples: Float32Array) => void, speechBegins?: () => void): Promise<Ear> {
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 },
  });
  const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
  const ctx = new AudioCtx();
  if (ctx.state === "suspended") await ctx.resume();
  const source = ctx.createMediaStreamSource(stream);
  // Old, but it works everywhere the newer way doesn't, Safari on iPhone included.
  const tap = ctx.createScriptProcessor(4096, 1, 1);
  const mute = ctx.createGain();
  mute.gain.value = 0;
  source.connect(tap);
  tap.connect(mute);
  mute.connect(ctx.destination);

  let holding: Float32Array[] | null = null;
  let free = false;
  let loud = 0;
  // Utterances: a little from before it began, what's said, and where it stands.
  let floor = 0.004;
  const before: Float32Array[] = [];
  let saying: Float32Array[] | null = null;
  let quietFor = 0;
  let loudFor = 0;
  const chunkMs = (n: number) => (n / RATE) * 1000;

  tap.onaudioprocess = (event) => {
    const samples = down(event.inputBuffer.getChannelData(0), ctx.sampleRate);
    let sum = 0;
    for (let i = 0; i < samples.length; i++) sum += samples[i] * samples[i];
    const rms = Math.sqrt(sum / Math.max(1, samples.length));
    loud = Math.min(1, rms * 12);
    if (holding) holding.push(samples);
    if (!free) return;
    const ms = chunkMs(samples.length);
    const threshold = Math.max(floor * 3.2, 0.012);
    const speech = rms > threshold;
    if (!saying) {
      // The room's own noise, followed slowly.
      if (!speech) floor = floor * 0.95 + rms * 0.05;
      before.push(samples);
      while (before.length > 2) before.shift();
      loudFor = speech ? loudFor + ms : 0;
      if (loudFor >= 120) {
        saying = [...before];
        quietFor = 0;
        speechBegins?.();
      }
      return;
    }
    saying.push(samples);
    quietFor = speech ? 0 : quietFor + ms;
    const length = chunkMs(saying.reduce((n, p) => n + p.length, 0));
    if (quietFor >= 750 || length >= 15_000) {
      const said = join(saying);
      saying = null;
      loudFor = 0;
      before.length = 0;
      if (length - quietFor >= 350) utterance(said);
    }
  };

  const track = stream.getAudioTracks()[0];
  // What's being said, and how loud.
  const voice = ctx.createGain();
  voice.connect(ctx.destination);
  let playing: { source: AudioBufferSourceNode; done: () => void } | null = null;
  const stopPlaying = () => {
    const now = playing;
    playing = null;
    if (!now) return;
    try {
      now.source.stop();
    } catch {
      /* it had ended */
    }
    now.done();
  };

  return {
    alive: () => track.readyState === "live" && !track.muted && ctx.state === "running",
    play: async (b64) => {
      stopPlaying();
      if (ctx.state !== "running") await ctx.resume().catch(() => {});
      const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
      const buffer = await ctx.decodeAudioData(bytes.buffer.slice(0) as ArrayBuffer);
      voice.gain.value = 1;
      return new Promise<void>((done) => {
        const source = ctx.createBufferSource();
        source.buffer = buffer;
        source.connect(voice);
        const mine = { source, done };
        source.onended = () => {
          if (playing === mine) playing = null;
          done();
        };
        playing = mine;
        source.start();
      });
    },
    stopPlaying,
    duck: (on) => voice.gain.setTargetAtTime(on ? 0.15 : 1, ctx.currentTime, 0.05),
    chime: () => {
      const now = ctx.currentTime;
      [
        [880, 0],
        [1318.5, 0.09],
      ].forEach(([freq, at]) => {
        const tone = ctx.createOscillator();
        const gain = ctx.createGain();
        tone.frequency.value = freq;
        gain.gain.setValueAtTime(0.0001, now + at);
        gain.gain.exponentialRampToValueAtTime(0.18, now + at + 0.015);
        gain.gain.exponentialRampToValueAtTime(0.0001, now + at + 0.32);
        tone.connect(gain).connect(ctx.destination);
        tone.start(now + at);
        tone.stop(now + at + 0.35);
      });
    },
    recording: () => holding !== null || saying !== null,
    hold: () => void (holding = []),
    finish: () => {
      const got = holding;
      holding = null;
      return got && got.length ? join(got) : null;
    },
    cancel: () => void (holding = null),
    handsFree: (on) => {
      free = on;
      saying = null;
      before.length = 0;
    },
    level: () => loud,
    close: () => {
      tap.disconnect();
      source.disconnect();
      stream.getTracks().forEach((t) => t.stop());
      void ctx.close();
    },
  };
}
