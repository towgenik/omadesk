# Desktop & Tiling

Omadesk turns your external monitor into a keyboard-first tiling desktop with full mouse support.

## Tiling Layouts

Each workspace remembers its own layout and master split ratio (`0.25–0.75`). Cycle layouts with `Super+L` (`Super+Alt+L` reverses) or toggle tiling globally in *Settings → Display*:

- **Dwindle** *(default)* — Hyprland-style binary space partitioning along each cell's longer side.
- **Master-Stack** — primary window(s) on the left, remaining windows stacked on the right.
- **Grid** — balanced multi-column grid.
- **Monocle** — single active window filling the workspace area.
- **Floating** — freeform windows with drag and edge/corner resize.

Toggle inner/outer gaps (`5` / `10` base spacing) with `Super+Shift+Backspace`, float or unfloat the focused window with `Super+T`, or resize tiles with `Super+-` / `Super+=` (hold `Shift` for height, `Alt` for fine `25px` steps, `Ctrl` for `300px` steps).

## Workspaces & Overview

- Omadesk provides **5 workspaces by default** (configurable `1–9`). Switch with `Super+1…9` or `Super+Tab` / `Super+Shift+Tab`.
- Move the focused window with `Super+Shift+1…9` (or `Super+Shift+Alt+1…9` without following it).
- Open the **Overview** with `Super+Ctrl+Tab` (or `Super+Alt+Tab` when the focused window is not in a group):
  - Navigate cards with arrow keys, focus with `Enter`, close with `X` or middle-click, leave with `Esc` or clicking empty space.
  - Drag any window thumbnail onto a workspace pill to move that window there, or scroll the mouse wheel to step across workspaces in place.

## Window Groups (Tabs)

Combine multiple windows into one tabbed tile on a workspace:

- `Super+G` puts the focused window into a group (joining an existing group on the workspace) or toggles it out; `Super+Alt+G` removes it.
- The title bar displays a clickable tab strip (icon, title, close button).
- `Super+Alt+Tab` cycles tabs while a grouped window is focused; `Super+Alt+1…5` jumps directly to tab 1–5.

> Window groups are keyed by task ID and last for the current session.

## Scratchpad & Sticky Windows

- **Scratchpad (`Super+S` / `Super+Alt+S`):** Send one window to the scratchpad (`Super+Alt+S`) to keep it centered at 60% of the desk across every workspace; toggle it open or minimized with `Super+S`. Closing the window clears the scratchpad.
- **Pop out (`Super+O`):** Pin any floating window so it stays visible across all workspaces independently of the scratchpad.

## Bar, Dock & Menus

- **Arrangeable Bar:** Sits at the **Top** (default) or **Bottom** (*Appearance → Bar position* or *Settings → Display*), with **Clear** (default), **Glassy**, or **Opaque** background. Drag widgets within the Left, Center, or Right section to reorder them; reset order in *Settings → Display*.
- **Auto-Hide Dock:** Sits at the bottom edge with the Apps button, pinned apps, and running apps (`Super+Shift+D` cycles **Auto-hide**, **Always**, **Off**). In Auto-hide, the dock hides whenever the active workspace has windows and reveals on bottom-edge hover or tap. Hovering shows labels and live window previews; drag pinned icons to reorder; right-click for window/pin actions; middle-click to close an app's windows.
- **App Launcher (`Super+Space`):** Search installed apps, phone settings, math expressions, and web searches.
- **Omarchy Menu (`Super+Alt+Space` or tapping `Super`):** Compact categorized menu for apps, layouts, appearance, bar/dock options, capture, and settings.
- **Desktop Menu (`Super+Alt+D` or right-click empty wallpaper):** Access desktop actions and left-column pinned desktop icons, including the **Live wallpaper** toggle for the desktop background.
- **Quick Settings (`Super+Ctrl+A`) & Notifications (`Super+,`):** Wi-Fi, Bluetooth, volume, media controls, phone screen toggle, capture, night light, and mirrored phone notifications.

## Quake Console & Clipboard

- **Quake Console (`Super+\``):** Drops a shell console over the top of the monitor running commands as the `shell` user (`uid 2000`), with wrapping output, persisted Up/Down history, `Ctrl+L` / `clear`, and `Esc` to hide.
- **Universal Clipboard:** `Super+A / C / X / V` send Select All, Copy, Cut, and Paste to the focused app. `Super+Ctrl+V` opens an in-memory 20-entry text clipboard history (`Enter`/click to paste, `Delete`/right-click to remove).

## Multi-Display & Phone Transfer

- `Super+P` sends the focused window back to the phone screen; `Super+Shift+P` opens a picker of phone tasks to pull onto the monitor.
- `Super+Ctrl+Shift+Left/Right` or `Ctrl+Alt+Tab` moves the focused window to the previous/next extended display.
- On Android 17 (`Bridge` mode), the bar shows a `mirrored` chip indicating the desktop is hosted on a virtual display. On stock Android 15 the same direct-display path as Android 16 is used; a virtual display created with `scrcpy --new-display` (or an external monitor) is detected as the desktop display, and `Desk` shrinks its usable area to the display's system-bar insets.

## Capture, Night Light, Call Banner & OSD

- **Screenshots:** `Super+Shift+S` / `Print` captures the monitor; `Super+Shift+Alt+S` freezes the screen for a dragged **region screenshot** (with pixel size readout, saved to `Pictures/Screenshots`). On Android 15 these work on virtual displays too (the helper resolves the virtual display ID from `dumpsys SurfaceFlinger --displays`).
- **Screen Recording (`Super+Shift+R` or Quick Settings):** Records the monitor to `Movies/Omadesk` (up to Android's 3-minute `screenrecord` limit) with a red dot indicator in Quick Settings. On a physical external display this works on all supported versions; on a **virtual display** Android 15's `screenrecord` only accepts physical display IDs, so Omadesk immediately reports “Recording is not supported on this display on Android 15” instead of silently recording the phone.
- **System bars on external displays (Android 15/AOSP):** If the external/virtual display shows a system navigation or status bar, Omadesk reads the display insets from `WindowManager` and keeps the bar, dock, panels, wallpaper and every window inside the usable area; the dock and tiles sit above the system nav region.
- **Freeform windows on AOSP:** Stock Android 15 uses windowing mode 5 (Freeform) normally. Omadesk only runs its HyperOS/MIUI freeform migration when MIUI freeform is present (Xiaomi build or MIUI class); on AOSP mode-5 tasks are adopted directly into managed mode 6 with their intended bounds — no fullscreen flash or relaunch.
- **Colour Picker (`Super+Print`):** Freezes the monitor with a pixel magnifier; click to copy `#RRGGBB` to the clipboard.
- **Night Light (`Super+Shift+N`):** Applies a 12% amber, non-touchable overlay to the external monitor only, leaving the phone screen untinted.
- **Incoming Call Banner:** Shows active/ringing calls at the top of the monitor with the dialer notification's Answer and Decline actions.
- **State OSD:** Workspace, layout, dock, theme, interface size, night light, and recording changes flash a non-touchable 1.2 s bottom-center pill.
- **Min-Size Windows:** If a tiled app declares a minimum size larger than its tile, Omadesk letterboxes it inside the tile with a dashed content outline; if Android clamps the bounds anyway, it floats and offers a one-tap **Float** rule in the OSD.
