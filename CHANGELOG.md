# Changelog

All notable changes to Omadesk. The format follows [Keep a Changelog](https://keepachangelog.com/),
and versions follow [Semantic Versioning](https://semver.org/).

Each `vX.Y.Z` tag publishes a GitHub Release whose notes are taken from the matching section below.

## [Unreleased]

### Added
- **Full-screen virtual UHID Xbox 360 gamepad (`Game` deck):** on-demand kernel-level controller through `/dev/uhid` (`GamepadHid` + `GamepadMath` + rich multi-touch `GamepadView`) with floating-origin analog sticks, 8-way D-pad hysteresis, continuous ABXY thumb-roll chording, analog triggers, bumpers, L3/R3 latch, Guide hold, Lock mode, OLED stealth, mini trackpad, Xbox/Retro/Dual-Stick presets, deadzone/curve/trigger/D-pad tuning, haptics, and automatic display association to the desktop/virtual monitor so Droid Deck and games receive real controller events while the phone is the controller. Keeps the hardware-controller guard (pause overlay with **Exit gamepad** / **Use as Player 2** override) and ignores Omadesk's own virtual pad plus internal `uinput-xiaomi` devices.

### Fixed
- **Touchpad & Gamepad fullscreen:** edge-to-edge zero-gap layout on portrait and landscape (cutout/IME/multi-window safe insets, hidden system bars restored on focus), no navigation-bar strip at the bottom, tuning sheet cutout padding, and predictive/legacy Back handling for tuning overlay and Gamepad lock/exit.
- **Touchpad, Gamepad & keyboard edge cases:** rotation/background `open(gamepad=true)` and KB→portrait blank deck fixed, orientation unlock on exiting Game, Gamepad stopped when rotating away/pausing/destroying or helper dying, idle OLED blackout no longer fires during held touches/drags or hides typing, `PadView` no longer sticks `BTN_LEFT` on palm/bezel/blackout paths and `ACTION_CANCEL` no longer fires swipes/clicks, sub-16ms trigger/stick flicks can no longer stick in `/dev/uhid`, gamepad holds cancel on slide-off, `Fn` hold-to-chord and alpha-only Caps Lock work in the landscape keyboard, key preview popups stay in bounds, and workspace pills scroll instead of clipping. Added tuning overlay Gamepad settings with persisted sliders.
- **Security & stability hardening:** disabled Android Auto Backup / D2D export (moving ADB keys to `noBackupFilesDir`), validated pairing host state instead of trusting mutable PendingIntent extras, removed plaintext helper-command logging, protected `HelperProvider` and local socket/Binder authentication (fail-closed UID checks, helper-provider UID verification, peer checks), bounded shell timeouts/output and restricted/validated screenshot capture paths and display IDs, fixed `HardwareBuffer`/`Surface`/UHID descriptor/thread leaks, guarded notification extras, capped config imports at 20 MB with JSON depth limits/rule validation and validated imported photos, hardened `PairingService`, `Bridge`, overlay/Desk async lifecycle races, `Decor` stale-gesture callbacks, `Apps` reload coalescing, and `ShizukuBridge` stderr draining.

### Changed
- Removed Discord from the shipped default window rules (`Rules.shipped`) so first-time installs only auto-float system settings, package installers, and permission prompts.
- Changed the default touchpad OLED power mode on open from **Dim** (`1`) to **Normal** (`0`).
- Landscape keyboard now swaps dual-legend symbol keycaps and preview popups (e.g. `1` → `!`) when Shift is active.
- Landscape keyboard `Enter` key now inverts (`surface` fill, `2dp` accent border, accent glyph) while pressed so visual feedback is unmistakable without haptics.
- Touchpad `Keys`, `Media`, and `123` (Numpad) deck buttons now use consistent stateful pressed feedback (accent fill on regular/mod keys, inverted surface/accent border on accent buttons like `⏎` and `Play / Pause`).
- Ignored internal non-external virtual kernel inputs (such as Xiaomi's `uinput-xiaomi`) in hardware gamepad detection, added edge-to-edge safe-inset layout for Gamepad mode, made portrait workspace pills scrollable (`HorizontalScrollView`), and wired Android 13+ `OnBackInvokedCallback` so Predictive Back exits `Game` mode and the tuning overlay cleanly.

## [0.1.0] - 2026-12-15

Initial Omadesk release, evolved from [HyperDesk](https://github.com/3ig/hyperdesk) with [Omarchy](https://github.com/basecamp/omarchy) desktop ergonomics and [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) provisioning.

### Added
- **Rebrand & modular architecture**: renamed package and app ID to `dev.omadesk` (`omadesk_shell`, `dev.omadesk.helper`, `dev.omadesk.shizuku`) and split the codebase into `wm/`, `ui/`, `settings/`, `touchpad/`, `adb/`, `config/`, and `shell/` modules with pure-JVM unit test coverage.
- **Omarchy desktop shell**: top/bottom arrangeable bar with drag-reorderable widgets, auto-hiding bottom dock with hover previews and drag-to-reorder pins, compact desktop menu (`Super+Alt+Space`), searchable app launcher (`Super+Space`), GNOME-style workspace overview (`Super+Ctrl+Tab` / `Super+Alt+Tab`), and non-touchable state OSD pills.
- **Tiling & window management**: Dwindle (default), Master-Stack, Grid, Monocle, and Floating layouts across up to 9 virtual workspaces; session-scoped tabbed window groups (`Super+G`); sticky floating scratchpad (`Super+S`); 120 ms open/maximize animations with Reduce motion support; and min-size overflow letterboxing with one-tap float fallback.
- **Themes & adaptive icons**: Material You `Dynamic` default theme following the phone's light/dark palette, 24 Omarchy themes (`Super+Ctrl+T`), custom photo wallpaper, and automatic Light/Dark launcher icon switching for HyperOS.
- **Tools & capture**: Quake shell console (`Super+\``), monitor-only amber night light (`Super+Shift+N`), region & full screenshots (`Super+Shift+Alt+S` / `Super+Shift+S`), screen recording (`Super+Shift+R`), pixel colour picker (`Super+Print`), universal clipboard shortcuts + 20-item history (`Super+Ctrl+V`), incoming call banner, and monitor ↔ phone window transfer (`Super+P` / `Super+Shift+P`).
- **Shizuku-Next bridge & heads-up Wireless ADB pairing**: zero-dependency `ShizukuBridge` (`dev.omadesk.shizuku`) for one-tap provisioning, event-driven `PairingService` heads-up notification with inline 6-digit `RemoteInput`, boot-scoped port caching (`WirelessPortFinder`), Android 17 redacted switch handling, Quick Settings pause/resume tile (`DeskTileService`), and optional "Hide Developer options" toggle.
- **Precision phone trackpad & landscape split keyboard**: continuous sensitivity/scroll sliders, pointer acceleration, natural & inertial scrolling, multi-finger tap/drag/pinch/workspace gestures, bezel edge swipes, haptics, 16.0u ANSI 65% landscape split keyboard with right-hand trackpad, live tuning overlay, and 3-stage OLED Dim/Blackout with corner wake and Bayer 4×4 pixel dither.
- **Configuration & rules**: per-app window rules (float, workspace, remember size, maximize, per-app DPI, max-width) with shipped defaults, rebindable `Super` shortcuts (`Settings → Keyboard shortcuts`), and validated JSON configuration export/import (excluding pairing keys and runtime secrets).

[Unreleased]: https://github.com/towgenik/omadesk/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/towgenik/omadesk/releases/tag/v0.1.0
