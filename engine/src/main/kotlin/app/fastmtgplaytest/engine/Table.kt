package app.fastmtgplaytest.engine

import forge.LobbyPlayer
import forge.deck.CardPool
import forge.game.GameEntityView
import forge.game.card.CardView
import forge.game.event.GameEventSpellAbilityCast
import forge.game.event.GameEventSpellRemovedFromStack
import forge.game.GameLogEntryType
import forge.game.phase.PhaseType
import forge.game.player.DelayedReveal
import forge.game.player.IHasIcon
import forge.game.player.PlayerView
import forge.game.spellability.SpellAbilityView
import forge.game.spellability.StackItemView
import forge.game.zone.ZoneType
import forge.gamemodes.match.AbstractGuiGame
import forge.gamemodes.match.Selection
import forge.gui.interfaces.IGuiGame
import forge.item.PaperCard
import forge.localinstance.skin.FSkinProp
import forge.player.PlayerZoneUpdate
import forge.trackable.TrackableCollection
import forge.util.FSerializableFunction
import forge.util.ITriggerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The user's side of the table: turns Forge's callbacks into [state] and the user's taps into Forge input. */
class Table : AbstractGuiGame(), Voice {
    private val ui = MutableStateFlow(TableUi())
    val state: StateFlow<TableUi> = ui

    private var me: PlayerView? = null
    internal val viewer get() = me
    /** The game itself; only it knows about a spell that is still being paid for. */
    @Volatile internal var game: forge.game.Game? = null
    private val dirty = AtomicBoolean()
    @Volatile override var closed = false; private set
    internal var againstClaude = false

    override fun thinking(on: Boolean) = ui.update { it.copy(thinking = on) }
    override fun say(text: String) = ui.update { it.copy(chat = text) }
    override fun planned(name: String, plan: PlanUi) = ui.update { it.copy(plans = it.plans + (name to plan)) }
    override fun failed(problem: String) = pick(problem, listOf(Ask.Option("Try again"), Ask.Option("Let Forge's AI decide this one")), 1, 1).first() == 0

    /** Shows a game between two computer players, from the side of [player]. */
    internal fun watch(game: forge.game.GameView, player: PlayerView) = Edt.later {
        setGameView(null); setGameView(game); me = player; held = false
        ui.value = TableUi(game = ui.value.game + 1)
        draw()
    }

    // --- moments ---

    /** For tests: every moment, and how fast they pass. */
    @Volatile internal var onMoment: ((Moment) -> Unit)? = null
    @Volatile internal var tempo: Double? = null
    @Volatile private var held = false
    @Volatile private var showing: CountDownLatch? = null

    /** Keeps the table as it is on the screen until [release], so damage can be shown before its results. */
    internal fun hold() { held = true }
    internal fun release() { held = false; refresh() }

