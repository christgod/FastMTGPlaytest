package app.fastmtgplaytest.engine

import forge.StaticData
import forge.deck.Deck
import forge.deck.DeckFormat
import forge.deck.DeckSection
import forge.item.PaperCard
import java.io.File

/** A saved deck: a name and the decklist as text, exactly as the user pasted it. */
data class DeckList(val name: String, val text: String)

/** One text file per deck. */
class DeckStore(private val dir: File) {
    init { dir.mkdirs() }

    fun all(): List<DeckList> = dir.listFiles { f -> f.extension == "txt" }.orEmpty()
        .map { DeckList(decode(it.nameWithoutExtension), it.readText()) }
        .sortedBy { it.name.lowercase() }

    fun save(deck: DeckList) = file(deck.name).writeText(deck.text)
    fun delete(name: String) { file(name).delete() }
    fun exists(name: String) = file(name).exists()

    // Any name works as a file name once everything unusual is written as its code point.
    private fun file(name: String) = File(dir, buildString {
        for (c in name) if (c.isLetterOrDigit() && c.code < 128 || c in " -_") append(c) else append("%%%04x".format(c.code))
    } + ".txt")

    private fun decode(file: String) = Regex("%([0-9a-f]{4})").replace(file) { it.groupValues[1].toInt(16).toChar().toString() }
}

/** What a pasted decklist turned into. */
class ParsedDeck(
    val main: List<Pair<Int, PaperCard>>,
    val commanders: List<PaperCard>,
    val sideboard: List<Pair<Int, PaperCard>>,
    val unknown: List<String>,
) {
    val size get() = main.sumOf { it.first } + commanders.size

    /** Cards from the list that could be the commander, for lists that don't say which one it is. */
    val possibleCommanders get() = (commanders + main.map { it.second }).distinctBy { it.name }
        .filter { DeckFormat.Commander.isLegalCommander(it.rules) }

    /** The same deck as a plain list with [commander] in the command zone. */
    fun textWithCommander(commander: String): String {
        val cards = (main + commanders.map { 1 to it }).groupBy({ it.second.name }, { it.first }).mapValues { it.value.sum() }.toMutableMap()
        cards[commander] = (cards[commander] ?: 1) - 1
        return buildString {
            appendLine("Commander\n1 $commander\n\nDeck")
            cards.filterValues { it > 0 }.forEach { (name, count) -> appendLine("$count $name") }
            unknown.forEach(::appendLine)
            if (sideboard.isNotEmpty()) { appendLine("\nSideboard"); sideboard.forEach { (count, card) -> appendLine("$count ${card.name}") } }
        }.trim()
    }

    fun toForge(name: String, commander: Boolean) = Deck(name).also { deck ->
        val pool = deck.getOrCreate(DeckSection.Main)
        main.forEach { (count, card) -> pool.add(card, count) }
        if (commander) commanders.forEach { deck.getOrCreate(DeckSection.Commander).add(it, 1) }
        else commanders.forEach { pool.add(it, 1) }
    }

    /** Why the deck isn't legal, or null. Playing it anyway is allowed. */
    fun problem(commander: Boolean): String? =
        (if (commander) DeckFormat.Commander else DeckFormat.Constructed).getDeckConformanceProblem(toForge("", commander))
}

object DeckParser {
    private val headings = mapOf(
        "commander" to "C", "commanders" to "C", "command zone" to "C", "deck" to "M", "main" to "M",
        "maindeck" to "M", "mainboard" to "M", "main deck" to "M", "sideboard" to "S", "companion" to "S",
        "maybeboard" to "X", "considering" to "X", "tokens" to "X", "about" to "X",
        // Archidekt and friends group the main deck by type
        "creatures" to "M", "creature" to "M", "lands" to "M", "land" to "M", "instants" to "M", "instant" to "M",
        "sorceries" to "M", "sorcery" to "M", "artifacts" to "M", "artifact" to "M", "enchantments" to "M",
        "enchantment" to "M", "planeswalkers" to "M", "planeswalker" to "M", "battles" to "M", "battle" to "M",
    )
    private val line = Regex("""^(?:(\d+)\s*[xX]?\s+)?(.+?)$""")
    private val extras = listOf(
        Regex("""\s+\*\w+\*$"""),                   // *F*
        Regex("""\s+\[[^\]]*]$"""),                 // [Category]
        Regex("""\s+\^[^^]*\^$"""),                 // ^Tag^
        Regex("""\s+#.*$"""),
        Regex("""\s+[(\[][A-Za-z0-9]{2,6}[)\]](\s+\S+)?$"""), // (SET) 123
    )

    fun parse(text: String): ParsedDeck {
        val main = LinkedHashMap<String, Pair<Int, PaperCard>>()
        val side = LinkedHashMap<String, Pair<Int, PaperCard>>()
        val commanders = mutableListOf<PaperCard>()
        val unknown = mutableListOf<String>()
        var section = "M"
        for (raw in text.lines()) {
            var row = raw.trim().replace('\u2019', '\'')
            if (row.isEmpty()) continue
            val heading = row.trimStart('/', '#', '[', ' ').trimEnd(']', ':', ' ')
                .replace(Regex("""\s*\(\d+\)$"""), "").trimEnd(':').lowercase()
            headings[heading]?.let { section = it }
            if (heading in headings) continue
            if (row.startsWith("//") || row.startsWith("#") || row.startsWith("Name ")) continue
            var target = section
            if (row.startsWith("SB:")) { row = row.removePrefix("SB:").trim(); target = "S" }
            if (target == "X") continue
            if (row.contains("*CMDR*")) { row = row.replace("*CMDR*", "").trim(); target = "C" }
            val (number, rest) = line.find(row)!!.destructured
            var name = rest
            do { val before = name; extras.forEach { name = name.replace(it, "") } } while (name != before)
            val card = find(name) ?: find(rest)
            if (card == null) { unknown += raw.trim(); continue }
            val count = (number.toIntOrNull() ?: 1).coerceIn(1, 250)
            when (target) {
                "C" -> commanders += card
                "S" -> side.merge(card.name, count to card) { a, b -> a.first + b.first to a.second }
                else -> main.merge(card.name, count to card) { a, b -> a.first + b.first to a.second }
            }
        }
        return ParsedDeck(main.values.toList(), commanders, side.values.toList(), unknown)
    }

    private fun find(name: String): PaperCard? {
        val data = StaticData.instance()
        val names = listOf(name, name.replace(Regex("""\s*/{1,2}\s*"""), " // "), name.substringBefore("/").trim())
        for (candidate in names.distinct()) {
            data.attemptToLoadCard(candidate)
            data.commonCards.getCard(candidate)?.let { return it }
        }
        return null
    }
}
