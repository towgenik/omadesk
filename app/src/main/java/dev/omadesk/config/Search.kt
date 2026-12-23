package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.ui.Icon
import dev.omadesk.wm.Desk

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * The non-app results of the start menu's search box: sums, phone settings pages, the web, and the
 * `>` command mode.
 */
object Search {
    class Result(val icon: Icon, val title: String, val hint: String, val action: (Desk) -> Unit)

    /** One CLI entry of the `>` mode and of the CLI launcher menu. */
    data class CliCommand(val command: String, val name: String)

    /**
     * The fixed CLI list both launcher surfaces offer. No asset, no catalog, no installer state:
     * each row simply runs [CliCommand.command] in a Termux window.
     */
    val CLI_COMMANDS = listOf(
        CliCommand("opencode", "OpenCode"),
        CliCommand("grok", "Grok CLI"),
        CliCommand("claude", "Claude Code"),
        CliCommand("codex", "Codex"),
        CliCommand("pi", "Pi"),
        CliCommand("agy", "Antigravity"),
        CliCommand("gemini", "Gemini"),
        CliCommand("qwen", "Qwen"),
        CliCommand("crush", "Crush"),
        CliCommand("aider", "Aider"),
        CliCommand("fastfetch", "Fastfetch"),
    )

    /** `>` mode never pads with web results: the list stays short and predictable. */
    const val MAX_COMMAND_RESULTS = 8

    private val settings = listOf(
        "Wi-Fi" to Settings.ACTION_WIFI_SETTINGS,
        "Bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "Display" to Settings.ACTION_DISPLAY_SETTINGS,
        "Sound and volume" to Settings.ACTION_SOUND_SETTINGS,
        "Battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "Apps" to Settings.ACTION_APPLICATION_SETTINGS,
        "Storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "Date and time" to Settings.ACTION_DATE_SETTINGS,
        "Language and keyboard" to Settings.ACTION_INPUT_METHOD_SETTINGS,
        "Developer options" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "Accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
    )

