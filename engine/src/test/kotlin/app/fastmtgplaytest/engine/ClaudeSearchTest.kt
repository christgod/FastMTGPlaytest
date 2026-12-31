package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Test

class ClaudeSearchTest {
    /** Whoever searches a library or looks at its top cards must see which cards they choose from. */
    @Test fun seesTheCardsItSearches() {
        Support.start()
        val claude = FakeClaude(2)
        val deck = DeckParser.parse("18 Forest\n2 Island\n6 Grizzly Bears\n15 Rampant Growth\n19 Commune with Nature")
        val series = Series(listOf(Side("A", deck, claude), Side("B", DeckParser.parse("60 Plains"))), false, 1, 5.0)
        series.start()
        val end = System.currentTimeMillis() + 45_000
        while (series.state.value.running && System.currentTimeMillis() < end && claude.questions.size < 400) Thread.sleep(20)
        series.stop()
        val questions = claude.questions.toList()
        for (name in listOf("Rampant Growth", "Commune with Nature")) {
            val asked = questions.filter { "Source: $name" in it.text }
            println("$name: ${asked.size} questions, e.g. ${asked.firstOrNull()?.text?.take(150)} -> ${asked.firstOrNull()?.options}")
        }
        val searches = questions.filter { q -> "Source: Rampant Growth" in q.text && q.options.any { "library" in it || "Forest" in it } }
        assertTrue("no look at the top cards", questions.any { q -> "Source: Commune with Nature" in q.text && q.options.any { it.startsWith("Grizzly Bears") } })
        assertTrue("no search happened", searches.isNotEmpty())
        questions.forEach { q -> assertTrue("${q.text} ${q.options}", q.options.none { "face-down" in it }) }
    }
}
