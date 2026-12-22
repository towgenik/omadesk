# Remote Play Host Integration (N5)

Status: host-integration reference, 2026-12-23. Companion to
[remote-play-architecture.md](remote-play-architecture.md) (N8 synthesis); protocol detail is N4 v0.1 and
security/pairing is N6. This file covers only the Android host side: where the remote endpoint lives, how the
tunnel is integrated, how virtual controllers and input leases are managed, and how everything is cleaned up.
No app source is changed by this document.

## 0. Locked decisions this document implements

- The remote HTTP/WS endpoint, sessions, player slots, tunnel supervisor and discovery all live in the app
  process (`dev.omadesk`) inside a new foreground service, `RemoteHostService`.
- The uid-2000 helper (`omadesk_shell`) stays a dumb input executor. It is **socket-free for remote play**:
  no TCP/UDP listener, no WebSocket/TLS, no tunnel. It keeps only its existing binder to the app and the
  local abstract socket used by `ShellServer --call`; neither is reachable from the network.
- The helper receives whitelisted pointer/gamepad/key events only. Remote data never reaches generic helper
  commands such as `sh` or arbitrary task management.
- LAN direct is primary; opentunnel is the fallback transport. Both carry the same binary WS protocol and the
  mandatory Noise `XXpsk3` layer (N6).
- No telemetry. The opentunnel network call is an explicit, off-by-default opt-in exception to Omadesk's
  zero-telemetry invariant (section 9).

## 1. Topology and process model

```
Browser (Rune/WASM client, LAN)                Browser (friends, tunnel)
  | ws://<lan-ip>:8787/ws                        | wss://<route>.<id>.opentunnel.xyz/ws
  |                                             v
  |                                  opentunnel relay (blind TLS, SNI only)
  |                                             | bridge WSS
  |                                             v
  |                                  opentunnel client child (app uid, phone)
  |                                             | TLS terminates here -> plaintext
  v                                             v
+--------------------------- RemoteHostService (FGS, app process) ---------------------------+
| RemoteServer (Ktor CIO :8787): GET / (Rune assets), /join, /ws, /health                    |
| SessionRegistry | PlayerSlots | LeaseHolder | InputRouter | RemoteTunnel | RemoteDiscovery |
+-------------------------------------------+-----------------------------------------------+
                                            | existing HelperProvider binder
                                            v
+--------------------------- omadesk_shell (uid 2000, app_process) --------------------------+
| Pointer (one uinput mouse) | GamepadHub (N x uinput Xbox pads, per-slot FF_RUMBLE)         |
+--------------------------------------------------------------------------------------------+
```

Rationale (why not the alternatives):

| Option | Verdict | Why |
| --- | --- | --- |
| App-process FGS | **Chosen** | Only place with Context, FGS/notification, NsdManager, wakelocks, Wi-Fi/multicast locks, prefs and Compose UI. Sandboxed `INTERNET` client. Survives activity close. |
| uid-2000 helper | Rejected as host | No Context, no FGS, no notification, no NsdManager; would put network-facing code in a privileged shell process. It stays the input executor. |
| Desktop relay | Not in product path | Extra machine and hop; useful only for development (`opentunnel route add <phone-lan-ip>:8787` on a PC) or a future audio/video relay. |

One extra binder hop (app -> helper) costs roughly 0.2-1 ms one-way and is negligible against Wi-Fi and
tunnel latency (N8 budget: 1-2 ms host dispatch incl. binder + uinput).

## 2. RemoteHostService (FGS)

`RemoteHostService` is a started, non-exported foreground service declared with
`android:foregroundServiceType="specialUse"` and `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` describing a remote
control host, following the existing `PairingService` pattern.

Responsibilities:

- Own the Ktor CIO server, session registry, player slots, lease holder, tunnel supervisor and optional mDNS
  advertisement. Nothing remote outlives the service.
- Notification channel `remote_host`: ongoing notification with connected player count, actions for
  **Stop**, **Panic stop** (revoke all input and leases) and **Open settings**.
