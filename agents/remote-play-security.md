# Remote play: pairing and security design

Status: design proposal (N6). Scope: remote touchpad, gamepad and view-only
controllers for Omadesk. Host = Android phone running Omadesk; clients = browsers
running the Rust/WASM (Rune) client; transports = LAN direct and opentunnel.xyz.
This document does not cover screen streaming or file transfer (separate,
higher-risk permissions).

## 0. Assumptions

- A new network listener runs in the **app process**. The `uid 2000` helper
  (`ShellServer`) remains the only component that injects input (`Pointer`,
  `Gamepad`, key injection) and is reached only over the existing Binder.
- The WASM client is served **same-origin** in both modes: `http://<lan-ip>:<port>/`
  on LAN and `https://<route>.<id>.opentunnel.xyz` through the tunnel.
- opentunnel is a blind TLS tunnel: the relay routes by the TLS ClientHello
  hostname only, TLS terminates on the host with the host's certificate, and the
  relay cannot read plaintext. The public URL is **not** authentication; route
  names are random but "private, not secret". The tunnel hostname appears in
  Certificate Transparency logs. Visitor addresses are available only through the
  optional PROXY protocol and are not independently verified.

## 1. Threat model

### 1.1 Assets

| Asset | Why it matters |
|---|---|
| Host input authority | Remote pointer/keyboard/gamepad input is equivalent to physical control of the phone and the external desktop. |
| Host privacy | Screen contents, clipboard, notifications, typed text, files reachable from the desktop. |
| Session credentials | Join ticket, per-client token, host static private key, tunnel identity (token + private key). |
| Client privacy | Which room/device a client joined; token in browser storage. |
| Tunnel metadata | Public hostname, visitor IPs, timing and volume. |

### 1.2 Principals and trust

| Principal | Trust |
|---|---|
| Host operator | Trusted (holds the phone). |
| Invited friend controller | Semi-trusted; usually trusted for a gamepad, not for the pointer. |
| LAN stranger | Untrusted; can reach the port on the same Wi-Fi. |
| Internet stranger with the link/QR | Untrusted; possession of a link is not identity. |
| Malicious or compromised client | Untrusted; can send arbitrary bytes. |
| opentunnel relay | Honest-but-curious at best; cannot read TLS plaintext by design, sees metadata. |
| Tunnel domain/certificate operator | Inside the HTTPS trust boundary; its own docs say it could impersonate the hostname. |
| LAN network attacker | Untrusted; can ARP-spoof or MITM a shared LAN. |
| Third-party JS | Untrusted; the client loads no third-party scripts. |

### 1.3 Threats and mitigations

