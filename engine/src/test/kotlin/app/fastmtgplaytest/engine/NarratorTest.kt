package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Test

class NarratorTest : Games() {
    /** A whole game, with the pauses on but very short. */
    @Test fun showsPlaysFightsAndDamage() {
        val moments = java.util.Collections.synchronizedList(mutableListOf<Moment>())
        val links = java.util.Collections.synchronizedSet(mutableSetOf<LinkKind>())
        val early = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (seed in 1..3) {
            val duel = Duel.start(deck(TestDecks.BLUE), deck(TestDecks.RED), false, Opponent.ForgeAi)
            duel.table.tempo = .02
            duel.table.onMoment = { m ->
                moments += m
                val s = duel.table.state.value
                links += s.links.map { it.kind }
                // Everything that is hit is still on the table while the damage is shown.
                if (m is Moment.Strike) m.hits.filter { !it.player }.forEach { hit ->
                    if (listOfNotNull(s.you, s.opponent).none { p -> p.battlefield.any { it.id == hit.to } }) early += "$hit turn ${s.turn}"
                }
            }
            val end = AutoUser(duel, 30, seed).play()
            assertNull(end.crash); assertNotNull("stuck in turn ${end.turn} ${end.prompt}", end.result)
            duel.close()
            assertNull(duel.table.state.value.moment)
        }
        val played = moments.filterIsInstance<Moment.Played>(); val hits = moments.filterIsInstance<Moment.Strike>().flatMap { it.hits }
        println("${played.size} plays, ${hits.size} hits, links $links, early $early")
        played.take(6).forEach { println("${it.who} ${it.action} ${it.card.name} -> ${it.targets}: ${it.text}") }
        assertTrue(played.isNotEmpty() && played.none { it.yours || it.card.hidden })
        assertTrue(played.any { it.action == "casts" && it.targets.isNotEmpty() })
        assertTrue(hits.any { it.combat && it.player }); assertTrue(hits.any { !it.combat })
        assertTrue("$links", links.containsAll(listOf(LinkKind.ATTACK, LinkKind.TARGET)))
        assertTrue("$early", early.isEmpty())
    }

    @Test fun showsWhatClaudeHasInMind() {
        val inner = FakeClaude(3)
        val claude = object : Brain { override val strategy = "Burn them."; override fun decide(question: Question) = inner.decide(question) }
        val duel = Duel.start(deck(TestDecks.BLUE), deck(TestDecks.RED), false, Opponent.Claude(claude))
        val end = AutoUser(duel, 30, 1).play()
        duel.close()
        assertEquals(setOf("Claude"), end.plans.keys); assertEquals(end.opponent?.name, "Claude")
        assertEquals("Burn them.", end.plans.getValue("Claude").strategy); assertNotNull(end.step)
    }

    /** A spell being paid for is neither in its old zone nor on the stack, but must stay visible. */
    @Test fun showsTheSpellBeingPaidFor() {
        val duel = Duel.start(deck(TestDecks.GREEN_COMMANDER, true), deck(TestDecks.GREEN_COMMANDER, true), true, Opponent.ForgeAi)
        val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>()); val wrong = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val watcher = kotlin.concurrent.thread(isDaemon = true) {
            while (!duel.table.closed) {
                val s = duel.table.state.value
                s.casting?.let { c ->
                    seen += c.name + if (c.commander) " (commander)" else ""
                    if (c.hidden || s.stack.any { it.card?.id == c.id } || listOfNotNull(s.you, s.opponent).any { p -> (p.hand + p.battlefield + p.command + p.graveyard).any { it.id == c.id } }) wrong += c.name
                }
                Thread.sleep(1)
            }
        }
        val end = AutoUser(duel, 30, 2).play()
        duel.close(); watcher.join(1000)
        // How many spells there are depends on the draw, but each one that was cast must have been seen.
        val cast = end.log.mapNotNull { Regex("^You cast (.+?)(?: \\(\\d+\\))?(?: targeting .*)?$").find(it.lines().first())?.groupValues?.get(1) }.toSet()
        println("turn ${end.turn} ${end.result}, cast $cast, paid for $seen, wrong $wrong")
        assertNull(end.crash); assertTrue("$seen", seen.isNotEmpty()); assertTrue("$wrong", wrong.isEmpty())
        assertEquals(emptySet<String>(), cast - seen.map { it.removeSuffix(" (commander)") }.toSet())
    }
}
