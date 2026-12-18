# George on the phone: how the Mac and the Android app talk

The Mac thinks, the phone is eyes, hands, ears and mouth. The Android app takes
pictures of its screen, taps, types and records speech; George on the Mac transcribes,
asks the model what to do, and sends back commands. A request can be for the phone or
for the Mac.

## Connection

- WebSocket, `ws://<mac's address>:7430/phone`, over the same Wi-Fi or over Tailscale.
  The Mac listens on its own private addresses (10/8, 172.16/12, 192.168/16) on Wi-Fi and
  Ethernet, on its Tailscale address (100.64.0.0/10), and on 127.0.0.1, and only while a
  phone is paired or being paired.
- Anyone may be on the same Wi-Fi, so being there proves nothing, and nothing but the
  first three messages goes uncovered: see The way in.
- The Mac advertises itself on the local network as `_george._tcp` (Bonjour), port included.
  The phone tries, in turn: the address that worked last, the others it was told, and
  what it finds that way. Only the Mac that has the key gets any further.
- Every message is one JSON text frame with a `t` (type). Bytes are standard base64.
  Unknown types and fields are ignored. Frames are at most 8 MB.
- The phone connects and reconnects (1 s, doubling, at most 30 s; at once when the
  network comes back). WebSocket pings every 20 s. One connection per phone: a new one
  replaces the old.

## The way in

Both sides start from a key `K` they already share: the pairing code (its 16 characters as
ASCII) the first time, the phone's own key after that. `mac(K, text)` is HMAC-SHA256 over
the UTF-8 text. `A` and `B` are base64 strings of 32 random bytes, used as sent.

1. Phone: `{"t":"hello","v":2,"device":"<id>","nonce":"<A>"}`. To pair, `device` is `new`.
2. Mac: `{"t":"challenge","nonce":"<B>","proof":"<mac(K, 'mac:A:B')>"}`, or
   `{"t":"unpaired"}` / `{"t":"refused","why":"..."}` and it closes. The phone checks the
   proof and closes if it's wrong.
3. Phone: `{"t":"proof","proof":"<mac(K, 'phone:A:B')>"}`

These three are text frames. From here on every message, both ways, is sealed: one binary
frame holding the AES-256-GCM ciphertext of the JSON, its 16-byte tag at the end, with no
associated data. The Mac seals with the key `mac(K, 'mac-seals:A:B')`, the phone with
`mac(K, 'phone-seals:A:B')` (the 32 raw bytes). The 12-byte nonce is never sent: it's 4
zero bytes and then the number of messages sealed before in that direction, from 0, as 8
bytes, big-endian. A frame that doesn't open, or a text frame, ends the connection.

4. Mac: `{"t":"ready","mac":"Dana's MacBook Pro","hosts":["192.168.1.20","100.x.y.z"]}`.
   The phone keeps `hosts` for next time. Nothing else is accepted before this.

Proofs are compared in constant time. With K of 32 zero bytes, A = base64 of 32 bytes of
1 and B = base64 of 32 bytes of 2, the Mac's first sealed message `{"t":"ready"}` is, in hex:
`c02f7ea16704c4ac3d45f9c8e67c1ef6980d7b7a34a2bc85e46a490c9c`

## Pairing, once

