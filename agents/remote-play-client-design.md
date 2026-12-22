# Omadesk Remote Client (N7) — Rune / Rust→WASM architecture

Status: client design, 2026-12-23, for the `omadesk-remote` room. This is a design-only
document; no app code is changed.
Companion docs: N8 synthesis `agents/remote-play-architecture.md`, N4 protocol
`/tmp/opencode/n4-remote-protocol-spec.md`, N5 host `/tmp/opencode/remote-host-design-N5.md`,
N6 security `/tmp/opencode/n6-remote-security-report.md`.

Alignment with N8/N3: same-origin binary WebSocket is the primary transport (`ws://` on the LAN
page, `wss://` through opentunnel); WebRTC DataChannel is an optional later LAN fast path only if
measured WS LAN p95 > 35 ms; Noise `XXpsk3` is mandatory over both; the wire format is N4 v0.1;
join is native-camera QR / pasted link / copy code. The one refinement this doc makes to N8's
WASM boundary is that WS, pointer, gamepad and fullscreen stay in Rust via web-sys instead of a
~4 KB JS glue layer - see §2.

## 0. Decisions in one table

| Area | Decision |
| --- | --- |
| UI framework | Rune, pinned to `dev` rev `c62320682976b6886bfdcc3145913c95ab4bb96e` (same pin N1 uses); web target via wasm-bindgen |
| Language split | 100% Rust→WASM. Handwritten JS only: `sw.js` (service worker), and at most a ~20-line `inline_js` shim for APIs web-sys lacks |
| Shell UI (join/lobby/settings/HUD) | Rune declarative views |
| Active play surface | Dedicated 2D `<canvas>` overlay ("PadCanvas") in Rust/web-sys, 60 Hz; Rune stays ≤30 Hz while playing |
| Touch capture | Our own `PointerEvent` listeners with `setPointerCapture` + `touch-action:none`; never Rune gesture routing for the pad |
| Protocol | N4 v0.1: CTRL reliable stream + DATA frames, full pad snapshots, cumulative touch counters, `u16` seq |
| Transport MVP | Binary WebSocket, same-origin: `ws://` on the LAN page, `wss://` through opentunnel; WebRTC DataChannel as LAN fast path only if measured WS LAN p95 > 35 ms |
| Crypto | Noise `XXpsk3` over the WS in both transports (N6); 128-bit one-time ticket in the fragment, 32 B resume token; `snow` + `getrandom` wasm_js |
| JSPI | Disabled: `default-features = false` on Rune, never enable `jspi` (Safari/Firefox/Chromium<137); `spawn_local` + our own rAF |
| Sampling | Event handlers store latest sample only; one rAF tick computes and coalesces at 60 Hz |
| Sending | 60 Hz default, adaptive 30/20 Hz on loss/backpressure; 250 ms keepalive; drop stale input, never queue it |
| Join | Native-camera QR is the primary scan (opens URL); in-app camera only on HTTPS; paste link/code always works |
| Hosting | Host serves static+WS on one port (LAN HTTP and via opentunnel HTTPS); same bundle also deployable to a static CDN |
| Size budget | See §11; `--size` release build, brotli transfer budget, hard cap enforced in CI |

## 1. Platform facts this design rests on

- Rune's web target renders one app canvas through WebGPU, with the CPU renderer (`CpuPainter`) as fallback. The WebGL2 GPU renderer is retired. WebGPU is async-initialized; the runtime stays on the main thread and requests frames only while work is pending.
- Rune web builds use `scripts/web-build.sh PACKAGE [--size] [--split]`; output is `index.html`, `loader.js`, `app.js`, `app_bg.wasm`, `snippets/<crate>-<sha256>/`, fonts. Serve over HTTPS (localhost HTTP is fine for dev). `.wasm` must be `application/wasm`.
- CSP: `script-src 'wasm-unsafe-eval'` is required for the wasm probe. Rune generates an inline preload script in `index.html`; that needs a hash or nonce (or our own page with `--no-html`).
- Rune's default `jspi` feature must stay off for Safari/Firefox/Chromium<137 (`default-features = false`, never enable `jspi`). Use `spawn_local` + `AppHandle::update_if` instead of `rune::task` fibers.
- `AppSpec::setup(fn(&mut S, Waker))` gives us `Waker = Arc<dyn Fn() + Send + Sync>`, and `AppSpec::poll(fn(&mut S, f64, &mut Tx) -> bool)` runs at frame start. This is the cheap wake path for our own rAF loop and WebSocket callbacks: no per-tick boxed `update` closure.
- `AppHandle::update_if` requires a `Send + 'static` closure; only capture `Send` payloads (snapshot bytes, primitives, the handle itself). Input state stays in `thread_local!`.
- The full-window Rune canvas already has `touch-action:none`; our overlay canvas must set it too, plus `overscroll-behavior:none`, `user-select:none`, `-webkit-touch-callout:none`.
- opentunnel.xyz is a blind TLS/TCP tunnel: no UDP. Therefore through the tunnel only TCP transports work (WebSocket/HTTP). WebTransport/QUIC and WebRTC-UDP are LAN-only paths.
- Camera (`getUserMedia`), service workers and screen Wake Lock require a secure context (HTTPS, or localhost). A page served by the phone over plain LAN HTTP has none of them. QR scanning by the phone's native camera app is not affected.

## 2. WASM vs JS boundary

Everything with logic lives in WASM:

