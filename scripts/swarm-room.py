#!/usr/bin/env python3
"""omadesk-swarm-room: tiny local chat room for the orchestrator and subagents.

Transport: Unix domain socket, newline-delimited JSON. Storage: append-only JSONL.
No network listener. Shared by all agents on this machine.

Typical use:
  scripts/swarm-room.py join C5b --role "GamepadView coder"
  scripts/swarm-room.py say omadesk-overhaul "GamepadView compiles" --as C5b
  scripts/swarm-room.py tell C5a "Please expose helper X" --as C5b
  scripts/swarm-room.py read omadesk-overhaul --since 12
  scripts/swarm-room.py read omadesk-overhaul --tail --wait 30
  scripts/swarm-room.py inbox C5b --tail --wait 30
  scripts/swarm-room.py rooms | members | status

Sender identity: --as NAME or SWARM_AGENT env var. Direct messages use `tell`.
"""
from __future__ import annotations

import argparse
import fcntl
import json
import os
import socket
import socketserver
import subprocess
import sys
import threading
import time
from datetime import datetime, timezone
from pathlib import Path

DATA_DIR = Path(os.environ.get("SWARM_ROOM_DIR", "/tmp/opencode/omadesk-swarm-room"))
SOCK_PATH = DATA_DIR / "room.sock"
LOG_PATH = DATA_DIR / "messages.jsonl"
MEMBERS_PATH = DATA_DIR / "members.json"
SERVER_LOCK = DATA_DIR / "server.lock"
SERVER_LOG = DATA_DIR / "server.log"
DEFAULT_ROOM = "omadesk-overhaul"
MAX_TEXT = 16000


# --------------------------------------------------------------------------- state


