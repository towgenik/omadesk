# Shell Helper & Virtual Display

`ShellServer` (`uid 2000`) runs out-of-process via `app_process` so Omadesk can manage tasks, inject input, capture screens, and host a virtual display without root.

## Key Files

- `app/src/main/java/dev/omadesk/shell/ShellServer.kt` — `ShellServer` (`omadesk_shell`), `Pointer` (uinput mouse), `Gamepad` (on-demand uinput controller), `DesktopDisplay` (Android 17 virtual display), `Recorder`
- `app/src/main/java/dev/omadesk/shell/ShellClient.kt` — `ShellClient` & `HelperProvider` (`content://dev.omadesk.helper`)
- `app/src/main/java/dev/omadesk/Bridge.kt` — `Bridge` full-screen `SurfaceView` host for Android 17 (`SDK >= 37`)
- `app/src/main/java/dev/omadesk/DeskService.kt` — binds helper lifecycle, `syncDisplays()`, and input filtering

## Binder Bootstrap & Threading

SELinux blocks regular app processes from connecting directly to `ShellServer`'s abstract `LocalServerSocket` (`omadesk_shell`). Instead:

1. `ShellServer` starts with `CLASSPATH=<apk> setsid nohup app_process /system/bin --nice-name=omadesk_shell dev.omadesk.shell.ShellServer <appUid>`.
2. It posts its `IBinder` to `HelperProvider` (`TRANSACT_REGISTER`), waking `ShellClient.onConnected`.
3. `ShellClient.request()` sends tab-delimited commands over `TRANSACT_REQUEST`. Fast WM calls (`tasks`, `place`, `resize`, `hide`, `focus`, `reorder`, `move`, `close`, `wmode`, `taskdpi`) run sequentially on `io`; slow calls (`sh`, `shot`, `capture`, `record`) run on `slow` (`CachedThreadPool`) so layout never stalls.
4. Binary/hot-path transactions bypass text parsing: `TRANSACT_SNAPSHOT` (`HardwareBuffer`), `TRANSACT_POINTER` (`Pointer.event`), `TRANSACT_DISPLAY` (`Surface` → `DesktopDisplay.create`), `TRANSACT_GAMEPAD` (`Gamepad.event`).

## Android 17 (`Bridge`) Path

HyperOS 4 / Android 17 (`SDK >= 37`) forces external monitors into mirroring mode where app tasks cannot launch. `DeskService.needsBridge()` spawns `Bridge`, which opens a `TYPE_ACCESSIBILITY_OVERLAY` `SurfaceView` on the physical monitor and passes its `Surface` to `ShellServer`'s `DesktopDisplay.create(...)` (virtual display without a requested refresh rate, avoiding HyperOS compositor throttling). `Desk.display` points to the virtual display while `Desk.captureId` keeps the physical monitor ID for screenshots.

## Virtual Touchpad & Gamepad (`uinput`)

`ShellServer.Pointer` spawns `uinput -`, registers `"Omadesk Touchpad"` (`vid=6353`, `pid=20107`, `bus="usb"`, `EV_KEY` buttons `272/273/274`, `EV_REL` `0,1,6,8`), and binds pointer devices to the target display (`mouse <displayId>`).

`ShellServer.Gamepad` registers `"Omadesk Gamepad"` (`id=2`, `vid=6353`, `pid=20200`, `bus="usb"`, `EV_KEY` `304..318`, `EV_ABS` sticks/triggers/hat) strictly on demand via `gamepad_start` / `gamepad_stop` and `TRANSACT_GAMEPAD`.

- **Input detection invariant:** `DeskService.hasHardwareKeyboard()` and `GamepadLayout.isHardwareGamepad()` explicitly ignore virtual devices and names containing `"Omadesk"` so virtual input devices never suppress hardware keyboards or steal Player 1 from a physical gamepad.

## Invariants

- Never enable R8/minification: `ShellServer` is launched by class name through `app_process`.
- Keep `HelperProvider` authority `dev.omadesk.helper`, socket `omadesk_shell`, and Binder transaction codes stable.