| # | Threat | Mitigation | Residual risk |
|---|---|---|---|
| T1 | LAN stranger opens the port and drives input | No input before the Noise handshake; join ticket; host approval; rate limits | If a ticket leaks, approval is the last gate |
| T2 | Public tunnel URL is shared or leaked | URL alone grants nothing: one-time 128-bit ticket, 120 s TTL, approval, per-client tokens | Anyone with a valid ticket can reach the approval prompt (DoS/confusion) |
| T3 | QR / screenshot / forwarded link leaks | One-time ticket + short TTL + approval; QR auto-hides and rotates; long-lived tokens never appear in QR/links | A screenshot within the TTL equals possession of the ticket; approval still required |
| T4 | Token stolen from browser storage | Strict CSP, no third-party JS, revocable room-scoped token; production binds the token to the client static key | XSS in served client code defeats this (T11) |
| T5 | Malformed input crashes or escapes into uinput/helper | Fixed binary layouts, length caps, clamps, enum whitelists, sequence numbers, no text reaching `sh`, fuzz tests | Parser bugs; mitigate with review and fuzzing |
| T6 | Replay of handshake or input frames | Fresh Noise ephemerals per connection; Noise transport nonces; one-time tickets consumed atomically; per-direction sequence check | Token replay by its holder (T4) |
| T7 | DoS (connection flood, handshake CPU, frame flood, slowloris) | Caps on connections/handshakes, per-IP buckets, timeouts, frame caps, message rate, drop-oldest coalescing, no compression | The tunnel hides visitor IPs by default, so per-IP limits collapse; global caps still apply |
| T8 | Unauthorized control of the host phone/desktop | Server-side roles, approval, persistent indicator, panic stop, pause when the phone is locked, pointer/keyboard gated separately | An approved pointer user can act like the owner; inherent |
| T9 | Approved pointer user opens a terminal and runs commands | Explicit warning at approval, visible indicator, instant revoke, separate keyboard role; gamepad-only default for friends | Host social engineering |
| T10 | Tunnel privacy leak | Random route names, no device/user names, secrets only in the URL fragment, no-referrer, no tokens in logs, rotate routes per room/session | Tunnel id and wildcard cert are in CT logs; relay sees metadata |
| T11 | Malicious/compromised relay or tunnel-domain operator | App-level Noise E2E with the ticket PSK; host key pinning on resume (production); TLS to the host certificate | The client JS is served by the host through the tunnel, so a domain operator able to impersonate the hostname could serve modified JS and steal the ticket. Documented limitation; LAN pairing avoids it. |
| T12 | DNS rebinding to the local server | Exact `Host` allowlist; tunnel-mode listener binds 127.0.0.1 only; Origin check on WS | Browser quirks; keep both checks |
| T13 | Network path reaches the helper or an arbitrary shell | Network server in the app process; helper command allowlist (pointer/gamepad/key only); no `sh` from remote | Escalation bugs |
| T14 | Approval confusion ("approve the wrong client") | Show client label, transport, requested role and a SAS phrase derived from the handshake hash; default-deny; 60 s timeout | A user taps approve carelessly |
| T15 | Physical access or backup extraction of host secrets | Android Keystore-wrapped secrets, no backup of secret files, lock-screen pause | A rooted/unlocked phone is out of scope |
| T16 | Malicious client floods rumble/haptics or the back-channel | Back-channel caps, amplitude clamp, per-client rate limit | Bounded battery drain |

## 2. Identity and crypto

### 2.1 Suite

**Noise Protocol Framework v34, pattern `XXpsk3`, suite
`Noise_XXpsk3_25519_ChaChaPoly_SHA256`**, for every connection (join and resume).

- Rust/WASM: `snow` (0.10.x). `getrandom` needs a WASM backend; Rune's web target
  uses wasm-bindgen, so `getrandom/js` is expected to work. Fallback: feed
  `crypto.getRandomValues` through the app's host bridge.
- Kotlin/Android: `noise-java` (`com.southernstorm:noise-java`) if it parses
  `XXpsk3` (it has PSK support in `HandshakeState`; verify the pattern-name parser
  before committing). Fallback: implement `XXpsk3` over BouncyCastle primitives
  (X25519, ChaCha20-Poly1305, SHA-256) from the Noise spec, checked against the
  official test vectors.
- Why Noise instead of TLS with pins: browsers cannot pin certificates or do
  client certificates ergonomically; LAN has no TLS at all. Noise gives one code
  path for `ws://` LAN and `wss://` tunnel, mutual authentication with a PSK,
  forward secrecy from ephemerals, and standard nonce/replay handling. TLS via
  opentunnel is transport security, not the authentication layer.
- Why no PAKE in the MVP: the join secret is 128-bit random, so a PSK handshake is
  enough. Noise PSK is **not** password-authenticated; a 6-digit code could be
  brute-forced offline by an attacker who can run a handshake with the host. Short
  numeric codes are production-only, with a real PAKE (SPAKE2, RFC 9382).
- Static keys: host X25519 keypair (long-term identity, pinned by clients after
  the first join); client X25519 keypair per browser profile. `XX` transmits both
  static keys encrypted.

### 2.2 Join ticket

- 16 random bytes (128-bit) from `SecureRandom` / `crypto.getRandomValues`.
- `psk = HKDF-SHA256(ikm = ticket, salt = room_id, info = "omadesk/join/v1")`.
- 120 s TTL, single use by default; the host may allow multi-use for a party,
  still approval-gated.
