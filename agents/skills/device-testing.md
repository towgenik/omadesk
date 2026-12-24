# Device & Emulator Testing

Unit tests cover pure Kotlin logic (`LayoutEngine`, `BarLayout`, `Rules`, `Config`, `Keymap`, `AdbSupport`, `TouchpadOrientation`, `DisplayMask`, `TouchpadMath`, `TouchpadDefaults`, `Ansi65Layout`/`KeyboardGeometry`, `GamepadMath`, `GamepadTrackpad`, `HapticsPolicy`, `MotionControls`, `GamepadHid`, `Themes`, `WallpaperModel`/`WallpaperScenes`/`WallpaperPlayback`/`WallpaperCoverage`). Desktop rendering, key routing, and `ShellServer` behavior are verified on a device or emulator with a `scrcpy` virtual display. Touchpad/keyboard/gamepad overhaul QA in this workspace was emulator verification on the x86_64 AVD; label it as emulator evidence, not real-device verification.

## Build for Emulator (`x86_64`)

Release/CI builds ship `arm64-v8a` only. Override the ABI for x86_64 emulators:

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug -PomadeskAbis=x86_64
```

## Virtual External Display (`scrcpy`)

```bash
~/Android/Sdk/emulator/emulator -avd <avd_name> -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &
adb wait-for-device
ANDROID_SERIAL=emulator-5556 scripts/start-helper.sh
scrcpy -s emulator-5556 --new-display=1920x1080/180 --no-audio -N --no-cleanup &

# Capture the scrcpy display:
adb shell dumpsys SurfaceFlinger --display-id
adb shell screencap -d <display_id> -p /sdcard/desk.png && adb pull /sdcard/desk.png
```

On the phone, prefer raw `adb exec-out screencap -p` for layout checks. **Warning:** `uiautomator dump` on HyperOS temporarily unbinds/rebinds accessibility services (`DeskService`), which recreates Desk overlays/TouchpadActivity and re-adopts/reorders desktop tasks; avoid it during rotation/window tests (if unavoidable, wait several seconds for Desk to stabilize before baseline).

## Touchpad Rotation Isolation (HyperOS phone)

Required invariant: switching the touchpad portrait↔landscape (rotate button, startup orientation, Game auto-rotate, or AUTO physical rotation) must keep display 0 at its locked rotation and must not change orientation, bounds, mode, configuration, or visible layout of apps on the external desktop display.

```bash
export ANDROID_SERIAL=af3c5db2
# After installing a new APK, restart the helper so ShellServer gains new commands (sanitize etc.):
scripts/start-helper.sh
# Rebuild/install; then run the screenshot-only verifier (no uiautomator):
/tmp/opencode/verify-rotation.sh --pkg com.miui.calculator --manual-droiddeck \
  --settle 2 --stabilize 4 --screenshot-threshold 20 --cleanup-created