- Start/stop only from explicit user action (Settings card / QS tile later); no boot start.
- Idle policy: stop after 10 minutes with zero clients (configurable), release everything in `onDestroy`.
- Host approval of joins (N6): a dialog activity or high-priority notification showing client label,
  transport, requested role and SAS phrase; default deny, 60 s timeout.
- While at least one client is connected: hold `PARTIAL_WAKE_LOCK` (tag `omadesk:remote`) and a
  `WifiManager.WifiLock(WIFI_MODE_FULL_HIGH_PERF)`. Hold a `MulticastLock` only while mDNS is advertised.
  Release all locks on the last disconnect or stop.
- Pause remote input while the phone is locked; resume after unlock. Panic stop revokes tickets, leases and
  slots immediately.

## 3. Ktor endpoint (:8787)

One Ktor CIO server in the app process. Dependencies: `ktor-server-cio`, `ktor-server-websockets`,
`ktor-server-core` (static content). Fallback if APK size matters: Java-WebSocket + NanoHTTPD.

| Route | Purpose |
| --- | --- |
| `GET /`, `GET /join` | Rune/WASM assets from `app/src/main/assets/remote/`; `/join` serves the same index so the fragment payload is read client-side |
| `GET /ws` | WebSocket upgrade; binary frames only, subprotocol `omadesk.v1`, Noise `XXpsk3` handshake first |
| `GET /health` | Small JSON (name, version, players, tunnel state) for debugging; no secrets |

- Bind: `0.0.0.0:8787` when LAN mode is on (token + Noise protect it; the tunnel child also reaches
  `127.0.0.1:8787` through this bind). Tunnel-only mode binds `127.0.0.1:8787`. Port configurable.
- The app never serves TLS. Through opentunnel the client terminates visitor TLS and forwards plaintext; on
  LAN the page is plain HTTP. The WASM client always uses same-origin `ws(s)://<location.host>/ws`, which
  removes mixed-content problems in both modes.
- `TCP_NODELAY`, no permessage-deflate, no CORS, exact Host allowlist (LAN IPs, localhost, the learned
  opentunnel hostname), Origin required on WS upgrades, CSP with per-response nonce (N6), no-referrer,
  nosniff, frame deny.
- `RemoteServer` owns the Noise handshake boundary: `RemoteSession` holds the Noise state and only
  decrypted, validated frames reach `InputRouter`.

## 4. Tunnel integration (opentunnel)

opentunnel is a blind TLS tunnel (N2): the hosted bridge is a WebSocket at
`wss://opentunnel.xyz/api/tunnel/<id>/connect`, the client owns the certificate key, terminates visitor TLS
locally and forwards plaintext to a local route. The tunnel URL is not authentication; Noise stays
mandatory.

### Option A - cross-compiled Rust CLI as `libopentunnel.so` (current N8 default, gated)

- Cross-compile `opentunnel-cli` for `aarch64-linux-android` (and `x86_64-linux-android` for emulators)
  with the NDK; ship as `jniLibs/<abi>/libopentunnel.so`.
- Requires `extractNativeLibs=true` (legacy JNI packaging): API 29+ W^X blocks exec from app data, while
  the extracted native library directory is executable.
- `RemoteTunnel` supervises it as an FGS child: `HOME`/`XDG_DATA_HOME` = `filesDir/opentunnel`,
  `opentunnel serve` in foreground mode with a profile whose route is `127.0.0.1:8787`; parse the printed
  route URL, restart with backoff (250 ms..30 s), kill on stop and in `onDestroy`.
- Pros: reuses the official, tested client (certificate issuance/renewal, bridge framing, reconnect);
  upstream protocol changes are absorbed by the dependency.
- Cons: extra 5-15 MB binary per ABI, `extractNativeLibs` install-size cost; exec from
  `nativeLibraryDir` unverified on HyperOS/SELinux; child-process supervision and text log parsing; OEM
  memory pressure can kill the child; arm64/x86_64 builds must be maintained in CI.

### Option B - native Kotlin implementation of the documented protocol (N2 recommendation)

