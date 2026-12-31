package app.fastmtgplaytest.engine

import forge.card.CardRules
import forge.card.CardType

/** Numbers for the deck screen. Counts are cards, commanders included. */
data class DeckStats(
    val cards: Int,
    /** Non-land cards by mana value 0, 1, ... 6 and 7 or more. */
    val curve: List<Int>,
    val averageCost: Double,
    val lands: Int,
    /** Non-land cards that can make mana, such as mana rocks and mana creatures. */
    val manaCards: Int,
    /** Cards by type; a card with two types counts once, as the first that matches. */
    val types: List<Pair<String, Int>>,
    /** Per colour letter: mana symbols in costs, and cards that can produce that colour. */
    val colors: List<ColorStat>,
    /** Chance of 2 to 4 lands in the opening seven. */
    val goodHand: Double,
) {
    data class ColorStat(val color: Char, val symbols: Int, val sources: Int)

    companion object {
        private val order = listOf(CardType.CoreType.Creature, CardType.CoreType.Planeswalker, CardType.CoreType.Battle,
            CardType.CoreType.Instant, CardType.CoreType.Sorcery, CardType.CoreType.Artifact, CardType.CoreType.Enchantment)

        fun of(deck: ParsedDeck): DeckStats {
            val library = deck.main.map { it.first to it.second.rules }
            val all = library + deck.commanders.map { 1 to it.rules }
            val spells = all.filter { !it.second.type.isLand }
            fun List<Pair<Int, CardRules>>.count() = sumOf { it.first }
            val lands = all.filter { it.second.type.isLand }.count()
            val size = library.count()
            return DeckStats(
                cards = all.count(),
                curve = (0..7).map { cost -> spells.filter { it.second.manaCost.cmc.coerceAtMost(7) == cost }.count() },
                averageCost = if (spells.isEmpty()) 0.0 else spells.sumOf { it.first * it.second.manaCost.cmc }.toDouble() / spells.count(),
                lands = lands,
                manaCards = spells.filter { produces(it.second).isNotEmpty() }.count(),
                types = listOf("Land" to lands) + order.map { type ->
                    type.name to spells.filter { (_, r) -> order.first { t -> r.type.hasType(t) || t == order.last() } == type }.count()
                },
                colors = "WUBRGC".map { c ->
                    ColorStat(c, spells.sumOf { (n, r) -> n * symbols(r, c) }, all.filter { c in produces(it.second) }.count())
                }.filter { it.symbols > 0 || it.color == 'C' && it.sources > 0 }, // a Command Tower doesn't make a green deck white
                goodHand = (2..4).sumOf { hypergeometric(size, library.filter { it.second.type.isLand }.count(), 7, it) },
            )
        }

        private val brace = Regex("""\{([^}]+)\}""")

        private fun symbols(rules: CardRules, color: Char) =
            brace.findAll(rules.manaCost.toString()).count { color in it.groupValues[1].split("/").joinToString("") }

        private val add = Regex("""[Aa]dds? ([^.]*)""")
        private val basics = mapOf("Plains" to 'W', "Island" to 'U', "Swamp" to 'B', "Mountain" to 'R', "Forest" to 'G')

        /** Colours of mana a card can make, read from its rules text and basic land types. */
        internal fun produces(rules: CardRules): Set<Char> {
            val found = basics.filterKeys { rules.type.hasSubtype(it) }.values.toMutableSet()
            // Reminder text describes what a token such as a Treasure does, not what the card itself does.
            val text = rules.oracleText.replace("\\n", "\n").replace(Regex("""\([^)]*\)"""), "").replace(Regex("\"[^\"]*\""), "")
            for (match in add.findAll(text)) {
                val what = match.groupValues[1]
                brace.findAll(what).forEach { m -> found += m.groupValues[1].filter { it in "WUBRGC" }.toList() }
                if (Regex("any (one )?color|any combination of colors|any type|chosen color|commander's color identity").containsMatchIn(what)) found += "WUBRG".toList()
            }
            return found
        }

        internal fun hypergeometric(size: Int, hits: Int, draws: Int, wanted: Int): Double {
            if (size < draws) return 0.0
            fun choose(n: Int, k: Int): Double = if (k < 0 || k > n) 0.0 else (1..k).fold(1.0) { acc, i -> acc * (n - k + i) / i }
            return choose(hits, wanted) * choose(size - hits, draws - wanted) / choose(size, draws)
        }
    }
}
