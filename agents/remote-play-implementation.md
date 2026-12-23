# Remote Play MVP — implementation contract (2026-12-23)

This is the **agile MVP wire/API contract** that all parallel remote-play agents code
against. It intentionally simplifies the research documents in `remote-play-*.md` so the
first shipped slice is small, testable and browser-native (pure HTML/JS client, no WASM
build toolchain):

- Transport: same-origin HTTP + WebSocket served by the Android host on port `8787`
  (`http://<lan-ip>:8787/` LAN; optional tunnel URL gives `https://.../`).
- Crypto: P-256 ECDH + HKDF-SHA256 with the link ticket as salt + AES-256-GCM frames
  (instead of Noise XXpsk3; ticket is never sent on the wire, host approval still gates
  every join, ECDH gives forward secrecy). TLS through a tunnel is transport armor only.
- Messages after the handshake are encrypted **UTF-8 JSON** in binary WS frames (compact;
  one gamepad snapshot is ~150 B; ample for 30–60 Hz on LAN/tunnel). The N4 binary codec
  and Rune/WASM client remain future work.
- Roles in MVP: `gamepad` (default, slot 1..7 reserved for remote players, slot 0 = local
  phone pad), `view` (receive status only), `pointer` (optional, host approval; uses
  existing mouse uinput pointer). Keyboard role can be rejected/unsupported in MVP.
- Approval: host UI shows pending client name/role/SAS and must press Approve; default
  deny after 60 s. Max 16 clients total, 8 pad slots, 4 pending.

## Join link

One payload, JSON then base64url (no padding) in the URL fragment:

```
{"v":1,"s":"<sessionId b64u 16B>","t":"<ticket b64u 16B>","e":<unix expiry s>,"a":"<lan ip:port>","u":"<optional tunnel https origin>"}
```

- LAN link: `http://<lan-ip>:8787/join#<payload>` (fragment is never sent to server).
- Tunnel link: `<tunnel https origin>/join#<payload>` (origin has no trailing slash).
- `GET /` and `GET /join` serve the same `assets/remote/index.html`; client reads
  `location.hash` and calls `history.replaceState` to clear it.
- Host ticket is reusable until expiry (12 h) and can be rotated from UI (invalidates old
  client connection attempts; existing sessions keep working). Per-client approval is
  still required for every join.
- `SessionId` and ticket are random 16 bytes; base64url no padding.

## HTTP routes

- `GET /`, `GET /join` → assets `index.html` (`text/html`), `/app.js` (`application/javascript`),
  `/style.css` (`text/css`), `/vendor.js` (`application/javascript`, bundled pure-JS crypto — served
  only if present in assets; no CDN), `/icon.svg` optional. Only whitelisted asset names, no path traversal.
  Browser client uses pure-JS P-256/HKDF/AES-GCM because `crypto.subtle` is unavailable on LAN HTTP;
  host JCA crypto must interoperate with it bit-for-bit per contract.
- `GET /health` → `200 application/json` `{"name":"Omadesk Remote","version":1,"players":N,"sessionOpen":true}`
  (no ticket/secret).
- Headers on every response: `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`,
  `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`,
  `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self' ws: wss:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`
  (the JS client is an external `/app.js`; no inline scripts/handlers).
- `GET /ws` → WebSocket upgrade (Ktor websockets); reject non-upgrade; allowed Host header
  check: `localhost`, `127.0.0.1`, any IP-literal host (LAN) or configured tunnel hostname;
  Origin (when present) must be `http://<same host>` or `https://<configured tunnel>` or
  null. Binary frames after handshake.

## Handshake + encryption

1. Client opens `ws://<host>:8787/ws` (or `wss://<tunnel-host>/ws`).
2. Client generates ephemeral P-256 keypair; sends WS **text** JSON:
   `{"type":"hello","v":1,"session":"<session b64u>","pub":"<spki DER b64u>"}`
3. Host checks `v==1`, session id matches current session (or a recent previous session
   kept during rotation? MVP: current/previous session), parses/imports client SPKI
   (reject invalid curve/length; rate limit).
4. Host generates ephemeral P-256 keypair; replies WS **text** JSON:
   `{"type":"challenge","v":1,"session":"<session b64u>","pub":"<spki DER b64u>","name":"Omadesk phone"}`
   (If session/ticket invalid, host may reply `{"type":"error","message":"..."}` and close 4003.)