- Implement the small protocol in-process: `POST /api/tunnel` (create), `GET /api/tunnel/:id`,
  `POST|GET /api/tunnel/:id/certificate` with a PKCS#10 CSR, bridge WS to
  `wss://opentunnel.xyz/api/tunnel/<id>/connect` (subprotocol `opentunnel`), `u32be conn | payload`
  framing (32 KiB frames), a local TLS listener with the issued certificate + private key (Conscrypt, or
  in-memory PKCS12), plaintext pipe to `127.0.0.1:8787`, reconnect 250 ms..30 s with jitter, 15 s
  heartbeat, certificate poll every 12 h.
- Pros: no exec, no binary, no `extractNativeLibs`, in-process status and lifecycle, works on every ABI
  and emulator, smaller APK.
- Cons: reimplements a security-sensitive protocol (TLS termination, key handling, framing); must track
  upstream changes; needs DER CSR support (BouncyCastle is already shipped) and careful testing against
  the protocol vectors. More Kotlin code to review.

### Option C - desktop relay (development only)

Run `opentunnel route add <phone-lan-ip>:8787` on a computer. Zero Android work, useful to test the WS
protocol end-to-end before Gate 0. Not part of the product.

### Gate-0 test (before any tunnel implementation work)

Goal: prove the tunnel route can run on the phone and serve the real WS endpoint from an external network.

1. Build `RemoteHostService` with a minimal Ktor server on `127.0.0.1:8787` (`/health` + `/ws` echo).
2. Option A: build `libopentunnel.so` for arm64, install on the HyperOS phone, exec from
   `nativeLibraryDir` with `HOME`/`XDG_DATA_HOME` in app storage, `opentunnel serve` routing to
   `127.0.0.1:8787`. Record the exact exec/SELinux result and the route URL.
3. Open the route URL from a phone on cellular (not the same Wi-Fi) in an external browser.
4. Pass: certificate issued, `/health` reachable over HTTPS for 60 minutes with no drop longer than 3 s,
   WS echo works, the child survives 10 minutes of screen-off/doze, and the private key never leaves app
   storage. Fail: exec denied (EACCES/SELinux), certificate storage blocked, process killed, or URL
   unreachable.
5. On failure, run the same reachability test with Option B's Kotlin client before choosing a fallback.
   Option C may be used meanwhile for protocol development only.

## 5. Input data plane: GamepadHub and Pointer

### GamepadHub (helper)

Replace the singleton `ShellServer.Gamepad` with `GamepadHub` + `GamepadSlot` in a new
`shell/GamepadHub.kt`; `GamepadHid.kt` stays as pure protocol helpers.

- `MAX_PADS`: protocol allows `player_slot` 0..7; ship MVP with 4, configurable up to 8.
- One `uinput -` process per slot, lazily created when a GAMEPAD client is approved:
  - `UINPUT_ID = 9 + slot`; name `Omadesk Remote Pad <slot>` for remote slots (slot 0 keeps the existing
    local pad identity until migrated). Names stay `Omadesk`-prefixed, so the hardware guard
    (`GamepadMath.isHardwareGamepad`) ignores them; key layout still resolves through
    `Vendor_045e_Product_028e.kl` when the name-based lookup misses.
  - Each slot owns its output stream, stdout FF reader, `InputDevice` descriptor, associated display
    unique id, last report and rumble state.
- Start is serialized under the lifecycle lock; capture the new `InputDevice` by id diff (as today) and
  store its descriptor. AOSP `EventHub.assignDescriptorLocked` appends a nonce when vid/pid collide, so N
  identical pads get distinct descriptors; verify on HyperOS (`getevent -pl`, `dumpsys input`) with
  fallback to distinct names or uhid.
- Associate every slot with the desk display via
  `InputManager.addUniqueIdAssociationByDescriptor(descriptor, displayUniqueId)`, re-associate when the
  monitor/desk display changes, disassociate on desk stop.
- Slot ownership is app-level (`PlayerSlots`): a client owns a slot; reassignment changes the mapping and
  never recreates the device (N4). Neutralize the moved client's held state before switching.
