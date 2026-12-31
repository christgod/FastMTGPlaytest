package app.fastmtgplaytest.engine

import forge.game.GameObject
import forge.game.card.Card
import forge.game.card.CardView
import forge.game.player.Player
import forge.game.spellability.SpellAbility
import forge.game.zone.ZoneType

/** Puts the game into words for one player. Only says what that player is allowed to know. */
internal class Describe(private val self: Player) {
    private val game = self.game

    private fun known(card: Card) = card.view.canBeShownTo(self.view)

    fun name(card: Card) = if (known(card)) card.name else "a face-down card"

    private fun ui(card: Card) = Snapshot.card(CardView.get(card), self.view)

    /** A card in an option list or on the battlefield. #id tells equal cards apart. */
    private fun line(card: Card): String {
        if (!known(card)) return "a face-down card #${card.id}"
        val c = ui(card)
        val marks = listOfNotNull(
            "commander".takeIf { c.commander }, "token".takeIf { c.token }, "tapped".takeIf { c.tapped },
            "summoning sick".takeIf { c.sick && c.creature }, "attacking".takeIf { c.attacking }, "blocking".takeIf { c.blocking },
            c.counters.takeIf { it.isNotEmpty() }?.let { "counters: $it" }, "${c.damage} damage".takeIf { c.damage > 0 },
            card.entityAttachedTo?.let { "attached to ${if (it is Card) "${name(it)} #${it.id}" else it.name}" },
        )
        return "${c.name} #${c.id}" + (if (c.cost.isEmpty()) "" else " ${c.cost}") + " (${c.type}${if (c.stats.isEmpty()) "" else " " + c.stats})" +
            if (marks.isEmpty()) "" else " [${marks.joinToString()}]"
    }

    fun option(target: GameObject): String = when (target) {
        is Card -> {
            val zone = target.zone?.zoneType
            line(target) + when {
                zone == ZoneType.Battlefield -> if (target.controller == self) ", yours" else ", opponent's"
                zone == null || zone == ZoneType.Hand && target.owner == self -> ""
                else -> ", in ${if (target.owner == self) "your" else "the opponent's"} ${zone.name.lowercase()}"
            }
        }
        is Player -> if (target == self) "you" else "the opponent (${target.name})"
        is SpellAbility -> "on the stack: ${name(target.hostCard)} - ${Table.clean(target.stackDescription).take(300)}"
        else -> target.toString()
    }

    /**
     * An option of an effect. Choosing from a library means looking at it, but the game's view still counts those
     * cards as hidden. The same goes for other hidden cards which the effect is about to reveal ([shown]).
     */
    fun effectOption(target: GameObject, shown: Boolean): String {
        if (target !is Card || known(target) || !shown && target.zone?.zoneType != ZoneType.Library) return option(target)
        // The own deck list with all rules texts is part of every question.
        return if (target.owner == self) "${target.name} ${Snapshot.cost(target.manaCost)} (${target.type})" else revealed(target)
    }

    /** For cards an effect shows to this player although they are in a hidden zone. */
    fun revealed(card: Card) = "${card.name} ${Snapshot.cost(card.manaCost)} (${card.type}): ${oracle(card)}"

    fun action(sa: SpellAbility): String {
        val card = sa.hostCard
        val from = card.zone?.zoneType?.takeIf { it != ZoneType.Hand && it != ZoneType.Battlefield }?.let { " from ${it.name.lowercase()}" }.orEmpty()
        val cost = sa.payCosts?.toSimpleString()?.let(Table::clean).orEmpty()
        return when {
            sa.isLandAbility -> "Play land ${card.name}$from"
            sa.isSpell -> "Cast ${card.name}$from ${if (cost.isEmpty()) "" else "for $cost"} - ${Table.clean(sa.toString()).take(300)}"
            else -> "Activate ${line(card)}$from: ${Table.clean(sa.toString()).take(400)}"
        }
    }

    private fun oracle(card: Card) = card.rules?.oracleText?.replace("\\n", " / ")?.trim() ?: ui(card).text.replace("\n", " / ")

    private val library = self.registeredPlayer.deck.allCardsInASinglePool.toList()
    private val deckNames = library.map { it.key.name }.toSet()

    val creatureTypes = library.flatMap { (card, count) -> card.rules.type.creatureTypes.map { it to count } }
        .groupBy({ it.first }, { it.second }).entries.sortedByDescending { it.value.sum() }.map { it.key }

    val deck = library.sortedBy { it.key.name }.joinToString("\n") { (card, count) ->
        val rules = card.rules
        val stats = if (rules.type.isCreature) " ${rules.power}/${rules.toughness}" else if (rules.type.isPlaneswalker) " loyalty ${rules.initialLoyalty}" else ""
        "$count ${card.name} ${Snapshot.cost(rules.manaCost)} | ${rules.type}$stats | ${rules.oracleText.replace("\\n", " / ").replace("\n", " / ")}"
    }

    fun situation(news: String, plan: String): String = buildString {
        val phases = game.phaseHandler
        val opponent = self.opponents.first()
        appendLine("Turn ${phases.turn}, ${if (phases.playerTurn == self) "your turn" else "the opponent's turn"}, ${phases.phase?.nameForUi ?: "before the game"}.")
        for (p in listOf(self, opponent)) {
            val mine = p == self
            appendLine()
            appendLine(if (mine) "YOU: ${p.life} life" else "OPPONENT: ${p.life} life, ${p.getCardsIn(ZoneType.Hand).size} cards in hand")
            p.counters.entrySet().forEach { appendLine("${it.element.name}: ${it.count}") }
            for (commander in p.opponents.flatMap { it.commanders }) p.getCommanderDamage(commander).takeIf { it > 0 }?.let { appendLine("Commander damage from ${commander.name}: $it of 21") }
            appendLine("Library: ${p.getCardsIn(ZoneType.Library).size} cards")
            if (mine) {
                zone("Hand", p, ZoneType.Hand)
                appendLine("Lands played this turn: ${p.landsPlayedThisTurn}")
            } else zone("Cards you may see in their hand", p, ZoneType.Hand)
            zone("Battlefield", p, ZoneType.Battlefield)
            zone("Command zone", p, ZoneType.Command)
            zone("Graveyard", p, ZoneType.Graveyard)
            zone("Exile", p, ZoneType.Exile)
        }
        if (!game.stack.isEmpty) {
            appendLine(); appendLine("STACK (top first):")
            game.stack.forEach { appendLine("- ${if (it.activatingPlayer == self) "yours" else "opponent's"}: ${name(it.sourceCard)} - ${Table.clean(it.stackDescription)}") }
        }
        // Claude's own cards are explained in the deck list.
        val others = (listOf(ZoneType.Battlefield, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Command, ZoneType.Stack, ZoneType.Hand).flatMap { game.getCardsIn(it) })
            .filter { known(it) && !it.isFaceDown && it.name != "Commander Effect" && it.name !in deckNames && !it.isBasicLand }.distinctBy { it.name }
        if (others.isNotEmpty()) {
            appendLine(); appendLine("RULES TEXT of cards that aren't from your deck:")
            others.forEach { appendLine("- ${it.name}: ${oracle(it)}") }
        }
        if (news.isNotBlank()) { appendLine(); appendLine("SINCE YOUR LAST DECISION:"); appendLine(news) }
        if (plan.isNotBlank()) { appendLine(); appendLine("YOUR NOTES: $plan") }
    }

    private fun StringBuilder.zone(title: String, p: Player, zone: ZoneType) {
        val cards = p.getCardsIn(zone).filter { (zone != ZoneType.Hand || known(it)) && it.name != "Commander Effect" }
        if (cards.isEmpty()) return
        if (zone == ZoneType.Graveyard) return appendLine("$title: ${cards.joinToString { name(it) }}").let {}
        appendLine("$title:")
        // Equal untouched lands are one line.
        cards.map(::line).groupBy { it.replace(Regex(" #\\d+"), "") }.forEach { (same, lines) ->
            if (lines.size > 1 && "Land" in same) appendLine("- ${lines.size}x $same") else lines.forEach { appendLine("- $it") }
        }
    }
}