    /** All results for [query]. */
    fun results(query: String): List<Result> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (q.startsWith(">")) return commandResults(q.removePrefix(">").trim())
        val out = ArrayList<Result>()
        calc(q)?.let { v ->
            val shown = if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else "%.8f".format(v).trimEnd('0').trimEnd('.')
            out += Result(Icon.Equals, "$q = $shown", "Enter to copy") { d ->
                d.svc.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("result", shown))
                d.toast("Copied $shown")
            }
        }
        if ("omadesk settings".contains(q, ignoreCase = true) && q.length >= 2) {
            out += Result(Icon.Gear, "Omadesk settings", "Settings") { d -> d.launch(d.ctx.packageName) }
        }
        for ((name, action) in settings) {
            if (q.length >= 2 && name.contains(q, ignoreCase = true)) {
                out += Result(Icon.Gear, name, "Phone settings") { d -> d.startOnDesk(Intent(action)) }
            }
        }
        val looksLikeUrl = !q.contains(' ') && Regex("^[\\w-]+(\\.[\\w-]+)+(/.*)?$").matches(q.removePrefix("https://").removePrefix("http://"))
        if (looksLikeUrl) {
            val url = if (q.startsWith("http")) q else "https://$q"
            out += Result(Icon.Globe, "Open $q", "Website") { d -> d.startOnDesk(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
        out += Result(Icon.Globe, "Search the web for “$q”", "Web") { d ->
            d.startOnDesk(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
        }
        return out
    }

    /**
     * One launcher `>` row, pure and Desk-free so the grammar is unit tested: the UI maps it to a
     * [Result] action.
     */
    data class Command(
        val kind: CommandKind,
        val title: String,
        val hint: String,
        val command: String = "",
    )

    enum class CommandKind {
        /** Open [Command.command] in a Termux window; an empty command is the plain terminal. */
        TERMUX,

        /** Run [Command.command] in the Quake console (builtins and shell routing live there). */
        CONSOLE,

        /** Open or close the Quake console. */
        TOGGLE_CONSOLE,

        NO_MATCH,
    }

    /**
     * Parse the text after `>` (case-insensitive):
     *  - a CLI command or its prefix: a Termux row (`opencode`, `gro`, `fastfetch`, …);
     *  - `terminal`: the plain Termux window (Auto-launch decides what starts there);
     *  - `console`, `shell [helper|termux|auto]`, `termux`, `clear`, `history clear`, `help`:
     *    console rows;
     *  - an empty query lists the fixed CLI list, capped at [MAX_COMMAND_RESULTS].
     */
    fun parseCommand(query: String): List<Command> {
        val q = query.trim()
        val words = q.split(' ').filter { it.isNotEmpty() }
        val out = ArrayList<Command>()
        fun add(c: Command) {
            if (out.size < MAX_COMMAND_RESULTS) out += c
        }

        if (words.isEmpty()) {
            for (c in CLI_COMMANDS) add(termuxRow(c.command, c.name))
            return out
        }

        val verb = words[0].lowercase()
        val rest = words.drop(1).joinToString(" ")
        when {
            verb == "shell" && rest in setOf("helper", "termux", "auto") -> add(
                consoleRow(
                    "shell $rest",
                    when (rest) {
                        "helper" -> "Switch console to helper shell"
                        "termux" -> "Switch console to Termux"
                        else -> "Switch console to the automatic shell"
                    },
                ),
            )
            verb == "shell" && rest.isEmpty() -> add(consoleRow("shell", "Show the console shell"))
            verb == "history" && rest == "clear" -> add(consoleRow("history clear", "Clear console history"))
            verb == "clear" && rest.isEmpty() -> add(consoleRow("clear", "Clear the console"))
            verb == "help" && rest.isEmpty() -> add(consoleRow("help", "Console help"))
            verb == "termux" && rest.isEmpty() -> add(consoleRow("termux", "Termux status"))
            verb == "console" && rest.isEmpty() -> add(Command(CommandKind.TOGGLE_CONSOLE, "Open console", "Console"))
            verb == "terminal" && rest.isEmpty() -> add(termuxRow("", "Terminal"))
            else -> {
                val exact = CLI_COMMANDS.firstOrNull { it.command == verb }
                if (exact != null) {
                    add(if (rest.isEmpty()) termuxRow(exact.command, exact.name) else termuxRow("$verb $rest", exact.name))
                } else {
                    val matches = CLI_COMMANDS.filter {
                        it.command.startsWith(verb) || it.name.contains(q, ignoreCase = true)
                    }
                    if (matches.isEmpty()) add(noMatchRow(q))
                    else for (c in matches) add(termuxRow(c.command, c.name))
                }
            }
        }
        return out
    }

    /** [parseCommand] rendered as launcher rows. */
    fun commandResults(query: String): List<Result> = parseCommand(query).map { c ->
        when (c.kind) {
            CommandKind.TERMUX -> Result(Icon.Play, c.title, c.hint) { d ->
                d.openTerminal(c.command.ifEmpty { null })
            }
            CommandKind.CONSOLE -> Result(Icon.Search, c.title, c.hint) { d ->
                d.runConsoleCommand(c.command)
            }
            CommandKind.TOGGLE_CONSOLE -> Result(Icon.Search, c.title, c.hint) { d -> d.toggleQuake() }
            CommandKind.NO_MATCH -> Result(Icon.Search, c.title, c.hint) { d -> d.updateAppsQuery(">") }
        }
    }

    private fun termuxRow(command: String, name: String) =
        Command(CommandKind.TERMUX, if (command.isEmpty()) "Terminal" else "Open $name", "Termux", command)

    private fun consoleRow(command: String, title: String) =
        Command(CommandKind.CONSOLE, title, "Console", command)

    private fun noMatchRow(term: String) =
        Command(CommandKind.NO_MATCH, "No command matches “$term”", "Try > opencode")

    /** Type [command] into the Quake console and run it: the console owns builtins and routing. */
    private fun Desk.runConsoleCommand(command: String) {
        showQuake()
        quakeInput = command
        quakeSubmit()
    }

    /** Evaluates + - * / ^ % and brackets. Null if the text is not a sum (or is just a number). */
    fun calc(text: String): Double? {
        val s = text.replace(" ", "").replace(',', '.').replace('×', '*').replace('÷', '/')
        if (s.isEmpty() || s.length > 256 || !s.any { it in "+-*/^%" } || !s.all { it.isDigit() || it in "+-*/^%.()" }) return null
        var i = 0
        var depth = 0
        fun enter() {
            depth++
            if (depth > 64) throw IllegalArgumentException("too deep")
        }
        fun leave() { depth-- }
        fun expr(): Double {
            fun atom(): Double {
                enter()
                try {
                    if (i < s.length && s[i] == '(') { i++; val v = expr(); if (i < s.length && s[i] == ')') i++ else throw IllegalArgumentException(); return v }
                    if (i < s.length && s[i] == '-') { i++; return -atom() }
                    val start = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                    if (start == i) throw IllegalArgumentException()
                    var v = s.substring(start, i).toDouble()
                    if (i < s.length && s[i] == '%') { i++; v /= 100 }
                    return v
                } finally {
                    leave()
                }
            }
            fun power(): Double {
                val bases = ArrayList<Double>()
                bases.add(atom())
                while (i < s.length && s[i] == '^') {
                    i++
                    if (bases.size >= 64) throw IllegalArgumentException("too deep")
                    bases.add(atom())
                }
                var value = bases[bases.size - 1]
                for (idx in bases.size - 2 downTo 0) {
                    value = Math.pow(bases[idx], value)
                }
                return value
            }
            fun term(): Double {
                var v = power()
                while (i < s.length && (s[i] == '*' || s[i] == '/')) { val op = s[i++]; val r = power(); v = if (op == '*') v * r else v / r }
                return v
            }
            var v = term()
            while (i < s.length && (s[i] == '+' || s[i] == '-')) { val op = s[i++]; val r = term(); v = if (op == '+') v + r else v - r }
            return v
        }
        return try {
            val v = expr()
            if (i != s.length || v.isNaN() || v.isInfinite()) null else v
        } catch (_: Throwable) { null }
    }
}
