package app.fastmtgplaytest.engine

import com.google.common.collect.ListMultimap
import forge.ai.AiCostDecision
import forge.ai.ComputerUtil
import forge.ai.ComputerUtilAbility
import forge.ai.ComputerUtilCost
import forge.ai.ComputerUtilMana
import forge.ai.LobbyPlayerAi
import forge.ai.PlayerControllerAi
import forge.card.ColorSet
import forge.card.MagicColor
import forge.game.Game
import forge.game.GameActionUtil
import forge.game.GameEntity
import forge.game.GameObject
import forge.game.ability.ApiType
import forge.game.card.Card
import forge.game.card.CardCollection
import forge.game.card.CardCollectionView
import forge.game.card.CardLists
import forge.game.combat.Combat
import forge.game.combat.CombatUtil
import forge.game.cost.Cost
import forge.game.cost.CostDecisionMakerBase
import forge.game.cost.CostDiscard
import forge.game.cost.CostPayment
import forge.game.cost.CostSacrifice
import forge.game.cost.PaymentDecision
import forge.game.phase.PhaseType
import forge.game.player.DelayedReveal
import forge.game.player.PlaySpellAbility
import forge.game.player.Player
import forge.game.player.PlayerActionConfirmMode
import forge.game.player.PlayerController
import forge.game.replacement.ReplacementEffect
import forge.game.spellability.AbilitySub
import forge.game.spellability.OptionalCostValue
import forge.game.spellability.SpellAbility
import forge.game.staticability.StaticAbilityMustTarget
import forge.game.trigger.WrappedAbility
import forge.game.zone.ZoneType
import forge.util.collect.FCollectionView
import org.apache.commons.lang3.tuple.ImmutablePair

/** [first] is the position of the player who starts, if that isn't left to a coin toss. */
internal class ClaudeLobbyPlayer(name: String, private val mind: Mind, private val first: Int? = null) : LobbyPlayerAi(name, null) {
    init { aiProfile = "Default" }

    override fun createIngamePlayer(game: Game, id: Int): Player = Player(name, game, id).also {
        it.setFirstController(ClaudeController(game, it, this, mind, first))
    }
}

/** Where Claude's side of a game reports to. */
internal interface Voice {
    val closed: Boolean
    /** Called before each question; false ends the game. */
    fun ready() = !closed
    fun thinking(on: Boolean)
    fun say(text: String)
    /** What the player called [name] has in mind. */
    fun planned(name: String, plan: PlanUi)
    /** Claude couldn't be reached. Blocks for the user's choice: true to try again, false to let Forge's AI decide this one. */
    fun failed(problem: String): Boolean
    /** Forge's AI decided because Claude's answers weren't possible. */
    fun steppedIn() {}
}

/** What Claude remembers during one game, and how it reaches the brain. */
internal class Mind(private val name: String, private val brain: Brain, private val voice: Voice) {
    var plan = ""
    var logSeen = 0

    /** null means: let Forge's AI decide this one. */
    fun decide(question: Question): Decision? {
        while (voice.ready()) {
            voice.thinking(true)
            try {
                var answer = brain.decide(question)
                question.problem(answer.choices)?.let { problem ->
                    answer = brain.decide(question.copy(text = "${question.text}\n\nYour previous answer ${answer.choices} was not possible. $problem"))
                }
                plan = answer.plan
                voice.planned(name, PlanUi(brain.strategy, plan))
                if (answer.say.isNotBlank()) voice.say(answer.say)
                return answer.takeIf { question.problem(it.choices) == null } ?: null.also { voice.steppedIn() }
            } catch (e: BrainException) {
                voice.thinking(false)
                if (!voice.failed(e.message.orEmpty())) return null
            } finally {
                voice.thinking(false)
            }
        }
        return null
    }
}

/**
 * Plays for Claude. Every real decision becomes a numbered [Question]; whatever isn't covered, or can't be answered,
 * falls back to Forge's own AI, which this class extends.
 */
internal class ClaudeController(game: Game, private val self: Player, lobby: LobbyPlayerAi, private val mind: Mind, private val first: Int?) : PlayerControllerAi(game, self, lobby) {
    override fun chooseStartingPlayer(isFirstGame: Boolean): Player = first?.let { game.players[it] } ?: super.chooseStartingPlayer(isFirstGame)

