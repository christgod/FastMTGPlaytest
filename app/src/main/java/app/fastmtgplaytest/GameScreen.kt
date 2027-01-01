package app.fastmtgplaytest

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fastmtgplaytest.engine.*

internal val Highlight = Color(0xFFFFE066)
internal val Chosen = Color(0xFFFF8A3D)
internal val Fighting = Color(0xFFFF5A4D)
private val Gold = Color(0xFFE2BE5A)
/** The opponent's turn. */
internal val Theirs = Color(0xFFF0A078)
internal val Playable = Color(0xFF7FD1A8)

/** Background and text colour of a card. */
internal fun paint(card: CardUi): Pair<Color, Color> = when {
    card.hidden -> Color(0xFF4A3B2E) to Color.White
    card.land -> Color(0xFF8B7355) to Color.White
    card.colors.length > 1 -> Color(0xFFD9B84A) to Color.Black
    card.colors == "W" -> Color(0xFFF3EBCF) to Color.Black
    card.colors == "U" -> Color(0xFF2F78B7) to Color.White
    card.colors == "B" -> Color(0xFF35303A) to Color.White
    card.colors == "R" -> Color(0xFFB8402F) to Color.White
    card.colors == "G" -> Color(0xFF2E7D46) to Color.White
    else -> Color(0xFF9AA3A8) to Color.Black
}

@Composable
fun ManaDot(symbol: Char) {
    val color = when (symbol) { 'W' -> Color(0xFFF3EBCF); 'U' -> Color(0xFF6FB1E4); 'B' -> Color(0xFF8D8494); 'R' -> Color(0xFFE57461); 'G' -> Color(0xFF6BBF7F); else -> Color(0xFFC5CBCE) }
    Box(Modifier.size(20.dp).background(color, CircleShape), contentAlignment = Alignment.Center) { Text("$symbol", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 12.sp) }
}

