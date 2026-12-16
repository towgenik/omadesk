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

- **How orientation works:** Omadesk locks the phone's base display orientation while the touchpad is open and rotates only the touchpad interface inside the screen. Choosing Landscape or Portrait, tapping **↻**, or using **Auto** (phone motion sensor with system auto-rotate) changes the touchpad layout without rotating the phone's display orientation. When the touchpad is in landscape mode on a portrait display, the sideways phone keyboard is replaced by Omadesk's in-app split **KB** deck.
- **Desktop windows stay put:** switching touchpad orientation (portrait↔landscape, rotate button, startup orientation, physical Auto rotation, or Game auto-rotate) never rotates, resizes, or re-flows apps and windows on the external desktop display. Apps launched outside Omadesk that HyperOS still tracks as freeform are migrated/cleaned automatically when Desk adopts them, and Desk restores intended bounds if HyperOS rewrites a task after another phone rotation/config change.
- **Portrait layout:** workspace pills stay top-left; the deck selector is a dropdown (Pad ▾) choosing **Pad**, **Keys** (modifier & function deck), **Media** (transport + live volume slider), **123** (numpad), or **Game** (auto-rotates into full-screen landscape gamepad). Rotate, gear (settings) and Dim sit at the top-right. The bottom bar has **Back**, **Home**, **Overview**, and **Kb** (IME); **Left/Mid/Right** mouse buttons move into the bottom of the trackpad panel. Landscape top bar adds **Back/Home/Overview** between the workspace pills and rotate/gear/Dim, and keeps the mouse buttons at top-left.
- **Landscape split mode (`KB`):** rotates to a **16.0u ANSI 65% mechanical staggered keyboard** on the left alongside a **right-hand trackpad** with large thumb mouse buttons, or collapse into full-width **Pad** mode:
  - True staggered rows with an inverted-T arrow cluster (`PgUp`, `PgDn`, `Home`, `End`, `Del`).
  - **N-key modifier rollover:** hold `Ctrl`, `Sup` (Super), `Alt`, or `Shift` with one thumb while chording with the other, or tap-to-stick (one-shot latch).
  - Double-tap `Shift` or tap `Caps` for Caps Lock; hold/tap `Fn` for `F1–F12`, `` ` ``, and `~`.
  - Slide-to-correct / slide-to-cancel on key-up with magnified keycap popups (reduced size, always above the pressed key; top-row popups use a reserved band above the first row and stay inside the screen).
- **Full-screen Virtual Gamepad (`Game`):** hides the top bar, trackpad, and mouse buttons to present a zero-chrome controller backed by an on-demand `"Omadesk Virtual Xbox 360 Pad"` (`uinput`, VID `045e`, PID `028e`, `FF_RUMBLE`) that Android and games like Droid Deck recognize as a real external controller. It includes floating-origin analog sticks, an 8-way sliding D-pad, continuous ABXY thumb-roll chording, analog L2/R2 triggers, L1/R1, L3/R3 (with optional sprint latch), Select/Guide/Start, Xbox/Retro/Dual-Stick presets, OLED stealth, a mini trackpad, haptics, and live gamepad tuning (deadzone, stick curve, trigger mode, D-pad bias, shoulder swap). It automatically associates with the connected desktop/virtual monitor so inputs reach the game even while you touch the phone.
  - **Rumble:** game force-feedback on the virtual pad (`FF_RUMBLE`/`EV_FF` playback) is simulated as continuous phone vibration at ~80% while the game rumbles, stopping on the game's stop event, pause, exit, or helper loss (respects the **Haptics** toggle).
  - **Exiting & lock:** the **← KB** button at the top exits Game and returns to the landscape **KB** deck. **Hold** it for ~0.45 s to toggle **LOCKED** (blocks tap/Back exits; hold again to unlock, then tap to exit).
  - **Zero conflict with physical controllers:** the virtual pad only exists while `Game` mode is active on screen and unregisters immediately on exit or background. If a physical USB or Bluetooth gamepad is already connected (or plugged in mid-session), the virtual controller pauses automatically so your hardware controller keeps Player 1—with an optional **Use as Player 2** button if you want both active.

## Live Tuning & OLED Power Modes

Tap the gear icon on the touchpad bar to open the **live tuning overlay** without leaving the desktop:

- **Launch & orientation:** *Open in orientation* (`Auto`/`Landscape`/`Portrait`), *Landscape default* (default **KB**), and *Portrait default* (Pad/Keys/Media/123; KB and Game are landscape-only). The same controls live in *Settings → Phone as touchpad → Launch & orientation* and apply to fresh opens; rotating portrait→landscape opens the landscape default (KB) instead of Pad. Changing these settings or rotating the touchpad only rearranges the touchpad on the phone; desktop windows keep their size, position, and orientation. *Settings → Window rules* also has **Full screen on open** for apps that should launch covering the whole display.

- **Pointer sensitivity:** `20–300%` (default `100%`)
- **Scroll speed:** `25–250%` (default `100%`)
- **Toggles:** pointer acceleration, natural scrolling, inertial scrolling, tap-to-click, 3-finger drag, pinch-to-zoom, edge swipes, haptics, pixel dither, keep screen awake.
- **OLED power modes:**
  - **Normal** *(default on open)* — standard brightness.
  - **Dim** — scales brightness down (`1–50%`, default `3%`) relative to system brightness.
  - **Blackout** — 100% buttonless pure-black screen at minimum brightness to save battery and prevent OLED burn-in (manual toggle or auto-idle after `15s`, `30s`, or `60s`). Single-tap the dim corner (top-right in landscape, bottom-right in portrait) to wake.
- **Pixel dither:** animated Bayer 4×4 pixel-dither ripple and trail under your fingers while lit.
