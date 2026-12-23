package dev.omadesk.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchCommandTest {
    private fun parse(query: String) = Search.parseCommand(query)

    @Test
    fun cliCommandsOpenTermux() {
        val row = parse("opencode").single()
        assertEquals(Search.CommandKind.TERMUX, row.kind)
        assertEquals("Open OpenCode", row.title)
        assertEquals("Termux", row.hint)
        assertEquals("opencode", row.command)

        assertEquals("grok", parse("gro").single().command)
        assertEquals("Open Grok CLI", parse("grok").single().title)
        assertEquals("fastfetch", parse("fastfetch").single().command)
        assertEquals("claude", parse("claude").single().command)
        assertEquals("codex", parse("codex").single().command)
        assertEquals("pi", parse("pi").single().command)
        // The verb is case-insensitive; the command keeps its canonical spelling.
        assertEquals("opencode", parse("OPENCODE").single().command)
    }

    @Test
    fun exactCommandWithArgumentsKeepsTheWholeLine() {
        val row = parse("opencode run hello").single()
        assertEquals(Search.CommandKind.TERMUX, row.kind)
        assertEquals("opencode run hello", row.command)
        assertEquals("Open OpenCode", row.title)
    }

    @Test
    fun terminalConsoleAndBuiltinsMapToRows() {
        assertEquals(Search.CommandKind.TERMUX, parse("terminal").single().kind)
        assertEquals("", parse("terminal").single().command)
        assertEquals("Terminal", parse("terminal").single().title)
        assertEquals("Termux", parse("terminal").single().hint)

        assertEquals(Search.CommandKind.TOGGLE_CONSOLE, parse("console").single().kind)
        assertEquals("Open console", parse("console").single().title)
        assertEquals("Console", parse("console").single().hint)

        assertEquals("shell helper", parse("shell helper").single().command)
        assertEquals("Switch console to helper shell", parse("shell helper").single().title)
        assertEquals("shell termux", parse("shell termux").single().command)
        assertEquals("shell auto", parse("shell auto").single().command)
        assertEquals("shell", parse("shell").single().command)
        assertEquals("Show the console shell", parse("shell").single().title)
        assertEquals("clear", parse("clear").single().command)
        assertEquals("history clear", parse("history clear").single().command)
        assertEquals("Clear console history", parse("history clear").single().title)
        assertEquals("termux", parse("termux").single().command)
        assertEquals("Termux status", parse("termux").single().title)
        assertEquals("help", parse("help").single().command)
    }

    @Test
    fun unknownGivesOneNoMatchRow() {
        val rows = parse("zzz")
        assertEquals(1, rows.size)
        assertEquals(Search.CommandKind.NO_MATCH, rows[0].kind)
        assertEquals("No command matches “zzz”", rows[0].title)
        assertEquals("Try > opencode", rows[0].hint)
    }

    @Test
    fun emptyQueryListsTheFixedCliList() {
        val rows = parse("")
        assertEquals(Search.MAX_COMMAND_RESULTS, rows.size)
        assertEquals("opencode", rows.first().command)
        assertTrue(rows.all { it.kind == Search.CommandKind.TERMUX })
        // The list is longer than the cap: the empty query shows the first rows only.
        assertTrue(Search.CLI_COMMANDS.size > Search.MAX_COMMAND_RESULTS)
    }

    @Test
    fun commandResultsCarryHintsAndNeverTheWeb() {
        assertEquals("Termux", Search.commandResults("opencode").single().hint)
        assertEquals("Console", Search.commandResults("clear").single().hint)
        assertEquals("Console", Search.commandResults("console").single().hint)
        assertEquals("Try > opencode", Search.commandResults("zzz").single().hint)

        val rows = Search.results(">zzz")
        assertEquals(1, rows.size)
        assertEquals("No command matches “zzz”", rows[0].title)
        assertTrue(rows.none { it.hint == "Web" })
        // Normal mode keeps its web row.
        assertTrue(Search.results("zzz").any { it.hint == "Web" })
    }

    @Test
    fun calculatorStillWorksOutsideCommandMode() {
        assertEquals(50.0, Search.calc("10 + 20 * 2")!!, 0.0)
        assertEquals(2.0, Search.calc("(1 + 3) / 2")!!, 0.0)
        assertEquals(null, Search.calc("42"))
        assertEquals(null, Search.calc("opencode"))
    }
}
