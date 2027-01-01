package app.fastmtgplaytest

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fastmtgplaytest.engine.*
import kotlin.math.roundToInt

val Accent = Color(0xFF7FD1A8)
val Felt = Color(0xFF12211A)
val Panel = Color(0xFF1C3027)
val Muted = Color(0xFFA9BDB2)
val Warning = Color(0xFFF0A868)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = App.get(this)
        setContent {
            MaterialTheme(darkColorScheme(primary = Accent, onPrimary = Felt, background = Felt, surface = Felt, surfaceVariant = Panel,
                surfaceContainerHigh = Panel, surfaceContainerHighest = Panel, surfaceContainer = Panel, secondaryContainer = Color(0xFF2F5243))) {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.safeDrawingPadding()) { Screens(app) } }
            }
        }
    }
}

@Composable
private fun Screens(app: App) {
    var screen by rememberSaveable { mutableStateOf("play") }
    var deckName by rememberSaveable { mutableStateOf<String?>(null) }
    val duel = app.duel
    if (duel != null) return GameScreen(duel.table, onLeave = app::leave)
    app.series?.let { return SeriesScreen(it, onAgain = app::seriesAgain, onLeave = app::leaveSeries) }
    var preconsFrom by rememberSaveable { mutableStateOf("decks") }
    val openPrecons = { preconsFrom = screen; screen = "precons" }
    BackHandler(screen != "play") { screen = if (screen == "precons") preconsFrom else if (screen == "edit" && deckName != null) "deck" else if (screen == "deck" || screen == "edit") "decks" else "play" }
    when (screen) {
        "deck" -> {
            val deck = app.decks.find { it.name == deckName }
            if (deck == null) LaunchedEffect(Unit) { screen = "decks" }
            else DeckScreen(app, deck, onEdit = { screen = "edit" }, onBack = { screen = "decks" })
        }
        "precons" -> PreconsScreen(app, onBack = { screen = preconsFrom })
        "edit" -> EditDeck(app, app.decks.find { it.name == deckName }, onDone = { deckName = it ?: deckName; screen = if (deckName == null) "decks" else "deck" })
        else -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when (screen) {
                    "decks" -> DecksScreen(app, onOpen = { deckName = it; screen = "deck" }, onNew = { deckName = null; screen = "edit" }, onPrecons = openPrecons)
                    "settings" -> SettingsScreen(app.settings)
                    else -> PlayScreen(app, onDecks = { screen = "decks" }, onPrecons = openPrecons, onSettings = { screen = "settings" })
                }
            }
            Row(Modifier.fillMaxWidth().background(Panel)) {
                for ((id, label) in listOf("play" to "Play", "decks" to "Decks", "settings" to "Settings")) TextButton({ screen = id }, Modifier.weight(1f).height(56.dp)) {
                    Text(label, color = if (screen == id) Accent else Muted, fontWeight = if (screen == id) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))

@Composable
private fun Label(text: String) = Text(text, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))

@Composable
private fun <T> Choice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(value == selected, { onSelect(value) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label, maxLines = 1) }
        }
    }
}

// --- start of a game ---

