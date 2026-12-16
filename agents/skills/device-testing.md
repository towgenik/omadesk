# Device & Emulator Testing

Unit tests cover pure Kotlin logic (`LayoutEngine`, `BarLayout`, `Rules`, `Config`, `Keymap`, `AdbSupport`, `TouchpadMath`, `TouchpadDefaults`, `Ansi65Layout`/`KeyboardGeometry`, `GamepadMath`, `GamepadHid`, `Themes`). Desktop rendering, key routing, and `ShellServer` behavior are verified on a device or emulator with a `scrcpy` virtual display.

## Build for Emulator (`x86_64`)

Release/CI builds ship `arm64-v8a` only. Override the ABI for x86_64 emulators:

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug -PomadeskAbis=x86_64
```

## Virtual External Display (`scrcpy`)

```bash
~/Android/Sdk/emulator/emulator -avd <avd_name> -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &
adb wait-for-device
ANDROID_SERIAL=emulator-5556 scripts/start-helper.sh
scrcpy -s emulator-5556 --new-display=1920x1080/180 --no-audio -N --no-cleanup &

# Capture the scrcpy display:
adb shell dumpsys SurfaceFlinger --display-id
adb shell screencap -d <display_id> -p /sdcard/desk.png && adb pull /sdcard/desk.png
```

Use `uiautomator dump` for phone-screen Compose UI if `adb screencap` omits it.

## Driving Input & Helper Commands

- **Real key chords:** `adb shell input` injects *below* the accessibility filter and never reaches `DeskService.onKeyEvent()`. Use `scripts/emu-chord.sh` (registers a `uinput` keyboard and diffs `scrcpy` frames):
  ```bash
  ANDROID_SERIAL=emulator-5556 scripts/emu-chord.sh META SPACE
  ANDROID_SERIAL=emulator-5556 scripts/emu-chord.sh META SHIFT 1
  ```
- **Helper CLI (`scripts/od`):** runs `ShellServer --call` directly (e.g. `scripts/od tasks 38`, `scripts/od displays`, `scripts/od ping`, `scripts/od gamepad_start -1`, `scripts/od gamepad_status`).
- **Desk debug hooks (`scripts/dbg`):** invokes `content://dev.omadesk.helper` method `debug`:
  - `scripts/dbg ws 2`, `scripts/dbg dock 0|1|2`, `scripts/dbg tiling 1`, `scripts/dbg theme tokyo-night`, `scripts/dbg scale 115`, `scripts/dbg state` (dumps WM state to logcat tag `Omadesk`).
- **Device probe & cleanup:**
  - **Gamepad/rumble checks:** after `gamepad_start`, `dumpsys input` should list `"Omadesk Virtual Xbox 360 Pad"` with `Classes: KEYBOARD | GAMEPAD | JOYSTICK | VIBRATOR | EXTERNAL`, keylayout `Vendor_045e_Product_028e.kl`, location `uinput:9:1118:654`. A test app calling `InputDevice.getVibratorManager().getDefaultVibrator().vibrate(...)` makes `uinput -` emit `{"reason":"vibrating","status":1}` -> `ShellClient.onRumble` -> `GamepadView.setRumble`; verify `dumpsys vibrator_manager` shows a `MEDIA` vibration from `dev.omadesk` and cancellation on stop/pause. On Android 16 emulators, `scrcpy --new-display=...` needs a video sink (do not pass `-N`/`--no-window` together with new-display).
- `scripts/probe.sh` — read-only dump of HyperOS build props, desktop flags, displays, and WMShell state.
  - `scripts/desktop-mode.sh on|off|sim|sim-off|status` — toggle stock desktop flags or a simulated `overlay_display_devices` screen.
  - `scripts/stop.sh` — kills `omadesk_shell`, disables `dev.omadesk` accessibility service, and restores `disable_decoration_dot`.

> After reinstalling over an existing run, re-enable `DeskService` and re-run `scripts/start-helper.sh` so the restarted app receives a fresh helper Binder.
