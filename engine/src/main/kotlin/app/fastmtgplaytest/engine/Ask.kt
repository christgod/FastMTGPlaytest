package app.fastmtgplaytest.engine

import java.util.concurrent.CompletableFuture

/** A question to the user that blocks the game until it is answered. */
sealed class Ask(val title: String, val card: CardUi?) {
    /** [zone] is where the card is, if the options come from several places. */
    class Option(val label: String, val card: CardUi? = null, val zone: String = "")

    /** Pick [min]..[max] options. With [ordered] the order of picking matters. */
    class Pick(title: String, val options: List<Option>, val min: Int, val max: Int, val ordered: Boolean = false,
        val preselected: List<Int> = emptyList(), card: CardUi? = null,
        /** Cards the user sees as well but can't pick, such as the rest of a searched library. */
        val others: List<CardUi> = emptyList()) : Ask(title, card) {
        internal val answer = CompletableFuture<List<Int>?>()

        /** Whether this is a pile of cards to search and sort rather than a short question. */
        val browse = !ordered && options.all { it.card != null } && (others.isNotEmpty() || options.size > 8)

        /** The cards that match [search], sorted, with identical ones in one row. */
        fun rows(search: String, sort: Sort, withOthers: Boolean): List<Row> {
            class Entry(val index: Int?, val card: CardUi, val zone: String)
            val all = options.mapIndexed { i, o -> Entry(i, o.card!!, o.zone) } + if (withOthers) others.map { Entry(null, it, "") } else emptyList()
            return all.groupBy { Triple(it.card.copy(id = 0), it.zone, it.index != null) }.values
                .map { same -> Row(same.first().card, same.first().zone, same.mapNotNull { it.index }, same.size) }
                .filter { hasWords("${it.card.name} ${it.card.type} ${it.card.text}", search) }
                .sortedWith(sort.order.thenBy { it.card.name })
        }

        /** null means "cancel", only allowed if [min] is 0. */
        fun reply(chosen: List<Int>?) { answer.complete(chosen) }
    }

    /** [count] identical cards; [picks] are the positions of those that can be picked. */
    class Row(val card: CardUi, val zone: String, val picks: List<Int>, val count: Int)

    enum class Sort(val label: String, internal val order: Comparator<Row>) {
        NAME("Name", compareBy { 0 }),
        COST("Cost", compareBy({ it.card.land }, { manaValue(it.card.cost) })),
        TYPE("Type", compareBy { row -> types.indexOfFirst { it in row.card.type }.let { if (it < 0) types.size else it } });
    }

    /** Split [total] between the options. */
    class Split(title: String, val options: List<Option>, val total: Int, val start: List<Int>, card: CardUi? = null,
        /** Returns what is wrong with a split, or null. */
        val problem: (List<Int>) -> String?) : Ask(title, card) {
        internal val answer = CompletableFuture<List<Int>?>()
        fun reply(amounts: List<Int>) { answer.complete(amounts) }
    }

    class Text(title: String, val start: String, val numeric: Boolean) : Ask(title, null) {
        internal val answer = CompletableFuture<String?>()
        fun reply(text: String?) { answer.complete(text) }
    }

    companion object {
        private val types = listOf("Land", "Creature", "Planeswalker", "Instant", "Sorcery", "Artifact", "Enchantment", "Battle")

        internal fun manaValue(cost: String) = Regex("""\{([^}]+)\}""").findAll(cost).sumOf { symbol ->
            val parts = symbol.groupValues[1].split("/")
            parts.firstNotNullOfOrNull { it.toIntOrNull() } ?: if (parts[0] in "XYZ") 0 else 1
        }

        /** Whether every word of [search] is in [text], ignoring case, accents and punctuation. */
        internal fun hasWords(text: String, search: String): Boolean { val all = plain(text); return search.split(' ').all { plain(it) in all } }
        private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).filter { it.isLetterOrDigit() || it == ' ' }.lowercase()
    }

    internal fun abandon() {
        when (this) {
            is Pick -> answer.complete(null)
            is Split -> answer.complete(null)
            is Text -> answer.complete(null)
        }
    }
}