1. The Mac shows a QR code of
   `george://pair?host=192.168.1.20,100.x.y.z&port=7430&code=ABCD2345EFGH6789`.
   `host` is one address or several, best first. The code is 16 characters of
   `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (80 bits: too many to try, even from a recording of
   the conversation), good for 5 minutes and one use. Typed by hand, case, spaces and
   dashes don't matter, O is 0, and I and L are 1.
2. The phone's camera app opens the link in George. The app shows which address it is
   about to pair with and asks the user to confirm. Typing the values by hand also works.
3. The way in, with the code as `K` and `device` `new`. In place of `ready`:
   phone `{"t":"pair","name":"Galaxy S23"}`, then
   Mac `{"t":"paired","device":"<id>","key":"<32 random bytes>"}`, and it closes.
4. The phone keeps `key` encrypted with a key from the Android Keystore, with backup off.

## What the user asks (phone to Mac)

- `{"t":"audio","id":"r1","wav":"...","target":"phone"}` speech: 16 kHz, mono, 16-bit WAV.
- `{"t":"say","id":"r1","text":"...","target":"phone"}` the same, typed.
- `target` is `phone` (work on this phone's screen) or `mac` (work on the Mac).
- Either may carry `chat`: the id of the chat it belongs to, or `new` for a fresh one. Without
  it, it goes on in the one this phone used last.
- `{"t":"stop"}` stop everything now. The phone also refuses any command still on its way.
- `{"t":"confirm_answer","id":"c1","yes":true}`
- `{"t":"touched"}` the user touched the screen while George was working on it.

## The chats (phone to Mac, and back)

They're kept on the Mac. The phone asks when it shows them, and doesn't keep them on disk.

- Phone: `{"t":"chats"}`. Mac:
  `{"t":"chats","list":[{"id":"...","title":"...","at":1797440000000,"busy":false,"last":"..."}]}`,
  newest first, at most 100. `last` is the start of the last thing said in it.
- Phone: `{"t":"chat","id":"..."}`. Mac: `{"t":"chat","id":"...","title":"...","busy":false,
  "messages":[{"id":"...","who":"user|george","text":"...","steps":3,"error":"..."}]}`, the last
  80, oldest first. `steps` is how many things were done for it. One that's gone comes back
  with `"gone":true`.
- Mac, for every request, as soon as it has a chat: `{"t":"in","id":"r1","chat":"...","title":"..."}`.

## Talking with no button held (phone to Mac, and back)

Only when the user has turned it on, on the phone. The phone cuts what its microphone hears
into utterances by loudness (as `ear.rs` does) and has the Mac write each one down with the
model on the Mac itself, never in the cloud.

- Phone: `{"t":"hear","id":"h1","wav":"...","awake":false,"speaking":false,"asking":false}`.
  `awake`: in a conversation, rather than waiting for "Hey George". `speaking`: the phone was
  saying an answer meanwhile, so this may be its own voice. `asking`: a `confirm` is on screen.
- Mac: `{"t":"made","id":"h1","as":"..."}`:
  `nothing` (not for George: forget it), `wake` (his name alone: listen on), `request` with
  `text`, `stop`, `bye` (back to waiting for the name), `yes` / `no` (only when `asking`), or
  `cannot` (this Mac has no model of its own to listen with).
- `hear` starts nothing on the Mac, and `made` nothing on the phone by itself. On `request`
  the phone, if it's still waiting for that `id`, sends the text as a `say` of its own, for
  whichever target is chosen. A spoken `yes` never answers a strict question.

## What the user asks at the Mac, for the phone (Mac to phone)

- Mac: `{"t":"begin","id":"b1","text":"..."}` someone at the Mac asked for `text` to be done
  on this phone. No command is accepted for it until the phone has said yes:
- Phone: `{"t":"begun","id":"b1","ok":true}`, or `{"t":"begun","id":"b1","ok":false,"why":"...","say":"..."}`
  with `why` one of `refused` (the user said no, or nothing), `locked`, `no_access`, `busy`
  (a request made on the phone is being worked on). `say` is for people, in the phone's language.
- While the phone waits for its user it says so at once, and the answer follows:
  `{"t":"begun","id":"b1","waiting":"allow"}` or `{"t":"begun","id":"b1","waiting":"unlock"}`.
  It waits at most 60 seconds. An app that says nothing within 5 is too old to know `begin`.
- After a yes, `b1` is a request like any other: commands carry it as `req`, `status` goes to the
  floating sign, `confirm` asks on the phone, and stop and touch work as ever.
- Mac: `{"t":"done","id":"b1"}` it's over, or was given up before it began. Nothing is shown or
  read out on the phone: the answer is at the Mac.
- A request made on the phone takes over from one begun at the Mac.

## What the Mac tells the phone

- `{"t":"heard","id":"r1","text":"..."}` the transcript.
- `{"t":"status","phase":"thinking|working|idle","text":"..."}` for the floating button.
- `{"t":"answer","id":"r1","text":"...","wav":"..."}` the reply. `wav` is there when the
  Mac has a voice for it; without it the phone speaks `text` itself.
- `{"t":"confirm","id":"c1","what":"...","strict":false,"ms":6000}` ask the user on
  screen, above whatever app is open. When `ms` runs out: not strict means yes, strict
  means no. The phone answers either way.
- `{"t":"newest","name":"0.5.0","code":6,"url":"https://github.com/..."}` the newest version of
  the Android app, from a file signed with the key George's releases are made with. If `code` is
  higher than the app's own, it tells its user, and opens `url` (only https, on github.com) in the
  browser when they press it. Android itself checks that the new one is signed by the same maker.
- `{"t":"unpaired"}` the phone forgets the key.

## George's web app (a browser, over Tailscale)

The same way in and the same messages, from a page in the phone's browser (see `web.rs`):

- The Mac serves the page (`pwa.html`) on 127.0.0.1:7431 only, and `tailscale serve` passes it
  on at `https://<the Mac's tailnet name>:7443/`, with `/phone` going to the socket on
  127.0.0.1:7430. Nothing of it is reachable from the local network or the internet.
