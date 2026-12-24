# AGENTS.md

Omadesk (`dev.omadesk`) is a rootless tiling desktop for external monitors on Xiaomi HyperOS phones
and stock Android 15 (API 35) (Kotlin, Jetpack Compose, `minSdk 33`, `targetSdk 35`, JDK 17).

## Architecture

- **`DeskService` (`AccessibilityService`):** owns display detection, `Desk` overlay windows (bar, dock,
  launcher, window frames, capture), and `Super` keyboard interception (`onKeyEvent`). On Android 17+
  (`SDK >= 37`), `Bridge` hosts a full-screen `SurfaceView` displaying a virtual desktop display. On
  Android 15/16 the desktop runs directly on the external/virtual display; `Desk` reads system-bar insets
  from `WindowManager.maximumWindowMetrics` (`DeskInsets`, polled) and shrinks the usable screen so windows,
  bar, dock and panels stay above the display's navigation/status bar. AOSP mode-5 freeform tasks are
  adopted directly; MIUI sanitize/relaunch migration only runs when MIUI freeform is present
  (`miui.app.MiuiFreeFormManager` or Xiaomi manufacturer).
- **`OmadeskWallpaperService` (`WallpaperService`):** optional system live wallpaper for the phone's Home/lock screen (`BIND_WALLPAPER`, `supportsMultipleDisplays=false`, always animates imported videos/GIFs and built-in live wallpapers while visible; missing/corrupt media falls back to the generated preview/built-in background); shares `dev.omadesk.wallpaper` built-in renderer and media hosts with the desktop's `StageWallpaperView` under-chrome child of `Decor`'s single overlay window (`WeDynamicWallpaper` video/GIF).
- **Wallpaper Engine (`dev.omadesk.we`, `dev.omadesk.steam`):** video/GIF-only strict local media and WE project import/library (`WeStore`: raw video/GIF files, WE video folders, ZIP and `.mpkg`), Video + GIF hosts (desktop `TextureView`/`MediaPlayer` + `ImageDecoder`, phone `MediaPlayer` + `Movie`), generated thumbnails, searchable/filterable/favourites/Shuffle library (`WeLibrary`), and an optional opt-in Steam sign-in (account name/password with Steam Guard or QR; password/codes never stored) + owned Workshop subscription downloader using pinned MIT JavaSteam jars (scenes/web are skipped after download; no GameNative GPL code; no Steam login/network starts automatically). While a Steam operation is active (connect/QR/Guard wait/refresh/download) a non-exported `dataSync` foreground service (`SteamSyncService`, `FOREGROUND_SERVICE_DATA_SYNC`) keeps network access on Android 15 with a Cancel notification and `onTimeout` handling (`SteamSyncOperationPolicy`). Legacy scene/web manifest entries decode as `WeType.UNSUPPORTED`, stay hidden and are removable from the library banner.
- **`ShellServer` (`omadesk_shell`):** runs as `uid 2000` via `app_process`, sending its `IBinder` to
  `HelperProvider` (`dev.omadesk.helper`) to move/resize/hide tasks, capture frames, and expose the
  `uinput` `"Omadesk Touchpad"` pointer. Capture display IDs for `screencap` are resolved by
  `DisplayCaptureIds` (physical `local:<id>`; Android 16+ `--display-id` virtual lines; Android 15
  `--displays` `Virtual Display <id> name="…"` blocks), and recording a virtual display is rejected on
  API < 36 because `screenrecord --display-id` only accepts physical IDs. `panel <mode>` (phone screen off)
  is HyperOS-only and returns a clear error on stock Android.
- **`Adb` & `ShizukuBridge`:** provisions `WRITE_SECURE_SETTINGS`, desktop flags, and `omadesk_shell`
  from the phone via Shizuku/Shizuku-Next Binder or loopback Wireless debugging (`PairingService`). Before
  enabling sideloaded accessibility it runs `cmd appops set dev.omadesk ACCESS_RESTRICTED_SETTINGS allow`
  (Android 13+ restricted settings), verifies the service actually bound, and surfaces an
  “Allow restricted settings” card in Setup/Settings if Android blocked it.