5. Both derive:
   - `shared = ECDH-P256(raw 32-byte X coordinate)` — JCA `KeyAgreement.getInstance("ECDH")`;
     WebCrypto `deriveBits({name:"ECDH", public: peerKey}, privateKey, 256)`.
   - `key = HKDF-SHA256(ikm=shared, salt=ticketBytes, info=UTF8("omadesk/remote/v1/" + sessionIdB64u), length=32)`
   - `sas = SHA-256(key).take(2).hex uppercase` (4 hex chars; shown in host approval + client UI).
   - Key is never logged.
6. After challenge, every WS **binary** frame is `[12-byte random IV][AES-256-GCM ciphertext || 16-byte tag]`
   of UTF-8 JSON. Host decrypt failure → close 4001 (`auth_failed`) without reply. IV is
   random 96-bit per frame (WebCrypto `getRandomValues`); JCA GCM tag 128 bits appended.
   Max plaintext 4096 bytes; reject bigger frames; max WS frame 8192 bytes.
7. First encrypted client message must be `join`:
   `{"type":"join","name":"Alice","role":"gamepad","resumeToken":"<optional b64u>"}`
   - `name`: trimmed, max 32 chars, strip control chars; default "Player".
   - `role`: `"gamepad"` | `"view"` | `"pointer"`; anything else rejected.
   - Host creates pending request `{requestId, name, role, sas, transport}` and replies
     encrypted `{"type":"pending","sas":"ABCD","hostName":"Omadesk phone"}`.
   - Client UI shows "Waiting for host approval" + SAS.
   - Host approves or denies:
     - Denied/timeout/close: encrypted `{"type":"error","message":"Host denied the join."}` then close 4003.
     - Approved: assign `clientId` (1..16), pad slot (`gamepad`: lowest free slot in 1..7;
       if local slot 0 is not active still reserve 1+ so friends are Player 2+; `view`/`pointer`: slot 0xFF).
       Host starts helper slot pad before sending joined (if start fails, deny with error).
       Host replies encrypted:
       `{"type":"joined","clientId":1,"slot":1,"player":2,"role":"gamepad","resumeToken":"<b64u 16B>","tickHz":30,"hostName":"Omadesk phone"}`
       Client stores resumeToken in sessionStorage (not localStorage) for reconnect.
8. Encrypted message catalog:
   - Client → host input (gamepad role), sent on change and at max 60 Hz (client throttle 30 Hz):
     `{"type":"pad","seq":123,"lx":0.0,"ly":0.0,"rx":0.0,"ry":0.0,"lt":0.0,"rt":0.0,"buttons":0,"hat":0}`
     - `lx/ly/rx/ry`: -1..1 floats (y positive = down/up? client sends standard gamepad axes: left stick x right positive, y **down positive**; host passes through `GamepadHid` mapping: `stickFloatToU16(lx)`, `stickFloatToU16(ly)`; existing GamepadView uses y positive down? Confirm: GamepadHid.stickVecToU16 maps x,y directly to ABS_X/Y where Android joystick Y positive is down; use same convention as GamepadView: up = -1, down = +1.)
     - `lt/rt`: 0..1.
     - `buttons`: bitmask matching `GamepadHid.BTN_A=1, B=2, X=4, Y=8, L1=16, R1=32, SELECT=64, START=128, THUMBL=256, THUMBR=512, MODE=1024` (0..0x7FF).
     - `hat`: 0 neutral, 1 N, 2 NE, 3 E, 4 SE, 5 S, 6 SW, 7 W, 8 NW (Xbox HID hat convention; host passes to `GamepadHid.hatAxes`/ShellClient slot API or converts to mask).
     - `seq` uint32 increasing; host drops stale/out-of-order pad seq per client; invalid/NaN values clamped/default neutral.
   - Client → host pointer (pointer role): `{"type":"pointer","seq":N,"dx":int,"dy":int,"buttons":bitmask,"wheel":int}`
     - `dx/dy` relative integer deltas per tick, `buttons` bit0 left/bit1 right/bit2 middle, `wheel` discrete scroll steps; clamp `dx/dy` ±512 per message, wheel ±10.
   - Host → client:
     - `{"type":"rumble","strong":0..1,"weak":0..1}` (gamepad slot rumble, best-effort; client `navigator.vibrate` if available; ignore if not).
     - `{"type":"pong","seq":N,"t":<hostMs>}` in reply to `{"type":"ping","seq":N,"t":<clientMs>}`; client computes RTT.
     - `{"type":"state","player":2,"role":"gamepad","slot":1}` optional on roster change.
     - `{"type":"kicked","message":"..."}`, `{"type":"ended","message":"..."}`, `{"type":"error","message":"..."}`.
   - Host keepalive/watchdog: valid encrypted `ping` OR a valid `pad` snapshot (including unchanged
     state with incremented seq) counts as alive; the browser sends current pad snapshots at ~2 Hz
     when idle plus ping every 2 s. Host normalizes/neutralizes a client with no valid message for
     5 s (sticks center, buttons 0, triggers 0, pointer buttons released) but keeps connection;
     host neutralizes immediately on disconnect/deny/kick/stop. Pad seq drops older snapshots.
   - Client reconnect: on close (not kicked/denied) attempt reconnect with same link/ticket while open, exponential backoff 0.5→5 s, max 3 attempts if no resume token; with resumeToken send `join` with `resumeToken`; host may accept matching token for same client/slot within 10 min even after disconnect (slot held 10 s else new slot). MVP host can require approval again if token unknown; do not accept token from a different session.