@Composable
private fun PlayScreen(app: App, onDecks: () -> Unit, onPrecons: () -> Unit, onSettings: () -> Unit) {
    val settings = app.settings
    var commander by remember { mutableStateOf(settings.last("format") != "normal") }
    var claudeOpponent by remember { mutableStateOf(settings.last("opponent") != "forge") }
    var versus by remember { mutableStateOf(settings.last("mode") == "ai") }
    // Forge unless chosen otherwise, since many games with Claude cost money.
    var claudes by remember { mutableStateOf(listOf(settings.last("ai1") == "claude", settings.last("ai2") == "claude")) }
    var games by remember { mutableStateOf(settings.last("games") ?: "20") }
    var budget by remember { mutableStateOf(settings.last("budget") ?: "5") }
    val claude = if (versus) claudes.any { it } else claudeOpponent
    val limit = budget.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }; val count = games.toIntOrNull()?.takeIf { it in 1..1000 }
    var mine by remember { mutableStateOf(settings.last("mine")) }
    var theirs by remember { mutableStateOf(settings.last("theirs")) }
    var problems by remember { mutableStateOf<List<String>?>(null) }
    val myDeck = app.decks.find { it.name == mine }; val theirDeck = app.decks.find { it.name == theirs }

    fun go() {
        problems = null
        if (versus) app.startSeries(listOf(myDeck!!, theirDeck!!), claudes, commander, count!!, limit ?: 0.0) else app.start(myDeck!!, theirDeck!!, commander, claude)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Title("MTG Playtest")
        Choice(listOf(false to "You play", true to "AI against AI"), versus) { versus = it; settings.remember("mode", if (it) "ai" else "you") }
        Label("Format")
        Choice(listOf(true to "Commander", false to "Normal, 20 life"), commander) { commander = it; settings.remember("format", if (it) "commander" else "normal") }
        if (!versus) Label("Opponent")
        if (!versus) Choice(listOf(true to "Claude", false to "Forge AI"), claude) { claudeOpponent = it; settings.remember("opponent", if (it) "claude" else "forge") }
        if (!versus) Text(if (claude) "Thinks about every move. Needs internet and your API key, which is billed per use." else "The rules engine's own computer player. Free and offline.",
            color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        if (app.decks.isEmpty()) {
            Label("Decks")
            Text("You need at least one deck. Both sides can play the same one.")
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onPrecons) { Text("Add a precon") }
                OutlinedButton(onDecks) { Text("Add your own") }
            }
        } else {
            @Composable fun Player(i: Int) = Box(Modifier.padding(top = 8.dp)) {
                Choice(listOf(false to "Forge AI", true to "Claude"), claudes[i]) { on -> claudes = claudes.toMutableList().also { it[i] = on }; settings.remember("ai${i + 1}", if (on) "claude" else "forge") }
            }
            Label(if (versus) "First deck, played by" else "Your deck")
            DeckPicker(app, myDeck, onPrecons) { mine = it.name; settings.remember("mine", it.name) }
            if (versus) Player(0)
            Label(if (versus) "Second deck, played by" else if (claude) "Claude's deck" else "Forge AI's deck")
            DeckPicker(app, theirDeck, onPrecons) { theirs = it.name; settings.remember("theirs", it.name) }
            if (versus) {
                Player(1)
                Label("Number of games")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(games, { games = it.filter(Char::isDigit).take(4); settings.remember("games", games) }, Modifier.width(92.dp), singleLine = true, isError = count == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    for (n in listOf("1", "10", "50", "100")) FilterChip(games == n, { games = n; settings.remember("games", n) }, { Text(n) })
                }
                if (claude) {
                    Label("Stop after spending about (US dollars)")
                    OutlinedTextField(budget, { budget = it.filter { c -> c.isDigit() || c in ".," }.take(6); settings.remember("budget", budget) }, Modifier.width(140.dp), singleLine = true, isError = limit == null,
                        prefix = { Text("$") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Text("Claude is asked many times per game, and each answer is billed to your API key. The cost shown is an estimate. Start with one game.", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                }
                Text("The decks take turns going first. Keep the app open while they play.", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }
        Spacer(Modifier.height(24.dp))
        app.startError?.let { Text("Something went wrong: $it", color = Warning) }
        if (!app.ready && app.startError == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Preparing the card database. The first start takes a little longer.", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
        if (claude && !settings.hasKey) OutlinedButton(onSettings, Modifier.fillMaxWidth()) { Text("Add your Claude API key") }
        val decks = listOfNotNull(myDeck, theirDeck).distinct(); val parsed = decks.mapNotNull { app.parsed[it] }
        Button({
            val found = decks.flatMap { deck ->
                val p = app.parsed.getValue(deck)
                listOfNotNull(
                    if (commander && p.commanders.isEmpty()) "${deck.name} has no commander. Open the deck to choose one." else null,
                    if (p.unknown.isNotEmpty()) "${deck.name}: ${p.unknown.size} unknown line(s) will be left out." else null,
                    p.problem(commander)?.let { "${deck.name} ${it.removePrefix("Deck ")}" },
                )
            }
            if (found.isEmpty()) go() else problems = found
        }, Modifier.fillMaxWidth().height(56.dp).padding(top = 4.dp), enabled = app.ready && !app.starting && myDeck != null && theirDeck != null && parsed.size == decks.size && (!claude || settings.hasKey) && (!versus || count != null && (!claude || limit != null))) {
            Text(if (app.starting) "Shuffling…" else if (versus) "Start games" else "Start game", fontSize = 18.sp)
        }
        Spacer(Modifier.height(20.dp))
    }
    problems?.let { list ->
        val playable = !commander || listOfNotNull(myDeck, theirDeck).all { app.parsed[it]?.commanders?.isNotEmpty() == true }
        AlertDialog({ problems = null }, title = { Text("Check the decks") }, text = { Text(list.joinToString("\n\n")) },
            confirmButton = { if (playable) TextButton(::go) { Text("Play anyway") } }, dismissButton = { TextButton({ problems = null }) { Text("Back") } })
    }
}

@Composable
private fun DeckPicker(app: App, selected: DeckList?, onPrecons: () -> Unit, onSelect: (DeckList) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).clickable { open = true }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(selected?.name ?: "Choose a deck", Modifier.weight(1f), color = if (selected == null) Muted else Color.Unspecified, fontSize = 17.sp)
            Text("▾", color = Muted)
        }
        DropdownMenu(open, { open = false }) {
            app.decks.forEach { deck -> DropdownMenuItem({ Text(deck.name) }, { onSelect(deck); open = false }) }
            HorizontalDivider()
            DropdownMenuItem({ Text("Add a precon…", color = Accent) }, { open = false; onPrecons() })
        }
    }
}

// --- decks ---

@Composable
private fun DecksScreen(app: App, onOpen: (String) -> Unit, onNew: () -> Unit, onPrecons: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Title("Decks") }
            OutlinedButton(onPrecons) { Text("Precons") }
            Spacer(Modifier.width(8.dp))
            Button(onNew) { Text("New deck") }
        }
        if (app.decks.isEmpty()) Text("Paste a decklist from Moxfield, Archidekt, the scanner app or anywhere else, one card per line. Or add a ready-made Commander deck with Precons.", color = Muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(app.decks, { it.name }) { deck ->
                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).clickable { onOpen(deck.name) }.padding(16.dp)) {
                    Text(deck.name, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    val p = app.parsed[deck]
                    Text(if (p == null) "Reading…" else listOfNotNull("${p.size} cards", p.commanders.joinToString(" & ") { it.name }.ifEmpty { null },
                        if (p.unknown.isEmpty()) null else "${p.unknown.size} unknown").joinToString(" · "), color = Muted, fontSize = 14.sp)
                }
            }
        }
    }
}

