package app.fastmtgplaytest

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fastmtgplaytest.engine.*
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

private val Blocking = Color(0xFF7CC4FF)

// --- lines ---

/** Lines from attackers to whom they attack, from blockers to attackers, and from spells to their targets. */
@Composable
fun LinkLines(s: TableUi, glider: Glider) {
    val grown = remember { HashMap<LinkUi, Animatable<Float, AnimationVector1D>>() }
    grown.keys.retainAll(s.links.toSet())
    for (link in s.links) key(link) {
        val grow = grown.getOrPut(link) { Animatable(0f) }
        LaunchedEffect(link) { grow.animateTo(1f, tween(300, easing = FastOutSlowInEasing)) }
    }
    Canvas(Modifier.fillMaxSize()) {
        // Cards scrolled out of view must not pull lines over the rest of the screen.
        val top = (glider.player("opponent") ?: return@Canvas).y - glider.origin.y - 20.dp.toPx()
        val bottom = (glider.player("you") ?: return@Canvas).y - glider.origin.y + 20.dp.toPx()
        clipRect(top = top, bottom = bottom) {
            val fighting = (s.moment as? Moment.Strike)?.hits?.any { it.combat } == true // the cards themselves show it
            for (link in s.links) {
                if (fighting && link.kind != LinkKind.TARGET) continue
                val from = (if (link.kind == LinkKind.TARGET) glider.stackRect(link.from) else glider.rect(link.from)) ?: continue
                val to = when (link.end) {
                    LinkEnd.CARD -> glider.rect(link.to)
                    LinkEnd.STACK -> glider.stackRect(link.to)
                    LinkEnd.PLAYER -> glider.player(s, link.to)?.let { Rect(it, 16.dp.toPx()) }
                } ?: continue
                val color = when (link.kind) { LinkKind.ATTACK -> Fighting; LinkKind.BLOCK -> Blocking; LinkKind.TARGET -> Highlight }
                val a = from.translate(-glider.origin); val b = to.translate(-glider.origin); val grow = grown[link]?.value ?: 1f
                if (link.kind != LinkKind.TARGET || link.end != LinkEnd.CARD) { arrow(a, b, color, grow); continue }
                // The stack is as wide as the table and often right next to the target: start above it, and frame it.
                val x = b.center.x.coerceIn(a.left, a.right)
                val down = b.center.y > a.center.y; val into = minOf(b.height / 2, 22.dp.toPx())
                arrow(Rect(x, a.center.y, x, a.center.y), if (down) b.copy(top = b.top + into) else b.copy(bottom = b.bottom - into), color, grow)
                drawRoundRect(color, b.topLeft, b.size, CornerRadius(6.dp.toPx()), Stroke(4.dp.toPx()), alpha = grow)
            }
        }
    }
}

/** From the edge of one card to the edge of the other, as far as it has [grown]. */
private fun DrawScope.arrow(from: Rect, to: Rect, color: Color, grown: Float) {
    val down = to.center.y > from.center.y
    val level = to.top < from.bottom && from.top < to.bottom
    val a = if (level) from.center else Offset(from.center.x, if (down) from.bottom else from.top)
    val end = if (level) to.center else Offset(to.center.x, if (down) to.top else to.bottom)
    val b = lerp(a, end, grown)
    val line = b - a; val length = line.getDistance()
    if (length < 1f) return
    val along = line / length; val across = Offset(-along.y, along.x)
    val head = minOf(12.dp.toPx(), length)
    val neck = b - along * head
    drawLine(Color.Black.copy(alpha = .45f), a, neck, 7.dp.toPx(), StrokeCap.Round)
    drawLine(color.copy(alpha = .9f), a, neck, 3.5f.dp.toPx(), StrokeCap.Round)
    drawCircle(color, 5.dp.toPx(), a)
    drawPath(Path().apply {
        moveTo(b.x, b.y)
        (neck + across * (head * .65f)).let { lineTo(it.x, it.y) }
        (neck - across * (head * .65f)).let { lineTo(it.x, it.y) }
        close()
    }, color)
}

// --- damage ---

private const val IMPACT = .35f