    private val describe by lazy { Describe(self) } // the deck is only assigned after construction

    /** Above 0 while Forge's own AI is working: its internal what-if questions must not reach Claude. */
    private var forge = 0
    private inline fun <T> forge(action: () -> T): T { forge++; try { return action() } finally { forge-- } }

    // --- asking ---

    private fun choose(text: String, options: List<String>, min: Int, max: Int): List<Int>? {
        if (forge > 0) return null
        if (options.isEmpty() || max <= 0) return emptyList()
        if (min >= options.size) return options.indices.toList()
        return ask(Question(describe.deck, situation(), text, options, min.coerceAtLeast(0), max.coerceAtMost(options.size)))
    }

    private fun number(text: String, min: Int, max: Int): Int? {
        if (forge > 0) return null
        if (max <= min) return min
        return ask(Question(describe.deck, situation(), text, emptyList(), min, max))?.first()
    }

    private fun yesNo(text: String): Boolean? = choose(text, listOf("Yes", "No"), 1, 1)?.let { it.first() == 0 }

    private fun ask(question: Question): List<Int>? = mind.decide(question)?.choices

    private fun situation(): String {
        val log = game.gameLog.allEntries.filter { it.type !in Table.quietLog }
        val news = log.drop(mind.logSeen).takeLast(40).joinToString("\n") { Table.clean(it.message) }
        mind.logSeen = log.size
        return describe.situation(news, mind.plan)
    }

    private fun <T : GameObject> pickFrom(text: String, items: Iterable<T>, min: Int, max: Int): List<T>? {
        val list = items.toList()
        return choose(text, list.map(describe::option), min, max)?.map(list::get)
    }

    private fun about(sa: SpellAbility?, title: String?): String {
        val question = Table.clean(title).ifEmpty { "Choose for this effect." }
        val source = sa?.hostCard ?: return question
        return "$question\nSource: ${describe.name(source)} (${sa.let { Table.clean(it.toString()) }.take(400)})"
    }

    // --- playing spells and abilities ---

    private class Planned(val card: Int, val text: String)
    /** The rest of a sequence Claude announced for its main phase, with the turn and phase it belongs to. */
    private var queue: List<Planned> = emptyList()
    private var queueFor = ""
    /** Things that failed or were declined, so they aren't offered again until something changes. */
    private val failed = mutableSetOf<String>()
    private var failedFor = ""
    private var passedOn = ""
    private var actions = 0

    override fun chooseSpellAbilityToPlay(): List<SpellAbility>? {
        if (forge > 0) return super.chooseSpellAbilityToPlay()
        val phases = game.phaseHandler
        val now = "${phases.turn} ${phases.phase}"
        if (failedFor != now) { failedFor = now; failed.clear(); actions = 0 }
        if (!worthAsking(phases.phase)) return null
        val playable = playable()
        if (playable.isEmpty() || actions > 40) return null

        if (queueFor == now && game.stack.isEmpty) {
            val next = queue.firstOrNull()
            queue = queue.drop(1)
            if (next != null) {
                playable.firstOrNull { it.hostCard.id == next.card && it.toString() == next.text }?.let { return listOf(it) }
                queue = emptyList() // the plan no longer works: think again
            }
        } else queue = emptyList()

        // Passing means "nothing with these options", so the same question isn't asked twice in a row.
        val signature = now + game.stack.map { it.id } + playable.map { "${it.hostCard.id}$it" }.sorted()
        if (signature == passedOn) return null

        val main = game.stack.isEmpty && phases.isPlayerTurn(self) && phases.phase.isMain
        val text = buildString {
            append("You have priority. ")
            if (main) append("Choose what to do in this main phase. You may choose several actions: they are done in the order you list them, each resolving before the next. " +
                "You are asked for targets, modes and X separately, and asked again after the last one. ")
            else append("Choose one action, or none. ")
            append("Choose nothing (an empty list) to pass. Your mana is paid automatically; you can afford each action on its own, but not always all of them together.")
        }
        val chosen = choose(text, playable.map(describe::action), 0, if (main) playable.size else 1)
            ?: return forge { super.chooseSpellAbilityToPlay() }
        if (chosen.isEmpty()) { passedOn = signature; return null }
        val picks = chosen.map(playable::get)
        queue = picks.drop(1).map { Planned(it.hostCard.id, it.toString()) }
        queueFor = now
        return listOf(picks.first())
    }

