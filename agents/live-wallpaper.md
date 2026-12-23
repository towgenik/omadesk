# Live wallpaper support — working ledger (2026-12-23)

## Request
- Add native, non-janky live wallpaper support to Omadesk.
- Shared Gemini conversation: https://share.gemini.google/OlebC0Ot90xl ("Android Live Wallpaper", 2026-12-23)
  - Gemini suggests first-party `WallpaperService` + `WallpaperManager`, `BIND_WALLPAPER` manifest service,
    `ACTION_CHANGE_LIVE_WALLPAPER`, `WallpaperService.Engine` surface, and FLAG_SHOW_WALLPAPER transparent desktop container.
- Requirement: collaborate with Gemini research and subagents; no janky implementation.

## Codebase facts (initial)
- Desktop shell is `DeskService` (`AccessibilityService`), overlay windows on external display; no Activity on external display.
- Static wallpaper drawn in `Decor`/`Stage` canvas via `dev.omadesk.wm.Wallpaper` (themes or user photo).
- Android 16 direct-display path; Android 17 (`SDK >= 37`) Bridge hosts fullscreen SurfaceView on a virtual display.
- Hard invariants: no R8, single app id `dev.omadesk`, arm64 release, no telemetry/root, preserve Android 16 & 17.

## Swarm roster
- A (`ses_d5e2d3455ffd25XQVm2NCxu0pX`): Desktop surface/wallpaper pipeline.
- B (`ses_d5e2d3454ffex4eWMb0z4bJ4g7`): Android WallpaperService multi-display internals.
- C (`ses_d5e2d3452ffe7dr8HqSNr8BUVO`): Integration points (manifest/settings/config/tests/docs).
- D (`ses_d5e2d3451ffevjDcpQkwXteiwU`): Android 17 Bridge / virtual display path.
- E: Renderer/engine architecture.
- F: Emulator/device testability.
- G: UX/content spec.
- H: Adversarial architecture check.
- Gemini research job: `gj_279bd22c40b1836251d8` (detached; collect once).
- Swarm room: `live-wallpaper` (`scripts/swarm-room.py`), orchestrator joined.

## Status
- Recon in progress; no code changes yet. Branch `main` @ `f6f8341` (v0.2.0), clean.

## Findings so far
### A — surface pipeline (done)
- Desk uses per-display `TYPE_ACCESSIBILITY_OVERLAY` context (`Desk.kt:62-66`); no Activity on external/virtual display; no `FLAG_SHOW_WALLPAPER`, no `WallpaperManager` anywhere.
- `StageView` is first persistent overlay (below taskbar/dock/menus in add order, still above app tasks); translucent, not touchable/focusable, full-screen. It paints wallpaper bitmap only outside every `Win.rect` via `clipOutRect`, then draws chrome/proxies/open animations.
- `Wallpaper.render(w,h,preset)` returns static ARGB_8888 bitmap: theme gradient + 3 radial glows (quarter-size render then scale) or center-cropped/darkened user photo; rendered synchronously on main thread; no frame loop. `reloadWallpaper()` re-renders/recycles and invalidates.
- Android 17 Bridge window is opaque full-screen SurfaceView (`Bridge.kt`) showing shell-created virtual display (flags PUBLIC|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|SHOULD_SHOW_SYSTEM_DECORATIONS|TRUSTED, setHomeSupported(true)); any wallpaper must be in virtual display composite. Physical monitor wallpaper irrelevant.
- Right-click/long-press on empty workspace handled by separate `desktopWin` (`DesktopContent`, expanded only when no windows); `StageView` never takes input. Wallpaper cycle = theme <-> photo only, desktop menu + Omarchy menu + keymap.
- System wallpaper layer is below app tasks, while StageView is above tasks; to reveal system wallpaper on desk display StageView would need transparent uncovered areas + wallpaper visibility target/flag; desktopWin above still handles input. Not verified whether accessibility overlay can request wallpaper or whether HyperOS/AOSP allows per-display live wallpaper on external/virtual displays.

