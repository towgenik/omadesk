# Remote Play Architecture (N8 synthesis)

Status: architecture recommendation, 2026-12-23. Inputs: N3 transport, N4 protocol v0.1, N5 host
integration, N6 security/pairing, N2 opentunnel research, N1 Rune toolchain note, and a 14.4 KB Gemini
advisory (untrusted, used only where it survived cross-checking against the local reports).

## Companion documents

- [Remote play protocol](remote-play-protocol.md) - N4 binary protocol and session model v0.1
- [Remote play security](remote-play-security.md) - N6 pairing, roles, threat model, limits
- [Remote play host integration](remote-play-host-integration.md) - N5 Android host design
- [Remote play client design](remote-play-client-design.md) - N7 Rune/WASM client design

## Decision table

| Area | Decision | Why |
| --- | --- | --- |
| Transport | Binary WebSocket, same-origin served: `ws://` on LAN, `wss://` through opentunnel | opentunnel is TCP-only; one codec everywhere; input is < 5 KB/s/client |
| LAN fast path | WebRTC DataChannel deferred until measured WS LAN p95 > 35 ms | org.webrtc/str0m on the Kotlin host is heavy for ~1-2 ms of HOL savings; measure first |
| Fallback | Same WS protocol; client races LAN vs tunnel endpoint at join | No second protocol to maintain |
| Topology | App-process `RemoteHostService` (FGS) owns HTTP/WS server, sessions, tunnel child; uid-2000 helper owns only uinput/uhid | Lifecycle and network stay in the sandboxed app; helper stays a dumb input executor |
| Tunnel | `opentunnel-cli` shipped as `libopentunnel.so`, exec'd from `nativeLibraryDir`, supervised by the FGS, forwarding `127.0.0.1:8787` | Cert private key lives in app storage; uid 2000 cannot read it |
| Client delivery | Host serves the Rune/WASM page itself; client uses `ws(s)://<location.host>/ws` | Removes mixed-content problems in both modes |
| Protocol | N4 v0.1: CTRL reliable stream + DATA frames, full pad snapshots, cumulative touch counters, u16 seq | Loss self-heals; 19-31 B per input frame |
| Security | Noise XXpsk3 over WS in BOTH transports; one-time 128-bit ticket (120 s) + host approval + 32 B resume token | LAN `ws://` has no TLS; relay/domain must not be trusted; one crypto path |
| Roles | VIEW / GAMEPAD(slot) / POINTER / KEYBOARD, host-enforced | Friends default to gamepad; pointer and keyboard are dangerous |
| Multi-controller | 1 uinput Xbox pad per slot (UINPUT_ID = 9+slot), one TOUCH lease holder, per-slot rumble routing | Games need distinct devices; one pointer avoids cursor fights |
| WASM boundary | WASM: Rune UI + codec + math + Noise (`snow`); JS glue (~4 KB): WS, Gamepad API, pointer/key events | Hot path is event-driven, never the Rune render loop |
| WASM budget | Provisional pass <= 1.5 MB Brotli total, hot chunk <= 600 KB; fail > 3 MB | **Pending N1's measured `web-hello` size** - Phase-0 spike |
| Reconnect | 10 s slot grace + 10 min resume token | Mobile Wi-Fi blips; token survives longer than the slot hold |
| MVP phases | P0 spikes -> P1 LAN MVP -> P2 tunnel + friends -> P3 v2 | Prove latency and the tunnel gate before UI polish |

## Topology

```
Browser (Rune/WASM client)                 Browser (friends)
  |  ws://<lan-ip>:8787/ws                   |  wss://<route>.<id>.opentunnel.xyz/ws
  |                                         v
  |                             opentunnel relay (blind TLS; SNI only)
  |                                         |  bridge WSS
  |                                         v
  |                             opentunnel-cli child (app uid, on phone)
  |                                         |  TLS terminates here -> plaintext
  |                                         v
  +--------------------------> RemoteHostService (FGS, app process, Ktor CIO :8787)
                                 |- GET / (Rune assets from assets/remote/)
                                 |- GET /ws (Noise XXpsk3, sessions, roles, slots)
                                 |- SessionRegistry / PlayerSlots / InputRouter
                                 '- RemoteTunnel (child supervisor) + RemoteDiscovery (mDNS, optional)
                                         |  existing HelperProvider binder
                                         v
                                 omadesk_shell helper (uid 2000)
                                 |- Pointer (uinput mouse)
                                 '- GamepadHub (N x uinput Xbox pads, per-slot FF_RUMBLE)
```