    /** Priority comes up a dozen times a turn. These are the moments that matter. */
    private fun worthAsking(phase: PhaseType): Boolean {
        val top = if (game.stack.isEmpty) null else game.stack.peekAbility()
        if (top != null) return top.activatingPlayer != self
        return if (game.phaseHandler.isPlayerTurn(self)) phase.isMain || phase == PhaseType.COMBAT_DECLARE_BLOCKERS
        else phase == PhaseType.COMBAT_DECLARE_ATTACKERS || phase == PhaseType.COMBAT_DECLARE_BLOCKERS || phase == PhaseType.END_OF_TURN
    }

    private fun playable(): List<SpellAbility> = forge {
        listOf(ZoneType.Hand, ZoneType.Battlefield, ZoneType.Flashback, ZoneType.Command).flatMap { self.getCardsIn(it) }.distinct()
            .flatMap { it.getAllPossibleAbilities(self, true) }
            .filter { sa ->
                !sa.isManaAbility && key(sa) !in failed && sa.canPlay() && ComputerUtilAbility.isFullyTargetable(sa) &&
                    (sa.isLandAbility || ComputerUtilCost.canPayCost(sa, self, false))
            }
            // Identical cards in hand are one option.
            .distinctBy { sa -> if (sa.hostCard.isInZone(ZoneType.Hand)) sa.hostCard.name + sa else "${sa.hostCard.id}$sa" }
    }

    private fun key(sa: SpellAbility) = "${sa.hostCard.name}|$sa"

    override fun playChosenSpellAbility(sa: SpellAbility): Boolean {
        // forge() also covers what Forge's fallback AI chose: it has already picked its own targets.
        if (forge > 0 || sa.targets?.isNotEmpty() == true) return super.playChosenSpellAbility(sa)
        actions++
        val name = key(sa)
        if (!PlaySpellAbility.playSpellAbility(this, self, sa)) { failed += name; queue = emptyList() }
        return true
    }

    override fun chooseTargetsFor(sa: SpellAbility): Boolean {
        if (forge > 0) return super.chooseTargetsFor(sa)
        return chooseTargets(sa, sa.minTargets, sa.maxTargets) { true } ?: forge { super.chooseTargetsFor(sa) }
    }

    /** null: ask Forge's AI instead. */
    private fun chooseTargets(sa: SpellAbility, min: Int, max: Int, allowed: (GameObject) -> Boolean): Boolean? {
        val restrictions = sa.targetRestrictions
        if (max == 0) return true
        fun candidates(): List<GameObject> {
            if (restrictions.zone == listOf(ZoneType.Stack)) return game.stack.map { it.spellAbility }.filter { sa.canTargetSpellAbility(it) && it !in sa.targets && allowed(it) }
            val all = restrictions.getAllCandidates(sa).filter { sa.canTarget(it) && it !in sa.targets && allowed(it) }
            val cards = all.filterIsInstance<Card>().toMutableList()
            val forced = min == 1 && max == 1 && StaticAbilityMustTarget.filterMustTargetCards(self, cards, sa)
            return if (forced) cards else all
        }
        var options = candidates()
        if (options.size < min) return false
        if (options.isEmpty()) return true
        if (restrictions.isRandomTarget) return null
        val range = if (min == max) "$min" else "$min to $max"
        val chosen = pickFrom(about(sa, "Choose $range target(s) for ${describe.name(sa.hostCard)}: ${Table.clean(restrictions.vtSelection)}"), options, min, max) ?: return null
        for (target in chosen) {
            options = candidates() // a target can rule out others, such as "controlled by different players"
            if (target in options) sa.targets.add(target)
        }
        if (sa.targets.size < min) return false
        return divide(sa)
    }

    private fun divide(sa: SpellAbility): Boolean {
        if (!sa.isDividedAsYouChoose) return true
        val targets = sa.targets.toList()
        if (targets.isEmpty()) return true
        var left = sa.stillToDivide
        targets.forEachIndexed { i, target ->
            val after = targets.size - i - 1
            val share = if (after == 0) left else number("${describe.name(sa.hostCard)}: $left left to divide. How much for ${describe.option(target)}? Each target needs at least 1.", 1, left - after)
                ?: 1
            sa.addDividedAllocation(target, share)
            left -= share
        }
        return left >= 0
    }

