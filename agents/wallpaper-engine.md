# Wallpaper Engine wallpaper support — working ledger (2026-12-23)

## Request
- User wants Omadesk live wallpapers to use Wallpaper Engine wallpapers.
- Resources shared: Almamu/linux-wallpaperengine, AzPepoze/linux-wallpaperengine-gui, SteamAutoCracks/WallpaperEngineWorkshopDownloader, Droid-Deck/DroidDeck.
- User believes DroidDeck solves Steam login; research shows DroidDeck has no Wallpaper Engine/workshop support; its Rust Steam engine signs in from a saved Linux Steam client login and downloads owned game depots only (NOTICE explicitly excludes published files/workshop), GPL-3.0. SteamAutoCracks downloader is ownership bypass/shared creds — not integrating.

## Research facts
- WE project: project.json (type scene/video/web/application, file, preview, title, description, tags, workshopid, general.properties). Scene uses scene.pkg (PKGV table) or loose scene.json/materials/shaders/particles/puppets + shared WE `assets/` (not redistributable). Video mp4/webm/etc. Web HTML/JS/WebGL (WebView possible). Application reject. `.mpkg`: PKGM container often with pre-rendered wallpaper.mp4 (official export) — supports animated scenes without scene engine.
- Almamu/linux-wallpaperengine: desktop OpenGL 3.3 + X11/Wayland/GLFW/CEF/MPV/PulseAudio/FFmpeg, GPL-3.0, ~30k LOC, not Android-portable cheaply. youri-engine-core Android port is WIP/no releases.
- Apolline-scene (Pisosenie/apolline-scene): Rust clean-room MIT/Apache-2.0 Wallpaper Engine scene renderer, GLES3/OpenGL3.3, reads scene.pkg/folder + WE assets, QuickJS SceneScript, many scene features (55/81 test scenes); spike running to cross-compile for Android NDK.
- DroidDeck: GPL-3.0 SteamOS/Proton runtime; only wallpaper is procedural Steam library collage (`SteamWallService`); no WE formats/GL/WebView. Study-only.
- Gemini Task brief: recommends video/web first (ExoPlayer/WebView), scene only preview due desktop engine complexity/GPL; we are evaluating apolline clean-room GLES for scene.

## Plan (agile slices)
- Sprint 1: pure Kotlin WE core (project parser, path safety, zip/mpkg extract, library codec + tests); Android WeStore/importer (SAF folder/zip/mpkg), Settings Look Wallpaper Engine library UI, Prefs.weWallpaper; desktop+phone preview fallback; video wallpaper playback with overlay clipping prototype.
- Sprint 2: web wallpaper host (sandboxed WebView + WE shim) if overlay clipping works; scene fallback/preview/primary texture if needed.
- Sprint 3: native scene renderer via apolline-scene if spike green + assets import; else honest preview/mpkg video fallback.
- Background: no Steam login/download integration; local user-owned import only; no bundled assets; no new network permissions/calls.
- Spawned: apolline spike `ses_d5dbfea68ffe1SMgxyIXP1xKFM`; research done (linux, DroidDeck, formats).

## Update 2026-12-23 ~16:50
- User shared https://github.com/utkarshdalal/GameNative as possible reference for Steam login/workshop. Repo is GPL-3.0, Kotlin, ~1.6GB, master; research subagent `ses_d5db787efffeLlxkFl09cF5H6y` investigating whether Steam login/UGC download reusable without Wine runtime and license implications.
- Apolline spike cross-compiled `apolline-android` JNI wrapper for aarch64-linux-android and x86_64-linux-android; host synthetic `demo` rendered `host-shot.png`; wrapper has apolline_create/set_pointer/frame/destroy JNI exports and needs EGL/GLES3 context on calling thread.
- Vendored `third_party/apolline-scene` (MIT/Apache, ~1.3MB source) + `third_party/apolline-android` wrapper; `scripts/build-apolline-android.sh` rebuilds both ABIs with `-Wl,-z,max-page-size=16384` (16KB page compatible) into `app/src/main/jniLibs/<abi>/libapolline_android.so` (~4MB each). Prebuilt libs committed so Gradle/CI needs no Rust/NDK.
- `WePreviewBitmap.kt` added (bounded preview decode + cover draw) shared by desktop/phone hosts.
- Core pure files landed (`WeModels/Paths/ProjectParser/Zip/Mpkg/LibraryCodec` + tests); WeStore landed; UI files written; compile fixing Config.kt/WeWallpaperUi issues.
- Fixtures created in `/tmp/opencode/we-fixtures` (self-authored synthetic video/web/scene/mpkg/zip) and pushed to emulator Downloads.

## GameNative research findings (ses_d5db787efffeLlxkFl09cF5H6y)
- GameNative (GPL-3.0 app code) uses pure-Android MIT JavaSteam (`javasteam` + `javasteam-depotdownloader`, snapshot 1.8.0.1-26-SNAPSHOT from joshuatam/JavaSteam branch gamenative-latest @433f2ad) over WebSocket CM; NO Wine/Windows Steam needed for login/workshop.
- Login: QR (`beginAuthSessionViaQR`, persistentSession=true) or credentials + Steam Guard (`IAuthenticator`: DeviceConfirmation/DeviceCode/EmailCode); logOn with refresh token; GameNative stores tokens encrypted in DataStore (AES-CBC; we should use AES-GCM AndroidKeyStore), never password.
- Workshop: `PublishedFile.GetUserFiles` mysubscriptions for app 431960; DepotDownloader `PubFileItem(appId=431960,pubFile,installDirectory)` -> GetDetails/hcontent_file -> depot key/manifest/CDN; checks account owns 431960; no shared/bypass creds. No WE-specific code in GameNative; subscription list relies on user's Steam subscriptions; no subscribe/unsubscribe UI.
- Dependency footprint ~37 MiB raw before dedup (javasteam 16MB + transitives); Kotlin metadata 2.2 vs Omadesk Kotlin 2.0.21 likely needs Kotlin bump or rebuild; snapshot dependency unpinned; cleartext CDN risk; GPL-3.0 GameNative code should NOT be copied, only MIT JavaSteam used.
- Decision: keep local import as base; spike optional Steam sync with JavaSteam in `/tmp/opencode/steam-spike` (new agent). Await result before touching main app dependencies.