- LAN listener binds the Wi-Fi interface (not 0.0.0.0 unless needed); tunnel-only mode binds
  127.0.0.1:8787 and is reached solely through the tunnel client.
- No desktop relay in the product path (developer shortcut only: `opentunnel route add
  <phone-lan-ip>:8787` on a PC).
- Note: Omadesk's zero-telemetry invariant needs an explicit opt-in exception for this feature
  (opentunnel is an external network call).

## Transport and latency budget

**Primary: binary WebSocket.** Works on LAN and through opentunnel by construction. `TCP_NODELAY`
on both ends, no permessage-deflate, no app-level batching beyond the protocol tick.

**LAN fast path (deferred):** WebRTC DataChannel (unordered, `maxRetransmits: 0`) only if experiment 1
shows WS LAN p95 > 35 ms. Mixed content is already solved by same-origin serving, so RTC is a pure
latency upgrade, not a correctness requirement.

**Measured opentunnel baseline (N2, laptop near relay, 2026-12-23):** Fly anycast RTT 24-27 ms; WS
small-message RTT min 48.1 / p50 51.6 / p90 55.9 / max 57.6 ms; new HTTPS connections mostly
0.11-0.24 s but bimodal spikes to 1.4-2.8 s; HTTP/1.1 only (no ALPN h2). Keep the connection warm;
expect mobile RTT worse than this baseline. Exact live numbers for the phone path are a Phase-0 spike
item.

Budget (event -> uinput write):

| Stage | LAN | Tunnel |
| --- | --- | --- |
| capture/JS | 1-4 ms | 1-4 ms |
| encode (WASM) | < 0.1 ms | < 0.1 ms |
| network one-way | 1-3 ms | 20-60 ms (+ relay RTT) |
| host dispatch + binder + uinput | 1-2 ms | 1-2 ms |
| **target p50** | **4-10 ms** | **40-70 ms** |
| **target p95** | **<= 20 ms** | **<= 150 ms** |
| **jitter target** | **<= 8 ms** | **<= 60 ms** |
| input age p99 | < 30 ms | < 200 ms |

Tunnel TCP head-of-line blocking under 1-2% loss is the known risk (expect 200-500 ms stalls at
60 Hz); the adaptive 30/20 Hz rate and drop-oldest policy are the mitigations. This must be measured
(experiment 2), not assumed.

## Protocol summary (N4 v0.1)

