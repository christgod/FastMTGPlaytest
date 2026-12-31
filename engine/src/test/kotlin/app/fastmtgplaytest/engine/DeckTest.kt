package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DeckTest {
    @Before fun start() = Support.start()

    @Test fun readsCommonListFormats() {
        val deck = DeckParser.parse("""
            Commander (1)
            1x Atraxa, Praetors' Voice (2X2) 190 *F* [Commander{top}] ^Have,#37d67a^

            // Creatures
            4 Llanowar Elves
            2x Delver of Secrets
            Fire // Ice
            1 Wear/Tear
            3 Lim-Dûl's Vault
            1 Nonsense Card That Is Not Real

            SIDEBOARD:
            2 Naturalize
            SB: 1 Shock

            Maybeboard
            5 Forest
        """.trimIndent())
        assertEquals(listOf("Atraxa, Praetors' Voice"), deck.commanders.map { it.name })
        assertEquals(listOf("1 Nonsense Card That Is Not Real"), deck.unknown)
        assertEquals(mapOf("Llanowar Elves" to 4, "Delver of Secrets" to 2, "Fire // Ice" to 1, "Wear // Tear" to 1, "Lim-Dûl's Vault" to 3),
            deck.main.associate { it.second.name to it.first })
        assertEquals(3, deck.sideboard.sumOf { it.first })
        assertEquals(12, deck.size)
    }

    @Test fun findsAndAppliesACommander() {
        val text = "1 Ezuri, Renegade Leader\n99 Forest\n1 Not A Card\nSB: 2 Shock"
        assertEquals(listOf("Ezuri, Renegade Leader"), DeckParser.parse(text).possibleCommanders.map { it.name })
        val deck = DeckParser.parse(DeckParser.parse(text).textWithCommander("Ezuri, Renegade Leader"))
        assertEquals(1, deck.commanders.size); assertEquals(100, deck.size)
        assertEquals(1, deck.unknown.size); assertEquals(2, deck.sideboard.sumOf { it.first })
        assertNull(deck.problem(commander = true))
        assertNotNull(DeckParser.parse("40 Forest").problem(commander = true))
    }

    @Test fun countsDeckStatistics() {
        val stats = DeckStats.of(DeckParser.parse("""
            4 Llanowar Elves
            2 Sol Ring
            4 Lightning Bolt
            1 Craterhoof Behemoth
            2 Birds of Paradise
            3 Dockside Extortionist
            1 Dryad Arbor
            1 Command Tower
            1 Boros Signet
            10 Forest
            6 Mountain
        """.trimIndent()))
        assertEquals(35, stats.cards)
        assertEquals(18, stats.lands)
        assertEquals("rocks and mana creatures; not Dockside, whose Treasures make the mana", 9, stats.manaCards)
        assertEquals(listOf(0, 12, 4, 0, 0, 0, 0, 1), stats.curve)
        assertEquals((12 * 1 + 4 * 2 + 8) / 17.0, stats.averageCost, 1e-9)
        val types = stats.types.toMap()
        assertEquals(10, types["Creature"]); assertEquals(4, types["Instant"]); assertEquals(3, types["Artifact"]); assertEquals(18, types["Land"])
        assertEquals(stats.cards, types.values.sum())
        val green = stats.colors.first { it.color == 'G' }
        assertEquals(4 + 3 + 2, green.symbols)
        assertEquals("Elves, Birds, Dryad Arbor, Tower, Forests", 4 + 2 + 1 + 1 + 10, green.sources)
        assertEquals(7, stats.colors.first { it.color == 'R' }.symbols)
    }

    @Test fun openingHandChance() {
        // 24 lands in 60: 2 to 4 lands in the opening seven, a well-known 77.7 %.
        val chance = (2..4).sumOf { DeckStats.hypergeometric(60, 24, 7, it) }
        assertEquals(0.777, chance, 0.005)
        assertEquals(1.0, (0..7).sumOf { DeckStats.hypergeometric(60, 24, 7, it) }, 1e-9)
    }

    @Test fun storesDecksUnderAnyName() {
        val dir = java.nio.file.Files.createTempDirectory("decks").toFile()
        val store = DeckStore(dir)
        store.save(DeckList("Örk / Boros: 50%?", "4 Shock")); store.save(DeckList("a", "x"))
        assertEquals(listOf("a", "Örk / Boros: 50%?"), store.all().map { it.name })
        store.delete("a"); assertFalse(store.exists("a")); assertTrue(store.exists("Örk / Boros: 50%?"))
        dir.deleteRecursively()
    }
}
