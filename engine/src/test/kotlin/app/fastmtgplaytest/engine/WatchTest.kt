package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Test

class WatchTest {
    /** While watching, plays must appear one after the other. */
    @Test fun playsAppearOneByOne() {
        Support.start()
        val deck = DeckParser.parse(TestDecks.GREEN_COMMANDER)
        val series = Series(listOf(Side("A", deck), Side("B", deck)), true, 1, 0.0)
        series.pause = 60; series.watching = true
        series.start()
        var last = emptySet<Int>(); val steps = mutableListOf<Int>(); var turn = 0
        val end = System.currentTimeMillis() + 40_000
        while (series.state.value.running && System.currentTimeMillis() < end) {
            val t = series.table.state.value
            val now = listOfNotNull(t.you, t.opponent).flatMap { it.battlefield }.map { it.id }.toSet()
            val new = now - last
            if (new.isNotEmpty()) { steps += new.size; if (new.size > 1) println("turn ${t.turn} ${t.phase}: ${new.size} at once: " + listOfNotNull(t.you, t.opponent).flatMap { it.battlefield }.filter { it.id in new }.map { it.name }) }
            last = now; turn = t.turn
            Thread.sleep(3)
        }
        series.stop()
        println("steps ${steps.groupingBy { it }.eachCount()}, turn $turn")
        assertTrue("$steps", steps.size > 8 && steps.count { it > 1 } <= steps.size / 5)
    }
}