/** The table. [watching] takes the place of the prompt when two computer players are playing. */
@Composable
fun GameScreen(table: Table, onLeave: () -> Unit, watching: (@Composable () -> Unit)? = null) {
    val s by table.state.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf<CardUi?>(null) }
    var zone by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var planOf by remember { mutableStateOf<String?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var dismissed by remember(table) { mutableStateOf(false) }
    BackHandler(watching == null) { if (s.result != null) onLeave() else leaving = true }

    val you = s.you; val opponent = s.opponent
    if (you == null || opponent == null) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    val look: (CardUi) -> Unit = { shown = it }
    fun onPlan(p: PlayerUi): (() -> Unit)? = if (p.name in s.plans) { { planOf = p.name } } else null

    val glider = remember(table) { Glider() }
    remember(s) { glider.update(s) }
    CompositionLocalProvider(LocalGlider provides glider) { Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            key(s.game) { PlayerBar(opponent, "opponent", table, onPlan(opponent)) { zone = false to it } }
            CommandZone(opponent, table, look)
            Field(opponent, Modifier.weight(1f), landsFirst = true, table, look)
            val active = if (s.yourTurn) Accent else Theirs
            Column(Modifier.fillMaxWidth().background(Panel).padding(start = 10.dp, end = 10.dp, bottom = 5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The arrow points at the player whose turn it is.
                    if (s.turn > 0) Text(if (s.yourTurn) "▼" else "▲", Modifier.padding(end = 8.dp), fontSize = 18.sp, color = active)
                    Text(if (s.turn == 0) "Before the game" else "Turn ${s.turn} · ${if (s.yourTurn && watching == null) "yours" else (if (s.yourTurn) you.name else opponent.name) + "’s"}", Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (s.turn == 0) Muted else active, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (s.cost > 0) Text("≈ $%.2f".format(s.cost), fontSize = 12.sp, color = Muted)
                    TextButton({ showLog = true }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.height(34.dp)) { Text("Log", fontSize = 13.sp) }
                    if (watching == null) TextButton({ leaving = true }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.height(34.dp)) { Text("Leave", fontSize = 13.sp) }
                }
                if (s.turn > 0) TurnSteps(s.step, active)
            }
            s.stack.forEach { item -> StackRow(item, s, if (item.yours) (if (watching != null) you.name else "You") else if (watching != null) opponent.name else "Opponent", table, look) }
            // Between the two fields, so the lands that pay for it and its targets can still be tapped.
            s.casting?.let { c -> BigCard(c, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp).then(glider.spot(listOf(c.id))).width(300.dp).border(2.dp, Highlight, RoundedCornerShape(8.dp)).clickable { look(c) }, lines = 5) }
            Field(you, Modifier.weight(1f), landsFirst = false, table, look)
            CommandZone(you, table, look)
            key(s.game) { PlayerBar(you, "you", table, onPlan(you)) { zone = true to it } }
            // Cards to choose or play that lie outside hand and battlefield come first in the hand row. The command zone has its own place.
            val elsewhere = listOf(you, opponent).flatMap { p -> (p.graveyard + p.exile).filter { it.selectable || it.chosen } } + you.castable.filter { c -> you.command.none { it.id == c.id } }
            FlowRow(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                elsewhere.distinctBy { it.id }.forEach { c ->
                    val from = when { (you.graveyard + opponent.graveyard).any { it.id == c.id } -> "Graveyard"; (you.exile + opponent.exile).any { it.id == c.id } -> "Exile"; else -> "Library" }
                    TextCard(c, { table.tapCard(c.id) }, { look(c) }, glider.spot(listOf(c.id)), from = from)
                }
                you.hand.groupBy { it.copy(id = 0) }.values.forEach { same -> val c = same.first(); TextCard(c, { table.tapCard(c.id) }, { look(c) }, glider.spot(same.map { it.id }), count = same.size) }
            }
            if (watching != null) watching() else PromptBar(s, table)
        }
        LinkLines(s, glider)
        GlidingCards(glider)
        Strikes(s, glider)
        TurnBanner(s, watching != null)
        PlayedCard(s, table::skipMoment)
        s.ask?.let { AskPanel(it, look, Modifier.align(Alignment.BottomCenter)) }
        val result = s.result
        if (result != null && !dismissed) Card(Modifier.align(Alignment.Center).padding(32.dp), border = BorderStroke(1.dp, Accent)) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(result, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Turn ${s.turn}, ${you.life} to ${opponent.life} life" + if (s.cost > 0) ", about $%.2f".format(s.cost) else "", color = Muted)
                s.crash?.let { Text(it.take(600), fontSize = 11.sp, color = Warning, modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ dismissed = true }) { Text("Look at the table") }
                    Button(onLeave) { Text("Done") }
                }
            }
        }
    } }

    zone?.let { (mine, name) -> ZoneDialog(name, if (mine) you else opponent, table, look) { zone = null } }
    planOf?.let { name -> s.plans[name]?.let { PlanDialog(name, it) { planOf = null } } }
    if (showLog) LogDialog(s.log) { showLog = false }
    if (leaving) AlertDialog({ leaving = false }, title = { Text("Leave this game?") }, text = { Text("The game ends and can't be continued.") },
        confirmButton = { TextButton(onLeave) { Text("Leave", color = Warning) } }, dismissButton = { TextButton({ leaving = false }) { Text("Keep playing") } })
    shown?.let { CardDialog(it) { shown = null } }
}