- **Remote Play (`dev.omadesk.remote`):** optional foreground `RemoteHostService` (non-exported, `specialUse`) runs a Ktor CIO HTTP/WebSocket server on `0.0.0.0:8787` serving the pure-HTML/JS controller from `assets/remote/` (`/join#<payload>` link/QR; gamepad screen mirrors the in-app touchpad Gamepad deck 1:1, topbar removed in favor of a bay HUD + center Leave, and dynamic `/theme.css` follows the active Omadesk theme). Links carry an ephemeral session/ticket in the URL fragment only; browser↔host frames use pure-JS (`@noble` vendored `/vendor.js` for plain-HTTP LAN origins) ↔ JCA P-256 ECDH + HKDF-SHA256 + AES-256-GCM, and every join needs host approval (SAS). Approved remote gamepads get helper `uinput` slots 1..7 (`GamepadHub`/`GamepadRemoteSlot`-style per-slot process); `view`/`pointer` roles are read-only/mouse; disconnect/kick/stop/lock neutralizes input. Starting from visible Settings requests `POST_NOTIFICATIONS` on Android 13+ and warns inline when notifications are denied (Stop/Panic notification hidden). Optional in-process OpenTunnel HTTPS link (`RemoteTunnel`) is explicit opt-in only; `RemoteHost` is the UI-facing state/control singleton.
- **Termux & CLI harnesses (`dev.omadesk.termux`, `settings/TermuxUi.kt`):** optional Termux integration for the Quake console: commands run via Termux `RUN_COMMAND` (`TermuxBridge`, permission `com.termux.permission.RUN_COMMAND`, requires Termux `allow-external-apps=true`) with helper-shell fallback; there is no harness installer/catalog — the user installs CLI tools themselves inside Termux, `Super+Enter` opens Terminal, `Super+Ctrl+Enter`/System menu opens a fixed CLI launcher, and **Auto-launch in Termux** writes a managed interactive-only block into `~/.bashrc` (`assets/termux/omadesk-auto-launch.sh`, `TermuxAutoLaunch`) for commands such as `fastfetch` or `opencode`.

## Swarm Chat Room

For multi-agent work, use `scripts/swarm-room.py` (guide: [agents/swarm-chat-room.md](agents/swarm-chat-room.md)) so the orchestrator and subagents can post status, DM each other, and coordinate directly over a local Unix socket without relaying through the lead session. Default room: `omadesk-overhaul`; history lives in `/tmp/opencode/omadesk-swarm-room/messages.jsonl`.

## Task Guides

Read the matching guide in `agents/skills/` **before** editing files in that area:

- [Desktop & Window Manager](agents/skills/desk-wm.md) — `Desk` state/controllers, `LayoutEngine`, `Decor`, `OverlayWindow`, `BarLayout`, `Overview`, live wallpaper desktop layer
- [Shell Helper & Virtual Display](agents/skills/shell-helper.md) — `ShellServer`/`ShellClient`, `app_process`, `dev.omadesk.helper`, Android 17 `Bridge`, `uinput` touchpad
- [ADB & Shizuku Bridge](agents/skills/adb-shizuku.md) — `Adb`, `AdbSupport`, `WirelessPortFinder`, `PairingService`, `ShizukuBridge`, `moe.shizuku.*` AIDL
- [UI & Themes](agents/skills/ui-themes.md) — `UiTheme`/`C`/`DeskTheme`, taskbar/dock/launcher/panels/capture/feedback UI, `Themes.kt`, `SettingsScreen`
- [Touchpad & Keyboard](agents/skills/touchpad.md) — `TouchpadActivity`, `PadView`/`PadHost`, decks, tuning overlay, `TouchpadMath`, `LandscapeKeyboard`
- [Device & Emulator Testing](agents/skills/device-testing.md) — `-PomadeskAbis=x86_64`, `scrcpy --new-display`, `emu-chord.sh`, `dbg`, `od`, `probe.sh`
- [Releases & Signing](agents/skills/release.md) — keystore, Gradle properties, GitHub secrets, `scripts/release.sh`, `.github/workflows/release.yml`
- [Remote Play](agents/skills/remote-play.md) — `dev.omadesk.remote`, Ktor server/WS handshake, crypto, link/QR, helper remote slots, browser client, optional OpenTunnel, QA harness
- [Termux & Auto-launch](agents/skills/termux.md) — `dev.omadesk.termux`, RUN_COMMAND bridge, Quake console shell, auto-launch settings/shortcuts

