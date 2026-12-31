package app.fastmtgplaytest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fastmtgplaytest.engine.*
import kotlin.math.roundToInt

private val Blue = Color(0xFF6FB1E4)
private val SideColors = listOf(Accent, Blue)

/** Two computer players against each other: progress, statistics, and a look at the running game. */
@Composable
fun SeriesScreen(series: Series, onAgain: () -> Unit, onLeave: () -> Unit) {
    val s by series.state.collectAsStateWithLifecycle()
    var watching by remember(series) { mutableStateOf(false) }
    var leaving by remember(series) { mutableStateOf(false) }
    LaunchedEffect(watching, s.running) { if (!s.running) watching = false; series.watching = watching }
    if (watching) {
        BackHandler { watching = false }
        return Box(Modifier.fillMaxSize()) {
            GameScreen(series.table, onLeave = { watching = false }) { WatchBar(series, s) { watching = false } }
            Problem(series, s)
        }
    }
    BackHandler { if (s.running) leaving = true else onLeave() }
    val names = series.sides.map { it.deckName }; val kinds = series.sides.map { if (it.brain != null) "Claude" else "Forge AI" }
    val valid = s.valid

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
        item {
            Text(if (s.running) "Game ${s.results.size + 1} of ${s.total}" else "${s.results.size} of ${s.total} games played", fontSize = 26.sp, fontWeight = FontWeight.Bold)
            LinearProgressIndicator({ s.results.size.toFloat() / s.total }, Modifier.fillMaxWidth().padding(vertical = 10.dp))
            val left = if (valid.isEmpty()) null else valid.map { it.seconds }.average() * (s.total - s.results.size)
            Text(listOfNotNull(
                if (s.running) "Turn ${s.turn}, life ${s.life.joinToString(" to ")}, ${time(s.seconds.toDouble())}" else s.ended ?: "Finished",
                if (s.running && left != null) "about ${time(left)} left" else null,
                if (s.running && s.thinking) "Claude is thinking…" else null,
                if (s.cost > 0) "≈ $%.2f".format(s.cost) else null).joinToString(" · "), color = Muted, fontSize = 14.sp)
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.running) {
                    Button({ watching = true }, Modifier.weight(1f)) { Text("Watch") }
                    OutlinedButton({ series.stop() }, Modifier.weight(1f)) { Text("Stop") }
                } else {
                    Button(onLeave, Modifier.weight(1f)) { Text("Done") }
                    OutlinedButton(onAgain, Modifier.weight(1f)) { Text("Play again") }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0..1) Column(Modifier.weight(1f).background(Panel, RoundedCornerShape(12.dp)).padding(14.dp)) {
                    Text(names[i], fontWeight = FontWeight.Medium, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(kinds[i], color = Muted, fontSize = 13.sp)
                    Text("${s.wins(i)}", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = SideColors[i])
                    Text(if (valid.isEmpty()) "wins" else "wins, ${percent(s.wins(i).toDouble() / valid.size)}", color = Muted, fontSize = 14.sp)
                }
            }
            if (valid.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).height(12.dp).clip(RoundedCornerShape(6.dp))) {
                for ((n, color) in listOf(s.wins(0) to Accent, s.draws to Muted, s.wins(1) to Blue)) if (n > 0) Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(color))
            }
            s.likely(0)?.let { range ->
                val clear = range.start > .5 || range.endInclusive < .5
                Text("In the long run ${names[0]}${if (names[0] == names[1]) " (left)" else ""} would probably win ${percent(range.start)} to ${percent(range.endInclusive)} of games. " +
                    if (clear) "That's a clear difference." else "Too close to call after ${valid.size} ${if (valid.size == 1) "game" else "games"}.", color = Muted, fontSize = 14.sp)
            }
        }
        if (valid.isNotEmpty()) item {
            Text("Statistics", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
            fun won(i: Int) = valid.filter { it.winner == i }
            Line("Won going first", (0..1).map { i -> s.winsGoingFirst(i).let { (won, of) -> if (of == 0) "–" else "$won of $of" } })
            Line("Won going second", (0..1).map { i -> val (won, of) = s.winsGoingFirst(i); val rest = valid.size - of; if (rest == 0) "–" else "${s.wins(i) - won} of $rest" })
            Line("Turns to win", (0..1).map { i -> won(i).average { it.turns.toDouble() } })
            Line("Life left when winning", (0..1).map { i -> won(i).average { it.life[i].toDouble() } })
            Line("Mulligans per game", (0..1).map { i -> "%.1f".format(valid.map { it.mulligans[i] }.average()) })
            for (reason in valid.mapNotNull { r -> r.reason.takeIf { r.winner != null } }.distinct()) Line("Won by: ${reason.lowercase()}", (0..1).map { i -> "${won(i).count { it.reason == reason }}" })
            Text(listOfNotNull("Average ${"%.1f".format(valid.map { it.turns }.average())} turns (both players' turns counted), ${time(valid.map { it.seconds }.average())} per game.",
                if (s.draws > 0) "${s.draws} drawn or stopped as too long." else null,
                (s.results.size - valid.size).takeIf { it > 0 }?.let { "$it not counted because the rules engine failed." },
                s.steppedIn.takeIf { it > 0 }?.let { "Forge's AI made $it of Claude's decisions, because Claude's answers weren't possible." }).joinToString(" "),
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            Text("Games", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
        }
        val games = s.results.withIndex().reversed()
        itemsIndexed(games) { _, (i, r) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", Modifier.width(36.dp), color = Muted, fontSize = 14.sp)
                Column(Modifier.weight(1f)) {
                    Text(when { r.broken -> "Failed"; r.winner == null -> "Draw"; else -> names[r.winner!!] + if (kinds[0] != kinds[1]) " (${kinds[r.winner!!]})" else if (names[0] == names[1]) " (${if (r.winner == 0) "left" else "right"})" else "" },
                        color = r.winner?.let { SideColors[it] } ?: Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${r.reason.take(120)}, turn ${r.turns}", color = Muted, fontSize = 13.sp)
                }
                Text(r.life.joinToString(" : "), fontSize = 14.sp)
            }
        }
    }
    Problem(series, s)
    if (leaving) AlertDialog({ leaving = false }, title = { Text("Stop the games?") }, text = { Text("The results so far will be gone.") },
        confirmButton = { TextButton(onLeave) { Text("Stop and leave", color = Warning) } }, dismissButton = { TextButton({ leaving = false }) { Text("Keep playing") } })
}

private fun percent(x: Double) = "${(x * 100).roundToInt()}%"
private fun time(seconds: Double) = seconds.roundToInt().let { if (it < 60) "$it s" else if (it < 3600) "${it / 60} min ${it % 60} s" else "${it / 3600} h ${it % 3600 / 60} min" }
private fun List<GameResult>.average(of: (GameResult) -> Double) = if (isEmpty()) "–" else "%.1f".format(map(of).average())

@Composable
private fun Line(label: String, values: List<String>) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(label, Modifier.weight(1f), fontSize = 15.sp)
    values.forEachIndexed { i, v -> Text(v, Modifier.width(76.dp), color = SideColors[i], fontSize = 15.sp, textAlign = TextAlign.End) }
}

@Composable
private fun Problem(series: Series, s: SeriesUi) = s.problem?.let { problem ->
    AlertDialog({}, title = { Text("The game is waiting") }, text = { Text(problem) },
        confirmButton = { TextButton(series::retry) { Text("Try again") } }, dismissButton = { TextButton({ series.stop() }) { Text("Stop here") } })
} ?: Unit

/** Takes the place of the prompt while watching. */
@Composable
private fun WatchBar(series: Series, s: SeriesUi, onBack: () -> Unit) {
    var pause by remember { mutableLongStateOf(series.pause) }
    Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text("Game ${s.results.size + 1} of ${s.total}, wins ${s.wins(0)} : ${s.wins(1)}" + if (s.thinking) " · Claude is thinking…" else "", fontSize = 14.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((ms, label) in listOf(1800L to "Slow", 900L to "Normal", 400L to "Fast")) FilterChip(pause == ms, { pause = ms; series.pause = ms }, { Text(label) })
            Spacer(Modifier.weight(1f))
            Button(onBack) { Text("Statistics") }
        }
    }
}