| Concern | Implementation |
| --- | --- |
| UI, layout, theming | Rune views in Rust |
| Pad rendering | Rust → `CanvasRenderingContext2d` via web-sys |
| Pointer/touch, keyboard, visibility | Rust → web-sys event listeners |
| WebSocket / WebRTC / WebTransport | Rust → web-sys |
| Camera preview + QR decode | Rust → web-sys `MediaDevices`, 2D canvas `getImageData`, `rqrr` crate |
| Vibration / Wake Lock / storage | Rust → web-sys (`Navigator::vibrate`, `WakeLock`, `Storage`) |
| Time, rAF, timers | Rust → web-sys `Performance`, `requestAnimationFrame` |
| Protocol encode/decode | Rust `omadesk-remote-proto` (`no_std`, zero-alloc) |

Handwritten JS, kept intentionally tiny:

1. `web/sw.js` — service worker (must be JS; only precache/update logic, no app logic).
2. Optional `inline_js` shims only if a browser API is missing from web-sys; none is expected today (checked web-sys 0.3.106: PointerEvent incl. `getCoalescedEvents`, WebSocket, RtcDataChannel, MediaDevices, WakeLock, vibrate, Gamepad, WebTransport all exist).
3. Rune-generated `loader.js`/`app.js` and the wasm-bindgen snippets are build output, not our code.

No `eval`, no `new Function`, no third-party JS in the app shell. CSP allows only `'self'` + `'wasm-unsafe-eval'`.

This deliberately differs from N8's "JS glue ~4KB for WS/Gamepad/pointer/fullscreen": web-sys already exposes all of those, so the glue is not needed and the hot path stays in Rust. The only JS we own is the service worker; the Rune loader/wasm-bindgen output is generated. If a specific API is missing, an `inline_js` shim of ≤20 lines is the escape hatch, reviewed like any other code.

## 3. Proposed directory tree

```
remote/
├── Cargo.toml                          # [workspace] members = crates/*, resolver = "2"
├── rust-toolchain.toml                  # 1.99.1 (Rune pin) + wasm32-unknown-unknown
├── .cargo/config.toml                   # wasm32 target; getrandom wasm_js cfg for the noise feature
├── crates/
│   ├── proto/                          # omadesk-remote-proto (shared with Kotlin host)
│   │   ├── Cargo.toml                  # no_std, zero deps
│   │   ├── src/lib.rs
│   │   ├── src/consts.rs               # PROTO_VERSION, MAX_DATAGRAM, KEEPALIVE_MS...
│   │   ├── src/ids.rs                  # SessionId, ClientId, SlotId, Role bits
│   │   ├── src/codec.rs                # fixed LE read/write, seq_newer, varint-free
│   │   ├── src/input.rs                # InputFrame, TouchState, PadState
│   │   ├── src/ctrl.rs                 # Hello/Welcome/Join/JoinOk/Config/Key/Text
│   │   ├── src/feedback.rs             # Rumble, Haptic, PingD/PongD, Stats
│   │   ├── tests/golden.rs
│   │   └── vectors/*.json              # shared golden byte vectors (Rust + Kotlin)
│   ├── input/                          # omadesk-remote-input (pure Rust, native tests)
│   │   ├── Cargo.toml                  # depends: proto only (or none)
│   │   └── src/
│   │       ├── lib.rs
│   │       ├── contact.rs              # Contact table, pointer ids, cancel/cleanup
│   │       ├── zone.rs                 # ZoneId, normalized rects, layer presets
│   │       ├── stick.rs               # floating origin, deadzone, expo, Q15
│   │       ├── dpad.rs                # 4/8-way with hysteresis
│   │       ├── trigger.rs             # analog trigger from drag/pressure
│   │       ├── touchpad.rs            # relative motion, tap/scroll, accumulators
│   │       ├── pad.rs                 # full pad state machine, layers, snapshots
│   │       └── snapshot.rs            # Copy snapshot for render + send
│   └── client/                         # omadesk-remote-client (cdylib + rlib)
│       ├── Cargo.toml
│       ├── src/lib.rs                  # wasm_bindgen(start) entry; native re-export
│       ├── src/main.rs                 # native headless runner (Rune tooling)
│       ├── src/app.rs                  # AppSpec wiring: setup/poll/view/on_ready/on_quit
│       ├── src/state.rs                # view state + route enum
│       ├── src/clock.rs                # tick accumulator, monotonic time
│       ├── src/screens/
│       │   ├── join.rs                 # paste link/code, QR button, endpoint chips
│       │   ├── lobby.rs                # player name, slot list, ready, host info
│       │   ├── controller.rs           # shell around PadCanvas + HUD
│       │   ├── keyboard.rs             # text input / special keys
│       │   ├── settings.rs             # sensitivity, deadzone, haptics, layout
│       │   └── diagnostics.rs          # ping/jitter/loss, transport, build id
│       ├── src/ui/
│       │   ├── theme.rs                # tokens; mirrors Omadesk dark/light accents
│       │   ├── components.rs           # buttons, chips, sheets, status pills
│       │   └── layout.rs               # safe-area + responsive helpers
│       ├── src/pad/
│       │   ├── mod.rs
│       │   ├── canvas.rs               # overlay <canvas>, DPR sizing, dirty rects
│       │   ├── hit.rs                  # zone hit-test from snapshot layout
│       │   ├── draw.rs                 # sticks/dpad/buttons/triggers at 60 Hz
│       │   └── chrome.rs               # rumble glyph, slot badge, latency dot
│       ├── src/platform/
│       │   ├── mod.rs                  # cfg(wasm32) re-exports; native no-ops
│       │   ├── raf.rs                  # our rAF loop + Closure ownership
│       │   ├── pointer.rs              # capture-phase pointer listeners
│       │   ├── keyboard.rs             # code→Android keycode table
│       │   ├── camera.rs               # getUserMedia lifecycle
│       │   ├── qr.rs                   # video frame → rqrr decode
│       │   ├── vibrate.rs               # rumble → navigator.vibrate
│       │   ├── wakelock.rs              # screen wake lock
│       │   ├── storage.rs              # settings + last endpoint
│       │   └── visibility.rs           # hidden/visible neutralization
│       ├── src/net/
│       │   ├── mod.rs
│       │   ├── link.rs                 # parse/build join links, fragment handling
│       │   ├── ws.rs                   # binary WebSocket, reconnect, bufferedAmount
│       │   ├── webrtc.rs               # optional data channel fast path
│       │   ├── join.rs                 # HELLO/JOIN/RESUME state machine
│       │   ├── stats.rs                # RTT min-filter, jitter, loss estimate
│       │   └── backpressure.rs
│       ├── scenes/                    # headless snapshot scenes (join, lobby, pad...)
│       └── scripts/                   # Rune --script JSON (tap/paste/connect)
├── web/
│   ├── index.html                     # our page: canvas id, viewport-fit=cover, theme
│   ├── manifest.webmanifest
│   ├── sw.js                          # precache shell, versioned, network-only WS
│   ├── icons/{192,512,maskable}.png
│   ├── _headers                       # CSP + cache headers for static CDN
│   └── fonts/                         # optional subsetted WOFF2 if QA needs embedded fonts
├── scripts/
│   ├── build-web.sh                   # Rune web-build.sh + copy web/ + stamp version
│   ├── serve-dev.sh                   # http.server + mock host WS
│   ├── mock-host/                     # native Rust WS host implementing proto for dev
│   ├── smoke-web.sh                   # headless Chromium smoke + console/error gate
│   └── size-budget.sh                 # brotli size gate, fails CI over budget
├── docs/
│   ├── architecture.md
│   ├── input.md
│   ├── testing.md
│   └── protocol.md                    # links N4 spec, mirrors vectors
└── .github/workflows/client.yml       # test + wasm build + size gate
```