### Swarm room / Gemini
- Gemini job `gj_084b9b673718316671b4` active after ambiguous_submit (pool tab had stale composer text; reloaded pool tab cleared it, prompt is sent; do not resend). Collect later with gemini.result.

### G — UX/content spec (done)
- Recommends v1 = in-shell live wallpaper drawn by StageView; optional own WallpaperService separate row for phone ("Use on phone…") sharing renderer, clearly not changing monitor desktop.
- Styles: Drift (default; static base + 3 theme glows slowly orbiting, fixed alphas), Sheen (soft accent band sweep every 24s), Grid (faint dot lattice breathing diagonal wave), Photo drift (slow zoom/pan within pre-cropped 1.06x cover). 30fps cap; pause with reduce motion/covered/display off; static fallback exact today's bitmap.
- Prefs: `liveWallpaper:Boolean=false`, `liveStyle:String="drift"|"sheen"|"grid"`; Config v1 additive keys; export includes; import missing keeps current, unknown -> drift.
- Look UI: explicit Theme/Your photo source tiles (fix hidden click-photo-to-revert), Toggle Live wallpaper, style tiles when theme active, paused note when reduceMotion.
- Desktop menu: add "Live wallpaper: off/<style>" row after Wallpaper in Style submenu + right-click; cycling wallpaper keeps live state; keymap unchanged.
- Acceptance criteria A1-A10 (source selection, immediate apply, persistence/config, theme sync, photo edges never exposed, pause/resume no jump, menus/toasts, static regression/no banding, no permissions/system wallpaper changes for in-shell path, legibility).

### D — Android 17 Bridge path (done)
- Desk overlays on A17 are created on the shell-owned virtual display (PUBLIC|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|SHOULD_SHOW_SYSTEM_DECORATIONS|TRUSTED, optional setHomeSupported(true) reflection; no refresh rate request). SurfaceView surface is locally composited by SurfaceFlinger into virtual display layer stack -> Bridge surface -> monitor.
- AOSP per-display wallpaper works if display usable (hasAccess + isHomeSupportedOnDisplay) and WallpaperInfo.supportsMultipleDisplays; emulator scrcpy display 3 shows ImageWallpaper + per-display engine. But WMS hides wallpaper tokens unless a wallpaper target exists (FLAG_SHOW_WALLPAPER / freeform root / visible home/launcher). Desk overlays lack FLAG_SHOW_WALLPAPER; no home launched on virtual display. Stock desktop-mode config also gates live wallpapers off.
- No TextureView/MediaPlayer/ImageReader/EGL/own WallpaperService in repo; Bridge SurfaceView + Canvas/Bitmap/Compose only. Phone panel off (Prefs.panelOff) is display 0 only; display on/off state not tracked by DeskService; monitor DPMS off without geometry change produces no reaction.
- Native-wallpaper-behind-desk is high-risk/unverified on HyperOS 3/4; not v1.

### E — renderer architecture (done)
- Pure core in new pkg dev.omadesk.wallpaper: LiveStyle/WallpaperPalette/WallpaperSpec/ThemeFrame/CropRect/Box/WallpaperScenes (Drift/Sheen/Grid/Photo drift; legacy t=0), WallpaperCoverage, WallpaperPlayback, PhaseClock.
- Canvas painter LiveWallpaperRenderer: low-res scratch <=~640px, cached masks/paints, 30fps, grid dots quantized buckets, async bounded photo decode, scrim.
- Hosts: StageWallpaperView (full-screen non-touchable overlay added before StageView; clips window rects; pauses hidden/display off/covered/helper offline/reduceMotion/live off; PhaseClock accumulated phase; Handler 33ms only while animating) and OmadeskWallpaperService Engine (worker HandlerThread, lockCanvas/unlockCanvasAndPost, visibility/surface lifecycle, optional onComputeColors; manifest BIND_WALLPAPER + XML supportsMultipleDisplays=true).
- No video/MediaPlayer deps; no third-party live wallpaper embedding.

