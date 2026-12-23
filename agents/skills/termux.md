# Termux Shell & Auto-launch

`dev.omadesk.termux` runs desktop Quake console commands inside **Termux** through Termux's public `RUN_COMMAND` service and manages an optional auto-launch block in Termux's `~/.bashrc`. Termux is optional: the `omadesk_shell` helper is always the fallback, nothing requires root, and Omadesk never bundles or auto-installs Termux.

This file replaces the old harness-catalog/installer guide: there is no catalog, no installer asset, and no harness install UI. CLI tools (OpenCode, Claude Code, Codex, Grok, Pi, Antigravity, …) are installed by the user inside Termux and are only *launched* by Omadesk.

## Key Files

- `app/src/main/java/dev/omadesk/termux/TermuxBridge.kt` — `TermuxState` (`installed`, `packageName`, `runCommandServiceAvailable`, `permissionGranted`, `allowExternalApps`, `versionCode`, `versionName`), `TermuxBridge`: `state()`, `isInstalled()`, `run()`, `runScript()`, `runAssetScript()`, `interactiveActivityIntent()`, `interactiveSessionIntent()`, `runInteractive()`, `launchIntent()`, `launchInteractive()`, `requestPermission()`, `permissionSettingsIntent()`, `termuxSettingsIntent()`. Default console timeout 60 s.
- `app/src/main/java/dev/omadesk/termux/TermuxProtocol.kt` — pure `RUN_COMMAND` constants, `RunCommandSpec` + `backgroundCommand`/`backgroundScript`/`interactiveCommand`, `quote`/`joinCommand`, `parseResult(Map)` and `stripAnsi` (no Android types).
- `app/src/main/java/dev/omadesk/termux/TermuxResult.kt` — `Ok(stdout, exitCode, stderr, truncated)` with `output` = stdout + stderr, and `Error(message, needPermission, needInstall, needAllowExternalApps, stdout, stderr, exitCode)`.
- `app/src/main/java/dev/omadesk/termux/TermuxResultReceiver.kt` — manifest-declared, non-exported one-shot result receiver; forwards to `TermuxBridge.deliverResult(intent)`.
- `app/src/main/java/dev/omadesk/termux/TermuxAutoLaunch.kt` (pure) — `START_MARKER` = `# >>> omadesk auto-launch >>>`, `END_MARKER` = `# <<< omadesk auto-launch <<<`, `MAX_COMMAND_LENGTH` = 256, `Preset`/`presets` (`None`, `fastfetch`, `opencode`, `grok`, `claude`, `codex`, `pi`), `sanitizeCommand`, `bashrcBlock`, `stripManagedBlock`, `applyToBashrc`.
- `app/src/main/java/dev/omadesk/termux/TermuxConsole.kt` (pure) — `INTERACTIVE_COMMANDS` (opencode grok claude codex pi agy gemini qwen crush aider), `isInteractiveCommand`, `HARNESS_HINT`, `TermuxReadiness`, `effectiveShell`, `ConsoleRoute`, `route()`, `isSecretLike`, and `ConsoleText` (ANSI/tab/tail/normalize).
- `app/src/main/assets/termux/omadesk-auto-launch.sh` — bash helper run inside Termux (bash builtins only; atomic temp file + `mv`; keeps `.bashrc` mode, creates it `600`; exit `0` applied/removed, `1` write failure, `2` bad argument/HOME).
- `app/src/main/java/dev/omadesk/settings/TermuxUiModel.kt` + `TermuxUi.kt` + `SettingsScreen.kt` — pure Settings helpers (`PREF_TERMUX_SHELL`/`PREF_SHELL_HISTORY`/`PREF_TERMUX_AUTO_LAUNCH`, `AUTO_LAUNCH_SCRIPT`, `ALLOW_EXTERNAL_APPS_LINE`, `FDROID_TERMUX`, `setupInstructions`, `externalCommandsLabel`, `errorCopy`, `applyBlocker`, `lastLine`, `autoLaunchCopy`, `TermuxApplyCopy`/`TermuxFix`/`TermuxErrorCopy`) and the **Termux** card (status rows, shell toggle, Auto-launch, Console history) inserted after Remote Play.
- `app/src/main/java/dev/omadesk/wm/DeskOverlays.kt` (`quakeSubmit`, `openTermuxTerminal`, `openHarness`, `openTerminal`, `startTermuxSession`, console builtins/help), `DeskMenus.kt` (System → Terminal / CLI launcher; the fixed CLI-launcher category), `Desk.kt` (quake state, Ctrl+C), `DeskModels.kt` (`QuakeKind.Meta`/`Success`, `QuakeJob.None/Termux/Helper`), `ui/PanelsUi.kt` (`QuakeConsoleContent`), `ui/UiTheme.kt` (`Icon.Terminal`).
- `app/src/main/java/dev/omadesk/config/Keymap.kt` (`TERMINAL` = `Super+Enter`, `HARNESS` action label "CLI launcher" = `Super+Ctrl+Enter`), `Search.kt` (`CLI_COMMANDS` + launcher `>` command mode), `Prefs.kt`/`Config.kt`/`ConfigStore.kt` (`termuxShell`, `termuxAutoLaunch`, `termuxTipSeen`, `shellHistory`).
- `app/src/main/AndroidManifest.xml` — `<uses-permission com.termux.permission.RUN_COMMAND>` and `<queries>` for `com.termux` / `com.termux.debug`. No new platform permissions.

