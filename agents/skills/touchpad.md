# Touchpad & Keyboard

`TouchpadActivity` turns the phone screen into a precision trackpad, secondary control decks, and a landscape split ANSI-65 keyboard feeding `ShellServer`'s virtual `uinput` mouse and `DeskService` / `ShellServer` key injection.

## Key Files

- `app/src/main/java/dev/omadesk/TouchpadActivity.kt` — `TouchpadActivity` (`PadHost`), orientation/layout switching, 3-stage OLED power state, corner wake, IME `typer` forwarding
- `app/src/main/java/dev/omadesk/touchpad/PadView.kt` — `PadView` touch tracking, acceleration, inertia, multi-finger gestures, edge swipes, Bayer 4×4 pixel dither
- `app/src/main/java/dev/omadesk/touchpad/TouchpadDecks.kt` — `DeckMode` (`PAD`, `KB`, `KEYS`, `MEDIA`, `NUMPAD`), `TouchpadDecks` builders & thumb mouse buttons (`BTN_LEFT=272`, `BTN_RIGHT=273`, `BTN_MIDDLE=274`)
- `app/src/main/java/dev/omadesk/touchpad/TouchpadTuningOverlay.kt` — live inline sensitivity/scroll/gesture/OLED tuning sheet synced with `Prefs`
- `app/src/main/java/dev/omadesk/touchpad/TouchpadMath.kt` — pure-JVM curves (`pointerGain`, `scrollMultiplier`, `inertiaStep`, `isEdgePalm`, `dimBrightness`)
- `app/src/main/java/dev/omadesk/touchpad/LandscapeKeyboard.kt` — `Ansi65Layout` + single-canvas `LandscapeKeyboard` view

## Architecture & Invariants

- **Pure math & layout stay testable:** Keep `TouchpadMath` and `Ansi65Layout` free of Android framework state so `TouchpadMathTest` and `LandscapeKeyboardTest` run on the JVM.
- **3-finger drag vs workspace swipe:** When `Prefs.touchpadThreeFingerDrag` is enabled, 3-finger drag claims dragging and desktop workspace swipes shift to 4 fingers (`PadView` gesture arbitration).
- **OLED Blackout contract:** Stage `2` hides all `hideOnBlackout` views, switches landscape `KB` temporarily to `PAD` (`preBlackoutDeck`), clears dither, sets minimum brightness, and wakes **only** on a tap inside `isBlackoutWakeCorner()` (top-right in landscape, bottom-right in portrait).
- **LandscapeKeyboard ergonomics:** Preserves zero dead gaps between keys, `2.5dp` downward thumb hit-test bias, N-key modifier rollover, tap-to-stick / hold-to-chord modifiers, key-up commit with slide-to-cancel, and auto-repeat with held/armed modifiers.
- **Phone-only launch:** `TouchpadActivity.open()` explicitly sets `launchDisplayId = 0` so it never spawns on the external monitor.