### F — emulator testability (done)
- Only emulator-5556 (Android 16 API36 sdk_gphone64_x86_64 userdebug, software GPU, root adb; no physical phone, no API37 image). Display 0 1080x2400; scrcpy virtual display 3 1920x1080@180 with ImageWallpaper already attached; currently top task GMS sign-in (need Home for visual tests).
- No live WallpaperService installed by default; picker installed (com.android.wallpaper.livepicker). Set via `am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER -n com.android.wallpaper.livepicker/.LiveWallpaperChange --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT 'dev.omadesk/<svc>'`, user taps Set wallpaper. Test-only shell reflection can set component/clearWallpaper. Display 3 screenshot via SF display token (`screencap -d 3` invalid).
- Cannot verify HyperOS picker/physical monitor/API37/jank locally.

### Gemini research (chat, 2026-12-23)
- Confirms stock AOSP Android 16/17 desktop mode disables third-party live wallpapers on external displays (`config_isLiveWallpaperSupportedInDesktopExperience=false`, fallback static/gradient wallpaper); per-display engines gated; FLAG_SHOW_WALLPAPER on accessibility overlay fragile/blocked and VirtualDisplay not reliable; setWallpaperComponent signature-only; system picker only clean route.
- Recommends shared WallpaperRenderer core + OmadeskWallpaperService for phone home/lockscreen (BIND_WALLPAPER, supportsMultipleDisplays=true) + direct StageView rendering for desktop (both A16/A17). Rejects system wallpaper behind overlay; also engine instances per surface/preview independent; lifecycle/visibility; setOffsetNotificationsEnabled(false); pause when covered/off; verify OEM edge cases.
- User instruction: for tool-using Gemini research, use Task surface (`tools.gemini.task`), not Chat.

## Agile sprint plan (user: no waterfall; swarm)
- Sprint 1 (in progress): pure model + tests (E-live), renderer + StageWallpaperView + Decor wiring (R-render), Prefs/Config/UI/menu (U-ui). Deliver working desktop live wallpaper.
- Sprint 2: OmadeskWallpaperService + manifest/XML/resources + Settings phone picker row; emulator picker verification + service lifecycle tests.
- Sprint 3: adversarial QA/reviews, fixes, docs/CHANGELOG/skills, full JVM + emulator visual/behavior verification.
- Agents currently editing: E-live (ses_d5e2c438fffe6OsZmyKYCjxEhi), R-render (ses_d5e1c3cadffeXVFQZr1t4rQryR), U-ui (ses_d5e1c3ca4ffeyoVjhuQoVQNcDE). B/H research still pending/returning.

