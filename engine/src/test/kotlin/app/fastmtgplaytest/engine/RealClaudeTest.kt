package app.fastmtgplaytest.engine

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Plays real, billed games with Haiku. Only runs when CLAUDE_KEY_FILE names a file with an API key. */
class RealClaudeTest {
    // One at a time, since the whole test run may take five minutes.
    @Test fun haikuAgainstForge() = play(TestDecks.RED, TestDecks.BLUE, false)
    @Test fun haikuPlaysCommander() = play(TestDecks.GREEN_COMMANDER, TestDecks.GREEN_COMMANDER, true)

    private fun play(mine: String, theirs: String, commander: Boolean) {
        val file = System.getenv("CLAUDE_KEY_FILE")?.let(::File)
        assumeTrue(file != null && file.exists())
        Support.start()
        lateinit var series: Series
        var cost = 0.0; var asked = 0; val times = mutableListOf<Long>()
        val claude = ClaudeBrain(file!!.readText().trim(), ClaudeModel.HAIKU, Effort.LOW) { cost = it; series.spent(0, it) }
        val brain = Brain { q ->
            val start = System.nanoTime()
            val d = claude.decide(q)
            times += (System.nanoTime() - start) / 1_000_000; asked++
            println("$asked. ${times.last()} ms $%.4f | ${q.text.take(110)} | ".format(cost) + (if (q.isNumber) "${d.choices}" else d.choices.joinToString("; ") { q.options.getOrElse(it) { "INVALID" }.take(70) }.ifEmpty { "none" } + " of ${q.options.size}") + (if (d.say.isEmpty()) "" else " | says: ${d.say}"))
            d
        }
        series = Series(listOf(Side("A", DeckParser.parse(mine), brain), Side("B", DeckParser.parse(theirs))), commander, 1, 0.5)
        series.start()
        val end = System.currentTimeMillis() + 270_000
        while (series.state.value.running && series.state.value.problem == null && System.currentTimeMillis() < end) Thread.sleep(50)
        val s = series.state.value
        series.stop()
        println("asked $asked, median ${times.sorted().getOrNull(times.size / 2)} ms, max ${times.maxOrNull()} ms, $%.4f".format(cost)); println(s)
        assertNull(s.problem); assertTrue(asked > 5)
    }
}
