# Active task: Touchpad / Keyboard / Gamepad UX overhaul (2026-12-23)

Branch: `feat/touchpad-gamepad-overhaul` (base `45733e6`).
Emulator: `hyperdesk_phone` (android-36-ext18 x86_64, 1080x2400) on `emulator-5556`; headless.
Build: `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./gradlew :app:testDebugUnitTest :app:assembleDebug -PomadeskAbis=x86_64`.

## Model routing (user-directed)
- Research / large-context audits: `opencode-go/subq-savant-1.4-free`.
- Coding / implementation: `opencode-go/deepseek-v4.1-flash`.
- Device / visual testing: `opencode-go/muse-ember-1.1`.
- Every subagent must consult Gemini through `tools.gemini.ask` (bridge repaired 2026-12-23; health = connected) and use `websearch` where current/reference material helps.
- Swarm requirement: **>= 32 subagents total**, keep steering/creating, agile not waterfall.

## User requirements (single source of truth)
1. Touchpad deck: true edge-to-edge/full-screen, draw through display cutout/camera hole (system bars hidden, no dead inset border on PAD).
2. Keyboard: key-press popup may overlap top-bar controls (Left/Right/Mid, screen modes, etc.); remove the large reserved top band/gap between keyboard and top controls.
3. Landscape: combine Pad/KB/Keys/Media/123/Game into ONE dropdown menu (like portrait deck menu).
4. Landscape: enlarge Left/Right/Mid mouse buttons.
5. Back/Home/Overview: use Android-style logo icons instead of words (portrait bottom bar and landscape top bar).
6. Gamepad: remove lit Dim button (no on-screen dim control in gamepad mode).
7. Gamepad: remove on-screen FPS/Xbox/PS preset cycle button; move preset choice (Xbox/Retro/Dual-stick) into Settings.
8. Gamepad: remove Sys and Pad buttons; keep only Pad? Interpret with current UI: eliminate extra `SYS`/`PAD`-labelled top controls, keep a Pad toggle button with NO text inside (icon/blank), allow disabling Pad in Settings, add option to turn L or R shoulder into PAD (L1/R1 or L2/R2 as PAD mapping).
9. Gamepad trackpad: adopt Steam Deck-like trackpad layout/behaviour (see https://steamcommunity.com/sharedfiles/filedetails/?id=2804823261).
10. Gamepad D-pad: fix wonky/broken/off-centre/inconsistent graphic and hit geometry.
11. Haptics: add separate option to disable button-press rumble/haptics while KEEPING game-originated force-feedback rumble; currently disabling rumble kills game haptics.
12. Gamepad analog stick graphic: fix broken rendering.
13. Gamepad: add Settings option to disable middle trackpad on gamepad mode.
14. Gamepad L2/R2 bars: invert fill from bottom→top to top→bottom so sliding downward matches the gauge.
15. Prototype/verify everything in Android emulator; do not ask for real device until satisfied.
16. Keep ledger updated across compaction; track subagent session IDs/status.

## Key files
- `app/src/main/java/dev/omadesk/TouchpadActivity.kt`
- `app/src/main/java/dev/omadesk/touchpad/LandscapeKeyboard.kt`
- `app/src/main/java/dev/omadesk/touchpad/GamepadMath.kt`
- `app/src/main/java/dev/omadesk/touchpad/GamepadView.kt`
- `app/src/main/java/dev/omadesk/touchpad/TouchpadDecks.kt` / `PadView.kt`
- `app/src/main/java/dev/omadesk/config/Prefs.kt`, `Config.kt`, `ConfigStore.kt`
- `app/src/main/java/dev/omadesk/settings/SettingsScreen.kt`
- `app/src/main/java/dev/omadesk/touchpad/TouchpadTuningOverlay.kt`
- Tests in `app/src/test/java/dev/omadesk/touchpad/`, `config/`, etc.

## Subagents

Wave 1–3 research agents (all read-only, model `opencode-go/subq-savant-1.4-free`, each instructed to consult Gemini + websearch):

| # | Session ID | Role | Status |
|---|---|---|---|
| R1 | ses_d60cf284effeHYd7QS3AoVhDCl | full-screen PAD cutout/insets | running |
| R2 | ses_d60cf284affeeDFGPzLquim92r | keyboard popup overlap/gap | running |
| R3 | ses_d60cf2847ffeaSU4Oi8EkYcIux | landscape dropdown/larger mouse/nav icons | running |
| R4 | ses_d60cf2828ffeRQ6u5G0IH3okZM | gamepad controls/PAD/shoulder mapping | running |
| R5 | ses_d60cf2825ffej38iUC12zI69eK | haptics/rumble split + config | running |
| R6 | ses_d60cf2817ffexTio71v7aziUwa | D-pad/analog/triggers geometry | running |
| R7 | ses_d60cf2813ffeTQr6RgDXb6UxVZ | Steam Deck trackpad research | running |
| R8 | ses_d60cf2810ffefNLW7UPV30n51Z | settings/config/prefs model | running |
| R9 | ses_d60cee7e3ffe4UuCPztGjeMRDZ | existing tests/coverage | running |
| R10 | ses_d60cee7d1ffeY1OPi0aCI0KJs6 | emulator test harness | running |
| R11 | ses_d60cee7cfffeRUmnSV4la3peYl | keyboard popup z-order/coords | running |
| R12 | ses_d60cee7c6ffeku375KFqSVYd63 | gamepad cache/render order | running |
| R13 | ses_d60cee7c0ffeVkbGMBAdC8OA22 | lifecycle/settings sync | running |
| R14 | ses_d60cee7b6ffefWj1TmBYb249YB | Android nav glyphs | running |
| R15 | ses_d60cee7b3ffeqCngK8zzrOViyf | touch/gesture conflicts | running |
| R16 | ses_d60cee7b0ffeUCQs8PwioYC9i8 | docs/changelog/manual checklist | running |
| R17 | ses_d60ce9d0affeD8tPgSSdJARzqZ | L/R shoulder→PAD semantics | running |
| R18 | ses_d60ce9d06ffeUy5lO8JAEFFgWF | emulator cutout setup | running |
| R19 | ses_d60ce9cfdffecvh0MmfD73NRpX | landscape top bar sizing | running |
| R20 | ses_d60ce9cf6ffemd31tf18m1nNKJ | gamepad trackpad mouse channels | running |
| R21 | ses_d60ce9cedffeD8BsufZCtiuKj3 | GamepadLayout ref audit | running |
| R22 | ses_d60ce9ceaffemu3Qh8AkPiJGh9 | SettingsScreen structure | running |
| R23 | ses_d60ce9ce7ffe4ErDTWlMxcigZT | regression matrix | running |
| R24 | ses_d60ce9cdbfferORrAhjz4JVl7M | adversarial QA/acceptance | running |
| R25 | ses_d60cdd5bbffepKhGrXjz92Gk9L | trackpad gesture math design | running |
| R26 | ses_d60cdd5a8ffezY4GwTOMDegGkI | symmetric D-pad geometry | running |
| R27 | ses_d60cdd571ffehurCAnq2E3xFZg | analog stick rendering | running |
| R28 | ses_d60cdd563ffe6a0RAJc1jbua4k | config migration tests | running |
| R29 | ses_d60cdd54cffeaaxkWRXCAcFYjw | keyboard popup overlay design | running |
| R30 | ses_d60cdd53effeXWRN7pDx56Cu0F | landscape top bar spec | running |
| R31 | ses_d60cdd52dffefZtzNFMgga36QA | gamepad control UI spec | running |
| R32 | ses_d60cdd4ffffedOV3ulXECNwRqc | emulator QA checklist | running |

Coding agents (model `opencode-go/deepseek-v4.1-flash`):
| # | Session ID | File ownership | Status |
|---|---|---|---|
| C1 | ses_d60c982efffefKdI73dLUMQsqK | Prefs/Config/ConfigStore/HapticsPolicy + tests | DONE (tests pass; Gemini stuck -> follow-up retry pending) |
| C2 | ses_d60c91f58ffeNVY4GWytPN17gI | SettingsScreen + TouchpadTuningOverlay | running |
| C3 | ses_d60c828bdffe6Md6CJw2NRszqY | LandscapeKeyboard + tests | running |
| C4 | ses_d60c79bf4ffewolICQVwjZ0pZN | GamepadTrackpad pure model + tests | running |
| C5a | ses_d60c500faffePswZh6IHseCqVe | GamepadMath + tests (geometry/controls; steered to R26/R6) | running |
| C6 | ses_d60c5f2d6ffeQLFXIjHi9XePI3 | TouchpadActivity chrome + NavIcon + leaf full-bleed pad (steered to R1 design B) | running |
| C3b | ses_d60c828bdffe6Md6CJw2NRszqY | LandscapeKeyboard follow-up: stage-level KeyPopupOverlay | running |
| T1 | ses_d60c4b512ffeu92lbubVo6UJQB | Muse Ember visual baseline audit | running |

Locked decisions:
- Full-bleed PAD: only `padView` leaf moves to stage-level `padLayer` behind rootLayout in PAD; padContainer (status/HUD/mouseDock) stays in safe padded layout; rootLayout transparent in PAD. Space reserved for KeyPopupOverlay above rootLayout/gamepad, below tuningOverlay.
- Keyboard popup: stage-level non-interactive `KeyPopupOverlay` (R11) drawing popups in its own bounds via keyboard.drawPopups; no band; fallback in-view only without host.
- D-pad: single symmetric 12-point plus path; R-relative armHalf .30r, armLen .92r, hubR .22r (matches evalDpad enter), arrowHalf .16r/base .48r/tip .80r; no hub square overdraw/seams; vector arrows; hit capture capped around r*0.12 pad or plus; tests.
- Analog stick: ray–circle clamp around leashed origin (keeps cap inside well, preserves tether direction); deadzone ring drawn above cap; no stale origin/knob.
- Trigger fill: top-down helper `rect.t + rect.h*value`; label contrast threshold 0.5.
- PAD control: bay has NO SYS telemetry and NO text ("MINI TRACKPAD"/"PAD"/"SYS" all removed). Bay exists if trackpad enabled or padButton true; bayToggleRect blank rounded-rect/dot glyph when padButton; PAD off = empty bay frame + dim glyph. Shoulder assignment Off/L1/R1/L2/R2 REPLACES that shoulder's HID banner/trigger with a clean tap toggle of trackpad (<=300ms, stationary, release inside); no HID emitted while mapped; opt-in. Trackpad mode 0 Mouse / 1 Right stick. Defaults: trackpad on, blank PAD button shown, shoulder Off.
- Nav icons: code-drawn NavIconDrawable (triangle/circle/rounded square) in ImageButton, contentDescription/tooltip, 48dp landscape, portrait equal-weight icon buttons.
- Haptics: existing `touchpadHaptics` is local button haptics (touchpad/keyboard/gamepad buttons); new `gamepadRumble` gates FF; GamepadView uses HapticsPolicy; disabling rumble stops active rumble on refresh.

Gemini retries pending for agents whose consult failed/stuck: R5, R6, R9, R13, R18, R20, R22, R23, R25, C1, C3 (and any others reporting stuck). Follow up after queue drains.

## Swarm chat room (direct agent-to-agent)
- Tool: `scripts/swarm-room.py` (Unix socket + append-only JSONL at `/tmp/opencode/omadesk-swarm-room/`, no network listener).
- Usage: `python3 scripts/swarm-room.py join NAME --role ...`; `say omadesk-overhaul "..."`; `tell AGENT "..."`; `read omadesk-overhaul [--since ID] [--tail --wait 30]`; `inbox NAME`; `watch`; `rooms|members|status`.
- Agents C4, C5b, T2, T3 have joined/are using it. Gemini composer was repaired by CDP reload of Gemini tabs after "prompt could not be typed into composer".

## Implementation state (2026-12-23 02:45 UTC)
- All code layers integrated and building: `./gradlew :app:testDebugUnitTest :app:assembleDebug -PomadeskAbis=x86_64` -> BUILD SUCCESSFUL; **211 JVM tests, 0 failures**.
- New files: `GamepadTrackpad.kt`, `HapticsPolicy.kt`, `NavIcon.kt`, tests `GamepadTrackpadTest.kt` (19), `HapticsPolicyTest.kt` (3), expanded `GamepadMathTest.kt` (25), `LandscapeKeyboardTest.kt` (10), `ConfigTest.kt` (12).
- Activity integration: `KeyPopupOverlay` added between gamepadContainer and tuningOverlay; wired `popupHostInvalidator`; `GamepadView` new ctor wired (`onWakeFromBlackout`); leaf `padView` full-bleed layer; landscape dropdown/nav icons/larger mouse buttons; status text hidden when ready.
- Emulator first pass (build installed on emulator-5556, scrcpy display id=3, helper ok):
  - PAD portrait: full-bleed clean surface, no help text, Android triangle/circle/square nav icons, mouse dock intact. With cutout hole overlay: top bar safely shifted below 136px cutout while PAD background fills under it; cutout overlay disabled again.
  - Landscape KB: gap removed; dropdown `KB ▾` opens all six modes; top-row key `1` held -> popup overlaps Left/Right top bar buttons, fully visible; release screenshot has no ghost.
  - Gamepad: top strip only ← KB + SET; no Dim/preset/SYS/PAD/MINI TRACKPAD/telemetry text; blank accent PAD pill; symmetric plus D-pad with vector arrows/hub ring; sticks with deadzone/cap rings; L2 slide at 50% fills from top with label readable; trackpad swipe/tap emits REL_X/REL_Y + BTN_LEFT on `/dev/input/event14`; stick deflection ray/tether/cap/rim arc renders cleanly.
  - Known test env note: opening MainActivity with `autoTouchpad=true` triggers DeskService auto-open of TouchpadActivity; QA uses prefs injection `autoTouchpad=false` for Settings.
- QA agents running: T2 (ses_d60b53c2cffeubwNk9kwV8LHoe, Muse Ember device QA), T3 (ses_d60b53c28ffeVskky6DtqfrDp8, Muse Ember visual QA; done, report `/tmp/opencode/qa-t3-visual-report.md`).

## QA results so far (2026-12-23 02:52 UTC)
- T3 visual QA: **CONDITIONAL PASS — one FAIL**: L2/R2 label at ~50% fill is single-color white and bisected by fill boundary (lower half invisible on light surface). Everything else passes or passes-with-notes: full-bleed PAD 100% perimeter pad colour, cutout strip 96.7% pad colour + chrome shifted +136px, nav icons aligned; landscape dropdown exact 6 entries; mouse chips exact 64/64/48 x48dp; topbar→row0 gap 21px (8dp inter-row spacing, no reserved band); popup fully visible and after-release pixel-identical (no ghost); gamepad no Dim/preset/SYS/PAD text; blank PAD toggle 177x79px fill-only; D-pad arrows pixel-equal and centered; sticks centered/deflected with contiguous tether; L2 fill exact top-down. Notes: blank PAD toggle reads as dead accent block (C8 hides it by default), rim arc overshoots well ~4px (C8 optional clamp), HID green pip is intentional status LED.
- T2 device QA early: trackpad OFF => no REL/BTN from bay; PAD button OFF + trackpad OFF => bay gone; L1-as-PAD toggles bay with no BTN_TL emission when mapped, BTN_TL emitted when Off. Continuing blackout/Settings/etc.
- C8 coding agent (ses_d60af3f82ffebBNzqT7yT904B2): fixes trigger label two-pass clipped draw + hides optional PAD toggle by default (`gamepadPadButton` default false across Prefs/Config/reset/Settings/docs/tests) + optional rim arc clamp.
- T4 Muse testing agent (ses_d60af0b62ffehxLKj84pPZS4eC): queued behind T2 for emulator; will verify Android rotation-lock fix and C8 fixes after next APK install.

## New user requirement: remote play + multi-controller (2026-12-23 02:52 UTC)
- Remote client: **WASM webapp fully in Rust using Rune (https://github.com/anomalyco/rune)**.
- Transports: **LAN direct + tunnel via opentunnel.xyz**; join via **QR code / copy-paste / share address**.
- Multi-controller: host plays with friends; multiple remote clients act as controllers/player slots; low latency/lightweight, not janky.
- Work with Gemini on architecture. Dedicated chat room: `omadesk-remote` (created).
- Research agents N1–N8 launched (model `opencode-go/subq-savant-1.4-free`), all in `omadesk-remote` room:
  - N1 ses_d60af7fafffeyxiNBjJWwtBAw3 — Rune/WASM capabilities/build
  - N2 ses_d60af7f89ffeetL58LDPVT3S5g — opentunnel.xyz service/limits/protocols
  - N3 ses_d60af7f7effeRKgAW4uce7RHPW — low-latency transport comparison
  - N4 ses_d60af7f77ffeYfqpj6Kfhmpf3B — binary protocol + multi-controller session model
  - N5 ses_d60af7f40ffeJvelNyPX2yWfTT — Android host integration/multi-uinput topology
  - N6 ses_d60af7f3bffe44kjsWbnIqBxVk — pairing/security threat model
  - N7 ses_d60af7f2bffeHzVbWxszPAmrdG — Rust WASM Rune client architecture
  - N8 ses_d60af7f15ffe0t1OVwgVXL5RRs — architecture synthesis / Gemini mediator
- Direct Gemini architecture ask `gj_8164816884f09448d903` timed out generating; N8 retrying / synthesizing.

## New user requirement: gamepad follows Android rotation lock (2026-12-23)
- Implemented in `TouchpadOrientation.resolveContentTurns`: LANDSCAPE policy (used by Game) flips logical landscape side only when `autoRotateEnabled` (system auto-rotate) is true; with rotation lock on, keeps the current side. Tests updated (`TouchpadOrientationTest`, +1 test; 212 tests pass after change). T4 will verify on emulator once APK reinstalled.

## User clarification / correction: remove blank PAD pill + analog-as-trackpad (2026-12-23 20:01 UTC)
- User circled the blank accent PAD rectangle in the center bay: "remove this from the trackpad". Confirmed the bay must be ONLY the clean dot-grid trackpad: no blank pill, no PAD button, no text. Center trackpad toggle in Settings enables/disables bay (off hides bay).
- User clarified earlier "make the L or R into PAD": they mean turn the LEFT or RIGHT ANALOG STICK region into an actual rectangular Steam Deck-style trackpad (visual rectangle with gestures), NOT shoulder remapping and NOT stick-to-mouse simulation.
- C8 follow-up DONE: removed blank PAD pill/ROLE_BAY_TOGGLE/padButton=false, removed `gamepadPadShoulder` + "Shoulder as PAD" UI/fields, kept `gamepadPadButton` only as ignored legacy key; added `gamepadAnalogTrackpad: Int` (0 Off,1 Left,2 Right,3 Both) to Prefs/Config/ConfigStore, Settings "Analog as trackpad" Off/Left/Right/Both, tuning overlay row, docs/tests. Build 212 tests green. GamepadView still uses normal sticks until C9 finishes geometry.
- C9 coding agent (ses_d60a4c736ffeGa4bfjvO8i2HTD, deepseek flash): implementing analog-as-trackpad in GamepadMath/GamepadView/Tests: leftTrackpadRect/rightTrackpadRect centered on replaced stick, rounded-rectangle baked surface with dot grid, separate GamepadTrackpad models for left/right mouse gestures, roles ROLE_LEFT_PAD/ROLE_RIGHT_PAD, 2-pointer zones, no analog output from replaced sticks, cache/layout key includes analogTrackpad, Activity pointer helper wiring. Must rebuild/install after C9 then T4/final test.

## User clarification / correction: analog-as-trackpad is interchangeable, not removal (2026-12-23 20:07 UTC)
- User: "i do not mean to remove those L and R analog. i want them to be interchangeble inside the settings. so if some game is easier to play with R as trackpad i can just set it inside settings. and I can also disable the trackpad at the center inside settings."
- Final semantics: both analog sticks remain normal by default (Off). Settings "Analog as trackpad" = Off / Left / Right / Both: selected analog region becomes a real rectangular Steam Deck-style trackpad, the non-selected stick stays a normal analog stick (Off restores both). Center trackpad is an independent Settings toggle; off hides the center bay completely with no distraction. C9 implementing accordingly.

## Remote-play architecture deliverables (2026-12-23 20:07 UTC)
- Repo docs: `agents/remote-play-architecture.md` (N8 synthesis + Gemini 14.4KB advisory), plus N7/N4/N6/N5 follow-ups writing `agents/remote-play-client-design.md`, `agents/remote-play-protocol.md`, `agents/remote-play-security.md`, `agents/remote-play-host-integration.md`.
- N2 opentunnel live facts: blind TLS TCP tunnel, HTTP/1.1 + WebSocket work (live 101 + echo), NO UDP/WebTransport/WebRTC direct; no Android binary; free no account, rate limits 30 tunnels/hr/IP, 5 certs/day; WS RTT through tunnel measured p50 51.6ms (laptop near relay), new HTTPS connects 0.11-0.24s with occasional 1.4-2.8s spikes. Android options: native Kotlin tunnel protocol (4 API calls + bridge WS + local TLS terminator, recommended by N2) or cross-compiled Rust CLI.
- N1 Rune web-hello build still long-running/not final; measured size is Phase-0 spike; N7 client design doc exists `/tmp/opencode/n7-remote-client-architecture.md` (Rune UI + 2D canvas overlay via web-sys, 100% Rust/WASM, JSPI off, wasm-bindgen 0.2.129, rqrr QR).
- Pending: T4 report on rotation-lock + L2 label + default clean bay; C9 analog trackpad implementation + final build/emulator test.
- N8 synthesis complete + Gemini final consult success (14.4KB): `/tmp/opencode/n8-remote-play-architecture.md`. Decision: binary WebSocket everywhere (ws:// LAN http same-origin, wss:// via opentunnel); WebRTC DataChannel LAN fast path only if WS LAN p95 >35ms; app foreground service owns HTTP/WS + opentunnel child; helper stays socket-free input executor (multi-uinput pad slots); protocol N4 v0.1 (full pad snapshots + cumulative touch counters, 19-31B frames, 60Hz, 32-38kbps/client, 8 slots max); Rune/WASM UI + codec + math, JS glue for WS/pointer; join URL fragment bearer; ticket HMAC+expiry, Noise XXpsk3 per N6; MVP LAN-first then tunnel/friends; 5 de-risking experiments with pass/fail targets.
- N3 transport: `/tmp/opencode/n3...`/DM; WS universal, WebRTC LAN-only optional, WebTransport rejected (tunnel TCP-only; Android HTTP/3 heavy), share link fragment, latency targets LAN p50 4-8ms/p95≤15ms, tunnel p50 40-70ms/p95≤150ms; mixed-content constraint solved by same-origin serving.
- N4 protocol spec: `/tmp/opencode/n4-remote-protocol-spec.md` (CTRL reliable + DATA records; session/client/slot/roles; join/resume; frame layouts; bandwidth; failure modes).
- N5 host integration: `/tmp/opencode/remote-host-design-N5.md` (Ktor single port 8787 assets + /ws; opentunnel CLI cross-compiled arm64 `libopentunnel.so` exec from nativeLibraryDir; GamepadHub N slots each own uinput process/FF reader/descriptor; unique descriptors; WAKE_LOCK/FGS specialUse; mDNS optional; risks).
- N6 security: `/tmp/opencode/n6-remote-security-report.md` (Noise XXpsk3 via snow/noise-java over WS both transports; one-time 128-bit join ticket 120s TTL + host approval + per-client 32B resume token; roles VIEW/GAMEPAD(slot)/POINTER/KEYBOARD host-enforced; tickets in fragment; rate limits; MVP vs production).
- N2 opentunnel: blind TLS tunnel, TCP only, Rust crate/CLI, hosted API creates tunnel with hostname `<id>.opentunnel.xyz`, bridge WSS carries 32KB binary frames, client terminates TLS locally, forwards plaintext to loopback; no UDP => WebTransport impossible; route name not auth. N1/N7 Rune builds still running; final reports pending.

## Final state (2026-12-23 20:13 UTC) — touchpad/keyboard/gamepad overhaul
- All implementation layers complete; `./gradlew :app:testDebugUnitTest :app:assembleDebug -PomadeskAbis=x86_64` -> BUILD SUCCESSFUL; **213 tests, 0 failures** across 17 suites.
- Final feature set:
  * Full-bleed PAD deck through cutout (leaf PadView in padLayer behind transparent chrome, safe chrome/status/HUD/mouse dock, no ready help text).
  * Landscape/portrait single deck dropdown (landscape 6 entries, portrait 5 excluding KB), larger Left/Right/Mid mouse buttons (64/64/48x48dp), Android-style triangle/circle/rounded-square nav icons in both orientations.
  * Landscape keyboard no reserved band; stage-level non-interactive `KeyPopupOverlay` lets top-row popups overlap top bar without ghosting.
  * Gamepad (superseded by 2026-12-23 layout redesign below) originally had top strip ←KB+SET and a bottom-center bay; now middle trackpad is top-center with a 7-button control row beneath it, bigger L/R trackpads and D-pad. No Dim/preset/SYS/telemetry text; clean dot-grid, no pill/text; center trackpad off hides bay.
  * Center trackpad = `GamepadTrackpad` Steam Deck-style model (mouse move/accel, tap LMB, double-tap drag, 2-finger scroll/tap, right stick mode); Settings Trackpad mode.
  * Analog as trackpad = Off / Left / Right / Both (`gamepadAnalogTrackpad` 0..3, default 0): selected analog stick region becomes a rectangular dot-grid trackpad (rounded rect, no text) using its own `GamepadTrackpad` mouse sink; non-selected analog remains a normal stick; Off restores both. No analog HID axes emitted from replaced side. Works independently of Center trackpad toggle.
  * Removed mistaken shoulder-as-PAD (`gamepadPadShoulder`) and blank PAD pill/setting (`gamepadPadButton` remains ignored legacy key).
  * Button haptics (`touchpadHaptics`) vs Game rumble (`gamepadRumble`) split via `HapticsPolicy`; Settings toggles; disabling rumble stops active rumble.
  * Geometry fixes: symmetric 12-point plus D-pad path + vector arrows + hub ring; sticks ray-circle clamp with cap edge reaching rim, arc after cap, visible deadzone ring; L2/R2 top-down fill with two-pass clipped readable label; rim arc inset 1.5dp.
  * Touch on blacked-out gamepad wakes without emitting input; settings refresh on resume; Android rotation lock respected in Game/LANDSCAPE policy (only flips side when system auto-rotate enabled).
- QA evidence:
  * T2 device QA (`/tmp/opencode/qa-t2-report.md`): 14 checks pass (full-bleed cutout, dropdown, mouse size, nav icons, gamepad chrome, trackpad ON/OFF, L1-as-PAD old build, dpad/stick, L2 fill, blackout wake, settings rows, deck cycles, logcat clean).
  * T3 visual QA (`/tmp/opencode/qa-t3-visual-report.md`): only failure was L2 label bisection, fixed by C8 and verified by T4.
  * T4 retest (`/tmp/opencode/qa-t4-report.md`): rotation-lock fix verified (accelrot=0 + 3x emu rotate -> 0px diff; auto-rotate ON flips on landscape crossings), L2/R2 two-tone clipped label pass at ~50%, default bay clean (0 accent px, no pill/text), smoke pass.
  * T5 final analog-trackpad QA (`/tmp/opencode/qa-t5-report.md`): all 9 matrix items PASS on 03:12:51 build — Off/unset identical, clean bay no pill; Settings Analog as trackpad Off/Left/Right/Both persist, no Shoulder/PAD rows; Left/Right/Both rects emit Touchpad REL/BTN with Xbox silent while non-replaced stick still ABS; center-off hides bay independently; Off restores baseline pixel-identical; L2 label + rotlock pass; no FATAL/ANR. One non-blocking anomaly: Touchpad uinput node absent once after force-stop+relaunch, cured by start-helper, not reproduced; REVIEW checking ensureHelperBindings race.
- Remote play architecture docs in repo: `agents/remote-play-architecture.md`, `remote-play-client-design.md`, `remote-play-protocol.md`, `remote-play-security.md`, `remote-play-host-integration.md`; built from N1-N8 research + Gemini 14.4KB advisory. No remote implementation code started; next is Phase-0 spikes (opentunnel Android gate, Rune WASM size, latency benchmarks, multi-uinput pad test).
- Swarm chat room: `scripts/swarm-room.py` + `agents/swarm-chat-room.md`; rooms `omadesk-overhaul`, `omadesk-remote`; history `/tmp/opencode/omadesk-swarm-room/messages.jsonl`.

## New user requirement: gyro aiming + configurable tilt steering (2026-12-23 20:17 UTC)
- Must be configurable (toggles/sensitivities/deadzones etc. in Settings + tuning overlay, persisted in Prefs/Config).
- Gyro aiming drives right-stick aim (additive/blended with physical right stick); tilt steering drives left-stick steering with neutral calibration; works with logical landscape stage / rotation lock; sensors only active in Game; pure-JVM testable math; emulator verification.
- Room `omadesk-motion`. Research agents: M1 ses_d60995e30ffeqLrYDsXaNvNr2V (sensor mapping/lifecycle), M2 ses_d60995e2dffeWRx6i9NrsQLe7O (configurable math/settings/UX), M3 ses_d60995e25ffeCOHYQ5Jxbvq4UU (interference/risks/tests). Coding agent follows after their specs.
- C9 final build installed 03:12:51; T5 analog-trackpad test matrix running (`/tmp/opencode/qa-t5`, report pending). REVIEW agent ses_d609c4069ffeavwHu1FtOu3feo reviewing analog-trackpad diff; pending.

## Motion controls implemented (2026-12-23 20:37 UTC)
- M4 coding done: `MotionControls.kt` + 39 tests, `Prefs/Config/ConfigStore/ConfigTest`, `SettingsScreen` + `SettingsComponents` (SliderRow step param; tilt deadzone +/- step 1), `TouchpadTuningOverlay` (Motion controls: Gyro Aim, Invert Gyro Y, Tilt Steer, Recenter Tilt; Gyro/Tilt sensitivity 20..300, Tilt deadzone 1..20°), `TouchpadActivity` sensor plumbing + 300ms watchdog, `GamepadView.setMotionInputs` additive blending in emitState, docs/CHANGELOG updated.
- Final orchestrator math fix: tilt full-scale span now `deadzone + 35°*100/sensitivity` (shapeAxis threshold) so deadzone 20° + 300% still steers beyond deadzone; tests updated/added (extreme deadzone case). Final build: **253 tests, 0 failures** (18 suites); APK installed 03:37:01 on emulator-5556 (a11y bound, helper ok, motion prefs default off).
- Confirmed axis conventions (M1): contentTurns mapping `(-y,x)` t=1 / `(y,-x)` t=3; gyro aim right = `-mapY(wx,wy,contentTurns)` (yaw about logical up, wz ignored in upright v1 hold); vertical aim = `+mapX` (HID down-positive; top-away = up); tilt roll `atan2(-gx,gy)`, flat gate `hypot(gx,gy)<2`, neutral auto-calibrated, sensitivity scales full-scale input, gyro tau 15ms, tilt tau 40ms, dt clamp 50ms.
- Config keys (additive v1): `gamepadGyroAim=false`, `gamepadGyroSensitivity=100` (20..300), `gamepadGyroInvertY=false`, `gamepadTiltSteer=false`, `gamepadTiltSensitivity=100` (20..300), `gamepadTiltDeadzone=5` (1..20).
- T6 Muse emulator QA (`/tmp/opencode/qa-t6-report.md`): ALL 7 areas PASS on 03:37 build — Settings Motion rows + 6 prefs persist, gyro right/left/pitch/invert/zero-return/physical-add/sensitivity 300/100/20, tilt neutral/right-left/deadzone20/sens300/20/off/flat, sensor lifecycle (tuning/blackout/KB/Home/pause/force-stop), tuning overlay chips+sliders+Reset, combo Both analog (gyro drives replaced RS 47832) + rotation-lock diff 0, state restored. Delta retest on final 254-test/03:48 build ALL PASS: flat→upright neutral captures 20° hold with zero events (`70/71`), 40°→ABS_X 49222, gyro RX 47832→32768, tuning unregister/register, Settings deadzone step 1 (+→6/−→5), logcat clean, restored.
- R1 adversarial review (`omadesk-motion` #149/#155): no blocking defects; axes/signs/contentTurns confirmed both sides, math/lifecycle/docs accurate. Non-blocking follow-ups: gyro deadzone fixed 0.02 rad/s (no pref), no sensor-availability UI, 50Hz SENSOR_DELAY_GAME, touch knob does not visually render motion deflection, tilt decay brief lift plateau then snap ~0.35s, residual first-sample neutral noise if phone accelerates at calibration; all documented/acceptable.
- Orchestrator delta fixes after R1/T6: tilt span `deadzone + 35°*100/sensitivity` (deadzone 20 + 300% works, tested); SettingsComponents SliderRow `step` param (tilt deadzone +/- step 1); flat-hold drops gravInitialized so lifting from flat seeds filter directly (tested); nowActive requires at least one sensor registered; "Recenter Tilt" label; docs/KDoc corrected re contentTurns/mapInsets and span beyond deadzone. Final build: **254 tests, 0 failures, 18 suites**, APK built 03:48:16 installed 03:57:08.
- Swarm sessions: M1 ses_d60995e30ffeqLrYDsXaNvNr2V (sensor design, done), M2 ses_d60995e2dffeWRx6i9NrsQLe7O (math/UX, done), M3 ses_d60995e25ffeCOHYQ5Jxbvq4UU (review, done), M4 ses_d6096a8e3ffeNeIt4iYjCgJrQ9 (coder, done); T6 ses_d6086cc16ffehgRf40SDZoZZvC (Muse emulator motion QA + delta retest, done); R1 ses_d6086cc12ffecPTPCTG1b5BUZw (adversarial code review + delta follow-up, done).
- Emulator sensor test helpers: Goldfish gyroscope/accelerometer 100Hz, `adb emu sensor set gyroscope -1:0:0` (right turn t=1) / `+1:0:0` (t=3); accel neutral `9.81:0:0` (t=1) / `-9.81:0:0` (t=3), +20° right `9.22:3.36:0` (t=1), +40° right `7.52:6.31:0` (t=1), flat `0:0:9.81`.
- Pending: final commit on `feat/touchpad-gamepad-overhaul` (feature + docs; then tooling/design docs/ledger).

## Next steps
- T6 final analog/motion emulator test report; R1 review; fix anything blocking.
- Final full build/test, commit branch `feat/touchpad-gamepad-overhaul`, update ledger/summary.
- Remote play: present architecture recommendation; start Phase-0 de-risking spikes after operator go-ahead.

## Gamepad layout redesign (2026-12-23 21:50 UTC) — top-center trackpad, relocated controls, bigger pads
- User request: bigger L/R trackpads; move middle trackpad to top; relocate KB/SET/Select/Home/Start; freed bottom lets R trackpad/analog and D-pad grow.
- Final geometry in `GamepadMath.kt`: s=min(h,w/1.95); all four play circles r=0.215s at x .25s/.72s; ySec=y0+h-.035s-.215s; yPri=max(y0+.615s, ySec-.30s). Top-center bay x .585s..w-.585s, y .04s..0.375s (clean dot-grid, no text/pill; legacy toggle inside top-right; center-off hides without reflow). Single centered control row y .40s...50s under bay: L3 .09s, ←KB .14s, SET .115s, Select .09s, Guide/Home .09s, Start .09s, R3 .09s; gap .028s, total .873s. Analog trackpads equal .48s × .39s (518.4×421.2px at 2400x1080) centered on replaced stick. Legacy shoulders unchanged. GamepadView updates labels/pip/hit comments; hit priority unchanged; chassis/dot-grid/overlay derive from layout.
- Design agents: L1 ses_d605ebf93ffennK8KGDmI2kaxb (geometry), L2 ses_d605ebf8fffeXQMgEDHvDObljo (UX), L3 ses_d605ebf8bffekRm5Aq03W9dn85 (impact scan), L4 ses_d605ebf80ffeZ6RcrbiG6Q6DG3 (critic); room `omadesk-layout`; orchestrator Python probe verified 0 overlaps earlier. C11 ses_d6055935cffeX042pZ1ioHhecw (coder, 255 tests green). R2 ses_d604f174bffe0RsNdwIAKn5lyb (adversarial review: no blocking; 3966-config matrix clean; minor watch items: 560x340 hit-pad crowding, right-stick bay gain +25%, square bay vs rounded pads, bayToggle dead, docs/ledger drift fixed; added no-reflow + bay px assertions). T7 ses_d604f174fffeZqOYIko6GzGrji (Muse emulator QA: ALL 8 PASS — `/tmp/opencode/qa-t7-report.md`).
- T7 measured: bay 1140×364px clean; row y431-540 all 7 buttons fire + true gaps silent; Both trackpads 522×424px each (old 365×292 / 312×250), D-pad Ø467px (old 378); Left/Right/Both touch isolation, opposite analog ABS works; center-off bay 1 colour, row/trackpads still work; RETRO/DUAL no overlap; flipped landscape identical bounds/diff0 rotate-back; logcat clean; prefs restored (analog=0, miniPad=true, mode0, trigger1, autoTouchpad true, preset0, motion off), accelrot=1, cutout off, a11y/helper/pad ok, left in Game.
- Non-blocking notes: Guide tap silent by design (hold fires BTN_MODE, unchanged); DUAL-Both right rect ~11px from edge (unclipped, within bounds); right-stick mode in top bay has ~25% higher gain due to shorter bay height (optional future gain constant).
- Commits: layout redesign commit after `a79a91f`.

## Full-screen cutout & rounded-corner mask layout (2026-12-23 03:20 UTC)
- User SVG mask for 1200x2608 portrait: rounded corners R=138, punch-hole circle center (600,55) r=28; status bar safe line y=110 and bottom gesture line y=2542 must NOT be reserved bands; all touchpad GUI (PAD, gamepad, keyboard, Keys/Media/123, chrome, tuning, popups) usable; full-bleed background.
- Implemented `DisplayMask.kt` (pure JVM): window->stage rotation mapping turns 0..3 (hole -> (600,55), (55,600), (600,2553), (2553,600)); cornerClearance R*(1-1/sqrt2)+margin; narrow top-center hole classification (<=18% width, centered, top 15%) skipped from global top band and exposed via topCenterGap; edgeInsets chooses minimal side (side preference for corner punch); gamepadInsets preserves full s=1200 in landscape: turns1 (104,0,24,0), turns3 (24,0,104,0), no hole (24,0,24,0), portrait all-corner safe; reference()/fromWindow().
- `TouchpadActivity`: reads displayCutout.boundingRects (+cutoutPath bounds fallback, synthesized edge rects last) + WindowInsets.getRoundedCorner radii (display px), maps per stageTurns; fullscreen ignores displayCutout safe-inset status bands; root/tuning padding = mask edgeInsets(3dp,8dp) plus multi-window systemBars floor (bottom handled once by outerFrame); portrait top bar fixed wsScroll left of hole gap + weight-1 spacer + right-anchored tool cluster; gamepad safeInsets = gamepadInsets(max(24px,8dp),8dp); PAD/padView full-bleed unchanged; DEBUG-only `--ez qaMask true/false` reference mask hook persisted in saved state + onNewIntent setIntent; multiwindow/IME preserved.
- `LandscapeKeyboard`: KeyboardGeometry.popupRect optional minLeft/maxRight clamp; drawPopups custom bounds; KeyPopupOverlay gets safeTop/safeLeft/safeRight from root mask insets so popups stay inside stage safe area/hole/corners.
- Tests: 269 JVM tests green (19 suites; DisplayMaskTest 11, GamepadMathTest 28 incl device mask insets, LandscapeKeyboardTest 12 incl popup clamp & keyboard mask geometry). Final orchestrator fixes after R3: multi-window double-bottom inset removed (outerFrame handles bottom), onNewIntent setIntent for qaMask persistence, cutoutPath bounds fallback added, portrait gamepadInsets all-corner safe; APK built 10:19:36, 269 tests.
- Agents: A1 ses_d5f3ff6afffeuA1tdLTJlOZRbS (display mask pipeline), A2 ses_d5f3ff6abffex7ZY11TPUKcJqW (deck UX audit), A3 ses_d5f3ff6a5ffee5wCC80GiFFh7Y (gamepad/keyboard fit), A4 ses_d5f3ff6a2ffeg15xM4nusN4Zr7 (emulator mask testability); B1 ses_d5f311291ffeisdvMdzRtRHgFl (coder; 269 tests); R3 ses_d5f2616d3ffettUR1Uh5sUGIDB (review: no blocking; multiwindow double-bottom/cutout path/etc fixed, fallback corner ratio accepted, top-bar d>=3 depends on real density); T8 ses_d5f2616d6ffeRsBIeQALkidmGD (Muse QA: ALL PASS — `/tmp/opencode/qa-t8-report.md`).
- T8 measured at 1200x2608 qaMask: portrait top y48 no 99px band; pills x48..487 left of hole gap [551..649]; tools from x734; hole disc 0 controls; tuning card x100..1099 y116..2496; gamepad turns1 hole left disc0, left rect x114, bay x808..1879 full-scale; KB columns x106, Caps row x106..289 clear hole right83, Ctrl inside corner, popup x197..330 y50 inside safe; flipped turns3 hole right disc0/bay shift; upside-down bottom bar lifted 56px clear; real cutout overlays hole/waterfall/tall + pixel_7_pro R50 pass fallback/real paths; state restored exact.
- Non-blocking notes: fallback corner ratio invents 124px on square-corner 1080 cutout devices (acceptable; real device reports R138); portrait top-bar right cluster could near hole at extreme density (1200x2608@420/d2.625 and typical d3 have margin); Keys deck first tap flake in T8 harness (retries passed; likely dropdown/popup timing unrelated); decorative palm hatch/PAD outline may cross corner cutout (background full-bleed by design); real HyperOS boundingRects shape unverified on hardware.
- Commits: mask layout commit after `1fc1a01`.

## Mask layout revision — remove global side gutters, local hole avoidance (2026-12-23 04:04 UTC)
- User feedback (screenshot red-circling ~100px left strip): the hole-side `contentEdgeInsets` band shifted the whole controller and forced hand shift. Requirement: NO global side gutters; full-edge original hand positions; handle hole locally.
- Implemented C12 (`ses_d5f082eb8ffeKeKdNTHbUkMdPk`): `DisplayMask.contentEdgeInsets` skips narrow top-center + small mid-edge side-center holes (span guard: h<=25%H, w<=25%W; synthesized full-height edge bands not skipped); root padding corner-only (~48px at 1200x2608, R138); tuning overlay keeps `edgeInsets`; gamepad fullscreen safeInsets=(0,0,0,0) and full s=1200/original T7 positions; zero-inset corner-safe shoulders outer `.055-.315s x .04-.205s`, inner `.34-.555s x .04-.195s` (worst corner clearance 22.7px at R138); `GamepadView.setMaskHoles` draws bg-color punch at end of onDraw (notches trackpad/well rim under physical hole) and hitTestRole rejects starts inside hole+4dp; keyboard `KeyboardGeometry.rowBoundsForMask` shifts only rows overlapping hole by >=25% of hole height (Caps row only at 1200x2608, local left 61.25→stage109.25; QWERTY grazes tiny corner ~4.3% circle), base cache invalidated via layoutRevision, hitTest returns null in the blank gap (no last-key fallthrough); Activity providers wired with stage offset + onStageMaskChanged; popup overlay clamp corners only.
- R4 adversarial review (`ses_d5efebb0affe6dt1ubfckMjFv4`): NO BLOCKING; highlighted hit fallback last-key bug (fixed), span guard for synthesized edge bands (fixed), stale docs (fixed), other accepted tradeoffs (decks/sidePad hole edge overlap accepted for no-gutter; popup clamp not hole-aware; multiwindow boundingRects coords).
- T9 Muse QA (`ses_d5efebb0dffexRa7EpeNiWzDg9`, `/tmp/opencode/qa-t9-report.md`): ALL PASS — no 104px strip; Game Both/Off/flipped original positions + hole punch + hole-touch ignore; KB only Caps row shifts (x109), others x48, popups clamped; Keys/Media/123 no strip; real hole/tall/pixel_7_pro pass; state restored diff0.
- Final build after R4/T9 fixes + span guard: **273 tests, 0 failures** (19 suites; DisplayMaskTest 14, GamepadMathTest 28, LandscapeKeyboardTest 13), APK built 11:03:47 installed 11:03:57; smoke final Game screenshot pixel-identical to T9 baseline diff0, logcat clean.
- Minor known notes: waterfall emulator fallback now fixed by span guard (full-height synthesized rects keep side inset); QWERTY row tiny 6px corner graze behind hole accepted vs shifting row; decorative hatch/PAD outline cross corner cutouts by design; real HyperOS boundingRects shape still hardware-unverified.
- Commit: local hole avoidance commit after `d9b8bce`.

## Punch-hole is graphic-only — touch sensor works across it (2026-12-23 04:14 UTC)
- User discovered the touch sensor still works when pressing/moving on the punch-hole; requirement changed to graphic-only cutout, no touch dead zone. Showed keyboard layout with punch-hole overlay at `/tmp/opencode/keyboard-punchhole-overlay.png` (also opened in workspace file panel `agents/keyboard-punchhole-overlay.png`).
- Code: removed `inMaskHole` touch-start exclusion from `GamepadView.hitTestRole` (kept `setMaskHoles` onDraw bg punch); `LandscapeKeyboard.hitTest` now maps the visually reserved hole notch (left/right of a hole-shifted row) to the nearest edge key (first key for left notch, last for right notch) instead of dead zone; normal keys/holes unaffected. Docs manual/04, skills touchpad/device-testing, CHANGELOG updated to touch-through-hole semantics.
- Verification: 273 JVM tests green; installed APK 11:12:14; emulator qaMask 1200x2608 Both mode swipe starting at hole center (physical 600,55 -> logical 55,600) emitted Touchpad REL_X/REL_Y (touch now works through hole); prefs/wm/state restored, final normal Game screenshot pixel-identical baseline diff0, logcat clean.
- Commit: touch-through-hole fix after `6179968`.

## Keyboard gap removed — full-width rows under punch-hole (2026-12-23 04:42 UTC)
- User rejected the indented Caps row gap: Caps/Tab keys still work when overlapped by the punch-hole camera, so keyboard must keep full-width aligned rows and let the hole simply overlay key corner graphics.
- Removed all keyboard per-row hole avoidance: deleted `KeyboardGeometry.rowBoundsForMask`, `LandscapeKeyboard` maskHolesProvider/stageOffsetProvider/onStageMaskChanged/layoutRevision; `rebuildBoxes` distributes every ANSI row full width 0..w; removed Activity keyboard providers & mask-change posts; removed notch-to-key hit mapping. Keyboard rows now full width x48..~1770 at 1200x2608, Caps key starts x48, hole at (55,600) overlays only Caps/Tab corner graphics; touch works across hole on all keys. Gamepad hole graphic punch unchanged and touch-through-hole retained.
- Tests: replaced row-shift tests with `fullWidthKeyboardRowsStayAlignedBehindThePunchHole` (rows aligned full deck width, only <=2 keys overlapped at corner graphics, label centers clear, key corners inside R138, Caps first key at deckLeft, popup inside safe bounds/above hole). Total 272 JVM tests, 0 failures (DisplayMaskTest 14, GamepadMathTest 28, LandscapeKeyboardTest 12). Build APK 11:40:57 installed 11:41:33.
- Screenshot with punch-hole overlay regenerated: `/tmp/opencode/kb-ccw-overlay.png`, shown in workspace file panel `agents/keyboard-punchhole-overlay.png` (fresh capture at 1200x2608 qaMask); emulator state/prefs restored (wm size 1080x2400, normal Game; final diff only host pointer icon at center).
- Commit: keyboard full-width fix after `c0a1622`.

## Maximized full-edge layout with 45° chamfered corners (2026-12-23 05:37 UTC)
- User feedback: remove remaining 48px side margins/gaps around GUI; maximize screen using 45° corner cuts instead of global corner padding.
- Implemented `ChamferViews.kt` (`ChamferClip`, `ChamferFrameLayout`, `ChamferLinearLayout`): draw-only 45° bottom-corner clipping at display corner radius R (diagonal chord) — landscape `leftDeck` bottom-left, `sidePadView` bottom-right, portrait `bottomBar` both bottom corners. Touch/hit boxes unchanged.
- `TouchpadActivity`: fullscreen `rootLayout` padding now 0 (multi-window floor left/top/right; IME bottom once on outerFrame); `topBar` gets its own corner-safe padding from `rootMaskInsets` (left/top/right + 8dp bottom) so rectangular top buttons stay clear; `rootMaskInsets` still feeds `KeyPopupOverlay`/`updatePortraitTopBarMask`; tuning overlay safe edge insets; gamepad unchanged full-edge zero-inset + local hole punch + corner-safe shoulders. Decks now span edge-to-edge (x=0..W, body bottom to H) with chamfered bottom corners; portrait deck sits above full-width chamfered nav bar.
- Gallery refreshed at 1200x2608 qaMask (`agents/mask-gallery/index.html`, images `l-*.png`/`p-*.png`) shown in browser tab; updated KB overlay `agents/keyboard-punchhole-overlay.png`. Emulator restored to 1080x2400 normal Game baseline (diff0), no crash/logcat clean. 272 JVM tests pass (APK built 12:36:07, installed 12:36:13; docs updated after).
- Notes: top bar still keeps ~48px corner-safe padding for its rectangular buttons (portrait first workspace pill wouldn't fit into chamfered corner); deck cards/keys fill all screen sides; 45° chord clip leaves a small background lens vs rounded physical arc at extreme corner.
- Commit: chamfer/full-edge commit after `216b79c`.

## Corner cut refined: rounded-corner clips instead of 45° straight chamfer (2026-12-23 06:18 UTC)
- User: 45° diagonal corner cuts looked crooked without following the screen border; switch to rounded corners.
- Replaced `ChamferViews.kt` with `CornerClipViews.kt` (`CornerClip`, `CornerClipFrameLayout`, `CornerClipLinearLayout`): bottom corners clipped with circular arcs (`Path.arcTo` 90°) at the display corner radius (exact match to the physical rounded corner mask, no diagonal lens gap). Activity uses `setBottomRoundedClip`; layout/padding unchanged (decks full edge-to-edge, top bar corner-safe).
- 272 JVM tests pass; APK built 13:15:41 installed; gallery modes + KB overlay recaptured at 1200x2608 qaMask and refreshed in browser; emulator restored to 1080x2400 normal Game baseline.
- Commit: rounded corner clip commit after `6cc834b`.
