# Touchpad & Keyboard

When a monitor connects and no hardware mouse is attached, Omadesk automatically opens `TouchpadActivity` on the phone (configurable in *Settings → Phone as touchpad*). It registers a virtual USB input device (`"Omadesk Touchpad"`) through `ShellServer`'s `uinput` pipeline so the cursor and scrolling behave like a real mouse.

## Trackpad Controls & Gestures

- **1-finger move & tap:** pointer movement with optional MacBook-style **pointer acceleration** (precise micro-moves, fast monitor-wide flicks); 1-finger tap = left click.
- **2-finger gestures:**
  - Drag = horizontal & vertical scrolling with **natural scroll** and **inertial glide** (touch to stop).
  - Tap = right-click.
  - Pinch / spread = zoom (`Ctrl+-` / `Ctrl+=`).
- **3-finger gestures:**
  - Tap = middle-click.
  - Drag *(optional, off by default)* = drag windows and text selections with brief lift grace period.
  - Swipe Left / Right = switch workspace (moves to 4 fingers when 3-finger drag is enabled).
  - Swipe Up = Overview; Swipe Down = App launcher.
- **4-finger gestures:**
  - Swipe Left / Right = move focused window to next/previous workspace.
  - Swipe Up = maximize; Swipe Down = fullscreen.
  - Pinch / spread = open Apps / minimize focused window.
- **Bezel edge swipes:** swipe inward from the left edge for **Back**, or from the right edge for **Quick Settings**.
- **Haptic feedback:** subtle tactile pulses for clicks, snaps, and gesture detents.

## Portrait, Landscape Keyboard & Virtual Gamepad

- **Portrait decks:** switch the top bar mode pills between **Pad**, **Keys** (modifier & function deck), **Media** (transport + live volume slider), **123** (numpad), and **Game** (auto-rotates into full-screen landscape gamepad).
- **Landscape split mode (`KB`):** rotates to a **16.0u ANSI 65% mechanical staggered keyboard** on the left alongside a **right-hand trackpad** with large thumb mouse buttons, or collapse into full-width **Pad** mode:
  - True staggered rows with an inverted-T arrow cluster (`PgUp`, `PgDn`, `Home`, `End`, `Del`).
  - **N-key modifier rollover:** hold `Ctrl`, `Sup` (Super), `Alt`, or `Shift` with one thumb while chording with the other, or tap-to-stick (one-shot latch).
  - Double-tap `Shift` or tap `Caps` for Caps Lock; hold/tap `Fn` for `F1–F12`, `` ` ``, and `~`.
  - Slide-to-correct / slide-to-cancel on key-up with magnified keycap popups.
- **Full-screen Virtual Gamepad (`Game`):** hides the top bar, trackpad, and mouse buttons to present a zero-chrome controller backed by an on-demand kernel `/dev/uhid` Xbox 360 pad (`"Omadesk Virtual Xbox 360 Pad"`) that Android and games like Droid Deck recognize as a real external controller. It includes floating-origin analog sticks, an 8-way sliding D-pad, continuous ABXY thumb-roll chording, analog L2/R2 triggers, L1/R1, L3/R3 (with optional sprint latch), Select/Guide/Start, Xbox/Retro/Dual-Stick presets, OLED stealth, a mini trackpad, haptics, lock mode, and live gamepad tuning (deadzone, stick curve, trigger mode, D-pad bias, shoulder swap). It automatically associates with the connected desktop/virtual monitor so inputs reach the game even while you touch the phone:
  - **Zero conflict with physical controllers:** the UHID pad only exists while `Game` mode is active on screen and unregisters immediately on exit or background. If a physical USB or Bluetooth gamepad is already connected (or plugged in mid-session), the virtual controller pauses automatically so your hardware controller keeps Player 1—with an optional **Use as Player 2** button if you want both active.

## Live Tuning & OLED Power Modes

Tap the gear icon on the touchpad bar to open the **live tuning overlay** without leaving the desktop:

- **Pointer sensitivity:** `20–300%` (default `100%`)
- **Scroll speed:** `25–250%` (default `100%`)
- **Toggles:** pointer acceleration, natural scrolling, inertial scrolling, tap-to-click, 3-finger drag, pinch-to-zoom, edge swipes, haptics, pixel dither, keep screen awake.
- **OLED power modes:**
  - **Normal** *(default on open)* — standard brightness.
  - **Dim** — scales brightness down (`1–50%`, default `3%`) relative to system brightness.
  - **Blackout** — 100% buttonless pure-black screen at minimum brightness to save battery and prevent OLED burn-in (manual toggle or auto-idle after `15s`, `30s`, or `60s`). Single-tap the dim corner (top-right in landscape, bottom-right in portrait) to wake.
- **Pixel dither:** animated Bayer 4×4 pixel-dither ripple and trail under your fingers while lit.