```

Manual checks:
- `scripts/od tasks 10` bounds/modes must be identical before/after rotation and Game entry/exit.
- `dumpsys display` display 0 stays `ROTATION_0`; logcat must show no new `MiuiFreeformModeController: onDisplayChange fromRotation` or `adjustBoundsForDisplayChange` lines.
- The touchpad UI rotates logically inside the portrait window. The old rotation-button visual coordinates (`(885,213)` portrait, `(1125,2323)` landscape on the 1200×2608 phone) are stale after the chrome overhaul (dropdown, icon nav buttons, larger mouse buttons): re-measure centers with raw `screencap` + Pillow before scripting taps, and use a ~120ms press (`input -d 0 swipe x y x y 120`) for in-app controls like the deck dropdown/Game.
- `scripts/od gamepad_status` returns `ok stopped` when inactive and `ok ok:<device>` while active. Back from Game must leave landscape KB and `stopped`.
- Freeform migration: a bare `am start --display 10 -n <pkg>/<activity>` is adopted by Desk; logcat/helper log shows `sanitize` mode1→mode6 and `dumpsys activity service SystemUIService WMShell` reports `freeform task num : 0`. This mode-1 step can make `LaunchParamsPersister` remember `windowingMode=1` for that component (later bare launches start fullscreen/untracked; Desk explicit mode-6 launches are unaffected).
- Guard recovery: forcing a task to phone-aspect bounds (e.g. `scripts/od resize <id> 31 144 1231 2064`) should be restored to its intended bounds within ~0.5–2s (`desk guard: watchdog restored <id>:RESIZE`).

## Touchpad/Keyboard/Gamepad Overhaul (emulator checks)

Use emulator visual/input evidence for these (not real-device claims). Enable camera-cutout emulation on the AVD when checking full-bleed PAD and mask-aware chrome:

```bash
adb shell cmd overlay enable-exclusive --category com.android.internal.display.cutout.emulation.hole
```

Checks:
- **Full-bleed PAD:** PAD surface draws edge-to-edge under the cutout/rounded corners and behind overlay chrome; status/HUD/mouse dock and other chrome stay inside mask-safe padding (no status-bar/gesture band); no PAD help text on success (errors only).
- **Chrome:** portrait and landscape each use one deck dropdown (landscape includes KB; portrait excludes KB); landscape Left/Mid/Right mouse buttons are larger, Back/Home/Overview are icon buttons (triangle/circle/rounded square) in both orientations, portrait Kb stays text.
- **Keyboard popups:** no reserved top band/gap; popups overlap the top-bar area if needed, clamp inside the stage/top-bar area, never cover the pressed key, and top-bar buttons still receive taps.
- **Gamepad controls:** middle trackpad is top-center between the shoulders (x .585s..w-.585s, y .04-.375s) with a clean dot-grid and no text/pill; a single centered control row directly beneath it (y .40-.50s) carries `L3 · ← KB · SET · Select · Guide/Home · Start · R3` (widths .09/.14/.115/.09/.09/.09/.09s, gap .028s, total .873s); analog trackpads are equal `.48s × .39s` rounded rects centered on the replaced stick (518×421 at 1080p; old left 365×292 / right 312×250); play circles r=.215s (D-pad diameter 464px vs old 378px); no canvas Dim/preset pills, no SYS telemetry/PAD text. Center trackpad: 1-finger move (accel), tap=left click, double-tap-drag with lift grace, 2-finger scroll 14dp steps (natural/inertia), 2-finger tap=right click, no click after scroll; Right stick mode; Center trackpad off hides bay completely/no pointer motion; bay is just a clean dot-grid trackpad with no on-pad PAD button/pill/text (`gamepadPadButton` remains only as ignored legacy config key; not in Settings/tuning UI); Analog as trackpad (Off/Left/Right/Both, `gamepadAnalogTrackpad` default 0) turns the selected analog stick area into an actual rectangular Steam Deck-style trackpad surface with gestures, not a shoulder remap and not analog-to-mouse; no analog HID for that stick region.
- **Haptics split:** toggling Button haptics off keeps Game rumble working; toggling Game rumble off stops an active rumble; both off works. Settings changes refresh on Game resume; touching a blacked-out gamepad wakes without emitting input.
- **Geometry:** D-pad centered/symmetric with vector arrows and hit matching visual; analog stick cap stays in well, reaches rim at full deflection, deadzone/rim draw order correct; L2/R2 fill top→bottom, 25/75% ticks, 50% label contrast. Unit evidence: `GamepadMathTest`, `GamepadTrackpadTest`, `HapticsPolicyTest`, `LandscapeKeyboardTest`, `MotionControlsTest`, `ConfigTest`.
- **Motion controls (gyro aim + tilt steer):** default off (`gamepadGyroAim=false`, `gamepadTiltSteer=false`); Settings → Phone as touchpad → Gamepad → **Motion controls** and tuning overlay **Motion controls** expose Gyro Aim/Invert Gyro Y/Tilt Steer/Recenter Tilt chips and Gyro sensitivity (20–300%), Tilt sensitivity (20–300%), Tilt deadzone (1–20°). Config export/import round-trips the six additive keys with clamping. Emulator AVD has Goldfish gyroscope + accelerometer (100 Hz max, one-shot `adb emu sensor set`; a host loop is only a smoke check, JVM tests are primary coverage):
  ```bash
  adb emu sensor status
  adb emu sensor get gyroscope; adb emu sensor get acceleration
  adb emu sensor set gyroscope -1:0:0   # right turn for contentTurns=1 (use +1:0:0 for turns=3)
  adb emu sensor set acceleration 9.81:0:0   # upright neutral tilt for contentTurns=1 (-9.81:0:0 for turns=3)
  adb emu sensor set acceleration 9.22:3.36:0 # +20° right tilt for turns=1 (-9.22:-3.36:0 for turns=3)
  adb shell dumpsys sensorservice | grep -i -A2 -E "gyroscope|accelerometer"  # active-count 0 outside Game, 1 while Game live with HID ready
  adb shell getevent -l   # observe Omadesk virtual pad ABS_X/Y/RX/RY move from motion only
  ```
  Inject right-turn gyro `-1:0:0` at contentTurns=1 and `+1:0:0` at contentTurns=3: both must increase ABS_RX (gyro right aim); pitch gyro `0:1:0` shifts ABS_RY (invertible via Invert Gyro Y); pure twist `0:0:1` gives no aim. Tilt neutral `9.81:0:0` (t=1) then `9.22:3.36:0` (t=1) must increase ABS_X (steer right); flat `0:0:9.81` decays tilt to zero and does not recalibrate; Recenter Tilt / leaving+re-entering Game re-captures neutral from the current hold. With auto-rotate ON, injected acceleration also feeds `OrientationEventListener` and may flip `contentTurns` mid-test; turn auto-rotate off for tilt injection or expect a recenter on flip. Verify sensors unregister (active-count 0) after pause/home, leaving Game, opening SET tuning overlay, OLED blackout, hardware-pad pause, helper disconnect, and destroy; zero motion must be emitted on those transitions (no stuck stick), and a 300 ms stalled stream resets motion via watchdog. Missing/failed sensors must not crash (toggles simply have no effect). Remember helper/HID must be running (`scripts/od gamepad_status` -> `ok ok:<device>`) for sensors to register.

### Display mask QA (cutout + rounded corners)

Pure-JVM coverage: `DisplayMaskTest` pins the SVG reference (1200×2608, corner R=138, punch-hole (600,55) r=28) at turns 0..3, window→stage mapping, corner clearance `R·(1−1/√2)`, narrow top-center hole skipping/top gap, `isSideCenterHole`/`contentEdgeInsets` (turns 0/1/3 corner-clearance only all four sides with NO hole-side strip; turns 2 bottom=83+gap; wide notch top=126+gap; tall top+bottom; corner punch left/right=136+gap; side-center range/edge boundaries and degenerate inputs), `edgeInsets` and `gamepadInsets` helper values (turns 1 `(104,0,24,0)`, turns 3 `(24,0,104,0)`, no-hole `(24,0,24,0)`; helper kept for tests but not called by Activity), scaling and degenerate inputs. `GamepadMathTest.zeroInsetFullScreenGamepadClearsRoundedCornersWithOriginalPositions` verifies 2608×1200 zero-inset full-edge gamepad: `s=1200`, wing centers at original `.25s/.72s` positions (leftPri 300,738 r258; leftSec 864,900; right mirrors), shoulder rects `outerL 66..378/48..246`, `innerL 408..666/48..234` (right mirrored; swap roles unchanged) with all shoulder corners ≥15 px inside R=138 arcs, local hole overlap over the original left trackpad/stick well, and all bounds/overlaps across presets/swap/analog. `LandscapeKeyboardTest` pins popup horizontal clamp and full-width keyboard deck/topbar/key/popup clearance at corner-only root insets (all rows aligned from deck left, hole overlays only Caps/Tab corner graphics while labels stay clear, key corners inside rounded corners). Total JVM suite at this revision: 272 tests, 0 failures (DisplayMaskTest 14, GamepadMathTest 28, LandscapeKeyboardTest 12).

Exact SVG mask on emulator (DEBUG build only):
```bash
# Use exact user canvas; density stays 420 so dp math matches the phone (2.625).
adb -s emulator-5556 shell wm size 1200x2608
# singleTask activity: --ez qaMask true applies live via onNewIntent; persists across recreate.
adb -s emulator-5556 shell am start -n dev.omadesk/.TouchpadActivity --ez qaMask true
# Release builds ignore the extra; to turn off:
adb -s emulator-5556 shell am start -n dev.omadesk/.TouchpadActivity --ez qaMask false
```
With `qaMask=true` the app ignores real insets and renders `DisplayMask.reference(windowW, windowH, stageTurns)`; verify via raw `screencap` (no global hole-side strip anywhere):
- **Portrait:** root fills full screen; top bar keeps corner-safe padding (~48 px) with workspace pills left of hole gap [551..649] and right tools after the gap; decks stretch edge-to-edge x=0..1200 between top and bottom bars; bottom nav bar spans full width with rounded-corner clips at both bottom corners R138 matching the display arc; PAD full-bleed through corners/hole; Keys/Media/123 decks and tuning card clear hole/corners.
- **Landscape (both sides, hole moves left/right):** root padding is zero; top bar has corner-safe padding (~48 px left/right/top) so buttons stay clear of the rounded corners, while decks stretch edge-to-edge x=0..2608/y=195..1200 with bottom corners clipped by a circular arc matching the display corner radius R138 (`CornerClip` on left deck bottom-left and side pad bottom-right; top corners of decks are below the corner band). Gamepad full-edge original positions, `s=1200`: outer shoulders x66..378 y48..246 (R) / x2230..2542 (L), inner x408..666 y48..234 / x1942..2200, wing centers leftPri (300,738) r258, rightPri (2308,738), leftSec (864,900), rightSec (1744,900), bay x702..1906 y48..450, control row y480..600 centered. Left analog trackpad (Both/Left on XBOX or Dual-stick) rect x12..588 y504..972 (right mirrored x2020..2596); the punch-hole at (55,600) r28 (turns 1) or (2553,600) (turns 3) is punched out in background color over the trackpad well/dots/border (no accent/well/dots inside the disc); the punch-hole is graphic-only and touch still works across it, so touches/drags starting inside the hole drive the trackpad/stick underneath (verify via getevent). Off stick well (leftPri) is visually notched where the hole grazes it (~5 px overlap), no shift of any control. Keyboard/decks start at x48 and every keyboard row spans the full deck width x48..~1770 with NO row shift or gap around the hole: Caps key starts at x48 (stage), the hole (55,600,r28) overlays only its top-left corner graphics (and Tab's bottom corner), labels stay clear, and the full key hit boxes (including the hole area) remain tappable. Background stays full width; turns 3 hole is over the PAD side. Bottom Ctrl key and top-left keys stay inside R=138 corners; first Caps key popup stays above the key and inside safe bounds; deck dropdown/top bar clear corners.
- **Upside-down portrait (turns 2):** bottom-center hole still gets bottom inset 83+8dp; bottom bar lifted above hole; PAD full-bleed.
- **Other cutouts:** wide top notch -> top=126+8dp; tall top+bottom -> both; corner punch -> left/right=136+8dp; tuning overlay uses `edgeInsets` (so it also respects wide notch/corner punch), gamepad still zero fullscreen insets + local punch.
- **PAD** stays full-bleed through corners/hole. Flip `qaMask=false` to compare against real inset-derived mask.

Real cutout + rounded-corner code paths on AVD (emulator-5556, 1080×2400 default): stock cutout RROs exist (`hole`, `waterfall`, `tall`, `corner`; `double`/`emu01` no-op on this display) and `pixel_7_pro` sets `getRoundedCorner()` (50/49 px) unlike default (`mRoundedCorners radius=0`, no corner RRO exists; custom RRO is signature-blocked). `wm size` overrides scale cutouts by physical panel ratio (hole 136 -> 148 at 1200×2608, -> 61 at 2400×1080); landscape rotation of display 0 is blocked by the activity's `screenOrientation="locked"`, so use in-app rotate for logical landscape or `wm size 2400x1080`.
```bash
adb -s emulator-5556 shell cmd overlay enable com.android.internal.display.cutout.emulation.hole      # top-left corner square cutout
adb -s emulator-5556 shell cmd overlay enable com.android.internal.display.cutout.emulation.waterfall # wide top-center notch (not narrow -> real top span)
adb -s emulator-5556 shell cmd overlay enable com.android.internal.display.cutout.emulation.tall
adb -s emulator-5556 shell cmd overlay enable com.android.internal.display.cutout.emulation.corner
adb -s emulator-5556 shell cmd overlay enable com.android.internal.emulation.pixel_7_pro             # getRoundedCorner() path
adb -s emulator-5556 shell dumpsys window displays | grep -E 'mDisplayCutout=|mRoundedCorners='
adb -s emulator-5556 exec-out screencap -p > /tmp/opencode/mask-shot.png
# Restore:
adb -s emulator-5556 shell wm size reset
adb -s emulator-5556 shell cmd overlay disable com.android.internal.display.cutout.emulation.hole
adb -s emulator-5556 shell cmd overlay disable com.android.internal.display.cutout.emulation.waterfall
adb -s emulator-5556 shell cmd overlay disable com.android.internal.display.cutout.emulation.tall
adb -s emulator-5556 shell cmd overlay disable com.android.internal.display.cutout.emulation.corner
adb -s emulator-5556 shell cmd overlay disable com.android.internal.emulation.pixel_7_pro
adb -s emulator-5556 shell am start -n dev.omadesk/.TouchpadActivity --ez qaMask false
```
Overlay state persists across reboots until disabled. Expected with real hole overlay (top-left 136×136 at 1080×2400): falls back to corner radius 124.2, treats square cutout as circle, `contentEdgeInsets` gives root chrome (and tuning overlay via `edgeInsets`) a left inset of 136+8dp (~157 px) since it's a corner punch (not side-center), no top band; gamepad keeps zero fullscreen insets and locally punches the corner hole while touches across/inside the hole still drive controls (graphic-only cutout); waterfall (252×126) uses top inset 126+8dp and is not narrow; pixel_7_pro exercises reported corner radius. Also verify screenshot overlay of the exact SVG arcs/hole against app pixels for all decks (no non-background control pixels inside hole/outside corners).

## Live Wallpaper (desktop + phone `WallpaperService`)

JVM coverage: `WallpaperModelTest` (styles/palette/spec), `WallpaperScenesTest` (legacy identity, Drift t=0==legacy, Sheen no flash at 0/9/24 s, Grid range/formula, Photo drift containment/aspect across aspect ratios), `WallpaperPlaybackTest` (gate matrix, PhaseClock pause/resume continuity/no cap/backwards), `WallpaperCoverageTest` (exact union coverage), `ConfigTest` (`liveWallpaper`/`liveStyle` additive keys, unknown -> drift, wrong type rejection).

Emulator (API 36 AVD, scrcpy display 3; no API 37 image):
- Install debug x86_64, `scripts/start-helper.sh`; on display 3 stop/avoid a full-screen task (SecondaryDisplayLauncher Home is filtered as home; force-stopping GMS sign-in reveals empty desktop) so the `Omadesk frame` overlay on display 3 is visible. One `Omadesk frame` overlay window exists; its `FrameLayout` hosts `StageWallpaperView` under `StageView` as children (expect a single `Omadesk frame` in `dumpsys window`).
- Capture desktop wallpaper frames with `screencap -d <SurfaceFlinger scrcpy display token> -p` (not display id 3) ~1.3 s apart and pixel-diff avoiding the top bar/cursor; static live off and Reduce motion on must diff 0 in the wallpaper region; Drift/Sheen/Grid/Photo drift (patterned photo at `files/wallpaper.jpg`, `Prefs.wallpaper=-1`) must diff > 0. Use patterned test photos — solid-color photos show 0 diff under drift. Remember SharedPreferences string XML format is `<string name="key">value</string>` (not value attr) when scripting prefs via `run-as`.
- Settings UI on display 0: *Look → Wallpaper* two equal-width Theme/Your photo tiles, Live wallpaper toggle, three equal-width Drift/Sheen/Grid preview tiles + description (visible when desktop live is on or phone wallpaper is ours), Phone home screen indicator/status above the helper + `Use on phone…` button. Note `autoTouchpad=true` opens TouchpadActivity over MainActivity; press Back or launch MainActivity again.
- System `OmadeskWallpaperService`: `cmd package query-services -a android.service.wallpaper.WallpaperService` must list `dev.omadesk.wallpaper.OmadeskWallpaperService`; launch picker via
  `am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER -n com.android.wallpaper.livepicker/.LiveWallpaperChange --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT 'dev.omadesk/dev.omadesk.wallpaper.OmadeskWallpaperService'`.
  Preview may be black during the picker transition for ~2-3 s; after that wallpaper preview renders. Tap **Set wallpaper** -> Home screen -> verify `dumpsys wallpaper` shows component `dev.omadesk/.wallpaper.OmadeskWallpaperService` with an engine only for `mDisplayId=0` (`supportsMultipleDisplays=false`, display 3 keeps ImageWallpaper), Home screenshots animate, logcat clean. Phone wallpaper always animates using the selected style/theme/photo even with desktop `liveWallpaper=false` or `reduceMotion=true` (decoupled); verify a desktop toggle does not freeze Home animation. Uninstall/reinstall resets system wallpaper to default; no app permission bypass needed.

## Driving Input & Helper Commands

- **Real key chords:** `adb shell input` injects *below* the accessibility filter and never reaches `DeskService.onKeyEvent()`. Use `scripts/emu-chord.sh` (registers a `uinput` keyboard and diffs `scrcpy` frames):
  ```bash
  ANDROID_SERIAL=emulator-5556 scripts/emu-chord.sh META SPACE
  ANDROID_SERIAL=emulator-5556 scripts/emu-chord.sh META SHIFT 1
  ```
- **Helper CLI (`scripts/od`):** runs `ShellServer --call` directly (e.g. `scripts/od tasks 38`, `scripts/od displays`, `scripts/od ping`, `scripts/od gamepad_start -1`, `scripts/od gamepad_status`).
- **Desk debug hooks (`scripts/dbg`):** invokes `content://dev.omadesk.helper` method `debug`:
  - `scripts/dbg ws 2`, `scripts/dbg dock 0|1|2`, `scripts/dbg tiling 1`, `scripts/dbg theme tokyo-night`, `scripts/dbg scale 115`, `scripts/dbg state` (dumps WM state to logcat tag `Omadesk`).