## RUN_COMMAND Bridge

Termux exposes `com.termux.app.RunCommandService` (exported, protected by `com.termux.permission.RUN_COMMAND`, a `dangerous` permission). Omadesk sends:

- action `com.termux.RUN_COMMAND`; extras `RUN_COMMAND_PATH` (Omadesk uses `$PREFIX/bin/bash`, expanded by Termux), `RUN_COMMAND_ARGUMENTS`, `RUN_COMMAND_STDIN`, `RUN_COMMAND_WORKDIR`, `RUN_COMMAND_BACKGROUND=true` (one-shot app shell), `RUN_COMMAND_COMMAND_LABEL`/`_DESCRIPTION`, and `RUN_COMMAND_PENDING_INTENT` for the result.
- Interactive sessions: `interactiveSessionIntent(command)` builds a foreground `RUN_COMMAND` service intent (`BACKGROUND=false`, session action `2` = new session without opening Termux, `bash -c <command>`). The Desk path (`Desk.startTermuxSession`) starts that service (`startService`, falling back to `startForegroundService`) and then launches `interactiveActivityIntent()` (`com.termux.app.TermuxActivity`, `FLAG_ACTIVITY_NEW_TASK`) with `Desk.startOnDesk`, so the window tiles on the monitor. `TermuxActivity` is `singleTask`, so an existing window is reused; it may still appear on display 0 first. `runInteractive(context, command)` does service + activity for non-desk callers and returns `TermuxLaunch` (`Started` / `Failed(..., activityOpened)`). Omadesk never reuses a named session (Termux drops a command when the name already exists); it always asks for a fresh one.

Result contract: Termux fills the pending-intent Bundle key `result` with `stdout`, `stderr`, `stdout_original_length`, `stderr_original_length`, `exitCode`, `err`, `errmsg`. `err == Activity.RESULT_OK (-1)` is success; any other non-null `err` (including `0` = `RESULT_CANCELED`) and/or `errmsg` is failure. `parseResult` treats `errmsg` containing `allow-external-apps` as `needAllowExternalApps`, and keeps the captured stdout/stderr/exitCode on `Error`. Combined output is truncated by Termux to roughly 100 KB; `Ok.truncated` comes from the original-length fields.

`TermuxState` is `installed`, `packageName`, `runCommandServiceAvailable`, `permissionGranted`, `allowExternalApps: Boolean?`, `versionCode`, `versionName`. `allowExternalApps` is **memory-only** (`@Volatile`): Android cannot read Termux's private properties, so it is `null` until a RUN_COMMAND succeeds (`true`) or is rejected for the missing setting (`false`). Never persist it.

Delivery details:

- The one-shot `PendingIntent` is an **explicit broadcast to the manifest-declared, non-exported `TermuxResultReceiver`** carrying a random request id. Android delivers it with the PendingIntent creator's identity, so no other app can spoof it. It works while the Omadesk process lives; a result after process death is dropped and the caller's timeout handles it.
- `FLAG_ONE_SHOT or FLAG_MUTABLE` (Termux fills extras into it); unique request codes; `deliverResult` validates the request id against the in-flight map.
- Start with `startService`; on `IllegalStateException` (background start on Android 8+) retry `startForegroundService`. Catch `SecurityException` as `needPermission`.
- There is **no streaming and no cancel API**. Timeouts only stop the caller from waiting; the Termux process may keep running. UI must say **Stop waiting**, never "Cancel".

