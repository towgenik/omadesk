# Themes & Customization

## Themes & Wallpaper

- **Dynamic (default):** derives the desktop, bar, dock, settings, and touchpad palette from Android's Material You system colours (`system_neutral1_*`, `system_neutral2_*`, `system_accent1_*`) in light or dark mode.
- **24 Omarchy themes:** Tokyo Night, Catppuccin, Catppuccin Latte, Gruvbox, Nord, Everforest, Kanagawa, Rose Pine, Matte Black, Ethereal, Flexoki Light, Hackerman, Jade Horse, Last Horizon, Lumon, Lupine, Miasma, Retro 82, Ristretto, Solitude, Starship, Vantablack, White, and Anduril Bluechip.
- Switch themes in *Settings → Look* or press `Super+Ctrl+T` on the monitor.
- **Wallpaper:** generated from the active theme by default, or pick your own image in *Settings → Look → Choose a photo*. Cycle presets with `Super+Ctrl+W` or `Super+Ctrl+Space`.
- **Adaptive App Icon:** *Settings → Look → App icon* (`Auto`, `Light`, `Dark`) switches `.LauncherLight` / `.LauncherDark` aliases automatically when HyperOS changes light/dark mode.

## Display, Bar & Motion

In *Settings → Display*:

- **Interface size:** `85%`, `100%`, `115%`, `130%`, `150%` (step with `Super+/` and `Super+Alt+/`; JSON imports accept `70–200%`).
- **Tiling windows & gaps:** toggle tiling globally or toggle gaps with `Super+Shift+Backspace`.
- **Reduce motion:** turns off the 120 ms window open/maximize/minimize animations.
- **Dock mode:** **Auto-hide** (default), **Always**, or **Off** (`Super+Shift+D`).
- **Bar position & order:** **Top** (default) or **Bottom**; drag widgets within their bar section to reorder, or tap **Reset bar widget order**.

## Window Rules

Configure per-app launch rules in *Settings → Window rules* (or from a window's title-bar menu). Rules set initial window state; manual moves, resizes, or tiling always win afterward.

Available per-app actions:

- **Float:** `Default`, `Always`, or `Never`
- **Open on workspace:** `1–9`
- **Remember size:** save and restore floating bounds across opens
- **Open maximized:** start maximized on the monitor
- **Full screen on open:** launch new windows of this app in Omadesk full screen (covers the whole display with no bar/title chrome; takes precedence over maximize/float/tile)
- **Per-app DPI:** `0` (monitor default), `-1` (match phone screen DPI), or explicit DPI
- **Max width (dp):** `0` (inherit), `-1` (unlimited, overrides shipped cap), or explicit max width in dp

**Shipped defaults:** Android Settings, package installers, and Permission Controller float automatically.

## Configuration Export & Import

In *Settings → Configuration*:

- **Export** writes a validated version-1 JSON snapshot (`omadesk-config.json` via the system file picker) covering theme, wallpaper (including your custom photo in base64), interface size, dock/bar layout, workspace count/layouts/splits, pinned apps, night light, notifications, mouse/touchpad/keyboard/behaviour settings, startup orientation/default decks, gamepad tuning and motion controls (gyro aim/tilt steer), and window rules (including full screen on open).
- **Import** validates types and bounds and applies the configuration to the running desktop immediately without restarting. Version 1 additive gamepad keys are `gamepadRumble`, `gamepadMiniPadMode`, `gamepadAnalogTrackpad` (0 Off, 1 Left, 2 Right, 3 Both), legacy `gamepadPadButton` (accepted and ignored — there is no on-pad PAD button; the former `gamepadPadShoulder` key is gone and unknown keys are ignored), and motion controls `gamepadGyroAim` (default false), `gamepadGyroSensitivity` (`20–300%`, default `100`), `gamepadGyroInvertY` (default false), `gamepadTiltSteer` (default false), `gamepadTiltSensitivity` (`20–300%`, default `100`), and `gamepadTiltDeadzone` (`1–20°`, default `5`); `gamepadMiniPad` now defaults to on while old exports keep their stored value, and a missing `gamepadRumble` derives once from `touchpadHaptics` (later Button haptics changes do not overwrite Game rumble).
- **Never exported:** Wireless debugging pairing state, ADB RSA keys, per-app window bounds, clipboard history, and Quake console history.
