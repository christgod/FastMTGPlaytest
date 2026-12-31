package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SeriesTest {
    @Before fun start() = Support.start()

    private val red by lazy { DeckParser.parse(TestDecks.RED) }
    private val blue by lazy { DeckParser.parse(TestDecks.BLUE) }

    private fun wait(series: Series, seconds: Int = 45): SeriesUi {
        val end = System.currentTimeMillis() + seconds * 1000
        while (series.state.value.running && System.currentTimeMillis() < end) Thread.sleep(20)
        return series.state.value.also { println(it.copy(results = emptyList())); it.results.forEach(::println); assertFalse("still running", it.running) }
    }

    @Test fun forgePlaysItself() {
        val series = Series(listOf(Side("Red", red), Side("Blue", blue)), false, 4, 0.0)
        series.start()
        val end = wait(series)
        assertEquals(listOf("Red", "Blue"), end.names)
        assertEquals(4, end.valid.size); assertEquals(listOf(0, 1, 0, 1), end.results.map { it.first })
        assertEquals(4, end.wins(0) + end.wins(1) + end.draws)
        end.valid.filter { it.reason == "Life reached 0" }.forEach { assertTrue("$it", it.life[1 - it.winner!!] <= 0 && it.life[it.winner!!] > 0) }
        assertTrue(end.valid.all { it.turns > 2 }); assertNull(end.ended)
    }

    @Test fun commanderSeriesCanBeWatched() {
        val deck = DeckParser.parse(TestDecks.GREEN_COMMANDER)
        val series = Series(listOf(Side("Elves", deck), Side("Elves", deck)), true, 1, 0.0)
        series.pause = 5; series.watching = true
        series.start()
        val seen = mutableSetOf<String>(); val turns = mutableSetOf<Int>()
        val end = System.currentTimeMillis() + 45_000
        while (series.state.value.running && System.currentTimeMillis() < end) {
            val t = series.table.state.value
            t.you?.let { seen += it.name; turns += t.turn; assertTrue(it.hand.none { c -> c.hidden }) }
            t.opponent?.let { seen += it.name; assertTrue(it.hand.all { c -> c.hidden }) }
            Thread.sleep(5)
        }
        assertEquals(setOf("Elves 1", "Elves 2"), seen); assertTrue("$turns", turns.size > 3)
        assertEquals(1, wait(series).valid.size)
    }

    @Test fun claudeAgainstForge() {
        val claude = FakeClaude(4)
        val series = Series(listOf(Side("Red", red, claude), Side("Blue", blue)), false, 2, 5.0)
        series.start()
        val end = wait(series)
        assertEquals(listOf("Claude", "Forge AI"), end.names); assertEquals(2, end.valid.size)
        assertTrue(claude.questions.size > 10 && claude.questions.none { "Blue" in it.situation }); assertEquals(0, end.steppedIn)
    }

    @Test fun stopsAtTheBudget() {
        lateinit var series: Series
        val inner = FakeClaude(4); var asked = 0
        val brain = Brain { q -> asked++; series.spent(0, asked * 0.1); inner.decide(q) }
        series = Series(listOf(Side("Red", red, brain), Side("Blue", blue)), false, 50, 0.95)
        series.start()
        val end = wait(series)
        assertEquals("Stopped at your limit of $0.95", end.ended); assertEquals(10, asked)
    }

    @Test fun problemsPauseTheSeries() {
        var fail = true
        val inner = FakeClaude(4)
        val series = Series(listOf(Side("Red", red, Brain { q -> if (fail) throw BrainException("No connection to Claude.") else inner.decide(q) }), Side("Blue", blue)), false, 30, 5.0)
        series.start()
        fun until(what: (SeriesUi) -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!what(series.state.value)) { assertTrue("timeout", System.currentTimeMillis() < end); Thread.sleep(5) } }
        until { it.problem == "No connection to Claude." }
        fail = false; series.retry()
        until { it.results.isNotEmpty() }
        series.stop()
        val end = wait(series)
        assertEquals("Stopped", end.ended); assertTrue(end.results.size < 30); assertNull(end.problem)
    }

    @Test fun countsStatistics() {
        fun game(winner: Int?, first: Int, broken: Boolean = false) = GameResult(winner, first, 8, 1.0, "", listOf(5, 0), listOf(0, 0), broken)
        val ui = SeriesUi(listOf("a", "b"), 10, listOf(game(0, 0), game(0, 1), game(0, 0), game(1, 1), game(null, 0), game(null, 1, true)))
        assertEquals(3, ui.wins(0)); assertEquals(1, ui.wins(1)); assertEquals(1, ui.draws); assertEquals(5, ui.valid.size)
        assertEquals(2 to 3, ui.winsGoingFirst(0)); assertEquals(1 to 2, ui.winsGoingFirst(1))
        val range = ui.likely(0)!! // 3 of 4: Wilson gives 30% to 95%
        assertEquals(0.301, range.start, 0.001); assertEquals(0.954, range.endInclusive, 0.001)
        assertNull(SeriesUi(listOf("a", "b"), 10).likely(0))
    }
}
