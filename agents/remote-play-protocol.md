# Omadesk Remote Play — Binary Protocol & Session Model

Status: **v1.0, decisions locked by N8/N3/N6 synthesis** (N4 owner: protocol + multi-controller).
Supersedes the N4 draft at `/tmp/opencode/n4-remote-protocol-spec.md`.
Adjacent owners: N3 transport, N5 Android host integration, N6 pairing/security, N7 Rust/WASM
client, N8 architecture synthesis.

Goal: one compact protocol for (a) a remote pointer/keyboard and (b) up to 8 remote gamepads
("friends") driving the Omadesk host Android phone, which injects one virtual Xbox 360 pad per
player slot plus the shared mouse/keyboard uinput devices. Low latency first, tiny bandwidth
second, simple enough to implement twice (Rust/WASM client, Kotlin host).

## Locked decisions

| Decision | Value |
| --- | --- |
| MVP transport | **Profile W**: binary WebSocket, one connection, CTRL stream + DATA frames on the same WS |
| Later transport | **Profile D**: WebRTC datachannels (reliable ordered `ctrl`, unreliable unordered `data`), optional, negotiated over the WS |
| Security | **Noise XXpsk3** (N6) wraps the WebSocket byte stream; PSK derived from the join link |
| Reconnect | 10 s slot resume grace, 10 min resume token TTL |
| Gamepads | one uinput Xbox 360 pad per player slot, slots 0..7 |
| Roles | `VIEW`, `GAMEPAD`, `POINTER`, `KEYBOARD` |

---

## 1. Design principles

1. **State, not events, on the hot path.** Every lossy frame is a complete snapshot
   (gamepad) or a cumulative counter (pointer motion/scroll). A lost frame costs nothing: the
   next one carries the full truth. No retransmit logic for input.
2. **Edges on the reliable channel.** Key presses, slot assignment, join/resume and discrete
   gestures ride an ordered reliable stream. Button *state* is still in every snapshot, so a
   lost snapshot self-heals; the final release is protected by a keepalive plus a watchdog.
3. **One DATA frame per client per tick.** All input roles of a client are bundled in one
   INPUT frame with a presence bitmask: one sequence space, one timestamp, one RTT sample.
4. **Fixed little-endian binary structs.** No padding, no schema, no codec dependency in WASM.
   Version + presence bits + a TLV tail provide forward compatibility.
5. **The host never buffers input for smoothness.** Apply immediately; a 1-deep
   "latest wins" slot is the whole jitter buffer. Smoothness belongs to the client.

The protocol is defined over two primitives so that the transport can be swapped later:

| Primitive | Semantics |
| --- | --- |
| `CTRL` | reliable, ordered byte stream |
| `DATA` | unreliable, unordered messages (may be reordered, duplicated, lost) |

---

## 2. Transport profiles

### 2.1 Profile W — MVP

- One binary WebSocket over TLS (`wss`), on LAN direct or through the opentunnel.xyz tunnel.
- The Noise handshake (§3) runs first on the byte stream, then all protocol frames.
- `CTRL` frames and `DATA` frames are interleaved on the single ordered stream:
  `CTRL` = `u8 type | u16 len | payload`; `DATA` = the datagram body (including its 4-byte
  header) inside the same `u8 type | u16 len | payload` frame envelope.
- The receiver still applies §9 staleness rules: an older DATA frame is dropped, so TCP
  head-of-line blocking degrades freshness but never correctness.
- Binary frames only (`ArrayBuffer`), no text frames, no permessage-deflate.

### 2.2 Profile D — optional later

- WebRTC datachannels, negotiated over the existing WS control connection (TLV extension,
  out of MVP scope): `ctrl` = ordered reliable, `data` = unordered, `maxRetransmits: 0`.
- When active, `CTRL` rides `ctrl` and `DATA` rides `data`; the WS remains the signaling and
  fallback channel. The frame formats are unchanged.
- No assumption in this document depends on datagrams being available.

---

## 3. Security framing (N6)