- **Device probe & cleanup:**
  - **Gamepad/rumble checks:** after `gamepad_start`, `dumpsys input` should list `"Omadesk Virtual Xbox 360 Pad"` with `Classes: KEYBOARD | GAMEPAD | JOYSTICK | VIBRATOR | EXTERNAL`, keylayout `Vendor_045e_Product_028e.kl`, location `uinput:9:1118:654`. A test app calling `InputDevice.getVibratorManager().getDefaultVibrator().vibrate(...)` makes `uinput -` emit `{"reason":"vibrating","status":1}` -> `ShellClient.onRumble` -> `GamepadView.setRumble`; with `gamepadRumble` on, verify `dumpsys vibrator_manager` shows a `MEDIA` vibration from `dev.omadesk` and cancellation on stop/pause/rumble-off; with Button haptics off but Game rumble on, rumble must still fire. Check `scripts/od gamepad_status`, trackpad pointer HID events, and `dumpsys` while toggling shoulder-as-PAD (no shoulder HID events while mapped). On Android 16 emulators, `scrcpy --new-display=...` needs a video sink (do not pass `-N`/`--no-window` together with new-display).
- `scripts/probe.sh` — read-only dump of HyperOS build props, desktop flags, displays, and WMShell state.
  - `scripts/desktop-mode.sh on|off|sim|sim-off|status` — toggle stock desktop flags or a simulated `overlay_display_devices` screen.
  - `scripts/stop.sh` — kills `omadesk_shell`, disables `dev.omadesk` accessibility service, and restores `disable_decoration_dot`.

