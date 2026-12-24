# Omadesk

A rootless tiling desktop for an external monitor — built for Xiaomi HyperOS phones (HyperOS 3 / Android 16 and HyperOS 4 / Android 17), and verified on stock **Android 15 (API 35)**, including scrcpy virtual displays. Plug into a USB-C dock or monitor to turn video output into a Hyprland/Omarchy-inspired workspace with real resizable windows, an arrangeable bar, an auto-hiding dock, and your phone as a precision trackpad, split keyboard, and virtual Xbox 360 gamepad — and invite friends to play from their browser with [Remote Play](manual/07-remote-play.md) on trusted Wi-Fi or the optional HTTPS Internet link.

## Compatibility

| Platform | External display path | Status |
|---|---|---|
| **HyperOS 4 / Android 17** | `Bridge` virtual display shown full-screen on the monitor | Supported |
| **HyperOS 3 / Android 16** | Direct external display | Supported |
| **Stock Android 15 (API 35)** | Direct external display, or a virtual display created with `scrcpy --new-display=1920x1080/180` | Supported and live-tested on the Android 15 emulator |

On Android 15, Omadesk respects the external display's system-bar insets, adopts AOSP freeform windows directly (MIUI migration only runs on Xiaomi/HyperOS), resolves virtual-display capture IDs for screenshots/region capture/colour picker, runs Steam sign-in and downloads under a `dataSync` foreground service, requests notification permission for Remote Play, and offers **Allow restricted settings** if Android blocks sideloaded accessibility. Android 15's own `screenrecord` does not accept virtual displays, so recording a virtual display shows a clear unsupported message instead of falling back to the phone screen; recording a physical display works.

## Features

- **Desktop & tiling:** Dwindle / Master-Stack / Grid / Monocle layouts across 9 workspaces with window groups, scratchpad, an arrangeable bar, and an auto-hiding dock on the external monitor.
- **Phone as input:** precision trackpad, split landscape keyboard, and a full-screen virtual Xbox 360 gamepad with motion controls and rumble.
- **Themes & wallpaper:** Dynamic Material You plus 24 Omarchy themes, animated live wallpapers, Wallpaper Engine project import, and optional Steam Workshop sync.
- **Remote Play:** browser-based gamepads for friends on your Wi-Fi, with host approval, encrypted frames, and an optional HTTPS Internet link.
- **Termux shell & auto-launch:** the desktop console can run commands inside Termux (with the built-in helper shell as fallback), `Super+Enter` opens a Termux terminal, `Super+Ctrl+Enter` opens the CLI launcher for common AI coding CLIs, and an optional auto-launch command (`fastfetch`, `opencode`, …) runs whenever an interactive Termux shell starts.

## Install

1. Download the latest `omadesk-X.Y.Z.apk` from [Releases](https://github.com/towgenik/omadesk/releases) on your phone and install it (allow installs from your browser or file manager when asked).
2. Open **Omadesk** and complete the 2-step setup guide:
   - **With Shizuku / Shizuku-Next running:** tap **Authorize & set up** to finish in one tap.
   - **Without Shizuku:** connect to Wi-Fi, unlock Developer options, tap **Start pairing**, enable *Wireless debugging → Pair device with pairing code*, and type the 6-digit code into the heads-up notification.
   - If Android 13+ keeps turning the accessibility service off after a browser/file-manager install, open **App info → ⋮ → Allow restricted settings** and tap **Try again** (Omadesk also tries to lift this through the setup shell automatically).
3. Connect a USB-C monitor or dock — the desktop opens automatically.

> Lock Omadesk in Recents and set its battery optimization to **No restrictions** so HyperOS does not kill the service.

## The Omadesk Manual

- **[Getting Started](manual/01-getting-started.md)** — phone requirements, Shizuku 1-tap & heads-up Wireless ADB setup, HyperOS battery lock, Quick Settings tile
- **[Desktop & Tiling](manual/02-desktop-and-tiling.md)** — Dwindle/Master-Stack/Grid/Monocle layouts, workspaces 1–9, window groups, scratchpad, bar, dock, multi-display, capture
- **[Hotkeys](manual/03-hotkeys.md)** — full `Super` keymap, mouse actions, and per-binding rebinding
- **[Touchpad, Keyboard & Gamepad](manual/04-touchpad-and-keyboard.md)** — precision trackpad gestures, ANSI-65 landscape split keyboard, virtual Xbox 360 gamepad with center trackpad, tuning overlay, OLED blackout
- **[Themes & Customization](manual/05-themes-and-customization.md)** — Dynamic Material You default, 24 Omarchy themes, live wallpaper (desktop Drift/Sheen/Grid/Photo drift + optional phone live wallpaper), Wallpaper Engine video/GIF library (search, thumbnails, favourites, Shuffle) + optional Steam Workshop sync, window rules, JSON config export/import
- **[Privacy & Troubleshooting](manual/06-privacy-and-troubleshooting.md)** — exact system settings toggled, zero telemetry, common fixes
- **[Remote Play](manual/07-remote-play.md)** — host a browser-based virtual Xbox 360 gamepad for friends on the same Wi-Fi or the optional HTTPS Internet link (QR/link, host approval, multi-player slots, optional pointer/view roles, encrypted frames)
- **[Termux Shell & Auto-launch](manual/08-termux-and-cli-harnesses.md)** — optional Termux console shell (with helper fallback), Terminal and CLI launcher shortcuts, and the managed `~/.bashrc` auto-launch command

## Build

Requires JDK 17 and the Android SDK (`sdk.dir` in `local.properties`):

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
./gradlew :app:testDebugUnitTest :app:assembleDebug
scripts/build.sh   # build, install over adb, and restart omadesk_shell
```

- **Emulator builds:** pass `-PomadeskAbis=x86_64` (releases stay `arm64-v8a` only). For Android 15 testing use an API 35 Google APIs x86_64 AVD and a virtual external display:
  ```bash
  ./gradlew :app:assembleDebug -PomadeskAbis=x86_64
  scrcpy --new-display=1920x1080/180 --no-audio --no-cleanup
  ```
  See [agents/skills/device-testing.md](agents/skills/device-testing.md) for the full provisioning steps and Android 15 capture/inset notes.

## Credits

- **[HyperDesk](https://github.com/3ig/hyperdesk)** — original upstream codebase Omadesk evolved from (accessibility overlay compositor, `ShellServer` helper, Android 17 virtual display bridge, and on-device ADB setup).
- **[Omarchy](https://github.com/basecamp/omarchy)** — desktop shell ergonomics, dwindle/workspace workflow, 24 curated themes, and agent-first repository layout.
- **[Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next)** — zero-dependency Binder fast-path and event-driven heads-up Wireless ADB pairing flow.
- [libadb-android](https://github.com/MuntashirAkon/libadb-android), [sun-security-android](https://github.com/MuntashirAkon/sun-security-android), and [Conscrypt](https://github.com/google/conscrypt) for on-device Wireless debugging.
- [HyperDesktopUnlock](https://github.com/the-marox/HyperDesktopUnlock) for identifying HyperOS 4 desktop-mode flags.
