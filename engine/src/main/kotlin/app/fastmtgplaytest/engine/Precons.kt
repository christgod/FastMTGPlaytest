package app.fastmtgplaytest.engine

import forge.StaticData
import java.io.File

/** A preconstructed Commander deck that comes with the app. [colors] is its colour identity, e.g. "WG"; [cost] the mana value of its (most expensive) commander. */
data class Precon(val name: String, val set: String, val year: Int, val commanders: List<String>, val colors: String, val cost: Int, val text: String) {
    val deck get() = DeckList(name, text)

    /** Whether every word of [search] appears in the name, set, year or commanders. */
    fun matches(search: String) = Ask.hasWords("$name $set $year ${commanders.joinToString(" ")}", search)

    /** Whether the deck has all of [wanted], and with [exact] no other colours. "C" stands for colourless; nothing wanted matches every deck. */
    fun hasColors(wanted: Set<Char>, exact: Boolean) = when {
        wanted.isEmpty() -> true
        'C' in wanted -> colors.isEmpty()
        else -> wanted.all { it in colors } && (!exact || colors.length == wanted.size)
    }

    enum class Sort(val label: String, val order: Comparator<Precon>) {
        NEWEST("Newest", compareBy({ -it.year }, { it.set }, { it.name })),
        NAME("Name", compareBy { it.name }),
        COST("Commander cost", compareBy({ it.cost }, { it.name })),
        COLORS("Colours", compareBy({ it.colors.length }, { p -> p.colors.map { "WUBRG".indexOf(it) }.joinToString("") }, { it.name })),
    }
}

object Precons {
    private val fileName = Regex("""^(.*?)\s*\[(\w+)]\s*\[(\d{4})]\s*$""")

    /** All precons, newest first. The engine must be running. */
    fun load(resDir: File): List<Precon> {
        val found = File(resDir, "res/precons").listFiles { f -> f.extension == "dck" }.orEmpty().mapNotNull(::read)
        // A few decks were printed again years later under the same name.
        val twice = found.groupBy { it.name }.filterValues { it.size > 1 }.keys
        return found.map { if (it.name in twice) it.copy(name = "${it.name} (${it.year})") else it }
            .sortedWith(Precon.Sort.NEWEST.order)
    }

    private fun read(file: File): Precon? {
        val (name, code, year) = fileName.find(file.nameWithoutExtension)?.destructured ?: return null
        val cards = mutableMapOf<String, MutableList<String>>()
        var section = ""
        for (row in file.readLines().map { it.trim() }) when {
            row.startsWith("[") -> section = row.lowercase()
            // "1 Sol Ring|C21|1": the printing doesn't matter here
            row.isNotEmpty() && row[0].isDigit() -> cards.getOrPut(section) { mutableListOf() } += row.substringBefore('|').trimEnd('+')
        }
        val data = StaticData.instance()
        val commanders = cards["[commander]"].orEmpty().map { it.substringAfter(' ') }
        val rules = commanders.mapNotNull { data.attemptToLoadCard(it); data.commonCards.getCard(it)?.rules }
        return Precon(
            name, data.editions.get(code)?.name ?: code, year.toInt(), commanders,
            "WUBRG".filter { c -> rules.any { it.colorIdentity.hasAnyColor(forge.card.MagicColor.fromName(c).toInt()) } }, rules.maxOfOrNull { it.manaCost.cmc } ?: 0,
            "Commander\n${cards["[commander]"].orEmpty().joinToString("\n")}\n\nDeck\n${cards["[main]"].orEmpty().joinToString("\n")}",
        )
    }
}