/** All Commander precons; a tap adds one to the user's decks. */
@Composable
private fun PreconsScreen(app: App, onBack: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val precons = app.precons
    var colors by rememberSaveable { mutableStateOf("") }
    var exact by rememberSaveable { mutableStateOf(true) }
    var sort by rememberSaveable { mutableStateOf(Precon.Sort.NEWEST) }
    val shown = remember(precons, search, colors, exact, sort) { precons.orEmpty().filter { it.matches(search) && it.hasColors(colors.toSet(), exact) }.sortedWith(sort.order) }
    val mine = app.decks.map { it.name }.toSet()
    val list = rememberLazyListState()
    var seen by rememberSaveable { mutableStateOf("") }
    val filter = "$search|$colors|$exact|$sort"
    LaunchedEffect(filter) { if (seen != filter && seen.isNotEmpty()) list.scrollToItem(0); seen = filter }
    Column(Modifier.fillMaxSize()) {
        TextButton(onBack, Modifier.padding(horizontal = 8.dp)) { Text("‹ Back") }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("Commander precons", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
                label = { Text("Deck, commander, set or year") }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                trailingIcon = if (search.isEmpty()) null else { { TextButton({ search = "" }) { Text("Clear") } } })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                for (c in "WUBRGC") {
                    val on = c in colors
                    Box(Modifier.size(38.dp).clip(CircleShape).border(2.dp, if (on) Accent else Color.Transparent, CircleShape)
                        // Colourless can't be combined with colours.
                        .toggleable(on, role = Role.Checkbox) { colors = if (on) colors.filter { it != c } else if (c == 'C') "C" else colors.replace("C", "") + c }
                        .alpha(if (on || colors.isEmpty()) 1f else .4f), contentAlignment = Alignment.Center) { ManaDot(c) }
                }
                if (colors.isNotEmpty()) { Spacer(Modifier.weight(1f)); TextButton({ colors = "" }) { Text("Clear") } }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Sort", color = Muted, fontSize = 13.sp)
                for (s in Precon.Sort.entries) FilterChip(sort == s, { sort = s }, { Text(s.label) })
            }
            if (precons != null) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (shown.size == 1) "1 deck" else "${shown.size} decks", Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                if (colors.any { it != 'C' }) {
                    FilterChip(exact, { exact = true }, { Text("Exactly these") })
                    FilterChip(!exact, { exact = false }, { Text("At least these") })
                }
            }
            if (precons == null) Text(app.startError ?: "Reading the decks…", color = Muted)
            LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, { it.name }) { precon ->
                    val added = precon.name in mine
                    Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).clickable(!added) { app.save(precon.deck, null) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(precon.name, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                            Text(precon.commanders.joinToString(" & ") + ", mana value ${precon.cost}", fontSize = 14.sp)
                            Text("${precon.set}, ${precon.year}", color = Muted, fontSize = 13.sp)
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) { precon.colors.ifEmpty { "C" }.forEach { ManaDot(it) } }
                        }
                        Text(if (added) "Added" else "Add", Modifier.padding(start = 12.dp), color = if (added) Muted else Accent, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeckScreen(app: App, deck: DeckList, onEdit: () -> Unit, onBack: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val parsed = app.parsed[deck]
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text("‹ Decks") }
            Spacer(Modifier.weight(1f))
            TextButton({ deleting = true }) { Text("Delete", color = Warning) }
            TextButton(onEdit) { Text("Edit") }
        }
        if (parsed == null) return@Column Text("Reading the deck…", Modifier.padding(20.dp), color = Muted)
        val stats = remember(parsed) { DeckStats.of(parsed) }
        LazyColumn(Modifier.padding(horizontal = 20.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(deck.name, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("${stats.cards} cards" + if (parsed.sideboard.isEmpty()) "" else ", ${parsed.sideboard.sumOf { it.first }} in the sideboard (not used in games)", color = Muted)
                if (parsed.commanders.isNotEmpty()) Text("Commander: ${parsed.commanders.joinToString(" & ") { it.name }}")
                if (parsed.possibleCommanders.any { it !in parsed.commanders }) TextButton({ choosing = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (parsed.commanders.isEmpty()) "Choose a commander" else "Change commander")
                }
                if (parsed.unknown.isNotEmpty()) Text("Not recognised, left out of games:\n" + parsed.unknown.joinToString("\n"), color = Warning, modifier = Modifier.padding(vertical = 8.dp))
                Statistics(stats)
                Label("Cards")
            }
            items(parsed.main.sortedWith(compareBy({ it.second.rules.type.isLand }, { it.second.rules.manaCost.cmc }, { it.second.name }))) { (count, card) ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text("$count", Modifier.width(32.dp), color = Muted)
                    Text(card.name, Modifier.weight(1f))
                    Text(card.rules.manaCost.toString().replace(" ", "").takeIf { !card.rules.type.isLand }.orEmpty().replace("{", "").replace("}", ""), color = Muted, fontSize = 13.sp)
                }
            }
        }
    }
    if (choosing && parsed != null) AlertDialog({ choosing = false }, title = { Text("Choose a commander") }, confirmButton = { TextButton({ choosing = false }) { Text("Cancel") } }, text = {
        LazyColumn { items(parsed.possibleCommanders) { card ->
            Text(card.name, Modifier.fillMaxWidth().clickable { choosing = false; app.save(DeckList(deck.name, parsed.textWithCommander(card.name)), deck.name) }.padding(vertical = 14.dp))
        } }
    })
    if (deleting) AlertDialog({ deleting = false }, title = { Text("Delete ${deck.name}?") }, text = { Text("This can't be undone.") },
        confirmButton = { TextButton({ deleting = false; app.delete(deck); onBack() }) { Text("Delete", color = Warning) } }, dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } })
}