Full spec: `/tmp/opencode/n4-remote-protocol-spec.md` (room #44). Essentials:

- Two channels over one WS connection: **CTRL** reliable ordered (`u8 type | u16 len | payload`,
  max 4 KiB) and **DATA** frames (`u8 type | u8 client_id | u16 seq` + body).
- **INPUT** hot path: one frame per client per tick bundling all roles via a presence byte.
  Touch record = cumulative `dx/dy/scroll/hscroll` totals (i16) + buttons/flags (10 B). Pad record =
  full Q15 snapshot, 4x i16 sticks, u8 triggers, u16 buttons+dpad (12 B). Frame = 19 B touch-only,
  21 B pad-only, 31 B both.
- Staleness: u16 serial arithmetic, latest frame wins, depth-1 jitter buffer (no added delay).
  Touch deltas are diffs of cumulative totals, so any gap self-heals; pad is a snapshot.
- CTRL catalog: HELLO/WELCOME/JOIN/JOIN_OK/CONFIG/CLIENT_STATE/SLOT_ASSIGN/BYE/ERROR/RESUME/
  RESUME_OK/PING/PONG/KEY_EVENT/TEXT_INPUT/GESTURE/PAD_CONFIG (spec section 5).
- Keepalive 250 ms idle; watchdog 1 s -> exact neutralization (sticks center, triggers 0, buttons 0,
  hat 0, mouse buttons up, held keys released, rumble stop). Slot grace 10 s; resume token 10 min.
- Bandwidth: ~32-38 kbps/client; 8 pads + touchpad ~260-310 kbps.
- Shared Rust crate `omadesk-remote-proto` (no_std, zero-alloc) and a Kotlin mirror with shared
  golden byte vectors in `app/src/test`.

## Rune/WASM boundary

- **WASM (Rust):** Rune UI (join, lobby, controller skins, roster, RTT pill), N4 codec, deadzone/curve
  math, Noise XXpsk3 via `snow` (needs `getrandom/js`), sequence/RTT/reconnect state.
- **JS glue (~4 KB):** WebSocket (`binaryType=arraybuffer`), `navigator.getGamepads()` polling on rAF,
  pointer/touch/wheel/key listeners, fullscreen/orientation lock, clipboard, `visibilitychange`.
  Pass ArrayBuffers and flat numbers - no per-frame JS objects.
- **Hot path:** a separate wasm-bindgen export driven by DOM events and rAF batching; it never waits
  on Rune's render loop.
- **Build prerequisites:** Rust toolchain (Rune pins 1.99.1; N1 built with stable), `wasm32-unknown-unknown`,
  `wasm-bindgen-cli 0.2.129` (matches Rune's Cargo.lock), Python 3.11+, then
  `scripts/web-build.sh <pkg> --out ...`. Build with `default-features = false` (no embedded fonts,
  no PNG/SVG codecs), JSPI disabled for Safari/Firefox/Chromium<137 compatibility, `--size` for the
  release preset, `--split` for the controller hot chunk, `--size-report` for a per-crate breakdown.
- **Size budget:** provisional pass <= 1.5 MB Brotli total and hot chunk <= 600 KB; fail > 3 MB.
  Gemini's < 180 KB gzip target is not credible with Rune's renderer + ICU tables; N1's measured
  `web-hello` number is the floor and has not been posted yet - **Phase-0 spike**.

## Android host modules (N5)

New package `app/src/main/java/dev/omadesk/remote/`:

| File | Responsibility |
| --- | --- |
| `RemoteHostService.kt` | FGS lifecycle (`specialUse`, PairingService pattern), notification, wakelocks, start/stop |
| `RemoteServer.kt` | Ktor CIO on :8787: static assets, `/ws`, `/health`, Host/Origin checks |
| `RemoteProtocol.kt` | N4 frame codecs (pure Kotlin, JVM-tested) |
| `RemoteSession.kt` | Per-client socket, caps, role, slot, Noise state, heartbeat, send queue |
| `PlayerSlots.kt` | Slot allocation/release, mapping to ShellClient pad slots (pure Kotlin, tested) |
| `RemoteInput.kt` | Routes validated events to `ShellClient.pointer/gamepadSlot/key`; per-client release |
| `RemoteTunnel.kt` | opentunnel child supervision, route URL parsing, restart backoff |
| `RemoteDiscovery.kt` | Optional mDNS `_omadesk._tcp` (browsers cannot use it; not on the join path) |
| `RemoteQr.kt`, `RemoteUi.kt`, `RemotePrefs.kt` | QR/code/link UI, Settings card, preferences |

Helper changes:

- New `shell/GamepadHub.kt` + `GamepadSlot` (replaces singleton `Gamepad`; `GamepadHid.kt` stays as
  pure protocol helpers). Each slot owns its own `uinput -` process, stdout FF reader, InputDevice
  descriptor, display association and state.
- `ShellServer.kt`: `gamepad_slot_start/stop/status`, `gamepad_stop_all`; `TRANSACT_GAMEPAD` gains a
  slot; rumble callback becomes `{slot, strong<<16|weak}`; `VERSION` 1 -> 2; stop-all on binder death.
- `ShellClient.kt`: per-slot caches; `onRumble(slot, strong, weak)` (update TouchpadActivity).

Tunnel specifics: cross-compile `opentunnel-cli` for `aarch64-linux-android`, package as
`jniLibs/arm64-v8a/libopentunnel.so` (needs `extractNativeLibs=true`; W^X blocks exec from app data),
exec from `applicationInfo.nativeLibraryDir`, set `HOME`/`XDG_DATA_HOME` to `filesDir`, run
`opentunnel serve` for `127.0.0.1:8787`, parse the printed route URL, restart with backoff, kill on
stop. Fallback if exec is blocked: native Kotlin implementation of the documented protocol
(N2's recommendation: 4 API calls + bridge WS + local `SSLServerSocket` with in-memory PKCS12), or a
desktop relay for development.

Permissions: the manifest already has INTERNET, network/Wi-Fi/multicast, FGS, notifications and
vibrate; only `WAKE_LOCK` is missing. While >= 1 client: `PARTIAL_WAKE_LOCK` + `WifiLock
(WIFI_MODE_FULL_HIGH_PERF)`; release on last disconnect; idle stop after N minutes.

## Multi-controller

- Wire ids: `client_id` u8 0..15, `player_slot` 0..7, `role` bitmask (TOUCH_MOUSE, TOUCH_KEYBOARD,
  GAMEPAD, HAPTICS_RX). Max 16 clients, max 4-8 pads (MVP 4, `MAX_PADS` configurable).
- **One uinput Xbox pad per slot** ("Omadesk Remote Pad n", `UINPUT_ID = 9+slot`, lazy creation).
  AOSP `EventHub.assignDescriptorLocked` appends a nonce when vid/pid collide, so N identical pads
  get distinct descriptors - verify on HyperOS with `getevent -pl` / `dumpsys input`; fallback is
  distinct names or uhid.
- **Pointer arbitration:** exactly one TOUCH lease holder (mouse + keyboard). Default slot 0; host UI
  can transfer. On transfer or drop, release all held keys and buttons of the previous owner.
- Rumble: per-slot FF JSON -> binder -> app -> owning client over WS (best-effort, <= 20 Hz).
- Disconnect/kick/watchdog: neutralize that client's pad, mouse buttons and keys immediately; hold the
  slot 10 s; resume token valid 10 min.
- Roster chip: P1..P4(+), label, RTT, role, kick/reassign.

## Pairing and security (N6)

- **One crypto path for both transports: Noise `XXpsk3` (`Noise_XXpsk3_25519_ChaChaPoly_SHA256`) over
  the WS connection, mandatory even on LAN.** Rust/WASM uses `snow` + `getrandom/js`; Kotlin uses
  `noise-java` (verify it parses `XXpsk3`; fallback `NNpsk2` or the XXpsk3 state machine over
  BouncyCastle primitives with official test vectors). Adds only tens of KB to the WASM bundle.
  TLS through opentunnel is transport security, not the auth layer.
- **Ticket:** 128-bit random, `psk = HKDF-SHA256(ticket, salt=room_id, info="omadesk/join/v1")`,
  120 s TTL, single use (multi-use only in party mode), consumed atomically on the host. Never
  persisted; zeroized after the handshake.
- **Approval:** host sheet shows client label, transport, requested role and a SAS phrase derived
  from the handshake hash; default deny; 60 s timeout; max 8 pending.
- **Per-client token:** 32 B random + 8 B `token_id` issued inside the encrypted channel on approval;
  stored Keystore-encrypted (AES-256-GCM envelope - Noise needs the raw PSK); resume derives
  `psk = HKDF(token, salt=room_id, info="omadesk/resume/v1")` and host checks the stored client
  static key. Room-scoped, 12 h cap, rotated on re-pair.
- **Roles (host-enforced):** VIEW (roster only), GAMEPAD(slot) (default for friends), POINTER (every
  time or per trusted device), KEYBOARD (separate approval, behind "more"). Remote input pauses when
  the phone is locked; local panic stop (notification action + in-app button) revokes instantly.
- **Server hardening:** exact Host allowlist (DNS rebinding), Origin required on WS upgrades, no CORS,
  CSP with per-response nonce (`wasm-unsafe-eval` needed for Rune's loader), no-referrer, nosniff,
  frame deny, binary-only `/ws` with subprotocol `omadesk.v1`, no compression.
- **Rate limits (MVP):** WS handshakes 6/min/IP (global 32/min), 4 concurrent handshakes, 10 s
  handshake timeout, 16 open connections (4/IP), input caps pointer 240/s, gamepad 125/s, keyboard
  30/s, frame caps 512 B handshake / 256 B input / 4 KiB control, 30 s idle timeout, 12 h session cap.
- **Short codes:** a 6-8 char code is only safe as a real PAKE (SPAKE2, RFC 9382) - production
  feature. MVP uses the full 128-bit ticket in QR/link/copy code.
- **What the relay sees:** SNI `<route>.<id>.opentunnel.xyz`, ciphertext size/timing, visitor IP
  (PROXY protocol optional but unverified - rate limiting only, never authorization). It cannot read
  inputs because Noise runs end-to-end through it.
- **Known limitation:** the client JS is served by the host through the tunnel, so the tunnel-domain
  operator is in the HTTPS trust boundary (could impersonate and serve modified JS). LAN pairing
  avoids it; document it for remote mode.

## Join link / QR format

One payload, three carriers (N6):

```
magic "OMD" | ver u8 | room_id u64 | expiry u32 | flags u8 (multi-use, approval)
| lan_endpoint? (ip u32 + port u16) | tunnel_host? (len u8 + hostname) | ticket[16]
```

base64url-encoded, then:

- **QR:** `http://<lan-ip>:8787/join#<payload>` or
  `https://<route>.<id>.opentunnel.xyz/join#<payload>` (auto-rotates on expiry; phone camera app opens
  it - no in-page camera needed).
- **Copy/paste code:** `OMD1-XXXX-XXXX-...` grouped with a 4-char checksum.
- **Share link:** the same URL via `ACTION_SEND`.

The fragment is never sent to the server, never in `Referer` or relay logs, and is stripped with
`history.replaceState` after the client reads it. No long-lived secret ever appears in a QR, link or
code - only the one-time ticket.

## MVP phases

- **P0 - spikes (1-2 days):** (a) opentunnel binary exec from `nativeLibraryDir` on HyperOS + cert
  issuance + external browser reachability (GATE 0); (b) Rune web build measured size; (c) WS echo
  over the tunnel with netem 1-2% loss + 40 ms RTT; (d) N identical uinput pads recognized on device.
  Exclude: everything else.
- **P1 - LAN MVP (1 week):** `RemoteHostService` + Ktor :8787 + Rune assets, Noise XXpsk3 + ticket +
  approval, roles VIEW/GAMEPAD/POINTER, 1 remote client + local pad, 2 pad slots, rumble routing,
  QR/copy URL, client list/kick. Exclude: tunnel, multi-client, mDNS, iOS.
- **P2 - Tunnel + friends (1 week):** opentunnel child + share link, LAN/tunnel race, 4 clients,
  player-slot management UI, reconnect 10 s/10 min resume, battery/idle policy. Exclude: WebRTC,
  8 players, clipboard/files, audio.
- **P3 - v2:** WebRTC LAN fast path if measured p95 > 35 ms, 8 pads, PAKE short codes, uhid
  controller identities, pointer-lease UI, clipboard/file transfer, iOS Safari hardening, audio
  monitor (WebRTC only - opentunnel is TCP-only).

## Top de-risking experiments

Gate 0 (before all): **opentunnel on Android.** Exec `libopentunnel.so` as app uid, route to
127.0.0.1:8787, connect from an external browser. Pass: reachable, cert issued, 60 min no drops.
Fail: SELinux/exec or cert storage blocked -> native Kotlin client (N2 plan B) or desktop relay.

| # | Experiment | Pass | Fail |
| --- | --- | --- | --- |
| 1 | Input-to-uinput latency, LAN, 10k events, 5 GHz Wi-Fi | p50 <= 10 ms, p95 <= 20 ms, jitter <= 8 ms | p95 > 35 ms |
| 2 | Tunnel under loss: LTE + netem 1-2% loss + 40 ms RTT, 30 min | p50 <= 70 ms, p95 <= 150 ms, jitter <= 60 ms, 0 disconnects, reconnect <= 3 s | p95 > 180 ms or TCP HOL stalls > 200 ms at 60 Hz |
| 3 | WASM size + cold load, `--size --size-report`, throttled 4G | <= 1.5 MB Brotli total, hot chunk <= 600 KB, interactive <= 1.5 s | > 3 MB or > 3 s |
| 4 | Host battery/thermal/OEM survival: 30 min active (2 clients), 30 min idle-with-tunnel, screen off | <= 5%/h active, <= 2%/h idle, no OEM kill in 30 min | > 10%/h or killed |
| 5 | 4-player injection load: 4x60 Hz + pointer 120 Hz, 10 min, abrupt tab kills | helper CPU < 15%, zero stuck buttons/keys, P1-P4 distinguishable | any stuck input or slot collision |

## Open questions / risks

1. **WASM size (Phase-0):** N1's measured `web-hello` size has not been posted; the 1.5 MB budget is
   provisional until then.
2. **opentunnel on Android:** no upstream Android binary (cross-compile required); exec from
   `nativeLibraryDir` on HyperOS unverified; `extractNativeLibs=true` needed.
3. **opentunnel service shape:** HTTP/1.1 only (no h2/ALPN), free shared relay with no SLA, 30
   tunnels/hour/address, new HTTPS connections can spike to 1.4-2.8 s - keep the socket warm and
   reconnect aggressively.
4. **TCP HOL through the tunnel** under cellular loss (experiment 2); no UDP escape hatch.
5. **Noise toolchain:** `noise-java` must parse `XXpsk3`; `getrandom/js` must work in Rune's WASM.
6. **OEM behavior:** HyperOS doze/FGS killing and Wi-Fi power save; multiple identical uinput pads on
   OEM InputReader (AOSP says descriptors are unique; verify).
7. **Helper ABI across app updates:** slot-aware TRANSACT_GAMEPAD requires VERSION ping + helper
   restart after update.
8. **Pointer/keyboard roles are full host control:** approval UX, visible indicator, lock pause and
   panic stop are the only real safeguards.
9. **Client-code integrity in tunnel mode:** the tunnel-domain operator is inside the HTTPS trust
   boundary; LAN pairing avoids it.