## Console Routing

- Backend is `sessionOverride ?: (Prefs.termuxShell && TermuxReadiness in {READY, UNKNOWN_EXTERNAL_APPS} ? TERMUX : HELPER)`. The console header chip is exactly `TERMUX` or `HELPER SH`; a leading `!` forces the helper for one command and bypasses builtins.
- Builtins (first word, case-sensitive): `clear`, `history clear`, `shell [termux|helper|auto]`, `termux`, `terminal`, `help`. `terminal` routes to `ConsoleRoute.OpenTermux("")`.
- `harnesses` and `install-harness` print `TermuxConsole.HARNESS_HINT` (install tools yourself; Auto-launch is in Settings → Termux). `open-harness <command>` is kept for compatibility and opens that command in Termux.
- A bare interactive command (`TermuxConsole.INTERACTIVE_COMMANDS`) routes to `OpenTermux(command)`; the same command with arguments is a one-shot. `adb shell` (bare) and `adb pair` are interactive too. `Desk.quakeSubmit` also hands a TUI to Termux if a `Run` route turns out to be interactive.
- Termux-only tools (`pkg`, `apt`, `npm`, `pip`, `adb`, `termux-*`, interactive commands) print a hint when the helper is selected instead of running.
- `pkg install` without `-y` gets a `· add -y to avoid Termux prompting` note.
- Console runtime state in `Desk`: `quakeShellOverride: ShellKind?`, `quakeJob: QuakeJob` (`None`/`Termux`/`Helper`), `quakeStartedAt`, `quakeStopWaiting`, `quakeScope` (cancelled in `stop()`). `quakeStopOrHint()` backs both the **Stop waiting** pill and `Ctrl+C`; it cancels only Omadesk's wait and prints `· stopped waiting · the command may still be running in Termux`.
- Console jobs are single-flight (`quakeRunning`); `Stop waiting` cancels the coroutine only. The helper path keeps `ShellServer.sh`'s 15 s timeout and 256 KiB cap. Keep the existing console behavior: 45 % panel, `Esc` close, `Ctrl+L` clear, `Up`/`Down` history, tail-follow, 500 lines / 2000 chars per line. Strip ANSI CSI/OSC, expand tabs, preserve blank lines as one space.

## CLI Launcher (static list)

`Search.CLI_COMMANDS` is the single fixed list shared by the `>` command mode and the **CLI launcher** menu category (`DeskMenus.harnessMenuRows`, header `CLI LAUNCHER`, plus a `Terminal` row and a `Termux settings…` row):

```text
opencode OpenCode · grok Grok CLI · claude Claude Code · codex Codex · pi Pi · agy Antigravity
gemini Gemini · qwen Qwen · crush Crush · aider Aider · fastfetch Fastfetch
```

Each row calls `Desk.openHarness(command)` (or `openTerminal`), which opens a fresh Termux session on the desk. There is no catalog, availability check, install cache or installer state: the list is in code and every tool is the user's own Termux install. Do not add a network catalog or an install action.

## Auto-launch Contract

- The pref is `Prefs.termuxAutoLaunch` (SharedPreferences key `termuxAutoLaunch`, sanitized by `TermuxAutoLaunch.sanitizeCommand` on read and write) and `Config.termuxAutoLaunch` (default `""`, exported in the JSON config and imported sanitized).
- `sanitizeCommand`: trim; empty stays empty; at most 256 chars; reject control characters (newlines would break out of the managed `if`); shell syntax (`&&`, `|`, quotes) is allowed because it is the user's own interactive shell.
- `bashrcBlock` is exactly the marker block with a two-space command indent and no trailing newline; `applyToBashrc` strips every managed block first, normalizes CRLF/CR to LF, then appends one block (or nothing for an empty command). It is idempotent and replaces rather than stacks. A start marker without an end marker owns the rest of the file; an orphan end marker is dropped. Marker lines may be indented.
- The Settings card calls `TermuxBridge.runAssetScript(context, AUTO_LAUNCH_SCRIPT, listOf(command), timeoutMs = 20_000)`. The script runs as Termux, rewrites `~/.bashrc` atomically and reports `Applied: <cmd>` / `Auto-launch removed from ~/.bashrc.` The card maps exit codes and bridge errors through `TermuxUiModel.autoLaunchCopy`.
- `TermuxUiModel.applyBlocker(installed, permissionGranted, allowExternalApps)` explains why Apply cannot run yet (`null` means try it).
- Apply is disabled by a blocker, not by readiness alone; `allowExternalApps == null` is allowed to try (the attempt teaches the real state).