/** Fighting creatures lunge at each other, other damage flies over from its source, and the amounts pop up. */
@Composable
fun Strikes(s: TableUi, glider: Glider) {
    val strike = s.moment as? Moment.Strike ?: return
    key(strike) {
        val time = remember { Animatable(0f) }
        LaunchedEffect(Unit) { time.animateTo(1f, tween((strike.millis * .9f).toInt(), easing = LinearEasing)) }
        val cards = remember { listOfNotNull(s.you, s.opponent).flatMap { it.battlefield }.associateBy { it.id } }
        fun target(hit: HitUi) = if (hit.player) glider.player(s, hit.to) else glider.rect(hit.to)?.center
        val lunges = remember { strike.hits.filter { it.combat && it.source in cards }.distinctBy { it.source } }
        DisposableEffect(Unit) {
            glider.striking = lunges.mapNotNull { it.source }.toSet()
            onDispose { glider.striking = emptySet() }
        }
        Canvas(Modifier.fillMaxSize()) {
            val t = time.value
            for (hit in strike.hits) {
                val to = target(hit)?.minus(glider.origin) ?: continue
                if (!hit.combat && t < IMPACT) {
                    val from = (hit.source?.let(glider::rect)?.center ?: continue) - glider.origin
                    val at = lerp(from, to, t / IMPACT)
                    drawLine(Chosen.copy(alpha = .6f), lerp(from, to, (t / IMPACT - .3f).coerceAtLeast(0f)), at, 6.dp.toPx(), StrokeCap.Round)
                    drawCircle(Highlight, 8.dp.toPx(), at)
                }
                if (t in IMPACT..IMPACT + .35f) {
                    val out = (t - IMPACT) / .35f
                    drawCircle(Fighting.copy(alpha = (1f - out) * .9f), (16 + 44 * out).dp.toPx(), to, style = Stroke(5.dp.toPx()))
                }
            }
        }
        for (hit in lunges) TextCard(cards.getValue(hit.source!!).copy(tapped = false), null, {}, Modifier.graphicsLayer {
            val rect = glider.rect(hit.source!!); val to = target(hit)
            if (rect == null || to == null) { alpha = 0f; return@graphicsLayer }
            val t = time.value
            // A short step back, the blow, and back into place.
            val reach = when { t < .15f -> -.08f * sin(t / .15f * PI.toFloat()); t < IMPACT -> ((t - .15f) / (IMPACT - .15f)).let { it * it }; else -> (1f - (t - IMPACT) / .4f).coerceIn(0f, 1f) }
            val at = rect.topLeft - glider.origin + (to - rect.center) * (reach * if (hit.player) .7f else .45f)
            translationX = at.x; translationY = at.y
            shadowElevation = 10.dp.toPx()
        })
        for ((key, hits) in strike.hits.groupBy { it.to to it.player }) key(key) {
            Box(Modifier.size(54.dp).graphicsLayer {
                val at = target(hits[0]); val t = time.value
                if (at == null || t < IMPACT) { alpha = 0f; return@graphicsLayer }
                val pop = ((t - IMPACT) / .15f).coerceAtMost(1f)
                val size = .5f + .5f * pop + .25f * sin(pop * PI.toFloat())
                scaleX = size; scaleY = size
                // Life totals sit at the edge, where the number would be cut off.
                translationX = (at.x - glider.origin.x - 27.dp.toPx()).coerceAtLeast(4.dp.toPx()); translationY = at.y - glider.origin.y - 27.dp.toPx()
            }.background(Color(0xFFC22A1E), CircleShape).border(3.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                Text("−${hits.sumOf { it.amount }}", color = Color.White, fontSize = 22.sp, lineHeight = 22.sp, fontWeight = FontWeight.Black, maxLines = 1)
            }
        }
    }
}

// --- plays ---

/** A card large enough to read. */
@Composable
fun BigCard(c: CardUi, modifier: Modifier, text: String = c.text, lines: Int = 6) {
    val (back, ink) = paint(c)
    Column(modifier.background(back, RoundedCornerShape(8.dp)).padding(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(c.name, Modifier.weight(1f), color = ink, fontSize = 18.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
            Text(c.cost.replace("{", "").replace("}", ""), color = ink, fontSize = 15.sp)
        }
        Row { Text(c.type, Modifier.weight(1f), color = ink.copy(alpha = .85f), fontSize = 12.sp); Text(c.stats, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        if (text.isNotEmpty()) Text(text, color = ink, fontSize = 13.sp, lineHeight = 16.sp, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Shows the card that was just played, sliding in from the side of its player. A tap makes it go away. */
@Composable
fun BoxScope.PlayedCard(s: TableUi, onSkip: () -> Unit) {
    val now = s.moment as? Moment.Played
    var last by remember { mutableStateOf<Moment.Played?>(null) }
    if (now != null) last = now
    val played = last ?: return
    val from = if (played.yours) 1 else -1
    AnimatedVisibility(now != null, Modifier.align(if (played.yours) Alignment.BottomCenter else Alignment.TopCenter).padding(top = 52.dp, bottom = 150.dp),
        enter = slideInVertically(tween(220)) { it * from } + fadeIn(tween(220)) + scaleIn(tween(220), .8f), exit = fadeOut(tween(180)) + scaleOut(tween(180), .85f)) {
        val c = played.card
        Surface(Modifier.width(300.dp).clickable(onClick = onSkip), shape = RoundedCornerShape(14.dp), color = Color(0xFF191522), contentColor = Color.White, shadowElevation = 16.dp, border = androidx.compose.foundation.BorderStroke(2.dp, Highlight)) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(played.who + when (played.action) { "casts" -> " casts"; "activates" -> " uses an ability"; else -> ": triggered ability" }, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Highlight)
                BigCard(c, Modifier.fillMaxWidth(), if (played.action == "casts") c.text else played.text)
                if (played.targets.isNotEmpty()) Text("→ " + played.targets.joinToString(), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Highlight, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Says whose turn begins. The game doesn't wait for it. */
@Composable
fun BoxScope.TurnBanner(s: TableUi, watching: Boolean) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(s.game, s.turn) {
        if (s.turn == 0) return@LaunchedEffect
        shown = true; delay(900); shown = false
    }
    val name = if (s.yourTurn) s.you?.name else s.opponent?.name
    AnimatedVisibility(shown && s.result == null, Modifier.align(Alignment.Center), enter = slideInHorizontally(tween(200)) { -it } + fadeIn(), exit = slideOutHorizontally(tween(200)) { it } + fadeOut()) {
        Text(if (s.yourTurn && !watching) "Your turn" else "$name’s turn", Modifier.background(Color(0xE6191522), RoundedCornerShape(50)).border(2.dp, if (s.yourTurn) Accent else Theirs, RoundedCornerShape(50)).padding(horizontal = 26.dp, vertical = 10.dp),
            fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (s.yourTurn) Accent else Theirs, maxLines = 1)
    }
}

/** How much a life total just changed. */
@Composable
fun LifeChange(life: Int) {
    var before by remember { mutableIntStateOf(life) }
    var change by remember { mutableIntStateOf(0) }
    LaunchedEffect(life) {
        if (life == before) return@LaunchedEffect
        change = life - before; before = life
        delay(2500); change = 0
    }
    if (change != 0) Text(if (change > 0) "+$change" else "−${-change}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (change > 0) Playable else Fighting)
}