- Consumed atomically when the first handshake completes; a second handshake with
  the same ticket is rejected.
- Never persisted on either side; zeroized after the handshake.

### 2.3 Per-client token and lifecycle

- On approval the host issues a 32-byte random token + 8-byte `token_id` inside
  the encrypted channel. Host record: `{token_id, token, client_static_pub,
  room_id, role, slot, label, created, expires}`.
- The token is stored **encrypted** (AES-GCM via Keystore), not hashed: Noise needs
  the raw PSK. Deliberate trade-off; a hash-only verifier would need a
  non-PSK challenge-response.
- Resume: `psk = HKDF-SHA256(token, salt = room_id, info = "omadesk/resume/v1")`,
  and the host requires the handshake client static key to equal the stored one.
- **Rotation:** rotate on re-pair, on role/slot change, and on kick (or revoke the
  record entirely); optional rotation on each resume in production. Tokens die
  when the room ends (12 h cap). "Remember device" across rooms is production.
- **Kick:** close the WS with 4003, revoke the token, release held buttons/keys in
  the helper, and show "host removed this controller" with no auto-retry.
- Production upgrade: host-signed token (Ed25519) with client pubkey, role, expiry
  and token_id; the client proves possession of its static key in Noise; the host
  keeps only a revocation list. Removes bearer-secret storage but adds signature
  code on both sides.

### 2.4 SAS and approval binding

After the handshake, `SAS = words(HKDF(h, info = "omadesk/sas/v1", 4 bytes))`
(two short words or 4 digits). Both sides display it; the host approval sheet
shows it next to the client label and requested role. Approval decisions travel
inside the encrypted channel and are bound to that handshake.

## 3. Join/share UX and formats

### 3.1 One payload, three carriers

Versioned compact binary, then base64url:

```
magic "OMD" | ver u8 | room_id u64 | expiry u32 (unix s) | flags u8
| lan_endpoint? (ip u32 + port u16) | tunnel_host? (len u8 + hostname) | ticket[16]
```

- **QR:** the base64url payload or a URL carrying it in the fragment. Rendered by
  the host, auto-rotates on expiry, single use by default. A phone camera app can
  open a QR URL even when the client page is on `http://` (in-page camera APIs need
  a secure context, so in-page QR scanning is not an MVP requirement on LAN).
- **Copy/paste code:** the same payload grouped as `OMD1-XXXX-XXXX-...` with a
  4-char checksum, for typed entry when there is no camera or clipboard.
- **Share link:** `http://<lan-ip>:<port>/join#<payload>` or
  `https://<route>.<id>.opentunnel.xyz/join#<payload>`. The fragment is never sent
  to the server, never appears in relay logs, and is stripped with
  `history.replaceState` after the client reads it. `Referrer-Policy:
  no-referrer` everywhere.

No long-lived secret ever appears in a QR, link or code: one-time ticket only.

### 3.2 Flow states

Client: `parsed → connecting → handshaking → awaiting_approval → active(role) →
reconnecting → ended | revoked`.
Host: pending-approval queue (max 8) with approve/deny/role/slot; active client
list with role, slot, transport, last-seen; rotate code; revoke one/all; stop
remote play.

### 3.3 Roles (enforced on the host, never only in the UI)

| Role | Capability | Default |
|---|---|---|
| `VIEW` | Controller list/session state only (no screen mirroring in MVP). | Spectators |
| `GAMEPAD(n)` | Injects into virtual gamepad slot n (separate uinput device per slot, "Omadesk Remote Pad n", excluded from `isHardwareGamepad`). | Friends |
| `POINTER` | Touchpad move, buttons, scroll, gestures; equivalent to the host's finger on the desktop. | Explicit approval every time (or per trusted device) |
| `KEYBOARD` | Text/key injection through the keymap whitelist. | Behind "more", separate approval |
| Host/admin | Kick, rotate, stop. Remote admin is not in the MVP. | Host only |

