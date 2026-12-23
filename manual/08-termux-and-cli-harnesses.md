# Termux Shell & Auto-launch

Omadesk can use **Termux**, the popular Android terminal app, as the shell behind its desktop console, and can optionally start a command of your choice (for example `fastfetch` or `opencode`) whenever an interactive Termux shell starts.

This integration is **optional**. Omadesk never bundles Termux, and everything else keeps working without it: when Termux is missing or not set up, the console quietly falls back to Omadesk's built-in helper shell.

> Termux is a separate app made by the Termux project, not by Omadesk. You install and update it yourself, and it keeps its own data, accounts, packages and shell history.

## Requirements

- **Termux** installed from [F-Droid](https://f-droid.org/packages/com.termux/) or [GitHub releases](https://github.com/termux/termux-app/releases). Do **not** use the Play Store build: it is old and cannot return command output to Omadesk.
- **Android permission:** Omadesk must be allowed to *Run commands in Termux* (`com.termux.permission.RUN_COMMAND`).
- **Termux setting:** `allow-external-apps=true` in Termux's properties.
- **Network:** only needed when you install packages or CLI tools in Termux; Omadesk itself adds no network access for this.

## Setup

### 1. Install Termux

Install Termux from F-Droid or GitHub, then **open it once**. The first start finishes setting up its Linux environment (let any package update finish). Omadesk cannot start commands in Termux that has never been opened.

### 2. Grant the RUN_COMMAND permission

Android shows *Run commands in Termux* as a normal (dangerous) permission on Omadesk's app-info page. Grant it in any of these ways:

- When Omadesk asks (for example from **Settings → Termux → Grant**), tap **Allow**.
- Android Settings → Apps → Omadesk → Permissions → **Additional permissions** → *Run commands in Termux*.
- From a shell with `pm` access (a computer's `adb shell`, or Omadesk's helper console with `!`):

  ```bash
  pm grant dev.omadesk com.termux.permission.RUN_COMMAND
  ```

### 3. Allow external commands in Termux

In a Termux session run:

```bash
grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties
termux-reload-settings
```

Then close and reopen Termux if a command is still rejected. The console banner's **Fix** and the Settings card's **How** copy exactly this line for you.

### 4. Optional: give Termux access to your files

```bash
termux-setup-storage
```

Android asks for storage permission (the dialog appears over Termux). This is only useful for the programs you run in Termux, for example to reach projects under `~/storage/downloads`. Omadesk itself does not need it.

## Settings → Termux

The **Termux** card in Omadesk's settings shows the integration state and its options:

- **Termux** status: *Not installed* / *Installed · com.termux*, with **Get Termux** or **Open Termux**.
- **Command permission**: *Granted* / *Not granted*, with **Grant** and **Settings**.
- **External commands**: *Allowed* / *Blocked* / *Not checked yet*, with **Test** (runs a quick `echo ok`), **How** (copies the `allow-external-apps` line and opens Termux) and **Refresh**.
- **Setup instructions** expands a copyable checklist (**Copy setup**, **Copy allow-external-apps**, **Copy grant command**); **Termux settings** opens Termux's app-info page.
- **Use Termux as the console shell** switches the desktop console between Termux and the helper.
- **Auto-launch in Termux** (see below).
- **Terminal** opens Termux where the console shell runs.
- **Console history** shows how many commands are saved and has a **Clear** button.

## The Console

Open the console with `Super+\`` or **System → Console** in the Omadesk menu.

The console header shows which shell runs the next command:

| Chip | Meaning |
| --- | --- |
| `TERMUX` | Commands run in Termux (through its RUN_COMMAND service). |
| `HELPER SH` | Commands run in Omadesk's built-in helper shell (`omadesk_shell`, run as the Android `shell` user). |

A banner under the header explains known problems (not installed, permission missing, external commands blocked, Termux too old) with one action (**Get Termux**, **Update**, **Grant** or **Fix**), and offers **Use Termux** when Termux is ready but the helper is selected. When Termux is available you can still choose the helper per command with a leading `!`:

```text
!pm list packages | grep omadesk
!settings get global development_settings_enabled
```

The helper is the privileged fallback: it is good for `pm`, `settings`, `cmd`, `am`, `wm`, `dumpsys` and similar system commands. Commands that belong to Termux (`pkg`, `apt`, `npm`, `pip`, `adb`, `termux-*`, and the CLI tools you install there) get a hint instead of failing with "not found" when the helper is selected.

### Built-in console commands

These are handled by Omadesk itself (they do not run in either shell):

| Command | What it does |
| --- | --- |
| `terminal` | Open a plain interactive Termux terminal on the monitor. |
| `shell [termux\|helper\|auto]` | Show or change the console shell for this session. |
| `termux` | Show Termux status, permission state, and the exact setup commands. |
| `help` | Print the console's own command list. |
| `history clear` | Delete the saved console command history. |
| `clear` | Clear the console output (`Ctrl+L` does the same). |

### One-shot semantics and limits

Each console command is a **separate process**. Omadesk does not keep a shell open for you, so:

- `cd`, exported variables, aliases and shell history do **not** persist between commands. Chain them instead: `cd ~/projects/demo && git status`.
- A bare CLI tool (`opencode`, `grok`, `claude`, `codex`, `pi`, `agy`, `gemini`, `qwen`, `crush`, `aider`) opens a real Termux window instead of being captured, because it is a full-screen TUI. The same command with arguments runs one-shot. `adb shell` and `adb pair` are interactive too.
- Long-running or interactive programs need a real terminal: use `Super+Enter`, the CLI launcher (`Super+Ctrl+Enter`), or type `terminal`.
- Termux commands wait up to **60 seconds**; the helper shell has its own **15-second** limit.
- While a Termux command runs you can press **Stop waiting** (or `Ctrl+C`): this only stops Omadesk from waiting. Termux has no API to cancel a running command, so it may keep running inside Termux; the console says so.
- The output you see is what Termux returned at the end; there is no streaming. Output is capped by Termux (about 100 KB) and by the console (last 500 lines).
- `pkg install` / `apt install` without `-y` may wait for a confirmation prompt until the timeout. Add `-y`.

## Shortcuts

| Keys | Action |
| --- | --- |
| `Super+Enter` | Open a Termux terminal on the monitor. |
| `Super+Ctrl+Enter` | Open the CLI launcher. |
| `Super+\`` | Toggle the console (command runner). |

From the app launcher you can also type `>` for command mode, for example `> opencode`, `> fastfetch`, `> shell termux`, `> termux` or `> console`.

## CLI Launcher

`Super+Ctrl+Enter` (also **System → CLI launcher**) opens a fixed list of common CLI tools:

**Terminal**, **OpenCode**, **Grok CLI**, **Claude Code**, **Codex**, **Pi**, **Antigravity**, **Gemini**, **Qwen**, **Crush**, **Aider** and **Fastfetch**.

Picking one opens a real Termux window on the monitor and runs that command. Omadesk does not install, update or check these tools: they are whatever your Termux has. If one is missing, Termux prints its normal `command not found`. Install the tools you want inside Termux (see below).

## Auto-launch in Termux

The optional **Auto-launch** starts a command whenever an interactive Termux shell starts, so a fresh terminal can greet you with `fastfetch`, start `opencode`, or run anything else you like.

Open **Omadesk → Settings → Termux → Auto-launch in Termux**, type a command (or pick a preset), and tap **Apply to .bashrc**.

- Presets fill the field for you: **None**, **fastfetch**, **opencode**, **grok**, **claude**, **codex**, **pi**. You can edit the text afterwards; it is an ordinary command line of up to 256 characters.
- Examples: `fastfetch`, `clear && fastfetch`, `opencode`, `cd ~/projects && opencode`.
- **Apply to .bashrc** writes a marked block into Termux's `~/.bashrc`:

  ```bash
  # >>> omadesk auto-launch >>>
  if [[ $- == *i* ]]; then
    fastfetch
  fi
  # <<< omadesk auto-launch <<<
  ```

  The `if [[ $- == *i* ]]` guard means it runs only in **interactive** shells: a new Termux session or the Terminal window, never Omadesk's one-shot console commands. The block is appended at the end of `~/.bashrc`; applying a different command replaces the old block instead of stacking a second one.
- Applying an **empty** command (for example after picking the **None** preset) removes the block again. You can also delete the block by editing `~/.bashrc` yourself.
- The command is saved in Omadesk's settings as you type, so the field remembers it after a restart and it travels with a JSON config export/import. The `.bashrc` block changes only when you tap **Apply to .bashrc**.
- To try it, tap Apply, then **Open Termux to test** (or `Super+Enter`). Existing shells do not re-run `.bashrc`.
- If the command is not installed, Termux prints `command not found` when the shell starts. Install it in Termux first, e.g. `pkg install fastfetch` for Fastfetch or `pkg install nodejs-lts npm` before a Node-based CLI tool.
- Omadesk only touches `~/.bashrc` when you tap Apply. It writes the file atomically (a temporary file, then rename) and keeps its permissions. There is no automatic backup: if you want one, run `cp ~/.bashrc ~/.bashrc.bak` in Termux first.
- Avoid secrets in the command: it is stored as plain text in Omadesk's settings and in `~/.bashrc`. Sign in to CLI tools with their own login instead.

## Installing CLI Tools in Termux

Omadesk does **not** install or update CLI tools for you, and it ships no catalog or installer. Install them inside Termux like any other program, using the method each tool documents:

```bash
pkg update && pkg upgrade -y
pkg install fastfetch git nodejs-lts npm   # examples
npm install -g <package>                   # if the tool is published on npm
```

Each AI coding CLI (OpenCode, Claude Code, Codex, Grok, Pi, Antigravity, Gemini, Qwen, Crush, Aider, …) publishes its own install and sign-in instructions; follow those inside Termux. Some provide native Termux notes or community installers, and some are pure JavaScript/Python packages. Omadesk only launches the command you have installed.

## ADB Inside Termux

Termux can run its own `adb` client, independent from Omadesk's helper and pairing. This is useful for debugging, for pairing other devices, or when Omadesk's helper is offline:

```bash
pkg install android-tools
adb devices
```

To pair with this phone's own Wireless debugging (Developer options):

1. Turn on **Wireless debugging** and tap **Pair device with pairing code**. The dialog shows a **pairing port**; the Wireless debugging screen shows a different **connect port**.
2. In Termux: `adb pair 127.0.0.1:<pairing-port>` (or the address shown in the dialog) and enter the 6-digit code. Some `adb` versions also accept the code as an argument: `adb pair 127.0.0.1:<pairing-port> <code>`.
3. `adb connect 127.0.0.1:<connect-port>` using the Wireless debugging port (not the pairing port).
4. `adb devices` should list the phone. `adb shell` then gives you a normal shell on the phone as the Android `shell` user (the same identity Omadesk's helper runs as) - Termux itself keeps running as its own app user.

Termux's ADB keys live in Termux's home (`~/.android`), not in Omadesk's app storage. Revoke them under *Developer options → Wireless debugging → Paired devices* if you stop using them. Omadesk's helper is separate: it is already started by Omadesk and gives the desktop shell privileges without you pairing anything.

Termux's `adb` needs none of Omadesk's permissions. The `com.termux.permission.RUN_COMMAND` grant and `allow-external-apps` setting only matter when **Omadesk** sends commands to Termux through RUN_COMMAND; Termux's own `adb` client is a separate program with its own keys.

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| **Console says `HELPER SH` and the banner says Termux not installed** | Install Termux from F-Droid/GitHub (not the Play Store), open it once, then tap **Get Termux** / reopen the console. Omadesk never installs Termux for you. |
| **`Termux is out of date` / no output ever comes back** | Update Termux from F-Droid or GitHub. Very old builds (0.101) cannot return command results. |
| **`Omadesk is not allowed to run commands in Termux`** | Grant *Run commands in Termux*: tap **Grant**, or use Android Settings → Apps → Omadesk → Permissions, or `pm grant dev.omadesk com.termux.permission.RUN_COMMAND` (from Termux adb or the helper console with `!`). |
| **`Termux blocks external commands`** | Run the `allow-external-apps=true` line above in Termux, then `termux-reload-settings` and reopen Termux. The banner's **Fix** copies it. |
| **Nothing happens / "Termux refused the command intent"** | Open Termux once in the foreground, then retry. Some Android versions refuse background service starts until Termux has been opened. |
| **Command times out after 60 s** | It may still be running in Termux. Open Termux to watch or stop it, or use a real Termux session for long jobs. |
| **Auto-launch command does not run** | It only runs when a new interactive Termux shell starts: tap **Apply to .bashrc** in Settings, then open the Terminal (`Super+Enter`) or a new Termux session. Existing sessions keep the old `.bashrc`. |
| **`command not found` when the Termux shell starts** | The auto-launch command is not installed. Install it in Termux (for example `pkg install fastfetch`), or set the auto-launch command to empty / **None** and tap **Apply to .bashrc** to remove it. |
| **Termux shell prints errors on every start after setting auto-launch** | Check `~/.bashrc` in Termux with `bash -n ~/.bashrc` and fix or delete the `# >>> omadesk auto-launch >>>` block (or re-apply an empty command from Omadesk Settings). A typo in the block only affects new shells. |
| **Apply in Auto-launch does nothing** | Termux must be installed and *Run commands in Termux* granted; external commands must be allowed (or still unchecked, in which case the attempt reports the real state). Use **Test** / **How** in the Termux card, then retry. |
| **A `pkg` or CLI install in Termux is killed in the background** | Set Termux and Omadesk battery saver to **No restrictions**, keep the screen on for long installs, and optionally disable Android's phantom-process killer with `adb shell settings put global settings_enable_monitor_phantom_procs false` (a system-wide developer setting; restore it afterwards if you want). |
| **`adb: not found` in Termux** | `pkg install android-tools`. |
| **`adb pair`/`adb connect` refused** | Use the exact ports shown in the Wireless debugging dialog, keep the dialog open while pairing, and use `127.0.0.1` when the phone is pairing with itself. |
| **Helper shell offline** | Termux commands still work; privileged commands (`pm`, `settings`, …) need the helper. Reconnect it from Omadesk's setup screen or by re-pairing Wireless debugging (see [Getting Started](01-getting-started.md)). |
| **A pasted secret is in the console history** | Run `history clear` (or **Console history → Clear** in the Termux card). Commands that look like they contain an API key/token/password are not saved to history, but always clear if in doubt. |

## Privacy & Security

- **No telemetry.** Omadesk has no analytics, crash reporting, or tracking. The Termux integration adds no network access to Omadesk: it sends Android intents to Termux on the same device.
- **Termux is a separate app.** Omadesk cannot read Termux's private files, and Termux cannot read Omadesk's. Commands and results cross only through Termux's documented RUN_COMMAND intent and its result bundle.
- **CLI tools use their own accounts and network.** When you run OpenCode, Claude Code, or another tool, that program contacts its own vendor's servers with the credentials you sign in with inside Termux. Omadesk is not a proxy and never sees those credentials.
- **Auto-launch edits one file, only when you ask.** Tapping **Apply to .bashrc** rewrites `~/.bashrc` in Termux to hold the marked block; applying an empty command removes it. The command is plain text in Omadesk's settings - do not store secrets there.
- **Console history is local.** It is saved in Omadesk's preferences on the phone so `Up`/`Down` works. Secret-looking commands are skipped, and `history clear` deletes it. Termux's own shell history is separate and stays in Termux.
- **Keys stay put.** Termux's ADB keys, SSH keys, tunnels and API keys live in Termux's home directory; Omadesk's ADB pairing key lives in Omadesk's app-private storage. They are never exchanged.
- **The helper shell is more privileged than Termux.** `omadesk_shell` runs as the Android `shell` user, so `!` commands can change system settings; Termux runs as an ordinary app. Use the `!` override deliberately.

## See Also

- [Getting Started](01-getting-started.md) for Omadesk's own setup.
- [Hotkeys](03-hotkeys.md) for `Super+Enter`, `Super+Ctrl+Enter`, and the console shortcut.
- [Privacy & Troubleshooting](06-privacy-and-troubleshooting.md) for the network/privacy summary.
- Termux documentation: <https://github.com/termux/termux-app/wiki>
- Termux RUN_COMMAND intent: <https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent>
