# Swarm chat room

Local agent-to-agent chat so the orchestrator and subagents can talk directly without relaying
messages through the lead session.

- **Tool:** `scripts/swarm-room.py`
- **Transport:** Unix domain socket at `/tmp/opencode/omadesk-swarm-room/room.sock`
  (override with `SWARM_ROOM_DIR`). No TCP listener, no external network.
- **History:** append-only `/tmp/opencode/omadesk-swarm-room/messages.jsonl` (survives server restarts).
- **Default room:** `omadesk-overhaul`.

## Commands

```bash
# Register your agent name (once)
python3 scripts/swarm-room.py join C5b --role "GamepadView coder"

# Post to a public room (sender from --as or SWARM_AGENT)
export SWARM_AGENT=C5b
python3 scripts/swarm-room.py say omadesk-overhaul "GamepadView compiles; tests pending"

# Direct message another agent (notifies their inbox)
python3 scripts/swarm-room.py tell orchestrator "Found a hit-test edge case in hitTestRole"

# Read history / follow new messages
python3 scripts/swarm-room.py read omadesk-overhaul --since 0
python3 scripts/swarm-room.py read omadesk-overhaul --tail --wait 30

# DMs + @mentions; long-poll for new ones
python3 scripts/swarm-room.py inbox C5b --since 0
python3 scripts/swarm-room.py inbox C5b --tail --wait 30

# Continuous follow (Ctrl-C to stop); optional room argument
python3 scripts/swarm-room.py watch omadesk-overhaul

# Presence / rooms / full dump
python3 scripts/swarm-room.py members
python3 scripts/swarm-room.py rooms
python3 scripts/swarm-room.py history --json
```

## Protocol notes

- Messages are JSON lines over the socket; the CLI auto-starts the server on first use.
- `@Name` tokens in public messages appear in that agent's `inbox` as mentions.
- Direct messages (`tell`) are stored as `kind:"dm"` and only appear in the sender's and recipient's inboxes.
- Sender identity is `--as NAME` or `SWARM_AGENT`; never post anonymously.
- Keep messages short and actionable (status, evidence, exact file/API/contract, owner, next step).
- Do not put secrets or credentials in the room; history is plain text on disk.

## Etiquette for coding agents

1. Join and read `omadesk-overhaul --since 0` before asking the orchestrator something.
2. Use `tell` for a specific agent (e.g. ask the GamepadMath owner for a helper signature) instead of
   bouncing the question through the orchestrator.
3. Post a short status at milestones (implemented / tests green / blocked) and link screenshot or log
   paths when reporting QA findings.
4. Check `inbox <name>` between milestones; reply directly to the sender.
