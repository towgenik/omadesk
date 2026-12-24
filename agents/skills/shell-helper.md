# Shell Helper & Virtual Display

`ShellServer` (`uid 2000`) runs out-of-process via `app_process` so Omadesk can manage tasks, inject input, capture screens, and host a virtual display without root.

## Key Files

- `app/src/main/java/dev/omadesk/shell/ShellServer.kt` — `ShellServer` (`omadesk_shell`), `Pointer` (uinput mouse), `Gamepad` (on-demand `uinput -` Xbox 360 controller with `FF_RUMBLE`), `DesktopDisplay` (Android 17 virtual display), `Recorder`
- `app/src/main/java/dev/omadesk/shell/GamepadHid.kt` — pure-JVM uinput register/inject JSON builders, FF_RUMBLE playback status parser, button/hat mappings
- `app/src/main/java/dev/omadesk/shell/ShellClient.kt` — `ShellClient` & `HelperProvider` (`content://dev.omadesk.helper`)
- `app/src/main/java/dev/omadesk/Bridge.kt` — `Bridge` full-screen `SurfaceView` host for Android 17 (`SDK >= 37`)
- `app/src/main/java/dev/omadesk/DeskService.kt` — binds helper lifecycle, `syncDisplays()`, and input filtering

## Binder Bootstrap & Threading

SELinux blocks regular app processes from connecting directly to `ShellServer`'s abstract `LocalServerSocket` (`omadesk_shell`). Instead:

1. `ShellServer` starts with `CLASSPATH=<apk> setsid nohup app_process /system/bin --nice-name=omadesk_shell dev.omadesk.shell.ShellServer <appUid>`.
2. It posts its `IBinder` to `HelperProvider` (`TRANSACT_REGISTER`), waking `ShellClient.onConnected`.
3. `ShellClient.request()` sends tab-delimited commands over `TRANSACT_REQUEST`. Fast WM calls (`tasks`, `place`, `resize`, `resize_batch`, `hide`, `focus`, `reorder`, `move`, `close`, `wmode`, `taskdpi`) run sequentially on `io`; slow calls (`sh`, `shot`, `capture`, `record`, `sanitize`) run on `slow` (`CachedThreadPool`) so layout never stalls. `resize_batch` takes up to 64 `id left top right bottom` quintuples in one request (each task attempted independently, failed ids returned comma-separated; not transactional/atomic). `ShellClient.resizeBatch` chunks larger sets into ≤64-task requests, logs any failed ids, and is used by the desk recovery guard to re-assert drifted task bounds in order. `sanitize` (bounded fullscreen→mode-6 cleanup for MIUI freeform-tracked tasks, using explicit display full bounds for the mode-1 step) is serialized inside `ShellServer` with `tryLock` and replies `busy` if another cleanup is running; usages parse `ok`/`gone`/`busy`/`timeout`/`error` through `LaunchPolicy.parseSanitize`.
4. Binary/hot-path transactions bypass text parsing: `TRANSACT_SNAPSHOT` (`HardwareBuffer`), `TRANSACT_POINTER` (`Pointer.event`), `TRANSACT_DISPLAY` (`Surface` → `DesktopDisplay.create`), `TRANSACT_GAMEPAD` (8-int packed state → `Gamepad.report`). Reverse notification uses the app's registered binder: `CALLBACK_GAMEPAD_RUMBLE = 1` sends packed `(strong<<16)|weak` (0..100) from the gamepad to `ShellClient.onRumble`.

## Android 17 (`Bridge`) Path

HyperOS 4 / Android 17 (`SDK >= 37`) forces external monitors into mirroring mode where app tasks cannot launch. `DeskService.needsBridge()` spawns `Bridge`, which opens a `TYPE_ACCESSIBILITY_OVERLAY` `SurfaceView` on the physical monitor and passes its `Surface` to `ShellServer`'s `DesktopDisplay.create(...)` (virtual display without a requested refresh rate, avoiding HyperOS compositor throttling). `Desk.display` points to the virtual display while `Desk.captureId` keeps the physical monitor ID for screenshots. Display-0 rotation/config changes never release the Bridge; monitor geometry changes call `Bridge.resizeToMonitor` (`setFixedSize` + `display_resize` via the existing `DesktopDisplay.resize` / `resizeVirtualDisplay` callback) and rebuild only the desk overlays on the same display (`restartDeskKeepBridge`), falling back to a Bridge rebuild only when the helper rejects the resize.