## Hard Invariants

- **No R8 / minification:** `ShellServer` is invoked by class name through `app_process` and `Adb` uses reflection; keep `isMinifyEnabled = false` and `AndroidManifest.xml` component names stable.
- **Single application ID (`dev.omadesk`):** never add a debug `applicationIdSuffix`; two copies would fight over the external display.
- **Keep `arm64-v8a` default ABI:** only pass `-PomadeskAbis=x86_64` for emulator testing; CI and releases must ship `arm64-v8a` only.
- **Keep `moe.shizuku.*` untouched:** do not alter package names or signatures under `app/src/main/aidl/moe/shizuku/server/` or `app/src/main/java/moe/shizuku/api/BinderContainer.java`.
- **Zero telemetry & no root:** no analytics or crash reporters. Network access is limited to loopback Wireless debugging, the optional Steam Workshop sync (Steam CM/Web/CDN endpoints, signed-in user's owned subscriptions only; no auto-start), the Remote Play LAN host server (`0.0.0.0:8787`, only while the user starts Remote Play) serving the local browser controller, and — only after the user explicitly enables **Internet link (optional)** — the hosted OpenTunnel service (`https://opentunnel.xyz` API, `wss://` bridge and `*.opentunnel.xyz` relay; TLS terminates in-app and forwards only to `127.0.0.1:8787`). No telemetry in any of these; no other endpoints. `res/xml/network_security_config.xml` is base-config cleartext-allowed because Ktor CIO's legacy TLS trust check rejects per-domain configs, Steam advertises some HTTP-only CDN nodes, and the LAN Remote Play controller is plain HTTP; do not add per-domain entries there, and never add new external endpoints/telemetry.
- **Steam credentials:** never persist a Steam password, Steam Guard code, guard/machine data or access token; never log credentials and drop them from UI state/memory as soon as the auth session returns. Only the revocable refresh token (+ account name and SteamID) goes through `SteamTokenStore`; `newGuardData` from auth results is deliberately ignored.
- **No bundled Wallpaper Engine/Workshop assets:** never commit WE `assets/`, Workshop content or extracted textures; users import their own copies. Scene/web rendering and the native scene engine were removed; do not reintroduce WebView wallpaper execution or Apolline/native scene libs. Keep JVM dependency notices in `THIRD_PARTY_NOTICES.md`, `app/src/main/assets/third_party_notices.txt` and `third_party/`.
- **Android 15–17 compatibility:** preserve the Android 15/16 direct-display path (AOSP 15 system-bar insets, `dumpsys SurfaceFlinger --displays` virtual-display capture IDs, AOSP freeform mode 5 is not MIUI-tracked) and the Android 17 (`SDK >= 37`) `Bridge` virtual-display path.
- **Git-tag versioning:** version name/code derive from `v*` git tags in `app/build.gradle.kts`; never hardcode them.
- **Git & Changelog:** commit focused, buildable changes on `main` or `pr/*` branches (`feat:`, `fix:`, `refactor:`, `docs:`, `build:`, `test:`, `chore:`), and record user-visible changes under `## [Unreleased]` in `CHANGELOG.md`.

## Build & Verify

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk   # JDK 17 required by AGP
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Pure Kotlin modules are covered by JVM unit tests in `app/src/test/java/dev/omadesk/` (`AdbSupportTest`,
`ConfigTest`, `KeymapTest`, `RulesTest`, `LandscapeKeyboardTest`, `TouchpadMathTest`, `TouchpadDefaultsTest`, `TouchpadOrientationTest`, `GamepadMathTest`, `GamepadHidTest`, `ThemesTest`,
`BarLayoutTest`, `LayoutEngineTest`, `DeskGuardPolicyTest`, `DeskInsetsTest`, `LaunchPolicyTest`, `DisplayCaptureIdsTest`, `WallpaperModelTest`, `WallpaperScenesTest`, `WallpaperPlaybackTest`, `WallpaperCoverageTest`, `WeMediaTest`, `WeLibraryTest`, `WeLibraryCodecTest`, `WeProjectParserTest`, `WeZipTest`, `WeMpkgTest`, `SteamSyncOperationPolicyTest`, `steam/*` helper tests). Keep those models free of Android framework state.

Kotlin is 2.2.20 (required by the pinned JavaSteam jars). Release builds default to `arm64-v8a` only (`-PomadeskAbis=x86_64` for emulator); verify only `lib/arm64-v8a/` native libs (no `libapolline_android.so`), 16 KiB alignment, bundled notices and the pinned JavaSteam jars in release APKs.

## Package Map

| Path | Responsibility |
| --- | --- |
| `app/src/main/java/dev/omadesk/` | Thin Android entrypoints: `MainActivity`, `DeskService`, `TouchpadActivity`, `Bridge`, `PairingService`, `DeskTileService`, `Notifs`, `BootReceiver` |
| `app/src/main/java/dev/omadesk/wm/` | Window manager & overlays: `Desk`, `DeskWorkspaces`, `DeskGroups`, `DeskWindows`, `DeskGuard`, `DeskGuardPolicy`, `DeskDisplays`, `DeskMenus`, `DeskOverlays`, `DeskCapture`, `DeskModels`, `LayoutEngine`, `Decor`, `Overlay`, `Bar`, `Overview` |
| `app/src/main/java/dev/omadesk/ui/` | Compose shell & themes: `UiTheme` (`C`, `DeskTheme`), `TaskbarUi`, `DockUi`, `LauncherUi`, `CaptureUi`, `FeedbackUi`, `PanelsUi`, `Themes` |
| `app/src/main/java/dev/omadesk/wallpaper/` | Live wallpaper + Wallpaper Engine hosts: pure scene/playback/coverage model, Canvas `LiveWallpaperRenderer`, under-chrome desktop `StageWallpaperView`, `WeDynamicWallpaper` (video + GIF only), `WePreviewBitmap`, optional system `OmadeskWallpaperService` (built-in, video, GIF, preview) |
| `app/src/main/java/dev/omadesk/we/` | Pure video/GIF Wallpaper Engine core (`WeModels`, `WeMedia`, `WeLibrary`, `WePaths`, `WeProjectParser`, `WeZip`, `WeMpkg`, `WeLibraryCodec`, limits) + Android `WeStore` (SAF raw video/GIF, folder/ZIP/`.mpkg`, Steam folder imports, manifest with favourites/duration/dimensions, thumbnails via `WeThumbnails`, `active()`, legacy cleanup) |
| `app/src/main/java/dev/omadesk/steam/` | Optional Steam sign-in (credentials + Steam Guard or QR) + owned Wallpaper Engine Workshop sync (`SteamSync`, encrypted `SteamTokenStore`, `SteamDownloadSupport`/DepotDownloader integration; only video items import) + `SteamSyncService` (`dataSync` FGS for Android 15 background network) and pure `SteamSyncOperationPolicy` |
| `app/src/main/java/dev/omadesk/remote/` | Remote Play host: `RemoteServer` (Ktor CIO HTTP/WS + crypto handshake/approval/roster), `RemoteHost`/`RemoteHostService` (FGS, tunnel, locks), `RemoteInputRouter`, `RemoteLink`/`RemotePad`/`RemoteCrypto`, `RemoteTunnel` (in-process OpenTunnel), manifest service |
| `app/src/main/java/dev/omadesk/termux/` | Termux integration: `TermuxBridge` (`RUN_COMMAND` intents/permission/result), `TermuxProtocol`/`TermuxResult`, pure `TermuxConsole`/`TermuxAutoLaunch`, console/menu/settings wiring |
| `app/src/main/assets/remote/` & `app/src/main/assets/termux/` | Browser controller (`index.html`, `app.js`, `style.css`, vendored `vendor.js` + noble license) and the `omadesk-auto-launch.sh` helper written to Termux's `~/.bashrc`; no external runtime resources or bundled harnesses |
| `third_party/` & `app/libs/` | Pinned MIT JavaSteam jars/licenses and third-party notices; no native Wallpaper Engine scene libs, WebView wallpaper host or bundled WE assets |
| `app/src/main/java/dev/omadesk/settings/` | Phone settings & 2-step onboarding UI: `SettingsScreen`, `SetupGuide`, `KeymapScreen`, `SettingsComponents`, `WeWallpaperUi`, `SteamUi`, `RemotePlayUi`, `TermuxUi` |
| `app/src/main/java/dev/omadesk/touchpad/` | Phone trackpad, keyboard & gamepad: `PadView`, `TouchpadDecks`, `TouchpadTuningOverlay`, `TouchpadMath`, `TouchpadDefaults` (startup orientation/default decks), `LandscapeKeyboard`, `GamepadMath`, `GamepadView` |
| `app/src/main/java/dev/omadesk/adb/` | On-device provisioning: `Adb`, `AdbSupport`, `WirelessPortFinder`, `ShizukuBridge` |
| `app/src/main/java/dev/omadesk/config/` | Persistence & config: `Prefs`, `Sys`, `Apps`, `AppIcon`, `Search`, `Keymap`, `Rules`, `Config`, `ConfigStore` |
| `app/src/main/java/dev/omadesk/shell/` | Unprivileged shell helper (`uid 2000`): `ShellServer` (`omadesk_shell`), `ShellClient`, `HelperProvider` (`dev.omadesk.helper`), pure `DisplayCaptureIds` (Android 15/16 virtual-display capture IDs), `GamepadHid` (uinput Xbox 360 gamepad JSON + FF_RUMBLE protocol/rumble parser) |
| `app/src/main/aidl/moe/shizuku/server/` | Upstream-compatible Shizuku Binder AIDL (`IRemoteProcess`, `IShizukuApplication`, `IShizukuService`) |
| `scripts/` & `manual/` | Device scripts (`build.sh`, `od`, `dbg`, `emu-chord.sh`, `release.sh`) and end-user manual |

## Solved: touchpad rotation rotating/resizing desktop apps (2026-12-16)

- **Root cause:** `TouchpadActivity` used `requestedOrientation` (startup pref, rotate button, Game auto-rotate/restore, physical sensor), rotating default display 0. HyperOS/MIUI `MiuiFreeformModeController` (in SystemUI WMShell) reacts to display-0 rotation/configuration changes and loops its global `mFreeformTaskIdsInZOrder` list without filtering by display, rewriting tracked secondary-display tasks to phone-aspect bounds (`adjustBoundsForDisplayChange`). Tasks launched with bare `am start --display 10` start in mode 5 (display 10 defaults to freeform) and stay stale-tracked even after Desk sets mode 6; Desk `ActivityOptions` launches (`launchDisplayId` + `launchBounds` + `android.activity.windowingMode=6`) avoid tracking. No Settings flag or Binder API clears stale tracking in place; the only clean state-preserving migration is the fullscreen bridge cycle (mode 1 with display full bounds → WMShell removes tracking → mode 6 + bounds + freeform scale reset + `resizeTask`).
- **Fix layers now on `main`:**
  1. `TouchpadActivity` is locked (`screenOrientation="locked"`, `resizeableActivity="false"`) and never writes `requestedOrientation`; logical orientation + rotated stage in `TouchpadOrientation`/`contentHost`/`stage`, mapped logical insets, `OrientationEventListener` for AUTO, in-stage deck dropdown, IME routing to landscape KB when rotated. Game still auto-rotates logically to landscape and exits to landscape KB.
  2. `Desk` launch paths unified in `LaunchPolicy`/startWindow (always display + bounds + mode 6), `Notifs` external-display mode 6, `scripts/desktop-mode.sh` mode 6, `ShellServer.sanitize` bounded fullscreen-bridge migration on adopt (`tasks()` exposes `topCls` separate from base `pkg`; safe clean relaunch only for launcher-root deep tasks fallback).
  3. `DeskGuard`/`DeskGuardPolicy` bounded recovery on display-0 rotation/config (commanded bounds snapshots, debounced probes, batched `resize_batch`, 2s absent grace, bounded auto-minimize/size holds) plus typed `DisplaySig` in `DeskService` (no Desk/Bridge teardown on display-0 or refresh-only changes; Bridge resizes in place on monitor geometry changes); fullscreen window rule is open-only (`fresh` + once per task) and covered by recovery.
- **Live verification on `af3c5db2` (Xiaomi 2512BPNDAG, HyperOS 3 Android 16, 1200x2608, scrcpy display 10 1280x720/160 without uhid flags):**
  - Touchpad portrait↔landscape and Game auto-rotate/Back leave display 0 at `ROTATION_0` and desktop task bounds/modes identical; zero `MiuiFreeformModeController: onDisplayChange fromRotation`/`adjustBoundsForDisplayChange` logs.
  - DroidDeck (manual bare launch) was adopted/sanitized to mode 6, `freeform task num: 0`; its `SessionActivity` (Frames `[6,32][1274,714]`) rendered correctly across touchpad rotations with no phone-aspect surface resize.
  - Forcing a task to `[31,144,1231,2064]` triggered `desk guard: watchdog restored <id>:RESIZE` back to intended bounds within ~0.4s.
  - `/tmp/opencode/verify-rotation.sh --no-launch --settle 2` and full `--pkg com.miui.calculator --manual-droiddeck --stabilize 4 --screenshot-threshold 20 --cleanup-created` passed (`VERDICT: PASS`, 51 PASS / 0 FAIL / 9 WARN from animated DroidDeck screenshots + live check note; latest artifact `/tmp/opencode/rot-verify-20261216-113710`). `./gradlew :app:testDebugUnitTest :app:assembleDebug` passes (161 tests).
- **Critical QA gotchas for this phone:**
  - `uiautomator dump` unbinds/destroys and rebinds `DeskService` (~1–2s), recreating Desk/TouchpadActivity and reordering tasks; never use it during rotation/window tests. Use raw `screencap` + Pillow visual detection.
  - After installing a new APK, run `scripts/start-helper.sh` (old `omadesk_shell` lacks new commands like `sanitize`), then wait for Desk/Touchpad reconnect before baseline snapshots.
  - On-screen touch buttons in the rotated stage are at visual coordinates; adb taps on in-app menu items (`Game`) need a short press (`input -d 0 swipe x y x y 120`, not 0ms tap).
  - `ShellServer.sanitize` mode-1 transition makes `LaunchParamsPersister` cache `windowingMode=1` for that component; later bare launches start fullscreen then Desk adopts/tiles; Desk's explicit mode-6 launch options are unaffected. Do not `pm clear` user apps.
  - `scripts/od gamepad_status` prints helper-wrapped `ok\tstopped` or `ok\tok:<device>`. `screencap -d 0` is invalid; use `screencap -p` for default display.