### B — AOSP multi-display wallpaper internals (done)
- Per-display WallpaperService.Engine exists (WallpaperManagerService.DisplayConnector since Android 10), only system-selected wallpaper; gated by display.hasAccess + isHomeSupportedOnDisplay (PUBLIC/TRUSTED/SHOULD_SHOW_SYSTEM_DECORATIONS or home-supported). Multi-display live requires WallpaperInfo.supportsMultipleDisplays=true.
- Android 16 QPR1+/17 desktop-experience gate: live wallpapers disabled on connected displays by default (`config_isLiveWallpaperSupportedInDesktopExperience=false`, fallback GradientColorWallpaper); OEM override possible; debug prop persist.wm.debug.desktop_support_live_wallpaper (not user API). HyperOS unverified.
- Freeform root can act as wallpaper target; otherwise visible window FLAG_SHOW_WALLPAPER needed; source shows TYPE_ACCESSIBILITY_OVERLAY is eligible (no type filter) and translucent format + no touch forwarding needed, but device-unverified. Freeform exception could show wallpaper automatically in desktop mode.
- No public per-display wallpaper selection; ACTION_CHANGE_LIVE_WALLPAPER changes user's global home/lock wallpaper after picker confirmation; picker preview can attach to its own display. Shell (uid 2000) has SET_WALLPAPER_COMPONENT on emulator but lacks BIND_WALLPAPER; hidden setter is global; cmd wallpaper only dim commands. No public API to mirror another live wallpaper engine surface (IWallpaperEngine.mirrorSurfaceControl hidden/privileged).
- WallpaperService lifecycle: BIND_WALLPAPER signature|privileged permission required on service; metadata XML; per-display/displayContext density; multiple engines simultaneous (preview + active); stop timers on onVisibilityChanged(false)/surface destroyed; targetSdk 35 disables AOD draw wake lock; lockHardwareCanvas default throws on engines unless supported; GET_WALLPAPER_INFO package visibility via <queries> action WallpaperService needed on Android 14+.
- Recommendation: option (b) — own WallpaperService phone host + shared renderer in Omadesk overlay desktop; optional system-wallpaper mode only where diagnostics confirm native engine; never mirror/capture.
- Action item: consider adding <queries><intent><action android:name="android.service.wallpaper.WallpaperService"/></intent></queries> to manifest for getWallpaperInfo visibility on Android 14+. (Check S-native implementation; orchestrator to add if missing.)
- Gemini Task design-review job `gj_bcfa465fef2a4bfeb152` queued (surface task; collect once, approve if requires_action).

### H — adversarial review (done)
- Verified per-display WPMS engines + A17 desktop live-wallpaper gate; arbitrary/third-party live wallpapers on monitor cannot be promised.
- AOSP does not strip FLAG_SHOW_WALLPAPER on TYPE_ACCESSIBILITY_OVERLAY; touch forwarding must be disabled (setWallpaperTouchEventsEnabled(false)) if ever used; still needs display engine and hits A17 gate. Not v1.
- Activity route rejected. Do not use hidden setWallpaperComponent, don't set supportsAmbientMode=true, no FGS needed; add `<queries>` action WallpaperService for getWallpaperInfo on API34+.
- Own service hazards: many concurrent engines; per-engine thread/state; stop/join before onSurfaceDestroyed returns; first draw should be fast (<500ms transition wait); doDetachEngine toggles visibility of other engines; crash reset (10s reconnect, 2 deaths revert); same process as Desk; directBoot fallback; picker confirmation only.
- MIUI risk: third-party report scrcpy virtual display corrupts com.miui.miwallpaper crop hint until force-stop; don't force-stop miwallpaper. Test on device.
- Final recommendation matches ours: in-shell desktop renderer + optional separately labelled own phone WallpaperService.

## Sprint 1 status
- U-ui finished edits (Prefs/Config/ConfigStore/ConfigTest/SettingsScreen/DeskMenus), waiting on E model to compile.
- R-render, S-native working on renderer/host/service.
- E-live nudged to land model files first (other agents blocked on LiveStyle).

## Sprint 1 coding progress
- E-live DONE: pure core + 4 test files, 78 tests; full suite 351 tests, 0 failures (23 classes). Exact API as contracted; LiveStyle exact lowercase parse; palette lerp half-up; PhaseClock no cap; Drift t=0 bit-equal legacy; photo drift screen pan +/-0.012w/0.010h; coverage exact union.
- U-ui DONE sprint 1 + sprint 2 phone row: Prefs/Config/ConfigStore/ConfigTest; Settings Look explicit Theme/Your photo tiles, live toggle, 3 Canvas style tiles (horizontal scroll), photo-drift + paused notes, Phone home screen status + "Use on phone…" ACTION_CHANGE_LIVE_WALLPAPER (chooser fallback/toast); DeskMenus Style + right-click live rows/toasts. Build passes (compile+assemble); ConfigTest 14/14; earlier 6 wallpaper test failures fixed by E.
- R-render: LiveWallpaperRenderer + StageWallpaperView + Decor integration compiled/assembled; self-reviewing.
- S-native: OmadeskWallpaperService (per-engine HandlerThread, lockHardwareCanvas fallback lockCanvas, surfaceLock guards, visibility/preview, prefs listener strong ref, onConfigurationChanged, supportsMultipleDisplays=false), xml/thumb/strings/manifest service+queries; compiling.
- Next immediate: full build/test ourselves, then emulator Sprint 1 QA (setup display 3 home/empty workspace; prefs toggles; pixel-diff screenshots; static diff0; reduceMotion diff0; photo drift; Settings UI; logcat/tasks/rotation), then Sprint 2 picker/attach QA, then fresh QA subagents + fixes + docs.