The host (Kotlin) side stays in `app/`; only `proto/vectors` and the link format are shared contracts.

## 4. Cargo dependencies

`crates/client/Cargo.toml` (sketch):

```toml
[lib]
crate-type = ["cdylib", "rlib"]

[dependencies]
omadesk-remote-proto = { path = "../proto" }
omadesk-remote-input = { path = "../input" }

[target.'cfg(target_arch = "wasm32")'.dependencies]
rune = { git = "https://github.com/anomalyco/rune", rev = "c62320682976b6886bfdcc3145913c95ab4bb96e", default-features = false, features = [
  "a11y-tree", "cpu-boot", "partial-damage", "retained-paint", "text-edit", "web-browser",
  # no embedded fonts by default (N8): browser platform face first; add "embedded-sans" only
  # if visual QA demands it, with a subsetted Inter WOFF2 loaded after frame 1
  # only when used: "css-grid", "virtual-list", "layer-effects", "json", "svg", "png"
] }
wasm-bindgen = "=0.2.129"       # exact: must match the wasm-bindgen CLI version
wasm-bindgen-futures = "0.4"
js-sys = "0.3"
web-sys = { version = "0.3", features = [
  "Window", "Document", "Element", "HtmlElement", "HtmlCanvasElement", "CanvasRenderingContext2d",
  "ImageData", "CssStyleDeclaration", "Performance", "Navigator", "Storage", "Location", "Url",
  "UrlSearchParams", "Event", "EventTarget", "PointerEvent", "DomRect",
  "WebSocket", "MessageEvent", "CloseEvent", "Blob",
  "MediaDevices", "MediaStream", "MediaStreamConstraints", "MediaStreamTrack", "HtmlVideoElement",
  "WakeLock", "WakeLockSentinel", "ServiceWorkerContainer", "ServiceWorkerRegistration",
  "Gamepad", "GamepadButton", "RtcPeerConnection", "RtcDataChannel", "RtcConfiguration",
  "RtcIceServer", "RtcSessionDescriptionInit", "RtcIceCandidateInit",
] }
rqrr = { version = "0.11", default-features = false }  # pure-Rust QR decode, no image crate

[target.'cfg(not(target_arch = "wasm32"))'.dependencies]
rune = { git = "https://github.com/anomalyco/rune", rev = "c62320682976b6886bfdcc3145913c95ab4bb96e" } # defaults for headless tooling

[dev-dependencies]
serde_json = "1"               # golden vector fixtures, native only
```

Noise phase (prod, per N6) adds:

```toml
snow = { version = "0.10", default-features = false, features = [
  "std", "chacha20poly1305", "sha2", "curve25519-dalek", "blake2",
  "use-chacha20poly1305", "use-sha2", "use-curve25519", "use-blake2", "getrandom" ] }
getrandom = { version = "0.4", features = ["wasm_js"] }
getrandom03 = { package = "getrandom", version = "0.3", features = ["wasm_js"] }
# .cargo/config.toml (wasm32 only): rustflags = ['--cfg', 'getrandom_backend="wasm_js"']
```

Verified locally: `snow 0.10` + `rqrr 0.11` (default-features=false) both `cargo check --target wasm32-unknown-unknown` cleanly with that cfg. Keep this behind a `noise` feature so MVP stays small.