    override fun chooseNewTargetsFor(ability: SpellAbility, filter: java.util.function.Predicate<GameObject>?, optional: Boolean): forge.game.spellability.TargetChoices? {
        val sa = if (ability is WrappedAbility) ability.wrappedAbility else ability
        if (forge > 0 || !sa.usesTargeting()) return null
        val old = sa.targets
        sa.clearTargets()
        if (!sa.isDividedAsYouChoose && chooseTargets(sa, old.size, old.size) { filter == null || filter.test(it) } == true) return sa.targets
        sa.targets = old
        return null
    }

    override fun orderAndPlaySimultaneousSa(activePlayerSAs: List<SpellAbility>) {
        if (forge > 0) return super.orderAndPlaySimultaneousSa(activePlayerSAs)
        for (sa in orderSimultaneousSa(activePlayerSAs)) {
            // Triggers go through the same steps as spells, so Claude is asked for their targets and modes.
            if (sa.isTrigger && !sa.isCopied) PlaySpellAbility.playSpellAbility(this, self, sa)
            else super.orderAndPlaySimultaneousSa(listOf(sa))
        }
    }

    override fun playTrigger(host: Card, wrapperAbility: WrappedAbility, isMandatory: Boolean): Boolean =
        if (forge > 0) super.playTrigger(host, wrapperAbility, isMandatory)
        else PlaySpellAbility.playSpellAbilityNoStack(this, self, wrapperAbility, false)

    override fun playSaFromPlayEffect(tgtSA: SpellAbility): Boolean =
        if (forge > 0) super.playSaFromPlayEffect(tgtSA) else PlaySpellAbility.playSpellAbility(this, self, tgtSA)

    override fun announceRequirements(ability: SpellAbility, min: Int, max: Int, announce: String): Int? {
        if (forge > 0) return super.announceRequirements(ability, min, max, announce)
        var limit = max
        if (ability.payCosts?.hasManaCost() == true) limit = limit.coerceAtMost(forge { ComputerUtilMana.determineLeftoverMana(ability, self, false) } / (ability.payCosts.costMana?.amountOfX?.coerceAtLeast(1) ?: 1))
        ability.payCosts?.getMaxForNonManaX(ability, self, false)?.let { limit = limit.coerceAtMost(it) }
        return number(about(ability, "Choose the value of $announce for ${describe.name(ability.hostCard)}."), min, limit.coerceAtLeast(min))
            ?: super.announceRequirements(ability, min, max, announce)
    }

    override fun chooseOptionalCosts(chosen: SpellAbility, optionalCostValues: List<OptionalCostValue>): List<OptionalCostValue> {
        if (forge > 0) return super.chooseOptionalCosts(chosen, optionalCostValues)
        val affordable = forge { optionalCostValues.filter { ComputerUtilCost.canPayCost(GameActionUtil.addOptionalCosts(chosen, listOf(it)), self, false) } }
        val picked = choose(about(chosen, "Pay any optional costs? Choose nothing for none."), affordable.map { it.toString() }, 0, affordable.size)?.map(affordable::get) ?: return emptyList()
        // Several together may be too much.
        return if (picked.size < 2 || forge { ComputerUtilCost.canPayCost(GameActionUtil.addOptionalCosts(chosen, picked), self, false) }) picked else picked.take(1)
    }

    override fun chooseModeForAbility(sa: SpellAbility, possible: MutableList<AbilitySub>, min: Int, num: Int, allowRepeat: Boolean): List<AbilitySub>? {
        if (forge > 0 || allowRepeat || sa.hasParam("Pawprint")) return forge { super.chooseModeForAbility(sa, possible, min, num, allowRepeat) }
        val usable = possible.filter { ComputerUtilAbility.isFullyTargetable(it) }.ifEmpty { possible }
        return choose("Choose ${if (min == num) "$num" else "$min to $num"} mode(s) for ${describe.name(sa.hostCard)}.", usable.map { Table.clean(it.toUnsuppressedString()) }, min, num)
            ?.sorted()?.map(usable::get) ?: forge { super.chooseModeForAbility(sa, possible, min, num, allowRepeat) }
    }