## Sprint 1/2 local WE runtime verification (emulator-5556, 2026-12-23 17:00-17:41)
- Built debug x86_64 with native scene libs (3.1MB arm64, 3.4MB x86_64, API33, 16KB align, stripped) + 425 JVM tests green.
- Real UI import verified on emulator via SAF: ZIP (video/web/scene/particle animation), `.mpkg` synthetic export, and folder tree. Fixed real-format bug: WeMpkg must treat stored offsets as relative to dataStart (confirmed RePKG PackageReader.cs + AzPepoze unpack.cpp); list() exposes absolute offsets; tests updated; `.mpkg` now imports & plays.
- Desktop display3 overlay (Settings window open as occlusion test): video (TextureView+MediaPlayer) animates and is clipped out of the Settings window; top bar/dock remain visible; WebView sandbox fixture renders animated canvas + applies user properties (color/slider/bool) and clips correctly; native Apolline scene (demo + animated particle-demo) renders via EglSceneRenderer, animates particles (17.9k px diff/0.8s), clips correctly.
- Live wallpaper toggle off: scene thread `omadesk-scene` disappears, static preview shown, frame diff 0; turn on -> thread returns & animates. Reduce motion on -> same release/static; off -> resumes. `omadesk-we-prev` single preview thread remains idle.
- Phone system WallpaperService: picker preview + Home screen render active particle scene (61k px diff/0.8s), only display0 OmadeskWallpaperService engine, display3 stays ImageWallpaper. Active selection switched to synthetic video -> Home video animates (2.3M px diff). Found phone video stretched to fill portrait; added `MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING`; needs rebuild/retest.
- Updated UI copy for native scene + phone support; updated wallpaper_description string.
- QA security findings (we-security-qa): HIGH WebView external network/CSP bypass -> fixed: `blockNetworkLoads=true`, CSP header on all intercepted responses, per-session host `<token>.omadesk-we.local` isolating origin storage, reject non-entry main frames, cookies disabled + WebStorage.deleteOrigin on destroy. MEDIUM shared origin storage fixed by per-session host. LOW remove reload already present; phone scene dir canonical appDir check added. LOW Config weWallpaper length cap 200 added.
- Steam optional sync in progress: Kotlin bumped to 2.2.20; pinned MIT JavaSteam jars committed (app/libs + third_party/javasteam), deps okhttp/protobuf/coroutines/xz/zstd AAR/bcprov/zxing; scoped network_security_config cleartext only Steam CDN hosts; Steam-core + Steam-ui agents running. GameNative app code (GPL) not copied.

## Steam optional sync runtime verification (emulator-5556, 2026-12-23 18:00-18:27)
- Rust scanner/Steam QR build: debug x86_64 27MB; 436 JVM tests (71 we core + 11 steam helpers) green.
- Runtime crashes found & fixed: missing Ktor runtime deps (CIO/websockets/core + okhttp-coroutines/commons-lang3/serialization-json/slf4j-nop) caused NoClassDefFoundError io/ktor/client/engine/cio/CIO; network_security_config domain-config triggered Ktor CIO CertificateException (legacy 2-arg trust check) -> now base-config cleartext true with no per-domain entries; documented.
- Live QR verify on emulator: Sign in with Steam -> Connecting -> QR rendered (ZXing, URL https://s.team/q/1/4623273390973291436) -> Cancel -> "Sign-in cancelled.", no omadesk-steam threads left. No real account login/ownership/list/download executed (needs owned account).
- Latest emulator checks: video phone cropping fixed (mid bars fill portrait); web fixture renders with blockNetworkLoads=true + per-session host + CSP; animated particle scene still animates after EglSceneRenderer fixes (31k px/0.8s); phone system wallpaper scene active on display0, Home animates; stress home/app picker open/close no FATAL/EGL errors.
- Release arm64 APK 23MB: only arm64 libs (libapolline_android.so 3.15MB + libzstd-jni-1.5.7-4.so), zipalign -P 16 OK, third_party_notices.txt bundled.


## Update 2026-12-24 — credential sign-in

Settings → Look → Wallpaper → Steam Workshop now offers **account name + password** sign-in alongside QR, using JavaSteam `beginAuthSessionViaCredentials` + a UI-backed `IAuthenticator` (`SteamGuard` code or Steam Mobile confirmation), then shares the QR path's refresh-token `logOn`, ownership gate, subscriptions and download/import. Passwords and guard codes are never persisted/logged; only the encrypted refresh token remains in `SteamTokenStore`. Live-verified on physical Xiaomi 2512BPNDAG: saved QR token restored `123farrel_ilham` (105 subscriptions, 30 shown); import of 'Lonely in Space' created `files/we/projects/we-…` and set `weWallpaper`/`liveWallpaper`.