Rules:
- `resolver = "2"` (or 3) so Rune's native features never unify into the wasm build.
- Verify no `jspi` in `cargo tree -e features -i rune-core --target wasm32-unknown-unknown`.
- Rune git pin is a `dev` rev (never rewritten); all Rune lines in the workspace use the same URL+rev.
- `rqrr` may pull `image`; use its minimal features or decode from a raw grayscale buffer to avoid the `image` dependency. Verify in spike (size).
- No `serde`, `reqwest`, `gloo` in the wasm dependency graph unless justified; protocol is fixed binary.

## 5. Rune integration boundary and state flow

```
DOM pointer events ──► platform::pointer (thread-local Contact table)
                              │ latest sample only
                              ▼
                        our rAF tick (60 Hz)
                        ├─ input crate: snapshot
                        ├─ pad::draw  (2D canvas, dirty rects)
                        ├─ net: encode + send (20–60 Hz, backpressure-gated)
                        └─ Waker.wake()  (if visible state changed)
                              ▼
                        Rune poll()  (AppSpec::poll)
                        ├─ drain UI events (join/lobby/ping/rumble)
                        └─ return true only when view state changed
                              ▼
                        Rune view()  (≤30 Hz while playing)
```

- `setup(state, waker)` stores `waker` in a thread-local `WakerSlot` and starts the rAF loop.
- `poll` reads the thread-local snapshot, updates `state.pad_view`, `state.ping`, `state.conn`, returns whether anything the view reads changed.
- Event listeners never call `handle.update` per event; they mutate thread-local state and call `waker.wake()` at most once per tick. This avoids per-event boxed closures and keeps the hot path allocation-free.
- Rune owns: join, lobby, settings, keyboard screen, HUD, toasts, dialogs, disconnect banners.
- PadCanvas owns: the active playfield (sticks, D-pad, face/shoulder/trigger buttons, touchpad feedback). Static pad art can be drawn once per layout change and composited each frame; only stick/trigger regions are cleared per frame.
- Fallback: if a device cannot sustain the 2D overlay (unlikely), we can render the pad in Rune at 30 Hz; the input path is unchanged.

## 6. UI screens

1. **Join** (`Route::Join`): paste field for `omadesk://join...` or `https://...#...`; "Scan QR" button (camera, HTTPS only, with clear message when unavailable); endpoint chips parsed from the link (LAN / tunnel / name); Connect button; recent sessions list; offline banner.
2. **Lobby** (`Route::Lobby`): player name, session name, host version, slot grid (8 pad slots + touch role), role toggles (Touchpad / Gamepad / Keyboard), ready state, share sheet (copy link, show QR of the current link), leave.
3. **Controller** (`Route::Controller`): Rune chrome (slot badge, ping dot + ms, transport badge, rumble icon, menu, disconnect banner) around PadCanvas. Pad modes: Touchpad, Gamepad, Hybrid. Layer editor in a Rune bottom sheet.
4. **Keyboard** (`Route::Keyboard`): Rune `text_input` for text (IME works), modifier toggles, common keys (Enter/Esc/Tab/arrows), sticky modifiers.
5. **Settings** (`Route::Settings`): sensitivity, deadzone, expo curve, stick size, haptics on/off, keep-screen-on, layout preset, theme, diagnostics link.
6. **Diagnostics** (`Route::Diagnostics`): RTT (min/avg/jitter), loss estimate, send Hz, packet size, transport (WS/WT/DC), reconnect count, build id/version.

Navigation is a small enum in `state.rs`; the join link can deep-link straight to Lobby/Controller after handshake.

## 7. Input model (crate `input`)

```rust
pub struct Contact { pub id: u8, pub kind: ContactKind, pub zone: ZoneId,
                     pub pos: [f32; 2], pub start: [f32; 2], pub pressure: f32 }
pub struct Snapshot { pub pad: PadState, pub touch: TouchDelta, pub contacts: u8, pub changed: u8 }
```

- **Contacts**: fixed array `[Option<Contact>; 10]` keyed by `pointerId % 10` with generation counter (pointer ids are reused). `pointerdown` claims a zone by hit-test; `pointermove` updates only that contact; `pointerup/cancel/lostpointercapture` releases. All contacts zeroed on `visibilitychange`, `blur`, `pagehide`.
- **Zones**: normalized rects per layer preset, e.g. `LeftStick`, `RightStick`, `Dpad`, `FaceA/B/X/Y`, `ShoulderL/R`, `TriggerL/R`, `Touchpad`, `Menu`. Each zone has a `ZoneKind` (AnalogStick, Dpad, Button, AnalogTrigger, Touchpad). Layout presets: `gamepad`, `touchpad`, `hybrid`, `left-hand`, `right-hand`.
- **Stick math**: dynamic origin (floating stick at first contact, clamped inside zone), radius = `min(w,h) * 0.35`, radial deadzone 0.08, normalized expo 1.5–2.0, clamp to unit circle, Q15 output. No allocation.
- **D-pad**: 8-way from vector with per-axis hysteresis (enter 0.5, exit 0.35) to avoid diagonal chatter; emits the 4-bit dpad mask.
- **Triggers**: analog from vertical drag distance (or pressure when available), `0..=255`; shoulder buttons binary with 8 pt slop.
- **Touchpad**: relative mode accumulates `dx/dy` in device-independent points × sensitivity; single tap = left click, two-finger drag = scroll, two-finger tap / long-press = right click; tap slop 8 pt, tap timeout 180 ms. Hardware pointer lock is not required.
- **Keyboard**: DOM `KeyboardEvent.code` mapped by a compact table to Android keycodes + mods byte; only sent when the pad or keyboard screen owns focus. Text uses `TextInput` messages, not per-key.
- **Rumble**: host `RUMBLE` message → `RumbleState { left: u8, right: u8, duration_ms: u16 }`; rate-limited vibration (Android Chrome `navigator.vibrate`), visual indicator on iOS (no vibration API in Safari).
- All math is pure Rust with property tests; no web types in this crate.