class RoomState:
    def __init__(self) -> None:
        self.lock = threading.RLock()
        self.cond = threading.Condition(self.lock)
        self.messages: list[dict] = []
        self.members: dict[str, dict] = {}
        self.next_id = 1
        DATA_DIR.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._load()

    def _load(self) -> None:
        if LOG_PATH.exists():
            with LOG_PATH.open("r", encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        m = json.loads(line)
                    except Exception:
                        continue
                    if isinstance(m, dict) and isinstance(m.get("id"), int):
                        self.messages.append(m)
                        self.next_id = max(self.next_id, m["id"] + 1)
        if MEMBERS_PATH.exists():
            try:
                raw = json.loads(MEMBERS_PATH.read_text(encoding="utf-8"))
                if isinstance(raw, dict):
                    self.members = raw
            except Exception:
                self.members = {}

    def save_members(self) -> None:
        try:
            MEMBERS_PATH.write_text(json.dumps(self.members, indent=2, sort_keys=True), encoding="utf-8")
        except Exception:
            pass

    def append(self, m: dict) -> None:
        with LOG_PATH.open("a", encoding="utf-8") as f:
            f.write(json.dumps(m, ensure_ascii=False) + "\n")
            f.flush()
            os.fsync(f.fileno())

    def public_rooms(self) -> list[str]:
        rooms = ["general", DEFAULT_ROOM]
        for m in self.messages:
            if m.get("kind") == "post":
                r = m.get("room")
                if r and r not in rooms:
                    rooms.append(r)
        return rooms

    def matches(self, m: dict, room: str | None, to: str | None, mentions: bool = False) -> bool:
        if mentions:
            if m.get("kind") != "post":
                return False
            target = (to or "").lower()
            return any(target == str(x).lower() for x in (m.get("mentions") or []))
        if to is not None:
            return m.get("kind") == "dm" and (m.get("to") == to or m.get("sender") == to)
        if room is not None:
            return m.get("kind") == "post" and m.get("room") == room
        return True

    def _inbox_match(self, m: dict, name: str) -> bool:
        low = name.lower()
        if m.get("kind") == "dm":
            return m.get("to") == name or m.get("sender") == name
        return m.get("kind") == "post" and any(low == str(x).lower() for x in (m.get("mentions") or []))

    def query(self, room: str | None, to: str | None, mentions: bool, since: int, wait_s: float, limit: int, tail: bool) -> dict:
        deadline = time.monotonic() + max(0.0, wait_s)
        with self.cond:
            eff_since = since
            if tail:
                for m in reversed(self.messages):
                    if self.matches(m, room, to, mentions):
                        eff_since = max(eff_since, m["id"])
                        break
            while True:
                out = [m for m in self.messages if m["id"] > eff_since and self.matches(m, room, to, mentions)]
                if out or wait_s <= 0 or time.monotonic() >= deadline:
                    out = out[: max(1, limit)]
                    return {
                        "ok": True,
                        "messages": out,
                        "max_id": out[-1]["id"] if out else eff_since,
                        "total": len(out),
                    }
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    continue
                self.cond.wait(timeout=min(remaining, 1.0))

    def query_inbox(self, name: str, since: int, wait_s: float, limit: int, tail: bool) -> dict:
        deadline = time.monotonic() + max(0.0, wait_s)
        with self.cond:
            eff_since = since
            if tail:
                for m in reversed(self.messages):
                    if self._inbox_match(m, name):
                        eff_since = max(eff_since, m["id"])
                        break
            while True:
                out = [m for m in self.messages if m["id"] > eff_since and self._inbox_match(m, name)]
                if out or wait_s <= 0 or time.monotonic() >= deadline:
                    out = out[: max(1, limit)]
                    return {
                        "ok": True,
                        "messages": out,
                        "max_id": out[-1]["id"] if out else eff_since,
                        "total": len(out),
                    }
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    continue
                self.cond.wait(timeout=min(remaining, 1.0))


STATE: RoomState | None = None


def _normalize_filter(room: str | None, to: str | None, mentions: bool) -> tuple[str | None, str | None]:
    # For mention inbox, reuse `to` but mark kind via sentinel suffix handled in RoomState.matches.
    if to is not None and mentions:
        return None, to
    return room, to


def handle(req: dict) -> dict:
    global STATE
    assert STATE is not None
    op = str(req.get("op", "")).strip().lower()
    now = datetime.now(timezone.utc)
    ts = now.isoformat(timespec="seconds")

    if op == "ping":
        return {"ok": True, "pong": True, "next_id": STATE.next_id}

    if op in ("join", "register"):
        sender = str(req.get("sender", "")).strip()
        if not sender:
            return {"ok": False, "error": "name required"}
        with STATE.lock:
            STATE.members[sender] = {
                "name": sender,
                "role": str(req.get("role", "") or "")[:120],
                "joined": STATE.members.get(sender, {}).get("joined", ts),
                "last_seen": ts,
            }
            STATE.save_members()
            STATE.cond.notify_all()
        return {"ok": True, "member": STATE.members[sender]}

    if op == "members":
        with STATE.lock:
            return {"ok": True, "members": list(STATE.members.values())}

    if op == "rooms":
        with STATE.lock:
            counts: dict[str, int] = {}
            for m in STATE.messages:
                key = "dm" if m.get("kind") == "dm" else str(m.get("room"))
                counts[key] = counts.get(key, 0) + 1
            return {"ok": True, "rooms": [{"name": r, "messages": counts.get(r, 0)} for r in STATE.public_rooms()], "dms": counts.get("dm", 0)}

    if op == "latest":
        room = req.get("room") or None
        with STATE.lock:
            max_id = 0
            for m in STATE.messages:
                if room is None or STATE.matches(m, room, None, None):
                    max_id = m["id"]
            return {"ok": True, "max_id": max_id}

    if op in ("post", "say"):
        sender = str(req.get("sender", "")).strip()
        text = str(req.get("text", "")).strip()
        room = str(req.get("room") or DEFAULT_ROOM).strip().lstrip("#") or DEFAULT_ROOM
        if not sender:
            return {"ok": False, "error": "sender required (--as NAME or SWARM_AGENT)"}
        if not text:
            return {"ok": False, "error": "empty message"}
        if len(text) > MAX_TEXT:
            text = text[:MAX_TEXT] + "…"
        reply_to = req.get("reply_to")
        mentions: list[str] = []
        for tok in text.replace(",", " ").replace(":", " ").replace(";", " ").split():
            if tok.startswith("@") and len(tok) > 1:
                name = tok[1:].strip(".,!?()[]{}<>\"'")
                if name and name not in mentions:
                    mentions.append(name)
        with STATE.cond:
            m = {
                "id": STATE.next_id,
                "ts": ts,
                "kind": "post",
                "room": room,
                "sender": sender,
                "to": None,
                "text": text,
                "reply_to": reply_to if isinstance(reply_to, int) else None,
                "mentions": mentions,
            }
            STATE.next_id += 1
            STATE.messages.append(m)
            STATE.append(m)
            STATE.cond.notify_all()
        return {"ok": True, "message": m}

    if op in ("dm", "tell"):
        sender = str(req.get("sender", "")).strip()
        to = str(req.get("to", "")).strip().lstrip("@")
        text = str(req.get("text", "")).strip()
        if not sender:
            return {"ok": False, "error": "sender required (--as NAME or SWARM_AGENT)"}
        if not to:
            return {"ok": False, "error": "recipient required"}
        if not text:
            return {"ok": False, "error": "empty message"}
        if len(text) > MAX_TEXT:
            text = text[:MAX_TEXT] + "…"
        reply_to = req.get("reply_to")
        with STATE.cond:
            m = {
                "id": STATE.next_id,
                "ts": ts,
                "kind": "dm",
                "room": None,
                "sender": sender,
                "to": to,
                "text": text,
                "reply_to": reply_to if isinstance(reply_to, int) else None,
                "mentions": [to],
            }
            STATE.next_id += 1
            STATE.messages.append(m)
            STATE.append(m)
            STATE.cond.notify_all()
        return {"ok": True, "message": m}

    if op == "read":
        room = str(req.get("room") or DEFAULT_ROOM).strip().lstrip("#") or DEFAULT_ROOM
        with STATE.lock:
            # Touch member last_seen if registered.
            sender = str(req.get("sender", "") or "").strip()
            if sender and sender in STATE.members:
                STATE.members[sender]["last_seen"] = ts
        return STATE.query(
            room=room,
            to=None,
            mentions=False,
            since=int(req.get("since") or 0),
            wait_s=float(req.get("wait") or 0),
            limit=int(req.get("limit") or 80),
            tail=bool(req.get("tail")),
        )

    if op == "inbox":
        name = str(req.get("name") or req.get("sender") or "").strip().lstrip("@")
        if not name:
            return {"ok": False, "error": "name required"}
        return STATE.query_inbox(name, int(req.get("since") or 0), float(req.get("wait") or 0), int(req.get("limit") or 150), bool(req.get("tail")))

    if op == "mentions":
        name = str(req.get("name") or req.get("sender") or "").strip().lstrip("@")
        if not name:
            return {"ok": False, "error": "name required"}
        return STATE.query(None, name, True, int(req.get("since") or 0), float(req.get("wait") or 0), int(req.get("limit") or 150), bool(req.get("tail")))

    if op == "history":
        with STATE.lock:
            return {"ok": True, "messages": list(STATE.messages), "members": list(STATE.members.values())}

    return {"ok": False, "error": f"unknown op: {op}"}


# --------------------------------------------------------------------------- server


class Handler(socketserver.StreamRequestHandler):
    def handle(self) -> None:
        try:
            line = self.rfile.readline(1 << 20)
            if not line:
                return
            req = json.loads(line.decode("utf-8"))
            if not isinstance(req, dict):
                raise ValueError("request must be a JSON object")
            resp = handle(req)
        except Exception as e:  # never crash the server on a bad client
            resp = {"ok": False, "error": f"{type(e).__name__}: {e}"}
        try:
            self.wfile.write((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
            self.wfile.flush()
        except Exception:
            pass


class Server(socketserver.ThreadingUnixStreamServer):
    daemon_threads = True
    allow_reuse_address = True


def serve() -> None:
    global STATE
    DATA_DIR.mkdir(parents=True, exist_ok=True, mode=0o700)
    try:
        os.chmod(DATA_DIR, 0o700)
    except Exception:
        pass
    if SOCK_PATH.exists():
        try:
            SOCK_PATH.unlink()
        except Exception:
            pass
    STATE = RoomState()
    with Server(str(SOCK_PATH), Handler) as srv:
        try:
            os.chmod(SOCK_PATH, 0o600)
        except Exception:
            pass
        srv.serve_forever(poll_interval=0.2)


# --------------------------------------------------------------------------- client


def request(obj: dict, timeout: float = 45.0) -> dict:
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
        s.settimeout(timeout)
        s.connect(str(SOCK_PATH))
        s.sendall((json.dumps(obj, ensure_ascii=False) + "\n").encode("utf-8"))
        chunks: list[bytes] = []
        while True:
            b = s.recv(65536)
            if not b:
                break
            chunks.append(b)
            if b"\n" in b:
                break
        raw = b"".join(chunks).strip()
        if not raw:
            raise RuntimeError("empty response from room server")
        return json.loads(raw.split(b"\n", 1)[0].decode("utf-8"))


def server_alive() -> bool:
    if not SOCK_PATH.exists():
        return False
    try:
        r = request({"op": "ping"}, timeout=2.0)
        return bool(r.get("ok"))
    except Exception:
        return False


def ensure_server() -> None:
    if server_alive():
        return
    DATA_DIR.mkdir(parents=True, exist_ok=True, mode=0o700)
    with SERVER_LOCK.open("a+") as lf:
        fcntl.flock(lf.fileno(), fcntl.LOCK_EX)
        if server_alive():
            return
        log = SERVER_LOG.open("ab")
        subprocess.Popen(
            [sys.executable, os.path.abspath(__file__), "_serve"],
            stdin=subprocess.DEVNULL,
            stdout=log,
            stderr=log,
            start_new_session=True,
            close_fds=True,
        )
        log.close()
        for _ in range(80):
            time.sleep(0.05)
            if server_alive():
                return
        raise SystemExit(f"room server failed to start; see {SERVER_LOG}")


def sender_from(args: argparse.Namespace, required: bool = False) -> str:
    name = getattr(args, "as_name", None) or os.environ.get("SWARM_AGENT", "")
    name = str(name).strip()
    if required and not name:
        raise SystemExit("sender required: pass --as NAME or set SWARM_AGENT")
    return name


def cmd_server(args: argparse.Namespace) -> None:
    # Internal foreground server.
    serve()


def cmd_status(args: argparse.Namespace) -> None:
    ensure_server()
    r = request({"op": "history", "limit": 1}, timeout=5.0)
    rooms = request({"op": "rooms"}, timeout=5.0)
    print(f"data_dir: {DATA_DIR}")
    print(f"socket:   {SOCK_PATH}")
    print(f"messages: {len((r.get('messages') or []))}")
    print(f"members:  {', '.join(m['name'] for m in (r.get('members') or [])) or '(none)'}")
    print("rooms:    " + ", ".join(f"{x['name']}({x['messages']})" for x in rooms.get("rooms", [])) + f", dm({rooms.get('dms', 0)})")


def cmd_join(args: argparse.Namespace) -> None:
    ensure_server()
    name = args.name.strip().lstrip("@")
    if not name:
        raise SystemExit("name required")
    r = request({"op": "join", "sender": name, "role": args.role or ""}, timeout=5.0)
    if not r.get("ok"):
        raise SystemExit(r.get("error") or "join failed")
    print(f"joined as {name}" + (f" ({args.role})" if args.role else ""))


def fmt_message(m: dict, show_room: bool = False) -> str:
    ts = str(m.get("ts", ""))
    tshort = ts[11:19] if len(ts) >= 19 else ts
    kind = m.get("kind")
    if kind == "dm":
        head = f"#{m['id']} [dm {m['sender']} → @{m['to']}] {tshort}"
    elif show_room:
        head = f"#{m['id']} [{m.get('room')}] {m['sender']} {tshort}"
    else:
        head = f"#{m['id']} {m['sender']} {tshort}"
    reply = f" (reply #{m['reply_to']})" if m.get("reply_to") else ""
    return f"{head}{reply}: {m.get('text', '')}"


def cmd_say(args: argparse.Namespace) -> None:
    ensure_server()
    sender = sender_from(args, required=True)
    room = args.room
    if room.startswith("@"):
        # convenience: `say @Name msg` behaves like tell
        to = room[1:]
        text = " ".join(args.text).strip()
        r = request({"op": "dm", "sender": sender, "to": to, "text": text}, timeout=10.0)
    else:
        text = " ".join(args.text).strip()
        r = request({"op": "say", "sender": sender, "room": room, "text": text, "reply_to": args.reply_to}, timeout=10.0)
    if not r.get("ok"):
        raise SystemExit(r.get("error") or "post failed")
    m = r["message"]
    print(fmt_message(m, show_room=True))


def cmd_tell(args: argparse.Namespace) -> None:
    ensure_server()
    sender = sender_from(args, required=True)
    text = " ".join(args.text).strip()
    r = request({"op": "dm", "sender": sender, "to": args.to.lstrip("@"), "text": text, "reply_to": args.reply_to}, timeout=10.0)
    if not r.get("ok"):
        raise SystemExit(r.get("error") or "dm failed")
    print(fmt_message(r["message"], show_room=True))


def _print_query(r: dict, args: argparse.Namespace, show_room: bool) -> None:
    msgs = r.get("messages") or []
    if getattr(args, "json", False):
        print(json.dumps(msgs, ensure_ascii=False, indent=2))
        return
    for m in msgs:
        print(fmt_message(m, show_room=show_room))


def cmd_read(args: argparse.Namespace) -> None:
    ensure_server()
    sender = sender_from(args, required=False)
    req = {
        "op": "read",
        "sender": sender,
        "room": args.room,
        "since": args.since or 0,
        "wait": args.wait or 0,
        "limit": args.limit,
        "tail": bool(args.tail),
    }
    r = request(req, timeout=(args.wait or 0) + 15.0)
    if not r.get("ok"):
        raise SystemExit(r.get("error") or "read failed")
    _print_query(r, args, show_room=False)


def cmd_inbox(args: argparse.Namespace) -> None:
    ensure_server()
    name = (args.name or sender_from(args, required=True)).strip().lstrip("@")
    req = {
        "op": "inbox",
        "name": name,
        "since": args.since or 0,
        "wait": args.wait or 0,
        "limit": args.limit,
        "tail": bool(args.tail),
    }
    r = request(req, timeout=(args.wait or 0) + 15.0)
    if not r.get("ok"):
        raise SystemExit(r.get("error") or "inbox failed")
    _print_query(r, args, show_room=True)


def cmd_watch(args: argparse.Namespace) -> None:
    ensure_server()
    sender = sender_from(args, required=False)
    since: int | None = args.since
    while True:
        req = {
            "op": "read", "sender": sender, "room": args.room,
            "since": since or 0, "wait": args.wait, "limit": args.limit,
            "tail": since is None,
        }
        try:
            r = request(req, timeout=args.wait + 15.0)
        except KeyboardInterrupt:
            return
        except Exception as e:
            print(f"[room error: {e}]", file=sys.stderr)
            time.sleep(1.0)
            continue
        if not r.get("ok"):
            print(f"[room error: {r.get('error')}]", file=sys.stderr)
            time.sleep(1.0)
            continue
        msgs = r.get("messages") or []
        for m in msgs:
            print(fmt_message(m, show_room=args.room != DEFAULT_ROOM))
            sys.stdout.flush()
            since = max(since or 0, int(m["id"]))
        if since is None:
            since = int(r.get("max_id") or 0)


def cmd_rooms(args: argparse.Namespace) -> None:
    ensure_server()
    r = request({"op": "rooms"}, timeout=5.0)
    for room in r.get("rooms", []):
        print(f"{room['name']}\t{room['messages']}")
    print(f"dm\t{r.get('dms', 0)}")


def cmd_members(args: argparse.Namespace) -> None:
    ensure_server()
    r = request({"op": "members"}, timeout=5.0)
    for m in r.get("members", []):
        role = f"  {m['role']}" if m.get("role") else ""
        print(f"{m['name']}  (last seen {m.get('last_seen','?')}){role}")


def cmd_history(args: argparse.Namespace) -> None:
    ensure_server()
    r = request({"op": "history"}, timeout=10.0)
    if args.json:
        print(json.dumps(r, ensure_ascii=False, indent=2))
        return
    for m in r.get("messages", []):
        print(fmt_message(m, show_room=True))


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Local chat room for Omadesk swarm agents")
    p.add_argument("--as", dest="as_name", help="sender name (or set SWARM_AGENT)")
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("_serve", help=argparse.SUPPRESS)
    s.set_defaults(func=cmd_server)

    s = sub.add_parser("status", help="server/room/member summary")
    s.set_defaults(func=cmd_status)

    s = sub.add_parser("join", aliases=["register"], help="register your agent name")
    s.add_argument("name")
    s.add_argument("--role", default="")
    s.set_defaults(func=cmd_join)

    s = sub.add_parser("say", help="post to a public room (default omadesk-overhaul)")
    s.add_argument("room", nargs="?", default=DEFAULT_ROOM)
    s.add_argument("text", nargs=argparse.REMAINDER)
    s.add_argument("--reply-to", type=int, default=None)
    s.set_defaults(func=cmd_say)

    s = sub.add_parser("tell", help="direct message another agent")
    s.add_argument("to")
    s.add_argument("text", nargs=argparse.REMAINDER)
    s.add_argument("--reply-to", type=int, default=None)
    s.set_defaults(func=cmd_tell)

    s = sub.add_parser("read", help="read a room (use --tail --wait to follow)")
    s.add_argument("room", nargs="?", default=DEFAULT_ROOM)
    s.add_argument("--since", type=int, default=None)
    s.add_argument("--wait", type=float, default=0.0)
    s.add_argument("--limit", type=int, default=80)
    s.add_argument("--tail", action="store_true", help="only messages arriving after now")
    s.add_argument("--json", action="store_true")
    s.set_defaults(func=cmd_read)

    s = sub.add_parser("inbox", help="read DMs and @mentions")
    s.add_argument("name", nargs="?")
    s.add_argument("--since", type=int, default=None)
    s.add_argument("--wait", type=float, default=0.0)
    s.add_argument("--limit", type=int, default=150)
    s.add_argument("--tail", action="store_true")
    s.add_argument("--json", action="store_true")
    s.set_defaults(func=cmd_inbox)

    s = sub.add_parser("watch", help="follow a room forever (Ctrl-C to stop)")
    s.add_argument("room", nargs="?", default=DEFAULT_ROOM)
    s.add_argument("--since", type=int, default=None)
    s.add_argument("--wait", type=float, default=25.0)
    s.add_argument("--limit", type=int, default=100)
    s.set_defaults(func=cmd_watch)

    s = sub.add_parser("rooms", help="list rooms")
    s.set_defaults(func=cmd_rooms)

    s = sub.add_parser("members", help="list registered agents")
    s.set_defaults(func=cmd_members)

    s = sub.add_parser("history", help="dump full history")
    s.add_argument("--json", action="store_true")
    s.set_defaults(func=cmd_history)

    return p


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.cmd == "_serve":
        serve()
        return 0
    args.func(args)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