    override fun getCostDecisionMaker(player: Player, ability: SpellAbility, effect: Boolean, prompt: String?): CostDecisionMakerBase = Costs(ability, effect)

    /** Mana is Forge's job; which card to give up is Claude's. */
    private inner class Costs(sa: SpellAbility, effect: Boolean) : AiCostDecision(self, sa, effect) {
        override fun visit(cost: CostSacrifice): PaymentDecision? {
            if (!cost.payCostFromSource() && cost.type != "OriginalHost" && cost.amount != "All")
                give(cost.getAbilityAmount(ability), cost.type, ZoneType.Battlefield, "sacrifice")?.let { return PaymentDecision.card(it) }
            return forge { super.visit(cost) }
        }
        override fun visit(cost: CostDiscard): PaymentDecision? {
            if (!cost.payCostFromSource() && cost.type !in setOf("LastDrawn", "Hand", "Random") && "+" !in cost.type && "WithSameName" !in cost.type)
                give(cost.getAbilityAmount(ability), cost.type, ZoneType.Hand, "discard")?.let { return PaymentDecision.card(it) }
            return forge { super.visit(cost) }
        }
        private fun give(count: Int, type: String, zone: ZoneType, verb: String): CardCollection? {
            val valid = CardLists.getValidCards(self.getCardsIn(zone), type.split(";").toTypedArray(), self, source, ability)
                .filter { it != source && (zone != ZoneType.Battlefield || it.canBeSacrificedBy(ability, isEffect)) }
            if (valid.size <= count) return null
            return pickFrom(about(ability, "To pay the cost, $verb $count."), valid, count, count)?.let(::CardCollection)
        }
    }

    override fun payCostToPreventEffect(cost: Cost, sa: SpellAbility, alreadyPaid: Boolean, allPayers: FCollectionView<Player>?): Boolean {
        if (forge > 0) return super.payCostToPreventEffect(cost, sa, alreadyPaid, allPayers)
        if (alreadyPaid || !forge { ComputerUtilCost.canPayCost(cost, sa, self, true) }) return false
        if (yesNo(about(sa, "Pay $cost to prevent or replace this effect?")) != true) return false
        return CostPayment(cost, sa).payComputerCosts(Costs(sa, true))
    }

    // --- combat ---

    override fun declareAttackers(attacker: Player, combat: Combat) {
        if (forge > 0) return super.declareAttackers(attacker, combat)
        val pairs = combat.defenders.flatMap { target -> CombatUtil.getPossibleAttackers(self).filter { CombatUtil.canAttack(it, target) }.map { it to target } }
        if (pairs.isEmpty()) return
        val several = combat.defenders.size > 1
        val options = pairs.map { (card, target) -> describe.option(card) + if (several) " attacks ${describe.option(target)}" else "" }
        var text = "Declare attackers. Choose every creature that attacks, or nothing."
        repeat(2) {
            val chosen = choose(text, options, 0, options.size) ?: return forge { super.declareAttackers(attacker, combat) }
            combat.clearAttackers()
            chosen.map(pairs::get).distinctBy { it.first }.forEach { (card, target) -> combat.addAttacker(card, target) }
            if (CombatUtil.validateAttackers(combat)) return
            text = "Declare attackers. Your last choice $chosen was not legal: some creature must attack, or can't attack like that."
        }
        combat.clearAttackers()
        forge { super.declareAttackers(attacker, combat) }
    }

    override fun declareBlockers(defender: Player, combat: Combat) {
        if (forge > 0) return super.declareBlockers(defender, combat)
        val attackers = combat.attackers.filter { combat.getDefenderPlayerByAttacker(it) == self }
        val pairs = attackers.flatMap { a -> self.creaturesInPlay.filter { CombatUtil.canBlock(a, it, combat) }.map { it to a } }
        if (pairs.isEmpty()) return
        val options = pairs.map { (blocker, a) -> "${describe.option(blocker)} blocks ${describe.option(a)}" }
        var text = "Declare blockers. Choose every block you make, or nothing. Several creatures may block the same attacker."
        repeat(2) {
            val chosen = choose(text, options, 0, options.size) ?: return forge { super.declareBlockers(defender, combat) }
            clearBlocks(combat)
            chosen.map(pairs::get).forEach { (blocker, a) -> if (CombatUtil.canBlock(a, blocker, combat)) combat.addBlocker(a, blocker) }
            val problem = CombatUtil.validateBlocks(combat, self) ?: return
            text = "Declare blockers. Your last choice $chosen was not legal: ${Table.clean(problem)}"
        }
        clearBlocks(combat)
        forge { super.declareBlockers(defender, combat) }
    }