- **Pattern:** Noise `XXpsk3` (e.g. `Noise_XXpsk3_25519_ChaChaPoly_BLAKE2s`, exact suite is
  N6's call), initiated by the client immediately after the WebSocket opens and before any
  protocol frame.
- **PSK:** derived (HKDF) from the join ticket/secret carried in the QR/link (§4.1). The PSK is
  what authorizes the client; the ticket is never sent on the wire.
- **Prologue:** `"omadesk-remote" || proto_version || session_id` binds the handshake to the
  session.
- **Framing:** each Noise message is `u16 LE length | message` on the WS byte stream. After
  the handshake, every WS binary frame is one Noise transport message carrying one protocol
  frame (CTRL or DATA). Maximum plaintext per Noise message is 65519 B; our frames are ≤ 4096.
- **TLS:** transport armor only. LAN direct still pins the host certificate hash from the link
  (`h` field) to prevent downgrade; the tunnel uses opentunnel.xyz's normal CA certificate.
- **Rekey/resume:** a resumed connection performs a fresh Noise handshake; the resume token
  (§14) is sent inside `JOIN`, never outside Noise. Rekey policy for long sessions is N6's.
- The protocol's `session_id` / `client_id` fields are for demultiplexing and logging, not for
  authentication.

---

## 4. Identifiers, roles, capabilities

| Id | Width | Meaning |
| --- | --- | --- |
| `session_id` | 16 B | Random per host session; in every join link. |
| `client_id` | u8 | Host-assigned wire id 0..15 (0xFF = host). Stable across resume. |
| `player_slot` | u8 | 0..7, maps 1:1 to a host uinput Xbox pad. 0xFF = none. |
| `player` | u8 | Display number 1..8 (= slot+1); host UI may re-map. |
| `roles` | u8 bitmask | 0x01 VIEW, 0x02 GAMEPAD, 0x04 POINTER, 0x08 KEYBOARD |
| `caps` | u32 bitmask | optional features, below |

`caps` bits:

```
0x0001 RUMBLE_RX      can render pad rumble
0x0002 HAPTIC_RX      can render haptic pulses
0x0004 DATA_DATAGRAMS supports Profile D datagrams (later)
0x0008 CLOCK_SYNC     can run ping/pong clock sync
0x0010 TEXT_IME       can send committed IME text
0x0020 KEYS_REFRESH   can refresh held-key state
0x0040 VIEW_RX        can receive view/state frames (VIEW role)
```

Role rules:

- **VIEW** (0x01): receives host state beacons and future desktop preview metadata; never
  injects input.
- **GAMEPAD** (0x02): holds one player slot and drives that slot's uinput pad. Up to 8 clients.
- **POINTER** (0x04): the shared relative mouse (motion/buttons/scroll). **Exclusive** by
  default: at most one POINTER holder at a time; others wait and are granted when it frees.
- **KEYBOARD** (0x08): may send key edges and text. By default the POINTER holder gets it;
  the host may grant it to several clients (keys are absolute events, they do not fight like
  relative pointers).
- A client may hold several roles (e.g. `POINTER|KEYBOARD` on its own phone while friends hold
  `GAMEPAD`). Max 16 clients per session, 8 pads, one POINTER holder.

---

## 5. Session lifecycle

```
host:   IDLE ──start──▶ OPEN ──stop / app death──▶ CLOSED
                      │
client: CONNECTING ─▶ NOISE ─▶ HELLO ─▶ JOINED ─▶ ACTIVE ──conn loss──▶ RESUME_WINDOW(10 s)
                                                          │ resume ok
                                                          └────▶ ACTIVE
                                                          │ timeout / BYE
                                                          └────▶ LEFT (slot freed)
```

- Host keeps a session open up to 12 h (configurable). The join link expires (default 12 h)
  and the host can rotate it at any time, revoking old links.
- On disconnect: inputs are **neutralized immediately** (§14), the slot is held for 10 s, the
  resume token lives 10 min (the slot itself is re-acquired on resume if taken meanwhile).
- No INPUT for 1 s counts as a dead input source for neutralization, but the client stays
  `JOINED`: live clients send a 250 ms idle keepalive, so they never trip the watchdog.

---

## 6. Handshake and join

### 6.1 Join link / QR payload

Text form (QR or copy/paste; base64url without padding for binary fields):

```
omadesk://join?v=1&s=<session_id b64u>&t=<ticket b64u>&e=<expiry unix u32>&h=<cert pin b64u 8B>&a=<lan_ip:port>&u=<tunnel https url>
```

- `s` + `t` + `e`: session, bearer join ticket and expiry. The ticket is reusable until
  expiry (a link is shared with friends); rotate the link to revoke. It is the Noise PSK
  source (§3) and is never transmitted.
- `h`: first 8 bytes of SHA-256 of the host's LAN certificate, for pinning. Omitted when the
  host is reached through the tunnel (`u`).
- `a`: LAN address; `u`: tunnel URL. The client prefers LAN when reachable, else the tunnel.

### 6.2 Exchange (inside Noise, on CTRL)

```
client                                     host
  ── HELLO {proto 1..1, caps, name, nonce8} ──▶
  ◀── WELCOME {proto, session_id, host_nonce8, host_time_us, host_caps, host_name} ──
  ── JOIN {session_id, roles, preferred_slot, name, flags, [resume_token]} ──▶
  ◀── JOIN_OK {client_id, roles, slot, player, resume_token16, tick_hz, flags, host_time_us} ──
      or JOIN_ERR {code, msg}
```

No ticket field on the wire: Noise admission already proves possession of the link secret.
`JOIN_ERR` codes: 1 auth_failed (Noise), 2 session_full, 3 version, 4 slot_taken (retry any
slot), 5 rate_limited, 6 session_closed, 7 link_expired.

---

## 7. Message catalog

`CTRL` frame: `u8 type | u16 len LE | payload[len]` (max 4096; TEXT up to 1024).
`DATA` message: 4-byte header `u8 type | u8 client_id | u16 seq LE` + body.

### 7.1 CTRL messages (reliable, ordered)

| Type | Name | Dir | Payload (after header) |
| --- | --- | --- | --- |
| 0x01 | HELLO | c→h | `u8 proto_min, u8 proto_max, u32 caps, str8 name, [8] nonce` |
| 0x02 | WELCOME | h→c | `u8 proto, [16] session_id, [8] host_nonce, u32 host_time_us, u32 host_caps, str8 host_name` |
| 0x03 | JOIN | c→h | `[16] session_id, u8 roles, u8 preferred_slot, str8 name, u8 flags, [16?] resume_token` |
| 0x04 | JOIN_OK | h→c | `u8 client_id, u8 roles, u8 slot, u8 player, [16] resume_token, u8 tick_hz, u8 flags, u32 host_time_us` |
| 0x05 | JOIN_ERR | h→c | `u8 code, str8 msg` |
| 0x06 | CONFIG | h→c | `u8 pad_hz, u8 touch_hz, u8 rumble, u8 stick_deadzone_pct, u8 flags, u16 max_frame, u8 ext_len, ext TLV` |
| 0x07 | CLIENT_STATE | h→c | `u8 client_id, u8 roles, u8 slot, u8 player, u16 rtt_ms, u8 loss_pct, u8 state` (broadcast on change) |
| 0x08 | SLOT_ASSIGN | h→c | `u8 slot, u8 client_id, u8 player, u8 kind, u8 connected` |
| 0x09 | BYE | both | `u8 reason` (0 normal, 1 kick, 2 session_end, 3 replaced, 4 idle) |
| 0x0A | ERROR | h→c | `u8 code, str8 msg` |
| 0x0B | RESUME | c→h | `[16] session_id, u8 client_id, [16] resume_token, u16 last_host_seq, i16 dx, i16 dy, i16 scroll, i16 hscroll, u32 t_us` |
| 0x0C | RESUME_OK | h→c | `u8 client_id, u8 roles, u8 slot, u8 player, [16] new_token, u32 host_time_us, u16 last_input_seq` |
| 0x0D | PING | both | `u32 t0_us` |
| 0x0E | PONG | both | `u32 t0_us, u32 t1_us, u32 t2_us` |
| 0x0F | KEY_EVENT | c→h | `u16 android_keycode, u8 action(0 down,1 up), u8 mods, u8 flags` |
| 0x10 | TEXT_INPUT | c→h | `u16 len, [len] utf8` |
| 0x11 | GESTURE | c→h | `u8 gesture, u8 flags, i16 vx, i16 vy` |
| 0x12 | PAD_CONFIG | h→c | `u8 slot, u8 kind, u8 rumble, u8 ext_len, ext TLV` |

`mods` in KEY_EVENT: bit0 shift, bit1 ctrl, bit2 alt, bit3 meta, bit4 fn. The host maps these
to Android `KeyEvent` meta bits (Android meta values are too wide for a u8).

GESTURE ids: 0 tap, 1 double tap, 2 long press, 3 two-finger tap, 4 swipe left, 5 swipe right,
6 swipe up, 7 swipe down, 8 back, 9 home, 10 recents, 11 fling. Only host-level actions belong
here; anything expressible as pointer motion/buttons/scroll is resolved client-side into the
POINTER record.

### 7.2 DATA messages client→host

| Type | Name | Body after 4-byte header |
| --- | --- | --- |
| 0x20 | INPUT | `u32 t_us, u8 presence, records…` (§8) |
| 0x21 | PING_D | `u32 t0_us` |
| 0x22 | STATS | `u16 rtt_ms, u8 loss_pct, u8 jitter_ms, u8 queue_depth` (1 Hz, optional) |

### 7.3 DATA messages host→client

| Type | Name | Body |
| --- | --- | --- |
| 0x40 | RUMBLE | `u8 strong, u8 weak, u16 duration_ms` (0 = until changed) |
| 0x41 | PONG_D | `u32 t0_us, u32 t1_us, u32 t2_us` |
| 0x42 | BEACON | `u8 slot, u8 roles, u8 pad_connected, u8 player, u32 host_time_us` (1 Hz) |
| 0x43 | HAPTIC | `u8 pattern, u8 intensity` |

All fields little-endian, unaligned, packed.

---

## 8. INPUT frame (hot path)

One per client per tick, bundling every input role the client holds.

```
offset size field
0      1    type = 0x20
1      1    client_id
2      2    seq      u16 LE, per client per direction, starts at 1 after join
4      4    t_us     u32 LE, client monotonic microseconds (wraps ≈ 71.6 min)
8      1    presence bit0 POINTER, bit1 PAD, bit2 EXT
9      …    records in bit order, fixed layouts below
```

POINTER record (bit0), 10 B:

```
+0 2 dx_total      i16  cumulative mouse dx since join (wrapping)
+2 2 dy_total      i16
+4 2 scroll_total  i16  cumulative vertical wheel ticks (wrapping)
+6 2 hscroll_total i16
+8 1 buttons       bit0 left, 1 right, 2 middle, 3 back, 4 forward
+9 1 flags         bit0 contact, bit1 palm, bit2 momentum
```

PAD record (bit1), 12 B:

```
+0 2 lx i16 Q15 (-32768..32767, 0 = center)
+2 2 ly i16
+4 2 rx i16
+6 2 ry i16
+8 1 lt u8 (0..255)
+9 1 rt u8 (0..255)
+10 2 buttons u16: bits 0..10 = A,B,X,Y,L1,R1,SELECT,START,THUMBL,THUMBR,MODE
                    bits 11..14 = dpad mask UP,RIGHT,DOWN,LEFT
```

`hat` is derived host-side with the existing `GamepadHid.hatFromMask((buttons >> 11) & 0xF)`,
so the wire stays 12 B and matches the current Kotlin mask semantics exactly.

EXT (bit2): `u8 ext_len, ext TLV` where TLV = repeated `u8 tag, u8 len, bytes`. Unknown tags
are skipped. This is the only extension mechanism on the hot path.

Max INPUT = 9 + 10 + 12 = 31 B. Typical: pointer only 19 B, pad only 21 B.

---

## 9. Encoding decision

| Option | Hot-path size | WASM cost | Kotlin cost | Evolution | Verdict |
| --- | --- | --- | --- | --- | --- |
| **Fixed LE structs (chosen)** | 19–31 B | ~0 | trivial | presence bits + TLV | best latency/size, needs discipline |
| CBOR | ~2–3× | 10–20 KB | codec dep | excellent | only for control/debug if ever |
| MessagePack | ~2× | ~8–15 KB | dep | good | no advantage over CBOR here |
| Protobuf / FlatBuffers | 2–3× + codegen | toolchain + size | toolchain | schema-based | wrong shape for 30 B frames |
| `postcard`/serde | compact | serde stack in WASM | none | schema-coupled | Rust-only, not host-friendly |

Decision: one custom codec everywhere; strings are `u8/u16 len + UTF-8`; bitmasks for roles
and capabilities; no JSON on the wire. Golden byte vectors are shared between Rust and Kotlin
unit tests so the two implementations cannot drift.

---

## 10. Ordering, staleness, jitter

- Per client the host keeps `last_seq`. Accept only if `seq_newer(new, last)` using u16 serial
  arithmetic (`wrapping_sub < 0x8000`). Because every frame is a snapshot/cumulative state,
  the newest frame dominates all older ones: **jitter buffer depth = 1, no added delay**.
- Pointer deltas: `d = wrapping_i16(cur - baseline)`; apply `d` (clamped to ±8192 px per frame
  as a garbage guard); baseline = cur. A gap of N lost frames is recovered in full by the
  next frame.
- Buttons/triggers/sticks: latest snapshot wins; edges are never queued.
- Rumble: newest level wins; a stop (0/0) is repeated 3× and also sent on CTRL if the DATA
  path errors.
- KEY_EVENT/TEXT/GESTURE: ordered by the reliable stream; no client-side reordering.
- Out-of-order DATA (older seq): dropped. Duplicate: dropped.

---

## 11. Sampling, coalescing, rates

Client pipeline:

```
touch/pad events ──▶ state accumulator ──▶ tick (16 ms) ──▶ one INPUT frame
                                             │
                     button/hat edge ────────┘ immediate frame (bypass tick)
```

- Pointer: sample at display rate, send 60 Hz default; adaptive 30 Hz when RTT > 80 ms or
  loss > 2 % over 2 s, 20 Hz when RTT > 150 ms. Deltas accumulate between sends.
- Pad: 60 Hz sampling; send only on change or 250 ms keepalive. Sticks are full snapshots.
- Never queue more than one pending frame; the newest overwrites it (drop-oldest).
- Host applies on receipt, at most 120 Hz per pad (uinput write pacing); pointer deltas are
  applied in full (sum preserved), pad snapshots latest-wins.
- Idle keepalive every 250 ms while joined (prevents watchdog neutralization).

Latency budget (LAN): sample 0–8 ms + tick 0–16 ms + network 1–10 ms + apply 1–4 ms ≈
10–35 ms. Tunnel: add 20–60 ms.

---

## 12. Backpressure

- Sender: token bucket 1 frame per tick (burst 2), one pending slot, drop-oldest. Cumulative
  pointer totals make drops lossless.
- WS send buffering (MVP): `bufferedAmount` is checked before send; if above a high-water
  mark (16 KB) the pending frame is kept as the latest and the old one discarded. CTRL frames
  are never discarded.
- Host apply: per-client depth-1 queue; if the uinput pipe stalls, keep the newest pad
  snapshot and pointer totals and apply once when it drains. Rumble writes are best-effort
  and dropped when the pipe is full.
- Host→client: rumble coalesced per slot (max 20 Hz), beacons 1 Hz; congestion on the DATA
  path falls back to CTRL for the rumble stop.

---

## 13. Clock sync and latency metrics

PING_D/PONG_D (or PING/PONG on CTRL), NTP-style:

```
RTT    = (t3 - t0) - (t2 - t1)          // t3 = client receive
offset = ((t1 - t0) + (t2 - t3)) / 2    // host_clock - client_clock
```

- Client pings 1 Hz for the first 5 s, then every 5 s (also after resume).
- Keep the minimum-RTT sample from the last 30 s (min filter); report `offset ± RTT/2`.
- Metrics only: estimated input latency = (now_client - t_sent) + offset + apply; shown in
  the client HUD and STATS. Never used to schedule input.
- The host displays per-client RTT from CLIENT_STATE (fed by PONGs / STATS).

---

## 14. Reconnect, resume, neutralization

Resume (within 10 s slot grace / 10 min token TTL):

```
client ── RESUME {session_id, client_id, token, last_host_seq, dx, dy, scroll, hscroll, t_us} ──▶
host   ── RESUME_OK {client_id, roles, slot, player, new_token, host_time_us, last_input_seq} ──▶
```

- The client keeps `client_id`, `resume_token`, its sequence space and cumulative pointer
  totals. The host validates the token (16 B random, stored per client), rotates it, and
  restores the same client_id and slot if still free (else re-acquires another slot and
  re-maps).
- The echoed cumulative totals become the host's new baselines, so the first post-resume
  frame applies exactly the motion since the last pre-drop frame.
- `last_input_seq` lets the client continue its sequence space (host accepts `seq > last`).
- The host sends a fresh BEACON + CLIENT_STATE + CONFIG after RESUME_OK.
- Invalid/expired token → normal JOIN (new client id, new slot if capacity).

**Neutral state** (on disconnect, watchdog expiry, BYE, or slot release; exact values):

| Target | Neutral values |
| --- | --- |
| Pad | sticks 32768 (center), triggers 0, buttons 0, hat 0 |
| Mouse | buttons 0 (all up) |
| Keyboard | all held keys released (host tracks the pressed set per client) |
| Rumble | strong 0, weak 0, stop |

The pad device stays centered during the 10 s grace and is destroyed on slot release (or
kept if the slot remains assigned). Keys are released via the existing
`key(displayId, code, meta)` path; mouse buttons via `Pointer.event(BUTTON, code, 0)`.

---

## 15. Multi-controller / host topology (interface for N5)

```
client A ─┐                          ┌─ PadPool slot 0 ── uinput id 9  ── "Omadesk Virtual Xbox 360 Pad P1" ── FF_RUMBLE ─▶ A
client B ─┼─ RemoteRouter ── slot map ─┼─ PadPool slot 1 ── uinput id 10 ── "… P2" ── FF_RUMBLE ─▶ B
client C ─┘        │                 └─ PadPool slot 7 ── uinput id 16 …
                   ├─ Pointer.event(MOVE/SCROLL/BUTTON)  (single shared "Omadesk Touchpad")
                   └─ key(displayId, keycode, meta) / typeText(displayId, text)
```

Host needs from the helper (today `ShellServer.Gamepad` is a single global object):

1. `gamepad_start <slot>`, `gamepad_stop <slot>`, `gamepad_status <slot>`,
   `gamepad_report <slot> <buttons> <hat> <lx> <ly> <rx> <ry> <lt> <rt>` (or one JSON line).
2. Per-slot FF reader routing rumble JSON to the owning client (today
   `sendGamepadRumble` is global).
3. `pointer_start/pointer/pointer_stop` already exist; `key`/`text` already exist.
4. Lazy pad creation per slot; `UINPUT_ID = 9 + slot` stays disjoint from the pointer (id 1).

Android hosts several external pads; each slot is an independent InputDevice with its own
player number. `kind` in SLOT_ASSIGN is 1 for uinput, 2 for a future uhid HID pad (uhid
gives real HID descriptors and per-pad FF reports at the cost of a userspace report loop).

Slot policy: preferred slot if free, else lowest free; a reconnecting client keeps its slot;
a join with no free slot gets `JOIN_ERR 2` or a VIEW-only role. The host UI may swap players
by reassigning client↔slot (neutralize both pads first).

---

## 16. Bandwidth

Payload sizes: INPUT 19 B pointer-only, 21 B pad-only, 31 B both; PING 8 B; RUMBLE 8 B;
BEACON 12 B; PONG 16 B.

Per client at 60 Hz (worst realistic):

```
pointer+pad INPUT      31 B × 60 = 1.86 KB/s
pings/pongs/stats              ≈ 0.05 KB/s
rumble (while active)   8 B × 20 = 0.16 KB/s
TCP/WS/IP overhead      ≈ 44 B × 62 = 2.7 KB/s
total                   ≈ 4.8 KB/s ≈ 38 kbps
```

Typical pointer-only: ≈ 3.9 KB/s ≈ 31 kbps. Pad-only: ≈ 4.0 KB/s ≈ 32 kbps.
Aggregate: 1 client ≈ 32–38 kbps; 8 clients ≈ 250–300 kbps; 8 pads + one pointer ≈
260–310 kbps. Profile D adds roughly the same payload with UDP/ICE overhead. Video/view
streaming is out of scope and would dominate any real session.

---

## 17. What must stay reliable vs lossy

| Must be reliable (CTRL) | Can be lossy (DATA) |
| --- | --- |
| Noise handshake, HELLO/WELCOME/JOIN/JOIN_OK/ERR, RESUME/RESUME_OK | INPUT pointer motion/scroll counters |
| SLOT_ASSIGN, CLIENT_STATE, CONFIG, PAD_CONFIG | INPUT pad sticks/triggers/buttons snapshot |
| KEY_EVENT down/up, TEXT_INPUT, GESTURE | RUMBLE level (newest wins, stop repeated) |
| BYE, ERROR, pad create/destroy | PING_D/PONG_D, BEACON, STATS, HAPTIC |

Pointer buttons are state inside a lossy frame, so a lost release heals on the next frame;
the 250 ms keepalive plus the 1 s watchdog guarantee no stuck input if the next frame never
arrives.

---

## 18. Rust types (shared crate `omadesk-remote-proto`)

`no_std`-friendly, zero-alloc encode/decode into caller buffers; usable by the WASM client
and by a native Rust test harness that generates golden vectors for the Kotlin mirror.

```rust
#![no_std]
pub const PROTO_VERSION: u8 = 1;
pub const MAX_FRAME: usize = 4096;
pub const MAX_DELTA: i32 = 8192;
pub const KEEPALIVE_MS: u32 = 250;
pub const WATCHDOG_MS: u32 = 1000;

pub mod roles {
    pub const VIEW: u8 = 1 << 0;  pub const GAMEPAD: u8 = 1 << 1;
    pub const POINTER: u8 = 1 << 2; pub const KEYBOARD: u8 = 1 << 3;
}

pub mod caps {
    pub const RUMBLE_RX: u32 = 1 << 0;    pub const HAPTIC_RX: u32 = 1 << 1;
    pub const DATA_DATAGRAMS: u32 = 1 << 2; pub const CLOCK_SYNC: u32 = 1 << 3;
    pub const TEXT_IME: u32 = 1 << 4;     pub const KEYS_REFRESH: u32 = 1 << 5;
    pub const VIEW_RX: u32 = 1 << 6;
}

#[repr(u8)]
pub enum MsgType { Input = 0x20, PingD = 0x21, Stats = 0x22, Rumble = 0x40, PongD = 0x41, Beacon = 0x42, Haptic = 0x43 }

#[repr(u8)]
pub enum CtrlType {
    Hello = 0x01, Welcome = 0x02, Join = 0x03, JoinOk = 0x04, JoinErr = 0x05,
    Config = 0x06, ClientState = 0x07, SlotAssign = 0x08, Bye = 0x09, Error = 0x0A,
    Resume = 0x0B, ResumeOk = 0x0C, Ping = 0x0D, Pong = 0x0E, KeyEvent = 0x0F,
    TextInput = 0x10, Gesture = 0x11, PadConfig = 0x12,
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
pub struct PointerState {
    pub dx_total: i16, pub dy_total: i16,
    pub scroll_total: i16, pub hscroll_total: i16,
    pub buttons: u8, pub flags: u8,
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
pub struct PadState {
    pub lx: i16, pub ly: i16, pub rx: i16, pub ry: i16,
    pub lt: u8, pub rt: u8,
    /// bits 0..10 buttons, bits 11..14 dpad mask (UP,RIGHT,DOWN,LEFT)
    pub buttons: u16,
}

#[derive(Clone, Copy, Default)]
pub struct InputFrame { pub client: u8, pub seq: u16, pub t_us: u32, pub pointer: Option<PointerState>, pub pad: Option<PadState> }

#[derive(Clone, Copy)]
pub struct Rumble { pub client: u8, pub seq: u16, pub strong: u8, pub weak: u8, pub duration_ms: u16 }

#[derive(Clone, Copy)]
pub struct Ping { pub client: u8, pub seq: u16, pub t0_us: u32 }

#[derive(Clone, Copy)]
pub struct Pong { pub client: u8, pub seq: u16, pub t0_us: u32, pub t1_us: u32, pub t2_us: u32 }

#[inline]
pub fn seq_newer(a: u16, b: u16) -> bool { a.wrapping_sub(b) < 0x8000 }

impl InputFrame {
    pub fn encode(&self, out: &mut [u8]) -> Option<usize>; // returns len
    pub fn decode(buf: &[u8]) -> Option<Self>;
}
```

CTRL helpers (`put_str8`, `put_u16_le`, …) live in the same crate. The Kotlin host mirrors
the structs as plain functions over `ByteArray`/`ByteBuffer` (no serialization library),
with the same golden vectors in `app/src/test`.

WASM client notes: fixed-size stack buffers (`[u8; MAX_FRAME]`), no serde, no CBOR;
`performance.now()*1000` as `t_us`; DOM `KeyboardEvent.code` mapped to Android keycodes in a
small table, `mods` from shift/ctrl/alt/meta bits. The Noise socket sits above the WS
transport and below the frame parser; the proto crate itself stays crypto-agnostic.

---

## 19. Open questions

1. **N5:** how many simultaneous uinput Xbox pads before Android input latency degrades, and
   is uhid worth it for real per-pad FF reports?
2. **N6:** final Noise suite, PSK derivation from the ticket, rekey policy, and whether LAN
   cert pinning remains mandatory with Noise.
3. **N7:** WASM proto-crate budget (target < 8 KB), `pointerrawupdate` coalescing, and the
   shared golden-vector test harness.
4. **N8:** POINTER is exclusive by default; decide whether multiple POINTER clients with
   last-writer-wins arbitration are ever wanted. KEYBOARD sharing default is also open.