- One role per client in the MVP; production may allow a set.
- Pointer and keyboard are the dangerous roles: the approval sheet must state
  "This lets the controller use your phone and desktop like you would."
- Remote input is **paused** whenever the phone is locked
  (`KeyguardManager.isDeviceLocked`) or remote play is not in the foreground
  indicator state; it resumes only by host action.
- A local-only panic action (notification action + in-app button + physical
  volume chord) revokes all input instantly, independent of any network message.

### 3.4 Expiry and revocation

| Item | Default | Notes |
|---|---|---|
| Join ticket | 120 s, single use | Multi-use only in party mode, still approved |
| Pending approval | 60 s | Then closed |
| Client token | Room lifetime, 12 h cap | Revocable, rotated on re-pair/role change |
| Idle connection | 30 s without ping/pong | Token stays valid |
| Room | Host close, 12 h, or 30 min idle | Tokens die with the room |
| Revocation | Immediate | Kick = 4003 + optional token revoke |

## 4. LAN vs tunnel

| Property | LAN direct | opentunnel |
|---|---|---|
| Transport | `ws://<lan-ip>:<port>` (no TLS) | `wss://<route>.<id>.opentunnel.xyz` (TLS terminates on the host) |
| App-level Noise | Mandatory | Mandatory (defense in depth; relay/domain trust) |
| Listener | Wi-Fi interface (not cellular, not 0.0.0.0 unless needed) | 127.0.0.1 only, reached by the tunnel client |
| Reachable by | Same L2/LAN | Anyone with the URL |
| Attacker position | ARP spoof / MITM / port scan | Internet + link leakage |
| Host IP privacy | Revealed to LAN clients | Hidden from visitors |
| Relay metadata | None | Visitor IPs, timing, volume, hostname |
| Latency | Lowest | Adds an RTT |
| Availability | Offline | Needs relay + internet |
| Origin to allow | `http://<ip>:<port>` (+ mDNS name if used) | `https://<route>.<id>.opentunnel.xyz` |
| In-page camera QR | Blocked (insecure context) | Allowed |

The payload can carry both endpoints: the client tries LAN with a short timeout,
then the tunnel. Security is identical because Noise is always required. The
tunnel listener must never be reachable from the LAN.

## 5. Host server hardening

### 5.1 Listener and HTTP

- App process only; explicit interface; loopback in tunnel mode; ephemeral or
  fixed port (e.g. 7380) shown in the UI.
- Only `GET`/`HEAD`; exact embedded-asset whitelist; no traversal, no directory
  listing.
- Exact `Host` allowlist on every request (DNS-rebinding defense).
- No CORS headers (same-origin only); reject Origin-less WS upgrades.
- Headers:
  `Content-Security-Policy: default-src 'none'; script-src 'self' 'wasm-unsafe-eval' 'nonce-<n>'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; worker-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'`
  (Rune's generated loader contains an inline script: inject a per-response
  nonce server-side or hash it; never `'unsafe-inline'`),
  `X-Content-Type-Options: nosniff`, `Cross-Origin-Opener-Policy: same-origin`,
  `Cross-Origin-Resource-Policy: same-origin`, `Referrer-Policy: no-referrer`,
  `X-Frame-Options: DENY`,
  `Permissions-Policy: camera=(), microphone=(), geolocation=(), usb=(), payment=()`,
  `Cache-Control: no-store` for HTML/join, immutable for hashed assets.
- HSTS only on the tunnel origin.
- WebSocket: path `/ws`, subprotocol `omadesk.v1`, binary only, no
  `Sec-WebSocket-Extensions` (no permessage-deflate), message cap, ping/pong.

### 5.2 Helper boundary

- The network layer may only enqueue validated events: pointer delta/buttons/
  wheel, gamepad slot report, key events from the keymap. It may never call `sh`,
  `capture`, `record`, `place` or any WM command.
- Per-slot gamepad ownership is checked in the app before calling the helper;
  rumble callbacks are routed only to the owning client.

### 5.3 Rate limits and quotas (MVP numbers)