@Composable
private fun PlayerBar(p: PlayerUi, side: String, table: Table, onPlan: (() -> Unit)?, onZone: (String) -> Unit) {
    val border = when { p.chosen -> Chosen; p.selectable -> Highlight; else -> Color.Transparent }
    val glider = LocalGlider.current!!
    val halfCard = with(LocalDensity.current) { androidx.compose.ui.geometry.Offset(48.dp.toPx(), 25.dp.toPx()) }
    Row(Modifier.fillMaxWidth().padding(2.dp).border(2.dp, border, RoundedCornerShape(8.dp)).clickable(enabled = p.selectable) { table.tapPlayer(p.id) }.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${p.life}", glider.pile("$side.life", halfCard), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = if (p.life <= 5) Warning else Color.White)
        LifeChange(p.life)
        // As a target, the whole bar stands for the player.
        Column(Modifier.weight(1f).then(if (onPlan == null || p.selectable) Modifier else Modifier.clickable(onClick = onPlan).padding(vertical = 6.dp))) {
            Text(if (onPlan == null) p.name else "${p.name} · plan", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (onPlan == null) Color.Unspecified else Accent)
            val extra = listOf(p.counters, if (p.mana.isEmpty()) "" else "mana ${p.mana}", if (p.commanderDamage.isEmpty()) "" else "commander damage ${p.commanderDamage}").filter { it.isNotEmpty() }
            if (extra.isNotEmpty()) Text(extra.joinToString(" · "), fontSize = 11.sp, color = Warning, maxLines = 2)
        }
        Text("Hand ${p.hand.size}", glider.pile("$side.hand", halfCard), fontSize = 12.sp, color = Muted)
        Text("Library ${p.library}", glider.pile("$side.library", halfCard), fontSize = 12.sp, color = Muted)
        for ((name, cards) in listOf("Graveyard" to p.graveyard, "Exile" to p.exile)) if (cards.isNotEmpty())
            Text("$name ${cards.size}", glider.pile("$side.${name.lowercase()}", halfCard).clickable { onZone(name) }.padding(vertical = 6.dp), fontSize = 12.sp, color = Accent)
    }
}