@Composable
private fun Statistics(stats: DeckStats) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val creatures = stats.types.toMap()["Creature"] ?: 0
        for ((value, label) in listOf("${stats.lands}" to "Lands", "${stats.manaCards}" to "Mana cards", "$creatures" to "Creatures", "%.2f".format(stats.averageCost) to "Avg. cost"))
            Column(Modifier.weight(1f).background(Panel, RoundedCornerShape(10.dp)).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold); Text(label, color = Muted, fontSize = 12.sp)
            }
    }
    Label("Mana curve (without lands)")
    val top = stats.curve.max().coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(136.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        stats.curve.forEachIndexed { cost, count ->
            val name = if (cost == 7) "7+" else "$cost"
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "Mana value $name: $count cards" }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$count", fontSize = 13.sp, color = if (count == 0) Muted else Color.Unspecified)
                Box(Modifier.fillMaxWidth().height((80f * count / top).dp.coerceAtLeast(2.dp)).background(Accent, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                Text(name, fontSize = 13.sp, color = Muted)
            }
        }
    }
    Label("Card types")
    Text(stats.types.filter { it.second > 0 }.joinToString(" · ") { "${it.second} ${it.first}" })
    if (stats.colors.isNotEmpty()) {
        Label("Colours")
        for (c in stats.colors) Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            ManaDot(c.color)
            Text(" ${c.symbols} in costs, ${c.sources} ${if (c.sources == 1) "source" else "sources"}", fontSize = 15.sp)
        }
    }
    Text("${(stats.goodHand * 100).roundToInt()}% of opening hands have 2 to 4 lands.", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun EditDeck(app: App, deck: DeckList?, onDone: (String?) -> Unit) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf(deck?.name.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(deck?.text.orEmpty()) }
    val taken = name.trim() != deck?.name && app.decks.any { it.name == name.trim() }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Title(if (deck == null) "New deck" else "Edit deck")
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, isError = taken,
            supportingText = if (taken) { { Text("Another deck has this name.") } } else null)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp), label = { Text("Decklist") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password), // no autocorrect in card names
            placeholder = { Text("Commander\n1 Ezuri, Renegade Leader\n\nDeck\n1 Sol Ring\n30 Forest") })
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.let { text = it.toString() }
            }) { Text("Paste") }
            Spacer(Modifier.weight(1f))
            TextButton({ onDone(null) }) { Text("Cancel") }
            Button({ val saved = DeckList(name.trim(), text.trim()); app.save(saved, deck?.name); onDone(saved.name) }, enabled = name.isNotBlank() && text.isNotBlank() && !taken) { Text("Save") }
        }
    }
}

