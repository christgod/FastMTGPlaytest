package app.fastmtgplaytest.engine

import forge.card.MagicColor
import forge.card.mana.ManaCost
import forge.game.GameView
import forge.game.card.CardView
import forge.game.combat.CombatView
import forge.game.player.PlayerView
import forge.game.zone.ZoneType

/** An immutable picture of the table, safe to draw from any thread. */
data class TableUi(
    /** Counts the games shown on this table. */
    val game: Int = 0,
    val you: PlayerUi? = null,
    val opponent: PlayerUi? = null,
    val turn: Int = 0,
    val yourTurn: Boolean = false,
    val phase: String = "",
    val stack: List<StackUi> = emptyList(),
    val prompt: String = "",
    val ok: String = "", val okEnabled: Boolean = false,
    val cancel: String = "", val cancelEnabled: Boolean = false,
    val log: List<String> = emptyList(),
    val ask: Ask? = null,
    val thinking: Boolean = false,
    val chat: String = "",
    val cost: Double = 0.0,
    val result: String? = null,
    /** Technical details if the game ended because of a bug. */
    val crash: String? = null,
)

data class PlayerUi(
    val id: Int, val name: String, val life: Int, val counters: String,
    val hand: List<CardUi>, val battlefield: List<CardUi>, val graveyard: List<CardUi>,
    val exile: List<CardUi>, val command: List<CardUi>, val castable: List<CardUi>,
    val library: Int, val mana: String, val commanderDamage: String,
    val selectable: Boolean, val chosen: Boolean, val hasPriority: Boolean,
)

data class CardUi(
    val id: Int, val name: String, val cost: String, val type: String, val text: String,
    val stats: String, val colors: String, val counters: String,
    val land: Boolean, val creature: Boolean, val token: Boolean, val hidden: Boolean, val back: Boolean,
    val tapped: Boolean, val sick: Boolean, val attacking: Boolean, val blocking: Boolean, val commander: Boolean,
    /** "on X" for attachments, "blocks X" for blockers. */
    val note: String, val damage: Int,
    val selectable: Boolean, val chosen: Boolean, val playable: Boolean,
)

data class StackUi(val id: Int, val text: String, val card: CardUi?, val yours: Boolean, val selectable: Boolean)

/** Marks from the current prompt. */
internal class Marks(val selectable: Set<Int> = emptySet(), val chosen: Set<Int> = emptySet(), val playable: Set<Int> = emptySet(),
    val players: Set<Int> = emptySet(), val chosenPlayers: Set<Int> = emptySet(), val stack: Set<Int> = emptySet())

internal class Snapshot(private val game: GameView, private val me: PlayerView, private val marks: Marks) {
    fun player(p: PlayerView) = PlayerUi(
        id = p.id, name = p.name, life = p.life,
        counters = p.counters?.entrySet().orEmpty().joinToString { "${it.count} ${it.element.name.lowercase()}" },
        hand = cards(p, ZoneType.Hand), battlefield = cards(p, ZoneType.Battlefield), graveyard = cards(p, ZoneType.Graveyard).reversed(),
        exile = cards(p, ZoneType.Exile),
        command = cards(p, ZoneType.Command).filter { !it.name.contains("Effect") || it.commander },
        castable = if (p == me) cards(p, ZoneType.Flashback) else emptyList(),
        library = p.getZoneSize(ZoneType.Library),
        mana = MagicColor.WUBRGC.filter { p.getMana(it) > 0 }.joinToString(" ") { "${p.getMana(it)}${MagicColor.toShortString(it)}" },
        commanderDamage = if (game.isCommander) game.players.filter { it != p }.flatMap { it.commanders.orEmpty() }
            .mapNotNull { c -> p.getCommanderDamage(c).takeIf { it > 0 }?.let { "$it from ${c.name}" } }.joinToString() else "",
        selectable = p.id in marks.players, chosen = p.id in marks.chosenPlayers, hasPriority = p.hasPriority,
    )

    private fun cards(p: PlayerView, zone: ZoneType) = p.getCards(zone)?.threadSafeIterable()?.toList().orEmpty().map(::card)

    fun card(c: CardView) = card(c, me, marks, game.combat)

    fun stack() = game.stack?.threadSafeIterable()?.toList().orEmpty().map {
        StackUi(it.id, it.text.orEmpty(), it.sourceCard?.let(::card), it.activatingPlayer == me, it.id in marks.stack)
    }

    companion object {
        fun card(c: CardView, viewer: PlayerView, marks: Marks = Marks(), combat: CombatView? = null): CardUi {
            val state = c.currentState
            val hidden = !c.canBeShownTo(viewer)
            val stats = when {
                hidden -> ""
                state.isCreature -> "${state.power}/${state.toughness}"
                state.isPlaneswalker -> state.loyalty.orEmpty()
                state.isBattle -> state.defense.orEmpty()
                else -> ""
            }
            return CardUi(
                id = c.id,
                name = if (hidden) (if (c.isInZone(listOf(ZoneType.Battlefield))) "Face-down card" else "Card") else state.name.orEmpty(),
                cost = if (hidden) "" else cost(state.manaCost), type = if (hidden) "" else state.type.toString(),
                text = if (hidden) "" else c.getText(state, null).orEmpty().trim(),
                stats = stats,
                colors = if (hidden) "" else state.colors?.joinToString("") { it.shortName }.orEmpty(),
                counters = c.counters?.entrySet().orEmpty().joinToString {
                    val type = it.element; val n = it.count
                    val name = type.name.lowercase()
                    if (name == "p1p1" || type.name == "+1/+1") "+$n/+$n" else "$n $name"
                },
                land = !hidden && state.isLand, creature = !hidden && state.isCreature, token = c.isToken, hidden = hidden,
                back = state.state?.name == "Backside",
                tapped = c.isTapped, sick = c.isSick, attacking = c.isAttacking, blocking = c.isBlocking, commander = c.isCommander,
                note = c.attachedTo?.let { "on ${name(it, viewer)}" }
                    ?: combat?.let { cb -> cb.attackers.firstOrNull { c in cb.getBlockers(it).orEmpty() } }?.let { "blocks ${name(it, viewer)}" }.orEmpty(),
                damage = c.damage,
                selectable = c.id in marks.selectable, chosen = c.id in marks.chosen, playable = c.id in marks.playable,
            )
        }

        private fun name(c: CardView, viewer: PlayerView) = if (c.canBeShownTo(viewer)) c.currentState.name.orEmpty() else "face-down card"

        fun cost(cost: ManaCost?) = if (cost == null || cost.isNoCost) "" else cost.toString().replace(" ", "")
    }
}