    /** Shows [moment], if any, and returns when it has passed or the user has seen enough. */
    internal fun present(moment: Moment?, millis: Long, tempo: Double) {
        moment?.let { onMoment?.invoke(it) }
        val time = (millis * tempo).toLong()
        if (time <= 0 || Edt.isCurrent) return
        val done = CountDownLatch(1)
        showing = done
        if (closed) return
        if (moment != null) ui.update { it.copy(moment = moment) }
        try { done.await(time, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {} finally {
            showing = null
            if (moment != null) ui.update { it.copy(moment = null) }
        }
    }

    /** Goes on without waiting for the current moment to pass. */
    fun skipMoment() { showing?.countDown() }

    // --- the user's actions ---

    fun tapCard(id: Int) = act { controller ->
        findCard(id)?.let { if (!controller.selectCard(it, null, null)) flashIncorrectAction() }
    }
    fun tapPlayer(id: Int) = act { c -> gameView.players.firstOrNull { it.id == id }?.let { c.selectPlayer(it, null) } }
    fun tapStack(id: Int) = act { c -> gameView.stack.firstOrNull { it.id == id }?.let(c::selectStackItem) }
    fun ok() = act { it.selectButtonOk() }
    fun cancel() = act { it.selectButtonCancel() }
    fun showCost(dollars: Double) = ui.update { it.copy(cost = dollars) }
    fun attackWithAll() = act { it.alphaStrike() }

    private fun act(action: (forge.interfaces.IGameController) -> Unit) {
        // A tap while a question is open would only be carried out after it, when it no longer makes sense.
        if (ui.value.ask != null || closed) return
        Edt.later { gameController?.let(action); refresh() }
    }

    private fun findCard(id: Int): CardView? = gameView.players.firstNotNullOfOrNull { p ->
        listOf(ZoneType.Battlefield, ZoneType.Hand, ZoneType.Command, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Flashback, ZoneType.Library)
            .firstNotNullOfOrNull { zone -> p.getCards(zone)?.threadSafeIterable()?.firstOrNull { it.id == id } }
    }

    // --- drawing ---

    /** Redraws soon. Many changes in a row cost one snapshot. */
    internal fun refresh() {
        if (dirty.compareAndSet(false, true)) Edt.later { dirty.set(false); draw() }
    }

    private fun draw() {
        if (held) return // [release] draws
        val game = gameView ?: return
        val me = me ?: return
        // The game thread may change a list while it is read here; the next change redraws anyway.
        repeat(3) {
            try {
                val sel = selection
                val snapshot = Snapshot(game, me, Marks(
                    selectable = (sel.cards + sel.targets.filterIsInstance<CardView>()).ids(),
                    chosen = sel.chosen.filterIsInstance<CardView>().ids(), playable = sel.actionable.ids(),
                    players = sel.targets.filterIsInstance<PlayerView>().ids(), chosenPlayers = sel.chosen.filterIsInstance<PlayerView>().ids(),
                    stack = sel.targets.filterIsInstance<StackItemView>().ids(),
                ))
                val you = snapshot.player(me)
                val opponent = game.players.firstOrNull { it != me }?.let(snapshot::player)
                val stack = snapshot.stack(); val links = snapshot.links()
                val casting = casting(me)?.let(snapshot::card)
                val log = game.gameLog.allEntries.toList().filter { it.type !in quietLog }.takeLast(150).map { it.message }
                ui.update {
                    it.copy(you = you, opponent = opponent, stack = stack, links = links, casting = casting, log = log, turn = game.turn,
                        yourTurn = game.playerTurn == me, phase = game.phase?.nameForUi.orEmpty(), step = Step.of(game.phase))
                }
                return
            } catch (e: ConcurrentModificationException) {
                Thread.sleep(5)
            }
        }
        refresh()
    }

    private fun casting(me: PlayerView): CardView? {
        val stack = game?.stack ?: return null
        val waiting = stack.map { it.sourceCard.id }.toSet()
        return game?.stackZone?.cards?.toList().orEmpty().lastOrNull { it.controller?.view == me && it.id !in waiting && !stack.isResolving(it) }?.view
    }

    private fun Iterable<forge.trackable.TrackableObject>.ids() = map { it.id }.toSet()

    internal fun update(change: (TableUi) -> TableUi) = ui.update(change)

    override fun updateCurrentPlayer(player: PlayerView?) {}
    override fun openView(myPlayers: TrackableCollection<PlayerView>?) { me = myPlayers?.firstOrNull(); refresh() }
    override fun showPromptMessage(playerView: PlayerView?, message: String?, card: CardView?) {
        ui.update { it.copy(prompt = clean(message)) }; refresh()
    }
    override fun showPromptMessageNoCancel(playerView: PlayerView?, message: String?) = ui.update { it.copy(prompt = clean(message)) }
    override fun updateButtons(owner: PlayerView?, label1: String?, label2: String?, enable1: Boolean, enable2: Boolean, focus1: Boolean) {
        ui.update { it.copy(ok = label1.orEmpty(), cancel = label2.orEmpty(), okEnabled = enable1, cancelEnabled = enable2) }; refresh()
    }
    override fun setSelection(next: Selection?) { super.setSelection(next); refresh() }
    override fun updatePhase(saveState: Boolean) = refresh()
    override fun updateTurn(player: PlayerView?) = refresh()
    override fun updateStack() = refresh()
    override fun notifyStackAddition(event: GameEventSpellAbilityCast?) = refresh()
    override fun notifyStackRemoval(event: GameEventSpellRemovedFromStack?) = refresh()
    override fun updateZones(zonesToUpdate: MutableIterable<PlayerZoneUpdate>?) = refresh()
    override fun updateCards(cards: MutableIterable<CardView>?) = refresh()
    override fun refreshCardDetails(cards: MutableIterable<CardView>?) = refresh()
    override fun refreshField() = refresh()
    override fun updateManaPool(manaPoolUpdate: MutableIterable<PlayerView>?) = refresh()
    override fun updateLives(livesUpdate: MutableIterable<PlayerView>?) = refresh()
    override fun onSnapshotRestored() = refresh()
    override fun showCombat() = refresh()
    override fun flashIncorrectAction() {}
    override fun alertUser() {}
    override fun setPanelSelection(hostCard: CardView?) {}
    override fun setCard(card: CardView?) {}
    override fun setPlayerAvatar(player: LobbyPlayer?, ihi: IHasIcon?) {}
    override fun canPickStackTargets() = true

    /** With an empty stack the user is only asked where they'd usually act. Attacks and blocks always ask. */
    override fun isUiSetToSkipPhase(playerTurn: PlayerView?, phase: PhaseType?) =
        if (playerTurn == me) phase !in ownStops else phase !in opponentStops

    override fun finishGame() {
        val winner = gameView.winningPlayerName
        ui.update { it.copy(thinking = false, result = when { winner.isNullOrEmpty() -> "Draw"; winner == me?.name -> "You won!"; else -> "$winner won" }) }
        refresh()
    }

    internal fun crashed(details: String) = ui.update { it.copy(thinking = false, crash = details, result = it.result ?: "The rules engine crashed") }

    /** Answers every open and future question with its default, so the game's threads can end. */
    internal fun close() { closed = true; skipMoment(); ui.value.ask?.abandon() }

    // --- questions ---

    private fun <T> ask(question: Ask, answer: java.util.concurrent.CompletableFuture<T>): T? {
        if (closed) return null
        held = false // whoever is asked needs to see the current state
        ui.update { it.copy(ask = question) }
        refresh()
        if (closed) question.abandon()
        try { return answer.get() } finally { ui.update { it.copy(ask = null) } }
    }

    /** Returns the picked positions; the least that is allowed when the table is closed. */
    internal fun pick(title: String, options: List<Ask.Option>, min: Int, max: Int, ordered: Boolean = false,
        preselected: List<Int> = emptyList(), card: CardUi? = null, others: List<CardUi> = emptyList()): List<Int> {
        val question = Ask.Pick(clean(title), options, min.coerceIn(0, options.size), max.coerceIn(0, options.size), ordered, preselected, card, others)
        return ask(question, question.answer) ?: options.indices.take(question.min)
    }

    private fun ui(card: CardView?) = me?.let { viewer -> card?.let { Snapshot.card(it, viewer) } }

    private fun <T> option(item: T, display: FSerializableFunction<T, String>? = null): Ask.Option {
        val card = when (item) { is CardView -> item; is SpellAbilityView -> item.hostCard; is StackItemView -> item.sourceCard; else -> null }
        val shown = ui(card)
        val label = display?.apply(item) ?: if (item is CardView && shown != null) shown.name else item.toString()
        return Ask.Option(clean(label), shown)
    }

    /** Lets the user pick from [items]. [seen] are all the cards they may look at while doing so, such as a whole library. */
    private fun pickCards(title: String?, items: List<GameEntityView>, min: Int, max: Int, seen: DelayedReveal?): List<Int> {
        val zones = items.map { (it as? CardView)?.zone }
        val options = items.mapIndexed { i, item -> option(item).let { if (zones.distinct().size > 1) Ask.Option(it.label, it.card, zones[i]?.translatedName.orEmpty()) else it } }
        val ids = items.map { it.id }.toSet()
        return pick(title.orEmpty(), options, min, max, others = seen?.cards?.toList().orEmpty().filter { it.id !in ids }.mapNotNull(::ui))
    }

    override fun <T : Any?> getChoices(message: String?, min: Int, max: Int, choices: MutableList<T>, selected: MutableList<T>?, display: FSerializableFunction<T, String>?): MutableList<T> {
        if (choices.isEmpty()) return mutableListOf()
        // About Forge's own AI; Claude reads the cards. Forge can't tell the two apart.
        if (againstClaude && message.orEmpty().startsWith("AI can't play")) return mutableListOf()
        val reveal = max < 0 // Forge shows cards by "choosing" -1 of them
        val picked = pick(message.orEmpty(), choices.map { option(it, display) }, if (reveal) 0 else min, if (reveal) 0 else max,
            preselected = selected.orEmpty().map(choices::indexOf).filter { it >= 0 })
        return picked.map(choices::get).toMutableList()
    }

    override fun getAbilityToPlay(hostCard: CardView?, abilities: MutableList<SpellAbilityView>, triggerEvent: ITriggerEvent?): SpellAbilityView? {
        if (abilities.isEmpty()) return null
        if (abilities.size == 1 && !abilities[0].promptIfOnlyPossibleAbility()) return abilities[0]
        return pick(hostCard?.let { ui(it)?.name }.orEmpty(), abilities.map { option(it) }, 0, 1, card = ui(hostCard)).firstOrNull()?.let(abilities::get)
    }

    private fun yesNo(message: String?, yes: String, no: String, default: Boolean, card: CardView? = null): Boolean {
        if (closed) return default
        return pick(message.orEmpty(), listOf(Ask.Option(clean(yes)), Ask.Option(clean(no))), 1, 1, card = ui(card)).first() == 0
    }

    override fun confirm(c: CardView?, question: String?, defaultIsYes: Boolean, options: MutableList<String>?) =
        yesNo(question, options?.getOrNull(0) ?: "Yes", options?.getOrNull(1) ?: "No", defaultIsYes, c)
    override fun showConfirmDialog(message: String?, title: String?, yesButtonText: String?, noButtonText: String?, defaultYes: Boolean) =
        yesNo(message, yesButtonText ?: "Yes", noButtonText ?: "No", defaultYes)
    override fun showOptionDialog(message: String?, title: String?, icon: FSkinProp?, options: MutableList<String>, defaultOption: Int) =
        if (closed) defaultOption else pick(message ?: title.orEmpty(), options.map { Ask.Option(clean(it)) }, 1, 1).first()
    override fun showInputDialog(message: String?, title: String?, icon: FSkinProp?, initialInput: String?, inputOptions: MutableList<String>?, isNumeric: Boolean): String? {
        if (!inputOptions.isNullOrEmpty()) return pick(message.orEmpty(), inputOptions.map { Ask.Option(it) }, 1, 1).first().let(inputOptions::get)
        val question = Ask.Text(clean(message), initialInput.orEmpty(), isNumeric)
        return ask(question, question.answer)
    }
    override fun message(message: String?, title: String?) { if (!closed) pick(message.orEmpty(), emptyList(), 0, 0) }
    override fun showErrorDialog(message: String?, title: String?) = message(message, title)

    override fun <T : Any?> order(title: String?, top: String?, remainingObjectsMin: Int, remainingObjectsMax: Int, sourceChoices: MutableList<T>, destChoices: MutableList<T>?,
        referenceCard: CardView?, sideboardingMode: Boolean, showRememberCheckbox: Boolean): IGuiGame.OrderResult<T> {
        val all = destChoices.orEmpty() + sourceChoices
        val max = if (remainingObjectsMin < 0) all.size else all.size - remainingObjectsMin
        val min = if (remainingObjectsMax < 0) 0 else all.size - remainingObjectsMax
        if (all.size < 2 && min == max) return IGuiGame.OrderResult(all.toMutableList(), false)
        val picked = pick(listOfNotNull(title, top).joinToString(" - "), all.map { option(it) }, min, max, ordered = true, card = ui(referenceCard))
        return IGuiGame.OrderResult(picked.map(all::get).toMutableList(), false)
    }

    override fun chooseSingleEntityForEffect(title: String?, optionList: MutableList<out GameEntityView>, delayedReveal: DelayedReveal?, isOptional: Boolean): GameEntityView? {
        return pickCards(title, optionList, if (isOptional) 0 else 1, 1, delayedReveal).firstOrNull()?.let(optionList::get)
    }
    override fun chooseEntitiesForEffect(title: String?, optionList: MutableList<out GameEntityView>, min: Int, max: Int, delayedReveal: DelayedReveal?): MutableList<GameEntityView> {
        return pickCards(title, optionList, min, max, delayedReveal).map(optionList::get).toMutableList()
    }

    /** Used for "look at the top cards and put them back in any order". The first card ends up on top. */
    override fun manipulateCardList(title: String?, cards: MutableIterable<CardView>, manipulable: MutableIterable<CardView>, toTop: Boolean, toBottom: Boolean, toAnywhere: Boolean): MutableList<CardView> {
        val all = cards.toList(); val movable = manipulable.toList()
        val picked = pick("$title (tap in the order you want them, top first)", movable.map { option(it) }, movable.size, movable.size, ordered = true).map(movable::get)
        val rest = all - movable.toSet()
        return (if (toBottom && !toTop) rest + picked else picked + rest).toMutableList()
    }

    private fun split(title: String, options: List<Ask.Option>, total: Int, start: List<Int>, card: CardView?, problem: (List<Int>) -> String?): List<Int> {
        val question = Ask.Split(clean(title), options, total, start, ui(card), problem)
        return ask(question, question.answer) ?: start
    }

    override fun assignCombatDamage(attacker: CardView, blockers: MutableList<CardView>, damage: Int, defender: GameEntityView?, overrideOrder: Boolean, maySkip: Boolean): MutableMap<CardView?, Int> {
        val deathtouch = attacker.currentState.hasDeathtouch()
        val lethal = blockers.map { if (deathtouch) 1.coerceAtMost(it.lethalDamage) else it.lethalDamage.coerceAtLeast(0) }
        val start = MutableList(blockers.size + if (defender != null) 1 else 0) { 0 }
        var left = damage
        blockers.indices.forEach { i -> start[i] = lethal[i].coerceAtMost(left); left -= start[i] }
        start[start.lastIndex] += left
        val options = blockers.map { option(it) } + listOfNotNull(defender?.let { option(it) })
        val amounts = split("${ui(attacker)?.name}: assign $damage combat damage", options, damage, start, attacker) { a ->
            when {
                a.sum() != damage -> "Assign exactly $damage damage"
                defender != null && !overrideOrder && a.last() > 0 && blockers.indices.any { a[it] < lethal[it] } -> "Blockers need lethal damage first"
                else -> null
            }
        }
        // Forge expects the attacked player or planeswalker under the key null.
        return amounts.mapIndexed { i, n -> blockers.getOrNull(i) to n }.filter { it.second > 0 }.toMap(LinkedHashMap())
    }

    override fun assignGenericAmount(effectSource: CardView?, target: MutableMap<Any, Int>, amount: Int, atLeastOne: Boolean, amountLabel: String?): MutableMap<Any, Int> {
        val keys = target.keys.toList(); val limits = keys.map(target::getValue)
        val low = if (atLeastOne) 1 else 0
        val start = MutableList(keys.size) { low }
        var left = amount - start.sum()
        for (i in keys.indices) { val add = (limits[i] - start[i]).coerceIn(0, left.coerceAtLeast(0)); start[i] += add; left -= add }
        val options = keys.map { if (it is Byte) Ask.Option(forge.card.MagicColor.toLongString(it)) else option(it) }
        val amounts = split("Split $amount $amountLabel", options, amount, start, effectSource) { a ->
            when {
                a.sum() != amount -> "Split exactly $amount"
                a.indices.any { a[it] < low || a[it] > limits[it] } -> "At least $low each"
                else -> null
            }
        }
        return keys.zip(amounts).toMap(LinkedHashMap())
    }

    override fun sideboard(sideboard: CardPool?, main: CardPool?, message: String?): MutableList<PaperCard>? = null

    companion object {
        private val ownStops = setOf(PhaseType.MAIN1, PhaseType.MAIN2)
        private val opponentStops = setOf(PhaseType.COMBAT_DECLARE_ATTACKERS, PhaseType.END_OF_TURN)
        internal val quietLog = setOf(GameLogEntryType.PHASE, GameLogEntryType.MANA)
        internal fun clean(text: String?) = text.orEmpty().replace(Regex("<[^>]+>"), "").replace("\\n", "\n").replace("\r", "").replace("You, you ", "You ").trim()
    }
}
