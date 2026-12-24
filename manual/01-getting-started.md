# Getting Started

## Requirements

- **Phone:** Xiaomi phone running **HyperOS 3 (Android 16)** or **HyperOS 4 (Android 17)** with USB-C video output (DisplayPort Alt Mode — flagships have it; most Redmi and POCO phones do not). Stock **Android 15 (API 35)** is also supported, including virtual displays created with `scrcpy --new-display` for testing without a monitor; desktop system-bar insets are respected and virtual-display screenshots/region capture work (screen recording of a virtual display is not available on Android 15 and shows a clear message).
- **Display:** An external monitor connected directly via USB-C or through a USB-C dock/hub.
- **Wi-Fi:** Needed during initial Wireless debugging setup and once after each phone reboot so Omadesk can restart its helper (unless you use Shizuku).
- **Optional Xiaomi setting:** *USB debugging (Security settings)* in Developer options (requires a Mi account). Omadesk only asks for it if HyperOS denies the `WRITE_SECURE_SETTINGS` permission grant.
- **Optional Termux:** install [Termux](https://f-droid.org/packages/com.termux/) (F-Droid/GitHub build) if you want the desktop console to run commands in Termux, a Terminal window on the monitor, the CLI launcher for AI coding agents such as OpenCode, Claude Code, Codex, Grok or Pi, or an auto-launch command when Termux starts. See [Termux Shell & Auto-launch](08-termux-and-cli-harnesses.md); Omadesk works without it and falls back to its built-in helper shell.

## Install

1. Download `omadesk-X.Y.Z.apk` from [Releases](https://github.com/towgenik/omadesk/releases) on your phone.
2. Open the APK and allow installs from your browser or file manager if prompted.
3. Launch **Omadesk** to open the 2-step setup guide (**Set up** → **Start using**).

> **Android 13+ sideloading note:** Android can block accessibility for apps installed from a browser or file manager ("App was denied access", or the service silently switches itself off). Omadesk's provisioning first runs `cmd appops set dev.omadesk ACCESS_RESTRICTED_SETTINGS allow` through the setup shell and verifies the service actually bound. If it is still blocked, the guide shows **Allow restricted settings**: open **App info → ⋮ → Allow restricted settings**, then tap **Try again**.

## Step 1: Set Up

### Option A: 1-Tap Setup via Shizuku / Shizuku-Next

If **Shizuku** or **Shizuku-Next** is running on your phone, Omadesk shows a **Fast setup via Shizuku** card at the top of Step 1:

1. Tap **Authorize & set up** (or **Set up via Shizuku**).
2. Approve the Shizuku permission prompt.
3. Omadesk grants `WRITE_SECURE_SETTINGS`, enables desktop mode, binds its accessibility service, and starts the window helper (`omadesk_shell`) directly over Binder — no Wireless debugging pairing required.

### Option B: Heads-Up Wireless ADB Pairing (No Computer)

1. Connect to **Wi-Fi** and unlock **Developer options** (*Settings → About phone → tap OS version 7 times*).
2. Tap **Start pairing** in Omadesk (grant Notification and local-network discovery permissions when asked) — Wireless debugging opens automatically.
3. Turn on **Wireless debugging**, then tap **Pair device with pairing code**.
4. Tap **Enter pairing code** in the heads-up Omadesk notification and type the 6-digit code — no split screen needed.

> **Fallback ("Other ways to pair"):** You can also enter the 6-digit code and port manually in split screen, or run `adb shell pm grant dev.omadesk android.permission.WRITE_SECURE_SETTINGS` from a computer and start the helper with `scripts/start-helper.sh`.

## Step 2: Start Using

Once paired, Omadesk automatically advances to **Start using**, enables the Android desktop-mode flags, turns on `DeskService`, and starts `ShellServer`.

- **Connect your monitor:** Plug in the USB-C monitor or dock. On HyperOS 3 the desktop opens directly on the external display; on HyperOS 4 (Android 17), where external monitors default to mirroring, Omadesk creates a virtual desktop display and mirrors it full-screen via `Bridge`. On stock Android 15 (API 35) the desktop opens directly on the external display, or on a virtual display created with `scrcpy --new-display=1920x1080/180`; the desk keeps its windows, bar and dock inside the display's system-bar insets, and AOSP freeform tasks are adopted directly as managed windows.
- **Notifications on the monitor:** Grant **Notification access** when prompted (or in *Settings → Notification access*) to mirror phone notifications and incoming call banners onto the desktop.
- **Background work on Android 15:** Steam sign-in, Steam Guard waits, subscription refresh and Workshop downloads run in a `dataSync` foreground service with a **Steam sync** notification and **Cancel** action while they are active, so they keep network access if you switch to Steam Mobile. Remote Play is a `specialUse` foreground service; on Android 13+ Omadesk asks for notification permission when you start it and warns in Settings if the notification's Stop/Panic controls are hidden. Android 15's 6-hour `dataSync` limit stops Steam sync cleanly with a retryable message instead of crashing.

## Keep Omadesk Running on HyperOS

HyperOS aggressively kills background apps. Before docking regularly:

1. Open Recent Apps and **lock** Omadesk.
2. Open Omadesk's **App info** (button at the bottom of Step 2) and set Battery saver to **No restrictions**.

## Quick Settings Tile & Hiding Developer Options

- **Omadesk Quick Settings tile:** Add the **Omadesk** tile to Control Center to pause or resume Omadesk's accessibility service in one tap before opening banking or game apps, without affecting your other accessibility services.
- **Hide Developer options:** In *Omadesk → Behaviour*, toggle **Hide Developer options** to turn `development_settings_enabled` off while keeping Wireless debugging active (re-applied on boot while enabled).
