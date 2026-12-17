#!/usr/bin/env python3
"""A pretend Mac for trying the phone app: the Mac side of PHONE.md, standard library only.

    python3 tools/fake_mac.py                       # on this Mac only; prints a pairing link
    python3 tools/fake_mac.py --lan --port 17430    # on this Mac's Wi-Fi address too, for a real phone

The real George listens on 7430, so use another port while he's running. Nothing is advertised
on the network.

Typed lines go to the phone: JSON as it is (`{"t":"do","cmd":"look"}`; ids are filled in),
or a command and its fields (`tap x=500 y=900`). `/pair` makes a new code, `/unpair`,
`/drop` cuts the connection, `/wrong on` makes it fail to prove itself, `/clear {..}` sends a message unsealed,
`/again` sends the last sealed message a second time, `/hosts a,b` changes what `ready` says,
`/chats on` has it know of chats, as the Mac does now: a few to begin with, what's said here is
kept in them, and so are answers typed as `{"t":"answer","id":...}`. Without it it's an older Mac.
`/req on` has every command say which request it's for (`req`): the last one it heard.
With --json everything it says is one JSON object per line, which is what the tests read.
Pictures and recordings are shown by their size only, unless --keep FOLDER is given.
"""
import argparse
import base64
import ctypes
import ctypes.util
import hashlib
import hmac
import json
import os
import secrets
import socket
import struct
import sys
import threading
import time

BIGGEST = 8 * 1024 * 1024


class Closed(Exception):
    pass


