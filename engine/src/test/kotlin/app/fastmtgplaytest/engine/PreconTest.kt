package app.fastmtgplaytest.engine

import org.junit.Assert.*
import org.junit.Test

class PreconTest : Games() {
    private val precons by lazy { val t = System.nanoTime(); Precons.load(Support.dir).also { println("${it.size} precons in ${(System.nanoTime() - t) / 1_000_000} ms") } }

    @Test fun everyPreconIsComplete() {
        assertEquals(186, precons.size)
        assertEquals(186, precons.map { it.name }.toSet().size)
        val wrong = precons.mapNotNull { p ->
            val deck = DeckParser.parse(p.text)
            deck.problem(commander = true)?.let { println("not legal: ${p.name}: $it") }
            if (deck.size == 100 && deck.commanders.size in 1..2 && deck.unknown.isEmpty() && deck.sideboard.isEmpty() && p.set.length > 3) null
            else "${p.name} (${p.set}): ${deck.size} cards, ${deck.commanders.size} commanders, unknown ${deck.unknown}"
        }
        assertEquals(emptyList<String>(), wrong)
        println(precons.take(3).map { it.copy(text = "") })
    }

    @Test fun findsPrecons() {
        fun find(s: String) = precons.filter { it.matches(s) }.map { it.name }
        assertEquals(listOf("Urza's Iron Alliance"), find("urzas iron"))
        assertEquals(setOf("Breed Lethality (2016)", "Breed Lethality (2018)"), find("breed lethality").toSet())
        assertEquals("WUBG", precons.single { it.name == "Breed Lethality (2016)" }.colors)
        assertTrue(find("tarkir 2025").size == 5)
    }

    @Test fun filtersByColourAndSorts() {
        fun find(colors: String, exact: Boolean) = precons.filter { it.hasColors(colors.toSet(), exact) }
        assertEquals(186, find("", true).size)
        assertTrue(find("BG", true).isNotEmpty() && find("BG", true).all { it.colors == "BG" })
        assertTrue(find("BG", false).size > find("BG", true).size && find("BG", false).all { 'B' in it.colors && 'G' in it.colors })
        assertTrue(find("WUBRG", true).any { it.name == "Painbow" })
        assertTrue(find("C", true).any { it.name == "Eldrazi Unbound" } && find("C", false).all { it.colors.isEmpty() })
        assertEquals(4, precons.single { it.name == "Elven Empire" }.cost) // Lathril, 2BG
        val sorted = precons.sortedWith(Precon.Sort.COST.order).map { it.cost }
        assertEquals(sorted.sorted(), sorted); assertTrue(sorted.first() in 1..3 && sorted.last() >= 7)
    }

    @Test fun preconsCanBePlayed() {
        val (a, b) = listOf("Abzan Armor", "Elven Empire").map { n -> precons.single { it.name == n }.text }
        play(a, b, true, Opponent.ForgeAi)
    }
}
