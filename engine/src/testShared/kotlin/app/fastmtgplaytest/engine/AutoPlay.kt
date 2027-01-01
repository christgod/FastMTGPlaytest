package app.fastmtgplaytest.engine

/** Used by the tests on the computer and on the phone. */
object TestDecks {
    fun skipPauses() {
        // The app keeps these pauses so the user can follow; tests don't need them.
        val prefs = forge.model.FModel.getPreferences()
        prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.YIELD_SKIP_PHASE_DELAY, "true")
        prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.YIELD_SKIP_RESOLVE_DELAY, "true")
    }

    const val RED = """
        4 Lightning Bolt
        4 Monastery Swiftspear
        4 Goblin Guide
        4 Fireblast
        4 Shock
        4 Fanatic of Mogis
        4 Hellspark Elemental
        4 Arc Lightning
        4 Banefire
        4 Mogg Fanatic
        20 Mountain
    """
    const val BLUE = """
        4 Counterspell
        4 Divination
        4 Opt
        4 Air Elemental
        4 Man-o'-War
        4 Cryptic Command
        4 Phantasmal Bear
        4 Serum Visions
        4 Archmage's Charm
        4 Thassa's Oracle
        20 Island
    """
    const val SEARCH = """
        8 Lay of the Land
        8 Rampant Growth
        8 Cultivate
        4 Worldly Tutor
        4 Evolving Wilds
        4 Llanowar Elves
        24 Forest
    """
    const val GREEN_COMMANDER = """
        Commander
        1 Ezuri, Renegade Leader

        Deck
        1 Llanowar Elves
        1 Elvish Mystic
        1 Fyndhorn Elves
        1 Elvish Archdruid
        1 Sol Ring
        1 Arcane Signet
        1 Beast Within
        1 Overrun
        1 Cultivate
        1 Kodama's Reach
        1 Reclamation Sage
        1 Eternal Witness
        1 Craterhoof Behemoth
        1 Harmonize
        1 Elvish Visionary
        1 Wood Elves
        1 Sakura-Tribe Elder
        1 Swiftfoot Boots
        1 Lightning Greaves
        1 Command Tower
        79 Forest
    """
}

/** Plays the user's side by tapping whatever is highlighted. Returns when the game is over or time is up. */
class AutoUser(private val duel: Duel, private val seconds: Int, private val seed: Int = 1) {
    var asks = 0
    val picks = mutableListOf<Ask.Pick>()
    fun play(): TableUi {
        val random = java.util.Random(seed.toLong())
        val table = duel.table
        val end = System.currentTimeMillis() + seconds * 1000L
        var last = ""; var same = 0
        while (System.currentTimeMillis() < end) {
            val s = table.state.value
            if (s.result != null) return s
            when (val ask = s.ask) {
                is Ask.Pick -> { asks++; picks += ask; ask.reply(ask.preselected.ifEmpty { ask.options.indices.shuffled(random).take(maxOf(ask.min, minOf(1, ask.max))) }); wait(s); continue }
                is Ask.Split -> { asks++; ask.reply(ask.start); wait(s); continue }
                is Ask.Text -> { asks++; ask.reply(if (ask.numeric) "1" else ask.start); wait(s); continue }
                null -> {}
            }
            // An illegal block, such as one creature against menace: take it back instead of confirming it again.
            val attacker = picks.lastOrNull()?.title?.let { Regex("\\((\\d+)\\) cannot be blocked with").find(it) }?.groupValues?.get(1)?.toInt()
            val illegal = s.links.filter { it.kind == LinkKind.BLOCK && it.to == attacker }
            if (illegal.isNotEmpty()) { table.tapCard(attacker!!); illegal.forEach { table.tapCard(it.from) }; table.ok(); wait(s); Thread.sleep(20); continue }
            val key = "${s.prompt}${s.turn}${s.phase}${s.you?.hand?.size}${s.you?.battlefield?.count { it.tapped }}${s.stack.size}"
            same = if (key == last) same + 1 else 0
            last = key
            if (s.thinking) { Thread.sleep(2); continue }
            val you = s.you; val cards = listOfNotNull(you, s.opponent).flatMap { it.battlefield + it.graveyard + it.exile + it.command + it.castable } + you?.hand.orEmpty()
            val picks = cards.filter { it.selectable && !it.chosen }
            val plays = cards.filter { it.playable }
            when {
                same > (if (s.prompt.contains("Pay Mana Cost")) 3 else 30) && s.cancelEnabled -> { table.cancel(); same = 0 }
                picks.isNotEmpty() && (!s.okEnabled || random.nextInt(3) > 0) -> table.tapCard(picks.random(kotlin.random.Random(random.nextInt())).id)
                s.opponent?.selectable == true && !s.okEnabled -> table.tapPlayer(s.opponent!!.id)
                plays.isNotEmpty() && same < 4 && random.nextInt(4) > 0 -> table.tapCard(plays.random(kotlin.random.Random(random.nextInt())).id)
                s.okEnabled -> table.ok()
                s.cancelEnabled && same > 5 -> table.cancel()
            }
            wait(s)
        }
        return table.state.value
    }

    private fun wait(before: TableUi) {
        val end = System.nanoTime() + 10_000_000
        while (System.nanoTime() < end && duel.table.state.value == before) Thread.sleep(1)
        Thread.sleep(2)
    }
}

/** Answers like Claude would, at random, and remembers the questions. */
class FakeClaude(private val seed: Int = 7, private val fail: (Int) -> Boolean = { false }) : Brain {
    val questions = java.util.Collections.synchronizedList(mutableListOf<Question>())
    private val random = kotlin.random.Random(seed)
    override fun decide(question: Question): Decision {
        questions += question
        if (fail(questions.size)) throw BrainException("No connection to Claude.")
        if (question.isNumber) return Decision(listOf(random.nextInt(question.min, question.max + 1)))
        if (question.text.startsWith("Keep this opening hand")) return Decision(listOf(0))
        val count = if (question.min == question.max) question.min else random.nextInt(question.min, minOf(question.max, question.min + 3) + 1)
        return Decision(question.options.indices.shuffled(random).take(count), "note ${questions.size}")
    }
}
