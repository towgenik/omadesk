# Touchpad & Keyboard

`TouchpadActivity` turns the phone screen into a precision trackpad, secondary control decks, and a landscape split ANSI-65 keyboard feeding `ShellServer`'s virtual `uinput` mouse and `DeskService` / `ShellServer` key injection.

## Key Files

- `app/src/main/java/dev/omadesk/TouchpadActivity.kt` — `TouchpadActivity` (`PadHost`), orientation/layout switching, 3-stage OLED power state, corner wake, IME `typer` forwarding
- `app/src/main/java/dev/omadesk/touchpad/PadView.kt` — `PadView` touch tracking, acceleration, inertia, multi-finger gestures, edge swipes, Bayer 4×4 pixel dither
- `app/src/main/java/dev/omadesk/touchpad/TouchpadDecks.kt` — `DeckMode` (`PAD`, `KB`, `KEYS`, `MEDIA`, `NUMPAD`, `GAME`), `TouchpadDecks` builders & thumb mouse buttons (`BTN_LEFT=272`, `BTN_RIGHT=273`, `BTN_MIDDLE=274`)
- `app/src/main/java/dev/omadesk/shell/GamepadHid.kt` — pure-JVM UHID/Xbox 360 HID protocol, report descriptor, packet builders
- `app/src/main/java/dev/omadesk/touchpad/GamepadMath.kt` — pure-JVM gamepad geometry, presets, analog stick/D-pad/face-cluster/trigger math, and `isHardwareGamepad(...)` conflict predicate
- `app/src/main/java/dev/omadesk/touchpad/GamepadView.kt` — full-screen multi-touch UHID gamepad canvas + hardware-controller pause overlay
- `app/src/main/java/dev/omadesk/touchpad/TouchpadTuningOverlay.kt` — live inline sensitivity/scroll/gesture/OLED tuning sheet synced with `Prefs`
- `app/src/main/java/dev/omadesk/touchpad/TouchpadMath.kt` — pure-JVM curves (`pointerGain`, `scrollMultiplier`, `inertiaStep`, `isEdgePalm`, `dimBrightness`)
- `app/src/main/java/dev/omadesk/touchpad/LandscapeKeyboard.kt` — `Ansi65Layout` + single-canvas `LandscapeKeyboard` view

## Architecture & Invariants

- **Pure math & layout stay testable:** Keep `TouchpadMath`, `Ansi65Layout`, `GamepadMath`, and `GamepadHid` free of Android framework state so `TouchpadMathTest`, `LandscapeKeyboardTest`, `GamepadMathTest`, and `GamepadHidTest` run on the JVM.
- **Gamepad conflict guard:** the UHID `"Omadesk Virtual Xbox 360 Pad"` registers strictly while `DeckMode.GAME` is foregrounded in landscape, associates to the current desk display, and stops immediately on exit/pause/destroy or whenever `InputManager` sees a non-virtual hardware controller (`GamepadMath.isHardwareGamepad`, ignoring `GamepadHid.NAME`, names containing `Omadesk`, and `uinput-*`), unless overridden via **Use as Player 2**.
- **3-finger drag vs workspace swipe:** When `Prefs.touchpadThreeFingerDrag` is enabled, 3-finger drag claims dragging and desktop workspace swipes shift to 4 fingers (`PadView` gesture arbitration).
- **OLED Blackout contract:** Stage `2` hides all `hideOnBlackout` views, switches landscape `KB` temporarily to `PAD` (`preBlackoutDeck`), clears dither, sets minimum brightness, and wakes **only** on a tap inside `isBlackoutWakeCorner()` (top-right in landscape, bottom-right in portrait).
- **LandscapeKeyboard ergonomics:** Preserves zero dead gaps between keys, `2.5dp` downward thumb hit-test bias, N-key modifier rollover, tap-to-stick / hold-to-chord modifiers, key-up commit with slide-to-cancel, and auto-repeat with held/armed modifiers.
- **Phone-only launch:** `TouchpadActivity.open()` explicitly sets `launchDisplayId = 0` so it never spawns on the external monitor.