## Sprint 1+2 emulator QA (orchestrator, 2026-12-23 ~15:05-15:20 local)
- Build: 351 JVM tests across 23 classes, 0 failures; debug x86_64 APK built/installed on emulator-5556.
- Service discovery: `cmd package query-services -a android.service.wallpaper.WallpaperService` lists `dev.omadesk.wallpaper.OmadeskWallpaperService`, exported=true permission BIND_WALLPAPER; manifest `<queries>` present.
- Desktop (scrcpy display 3, 1920x1080@180, SecondaryDisplayLauncher home; GMS sign-in force-stopped to reveal empty desktop): two `Omadesk frame` overlays on display 3 (StageWallpaperView + StageView) with full-size translucent accessibility overlay attrs.
- Prefs-driven cases (restart each):
  - live off/static, light dynamic: frame diff 0 changed pixels (static regression baseline good).
  - live Drift: ~1.58M px changed/1.3s max diff 8 mean ~1.99; live Sheen (correct string XML): 386,951 px changed max16 mean0.84; live Grid dark Tokyo Night: 14,749 px changed max215 mean0.04 (dots crisp, glows intact); live Drift dark: 1.60M px changed.
  - Reduce motion + Drift: diff 0; photo pattern live: 559,039 px changed max213 mean11.68 (photo drift works); photo pattern reduceMotion: diff 0.
  - Dark theme Tokyo Night + Grid screenshot visually verified (`/tmp/opencode/lw-style-grid-a.png`), Sheen (`lw-style-sheen-a.png`), Drift (`lw-style-drift-a.png`).
- Settings UI emulator (MainActivity display 0): Look card shows Theme/Your photo explicit tiles, Live wallpaper toggle, expanded 3 style tiles + description, Phone home screen status/Use on phone button; toggling Live in UI immediately writes prefs and animates desktop; tapping Sheen writes liveStyle=sheen; Reduce motion detail updated. Observed minor UI polish: style Grid tile clipped at right edge (horizontal scroll), Phone wallpaper status text truncated (`Phone wallpaper: Omadesk · S…`) in row with button.
- System WallpaperService: launched `CHANGE_LIVE_WALLPAPER` picker preview (`com.android.wallpaper.livepicker/.LiveWallpaperChange`) with component extra; preview shows label/description/thumbnail UI and wallpaper preview after transition (~3s; initial black during picker animation), then Set wallpaper dialog -> Home screen option; `dumpsys wallpaper` now component OmadeskWallpaperService with engine ONLY mDisplayId=0 (supportsMultipleDisplays=false) and display 3 still ImageWallpaper. Home screen screenshot shows light gradient wallpaper and 1.4s frame diff 1.09M px (animates). Settings phone status shows green "Phone wallpaper: Omadesk · S…" and button launches picker. No FATAL/ANR/log errors.
- Note: emulator system wallpaper still Omadesk at time of writing; cleanup plan: uninstall/reinstall or clearWallpaper helper, restore prefs backup `/tmp/opencode/lw-prefs-backup.xml`, remove test photo.
- QA sprint starting: fresh subagents QA-code, QA-platform, QA-ux, QA-perf (read-only audits).