## 8. Sampling, coalescing, sending

- **Sample at source**: pointer handlers write only the latest position/pressure per contact (`LATEST[id] = ...`) plus a dirty bit. No trigonometry, no allocation, no DOM reads in the handler.
- **Coalesce at 60 Hz**: one rAF tick per display frame; compute at most once per 1/60 s using an accumulator (`now - last_tick >= 16.6ms`). On 90/120 Hz displays we still compute at 60 Hz; on slower devices we compute at whatever rAF delivers and timestamp honestly.
- **`pointerrawupdate`** (Chromium) is used when available for moves; otherwise `pointermove` + `getCoalescedEvents()` when available; otherwise `pointermove`. Never both raw and move paths at once (double-counting).
- **Send at 20–60 Hz**: default 60 Hz; step down to 30 then 20 Hz when (a) WS `bufferedAmount` exceeds 2 frames, (b) measured RTT > 150 ms with loss, or (c) the page is hidden/throttled. Only send when the snapshot changed or 250 ms keepalive elapsed. Touch deltas are cumulative counters (N4 protocol), pad is a full snapshot, so loss self-heals.
- **Backpressure**: if `bufferedAmount > 4 KiB`, skip this tick's DATA frame (keep the newest snapshot and the cumulative touch totals). Never queue input frames in app memory.
- **Visibility**: on hidden, send one neutral frame, stop rAF and sending; on visible, reset contact state and resume. The host watchdog (1 s) covers tab kill.
- **Timestamps**: `performance.now() * 1000` as `u32 t_us` (wrapping); clock sync via PING_D/PONG_D only for display, never for input timing.
- **Battery**: no polling timers when idle; rAF stops when no contacts and no pending animation; screen Wake Lock only while controller route is active.

## 9. Transport

**MVP: binary WebSocket.**

- `web_sys::WebSocket`, `binaryType = "arraybuffer"`; send `Uint8Array` views into a stack buffer; receive `ArrayBuffer` → `Uint8Array` → `proto` decode.
- Two logical channels over one WS: CTRL frames (reliable ordered by TCP) and DATA frames (length-prefixed, receiver drops stale seq). Matches N4 Profile W.
- Join: Noise `XXpsk3` handshake first (psk = HKDF-SHA256(ticket, salt=room_id, info="omadesk/join/v1"), N6), then HELLO → WELCOME → JOIN → JOIN_OK (or RESUME) inside the encrypted channel. Reconnect with exponential backoff (250 ms → 4 s, jitter), 10 s slot grace. On open after resume, send RESUME with the stored 32 B token (rotated per N4/N6).
- Keepalive 250 ms; watchdog 1 s; neutral frame on any close/error.
- Ping: host `PING_D` (or WS ping via CTRL `PING`) every 500 ms; client `PONG_D`; RTT min-filter over a 10-sample window; jitter as mean absolute deviation; loss estimate from DATA seq gaps.

**Later fast paths (only where reachable):**

- `WebRTC data channel` for LAN direct from an HTTPS page (mixed content blocks `ws://` but WebRTC UDP is not mixed content). Signaling over the tunnel WS; `RtcDataChannel` unordered/unreliable (`maxRetransmits: 0`). Fallback to WS on ICE failure. This recovers LAN latency when the app was loaded from HTTPS.
- `WebTransport` (QUIC) only if the Android host serves QUIC over UDP and the page is HTTPS; impossible through opentunnel (TCP-only). Do not block MVP on it.

Transport selection: parse endpoints from link (`a` LAN, `u` tunnel); candidate order depends on page origin (see §13): same-origin first, then LAN if allowed, then tunnel. 400 ms connect timeout per candidate, then fall back.

## 10. Join flow, QR, share link

**Link format** (N6/N8; one binary payload, three carriers):

```
magic "OMD" | ver u8 | room_id u64 | expiry u32 | flags u8
| lan_endpoint? (ip u32 + port u16) | tunnel_host? (len u8 + hostname) | ticket[16]
```

base64url (no padding), carried as:

- `http://<lan-ip>:8787/join#<payload>` or `https://<route>.<id>.opentunnel.xyz/join#<payload>` (QR),
- copy code `OMD1-XXXX-XXXX-...` with a 4-char checksum,
- the same URL through `ACTION_SEND` / clipboard.

Client rules:

- Parse `location.hash`; if it starts with the payload (not a query), decode the binary fields with a bounds-checked reader; fall back to query params (`v`, `s`, `k|t`, `l|a`, `u`, `e`, `h`) only for dev links. Unknown fields/versions fail closed with a readable error.
- The fragment is never sent to servers; strip it with `history.replaceState` immediately after reading.
- Persist only the last endpoint/room display name, never the ticket; the 32 B resume token goes to `localStorage` after a successful join (N6) and is cleared on leave/expiry.
- Short numeric codes are not accepted in MVP (no PAKE); only the full ticket payload or a pasted URL.
- **QR scanning**:
  - Primary path: host displays QR; user scans with the phone's native camera app; OS opens the URL. Works on every origin and doesn't need camera permission in the web app.
  - In-app camera scan: only on HTTPS (secure context). `getUserMedia({ video: { facingMode: "environment" } })` → `<video playsinline muted>` → draw to offscreen 2D canvas at ~320×240 every 150–200 ms → `rqrr::PreparedImage` decode. Stop all tracks on success/leave. Show a clear "camera needs HTTPS" message with paste fallback on HTTP.
