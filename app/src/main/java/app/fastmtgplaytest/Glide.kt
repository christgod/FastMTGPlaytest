package app.fastmtgplaytest

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import app.fastmtgplaytest.engine.CardUi
import app.fastmtgplaytest.engine.PlayerUi
import app.fastmtgplaytest.engine.TableUi

/**
 * Lets cards glide from where they were to where they are now. Rows of cards clip their content, so a moving card is
 * drawn on a layer above the table while its place stays empty until it arrives.
 */
class Glider {
    class Flight(val card: CardUi, val from: Offset, val fromPile: Boolean, val zone: String) { val time = Animatable(0f) }

    val flights = mutableStateMapOf<Int, Flight>()
    /** Where cards are drawn on the table, by card id. */
    private val spots = HashMap<Int, Rect>()
    private val stackSpots = HashMap<Int, Rect>()
    /** Counts up when something has moved, so whatever is drawn between the cards follows. */
    private var moves by mutableIntStateOf(0)
    /** Cards that are drawn above the table while they deal damage. */
    var striking by mutableStateOf(emptySet<Int>())
    /** The middle of what stands for a pile of cards, such as "opponent.graveyard". */
    private val piles = HashMap<String, Offset>()
    internal var origin = Offset.Zero
    private var before: Map<Int, Pair<String, CardUi>>? = null
    private var game = -1

    /** Compares the table with the last one. Called before it is drawn. */
    fun update(s: TableUi) {
        val now = zones(s)
        val old = before
        before = now
        if (old == null || old.isEmpty() || game != s.game) { game = s.game; flights.clear(); return }
        flights.keys.filter { it !in now }.forEach(flights::remove)
        val moved = now.filter { (id, place) -> old[id]?.first != place.first }
        if (moved.size > 24) return // a new table rather than a move
        for ((id, place) in moved) {
            val (zone, card) = place
            val last = old[id]?.first ?: (zone.substringBefore('.') + if (card.token) ".life" else ".library")
            if (zone == "opponent.hand" && last == "opponent.library") continue // the numbers next to each other tell enough
            val flying = flights[id]
            val from = flying?.let(::position) ?: if (drawn(last)) spots[id]?.topLeft else piles[last]
            if (from != null) flights[id] = Flight(card, from, flying == null && !drawn(last), zone)
        }
    }

    private fun zones(s: TableUi): Map<Int, Pair<String, CardUi>> = buildMap {
        s.casting?.let { put(it.id, "casting" to it) }
        s.stack.forEach { item -> item.card?.let { put(it.id, "stack" to it) } }
        fun add(side: String, p: PlayerUi?) {
            if (p == null) return
            for ((zone, cards) in listOf("hand" to p.hand, "battlefield" to p.battlefield, "graveyard" to p.graveyard, "exile" to p.exile, "command" to p.command))
                cards.forEach { put(it.id, "$side.$zone" to it) }
        }
        add("you", s.you); add("opponent", s.opponent)
    }

    private fun drawn(zone: String) = zone == "stack" || zone == "casting" || zone == "you.hand" || zone.endsWith(".battlefield") || zone.endsWith(".command")

    fun toPile(f: Flight) = !drawn(f.zone)
    fun position(f: Flight): Offset {
        val to = (if (f.zone == "casting") spots[f.card.id]?.center?.minus(half) else if (drawn(f.zone)) spots[f.card.id]?.topLeft else piles[f.zone]) ?: return f.from
        return androidx.compose.ui.geometry.lerp(f.from, to, f.time.value)
    }

    /** For a drawn card, or several equal ones drawn as one. */
    fun spot(ids: List<Int>) = Modifier
        .onGloballyPositioned { c -> val at = Rect(c.positionInRoot(), c.size.toSize()); ids.forEach { if (spots.put(it, at) != at) moves++ } }
        .graphicsLayer { alpha = if (ids.size == 1 && (ids[0] in flights || ids[0] in striking)) 0f else 1f }

    fun stackSpot(item: Int) = Modifier.onGloballyPositioned { c -> val at = Rect(c.positionInRoot(), c.size.toSize()); if (stackSpots.put(item, at) != at) moves++ }

    fun pile(name: String, halfCard: Offset) = Modifier.onGloballyPositioned { val at = it.boundsInRoot().center - halfCard; half = halfCard; if (piles.put(name, at) != at) moves++ }
    private var half = Offset.Zero

    // Reading these while drawing draws again when something moves.
    fun rect(card: Int): Rect? = moves.let { spots[card] }
    fun stackRect(item: Int): Rect? = moves.let { stackSpots[item] }
    /** The middle of a life total; [side] is "you" or "opponent". */
    fun player(side: String): Offset? = moves.let { piles["$side.life"]?.plus(half) }
    fun player(s: TableUi, id: Int): Offset? = if (id == s.you?.id) player("you") else player("opponent")
}

val LocalGlider = staticCompositionLocalOf<Glider?> { null }

/** The layer above the table with the cards on their way. */
@Composable
fun GlidingCards(glider: Glider) = Box(Modifier.fillMaxSize().onGloballyPositioned { glider.origin = it.positionInRoot() }) {
    for (flight in glider.flights.values.toList()) key(flight) {
        LaunchedEffect(flight) {
            flight.time.animateTo(1f, tween(350, easing = FastOutSlowInEasing))
            if (glider.flights[flight.card.id] === flight) glider.flights.remove(flight.card.id)
        }
        TextCard(flight.card, null, {}, Modifier.graphicsLayer {
            val at = glider.position(flight) - glider.origin; val t = flight.time.value
            translationX = at.x; translationY = at.y
            val size = lerp(if (flight.fromPile) .5f else 1f, if (glider.toPile(flight)) .5f else if (flight.zone == "casting") 2f else 1f, t)
            scaleX = size; scaleY = size
            if (glider.toPile(flight)) alpha = 1f - t * t * .7f
            shadowElevation = 8.dp.toPx()
        })
    }
}
