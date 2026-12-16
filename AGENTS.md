# AGENTS.md

Omadesk (`dev.omadesk`) is a rootless tiling desktop for external monitors on Xiaomi HyperOS phones
(Kotlin, Jetpack Compose, `minSdk 33`, `targetSdk 35`, JDK 17).

## Architecture

- **`DeskService` (`AccessibilityService`):** owns display detection, `Desk` overlay windows (bar, dock,
  launcher, window frames, capture), and `Super` keyboard interception (`onKeyEvent`). On Android 17+
  (`SDK >= 37`), `Bridge` hosts a full-screen `SurfaceView` displaying a virtual desktop display.
- **`ShellServer` (`omadesk_shell`):** runs as `uid 2000` via `app_process`, sending its `IBinder` to
  `HelperProvider` (`dev.omadesk.helper`) to move/resize/hide tasks, capture frames, and expose the
  `uinput` `"Omadesk Touchpad"` pointer.
- **`Adb` & `ShizukuBridge`:** provisions `WRITE_SECURE_SETTINGS`, desktop flags, and `omadesk_shell`
  from the phone via Shizuku/Shizuku-Next Binder or loopback Wireless debugging (`PairingService`).

## Task Guides

Read the matching guide in `agents/skills/` **before** editing files in that area:

- [Desktop & Window Manager](agents/skills/desk-wm.md) — `Desk` state/controllers, `LayoutEngine`, `Decor`, `OverlayWindow`, `BarLayout`, `Overview`
- [Shell Helper & Virtual Display](agents/skills/shell-helper.md) — `ShellServer`/`ShellClient`, `app_process`, `dev.omadesk.helper`, Android 17 `Bridge`, `uinput` touchpad
- [ADB & Shizuku Bridge](agents/skills/adb-shizuku.md) — `Adb`, `AdbSupport`, `WirelessPortFinder`, `PairingService`, `ShizukuBridge`, `moe.shizuku.*` AIDL
- [UI & Themes](agents/skills/ui-themes.md) — `UiTheme`/`C`/`DeskTheme`, taskbar/dock/launcher/panels/capture/feedback UI, `Themes.kt`, `SettingsScreen`
- [Touchpad & Keyboard](agents/skills/touchpad.md) — `TouchpadActivity`, `PadView`/`PadHost`, decks, tuning overlay, `TouchpadMath`, `LandscapeKeyboard`
- [Device & Emulator Testing](agents/skills/device-testing.md) — `-PomadeskAbis=x86_64`, `scrcpy --new-display`, `emu-chord.sh`, `dbg`, `od`, `probe.sh`
- [Releases & Signing](agents/skills/release.md) — keystore, Gradle properties, GitHub secrets, `scripts/release.sh`, `.github/workflows/release.yml`

## Hard Invariants

- **No R8 / minification:** `ShellServer` is invoked by class name through `app_process` and `Adb` uses reflection; keep `isMinifyEnabled = false` and `AndroidManifest.xml` component names stable.
- **Single application ID (`dev.omadesk`):** never add a debug `applicationIdSuffix`; two copies would fight over the external display.
- **Keep `arm64-v8a` default ABI:** only pass `-PomadeskAbis=x86_64` for emulator testing; CI and releases must ship `arm64-v8a` only.
- **Keep `moe.shizuku.*` untouched:** do not alter package names or signatures under `app/src/main/aidl/moe/shizuku/server/` or `app/src/main/java/moe/shizuku/api/BinderContainer.java`.
- **Zero telemetry & no root:** no analytics, crash reporters, or external network calls outside loopback Wireless debugging.
- **HyperOS 3 & 4 compatibility:** preserve both the Android 16 direct-display path and the Android 17 (`SDK >= 37`) `Bridge` virtual-display path.
- **Git-tag versioning:** version name/code derive from `v*` git tags in `app/build.gradle.kts`; never hardcode them.
- **Git & Changelog:** commit focused, buildable changes on `main` or `pr/*` branches (`feat:`, `fix:`, `refactor:`, `docs:`, `build:`, `test:`, `chore:`), and record user-visible changes under `## [Unreleased]` in `CHANGELOG.md`.

## Build & Verify

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk   # JDK 17 required by AGP
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Pure Kotlin modules are covered by JVM unit tests in `app/src/test/java/dev/omadesk/` (`AdbSupportTest`,
`ConfigTest`, `KeymapTest`, `RulesTest`, `LandscapeKeyboardTest`, `TouchpadMathTest`, `TouchpadDefaultsTest`, `GamepadMathTest`, `GamepadHidTest`, `ThemesTest`,
`BarLayoutTest`, `LayoutEngineTest`, `DeskGuardPolicyTest`). Keep those models free of Android framework state.

## Package Map

| Path | Responsibility |
| --- | --- |
| `app/src/main/java/dev/omadesk/` | Thin Android entrypoints: `MainActivity`, `DeskService`, `TouchpadActivity`, `Bridge`, `PairingService`, `DeskTileService`, `Notifs`, `BootReceiver` |
| `app/src/main/java/dev/omadesk/wm/` | Window manager & overlays: `Desk`, `DeskWorkspaces`, `DeskGroups`, `DeskWindows`, `DeskGuard`, `DeskGuardPolicy`, `DeskDisplays`, `DeskMenus`, `DeskOverlays`, `DeskCapture`, `DeskModels`, `LayoutEngine`, `Decor`, `Overlay`, `Bar`, `Overview` |
| `app/src/main/java/dev/omadesk/ui/` | Compose shell & themes: `UiTheme` (`C`, `DeskTheme`), `TaskbarUi`, `DockUi`, `LauncherUi`, `CaptureUi`, `FeedbackUi`, `PanelsUi`, `Themes` |
| `app/src/main/java/dev/omadesk/settings/` | Phone settings & 2-step onboarding UI: `SettingsScreen`, `SetupGuide`, `KeymapScreen`, `SettingsComponents` |
| `app/src/main/java/dev/omadesk/touchpad/` | Phone trackpad, keyboard & gamepad: `PadView`, `TouchpadDecks`, `TouchpadTuningOverlay`, `TouchpadMath`, `TouchpadDefaults` (startup orientation/default decks), `LandscapeKeyboard`, `GamepadMath`, `GamepadView` |
| `app/src/main/java/dev/omadesk/adb/` | On-device provisioning: `Adb`, `AdbSupport`, `WirelessPortFinder`, `ShizukuBridge` |
| `app/src/main/java/dev/omadesk/config/` | Persistence & config: `Prefs`, `Sys`, `Apps`, `AppIcon`, `Search`, `Keymap`, `Rules`, `Config`, `ConfigStore` |
| `app/src/main/java/dev/omadesk/shell/` | Unprivileged shell helper (`uid 2000`): `ShellServer` (`omadesk_shell`), `ShellClient`, `HelperProvider` (`dev.omadesk.helper`), `GamepadHid` (uinput Xbox 360 gamepad JSON + FF_RUMBLE protocol/rumble parser) |
| `app/src/main/aidl/moe/shizuku/server/` | Upstream-compatible Shizuku Binder AIDL (`IRemoteProcess`, `IShizukuApplication`, `IShizukuService`) |
| `scripts/` & `manual/` | Device scripts (`build.sh`, `od`, `dbg`, `emu-chord.sh`, `release.sh`) and end-user manual |