- **Share link**: same link; "copy" uses Clipboard API; "show QR" renders a QR from the `qrcode` crate into a Rune element grid (only if we want the client to invite others; can be deferred).

## 11. WASM size and startup budget

Build with `scripts/web-build.sh omadesk-remote-client --size --report` (release profile `z`, fat LTO, one codegen unit, panic abort). Serve brotli/gzip; set cache headers `immutable` for hashed assets, no-cache for `index.html`.

**Status: pending Phase-0 spike.** No measured `web-hello` number has been posted yet (N1 was
building one; the local build was abandoned to avoid blocking this report). The provisional gates
below are N8's, adopted as-is:

| Gate | Pass | Fail |
| --- | --- | --- |
| `app_bg.wasm` transfer (brotli), total | ≤ 1.5 MB | > 3 MB |
| Hot chunk (`--split`, controller path) | ≤ 600 KB | - |
| Interactive on throttled 4G, mid-range Android | ≤ 1.5 s | > 3 s |

Additional client budgets proposed here (not yet N8-gated):

| Artifact | Budget |
| --- | --- |
| `app.js` glue + wasm-bindgen snippets (brotli) | ≤ 120 KB |
| Fonts (if added later) | ≤ 200 KB total, loaded after first frame |
| Repeat load (service worker cache) | ≤ 600 ms |
| Controller route interaction ready | ≤ 300 ms after lobby tap |
| Idle heap after join | ≤ 60 MB |

Levers, in order: `default-features = false` on Rune with the §4 feature list; no `jspi`; no embedded fonts (browser platform face; add only a subsetted Inter WOFF2 if QA requires); no SVG/PNG codecs unless needed; `--split` for the QR/camera + diagnostics chunks (§WEB.md code splitting); `opt-level="z"` + LTO; avoid serde/gloo/regex in wasm; keep the Rune view tree small and virtualize lists; defer camera and diagnostics code behind `#[rune::split]` boundaries.

The first spike action is `scripts/web-build.sh web-hello --size --report` on the agreed Rune pin
(N1 and N7 both measuring; reconcile in `omadesk-remote`).

## 12. PWA / offline shell

- `manifest.webmanifest`: name, short_name, `display: standalone`, `orientation: any`, theme/background, 192/512/maskable icons, `start_url: "/"`, `scope: "/"`.
- `sw.js` (small, handwritten): precache `index.html`, `loader.js`, `app.js`, `app_bg.wasm`, snippets, fonts, icons keyed by the build's content-hashed URLs; cache-first for shell assets, network-only for WebSocket/HTTP API; stale-while-revalidate for `index.html`; `skipWaiting` on message from page; delete old caches on activate.
- Update flow: Rune's `App::on_service_worker_update` hook shows a "New version – Reload" pill; the page posts `{type:"SKIP_WAITING"}` and reloads on `controllerchange`.
- Offline: app shell loads; join screen shows offline state; recent endpoints from `localStorage`; no input sending.
- Note: service worker requires HTTPS; on the host-served LAN HTTP page the app still works, just without install/offline. That is acceptable.

## 13. Hosting: Android host vs static CDN

Both are supported by the same bundle because the join link carries endpoints and the client adapts to its origin.

| Page origin | `ws://` LAN | `wss://` tunnel | Camera / SW / Wake Lock |
| --- | --- | --- | --- |
| `http://<lan-ip>:<port>` (host-served) | ✅ same origin | ✅ | ❌ (except localhost) |
| `https://<route>.opentunnel.xyz` (host-tunneled) | ❌ mixed content | ✅ same origin | ✅ |
| `https://cdn.example` (static CDN) | ❌ mixed content (WebRTC later) | ✅ (needs `connect-src`) | ✅ |

Recommendation:

- **Host serves the whole thing on one port** (static files + WS upgrade). LAN users get the lowest latency and no internet dependency. The same port exposed by opentunnel gives an HTTPS origin with camera/PWA and wss for remote users.
- **Static CDN** is a deployment convenience for updates/scale; point `connect-src` at the tunnel domain and keep the join link's `u=` endpoint. Do not require the CDN for LAN play.
- The host should render two QRs when both paths exist ("Same Wi-Fi" → LAN URL, "Remote" → tunnel URL), or one QR with both endpoints and let the client choose by page origin.
- `_headers` for CDN/static hosting:
  `Content-Security-Policy: default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' blob:; connect-src 'self' wss://*.opentunnel.xyz; worker-src 'self'; frame-ancestors 'none'; base-uri 'none'; object-src 'none'`
  plus `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Permissions-Policy: camera=(self), microphone=(), geolocation=()`, and `application/wasm` MIME.

## 14. Security