- Expose `slot -> descriptor -> controllerNumber` in `gamepad_slot_status`; Android assigns controller
  numbers itself, and the UI shows them as "Player n".
- Rumble: per-slot FF playback JSON -> binder callback `{slot, strong<<16|weak}` -> app -> owning client
  over WS (best effort, <= 20 Hz). Local pad keeps its current path.

Helper protocol changes:

- New commands: `gamepad_slot_start <slot> <displayId>`, `gamepad_slot_stop <slot>`,
  `gamepad_slot_status`, `gamepad_stop_all`; legacy `gamepad_start/stop/status` map to slot 0 during
  migration.
- `TRANSACT_GAMEPAD` gains the slot (or a new `TRANSACT_GAMEPAD_SLOT`); the rumble callback gains the
  slot; bump `ShellServer.VERSION` 1 -> 2 with a version ping, and restart the helper after app updates.
- Stop every slot when the app binder dies (hook the existing `TRANSACT_REGISTER` death recipient /
  `appLinked=false`); uinput children exit on stdin EOF if the helper itself dies.

### Pointer and keyboard

- One `Pointer` uinput mouse for all clients. `pointer_start <displayId>` is idempotent; note that
  `mouse(displayId)` associates all external pointer devices with the desk display, including a real
  attached mouse (intended side effect).
- Pointer motion is summed across the lease holder only (section 6); buttons are tracked per client and
  aggregated as OR, releasing a client's buttons on disconnect.
- Keyboard uses the existing `key <displayId> <code> <meta>` / `text` injection, restricted to the
  KEYBOARD role and whitelisted keys. The current `key` command injects a full press; held-key support
  needs a raw down/up variant and per-client held-key tracking for neutralization.

## 6. Pointer/keyboard lease

- Exactly one TOUCH lease holder owns mouse + keyboard (N4/N8). Default is the local touchpad (slot 0);
  a remote client can request the lease, and the host UI must approve/transfer it.
- `LeaseHolder` (in `PlayerSlots` or its own pure-Kotlin class) tracks owner client, acquisition time and
  the owner's held buttons/keys. On transfer, kick or drop: release every held button and key, stop
  pointer motion from that client, update clients, and show the new holder in the host UI.
- Only the lease holder's pointer/keyboard frames are applied; GAMEPAD frames are independent per slot.
- Visible indicator in the host UI and in the client roster; panic stop revokes the lease instantly;
  remote input pauses while the phone is locked.

## 7. Permissions, FGS and battery

- Manifest: add `WAKE_LOCK` only. Already declared: `INTERNET`, `ACCESS_NETWORK_STATE`,
  `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NEARBY_WIFI_DEVICES`, `ACCESS_LOCAL_NETWORK`,
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `VIBRATE`.
- Declare `RemoteHostService` with `foregroundServiceType="specialUse"` and a subtype property; request
  `POST_NOTIFICATIONS` for the notification channel.
- On Android 16+ (HyperOS 4) request the local-network permission when enabling LAN mode if enforced;
  surface a clear message on `SecurityException`/bind failure (the pairing flow has the same precedent).
- Locks: partial wake lock + high-performance Wi-Fi lock while a client is connected; multicast lock
  only while advertising. Release on last disconnect and in `onDestroy`.
- Battery: idle stop, optional low-battery stop, no boot start, no background start without user action.
  Screen may be off; the desk display keeps running.

## 8. Discovery, QR and UI

- mDNS is optional and never on the join critical path (browsers cannot resolve it reliably): advertise
  `_omadesk._tcp` through `NsdManager` with TXT (`v`, `name`, `players`, optional tunnel URL) only while
  the service runs; unregister on stop. It is useful for future native clients and desktop tooling.
- Primary join: QR plus copy/share link using N6's payload (one-time 128-bit ticket, URL fragment only).
  QR is rendered on the phone with ZXing core (no camera permission needed). URL forms:
  `http://<lan-ip>:8787/join#<payload>` or `https://<route>.<id>.opentunnel.xyz/join#<payload>`, rotating
  on expiry.
