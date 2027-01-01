package app.fastmtgplaytest.engine

import com.google.common.eventbus.Subscribe
import forge.game.event.*
import forge.game.player.PlayerView
import forge.game.spellability.StackItemView
import forge.game.zone.ZoneType

/** Something that just happened, shown for a moment while the game waits. */
sealed interface Moment {
    val millis: Long

    /** A spell, ability or trigger went on the stack. [action] is "casts", "activates" or "triggers". */
    data class Played(val card: CardUi, val who: String, val yours: Boolean, val action: String, val text: String, val targets: List<String>, override val millis: Long) : Moment
    /** Damage that is dealt at the same time. The table still shows the state before it. */
    data class Strike(val hits: List<HitUi>, override val millis: Long) : Moment
}

/** [to] is the id of a player or a card. */
data class HitUi(val source: Int?, val to: Int, val player: Boolean, val amount: Int, val combat: Boolean)

/**
 * Listens to a game and stops it for a moment whenever something happens that [table]'s user should see.
 * Forge calls [on] on the game's own thread, so waiting here holds up the game but not the screen.
 * [tempo] scales the waiting, 0 for none. With [both], the plays of the user's own side are shown too.
 */
internal class Narrator(private val table: Table, private val both: Boolean, private val tempo: () -> Double) {
    private val hits = mutableListOf<HitUi>()
    private var lastTrigger = ""

    @Suppress("unused")
    @Subscribe fun on(e: GameEvent) {
        when (e) {
            is GameEventCardDamaged -> hit(HitUi(e.source?.id, e.card.id, false, e.amount, e.card.isFighting && e.source?.isFighting == true))
            is GameEventPlayerDamaged -> hit(HitUi(e.source?.id, e.target.id, true, e.amount, e.combat))
            // Each of these comes after all damage of one step or spell, and before or just as its victims leave.
            is GameEventZone, is GameEventCardChangeZone, is GameEventPlayerPriority, is GameEventTurnPhase, is GameEventSpellResolved, is GameEventGameOutcome -> strike()
            else -> {}
        }
        when (e) {
            is GameEventSpellAbilityCast -> { strike(); played(e) }
            is GameEventLandPlayed -> if (theirs(e.player)) pause(600)
            is GameEventAttackersDeclared -> if (theirs(e.player) && !e.attackersMap.isEmpty) pause(1000)
            // An unblocked attacker is listed as its own blocker.
            is GameEventBlockersDeclared -> if (theirs(e.defendingPlayer) && e.blockers.values.any { m -> m.entries().any { it.key != it.value } }) pause(1000)
            is GameEventSpellResolved -> if (both) pause(900)
            is GameEventTurnBegan -> lastTrigger = ""
            else -> {}
        }
    }

    private val forge.game.card.CardView.isFighting get() = isAttacking || isBlocking
    private fun theirs(p: PlayerView?) = both || p != table.viewer

    private fun pause(millis: Long) = show(null, millis)

    private fun show(moment: Moment?, millis: Long) { table.refresh(); table.present(moment, millis, tempo()) }

    private fun hit(hit: HitUi) {
        if (hit.amount <= 0) return
        if (tempo() > 0) table.hold()
        hits += hit
    }

    private fun strike() {
        if (hits.isEmpty()) return
        val moment = Moment.Strike(hits.toList(), 1100)
        hits.clear()
        try { table.present(moment, moment.millis, tempo()) } finally { table.release() }
    }

    private fun played(e: GameEventSpellAbilityCast) {
        val item = e.si ?: return
        if (!theirs(item.activatingPlayer)) return
        val viewer = table.viewer ?: return
        val source = item.sourceCard ?: return
        val card = Snapshot.card(source, viewer)
        val action = when { e.sa.isSpell -> "casts"; item.isTrigger -> "triggers"; else -> "activates" }
        // The same trigger many times in a row is only worth one look.
        val key = "${card.name} ${item.text}"
        if (item.isTrigger) { if (key == lastTrigger) return pause(200); lastTrigger = key }
        val targets = Snapshot.targets(item).map { (end, it) ->
            when (end) {
                LinkEnd.PLAYER -> if (it == viewer.id && !both) "you" else (item.targetPlayers.orEmpty() + viewer).firstOrNull { p -> p.id == it }?.name.orEmpty()
                LinkEnd.CARD -> chain(item).flatMap { i -> i.targetCards.orEmpty() }.firstOrNull { c -> c.id == it }?.let { c -> Snapshot.card(c, viewer).name + if (!both && c.controller == viewer && c.isInZone(listOf(ZoneType.Battlefield))) " (yours)" else "" }.orEmpty()
                LinkEnd.STACK -> chain(item).flatMap { i -> i.targetStackItems.orEmpty() }.firstOrNull { s -> s.id == it }?.sourceCard?.let { c -> Snapshot.card(c, viewer).name }.orEmpty()
            }
        }.filter { it.isNotEmpty() }
        val millis = if (item.isTrigger) 1200L else 1700L
        show(Moment.Played(card, item.activatingPlayer?.name.orEmpty(), item.activatingPlayer == viewer, action, Snapshot.text(item), targets, millis), millis)
    }

    companion object {
        /** A stack item with the further parts of its text, which may have targets of their own. */
        fun chain(item: StackItemView) = generateSequence(item) { it.subInstance }
    }
}
