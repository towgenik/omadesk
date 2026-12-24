# Themes & Customization

## Themes & Wallpaper

- **Dynamic (default):** derives the desktop, bar, dock, settings, and touchpad palette from Android's Material You system colours (`system_neutral1_*`, `system_neutral2_*`, `system_accent1_*`) in light or dark mode.
- **24 Omarchy themes:** Tokyo Night, Catppuccin, Catppuccin Latte, Gruvbox, Nord, Everforest, Kanagawa, Rose Pine, Matte Black, Ethereal, Flexoki Light, Hackerman, Jade Horse, Last Horizon, Lumon, Lupine, Miasma, Retro 82, Ristretto, Solitude, Starship, Vantablack, White, and Anduril Bluechip.
- Switch themes in *Settings → Look* or press `Super+Ctrl+T` on the monitor.
- **Wallpaper:** generated from the active theme by default, or pick your own image under *Settings → Look → Wallpaper → Your photo → Choose a photo*. Explicit **Theme** and **Your photo** tiles switch sources (the photo tile shows *No photo* until you pick one); `Super+Ctrl+W` / `Super+Ctrl+Space` still cycle between Theme and your photo.
- **Live wallpaper:** choose a style in *Settings → Look → Wallpaper*: **Drift** (soft theme-coloured glows circle slowly), **Sheen** (a faint accent light band sweeps across every 24 seconds) or **Grid** (a faint dot lattice breathes in a slow diagonal wave); with your own photo active it runs **Photo drift** (slow zoom/pan that never exposes an edge). Turn on **Live wallpaper** (also desktop *Style → Live wallpaper* / right-click menu, which toggle on/off) to animate the external desktop. It follows theme and Dynamic light/dark changes immediately, caps at 30 fps, needs no extra permissions, and pauses when the monitor sleeps or disconnects, windows cover the desktop, the helper is offline, or *Reduce motion* is on. Desktop live state and style are included in config export/import as additive version-1 keys `liveWallpaper` and `liveStyle`.
- **Wallpaper Engine wallpapers (local video/GIF import):** under *Settings → Look → Wallpaper Engine*, build a searchable, thumbnail-rich library of wallpapers you own: **Import file…** accepts a raw video or animated GIF (`mp4`, `m4v`, `webm`, `mkv`, `mov`, `avi`, `gif`), a Wallpaper Engine video project `.zip`, or an official mobile `.mpkg` export; **Import folder…** copies one extracted Wallpaper Engine video project folder. Only **video** and **GIF** wallpapers are supported — scenes, web wallpapers and `application` projects are rejected (older scene/web entries already in the library stay hidden in the storage manifest and can be removed with the banner's **Remove → Confirm** action). Videos play muted and looped on the desktop and phone; animated GIFs loop too. The library shows generated 640×400 thumbnails (or the project preview), type/source badges, IN USE/NEW badges, a hero spotlight for the selected item, live search (title, type, tags, source, description), filter chips (All/Video/GIF/Steam/Local/Favourites with counts), sorting (Recent/A–Z/Size), favourites (heart), Shuffle within the current filter, and two-step Remove with up to 24 cards per page. On the desktop, imported wallpapers follow the **Live wallpaper** toggle and *Reduce motion* (off/reduced shows the static preview; corrupt media falls back to preview/theme); the phone live wallpaper always animates compatible videos/GIFs while visible and falls back to the preview/built-in background if playback fails. The selected item id is exported as additive config key `weWallpaper`; the imported library itself (including favourites and generated thumbnails) stays in app-private storage on that device. No Wallpaper Engine assets or Workshop content are bundled.
- **Optional Steam Workshop sync:** the same section offers **Steam Workshop (optional)**. Sign in with your Steam account name and password (complete Steam Guard by approving the prompt in Steam Mobile or entering the emailed/authenticator code when asked), or choose **Sign in with QR instead** and scan the QR code with Steam Mobile. Omadesk checks that the signed-in account owns Wallpaper Engine (Steam app `431960`) and lists the Wallpaper Engine Workshop items you already subscribe to in Steam. **Download & import** fetches a selected owned item; only video wallpapers import — a downloaded scene or web wallpaper is skipped after download with a clear “Not imported” message (collections and non-standard Workshop types are not downloadable; manage subscriptions in Steam). Your password and Steam Guard codes are used only for the in-memory sign-in call and are never stored, logged or exported; the refresh token, account name and SteamID are stored encrypted with AndroidKeyStore AES-256-GCM and **Logout** erases them. **Use saved sign-in** restores the encrypted session later. Downloaded files are confined to a per-item staging directory before validation/import. No GameNative code or bundled Workshop content is used.
- **Phone home screen live wallpaper:** *Settings → Look → Phone home screen → Use on phone…* opens Android's live wallpaper preview/picker for **Omadesk Live Wallpaper**, which uses the same animated renderer and the selected theme, photo and style, or the selected imported video or GIF, falling back to its generated preview if playback fails. Android asks you to confirm; setting it changes your phone's system wallpaper, while the external desktop keeps rendering its own wallpaper. The phone live wallpaper always animates while visible, independent of the desktop **Live wallpaper** toggle and desktop *Reduce motion* setting, and reports wallpaper colours so the launcher chooses readable labels/status icons. It requests no additional permissions and declares `supportsMultipleDisplays="false"` so external displays never run a hidden duplicate engine.
- **Adaptive App Icon:** *Settings → Look → App icon* (`Auto`, `Light`, `Dark`) switches `.LauncherLight` / `.LauncherDark` aliases automatically when HyperOS changes light/dark mode.

## Display, Bar & Motion

In *Settings → Display*:

- **Interface size:** `85%`, `100%`, `115%`, `130%`, `150%` (step with `Super+/` and `Super+Alt+/`; JSON imports accept `70–200%`).
- **Tiling windows & gaps:** toggle tiling globally or toggle gaps with `Super+Shift+Backspace`.
- **Reduce motion:** turns off the 120 ms window open/maximize/minimize animations and freezes desktop live wallpaper motion (the desktop live preference stays on and the static fallback is shown; the optional phone live wallpaper keeps animating).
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

- **Export** writes a validated version-1 JSON snapshot (`omadesk-config.json` via the system file picker) covering theme, wallpaper (including your custom photo in base64), live wallpaper (on/off and style), Wallpaper Engine selection (`weWallpaper`, imported library stays on-device), interface size, dock/bar layout, workspace count/layouts/splits, pinned apps, night light, notifications, mouse/touchpad/keyboard/behaviour settings, startup orientation/default decks, gamepad tuning and motion controls (gyro aim/tilt steer), and window rules (including full screen on open).
- **Import** validates types and bounds and applies the configuration to the running desktop immediately without restarting. Version 1 additive gamepad keys are `gamepadRumble`, `gamepadMiniPadMode`, `gamepadAnalogTrackpad` (0 Off, 1 Left, 2 Right, 3 Both), legacy `gamepadPadButton` (accepted and ignored — there is no on-pad PAD button; the former `gamepadPadShoulder` key is gone and unknown keys are ignored), and motion controls `gamepadGyroAim` (default false), `gamepadGyroSensitivity` (`20–300%`, default `100`), `gamepadGyroInvertY` (default false), `gamepadTiltSteer` (default false), `gamepadTiltSensitivity` (`20–300%`, default `100`), and `gamepadTiltDeadzone` (`1–20°`, default `5`); `gamepadMiniPad` now defaults to on while old exports keep their stored value, and a missing `gamepadRumble` derives once from `touchpadHaptics` (later Button haptics changes do not overwrite Game rumble).
- **Never exported:** Wireless debugging pairing state, ADB RSA keys, per-app window bounds, clipboard history, and Quake console history.