    private fun clearBlocks(combat: Combat) = combat.allBlockers.filter { it.controller == self }.forEach(combat::undoBlockingAssignment)

    // --- before the game ---

    override fun mulliganKeepHand(player: Player, cardsToReturn: Int): Boolean {
        if (forge > 0) return super.mulliganKeepHand(player, cardsToReturn)
        val back = if (cardsToReturn > 0) " If you keep, you put $cardsToReturn card(s) on the bottom." else ""
        val order = if (player == self) "You play first." else "You play second."
        return yesNo("Keep this opening hand? $order$back Answering no means a mulligan to one card fewer.") ?: super.mulliganKeepHand(player, cardsToReturn)
    }

    override fun tuckCardsViaMulligan(hand: CardCollectionView, cardsToReturn: Int): CardCollectionView =
        pickFrom("Choose $cardsToReturn card(s) from your hand to put on the bottom of your library.", self.getCardsIn(ZoneType.Hand), cardsToReturn, cardsToReturn)
            ?.let(::CardCollection) ?: forge { super.tuckCardsViaMulligan(hand, cardsToReturn) }

    // --- choices while something resolves ---

    override fun confirmAction(sa: SpellAbility?, mode: PlayerActionConfirmMode?, message: String?, options: List<String>?, cardToShow: Card?, params: Map<String, Any>?): Boolean {
        val names = options?.takeIf { it.size == 2 } ?: listOf("Yes", "No")
        return choose(about(sa, message), names, 1, 1)?.let { it.first() == 0 } ?: forge { super.confirmAction(sa, mode, message, options, cardToShow, params) }
    }

    override fun confirmTrigger(wrapper: WrappedAbility): Boolean {
        if (forge > 0) return super.confirmTrigger(wrapper)
        return wrapper.isMandatory || (yesNo("Use this optional triggered ability of ${describe.name(wrapper.hostCard)}? ${Table.clean(wrapper.trigger.toString())}") ?: forge { super.confirmTrigger(wrapper) })
    }

    override fun confirmReplacementEffect(replacementEffect: ReplacementEffect, effectSA: SpellAbility?, affected: GameEntity?, question: String?): Boolean =
        yesNo("${Table.clean(question)}\n${Table.clean(replacementEffect.toString())}") ?: forge { super.confirmReplacementEffect(replacementEffect, effectSA, affected, question) }

    private fun show(reveal: DelayedReveal?) { if (reveal != null) reveal(reveal) }

    override fun <T : GameEntity?> chooseSingleEntityForEffect(optionList: FCollectionView<T>, delayedReveal: DelayedReveal?, sa: SpellAbility?, title: String?, isOptional: Boolean, targetedPlayer: Player?, params: Map<String, Any>?): T? {
        val items = optionList.toList()
        val picked = choose(about(sa, title), items.map { describe.effectOption(it!!, delayedReveal != null) }, if (isOptional) 0 else 1, 1)
            ?: return forge { super.chooseSingleEntityForEffect(optionList, delayedReveal, sa, title, isOptional, targetedPlayer, params) }
        show(delayedReveal)
        return picked.firstOrNull()?.let(items::get)
    }

    override fun <T : GameEntity?> chooseEntitiesForEffect(optionList: FCollectionView<T>, min: Int, max: Int, delayedReveal: DelayedReveal?, sa: SpellAbility?, title: String?, targetedPlayer: Player?, params: Map<String, Any>?): List<T> {
        val items = optionList.toList()
        val picked = choose(about(sa, title), items.map { describe.effectOption(it!!, delayedReveal != null) }, min, max)
            ?: return forge { super.chooseEntitiesForEffect(optionList, min, max, delayedReveal, sa, title, targetedPlayer, params) }
        show(delayedReveal)
        return picked.map(items::get)
    }