## QA sprint roster (fresh adversarial agents)
- QA-code: correctness/threading/lifecycle code review.
- QA-platform: Android platform/security/WallpaperService/Android 17 Bridge review.
- QA-ux: UX/visual/copy/docs acceptance review (screenshots).
- QA-perf: performance/memory/renderer edge cases/test adequacy review.

## QA sprint results & fixes (2026-12-23 ~15:23-15:55)
- Fresh QA agents (QA-code, QA-platform, QA-ux, QA-perf) reported; all findings triaged/fixed:
  - Decoupled phone `OmadeskWallpaperService` from desktop toggle/reduce-motion: always `live=true, reduceMotion=false`; always uses selected style/theme/photo; reports `WallpaperColors` (light->HINT_SUPPORTS_DARK_TEXT, dark->HINT_SUPPORTS_DARK_THEME) and notifies on palette change; Settings Style row visible when phone wallpaper ours; status suffix always style; copy/docs updated; phone live verified animating on Home with desktop `liveWallpaper=false` + `reduceMotion=true` (307k px changed/1.5s, max15 mean2.99).
  - Settings Look polish: equal-width Theme/Your photo tiles (`photoSelected` requires existing photo, empty placeholder "No photo"), equal-width 3 style tiles in one row, clipped previews (clipToBounds), dots-only faint Grid preview, lower Sheen preview alpha, phone status 7dp C.ok/C.dim indicator + C.text/C.dim full-width label, helper+button row, paused desktop wording, menu label `paused (Reduce motion)`, Settings SharedPreferences listener sync, picker launch catches Exception. Fresh screenshot `/tmp/opencode/ui-look-c.png` and decoupled `/tmp/opencode/ui-decoupled-settings.png` verified.
  - Android 17 Bridge pause: StageWallpaperView observes desk display + `desk.captureId` monitor display, both must be STATE_ON (removed STATE_ON_SUSPEND).
  - WallpaperService pacing/lifecycle: resume duplicate-frame fixed (advance(now,true) once animating), fixed-deadline schedule (nextFrameAtMs, skip missed frames), stopFrames clears PhaseClock anchor, null lockCanvas marks surface invalid, failed draw stops loop, debounce prefs reload 50ms, density refresh recreates renderer, hidden/no-surface paths defer setSpec/photo decode, decode failure recycles old photo + notifies host.
  - Renderer: float Matrix crop (subpixel pan), ImageDecoder EXIF + target-aware sampling + BitmapFactory fallback, retains old photo during decode, pre-decode generation check, clearPhoto() reuse across live toggles, lazy 12-bucket grid + hoisted phase math + free cache when non-grid/photo, scratch skipped in photo mode.
  - Decor: single FrameLayout accessibility-overlay window containing StageWallpaperView under StageView as children (structural z-order, one window buffer, static mode no extra layer; verified 1 Omadesk frame window on display 3, desktop Sheen animates 835k px/1.4s); addView failure cleanup; Wallpaper.render temp recycle; StageView dead showWallpaper/drawWallpaper removed.
  - Monotonic `Prefs.wallpaperRevision` bumped by MainActivity/ConfigStore (photo write before pref updates), included in StageWallpaperView/Service spec keys + service listener; ConfigStore import writes photo before wallpaper prefs.
  - Model follow-up (E-live): primitive PhaseClock anchor; photoCrop extreme precision + strict margins; dead Palette.lerp removed; Drift bounds/1120s period; randomized coverage 300 cases + 100-window test. Full suite 351 tests 23 classes 0 fail.
  - Build verification: `testDebugUnitTest + assembleDebug + assembleRelease -PomadeskAbis=x86_64` and `assembleRelease` (default arm64) BUILD SUCCESSFUL; release merged manifest contains `<queries>` action WallpaperService + `OmadeskWallpaperService` exported permission BIND_WALLPAPER; release APK only arm64-v8a libs.
  - Phone Home legibility: fresh `/tmp/opencode/decoupled-home-c.png` / `lw2-home-b.png` shows dark launcher date/app labels and dark status icons on light Dynamic wallpaper after onComputeColors; Home wallpaper active only mDisplayId=0 (`supportsMultipleDisplays=false`), still verified; preview after fresh build works.
  - Emulator state: wallpaper currently set Omadesk on display0 (after force-stop reset then re-set for decoupling test); app data prefs liveWallpaper=false/reduceMotion=true/liveStyle=sheen/autoTouchpad=false (test state) — cleanup pending: uninstall/reinstall resets wallpaper/prefs, restore `/tmp/opencode/lw-prefs-backup.xml`, remove test photo, restore 1080x2400/a11y/helper baseline.
