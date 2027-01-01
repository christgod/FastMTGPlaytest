package app.fastmtgplaytest.engine

import forge.game.zone.ZoneType
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Whole games between an automatic user and an opponent. One class per group, since classes run in parallel. */
abstract class Games {
    @Before fun start() = Support.start()

    protected fun deck(text: String, commander: Boolean = false) = DeckParser.parse(text).also { assertEquals(emptyList<String>(), it.unknown) }.toForge("test", commander)

    protected fun play(a: String, b: String, commander: Boolean, opponent: Opponent, seed: Int = 1): TableUi {
        val duel = Duel.start(deck(a, commander), deck(b, commander), commander, opponent)
        val user = AutoUser(duel, 30, seed)
        val end = user.play()
        println("turn ${end.turn}, ${end.result}, life ${end.you?.life}/${end.opponent?.life}, asks ${user.asks}")
        if (end.result == null || end.crash != null) fail("${end.crash?.let { "crashed" } ?: "stuck"}: turn ${end.turn} ${end.phase} prompt=${end.prompt} ok=${end.ok}/${end.okEnabled} cancel=${end.cancel}/${end.cancelEnabled} ask=${end.ask?.title}\n" + end.log.takeLast(15).joinToString("\n") +
            "\n" + Thread.getAllStackTraces().filter { end.crash == null }.filter { it.key.name.startsWith("Game") || it.key.name.startsWith("Forge") }.map { "${it.key.name}\n  " + it.value.take(25).joinToString("\n  ") }.joinToString("\n"))
        duel.close()
        return end
    }
}

class GameTest : Games() {
    @Test fun fullGameAgainstForgeAi() { assertTrue(play(TestDecks.RED, TestDecks.BLUE, false, Opponent.ForgeAi).turn > 2) }

    @Test fun forgeTakesOverWhenClaudeFails() {
        // Every other request fails; AutoUser then picks "Try again" or Forge's AI.
        play(TestDecks.RED, TestDecks.BLUE, false, Opponent.Claude(FakeClaude(9) { it % 2 == 0 }), 4)
    }

    @Test fun leavingEndsTheGame() {
        val duel = Duel.start(deck(TestDecks.RED), deck(TestDecks.BLUE), false, Opponent.ForgeAi)
        AutoUser(duel, 2).play()
        duel.close()
        val end = System.currentTimeMillis() + 10_000
        while (!duel.game.isGameOver && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(duel.game.isGameOver)
    }
}

class ClaudeGameTest : Games() {
    @Test fun fullGamesAgainstClaude() {
        val questions = mutableListOf<Question>()
        for (seed in 1..2) {
            val claude = FakeClaude(seed)
            play(TestDecks.BLUE, TestDecks.RED, false, Opponent.Claude(claude), seed)
            println("${claude.questions.size} questions"); claude.questions.groupBy { it.text.take(28) }.forEach { println("  ${it.value.size} ${it.key}") }
            questions += claude.questions
        }
        // In a single game Claude may never have a creature that can attack.
        assertTrue(questions.any { it.text.startsWith("Declare attackers") })
        assertTrue(questions.any { "target" in it.text && it.options.any { o -> o.startsWith("the opponent") } })
    }
}

class ClaudeCommanderTest : Games() {
    @Test fun commanderGameAgainstClaude() {
        val claude = FakeClaude(3)
        val end = play(TestDecks.GREEN_COMMANDER, TestDecks.GREEN_COMMANDER, true, Opponent.Claude(claude))
        assertTrue(claude.questions.first().situation.contains("40 life"))
        assertTrue(claude.questions.any { q -> q.options.any { it.startsWith("Cast Ezuri, Renegade Leader from command") } })
        assertNotNull(end.you)
        println("${claude.questions.size} questions, longest ${claude.questions.maxOf { it.situation.length }}, deck ${claude.questions[0].deck.length}")
        println(ClaudeBrain.prompt(claude.questions[claude.questions.size * 2 / 3]))
    }
}

class HiddenCardsTest : Games() {
    @Test fun claudeNeverSeesHiddenCards() {
        val claude = object : Brain {
            lateinit var duel: Duel
            val inner = FakeClaude(5); var checked = 0
            override fun decide(question: Question): Decision {
                if (::duel.isInitialized) {
                    val you = duel.game.players.first { it.name == "You" }
                    val hidden = you.getCardsIn(ZoneType.Hand) + you.getCardsIn(ZoneType.Library)
                    val seen = you.game.getCardsIn(listOf(ZoneType.Battlefield, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Stack)).map { it.name }.toSet()
                    val text = question.situation.substringBefore("SINCE YOUR LAST") + question.options
                    for (card in hidden) {
                        assertFalse("#${card.id} ${card.name} leaked", "#${card.id} " in text)
                        if (card.name !in seen && !card.isBasicLand) assertFalse("${card.name} leaked", card.name in text)
                    }
                    checked++
                }
                return inner.decide(question)
            }
        }
        val duel = Duel.start(deck(TestDecks.BLUE), deck(TestDecks.RED), false, Opponent.Claude(claude))
        claude.duel = duel
        AutoUser(duel, 30).play()
        duel.close()
        assertTrue("checked ${claude.checked}", claude.checked > 10)
    }
}

class SearchTest : Games() {
    @Test fun searchingTheLibraryAsksTheUser() {
        val duel = Duel.start(deck(TestDecks.SEARCH), deck(TestDecks.BLUE), false, Opponent.ForgeAi)
        val user = AutoUser(duel, 20)
        val end = user.play()
        duel.close()
        user.picks.distinctBy { it.title }.forEach { p -> println("${p.min}..${p.max} '${p.title}' ${p.options.size}: ${p.options.groupingBy { it.label }.eachCount()}") }
        println(end.log.filter { "search" in it.lowercase() || "Forest" in it }.takeLast(8))
        val search = user.picks.first { p -> p.max > 0 && p.options.count { it.label == "Forest" } > 5 }
        assertTrue(search.browse)
        assertTrue(search.others.any { it.name == "Cultivate" } && search.others.none { it.hidden || it.land && it.name == "Forest" })
        // Only what can be taken, then everything, with equal cards in one row.
        assertEquals(listOf("Forest"), search.rows("", Ask.Sort.NAME, false).map { it.card.name })
        val all = search.rows("", Ask.Sort.NAME, true)
        assertEquals(all.map { it.card.name }.distinct().sorted(), all.map { it.card.name })
        assertEquals(search.options.size + search.others.size, all.sumOf { it.count })
        assertEquals(listOf("Worldly Tutor"), search.rows("worldly", Ask.Sort.NAME, true).map { it.card.name })
        assertEquals("Llanowar Elves", search.rows("creature elf", Ask.Sort.TYPE, true).single().card.name)
        val costs = search.rows("", Ask.Sort.COST, true).filter { !it.card.land }.map { Ask.manaValue(it.card.cost) }
        assertEquals(costs.sorted(), costs); assertEquals(3, costs.last())
    }
}