    override fun chooseCardsForEffect(sourceList: CardCollectionView, sa: SpellAbility?, title: String?, min: Int, max: Int, isOptional: Boolean, params: Map<String, Any>?): CardCollectionView? =
        choose(about(sa, title), sourceList.map { describe.effectOption(it, false) }, if (isOptional) 0 else min, max)?.map(sourceList::get)?.let(::CardCollection) ?: forge { super.chooseCardsForEffect(sourceList, sa, title, min, max, isOptional, params) }

    override fun chooseSingleCardForZoneChange(destination: ZoneType, origin: List<ZoneType>?, sa: SpellAbility?, fetchList: CardCollection, delayedReveal: DelayedReveal?, selectPrompt: String?, isOptional: Boolean, decider: Player?): Card? {
        // Declining is always allowed when searching a hidden zone, but Claude should only do it on purpose.
        val cards = fetchList.distinctBy { if (it.isInZone(ZoneType.Library)) it.name else it.id }
        // Effects that put cards into several places start by leaving them in the library.
        val where = if (destination == ZoneType.Library) "" else " (goes to: $destination)"
        val picked = choose(about(sa, "$selectPrompt$where"), cards.map { describe.effectOption(it, delayedReveal != null) }, if (isOptional) 0 else 1, 1)
            ?: return forge { super.chooseSingleCardForZoneChange(destination, origin, sa, fetchList, delayedReveal, selectPrompt, isOptional, decider) }
        show(delayedReveal)
        return picked.firstOrNull()?.let(cards::get)
    }

    override fun choosePermanentsToSacrifice(sa: SpellAbility?, min: Int, max: Int, validTargets: CardCollectionView, message: String?): CardCollectionView? =
        pickFrom(about(sa, "Choose what to sacrifice. ${message.orEmpty()}"), validTargets, min, max)?.let(::CardCollection) ?: forge { super.choosePermanentsToSacrifice(sa, min, max, validTargets, message) }

    override fun choosePermanentsToDestroy(sa: SpellAbility?, min: Int, max: Int, validTargets: CardCollectionView, message: String?): CardCollectionView? =
        pickFrom(about(sa, "Choose what is destroyed. ${message.orEmpty()}"), validTargets, min, max)?.let(::CardCollection) ?: forge { super.choosePermanentsToDestroy(sa, min, max, validTargets, message) }

    override fun chooseCardsToDiscardFrom(playerDiscard: Player, sa: SpellAbility?, validCards: CardCollection, min: Int, max: Int, visibleToChooser: CardCollectionView?): CardCollection? {
        val whose = if (playerDiscard == self) "your hand" else "${playerDiscard.name}'s hand"
        // Choosing from the other hand means the effect has revealed those cards to Claude.
        return choose(about(sa, "Choose card(s) to discard from $whose."), validCards.map { describe.revealed(it) }, min, max)?.map(validCards::get)?.let(::CardCollection)
            ?: forge { super.chooseCardsToDiscardFrom(playerDiscard, sa, validCards, min, max, visibleToChooser) as CardCollection? }
    }

    override fun chooseCardsToDiscardToMaximumHandSize(numDiscard: Int): CardCollectionView =
        pickFrom("Your hand is over the maximum size. Discard $numDiscard.", self.getCardsIn(ZoneType.Hand), numDiscard, numDiscard)?.let(::CardCollection)
            ?: forge { super.chooseCardsToDiscardToMaximumHandSize(numDiscard) }

    override fun arrangeForScry(topN: CardCollection): ImmutablePair<CardCollection, CardCollection> = arrange(topN, "Scry", "the bottom of your library") ?: forge { super.arrangeForScry(topN) }
    override fun arrangeForSurveil(topN: CardCollection): ImmutablePair<CardCollection, CardCollection> = arrange(topN, "Surveil", "your graveyard") ?: forge { super.arrangeForSurveil(topN) }