- UI placement: a new `Card("Remote play")` in `SettingsScreen.kt` (start/stop, LAN/Tunnel mode pills, QR,
  address with Copy/Share, connected players with slot/role/RTT/kick/reassign, lease transfer, rotate
  secret, panic stop), reusing `Pill`, `Toggle`, `SubSection` and `SliderRow` from
  `SettingsComponents.kt`. Optional TouchpadActivity status chip and QS tile later.

## 9. Zero-telemetry opt-in exception

Omadesk's invariant is zero telemetry and no external network calls outside loopback Wireless
debugging. Remote play is off by default and is the explicit exception:

- No analytics, crash reporting or third-party SDK is added. The only external connection is the
  opentunnel bridge, only while the user has enabled tunnel mode (LAN-only mode makes no external calls).
- The user opts in from the Settings card; the tunnel URL/token are never logged, and the tunnel identity
  lives in app storage (backup is already disabled).
- When implemented, record the exception in `AGENTS.md` and `CHANGELOG.md`; do not broaden it beyond this
  feature.

## 10. Cleanup and neutralization

| Event | Host actions |
| --- | --- |
| Client disconnect / kick | Neutralize that client's pad (sticks center, triggers 0, buttons/hat 0), release its mouse buttons and keys, stop its rumble; hold the slot 10 s for resume, then stop the pad if unused |
| Watchdog (1 s without keepalive) | Same neutralization immediately; slot grace and resume token (10 min) as above |
| Lease transfer or holder drop | Release all held buttons/keys of the previous holder, stop its pointer motion, notify clients |
| Phone lock | Pause remote input (no injection, neutral pad), keep sessions alive |
| Resume | Validate the 32 B token, restore the slot if still held, require a fresh full-state snapshot |
| Helper binder death / helper restart | Mark input offline in the UI, neutralize all pads, retry helper start through the existing Adb path when the desk is present |
| Desk stop / monitor unplug | Disassociate pads, `pointer_stop`, `gamepad_stop_all`, stop the remote service if no desk |
| FGS stop / panic stop | Revoke tickets and leases, stop tunnel child, unregister mDNS, close server, release locks |
| App crash | Helper binder death triggers stop-all; uinput children exit on stdin EOF |
| Reboot | Nothing persists except preferences and the optional tunnel identity in app storage |

## 11. Module/file table

New package `app/src/main/java/dev/omadesk/remote/`:

| File | Responsibility |
| --- | --- |
| `RemoteHostService.kt` | FGS lifecycle, notification, wakelocks, start/stop, idle policy |
| `RemoteServer.kt` | Ktor CIO :8787: assets, `/join`, `/ws`, `/health`, Host/Origin checks, Noise boundary |
| `RemoteProtocol.kt` | N4 frame codecs and message types (pure Kotlin, JVM-tested, shared golden vectors) |
| `RemoteSession.kt` | Per-client socket, caps, role, slot, Noise state, heartbeat, send queue |
| `PlayerSlots.kt` | Slot allocation/release, client-slot mapping, controller number reporting (pure Kotlin) |
| `LeaseHolder.kt` | Pointer/keyboard lease owner, held-state tracking, transfer/release (pure Kotlin) |
| `RemoteInput.kt` | Routes validated events to `ShellClient.pointer/gamepadSlot/key`; aggregation and per-client release |
| `RemoteTunnel.kt` | opentunnel child supervision (Option A) or in-process client (Option B), URL/status |
| `RemoteDiscovery.kt` | Optional NsdManager advertisement |
| `RemoteQr.kt`, `RemoteUi.kt`, `RemotePrefs.kt` | Join payload/QR, Settings card, preferences |
| `RemoteApprovalActivity.kt` (optional) | Host approval dialog with SAS phrase |

Assets: `app/src/main/assets/remote/` (Rune build output: `index.html`, JS glue, WASM and hot chunk;
committed with a version marker).

Tests: `app/src/test/java/dev/omadesk/remote/` for protocol vectors, slot allocation, lease state machine
and input aggregation.

Helper changes (`app/src/main/java/dev/omadesk/shell/`):