| Limit | Value |
|---|---|
| WS handshakes per IP | 6/min, burst 3; global 32/min |
| Concurrent handshakes | 4 (CPU bound) |
| Handshake timeout | 10 s |
| Failed-handshake backoff | 1 s → 5 min per IP after 5 failures |
| Open connections | 16 total, 4 per IP (when known), 1 pending per IP |
| Pending approvals | 8 |
| Frame size | handshake ≤ 512 B, input ≤ 256 B, control ≤ 4 KiB |
| Input rate per client | pointer 240/s burst 480; gamepad 125/s; keyboard 30/s |
| Bandwidth | 32 KiB/s per client, 1 MiB/s total |
| Idle | ping 10 s, timeout 30 s |
| Session | 12 h max |

Tunnel mode hides visitor IPs by default (relay → host is loopback), so per-IP
limits collapse; rely on global caps and post-handshake per-client limits.
PROXY protocol is a production option only after strict parsing (the address is
not independently verified, so use it for rate limiting, never authorization).

### 5.4 Input validation and bounds

- Fixed binary layouts; version byte; unknown type → counted violation (close
  after 3).
- Pointer: x/y u16 normalized → host maps to display bounds and clamps; pressure
  u8; button mask 0x07; wheel i16 clamped per event; ≤ 10 touch slots.
- Gamepad: axes i16 clamped; triggers u8; hat 0..8 enum; button mask; state
  changes only; slot must equal the client's assigned slot.
- Keyboard: keys must map through `Keymap`; text ≤ 256 bytes, valid UTF-8, no
  control chars except Enter/Tab/Backspace/Escape; never passed to a shell.
- Sequence: u32 per direction, strictly increasing; duplicates dropped; huge gaps
  close the connection.
- Backpressure: motion is coalesced with oldest dropped; queues are bounded; slow
  clients are disconnected.
- Fuzz the parser and handshake framing in CI.

## 6. Key storage

| Where | What | How |
|---|---|---|
| Android host | X25519 static key, client tokens, tunnel identity/token | AES-256-GCM key in Android Keystore (StrongBox if available); encrypted blob in app-private storage; excluded from backup; zeroize buffers; never log |
| Android host | Join tickets, room secrets, session keys | Memory only; zeroized after use or room end |
| Browser client | Client X25519 static key, per-room token, pinned host fingerprint, role/expiry | `localStorage` under the origin; "Forget device" clears; never in the URL; cleared on revoke |
| QR/link | One-time join ticket only | Never a token |

Android Keystore does not support X25519, hence envelope encryption with a
Keystore AES key. Client storage is XSS-exposed by nature; CSP and the
no-third-party-JS rule are the real protection. Tokens are room-scoped and
revocable to bound theft.

## 7. Sequence diagrams

### 7.1 Create room, join, approve, issue token

```
Host app                                Client (browser/WASM)
   |  create room: room_id, host static key, role defaults
   |  mint ticket T (128-bit, 120 s, one-time)
   |  show QR / code / link  ------ scan/open ------>  parse payload, strip fragment
   |  <----------- WS upgrade (Host, Origin checked) ----+
   |  <=========== Noise XXpsk3, psk = HKDF(T) =========>
   |     (client static key visible to host after hs)     |
   |  <----------- hello{ver, label, want role} ---------+
   |  approval sheet: label, transport, role, SAS         |
   |  host taps Approve (role = GAMEPAD 1)                 |
   |  ------------ approved{role, slot, token, SAS} ----->
   |                                                     store token, show controls
   |  <========== encrypted input frames (seq) ==========
```

### 7.2 Resume after reconnect

```
Client: read stored {room, token, host_pub, role}
  -> WS upgrade (Origin/Host checks)
  -> Noise XXpsk3, psk = HKDF(token), client static key
Host: token record by client static (or token_id in an encrypted hello),
      constant-time check, not revoked, not expired, room matches
  -> approved{role, slot} (no approval sheet in smart mode when the token is valid)
  -> resume input in a fresh Noise session (old frames cannot replay)
```

