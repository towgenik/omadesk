# Hotkeys

All shortcuts below match the built-in `Keymap` defaults. `Super` is the Meta / Windows / Command key.

## Menus, Help & System

| Keys | Action |
| --- | --- |
| `Super` *(tap)* / `Super+Alt+Space` | Omarchy desktop menu |
| `Super+Space` | App launcher |
| `Super+Alt+D` | Desktop menu |
| `Super+K` | Show all shortcuts on the monitor |
| `Super+Esc` | System menu |
| `Super+Ctrl+L` | Lock screen |
| `Super+D` | Voice assistant |
| `Super+Ctrl+A` | Quick settings |
| `Super+,` | Notifications |
| `Super+Shift+,` / `Super+Alt+,` | Clear all / dismiss latest notification |

## Windows & Focus

| Keys | Action |
| --- | --- |
| `Alt+Tab` | Switch windows (hold `Alt`, `Tab` steps, release switches, `Esc` cancels) |
| `Super+Q` / `Super+W` / `Alt+F4` | Close focused window |
| `Super+Backspace` | Back |
| `Super+H` | Home (show desktop) |
| `Super+M` | Minimize window |
| `Super+F` / `F11` | Toggle full screen |
| `Super+Alt+F` | Toggle full width / maximize |
| `Super+T` | Toggle floating |
| `Super+O` | Pop out (sticky across all workspaces) |
| `Super+← / → / ↑ / ↓` | Move focus |
| `Super+Shift+← / → / ↑ / ↓` | Swap window |
| `Super+-` / `Super+=` | Shrink / expand width (`100px`; `+Alt` `25px`, `+Ctrl` `300px`) |
| `Super+Shift+-` / `Super+Shift+=` | Shrink / expand height (`100px`; `+Alt` `25px`, `+Ctrl` `300px`) |
| `Super+P` / `Super+Shift+P` | Send window to phone / pull window from phone |

## Workspaces, Groups & Displays

| Keys | Action |
| --- | --- |
| `Super+1…9` | Switch to workspace `1…9` |
| `Super+Tab` / `Super+Shift+Tab` | Next / previous workspace |
| `Super+Shift+1…9` | Move window to workspace `1…9` |
| `Super+Shift+Alt+1…9` | Move window silently to workspace `1…9` |
| `Super+Ctrl+Tab` | Overview (window thumbnails & workspace strip) |
| `Super+L` / `Super+Alt+L` | Cycle layout forward / backward |
| `Super+G` / `Super+Alt+G` | Group or ungroup window / move out of group |
| `Super+Alt+Tab` | Cycle group tabs (or open Overview when ungrouped) |
| `Super+Alt+1…5` | Jump to group tab `1…5` |
| `Super+S` / `Super+Alt+S` | Toggle scratchpad / send focused window to scratchpad |
| `Super+Ctrl+Shift+→ / ←` | Move window to next / previous display |
| `Ctrl+Alt+Tab` | Cycle displays |

## Tools, Style & Capture

| Keys | Action |
| --- | --- |
| `Super+\`` | Toggle Quake console (one-shot command runner; runs in Termux when enabled) |
| `Super+Enter` | Terminal (opens Termux on the monitor; the console explains setup if Termux is missing) |
| `Super+Ctrl+Enter` | CLI launcher (pick a CLI agent to run interactively in Termux) |
| `Super+Ctrl+T` | Cycle / pick theme |
| `Super+Ctrl+W` / `Super+Ctrl+Space` | Cycle wallpaper |
| `Super+/` / `Super+Alt+/` | Interface size up / down |
| `Super+Shift+Space` | Toggle bar |
| `Super+Shift+D` | Cycle dock (`Auto` / `Always` / `Off`) |
| `Super+Shift+Backspace` | Toggle window gaps |
| `Super+Shift+N` | Toggle night light |
| `Super+Ctrl+Alt+F` | Full screen desktop |
| `Super+Shift+S` / `Super+Ctrl+Alt+C` / `Print` | Screenshot |
| `Super+Shift+Alt+S` | Region screenshot |
| `Super+Shift+R` | Record screen |
| `Super+Print` | Colour picker |
| `Super+A` / `Super+C` / `Super+X` / `Super+V` | Select all / Copy / Cut / Paste in focused app |
| `Super+Ctrl+V` | Clipboard history |

## Mouse Actions

- **Drag title bar:** move window; drag to an edge or corner to snap, or to the top edge to maximize.
- **Double-click title bar:** maximize or restore.
- **Drag edges/corners:** resize window.
- **Right-click title bar:** window menu (snap halves/thirds/two-thirds, rules, workspace, move to phone, close).
- **Right-click / middle-click dock icon:** open app menu / close the app's windows.

## Rebinding Shortcuts

Open **Omadesk → Keyboard shortcuts → Edit shortcuts** and tap any action to record a new key chord:

- Every custom binding must include `Super` (except bare `F1–F12` or `Print`).
- Conflicting chords, modifier-only presses, and phone-owned keys (`Back`, `Home`, `Recents`, `Power`, `Volume`, `Media`) are rejected.
- Overrides take effect immediately and update `Super+K`. You can reset individual bindings or reset all at once.