> After reinstalling over an existing run, re-enable `DeskService`, run `scripts/start-helper.sh` so ShellServer reloads the new APK/commands, and wait for Desk/TouchpadActivity to reconnect before baseline snapshots.

## Wallpaper Engine + Steam sync (video/GIF-only evidence, 2026-12-24)

- **Build:** debug arm64 `./gradlew :app:assembleDebug` (default arm64-v8a; pass `-PomadeskAbis=x86_64` only for emulator builds); release `./gradlew :app:assembleRelease` arm64-only must show only `lib/arm64-v8a/*` (no `libapolline_android.so`), pass `zipalign -c -P 16 4`, include `assets/third_party_notices.txt` (no dead Apolline/Rust sections) and pinned JavaSteam jars. Current suite: 644 JVM tests across 48 suites including `WeMediaTest`, `WeLibraryTest`, `WeLibraryCodecTest`, `WeProjectParserTest`, `WeZipTest`, `WeMpkgTest`, `steam/*` helpers.
- **Physical phone evidence (Xiaomi 2512BPNDAG Android 16, USB `af3c5db2`, 2026-12-24):** installed debug arm64 over user data; after reinstall re-run `ANDROID_SERIAL=af3c5db2 scripts/start-helper.sh` before launching a scrcpy virtual display. Imported `/sdcard/Download/test-clip.mp4` (ffmpeg testsrc 640x360 3s) and `/sdcard/Download/test-loop.gif` (Python-generated 320x200 animated GIF) through *Import file…*; manifest showed `type=VIDEO origin=file durationMs=3000 640x360` and `type=GIF origin=file 320x200`, generated `thumb.jpg`; desktop `scrcpy --new-display=1920x1080/180 --no-audio` display id 16: video moved ~292k px/0.6s and GIF moved ~344k px/0.7s (full-screen centre-crop); phone `OmadeskWallpaperService` Home screen GIF moved ~746k px/0.8s. Existing legacy scene/web entries were hidden (banner count) and existing videos remained selectable. Search, Favourites filter, and Shuffle were exercised live; starred items persisted to `files/we/library.json`.
- **Import picker gotchas:** DocumentsUI categories (Images/Downloads/Videos) make raw files reachable without scrolling huge Download folders; tapping a result immediately returns it. `OpenDocument("*/*")` returns raw provider URIs (`raw:/storage/emulated/0/Download/...`) with MIME `video/mp4`/`image/gif`; `WeStore.importDocument` also sniffs content for containers (ISO-BMFF video brands only, EBML, AVI, GIF) when providers omit name/MIME.
- **Fault fallback / bounds:** thumbnail decode caps at 2048 edge/8 MP (GIF) and uses only `getScaledFrameAtTime` for video; phone GIF bounds pre-check caps at 4096 edge/16 MP before `Movie.decodeFile`; audio-only/no-video-track MediaPlayer items fail over to preview/built-in; corrupt/missing media never crashes either host. Desktop transient surface errors don't latch fallback; playback honoring Live wallpaper off / Reduce motion uses the bounded preview.
- **Steam runtime gotchas (learned live):** pinned jars need explicit Ktor runtime deps or the app crashes with `NoClassDefFoundError io/ktor/client/engine/cio/CIO`; `network_security_config.xml` must NOT have per-domain `<domain-config>` entries — Ktor CIO's legacy 2-arg trust check throws `CertificateException: Domain specific configurations require hostname-aware checkServerTrusted`; current base-config cleartext-allowed works and QR challenge rendered live on emulator (`https://s.team/q/1/...`). Physical phone live verification (2026-12-24): real licensed account signed in (QR token restore, and account name/password with Steam Mobile confirmation), 105 subscriptions listed (30 shown), DepotDownloader import of 'Lonely in Space' (scene) verified in `files/we/library.json` with `origin="steam"` and `Prefs.weWallpaper`/`liveWallpaper` updated before the video/GIF-only change; that scene now decodes as legacy `UNSUPPORTED` and stays hidden/removable. Video-origin Steam imports survive reloads via the fixed origin whitelist; scene/web downloads are skipped with `Not imported: …` and temporary folders deleted.
- **Cleanup:** after tests remove test imports, restore the user's original desktop wallpaper selection, and restore the system wallpaper to `ImageWallpaper` via Android's picker if it was changed; remove pushed `/sdcard/Download/test-*` files. Keep DeskService + helper bound; confirm no FATAL/ANR in logcat.