- A socket from a browser is let in only from 127.0.0.1 (so through Tailscale), with that
  page's own address as its `Origin`, and with `Tailscale-User-Login` the login of the
  Mac's owner. The page is served on the same terms. Any other browser is turned away.
- To pair, the Mac shows a link `https://<name>:7443/#pair=<code>`: the code stays after the
  `#`, so it never goes out in a request. The key is kept in IndexedDB as a key the page
  can't read out.
- It has no hands on the phone: it answers every `do` with `no_access`, and every `begin`
  with `begun` `ok:false`. It asks only for work on the Mac (`target: "mac"`).
- Phone: `{"t":"follow","on":true}`: from then on the Mac sends `chats` again whenever the
  list changes, and `chat` for the one last asked for whenever it does, a few times a
  second at most. A message being worked on carries `doing`, what's being done right now.
- Mac: `{"t":"language","ui":"he"}` the language George's own interface is shown in (`en` or
  `he`), when the web app starts following and whenever it changes. The web app shows itself in it.
- Phone: `{"t":"watch","on":true,"width":720}`: about once a second the Mac sends
  `{"t":"frame","jpeg":"...","w":720,"h":450}`, a picture of its screen, or
  `{"t":"frame","error":"..."}` once when it can't (no permission, a password manager in
  front). `on:false` stops it; it stops by itself after ten minutes unless asked again.

## Commands (Mac to phone)

`{"t":"do","id":7,"cmd":"tap", ...}` and the phone answers
`{"t":"result","id":7,"ok":true, ...}` or `{"t":"result","id":7,"ok":false,"error":"...","say":"..."}`.
`error` is one of the codes below; `say` is for people. Commands run one at a time, in order.
`req`, when it's there, is the `id` of the request the command is for: one that isn't the
request now active is answered with `stopped`.

Points are in screen pixels, in the orientation the screen has now.

| cmd | fields | answer |
|---|---|---|
| `look` | `width` (picture no wider or taller than `width` x `width * 2.4`) | `jpeg`, `w`, `h` (picture), `screen_w`, `screen_h`, `app` (label), `package`, `focused` (name of the focused field), `keyboard` (is it up) |
| `tap` | `x`, `y`, `approved` | `label` (name of what was tapped, or of its nearest named parent), `role` |
| `long_tap` | `x`, `y`, `approved` | the same |
| `swipe` | `x1`, `y1`, `x2`, `y2`, `ms` | |
| `text` | `text` | typed into the focused field, after what's there; `clear: true` empties it first |
| `key` | `key`: `back`, `home`, `recents`, `enter`, `notifications`; `approved` | |
| `open` | `name` (an app by its label, in any language) or `url` | `app` |
| `apps` | | `apps`: the labels of installed apps |

Error codes: `locked` (the screen is off or locked), `secure` (the app forbids
pictures), `private` (a password manager or a bank is in front), `password` (the field
is a password field), `needs_yes` (see below), `touched`, `stopped`, `no_field`,
`not_found`, `no_access` (the accessibility service is off), `failed`.

## What the phone enforces by itself, whatever the Mac says

1. `tap`, `long_tap` and `key enter` on something that sends, pays, buys, transfers,
   publishes, deletes or uninstalls are refused with `needs_yes` and its `label`, unless
   `approved` is true. The Mac then sends `confirm`, and tries again with `approved`.
   `approved` counts only within 10 seconds of a yes the phone itself collected.
2. Nothing is typed into a password field, and no picture is taken while a password
   manager, a bank app or a lock screen is in front.
3. When the user touches the screen during work, the command in progress ends, `touched`
   is sent, and commands are refused with `touched` until a second has passed without one.
4. While George works there is a visible sign on screen, with a stop button that works
   without the Mac.
5. Commands are accepted only during a request the user started on this phone or
   allowed on it, and for at most 10 minutes after it.
6. A request begun at the Mac is allowed on the phone's own screen: once, or always for
   this Mac. "Always" is kept on the phone, can be turned off in its settings, and is
   forgotten on unpairing. It's off until the user presses it, and no message changes it.
