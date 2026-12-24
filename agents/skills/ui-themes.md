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

## Wallpaper Engine + Steam UI (2026-12-23)

- *Settings → Look → Wallpaper → Wallpaper Engine* (`WeWallpaperUi.kt`): concise local-import copy (works offline without Steam), **Import file…** (ZIP/`.mpkg`), **Import folder…**, 2-column library cards with bounded preview thumbnails/type/origin badges, selected details + type-specific support note + Remove, **Import WE assets folder…** for scene shared assets, and embedded `SteamSyncSection()` (`SteamUi.kt`). Theme/Your photo selection clears `Prefs.weWallpaper`; selecting a WE item sets `weWallpaper`, turns Live wallpaper on, and reloads via `Decor.reloadWallpaper()`; Settings prefs listener syncs `weWallpaper`/`weRevision`.
- **Steam Workshop (optional)** (`SteamUi.kt`): no network starts on composition. Signed out/ERROR shows honest copy + account-name/password form (**Sign in** via `SteamSync.beginCredentialLogin`; password masked and cleared on submit/dispose) + **Sign in with QR instead** (`beginQrLogin`) + **Use saved sign-in** when a token exists; CONNECTING/SIGNING_IN shows status dots + Cancel; AWAIT_GUARD shows a code field for email/authenticator codes or a Steam Mobile confirmation prompt (`sync.submitGuardCode` / Cancel); QR shows 512px ZXing QR in a white box + URL + Cancel; READY shows account, ownership error if not owned, Refresh/Logout, and subscription cards (title, ID · size, collection badge disabled, Download & import pill with progress bar; first 30 of up to ~300). Passwords/guard codes live only in Compose `remember` and `CharArray` calls, never in `SteamUiState`, prefs or logs. Imports update `Prefs.weWallpaper`/`liveWallpaper`, `weRevision`, and desktop reload; `SteamSync` listener always runs on main.
- Preserve flat sharp-cornered `C` palette/monospace style, 12–13sp compact text, accessible QR contentDescription, no Material deps. `wallpaper_description` string now mentions imported Wallpaper Engine video/scene wallpapers.

## Termux UI (2026-12-23)

- *Settings → Termux* (`TermuxUi.kt`, card title **Termux**) reuses `Card`, `StatusRow`, `SubSection`, `Toggle`, `Pill` and `Label` with the flat monospace look. Status dots always carry a word (`Installed`, `Granted`, `Allowed`/`Blocked`/`Not checked yet`), never colour alone; actions are text pills, never icon-only. Rows: **Termux** (Get/Open Termux), **Command permission** (Grant/Settings), **External commands** (Test/How/Refresh), then the **Use Termux as the console shell** toggle, a **Terminal** pill, the **Auto-launch in Termux** subsection (command field, preset pills, **Apply to .bashrc**, **Open Termux to test**, live-region status line) and **Console history** (count + **Clear**).
- The Quake console header adds an identity chip: `TERMUX` (`C.accent` text/border on `C.code`) or `HELPER SH` (`C.dim` text, `C.stroke` border, transparent). A one-line banner (with one pill action) appears when Termux is not usable, or when Termux is ready but the helper is selected; `running… <m:ss>` shows `Stop waiting` for Termux jobs (helper jobs show `up to 15s` instead). `Esc to close` stays when idle.
- `QuakeKind.Meta` (`C.dim`, `· …` status/hints) and `QuakeKind.Success` (`C.ok`, positive completion line) join `Input` (`C.accent`), `Output` (`C.text`) and `Error` (`C.danger`). ANSI is stripped before rendering. `Icon.Terminal` (`>_`) is the terminal affordance glyph; the console identity chip is text-only.