/** Behind a player's lands, and unlike any card on the battlefield. Takes no room while it is empty. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommandZone(p: PlayerUi, table: Table, look: (CardUi) -> Unit) {
    if (p.command.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp).background(Color(0xFF2B2140), RoundedCornerShape(8.dp)).border(1.dp, Gold.copy(alpha = .5f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("♛ Command", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        p.command.forEach { c ->
            val (back, ink) = paint(c); val shape = RoundedCornerShape(50)
            val border = when { c.chosen -> Chosen; c.selectable -> Highlight; c.playable -> Playable; else -> Gold }
            Row(LocalGlider.current!!.spot(listOf(c.id)).weight(1f, fill = false).clip(shape).background(back).border(if (c.chosen || c.selectable || c.playable) 3.dp else 1.dp, border, shape)
                .combinedClickable(onLongClick = { look(c) }) { table.tapCard(c.id) }.heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.name, Modifier.weight(1f, fill = false), color = ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(c.cost.replace("{", "").replace("}", ""), color = ink.copy(alpha = .85f), fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

/** The battlefield of one player: creatures near the middle of the table, lands at the edge. */
@Composable
private fun Field(p: PlayerUi, modifier: Modifier, landsFirst: Boolean, table: Table, look: (CardUi) -> Unit) {
    val creatures = p.battlefield.filter { it.creature }; val lands = p.battlefield.filter { it.land && !it.creature }
    val others = p.battlefield.filter { !it.creature && !it.land }
    val rows = listOf(lands, others, creatures).let { if (landsFirst) it else it.reversed() }.filter { it.isNotEmpty() }
    // A full table starts at the middle, where the creatures are.
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState(), reverseScrolling = landsFirst).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, if (landsFirst) Alignment.Bottom else Alignment.Top)) {
        for (row in rows) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Cards that look the same are drawn once, with a count.
            val attached = p.battlefield.map { it.note }.toSet()
            row.groupBy { c -> if (c.creature && !c.token || c.commander || "on ${c.name}" in attached) c else c.copy(id = 0) }.values.forEach { same ->
                val c = same.first()
                TextCard(c, { table.tapCard(c.id) }, { look(c) }, LocalGlider.current!!.spot(same.map { it.id }), count = same.size, small = c.land)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TextCard(c: CardUi, onTap: (() -> Unit)?, onLook: () -> Unit, modifier: Modifier = Modifier, count: Int = 1, from: String? = null, small: Boolean = false) {
    val (back, ink) = paint(c)
    val border = when { c.chosen -> Chosen; c.selectable -> Highlight; c.attacking || c.blocking -> Fighting; c.playable -> Playable; else -> Color.Black.copy(alpha = .4f) }
    val shape = RoundedCornerShape(6.dp)
    val fade by animateFloatAsState(if (c.tapped) .55f else 1f, label = "tapped")
    Column(modifier.width(96.dp).heightIn(min = if (small) 30.dp else 50.dp).alpha(fade).clip(shape).background(back)
        .border(if (c.chosen || c.selectable || c.playable || c.attacking || c.blocking) 3.dp else 1.dp, border, shape).then(if (onTap == null) Modifier else Modifier.combinedClickable(onLongClick = onLook, onClick = onTap)).padding(horizontal = 6.dp, vertical = 4.dp)) {
        Text((if (count > 1) "$count× " else "") + c.name, color = ink, fontSize = 12.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val state = listOfNotNull(from, "tapped".takeIf { c.tapped }, "attacking".takeIf { c.attacking }, c.note.ifEmpty { null }, "just arrived".takeIf { c.sick && c.creature }, c.counters.ifEmpty { null }, "${c.damage} damage".takeIf { c.damage > 0 })
        if (state.isNotEmpty()) Text(state.joinToString(", "), color = ink.copy(alpha = .85f), fontSize = 10.sp, lineHeight = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (c.cost.isNotEmpty() || c.stats.isNotEmpty()) Row {
            Text(c.cost.replace("{", "").replace("}", ""), Modifier.weight(1f), color = ink.copy(alpha = .85f), fontSize = 11.sp, lineHeight = 12.sp, maxLines = 1)
            Text(c.stats, color = ink, fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StackRow(item: StackUi, s: TableUi, who: String, table: Table, look: (CardUi) -> Unit) {
    // An ability's source stays on the battlefield; only a spell itself lies here.
    val spell = item.card?.id?.takeIf { id -> listOfNotNull(s.you, s.opponent).none { p -> p.battlefield.any { it.id == id } } }
    val glider = LocalGlider.current!!
    Row(glider.spot(listOfNotNull(spell)).then(glider.stackSpot(item.id)).fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp).background(Color(0xFF3A2F55), RoundedCornerShape(6.dp))
        .border(2.dp, if (item.selectable) Highlight else Color.Transparent, RoundedCornerShape(6.dp))
        .combinedClickable(onLongClick = { item.card?.let(look) }) { table.tapStack(item.id) }.padding(8.dp)) {
        Text("$who: ", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(item.text, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PromptBar(s: TableUi, table: Table) {
    // Forge's prompt for "you may act now" only repeats what the table shows.
    val free = s.prompt.startsWith("Priority:")
    val attack = s.prompt.startsWith("Select creatures to attack")
    val prompt = when {
        attack -> "Tap the creatures that attack."
        !free -> s.prompt.lines().filter { it.isNotBlank() }.joinToString("\n")
        s.stack.isNotEmpty() -> "Respond by playing a framed card, or let it happen."
        s.yourTurn -> "Your move. Tap a framed card to play it."
        else -> "You may act now."
    }
    val ok = when {
        attack -> if (s.you?.battlefield?.any { it.attacking } == true) "Attack" else "No attack"
        s.ok == "Auto" -> "Pay"
        !free -> s.ok.ifEmpty { "OK" }
        s.stack.isNotEmpty() -> "Let it happen"
        s.yourTurn && "precombat" in s.phase -> "To combat"
        else -> "Continue"
    }
    Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 10.dp, vertical = 6.dp)) {
        if (s.chat.isNotEmpty()) Text("Claude: “${s.chat}”", fontSize = 13.sp, color = Color(0xFFE9A98F), maxLines = 2, overflow = TextOverflow.Ellipsis)
        s.log.takeLast(2).forEach { Text(it.lines().first(), fontSize = 11.sp, lineHeight = 13.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (s.thinking) Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Text("  Claude is thinking…", fontSize = 14.sp)
        } else Text(prompt, fontSize = 14.sp, lineHeight = 17.sp, modifier = Modifier.heightIn(max = 90.dp).verticalScroll(rememberScrollState()))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(table::cancel, Modifier.weight(1f), enabled = s.cancelEnabled) { Text(if (s.cancel == "Alpha Strike") "Attack with all" else s.cancel.ifEmpty { "Cancel" }, maxLines = 1) }
            Button(table::ok, Modifier.weight(1f), enabled = s.okEnabled) { Text(ok, maxLines = 1) }
        }
    }
}

// --- questions ---

@Composable
private fun AskPanel(ask: Ask, look: (CardUi) -> Unit, modifier: Modifier) {
    var hidden by remember(ask) { mutableStateOf(false) }
    val picked = remember(ask) { mutableStateOf((ask as? Ask.Pick)?.preselected.orEmpty()) } // kept while looking at the table
    val browse = ask is Ask.Pick && ask.browse && !hidden
    Surface(modifier.fillMaxWidth().then(if (browse) Modifier.fillMaxHeight(.94f) else Modifier), color = Color(0xFF24392F), shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), shadowElevation = 12.dp) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ask.title, Modifier.weight(1f).heightIn(max = 160.dp).verticalScroll(rememberScrollState()), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                TextButton({ hidden = !hidden }) { Text(if (hidden) "Answer" else "See table") }
            }
            ask.card?.takeIf { !hidden }?.let { TextButton({ look(it) }, contentPadding = PaddingValues(0.dp)) { Text("Show ${it.name}") } }
            if (!hidden) when (ask) {
                is Ask.Pick -> if (ask.browse) BrowseBody(ask, picked, look) else PickBody(ask, picked, look)
                is Ask.Split -> SplitBody(ask)
                is Ask.Text -> TextBody(ask)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickBody(ask: Ask.Pick, state: MutableState<List<Int>>, look: (CardUi) -> Unit) {
    var picked by state
    val instant = ask.max == 1 && ask.min == 1
    LazyColumn(Modifier.heightIn(max = 380.dp).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(ask.options) { i, option ->
            val on = i in picked
            val (back, ink) = option.card?.let(::paint) ?: (Panel to Color.White)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(back).border(if (on) 3.dp else 0.dp, if (on) Chosen else Color.Transparent, RoundedCornerShape(8.dp))
                .combinedClickable(onLongClick = { option.card?.let(look) }) {
                    if (instant) ask.reply(listOf(i))
                    else picked = if (on) picked - i else if (ask.max == 1) listOf(i) else if (picked.size < ask.max) picked + i else picked
                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (on && ask.ordered) Text("${picked.indexOf(i) + 1}. ", color = ink, fontWeight = FontWeight.Bold)
                Text(option.label, Modifier.weight(1f), color = ink, fontSize = 15.sp)
                option.card?.takeIf { it.name == option.label }?.let { Text(it.stats.ifEmpty { it.cost.replace("{", "").replace("}", "") }, color = ink, fontSize = 13.sp) }
            }
        }
    }
    if (!instant) PickButtons(ask, picked)
}

@Composable
private fun PickButtons(ask: Ask.Pick, picked: List<Int>) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ask.max > 0) Text(if (ask.min == ask.max) "${picked.size} of ${ask.max}" else "${picked.size} chosen, ${ask.min} to ${ask.max}", Modifier.weight(1f), color = Muted, fontSize = 14.sp)
        else Spacer(Modifier.weight(1f))
        Button({ ask.reply(picked) }, enabled = picked.size in ask.min..ask.max) { Text(if (picked.isEmpty() && ask.max > 0) "Take none" else "OK") }
    }
}

/** Many cards, such as a library: searchable, sortable, identical cards in one row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.BrowseBody(ask: Ask.Pick, state: MutableState<List<Int>>, look: (CardUi) -> Unit) {
    var picked by state
    var search by remember(ask) { mutableStateOf("") }
    var sort by remember(ask) { mutableStateOf(Ask.Sort.NAME) }
    var all by remember(ask) { mutableStateOf(false) }
    val rows = remember(ask, search, sort, all) { ask.rows(search, sort, all) }
    val list = rememberLazyListState()
    LaunchedEffect(search, sort, all) { list.scrollToItem(0) }
    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name, type or rules text") },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        trailingIcon = if (search.isEmpty()) null else { { TextButton({ search = "" }) { Text("Clear") } } })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Sort", color = Muted, fontSize = 13.sp)
        for (s in Ask.Sort.entries) FilterChip(sort == s, { sort = s }, { Text(s.label) })
        Spacer(Modifier.weight(1f))
        if (ask.others.isNotEmpty()) FilterChip(all, { all = !all }, { Text("Show all ${ask.options.size + ask.others.size}") })
    }
    LazyColumn(Modifier.weight(1f).padding(top = 4.dp), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (rows.isEmpty()) item { Text("No card matches.", color = Muted) }
        items(rows) { row ->
            val c = row.card; val (back, ink) = paint(c); val mine = row.picks.filter { it in picked }
            val pickable = row.picks.isNotEmpty() && ask.max > 0
            Row(Modifier.fillMaxWidth().alpha(if (pickable || ask.max == 0) 1f else .5f).clip(RoundedCornerShape(8.dp)).background(back)
                .border(if (mine.isEmpty()) 0.dp else 3.dp, if (mine.isEmpty()) Color.Transparent else Chosen, RoundedCornerShape(8.dp))
                .combinedClickable(onLongClick = { look(c) }) {
                    val next = row.picks.firstOrNull { it !in picked }
                    when {
                        !pickable -> look(c)
                        mine.isEmpty() && ask.max == 1 -> picked = listOf(next!!)
                        next != null && picked.size < ask.max -> picked = picked + next // another copy
                        else -> picked = picked - mine.toSet()
                    }
                }.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text((if (row.count > 1) "${row.count}× " else "") + c.name, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(listOf(c.type, row.zone).filter { it.isNotEmpty() }.joinToString(" · "), color = ink.copy(alpha = .85f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (mine.isNotEmpty() && row.picks.size > 1) Text("${mine.size} chosen  ", color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Column(horizontalAlignment = Alignment.End) {
                    Text(c.cost.replace("{", "").replace("}", ""), color = ink, fontSize = 13.sp)
                    if (c.stats.isNotEmpty()) Text(c.stats, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    PickButtons(ask, picked)
}

@Composable
private fun SplitBody(ask: Ask.Split) {
    var amounts by remember(ask) { mutableStateOf(ask.start) }
    fun change(i: Int, by: Int) { amounts = amounts.toMutableList().also { it[i] = (it[i] + by).coerceIn(0, ask.total) } }
    ask.options.forEachIndexed { i, option ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(option.label + (option.card?.stats?.let { if (it.isEmpty()) "" else " ($it)" } ?: ""), Modifier.weight(1f), fontSize = 15.sp)
            TextButton({ change(i, -1) }) { Text("−", fontSize = 22.sp) }
            Text("${amounts[i]}", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton({ change(i, 1) }) { Text("+", fontSize = 22.sp) }
        }
    }
    val problem = ask.problem(amounts)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(problem?.let { "$it (now ${amounts.sum()})" }.orEmpty(), Modifier.weight(1f), color = Warning, fontSize = 14.sp)
        Button({ ask.reply(amounts) }, enabled = problem == null) { Text("OK") }
    }
}

@Composable
private fun TextBody(ask: Ask.Text) {
    var text by remember(ask) { mutableStateOf(ask.start) }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (ask.numeric) KeyboardType.Number else KeyboardType.Text))
        TextButton({ ask.reply(null) }) { Text("Cancel") }
        Button({ ask.reply(text) }, enabled = !ask.numeric || text.toIntOrNull() != null) { Text("OK") }
    }
}

// --- looking closer ---

@Composable
private fun ZoneDialog(name: String, p: PlayerUi, table: Table, look: (CardUi) -> Unit, onClose: () -> Unit) {
    val cards = if (name == "Exile") p.exile else p.graveyard
    AlertDialog(onClose, title = { Text("$name of ${p.name}") }, confirmButton = { TextButton(onClose) { Text("Close") } }, text = {
        FlowRow(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            cards.forEach { c -> TextCard(c, { if (c.selectable || c.playable) { table.tapCard(c.id); onClose() } else look(c) }, { look(c) }) }
        }
    })
}

@Composable
private fun PlanDialog(name: String, plan: PlanUi, onClose: () -> Unit) {
    var notes by remember { mutableStateOf(false) }
    AlertDialog(onClose, title = { Text("$name’s plan") }, confirmButton = { TextButton(onClose) { Text("Close") } }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("For this deck", color = Accent, fontWeight = FontWeight.Bold)
            Text(plan.strategy.ifEmpty { "No plan was made before this game." }, fontSize = 14.sp)
            Text("Right now", color = Accent, fontWeight = FontWeight.Bold)
            if (notes) Text(plan.notes.ifEmpty { "No notes." }, fontSize = 14.sp)
            else OutlinedButton({ notes = true }) { Text("Show notes (may reveal its hand)") }
        }
    })
}

/** The turn from left to right, with the current step filled in the colour of the player whose turn it is. */
@Composable
private fun TurnSteps(now: Step?, active: Color) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
    for (step in Step.entries) {
        val here = step == now; val past = now != null && step < now
        Text(step.label, Modifier.weight(1f).background(if (here) active else if (past) active.copy(alpha = .3f) else Color.White.copy(alpha = .07f), RoundedCornerShape(4.dp)).padding(vertical = 2.dp),
            fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, textAlign = TextAlign.Center, fontWeight = if (here) FontWeight.Bold else FontWeight.Normal, color = if (here) Color.Black else Color.White.copy(alpha = .75f))
    }
}

@Composable
private fun LogDialog(log: List<String>, onClose: () -> Unit) {
    val state = rememberLazyListState(log.lastIndex.coerceAtLeast(0))
    AlertDialog(onClose, title = { Text("What happened") }, confirmButton = { TextButton(onClose) { Text("Close") } }, text = {
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(log) { line -> Text(line, fontSize = 13.sp, fontWeight = if (line.startsWith("Turn ")) FontWeight.Bold else FontWeight.Normal, color = if (line.startsWith("Turn ")) Accent else Color.Unspecified) }
        }
    })
}

/** The full picture, with the current rules text below it. */
@Composable
private fun CardDialog(card: CardUi, onClose: () -> Unit) {
    val context = LocalContext.current
    var loading by remember(card.name) { mutableStateOf(true) }
    val image by produceState<Bitmap?>(null, card.name) { value = CardImages.load(context, card); loading = false }
    Dialog(onClose) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onClose).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            val bitmap = image
            if (bitmap != null) Image(bitmap.asImageBitmap(), card.name, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.FillWidth)
            else if (loading) CircularProgressIndicator(Modifier.padding(24.dp))
            val (back, ink) = paint(card)
            Column(Modifier.fillMaxWidth().padding(top = 8.dp).background(back, RoundedCornerShape(12.dp)).padding(14.dp)) {
                Text("${card.name}  ${card.cost}", color = ink, fontWeight = FontWeight.Bold)
                if (card.type.isNotEmpty()) Text(card.type + if (card.stats.isEmpty()) "" else "  ${card.stats}", color = ink, fontSize = 14.sp)
                if (card.text.isNotEmpty()) Text(card.text, color = ink, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                if (card.counters.isNotEmpty()) Text("Counters: ${card.counters}", color = ink, fontSize = 14.sp)
                if (!loading && bitmap == null && !card.hidden) Text("No picture available.", color = ink.copy(alpha = .7f), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
