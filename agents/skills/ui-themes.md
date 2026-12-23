# UI & Themes

Omadesk's desktop shell, settings, and touchpad share one palette (`C`) and Omarchy's flat, sharp-cornered (`0dp` radius) monospace visual language.

## Key Files

- `app/src/main/java/dev/omadesk/ui/UiTheme.kt` — `C`, `DeskTheme`, `Appear`, `Glyph`/`Icon`, `Label`, `mouseClick`, `HoverBox`, `Pill`
- `app/src/main/java/dev/omadesk/ui/Themes.kt` — 24 Omarchy themes + `Themes.DYNAMIC` (`Themes.DEFAULT = Themes.DYNAMIC`, `Themes.FALLBACK = "tokyo-night"`)
- `app/src/main/java/dev/omadesk/ui/TaskbarUi.kt` — `TaskbarContent` (drag-reorderable widgets per `BarSection`)
- `app/src/main/java/dev/omadesk/ui/DockUi.kt` — `DockEdge`, `DockContent` (hover window previews, drag-reorderable pins)
- `app/src/main/java/dev/omadesk/ui/LauncherUi.kt` — `MenuContent`, `AppLauncherContent`, `PopupContent`, `DesktopContent`, `SwitcherContent`
- `app/src/main/java/dev/omadesk/ui/CaptureUi.kt` — `FullscreenEdge`, `FullscreenPill`, `RegionShotContent`, `ColourPickerContent`
- `app/src/main/java/dev/omadesk/ui/FeedbackUi.kt` — `ToastContent`, `OsdContent`, `TipContent`, `NotifToastContent`, `CallBannerContent`
- `app/src/main/java/dev/omadesk/ui/PanelsUi.kt` — `NightLightTint`, `QuickPanelContent`, `ClipboardPanelContent`, `QuakeConsoleContent`, `HelpContent`
- `app/src/main/java/dev/omadesk/settings/` — `SettingsScreen`, `SetupGuide`, `KeymapScreen`, `SettingsComponents` (`ThemePicker`, `RuleEditor`)
- `scripts/gen-themes.py` — regenerates `Themes.kt` from an Omarchy `themes/<id>/colors.toml` checkout

## Conventions & Palette Rules

- **Single palette source:** Read every color from `C` (`bg`, `bar`, `surface`, `card`, `code`, `field`, `hover`, `active`, `stroke`, `tip`, `preview`, `accent`, `onAccent`, `text`, `dim`, `danger`, `ok`). Do not hardcode theme hex values inside Compose screens.
- **Dynamic Material You shades:** Android's `android.R.color.system_*_N` resources invert Material tone numbering (`N = (100 - tone) * 10`, where `_0` is white / tone 100 and `_1000` is black / tone 0). Keep `Themes.dynamic()` and `Themes.buildDynamic()` consistent with `ThemesTest.kt`.
- **Regenerating themes:**
  ```bash
  python3 scripts/gen-themes.py /path/to/omarchy/themes > app/src/main/java/dev/omadesk/ui/Themes.kt
  ```
- **System bar & wallpaper sync:** `DeskTheme` watches `isSystemInDarkTheme()` and `MainActivity` syncs light/dark status/navigation bar contrast via `LaunchedEffect(C.dark)`. Theme switches must also call `desk?.decor?.reloadWallpaper()`.
- **Live wallpaper UI:** *Settings → Look → Wallpaper* has two equal-width source tiles (**Theme** / **Your photo**; selected border accent; empty photo shows *No photo*; photo-selected is `wallpaper == -1 && photo exists`), a **Live wallpaper** toggle (desktop only), and a style row when desktop live is on or the phone wallpaper is ours: three equal-width preview tiles (Drift/Sheen/Grid, clipped previews, dots-only Grid) + selected description or the Photo drift line; Reduce motion shows `Paused on desktop: Reduce motion is on in Display.` *Phone home screen* shows a 7dp `C.ok`/`C.dim` indicator square + `C.text`/`C.dim` status (`Phone wallpaper: Omadesk · <style>`; remembered on `foreground, configVersion`) above a full-width helper/`Use on phone…` row launching `WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER` for `OmadeskWallpaperService` with chooser fallback/caught exceptions. The phone service always animates (independent of desktop toggle/Reduce motion) and reports `WallpaperColors`. Desktop *Style* submenu and right-click menu add `Live wallpaper: off` / `<style>` / `paused (Reduce motion)` rows after `Wallpaper`; cycling wallpaper keeps live state. Copy/previews use only `C` palette and flat monospace components.
- **Adaptive launcher icon:** `AppIcon.sync()` toggles `.LauncherLight` / `.LauncherDark` `<activity-alias>` components because HyperOS Launcher ignores `-night` adaptive icon qualifiers.