| File | Change |
| --- | --- |
| `GamepadHub.kt` (new) | Per-slot uinput processes, descriptors, display association, FF rumble routing |
| `GamepadHid.kt` | Slot-aware register/inject helpers (pure functions stay) |
| `ShellServer.kt` | New slot commands, slot-aware transactions and rumble callback, VERSION 2, stop-all on binder death |
| `ShellClient.kt` | Per-slot gamepad caches/API, `onRumble(slot, strong, weak)` |
| `TouchpadActivity.kt` | Update rumble call site (and optional remote status chip) |

Other changed files: `AndroidManifest.xml` (service + `WAKE_LOCK`), `SettingsScreen.kt` (Remote play
card), `Prefs.kt` (remote settings), `app/build.gradle.kts` (Ktor, ZXing, optional jniLibs packaging).

## 12. MVP cut vs later

- **MVP (P1 LAN):** `RemoteHostService` + Ktor :8787 + Rune assets; Noise + ticket + approval; roles
  VIEW/GAMEPAD/POINTER; one remote client plus the local pad; two pad slots; rumble routing; QR/copy
  link; client list and kick; pointer/keyboard lease with release-on-drop.
- **P2 (tunnel + friends):** Gate-0 tunnel, opentunnel child or Kotlin client, share link, LAN/tunnel
  race, 4 clients, slot management UI, reconnect (10 s slot grace / 10 min resume), battery and idle
  policy.
- **P3:** 8 pads, uhid controller identities, pointer-lease UI polish, mDNS consumers, audio monitor
  (WebRTC only; opentunnel is TCP-only), desktop relay for audio/video.

## 13. Risks and open questions

1. **Gate-0 (opentunnel on Android):** no upstream Android binary; exec from `nativeLibraryDir` on
   HyperOS is unverified; `extractNativeLibs=true` needed for Option A. Option B removes exec risk but
   adds protocol-reimplementation risk.
2. **N identical uinput pads on HyperOS:** AOSP assigns unique descriptor nonces, but OEM InputReader
   behavior must be verified; fallback distinct names or uhid. Also verify games see P1..P4 separately.
3. **Helper ABI across app updates:** slot-aware transactions require the VERSION ping and a helper
   restart after update (existing `start-helper.sh` flow); old helper means rumble/extra slots fail
   gracefully.
4. **OEM doze/FGS killing and Wi-Fi power save:** specialUse FGS + wake/Wi-Fi locks + idle stop; verify a
   30-minute session and a 30-minute idle tunnel.
5. **Tunnel TCP head-of-line blocking** under loss (N8 experiment 2) - no UDP escape hatch; adaptive rate
   and drop-oldest policy are the mitigations.
6. **Pointer/keyboard are full host control:** role approval, visible lease indicator, lock pause and
   panic stop are the only real safeguards; keep them host-enforced.
7. **Ktor dependency size** for the APK; Java-WebSocket + NanoHTTPD is the lighter fallback.
8. **Client-code trust in tunnel mode:** the tunnel-domain operator is in the HTTPS trust boundary
   (N6); LAN pairing avoids it. Document it for remote mode.
9. **Token/URL exposure:** tunnel URLs appear in certificate transparency logs and are not auth; Noise
   and the one-time ticket remain mandatory in both transports.
10. **Tunnel child lifecycle:** a supervised child is not part of the app's process group guarantees;
    explicit kill on stop and a watchdog are required, and OEM memory pressure can kill it.

## 14. Verification checklist

- Unit: N4 golden vectors (Kotlin mirror), slot allocation/reassignment, lease transfer/release, input
  aggregation with multi-client buttons, join payload parsing.
- Helper: `getevent -pl` / `dumpsys input` show N distinct pads with distinct descriptors and the same
  display association; rumble JSON routes to the right slot; `gamepad_stop_all` leaves no input devices.
- Host: two browsers concurrently (LAN), one through the tunnel; disconnect/kick/watchdog matrix from
  section 10; helper kill and restart; app kill; monitor unplug/replug re-association.
- Battery/latency: N8 experiments 1, 2 and 4; Gate-0 60-minute reachability.