// --- settings ---

@Composable
private fun SettingsScreen(settings: Settings) {
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Title("Settings")
        Label("Claude API key")
        if (settings.hasKey) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("A key is saved, encrypted on this phone.", Modifier.weight(1f))
            TextButton({ settings.apiKey = "" }) { Text("Remove", color = Warning) }
        } else {
            Text("Create a key in the Claude Console and paste it here. Games are billed to that account. A claude.ai subscription is separate from it.", color = Muted, fontSize = 14.sp)
            TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.claude.com/settings/keys"))) }, contentPadding = PaddingValues(0.dp)) { Text("Open the Claude Console") }
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button({ settings.apiKey = key; key = "" }, Modifier.padding(top = 8.dp), enabled = key.isNotBlank()) { Text("Save key") }
        }
        Label("Model")
        ClaudeModel.entries.forEach { m ->
            Row(Modifier.fillMaxWidth().clickable { settings.chooseModel(m) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(settings.model == m, { settings.chooseModel(m) }); Text(m.label)
            }
        }
        Label("How long Claude thinks")
        Choice(listOf(Effort.LOW to "Short", Effort.MEDIUM to "Medium", Effort.HIGH to "Long"), settings.effort, settings::chooseEffort)
        Text("Longer thinking plays better, but costs more and makes you wait.", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Plan before the game"); Text("Opus studies Claude’s deck once before you play against it. Costs extra and delays the start. Tap Claude’s name in the game to read the plan.", color = Muted, fontSize = 14.sp) }
            Switch(settings.planFirst, settings::choosePlanFirst)
        }
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Pass automatically"); Text("Skips the moments when you have nothing to play.", color = Muted, fontSize = 14.sp) }
            Switch(settings.autoPass, settings::chooseAutoPass)
        }
        Text("Version ${BuildConfig.VERSION_NAME}. Rules engine: Forge (GPL-3.0). Card images: Scryfall. Unofficial fan content, not approved by Wizards of the Coast.",
            color = Muted, fontSize = 12.sp, textAlign = TextAlign.Start, modifier = Modifier.padding(vertical = 24.dp))
    }
}