9. Pending approval timeout: 60 s, default deny. Max 8 pending; max 16 clients.

## Android architecture & APIs

- `RemoteHostService` (`dev.omadesk.remote.RemoteHostService`): started, non-exported, FGS
  `specialUse` (`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` = "Remote Play controller host for the
  user's own device") + notification channel `remote_host` with Stop + Panic stop actions.
  Check `POST_NOTIFICATIONS` gracefully (FGS can start; notification may be hidden if
  denied). Holds `PARTIAL_WAKE_LOCK` and `WifiLock(WIFI_MODE_FULL_HIGH_PERF)` while any
  client is connected; releases on stop/onDestroy. Optional tunnel child supervised here.
- `RemoteHost` singleton (in `RemoteHost.kt`): UI-facing controller:
  ```kotlin
  data class RemotePendingRequest(val id: String, val name: String, val role: String, val sas: String, val transport: String)
  data class RemoteClientInfo(val clientId: Int, val name: String, val role: String, val slot: Int?, val player: Int?, val rttMs: Int?, val transport: String)
  data class RemoteHostState(
      val running: Boolean = false,
      val port: Int = 8787,
      val lanUrl: String? = null,
      val tunnelUrl: String? = null,
      val tunnelStatus: String = "",
      val sessionId: String? = null,
      val pending: List<RemotePendingRequest> = emptyList(),
      val clients: List<RemoteClientInfo> = emptyList(),
      val status: String = "",
      val error: String? = null,
  )
  object RemoteHost {
      fun state(): RemoteHostState
      fun addListener(l: (RemoteHostState) -> Unit); fun removeListener(l)
      fun startService(context: Context)       // starts RemoteHostService; no-op if running
      fun stopService(context: Context)
      fun approve(requestId: String)           // callable from UI on main/any thread
      fun deny(requestId: String)
      fun kick(clientId: Int)
      fun rotateLink()                         // new ticket; old pending cleared; existing clients kept
      fun panic()                              // disconnect all + neutralize input; session closed
      fun updateTunnelUrl(url: String?, status: String) // used by tunnel integration; host UI sees it
      fun setTunnelEnabled(context: Context, enabled: Boolean) // starts/stops optional opentunnel while running
  }
  ```
  Listener calls happen on the main looper. On stop, neutralizes and stops all remote gamepad
  slots and pointer; unregisters; server closed; state.running=false.
- `RemoteServer`: Ktor CIO server bound to `0.0.0.0:<port>` (default 8787); serves static
  assets from `assets/remote/`; manages WS/crypto/sessions/approval/roster/links. Exposes
  join link creation through `RemoteLink`; LAN IPv4 detected by enumerating
  `NetworkInterface.getNetworkInterfaces()` for non-loopback site-local IPv4 (fallback
  `127.0.0.1` only for tests; UI should show "Connect Wi-Fi" if none).
- Input: `RemoteInputRouter` (host backend) calls `ShellClient` new slot API (helper agent):
  ```kotlin
  // added to ShellClient by helper agent:
  val onSlotRumble: java.util.concurrent.CopyOnWriteArrayList<(slot: Int, strong: Int, weak: Int) -> Unit>
  fun startRemoteSlot(slot: Int, displayId: Int = -1, cb: ((String?) -> Unit)? = null) // slot 0..7, does not disturb local slot 0 API
  fun stopRemoteSlot(slot: Int)
  fun stopAllRemoteSlots()
  fun remoteSlotGamepad(slot: Int, buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int)
  fun remoteSlotReset(slot: Int)
  ```
  Slot 0 remains the existing local Gamepad (`startGamepad`/`gamepad`/`stopGamepad`); remote
  slots 1..7 use separate uinput processes, each with `UINPUT_ID = 9 + slot` and name
  `"Omadesk Remote Pad $slot"` (update `GamepadHid.buildUinputRegisterJson` helpers or add
  slot variants; keep existing `buildUinputRegisterJson()` bytes identical for local tests).
  Rumble FF events from slot N call `ShellClient.onSlotRumble` with 0..100 strong/weak;
  keep existing `onRumble` for local slot 0.
  Pointer role uses existing `ShellClient.pointer(ShellServer.Pointer.MOVE/BUTTON/SCROLL, ...)`.
  Gate remote input while phone display is locked (`KeyguardManager.isKeyguardLocked`) or
  host stopped: drop/neutralize; resume after unlock.
- Tunnel: `RemoteTunnel(context, port, onUrl, onStatus)` in `RemoteTunnel.kt` — tunnel agent
  owns; host agent calls `start()` when tunnel requested/enabled (MVP UI toggle "Internet
  link" default off; LAN link always available). If tunnel unavailable, UI shows LAN link
  and tunnel status. No tunnel code is required for LAN Player 2 to work.
- Settings UI: new `Remote Play` card (`RemotePlayUi.kt` inserted in `SettingsScreen.kt`)
  showing running toggle/Start–Stop, LAN link + QR (ZXing), Copy link + Share link
  (`ACTION_SEND`), optional tunnel toggle/link/status, pending approval cards
  (name/role/SAS + Approve/Deny), active players list (player #, name, slot, role, RTT,
  Kick), Rotate link, Panic stop. Copy explains LAN same-Wi-Fi use and that approval is
  required; remote friend opens link in browser and keeps screen awake.

## File ownership (parallel agents — do not edit others’ files)

| Agent | Owned files |
| --- | --- |
| RP-protocol | `app/src/main/java/dev/omadesk/remote/RemoteLink.kt`, `RemotePad.kt`, tests `app/src/test/java/dev/omadesk/remote/RemoteLinkTest.kt`, `RemotePadTest.kt` |
| RP-crypto | `app/src/main/java/dev/omadesk/remote/RemoteCrypto.kt`, `RemoteCryptoTest.kt` |
| RP-helper | `app/src/main/java/dev/omadesk/shell/ShellServer.kt`, `ShellClient.kt`, optional new `GamepadHub.kt` under `shell/`, tests if pure |
| RP-web | `app/src/main/assets/remote/index.html`, `app.js`, `style.css` (optional icon.svg) |
| RP-host | `app/src/main/java/dev/omadesk/remote/RemoteServer.kt`, `RemoteHostService.kt`, `RemoteHost.kt`, `RemoteInputRouter.kt`, `RemotePrefs.kt`; manifest service/permission edits |
| RP-tunnel | `app/src/main/java/dev/omadesk/remote/RemoteTunnel.kt` + tunnel build scripts/assets/notices as needed |
| RP-ui | `app/src/main/java/dev/omadesk/settings/RemotePlayUi.kt`, edits `SettingsScreen.kt` to insert it |
| RP-qa | test scripts/fixtures under `/tmp/opencode/rp-test/` (no repo edits) |

Build deps already added by orchestrator: Ktor server core/cio/websockets 3.2.2, Ktor
client/core/cio/websockets 3.2.2, BouncyCastle, ZXing core 3.5.3, Kotlin 2.2.20.