class Socket:
    """The server side of one WebSocket."""

    def __init__(self, conn):
        self.conn = conn
        self.lock = threading.Lock()
        self.sealing = threading.Lock()
        self.last = b""
        head = b""
        while b"\r\n\r\n" not in head:
            more = conn.recv(4096)
            if not more or len(head) > 16384:
                raise Closed
            head += more
        lines = head.decode("latin-1").split("\r\n")
        self.path = lines[0].split(" ")[1]
        self.headers = {k.strip().lower(): v.strip() for k, _, v in (line.partition(":") for line in lines[1:]) if k}
        if self.path != "/phone" or "origin" in self.headers:
            conn.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n")
            raise Closed
        key = self.headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        accept = base64.b64encode(hashlib.sha1(key.encode()).digest()).decode()
        conn.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n" % accept).encode())

    def _exactly(self, n):
        out = bytearray()
        while len(out) < n:
            more = self.conn.recv(min(65536, n - len(out)))
            if not more:
                raise Closed
            out += more
        return bytes(out)

    def _frame(self, op, data):
        n = len(data)
        size = bytes([n]) if n < 126 else b"\x7e" + struct.pack(">H", n) if n < 65536 else b"\x7f" + struct.pack(">Q", n)
        with self.lock:
            self.conn.sendall(bytes([0x80 | op]) + size + data)

    def send(self, message):
        self._frame(1, json.dumps(message, ensure_ascii=False).encode())

    def seal(self, key, nonces):
        """From here on, only sealed messages."""
        self.ours, self.theirs = Seal(key, "mac", nonces), Seal(key, "phone", nonces)

    def tell(self, message):
        with self.sealing:
            self.last = self.ours.close(json.dumps(message, ensure_ascii=False).encode())
            self._frame(2, self.last)

    def opened(self):
        return json.loads(self.theirs.open(self._message(2)).decode())

    def hear(self):
        return json.loads(self._message(1).decode())

    def _message(self, kind):
        whole = b""
        while True:
            a, b = self._exactly(2)
            n = b & 127
            if n == 126:
                n = struct.unpack(">H", self._exactly(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._exactly(8))[0]
            if not b & 128 or n + len(whole) > BIGGEST:
                raise Closed
            mask = self._exactly(4)
            data = self._exactly(n)
            data = (int.from_bytes(data, "big") ^ int.from_bytes((mask * (n // 4 + 1))[:n], "big")).to_bytes(n, "big") if n else b""
            op = a & 15
            if op == 8:
                raise Closed
            if op == 9:
                self._frame(10, data)
            elif op == 0 or op == kind:
                whole += data
                if a & 128:
                    return whole
            else:
                raise Closed

    def close(self):
        try:
            self._frame(8, struct.pack(">H", 1000))
        except OSError:
            pass
        self.conn.close()


def mac(key, text):
    return hmac.new(key, text.encode(), hashlib.sha256).digest()


def proof(key, text):
    return base64.b64encode(mac(key, text)).decode()


def gcm(seal, key, nonce, data):
    """AES-256-GCM, which Python leaves out: from macOS itself, or the cryptography package."""
    try:
        do = ctypes.CDLL("/usr/lib/system/libcommonCrypto.dylib")["CCCryptorGCMOneshotEncrypt" if seal else "CCCryptorGCMOneshotDecrypt"]
    except (OSError, AttributeError):
        from cryptography.exceptions import InvalidTag
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        try:
            return AESGCM(key).encrypt(nonce, data, None) if seal else AESGCM(key).decrypt(nonce, data, None)
        except InvalidTag:
            raise Closed
    size, text = ctypes.c_size_t, ctypes.c_char_p
    do.argtypes = [ctypes.c_uint32, text, size, text, size, text, size, text, size, ctypes.c_void_p, ctypes.c_void_p, size]
    if not seal:
        if len(data) < 16:
            raise Closed
        data, tag = data[:-16], data[-16:]
    out, end = ctypes.create_string_buffer(len(data) + 1), ctypes.create_string_buffer(b"" if seal else tag, 16)
    if do(0, key, 32, nonce, 12, b"", 0, data, len(data), out, end, 16) != 0:
        raise Closed
    return out.raw[:-1] + (end.raw if seal else b"")


class Seal:
    """What goes one way over one connection."""

    def __init__(self, key, who, nonces):
        self.key, self.count = mac(key, "%s-seals:%s" % (who, nonces)), 0

    def _next(self):
        self.count += 1
        return struct.pack(">IQ", 0, self.count - 1)

    def close(self, data):
        return gcm(True, self.key, self._next(), data)

    def open(self, data):
        return gcm(False, self.key, self._next(), data)


LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"


class Mac:
    def __init__(self, say, name="Fake Mac", keep=None):
        self.say = say
        self.hosts = []
        self.name = name
        self.keep = keep
        self.phones = {}
        self.code = None
        self.until = 0
        self.link = None
        self.wrong = False
        self.next = 1
        self.last = None
        self.req = False
        self.chats = None
        self.used = None
        self.places = {}

    def invite(self):
        self.code = "".join(secrets.choice(LETTERS) for _ in range(16))
        self.until = time.time() + 300
        return self.code

    def greet(self, conn):
        conn.settimeout(20)
        ws = None
        try:
            ws = Socket(conn)
            first = ws.hear()
            if first["t"] != "hello" or first.get("v") != 2:
                ws.send({"t": "refused", "why": "The two sides don't match."})
                self.say({"event": "refused"})
                return ws.close()
            new = first["device"] == "new"
            if new:
                key = self.code.encode() if self.code and time.time() < self.until else None
            else:
                key = self.phones.get(first["device"])
            if key is None:
                ws.send({"t": "refused", "why": "That code was used, or it has expired."} if new else {"t": "unpaired"})
                self.say({"event": "refused" if new else "unknown"})
                return ws.close()
            nonces = first["nonce"] + ":" + base64.b64encode(os.urandom(32)).decode()
            ws.send({"t": "challenge", "nonce": nonces.split(":")[1], "proof": proof(os.urandom(32) if self.wrong else key, "mac:" + nonces)})
            answer = ws.hear()
            if not hmac.compare_digest(answer.get("proof", ""), proof(key, "phone:" + nonces)):
                self.say({"event": "bad_proof"})
                return ws.close()
            ws.seal(key, nonces)
            if new:
                self.pair(ws, ws.opened())
                return ws.close()
            ws.tell({"t": "ready", "mac": self.name, "hosts": self.hosts})
            old, self.link = self.link, ws
            if old:
                old.close()
            self.say({"event": "ready", "host": ws.headers.get("host")})
            conn.settimeout(None)
            while True:
                self.heard(ws.opened())
        except (Closed, OSError, KeyError, ValueError):
            pass
        finally:
            conn.close()
            if ws is not None and self.link is ws:
                self.link = None
                self.say({"event": "gone"})

    def pair(self, ws, asked):
        self.code = None
        device, key = secrets.token_hex(8), os.urandom(32)
        self.phones[device] = key
        ws.tell({"t": "paired", "device": device, "key": base64.b64encode(key).decode()})
        self.say({"event": "paired", "name": asked.get("name")})

    def heard(self, message):
        if message.get("t") in ("say", "audio"):
            self.last = message.get("id")
        if self.chats is not None:
            self.keeps(message)
        for field, end in (("jpeg", "jpg"), ("wav", "wav")):
            if field in message:
                data = base64.b64decode(message[field])
                if self.keep:
                    with open(os.path.join(self.keep, "%d.%s" % (time.time() * 1000, end)), "wb") as f:
                        f.write(data)
                message[field] = "%d bytes" % len(data)
        self.say({"event": "heard", "message": message})

    def known(self):
        """Some chats to look at."""
        now, hour = time.time() * 1000, 3600 * 1000
        def chat(title, ago, *said):
            return {"title": title, "at": int(now - ago * hour), "busy": False, "messages": [{"id": "m%d" % i, **m} for i, m in enumerate(said)]}
        me, him = lambda text: {"who": "user", "text": text, "steps": 0}, lambda text, steps=0: {"who": "george", "text": text, "steps": steps}
        self.chats = {
            "c1": chat("הודעה לדנה", 0.3, me("תכתוב לדנה בוואטסאפ שאני בדרך"), him("כתבתי לדנה שהגעה בעוד עשר דקות.", 4)),
            "c2": chat("Yesterday’s presentation", 3, me("Find yesterday’s presentation"), him("It’s in Downloads: Plans for spring.key. Shall I open it?", 2)),
            "c3": chat("רשימת קניות", 26, me("מה חסר ברשימה?"), him("חלב, ביצים ולחם.", 1)),
            "c4": chat("Dentist", 80, me("When is the dentist?"), him("On Tuesday at 10:30.", 1)),
            "c5": chat("טיסה לרומא", 24 * 20, me("כמה עולה טיסה לרומא בפסח?"), {"who": "george", "text": "", "steps": 3, "error": "The model stopped answering."}),
        }

    def keeps(self, message):
        kind, id = message.get("t"), message.get("id")
        if kind == "chats":
            rows = sorted(({"id": k, "title": c["title"], "at": c["at"], "busy": c["busy"], "last": next((m["text"] for m in reversed(c["messages"]) if m["text"]), "")[:140]} for k, c in self.chats.items()), key=lambda r: -r["at"])
            self.send({"t": "chats", "list": rows})
        elif kind == "chat":
            chat = self.chats.get(id)
            self.send({"t": "chat", "id": id, "title": chat["title"], "busy": chat["busy"], "messages": chat["messages"][-80:]} if chat else {"t": "chat", "id": id, "gone": True})
        elif kind in ("say", "audio"):
            text, wanted = message.get("text", "(spoken)"), message.get("chat")
            place = wanted if wanted in self.chats else secrets.token_hex(4) if wanted == "new" or not self.used else self.used
            self.used = self.places[id] = place
            chat = self.chats.setdefault(place, {"title": text[:40], "at": 0, "busy": False, "messages": []})
            chat.update(at=int(time.time() * 1000), busy=True)
            chat["messages"].append({"id": "u" + id, "who": "user", "text": text, "steps": 0})
            self.send({"t": "in", "id": id, "chat": place, "title": chat["title"]})

    def send(self, message):
        if self.chats is not None and message.get("t") == "answer" and message.get("id") in self.places:
            chat = self.chats[self.places[message["id"]]]
            chat.update(at=int(time.time() * 1000), busy=False)
            chat["messages"].append({"id": "a" + message["id"], "who": "george", "text": message.get("text", ""), "steps": 2})
        if message.get("t", "do") == "do":
            message.setdefault("t", "do")
            message.setdefault("id", self.next)
            if self.req and self.last:
                message.setdefault("req", self.last)
            self.next += 1
        if self.link is None:
            return self.say({"event": "not_connected"})
        self.link.tell(message)


def lan_address():
    """This Mac's own address on the local network. Nothing is sent to find it out."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        probe.connect(("192.0.2.1", 9))
        host = probe.getsockname()[0]
    a, b = (int(n) for n in host.split(".")[:2])
    if a == 10 or (a, b) == (192, 168) or (a == 172 and 16 <= b < 32):
        return host
    sys.exit("this Mac isn't on a private network")


def value(text):
    try:
        return json.loads(text)
    except ValueError:
        return text


def main():
    options = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    options.add_argument("--lan", action="store_true", help="listen on this Mac's private address too, where others on the network can reach it")
    options.add_argument("--link-host", help="what the pairing link says instead, such as 10.0.2.2 for an emulator")
    options.add_argument("--port", type=int, default=7430)
    options.add_argument("--json", action="store_true")
    options.add_argument("--keep")
    chosen = options.parse_args()
    lock = threading.Lock()

    def say(what):
        with lock:
            print(json.dumps(what, ensure_ascii=False) if chosen.json else "  ".join("%s" % (v if isinstance(v, str) else json.dumps(v, ensure_ascii=False)) for v in what.values()), flush=True)

    mac = Mac(say, keep=chosen.keep)
    hosts, port = ([lan_address()] if chosen.lan else []) + ["127.0.0.1"], chosen.port

    def listen(server):
        while True:
            conn, _ = server.accept()
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            threading.Thread(target=mac.greet, args=(conn,), daemon=True).start()

    for host in hosts:
        server = socket.socket()
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((host, port))
        server.listen(8)
        port = server.getsockname()[1]
        threading.Thread(target=listen, args=(server,), daemon=True).start()
    if chosen.link_host:
        hosts = chosen.link_host.split(",")
    mac.hosts = hosts

    def invite():
        code = mac.invite()
        say({"event": "code", "link": "george://pair?host=%s&port=%d&code=%s" % (",".join(hosts), port, code)})

    invite()
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        if line == "/pair":
            invite()
        elif line == "/unpair":
            mac.send({"t": "unpaired"})
            mac.phones.clear()
        elif line == "/forget":
            mac.phones.clear()
        elif line == "/drop":
            if mac.link:
                mac.link.conn.shutdown(socket.SHUT_RDWR)
        elif line.startswith("/hosts "):
            mac.hosts = line[7:].split(",")
            say({"event": "hosts"})
        elif line.startswith("/clear ") and mac.link:
            mac.link.send(json.loads(line[7:]))
        elif line == "/again" and mac.link:
            mac.link._frame(2, mac.link.last)
        elif line.startswith("/wrong"):
            mac.wrong = line.endswith("on")
            say({"event": "wrong", "on": mac.wrong})
        elif line.startswith("/chats"):
            mac.known() if line.endswith("on") else setattr(mac, "chats", {} if line.endswith("none") else None)
            say({"event": "chats"})
        elif line.startswith("/lose "):
            mac.chats.pop(line[6:], None)
            say({"event": "lost"})
        elif line.startswith("/busy "):
            mac.chats[line[6:]]["busy"] = not mac.chats[line[6:]]["busy"]
            say({"event": "busy"})
        elif line.startswith("/req"):
            mac.req = line.endswith("on")
            say({"event": "req", "on": mac.req})
        elif line.startswith("{"):
            message = value(line)
            if isinstance(message, dict):
                mac.send(message)
            else:
                say({"event": "not_json"})
        else:
            cmd, *fields = line.split(" ")
            mac.send({"cmd": cmd, **{k: value(v) for k, _, v in (f.partition("=") for f in fields)}})


if __name__ == "__main__":
    main()
