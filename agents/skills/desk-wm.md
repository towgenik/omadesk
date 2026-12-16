# Desktop & Window Manager

`Desk` owns all runtime state for one external monitor and coordinates Android task placement, virtual workspaces, window groups, overlays, and capture through extension modules under `dev.omadesk.wm`.

## Key Files

- `Desk.kt` — core state (`tasks`, `wsOf`, `wsOrder`, `floating`, `sticky`, `scratchpadId`, `groupOf`/`groupMembers`, `barEdge`, `barOrder`, `dockMode`), lifecycle (`start()`, `stop()`), key action dispatch (`runAction()`), and `debug()` hooks
- `DeskWorkspaces.kt` — workspaces 1–9 (`wsParked`), tiling application, Dwindle/Master/Grid/Monocle/Floating, `scratchpad`, focus/swap, min-size overflow letterboxing & float fallback
- `DeskGroups.kt` — session-scoped tabbed window groups (`toggleGroup()`, `ungroup()`, `cycleGroupTab()`, `jumpGroupTab()`, `groupTabs()`)
- `DeskWindows.kt` — `refresh()` reconciliation, `ShellClient` task placement, `Rules` resolution, maximize/minimize/close/pin/drag-move
- `DeskDisplays.kt` — monitor ↔ phone transfer (`moveToPhone()`, `bringToMonitor()`, `openPhonePicker()`) and multi-display cycling (`moveToNextDisplay()`)
- `DeskMenus.kt` — Omarchy menu (`menuRows()`), App launcher, bar edge/widget order, dock auto-hide/reveal, theme/wallpaper/scale actions
- `DeskOverlays.kt` — Overview (`OverviewContent`), Quake console, incoming call banner, notification toasts, Quick settings, clipboard history (`MAX_CLIP = 20`), OSD, tooltips
- `DeskCapture.kt` — full/region screenshots (`captureMonitor()`), screen recording (`toggleRecording()`), pixel colour picker (`pickColour()`)
- `LayoutEngine.kt`, `Bar.kt`, `Decor.kt`, `Overlay.kt`, `Overview.kt`, `DeskModels.kt`

## Architecture & Invariants

- **Overlay stacking order:** `Desk.start()` adds `decor.start()` (`StageView`), `desktopWin`, `taskbar`, `dockWin`, `dockEdge`, and `nightLightWin` in fixed z-order. `OverlayWindow` wraps `ComposeView` with `TYPE_ACCESSIBILITY_OVERLAY`, a local `LifecycleOwner`/`SavedStateRegistryOwner`, and `DeskTheme`.
- **Single-source geometry:** `deskArea` subtracts `barH` (`26dp`) from whichever edge `barEdge` sits on (`TOP` or `BOTTOM`); `workArea` shifts `top` by `decor.barH` (`30dp`). Never hardcode top-bar offsets.
- **No pointer stalls (`Decor.kt`):** window drags/resizes hide the real task off-screen and animate a snapshot proxy on `StageView`, applying `ShellClient` bounds once on release.
- **Scratchpad vs sticky:** `scratchpadId` is kept separate from `sticky` (`Super+O`) so toggling sticky pins never collides with the scratchpad slot.
- **Groups are session-only:** inactive tabs are parked via `groupHidden`/`wsParked`; groups are keyed by task ID and reset across restarts.
- **Window-rule fullscreen:** `AppRule.fullscreen` (OR-merged by `Rules.resolve`, serialized in prefs/config, edited in Settings `RuleEditor` as **Full screen on open**; mutually exclusive with maximize in the editor) takes precedence over maximize/float/tile in `initialBounds`/`startOnDesk`/`adopt`: new windows launch full-screen bounds and `enterFullscreen(t)` is applied once via `ruleFullscreenApplied` (pruned in `refresh`, `kicks` nudge skipped while fullscreen). Launch rules remain launch-time only; manual exit is not re-entered until the task closes/reopens or the rule changes.
- **Pure JVM logic:** keep `LayoutEngine`, `BarLayout` (`Bar.kt`), `Rules`/`Config` free of Android imports; verify changes with `./gradlew :app:testDebugUnitTest` (`LayoutEngineTest`, `BarLayoutTest`, `RulesTest`, `ConfigTest`).