- Delta QA agents spawned after fixes: QA-delta1 (platform/renderer fixes) `ses_d5de4667bffejM651h7nhK34lF`, QA-delta2 (UX/docs fixes) `ses_d5de46677ffesziD0UtL2EFPPD`.

## Delta QA notes
- Historical research above (two StageWallpaperView/StageView accessibility overlay windows, supportsMultipleDisplays=true earlier idea) is superseded by the final single-overlay-window FrameLayout implementation and `supportsMultipleDisplays="false"`.
- QA-delta2: verified decoupled phone service, Look layout/contrast/state, docs consistency; fixed stale device-testing single-window line and added TalkBack semantics (role RadioButton, selected, onClick labels) to Theme/Your photo/style tiles.

## Final delta QA & closure (2026-12-23 16:15 local)
- QA-delta1 found 2 medium + 1 low: fixed `WallpaperPalette.supportsDarkText()` weighted RGB luminance /255 threshold (pure helper + 2 tests in WallpaperModelTest; service uses it) — live-verified dark Tokyo Night + Grid Home screen shows white launcher date/app labels and grid dots (`/tmp/opencode/dark-home2.png`); added ON_RESUME `resumeTick` lifecycle observer to Settings phone wallpaper status refresh + label "Phone wallpaper: static" for static system wallpaper; scoped CHANGELOG Reduce-motion parity claim (Grid keeps faint base dots by design). QA-delta2 stale single-window device-testing doc line fixed and Look tiles got TalkBack semantics (Role.RadioButton, selected, onClick labels, contentDescription).
- Final build after all edits: `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease -PomadeskAbis=x86_64` + `:app:assembleRelease` (arm64 default) BUILD SUCCESSFUL; **353 JVM tests across 23 classes, 0 failures/errors**; release merged manifest has `<queries>` action WallpaperService + `OmadeskWallpaperService` exported permission BIND_WALLPAPER; release APK only arm64-v8a libs; debug x86_64 APK 16:11, release arm64 APK 16:12.
- Live verification summary (emulator API36, software GPU): desktop single overlay window + Drift/Sheen/Grid/Photo drift animate; static live-off diff 0; reduceMotion live diff 0; Settings polished UI screenshots; phone Omadesk Live Wallpaper picker preview/Set/Home attaches only display 0 (supportsMultipleDisplays=false), dark labels via onComputeColors on light and dark themes; phone animation independent of desktop liveWallpaper=false + reduceMotion=true (307k px changed/1.5s); no FATAL/ANR. Not verifiable locally: physical HyperOS 3/4 pickers/real external monitor, API37 Bridge runtime, real-device jank (SwiftShader only).
- Emulator cleaned to baseline: final debug APK installed 16:13, system wallpaper reset to ImageWallpaper on all displays (uninstall/reinstall), original prefs backup restored (`autoTouchpad=true`, no live keys), wm 1080x2400@420, DeskService a11y enabled/bound, helper ping ok, one Omadesk frame window on display3, SecondaryDisplayLauncher Home (GMS sign-in force-stopped), logcat clean.
- Commit: feat commit after `f6f8341` on main (live wallpaper shared renderer + desktop host + native phone WallpaperService + Settings/menu/config/docs/tests).