- **CSP / no eval**: only `'wasm-unsafe-eval'`; Rune's generated inline preload script must be hashed or replaced (our own `index.html`, `--no-html`). Verify in P0; if Rune's inline script can't be hashed, serve `index.html` with a nonce or a per-build hash.
- **Ticket handling**: ticket in fragment only; strip after parse; never log; never put it in the service worker cache; clear on leave. Session ID random 16 bytes from `crypto.getRandomValues`; resume token rotated per N4/N6.
- **App-layer crypto**: Noise `XXpsk3` (`Noise_XXpsk3_25519_ChaChaPoly_SHA256`) over the WS in both transports via `snow` + `getrandom` wasm_js; TLS through opentunnel is transport security, not authorization. Zeroize the psk/ticket after the handshake (bounded manual zeroing; no secret in Rune state longer than needed).
- **TLS**: tunnel gives real CA validation. LAN direct over plain WS has no TLS, but Noise `XXpsk3` protects the content end-to-end; treat the LAN metadata/availability as trusted-LAN. If we ever need LAN transport confidentiality too, WebTransport with `serverCertificateHashes` (pin `h=`) is the only browser-supported pinning path. Browsers cannot pin a `wss://` cert. State the LAN posture in the join screen.
- **Host-side validation** (N5/N6): every field bounds-checked (`proto` decode returns `Err`, never panics), rate limit joins, cap clients 16 / pads 8, sanitize display names, drop unknown message types.
- **No third-party scripts**, no analytics; no external network calls except the chosen endpoint. Subresource integrity not applicable to same-origin hashed assets.
- **Permissions**: camera requested only on button press and released immediately; vibrate/wakelock only during controller; no clipboard read without gesture.
- **DoS in the client**: bounded buffers (`MAX_DATAGRAM = 512`), drop oversized WS messages, cap reconnect attempts/jitter, never trust host-provided counts for allocation.

## 15. Low-end phone performance

- Main-thread budget per rAF tick: ≤ 6 ms on a 4-core mid/low phone; pad draw ≤ 2 ms (2D canvas, dirty rects, ≤ 10 primitives per contact).
- No per-event allocation; no `format!` in the hot path; no DOM reads (`getBoundingClientRect`) per event (cache layout on resize/orientation only).
- DPR cap 2 for the pad canvas; render sticks at CSS pixel resolution × min(dpr,2).
- Rune view commit ≤ 30 Hz while playing; ping text updates 1 Hz; use `Tx::wake_after_key` for the next tick instead of continuous animation where possible.
- Avoid layout thrash: overlay canvas is `position:fixed` with explicit width/height; no sibling reflow.
- Test matrix: low-end Android (Muse Ember / Xiaomi), iPhone Safari, desktop Chrome; CPU fallback forced (`?renderer` / disable WebGPU) to measure worst case.
- Memory: fixed contact table, fixed TX ring (4), no unbounded history; QR frame buffer reused.

## 16. Testing

1. **Native Rust unit tests** (`cargo test -p proto -p input`):
   - proto: encode/decode round-trip, golden vectors, truncated/oversized buffers, seq wrap (`u16`), max datagram, stale drop.
   - input: stick deadzone/expo/clamp, dpad hysteresis, trigger quantization, touchpad accumulation and tap/slop, contact churn (down/up/cancel/reuse of pointer id), multi-contact independence, neutralization.
   - link parsing: all schemes, missing fields, bad base64, ticket stripping, IPv6 endpoint.
2. **Golden vectors shared with Kotlin**: `proto/vectors/*.json` (hex input + decoded expectation) consumed by `app/src/test` on the host side. One source of truth.
3. **Rune headless render tests** (`cargo run -p client -- --snap out.png --scene join --size 390x844`, `--tree tree.json`): every route and key error state renders without panic; assert element keys/roles in the tree JSON; compare PNGs with a tolerance or store as review artifacts.
4. **Scripted input** (`--script scenes/join-connect.json`): tap paste field, type link, tap connect; assert route change in the tree dump.
5. **Browser smoke** (`scripts/smoke-web.sh`): serve the web build, run headless Chromium with remote debugging, assert `canvas[data-rune-canvas]` exists, `window.__runeFramesDrawn > 0` (via `App::on_frame_drawn` + `inline_js`), no console errors, and the app reaches the join screen. Same script against the CPU renderer.
6. **Protocol interop**: mock host (`scripts/mock-host`) in Rust native implementing the host side of `proto`; run the real client in the browser against it; assert JOIN_OK, INPUT rate, ping display, rumble round-trip.
7. **Device QA**: Android Chrome over LAN HTTP and tunnel HTTPS, iPhone Safari (no JSPI, no vibration, WebGPU availability), tablet landscape, 4-contact stress, background/foreground, Wi-Fi drop/reconnect, host restart.
8. **Latency measurement**: loopback + LAN + tunnel; report p50/p95 input-to-host-apply (host logs `t_us` vs receive time), targeting N8's LAN p95 ≤ 20 ms and tunnel p95 ≤ 150 ms.

## 17. Phased plan

- **P0 Spike (1 day, stop/go)**: Rune web build of a minimal app with our feature set; measure wasm size/boot (`--size --report`) against the §11 gates. Multi-touch overlay over the Rune canvas with 4 simultaneous contacts + capture. `Waker`+`poll` wiring. Binary WS echo round-trip. Noise `XXpsk3` handshake in wasm (`snow` + getrandom cfg). Camera→`rqrr` on Android Chrome HTTPS. PWA shell + SW update. Exit: all §18 gates pass or a documented fallback.
- **P1 Foundations (2–3 days)**: workspace, `proto` with N4's types + golden vectors, `input` state machine + tests, link parser, CI (fmt/clippy/test/size gate).
- **P2 Transport + session (2–3 days)**: WS client, join/resume handshake, keepalive, ping stats, reconnect/backoff, neutralization, mock host, interop test.
- **P3 Join + Lobby UI (2–3 days)**: Rune screens, paste/code, native-camera QR (just links), in-app camera scan, slot grid, share/copy, recent sessions.
- **P4 Controller MVP (3–4 days)**: PadCanvas, touchpad mode, send loop 60/30/20, HUD (ping, transport, slot), settings (sensitivity/deadzone), diagnostics.
- **P5 Gamepad + keyboard + rumble (3–4 days)**: layers, sticks/dpad/triggers/shoulders, multi-contact stress, keyboard screen with IME, rumble → vibrate/visual, layout presets.
- **P6 PWA + hardening (2–3 days)**: service worker/offline, CSP headers, wake lock, low-end tuning, a11y pass (roles/labels for Rune controls), error states, size gate.
- **P7 Integration + soak (with N3/N5/N6)**: real Android host, multi-client (2–8 pads), LAN/tunnel matrix, 1 h soak, security review, release artifacts.