## Android 15 (API 35) emulator

- **AVD:** `omadesk_a15` (`system-images;android-35;google_apis;x86_64` installed under `~/Android/Sdk`, 1080x2400@420, swiftshader). Boot with `~/Android/Sdk/emulator/emulator -avd omadesk_a15 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -port 5554` → `emulator-5554`.
- **Provisioning:** install debug x86_64 (`-PomadeskAbis=x86_64`), `pm grant dev.omadesk android.permission.WRITE_SECURE_SETTINGS`, set the three desktop flags to 1, enable `dev.omadesk/dev.omadesk.DeskService`, `scripts/start-helper.sh`, then `scrcpy -s emulator-5554 --new-display=1920x1080/180 --no-audio --no-cleanup` → logical display id 2 (`scrcpy`, 1920x1080@180). `DeskService.isDesktopDisplay()` matches it (`FLAG_PRESENTATION`, public).
- **Display-2 capture on Android 15:** `dumpsys SurfaceFlinger --display-id` lists only physical displays on API 35 (virtual displays were added there in Android 16). The virtual display id is in `dumpsys SurfaceFlinger --displays` (`Virtual Display <id>` block with `name="scrcpy"`); `screencap -d <that id> -p file.png` works (1920x1080, includes accessibility overlays). `ShellServer`'s `DisplayCaptureIds` resolves this automatically, so `scripts/od shot 2` and region/colour capture work; `screenrecord --display-id` rejects virtual displays on API 35 ("Invalid physical display ID") and `record start 2` returns a clear unsupported error instead of recording the phone. `scripts/emu-chord.sh` resolves the A15 virtual id.
- **System navigation bar / insets:** with `force_desktop_mode_on_external_displays=1` (and scrcpy's default system decorations) display 2 has a visible `NavigationBar2` with a 63 px bottom inset (`dumpsys window displays` display 2 `InsetsState navigationBars frame=[0,1017][1920,1080]`). `Desk` reads insets from `WindowManager.maximumWindowMetrics.windowInsets` (refresh poll; the overlay's own `View` WindowInsets are empty because it uses `fitInsetsTypes(0)`), shrinks its usable screen to 1920x1017, and reflows chrome/tasks. Tiled/maximized/fullscreen task bounds end at y=1010/1017; the dock sits above the nav strip even though the system bar itself is visually transparent on the virtual display. Legacy targetSdk<35 apps still report an `mAppBounds` ending 63 px above their task bounds (AOSP config behavior; their surfaces/backgrounds fill the frame).
- **AOSP freeform:** mode 5 is ordinary FREEFORM on stock Android 15 (no `miui.app.MiuiFreeFormManager` class); Desk detects MIUI via class presence OR `Build.MANUFACTURER == "Xiaomi"` and only runs the MIUI sanitize/relaunch migration in that case. Launching a test task with `am start --display 2 --windowingMode 5 -n com.android.settings/.Settings` is adopted to mode 6 with intended bounds, no fullscreen flash.
- **Restricted settings:** if the app was sideloaded from Files/browser on Android 13+, enabling accessibility can be silently stripped (`Skipping enabling service disallowed`). Provisioning runs `cmd appops set dev.omadesk ACCESS_RESTRICTED_SETTINGS allow` first (best effort) and surfaces an App info → ⋮ → Allow restricted settings card if still blocked.
- **HyperOS-only controls:** `scripts/od panel <mode>` (phone screen off while docked) calls `SurfaceControl.setDisplayPowerMode` and only works on HyperOS; on stock Android 15 it returns `err phone screen power is only supported on HyperOS` (bypassing DisplayManager left display 0 desynced/blank until power-button/reboot). The Settings toggle is hidden on non-MIUI.
- **Background network (Android 15):** Steam sign-in/QR/Guard waits/downloads run under a `dataSync` `SteamSyncService` foreground service with a Cancel notification and `onTimeout` handling; Remote Play requests `POST_NOTIFICATIONS` from visible Settings on fresh installs and warns inline when notifications are disabled.
- **Host GUI notes:** `uiautomator dump` is unnecessary; raw `screencap -p` (display 0) and the SurfaceFlinger virtual-id capture (display 2) are reliable. Host clicks through the scrcpy window work with `cua-driver` only while that window is active (the OpenCode window can steal focus); for deterministic desktop navigation prefer helper uinput (`scripts/od pointer_start 2` + `pointer 0/1/2 ...`), `/tmp/opencode/a15-keys.sh` or `scripts/dbg ...` hooks. `scripts/od panel` is not a toy: it can blank display 0 on AOSP.