    private fun arrange(cards: CardCollection, what: String, where: String): ImmutablePair<CardCollection, CardCollection>? {
        val list = cards.toList()
        val kept = choose("$what ${list.size}. Choose the card(s) to keep on top, first one on top. The others go to $where.", list.map(describe::revealed), 0, list.size, always = true) ?: return null
        val top = kept.map(list::get)
        return ImmutablePair.of(CardCollection(top), CardCollection(list - top.toSet()))
    }

    private fun choose(text: String, options: List<String>, min: Int, max: Int, always: Boolean): List<Int>? =
        if (forge > 0) null else if (always) ask(Question(describe.deck, situation(), text, options, min, max)) else choose(text, options, min, max)

    override fun chooseNumber(sa: SpellAbility?, title: String?, min: Int, max: Int): Int = number(about(sa, title), min, max) ?: forge { super.chooseNumber(sa, title, min, max) }

    override fun chooseBinary(sa: SpellAbility?, question: String?, kindOfChoice: PlayerController.BinaryChoiceType, defaultChoice: Boolean?): Boolean {
        val names = when (kindOfChoice) {
            PlayerController.BinaryChoiceType.HeadsOrTails -> "Heads" to "Tails"
            PlayerController.BinaryChoiceType.TapOrUntap -> "Tap" to "Untap"
            PlayerController.BinaryChoiceType.PlayOrDraw -> "Play first" to "Draw first"
            PlayerController.BinaryChoiceType.OddsOrEvens -> "Odds" to "Evens"
            PlayerController.BinaryChoiceType.UntapOrLeaveTapped -> "Untap" to "Leave tapped"
            PlayerController.BinaryChoiceType.LeftOrRight -> "Left" to "Right"
            PlayerController.BinaryChoiceType.AddOrRemove -> "Add" to "Remove"
            PlayerController.BinaryChoiceType.IncreaseOrDecrease -> "Increase" to "Decrease"
        }
        return choose(about(sa, question), names.toList(), 1, 1)?.let { it.first() == 0 } ?: forge { super.chooseBinary(sa, question, kindOfChoice, defaultChoice) }
    }

    override fun chooseColor(message: String?, sa: SpellAbility?, colors: ColorSet): Byte {
        // While paying mana, Forge's payment code knows which colour it needs.
        if (sa?.api == ApiType.Mana || sa?.isManaAbility == true) return forge { super.chooseColor(message, sa, colors) }
        val list = MagicColor.WUBRG.filter { colors.hasAnyColor(it.toInt()) }
        return choose(about(sa, message), list.map { MagicColor.toLongString(it) }, 1, 1)?.firstOrNull()?.let(list::get) ?: forge { super.chooseColor(message, sa, colors) }
    }

    override fun chooseSomeType(kindOfType: String, sa: SpellAbility?, validTypes: Collection<String>, isOptional: Boolean): String? {
        // Hundreds of creature types exist; the ones in Claude's deck are the sensible choices.
        val own = describe.creatureTypes.filter { it in validTypes }
        val list = if (kindOfType == "Creature" && own.isNotEmpty()) own else validTypes.take(60)
        return choose(about(sa, "Choose a $kindOfType type."), list, 1, 1)?.firstOrNull()?.let(list::get) ?: forge { super.chooseSomeType(kindOfType, sa, validTypes, isOptional) }
    }

    override fun vote(sa: SpellAbility?, prompt: String?, options: List<Any>, votes: ListMultimap<Any, Player>?, forPlayer: Player?, optional: Boolean): Any? {
        val picked = choose(about(sa, prompt), options.map { if (it is GameObject) describe.option(it) else it.toString() }, if (optional) 0 else 1, 1)
            ?: return forge { super.vote(sa, prompt, options, votes, forPlayer, optional) }
        return picked.firstOrNull()?.let(options::get)
    }

    override fun chooseCardsPile(sa: SpellAbility?, pile1: CardCollectionView, pile2: CardCollectionView, faceUp: String?): Boolean {
        if (faceUp != "False") return forge { super.chooseCardsPile(sa, pile1, pile2, faceUp) }
        fun list(pile: CardCollectionView) = pile.joinToString { describe.name(it) }.ifEmpty { "nothing" }
        return choose(about(sa, "Choose a pile."), listOf(list(pile1), list(pile2)), 1, 1)?.let { it.first() == 0 } ?: forge { super.chooseCardsPile(sa, pile1, pile2, faceUp) }
    }
}