Dependencies: P1 needs N4's proto frozen (v0.1 is enough); P2 needs N3's endpoint/transport contract; P7 needs N5's host server + uinput slots and N6's ticket format.

## 18. Rune-specific unknowns to verify in the P0 spike

| # | Unknown | Experiment | Pass criterion |
| --- | --- | --- | --- |
| 1 | Exact Rune feature set and wasm size for our app | Build minimal client with §4 features, `--size --report` (pending; no number yet) | Within §11 budget or documented reduction list |
| 2 | Boot/first frame on low-end Android | Serve over LAN HTTPS/HTTP, cold load, CPU fallback forced | FCP ≤ 1.5 s, no crash, responsive |
| 3 | Overlay multi-touch vs Rune listeners | Overlay canvas above Rune canvas; 4 contacts; stopPropagation | All 4 tracked independently; Rune UI still clickable outside overlay |
| 4 | Pointer capture + cancel on iOS/Android | Drag off-zone, edge-swipe, background, rotate | No stuck contacts; neutral frame on cancel/visibility |
| 5 | `Waker` + `poll` from our rAF loop | Trigger wake at 60 Hz, measure polls | One poll per wake, no busy loop, no missed state |
| 6 | `AppHandle::update_if` from WS callback | Send-only primitives in closure | Works without borrow panics; coalesces |
| 7 | Camera + `rqrr` on mobile | HTTPS page, scan a real QR at 320×240 | Decode ≤ 15% of rAF budget every 200 ms; tracks released |
| 8 | Rune text input/IME on mobile | Keyboard screen, focus, type | IME opens, text arrives, inset handled |
| 9 | CSP with Rune's generated page | Serve `_headers` CSP, load app | No CSP violations; wasm compiles; inline script handled |
| 10 | Service worker + Rune hashed assets | Install PWA, offline reload, update | Offline boot works; update pill swaps version |
| 11 | Rune headless `--script` input coverage | Tap/paste/connect script on native | Script drives route change, tree assertions pass |
| 12 | WebGPU availability matrix | Chrome Android, iOS Safari, Firefox | Render works on all (CPU fallback acceptable); record tiers |
| 13 | Noise `XXpsk3` in wasm | `snow` + getrandom 0.3/0.4 wasm_js + cfg; handshake against mock host | Handshake completes, psk zeroized, ≤ tens of KB added |
| 14 | Rune inline preload script under CSP | Our own index.html + nonce/hash, or `--no-html` | No CSP violation, wasm boots |

Fallbacks if a gate fails: pad rendered by Rune at 30 Hz (input path unchanged); camera scan deferred to native-camera QR only; JS shim for a missing API; `--split` to move QR/diagnostics out of the initial chunk.

## 19. Coordination / open questions

- **N1 (Rune research)**: agree on pin `c623206`, wasm-bindgen 0.2.129, feature set, and measured web-hello size; split the spike so we don't duplicate builds.
- **N3 (transport)**: confirm endpoint contract and whether the tunnel is WS-only (N8 says TCP-only); client will implement WS first. WebTransport only on LAN if host supports QUIC.
- **N4 (protocol)**: proto crate budget answer: yes, achievable (<8 KB wasm is easy for fixed structs; target <4 KB raw in the wasm after DCE). Golden vectors: yes, `proto/vectors/*.json` shared with Kotlin. `pointerrawupdate`: usable on Chromium, not Safari; we sample latest at 60 Hz anyway, so it is an accuracy bonus, not a requirement.
- **N5 (Android host)**: host must serve static + WS on the same port, expose LAN and tunnel endpoints in the join link, and log receive timestamps for latency QA.
- **N6 (security)**: ticket crypto, fragment handling, LAN plaintext posture, CSP.
- **N8 (synthesis)**: this design already answers the WASM/JS split and the Rune-vs-hot-path boundary; reconcile with the final architecture.

## 20. Gemini consult (one call, untrusted advisory) — adopted / rejected

Adopted: own pointer listeners + pointer capture; 2D canvas overlay for 60 Hz sticks and Rune at low frequency; dual distribution with mixed-content matrix; zero-all-neutral on visibility/blur; `bufferedAmount` backpressure; one-day spike gates for size, multi-touch, fallback, RTT, viewport.

Rejected/adjusted: it suggested keeping Rune fully in charge of the pad art; we keep static pad art in the overlay canvas too (simpler, one owner for the playfield) and Rune for chrome. It worried about iOS `preventDefault`; we keep non-passive `touchmove` prevention as a targeted Safari workaround only if needed (pointer events + `touch-action:none` normally suffice). It assumed no camera/SW on host HTTP; that is correct and already accounted for by native-camera QR.
