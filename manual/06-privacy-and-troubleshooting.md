# Privacy & Troubleshooting

## Privacy & Permissions

- **Zero telemetry:** Omadesk contains no analytics, crash reporters, ads, or third-party tracking SDKs.
- **Local-only networking by default:** `INTERNET` is used to connect to `127.0.0.1` / local Wireless debugging on the phone itself. Other network activity is opt-in: **Remote Play** listens on the LAN (port `8787`) only while you start it and, only if you enable **Internet link (optional)**, connects to the hosted OpenTunnel relay (`opentunnel.xyz`); the **Steam Workshop** sign-in/download contacts Steam's own CM/Web/CDN endpoints after you scan a QR code. None of them starts automatically and none sends telemetry. Android's network-security config leaves cleartext permitted because the plain-HTTP Remote Play LAN page, Steam's HTTP-only CDN fallback nodes, and JavaSteam's Ktor TLS stack need it; Omadesk's own code only contacts those hosts and loopback, and imported web wallpapers have all network loads disabled. Termux integration adds no network access to Omadesk: commands are handed to the Termux app on the same device, and any downloads are made by Termux or the CLI tools you run there. See [Remote Play](07-remote-play.md).
- **Steam sign-in data:** QR sign-in never asks for or stores your Steam password. The refresh token, account name and SteamID are stored encrypted with AndroidKeyStore AES-256-GCM in app-private storage; **Logout** removes both the encrypted token and key. Imported Wallpaper Engine files and downloaded Workshop items stay in app-private storage and are never uploaded or shared.
- **Pairing key:** Omadesk generates an RSA-2048 keypair (`adb_key.pk8`, `adb_cert.der`) in app-private storage. Uninstalling Omadesk deletes it; you can also revoke it anytime under *Developer options → Wireless debugging → Paired devices*.
- **Accessibility & clipboard:** `DeskService` uses Accessibility solely to render desktop overlays, track window bounds/focus, and handle `Super` shortcuts. Clipboard history (`Super+Ctrl+V`) stays in RAM only (max 20 text items) and is read only while you open the panel.
- **Live wallpaper service:** `OmadeskWallpaperService` is an optional system `WallpaperService` protected by Android's `BIND_WALLPAPER` permission. It runs only when you choose **Omadesk Live Wallpaper** in Android's wallpaper picker/preview, reads the same local theme, live-style, custom-photo and imported Wallpaper Engine selection as the desktop, draws only its own background (built-in animation, imported video, compatible native scene, or preview) on the phone's Home/lock screen (it always animates compatible videos/scenes while visible, independent of the desktop Live wallpaper toggle and Reduce motion), requests no extra permissions, and makes no network or telemetry calls. Imported web wallpapers never run in the phone wallpaper service; their preview image is used.

## System Settings Touched

Omadesk does not require root and does not modify `/system`. It uses documented Android and HyperOS settings:

| Setting | When changed | How to undo |
| --- | --- | --- |
| `force_desktop_mode_on_external_displays`, `enable_freeform_support`, `force_resizable_activities` | Setup | Turn off in Developer options |
| `enabled_accessibility_services` (`dev.omadesk/.DeskService`) | Setup | Quick Settings tile, Accessibility settings, or uninstall |
| `enabled_notification_listeners` (`dev.omadesk/.NotifService`) | Setup | Settings → Notification access, or uninstall |
| Battery optimization exemption | Setup | App info → Battery |
| `disable_decoration_dot` (hides Xiaomi window dots) | While docked | Restored on disconnect / `scripts/stop.sh` |
| Display IME policy (keeps on-screen keyboard off monitor) | While docked | Restored on disconnect |
| Monitor density (`wm density`) | Interface size changed | Set Interface size to `100%` |
| Gesture navigation bar hidden | Exclusive full screen only | Restored when leaving full screen |
| Do Not Disturb (`dockDnd`) | Only if enabled in Behaviour | Restored on disconnect |
| `development_settings_enabled` (`hideDevOptions`) | Only if enabled in Behaviour | Toggle off in Behaviour |

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| **Desktop disappeared from monitor** | Open **Omadesk** on the phone to re-bind `DeskService`. Lock Omadesk in Recents and set battery saver to **No restrictions** (see [Getting Started](01-getting-started.md)). |
| **Windows won't move or resize after reboot** | Connect to Wi-Fi once (or open Shizuku) so Omadesk can restart `omadesk_shell` over Wireless debugging. |
| **"Phone refused the permission" during setup** | Turn on **USB debugging (Security settings)** in Developer options (requires a Mi account), then tap **Try again**. |
| **Pairing stopped working after a HyperOS OTA** | System updates can clear paired ADB hosts. Tap **Pair with Wireless debugging** in Omadesk to re-pair. |
| **Installing a release APK over a local build fails (`UPDATE_INCOMPATIBLE`)** | Different signing keys. Run `adb uninstall dev.omadesk` (or uninstall from Settings), install the release APK, and re-pair. |
| **Bar shows `mirrored` on HyperOS 4 / Android 17** | Normal on Android 17: external monitors default to mirroring, so Omadesk runs the desktop on a virtual display shown full-screen through `Bridge`. |
| **Need to disable Omadesk for a banking app or game** | Tap the **Omadesk** Quick Settings tile to pause `DeskService`, or enable **Hide Developer options** in *Settings → Behaviour*. |
| **Monitor wallpaper stopped moving** | Normal pause: it resumes when the desktop is visible and the monitor is on, windows uncover it, the helper reconnects, and *Reduce motion* is off; check **Live wallpaper** is on in *Settings → Look → Wallpaper*. |
| **Phone live wallpaper is static or not changing** | Confirm **Omadesk Live Wallpaper** is selected in Android's *Wallpaper & style → Live wallpapers* and choose the style/theme/photo in *Settings → Look → Wallpaper*; the phone wallpaper always animates while visible (the desktop Live wallpaper toggle does not freeze it). Web wallpapers and unsupported scenes intentionally show the project preview image on the phone. |
| **A Wallpaper Engine scene shows only its preview** | Many scenes need Wallpaper Engine's shared `assets` folder (shaders, materials, fonts). In *Settings → Look → Wallpaper → Wallpaper Engine*, tap **Import WE assets folder…** and pick the `assets` folder from your own Wallpaper Engine install on PC, then select the scene again. Scenes that use features the built-in renderer does not support also stay on their preview image; video wallpapers (or `.mpkg` exports with `wallpaper.mp4`) always play. |
| **A Wallpaper Engine import is rejected** | Imported projects must contain a valid `project.json` and their payload (video, web page, scene package/preview) with safe relative paths; `application` wallpapers are intentionally unsupported. Corrupt/oversized archives and path-traversal entries are rejected. |
| **Steam sign-in / Workshop list fails** | You need your own Steam account that owns Wallpaper Engine (app `431960`), and the QR confirmation must be completed in Steam Mobile before the code expires. Subscriptions are managed in Steam — subscribe on Steam first, then tap **Refresh list**. Only standard Workshop wallpapers can be downloaded; collections are skipped. If the saved sign-in expired, use **Logout** then sign in with a fresh QR code. |
| **"No live wallpaper picker found" when tapping Use on phone…** | Open Android's system *Wallpaper & style → Live wallpapers* and pick **Omadesk Live Wallpaper** directly; some OEM builds ship a different picker activity. |