### 7.3 Input frame path

```
WS frame -> app NetworkSession (bounded queue)
  -> decrypt (Noise transport nonce) -> sequence check -> schema/bounds check
  -> role check (VIEW/POINTER/GAMEPAD slot/KEYBOARD)
  -> rate limiter (per client) -> clamp to display bounds
  -> helper binder: Pointer.event / Gamepad.report / key event (whitelisted)
  -> uinput -> desktop
 (no path from here to sh/capture/WM)
```

### 7.4 Kick / revoke

```
Host: client list -> Kick
  -> close WS 4003 "revoked" -> remove/rotate token -> helper releases held buttons/keys
  -> client shows "host removed this controller", no auto-retry
Host: Stop remote play -> close all, revoke all, stop helper gamepads/pointer, stop listener
```

## 8. MVP vs production

**MVP (must ship)**

- Noise `XXpsk3` (fallback `NNpsk2` if the Kotlin side cannot parse psk3),
  128-bit ticket, one-time, 120 s, approval, roles VIEW/GAMEPAD/POINTER,
  per-client room-scoped token resume, host UI (QR/code/link, client list, kick,
  stop), LAN + tunnel, same-origin webapp, Host and Origin checks, CSP nonce,
  rate limits and bounds above, pause on lock, panic stop, Keystore-wrapped
  secrets, no secrets in logs.

**Explicitly out of the MVP:** short numeric codes, signed tokens, persistent
trusted devices, remote admin, screen view, multi-room, accounts.

**Production**

- `XKpsk3` resume with a pinned host static key; host-signed tokens bound to the
  client static key; PAKE (SPAKE2) **only** for short codes; per-role granularity
  (keyboard separate, admin); PROXY-protocol parsing for per-IP limits; token
  rotation and revocation list; audit log; proof-of-work on unauthenticated
  handshakes if abused; route rotation and tunnel privacy controls; CSP nonce
  pipeline; fuzzing and external crypto review; hybrid post-quantum PSK
  (ML-KEM in the psk slot) as a future upgrade; per-slot virtual gamepads with
  ownership and rumble caps.

## 9. Hand-offs

- **N3 (transport):** same-origin client in both modes; WS path `/ws`; tunnel
  listener loopback-only; LAN listener Wi-Fi only; payload carries both
  endpoints; no PROXY protocol in the MVP.
- **N4 (protocol):** handshake records length-prefixed in binary WS frames;
  transport envelope `[ver u8][type u8][flags u8][seq u32][ciphertext]`; roles
  and gamepad slots host-assigned; no strings in input; rate-limited rumble
  back-channel; remote pads named "Omadesk Remote Pad n".
- **N5 (Android host):** network server in the app process; approval UI and
  foreground indicator; Keystore envelope encryption; helper whitelist;
  multi-gamepad slots excluded from hardware-gamepad detection.
- **N7 (WASM client):** `snow` + `getrandom/js` (confirm the Rune glue); token in
  `localStorage`; strip the URL fragment; CSP-compatible bundle; reconnect
  backoff with jitter; no auto-retry on auth failure.

## 10. Open risks / questions

1. Client-code integrity when the client is served by the host through the
   tunnel: the domain operator is in the HTTPS trust boundary. LAN pairing
   avoids it; the remote-mode limitation must be documented.
2. `noise-java` must parse `XXpsk3`; verify early and fall back if not.
3. WASM RNG: confirm `getrandom/js` works in the Rune web build.
4. opentunnel client on Android (Rust SDK cross-compile vs CLI) is an N2/N5
   dependency.
5. Pointer/keyboard roles are inherently full control; UX safeguards are the
   only real limit.
6. Approval fatigue in a party setting; multi-use tickets increase it.
7. Multi-controller gamepad slots need ownership tracking to avoid cross-slot
   injection.
8. The tunnel hostname is public in CT logs; route names are random but are not
   authentication.

Process note: Gemini was consulted once as required; it returned an empty answer
after the soft wait and then timed out, so no Gemini input is folded into this
document.