## Settings Card Contract

Card title **Termux** (`TermuxCard`, after Remote Play): intro copy; status rows **Termux** (Not installed / Installed · com.termux, Get/Open Termux), **Command permission** (Granted/Not granted, Grant/Settings), **External commands** (Allowed/Blocked/Not checked yet, Test/How/Refresh); setup instructions with copy pills; **Use Termux as the console shell** toggle; **Terminal** pill; **Auto-launch in Termux** subsection (command field with `Command (empty = off)` placeholder, preset pills, **Apply to .bashrc**, **Open Termux to test**, status line); **Console history** with count and **Clear**.

## Security Invariants

- **No root, no sudo.** Termux installs everything under its app prefix; Omadesk never asks for more than `com.termux.permission.RUN_COMMAND`.
- **Quote everything.** Use `TermuxProtocol.quote`/`joinCommand`; never concatenate untrusted text into a shell string. The auto-launch command is intentionally the user's own shell text, is single-line and capped, and is written only through the managed block.
- **Never log commands, output, or secrets.** Secret-like commands are not saved to console history; `history clear` deletes what was saved. Do not put credentials in the auto-launch command (it is stored in prefs/config and in `~/.bashrc`).
- **Termux's private data is inaccessible** (`run-as` needs a debuggable app; Termux is not). Never build a feature on reading `/data/data/com.termux`.
- **Explicit pending intent:** explicit component (`TermuxResultReceiver`), random request id in the action, unique request code, one-shot + mutable, validate the id in the receiver; do not expose remote input.
- **Do not auto-install Termux** and do not open the Play Store build; link F-Droid/GitHub.
- **Auto-launch only on Apply.** Never edit `~/.bashrc` at composition/startup; keep the block interactive-only; strip only the managed block and preserve the rest of the file.
- Interactive tools run in Termux's real terminal, not in the accessibility overlay; the console is a one-shot runner.

## Testing

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug -PomadeskAbis=x86_64   # emulator only; releases stay arm64-v8a
```

- JVM: `app/src/test/java/dev/omadesk/termux/` (`TermuxProtocolTest`, `TermuxConsoleTest`, `TermuxAutoLaunchTest`), `app/src/test/java/dev/omadesk/settings/TermuxUiModelTest.kt`, plus `config/KeymapTest`, `ConfigTest`, `SearchCommandTest` and `wm/ConsoleLabelsTest`.
- Live matrix (Termux APK from GitHub debug or F-Droid): Termux absent → helper fallback/banner; permission denied → grant dialog fixes it; `allow-external-apps` off → exact error then fix; ready → `echo $HOME`, `pkg --version`, `adb devices`, `terminal`, an interactive CLI command and a one-shot with arguments; helper `!id` = uid 2000; timeout with `sleep 70` + Stop waiting; ANSI/tab/line caps; history; Auto-launch apply/replace/clear (check `~/.bashrc` in Termux), a bad command shows `command not found` on the next shell, an empty command removes the block; no regressions in Remote Play, Wallpaper Engine or the existing console.
- `assets/termux/omadesk-auto-launch.sh`: `bash -n`, then apply/replace/clear against a scratch `HOME` and verify the markers, preserved lines and exit codes.
- On the HyperOS phone, `uiautomator dump` unbinds `DeskService`; use `screencap` for window tests.

## Known Limitations

- One-shot only: no persistent `cd`, env, aliases or shell history between console commands (chain with `&&`); no output streaming, no real cancellation, 60 s console wait, ~100 KB Termux result cap, 500-line console cap.
- Interactive TUIs need a real Termux window (CLI launcher / bare command / `terminal` / `Super+Enter`).
- Auto-launch runs only in interactive bash shells that read `~/.bashrc`; a non-interactive RUN_COMMAND session is unaffected, and an already-open shell keeps its old startup state.
- Termux may open on display 0 before Desk tiles it (`TermuxActivity` is `singleTask`); Desk has only a bounded one-shot move-task fallback, not a guarantee.
- HyperOS battery optimization and Android's phantom-process killer can kill Termux during long package installs. Document the workaround; never change system settings automatically.
- Very old Termux builds (0.101 Play Store) lack pending-intent results; the bridge reports a timeout instead of output.