## Virtual Touchpad & Gamepad (`uinput`)

`ShellServer.Pointer` spawns `uinput -`, registers `"Omadesk Touchpad"` (`vid=6353`, `pid=20107`, `bus="usb"`, `EV_KEY` buttons `272/273/274`, `EV_REL` `0,1,6,8`), and binds pointer devices to the target display (`mouse <displayId>`).

`ShellServer.Gamepad` spawns `uinput -`, registers `"Omadesk Virtual Xbox 360 Pad"` (`bus="usb"`, VID `0x045e`=1118, PID `0x028e`=654, `ff_effects_max=16`, `EV_KEY`/`EV_ABS`/`EV_FF` with `FF_RUMBLE`, sticks 0..65535 flat 4095, triggers 0..32767, hat -1..1, Xbox 360 Linux key codes 304..318) strictly on demand via `gamepad_start <displayId>` / `gamepad_stop` / `gamepad_disassociate` and `TRANSACT_GAMEPAD`. `report()` maps logical button bits/axes/hat to delta evdev events plus `SYN_REPORT` and writes `{"id":9,"command":"inject","events":[...]}` lines. It polls `IInputManager` for the new device, stores its descriptor, and associates it with the desk display via `addUniqueIdAssociationByDescriptor`, clearing on stop/disassociate. A reader thread parses concatenated JSON stdout: `{"reason":"vibrating","id":9,"status":1|0}` becomes `ShellServer.sendGamepadRumble(80|0, 80|0)` via one-way `CALLBACK_GAMEPAD_RUMBLE`; stop/EOF/error forces a zero rumble report. The stock uinput tool auto-answers `UI_FF_UPLOAD`/`UI_FF_ERASE`; playback amplitude is not exposed by its JSON, so simulated rumble is a fixed 80% level pattern.

- **Input detection invariant:** `DeskService.hasHardwareKeyboard()` and `GamepadMath.isHardwareGamepad()` explicitly ignore virtual devices, names containing `"Omadesk"`, and `uinput-*` so virtual input devices never suppress hardware keyboards or steal Player 1 from a physical gamepad. The gamepad's `KeyLayoutFile` is `/system/usr/keylayout/Vendor_045e_Product_028e.kl` (Xbox 360 identity).

## Invariants

- Never enable R8/minification: `ShellServer` is launched by class name through `app_process`.
- Keep `HelperProvider` authority `dev.omadesk.helper`, socket `omadesk_shell`, Binder transaction codes (`TRANSACT_REQUEST`..`TRANSACT_GAMEPAD`) and app callback `CALLBACK_GAMEPAD_RUMBLE = 1` stable.
- `uinput` JSON is concatenated without newlines; parse balanced objects, not lines. Never hold `linkLock` while transacting to the app. `CALLBACK_GAMEPAD_RUMBLE` accepts only calling uid 2000/0 on the app binder.

## Android 15 capture & panel notes (2026-12-24)

- `DisplayCaptureIds` (pure JVM) resolves `sfDisplayId`: physical `local:<id>` directly; virtual prefers Android 16+ `--display-id` `(Virtual display)` lines (name-matched via `--displays` when multiple), else Android 15 `--displays` `Virtual Display <id>` blocks matched by `DisplayInfo.name`; `screencap -d <numeric id>` works for Android 15 virtual displays (1920×1080). If no virtual id is found it throws `no surfaceflinger id for display`.
- `Recorder.start` rejects virtual displays on SDK < 36 with `HelperError(RECORD_VIRTUAL_UNSUPPORTED_A15)` → `ShellClient.requestWithError`/`DeskCapture` shows “Recording is not supported on this display on Android 15” (API 35 `screenrecord --display-id` only accepts physical display ids). `capture` creates the parent dir of the validated app-files path before `screencap`.
- `panel(mode)` requires MIUI system properties (`ro.mi.os.version.name` or `ro.miui.ui.version.name`) and otherwise throws a clear error; never use the SurfaceControl power bypass on stock Android 15 (it desyncs DisplayManager and can blank display 0 until a power-button/reboot cycle). `Desk.setPanel` no-ops on non-MIUI.
