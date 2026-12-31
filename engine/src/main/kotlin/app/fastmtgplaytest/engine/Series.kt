package app.fastmtgplaytest.engine

import com.google.common.eventbus.Subscribe
import forge.ai.LobbyPlayerAi
import forge.ai.PlayerControllerAi
import forge.game.Game
import forge.game.GameEndReason
import forge.game.GameRules
import forge.game.GameType
import forge.game.Match
import forge.game.event.GameEventAttackersDeclared
import forge.game.event.GameEventLandPlayed
import forge.game.event.GameEventSpellAbilityCast
import forge.game.event.GameEventSpellResolved
import forge.game.player.GameLossReason
import forge.game.player.Player
import forge.game.player.RegisteredPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CompletableFuture
import kotlin.math.sqrt

/** One side of a series: a deck and who plays it. No [brain] means Forge's own AI. */
class Side(val deckName: String, val deck: ParsedDeck, val brain: Brain? = null)

/** How one game ended. [winner] and [first] are 0 or 1; no winner is a draw. */
data class GameResult(val winner: Int?, val first: Int, val turns: Int, val seconds: Double, val reason: String, val life: List<Int>, val mulligans: List<Int>,
    /** The rules engine failed, so the game says nothing about the decks. */
    val broken: Boolean = false)

data class SeriesUi(
    val names: List<String>, val total: Int, val results: List<GameResult> = emptyList(),
    val turn: Int = 0, val life: List<Int> = emptyList(), val seconds: Int = 0, val thinking: Boolean = false,
    val cost: Double = 0.0,
    /** Claude's decisions that Forge's AI had to make, because Claude's answers weren't possible. */
    val steppedIn: Int = 0,
    /** Waits for the user to retry or stop. */
    val problem: String? = null,
    val running: Boolean = true,
    /** Why it ended early, if it did. */
    val ended: String? = null,
) {
    val valid get() = results.filter { !it.broken }
    val draws get() = valid.count { it.winner == null }
    fun wins(side: Int) = valid.count { it.winner == side }
    fun winsGoingFirst(side: Int) = valid.count { it.first == side && it.winner == side } to valid.count { it.first == side }

    /** The range [side]'s true share of wins is in with 95% confidence, ignoring draws (Wilson score interval). */
    fun likely(side: Int): ClosedFloatingPointRange<Double>? {
        val n = (wins(0) + wins(1)).toDouble()
        if (n == 0.0) return null
        val p = wins(side) / n; val z = 1.96; val zz = z * z / n
        val middle = (p + zz / 2) / (1 + zz); val half = z * sqrt(p * (1 - p) / n + zz / n / 4) / (1 + zz)
        return (middle - half).coerceAtLeast(0.0)..(middle + half).coerceAtMost(1.0)
    }
}

/**
 * Lets two computer players play [games] games against each other, one after the other, and counts.
 * The sides take turns going first. With Claude playing, the series ends once about [budget] dollars are spent.
 */
class Series(val sides: List<Side>, private val commander: Boolean, games: Int, private val budget: Double) {
    private val names = names(sides)
    private val ui = MutableStateFlow(SeriesUi(names, games))
    val state: StateFlow<SeriesUi> = ui

    /** The current game as seen from the first side, only kept up to date while [watching]. */
    val table = Table()
    @Volatile var watching = false
    /** Milliseconds to wait after each play while [watching], so a person can follow. */
    @Volatile var pause = 900L

    private val costs = DoubleArray(2)
    @Volatile private var stopped = false
    @Volatile private var game: Game? = null
    @Volatile private var answer: CompletableFuture<Boolean>? = null

    init { require(sides.size == 2 && games > 0); check(Engine.ready) }

    fun start() = Thread(null, ::run, "Series", 1 shl 20).apply { isDaemon = true }.start()

    fun retry() { answer?.complete(true) }

    fun stop(why: String? = "Stopped") {
        if (stopped || !ui.value.running) return
        stopped = true
        ui.update { it.copy(ended = why) }
        answer?.complete(false)
        game?.setGameOver(GameEndReason.Draw)
    }

    /** For [ClaudeBrain]'s cost reports. */
    fun spent(side: Int, dollars: Double) { costs[side] = dollars; ui.update { it.copy(cost = costs.sum()) } }

    private fun run() {
        var brokenInARow = 0
        while (!stopped && ui.value.results.size < ui.value.total) {
            val result = play(first = ui.value.results.size % 2) ?: break
            ui.update { it.copy(results = it.results + result) }
            brokenInARow = if (result.broken) brokenInARow + 1 else 0
            if (brokenInARow == 3) stop("Stopped: the rules engine failed three times in a row (${result.reason})")
        }
        game = null
        ui.update { it.copy(running = false, thinking = false, problem = null) }
    }

    /** Plays one game; null if the series was stopped in the middle of it. */
    private fun play(first: Int): GameResult? {
        val start = System.nanoTime()
        val players = sides.mapIndexed { i, side ->
            val deck = side.deck.toForge(side.deckName, commander)
            val seat = if (commander) RegisteredPlayer.forCommander(deck) else RegisteredPlayer(deck)
            seat.setPlayer(if (side.brain != null) ClaudeLobbyPlayer(names[i], Mind(side.brain, voice), first) else ForgeSeat(names[i], first))
        }
        val rules = GameRules(GameType.Constructed).apply {
            if (commander) setAppliedVariants(setOf(GameType.Commander))
            gamesPerMatch = 1
            setAISideboardingEnabled(false)
        }
        val match = Match(rules, players, names.joinToString(" vs "))
        val game = match.createGame()
        this.game = game
        game.subscribeToEvents(Pacer())
        table.watch(game.view, game.players[0].view)
        ui.update { it.copy(turn = 0, life = game.players.map(Player::getLife), seconds = 0) }

        var crash: Throwable? = null
        // Forge recognises its game threads by their name.
        val thread = Thread(null, { try { match.startGame(game) } catch (e: Throwable) { crash = e } }, "Game series", 16L shl 20).apply { isDaemon = true; start() }
        var tooLong = false
        var over = 0L
        while (thread.isAlive) {
            thread.join(150)
            val seconds = (System.nanoTime() - start) / 1e9
            val turn = game.phaseHandler.turn
            ui.update { it.copy(turn = turn, life = game.players.map(Player::getLife).takeIf { l -> l.size == 2 } ?: it.life, seconds = seconds.toInt()) }
            if (watching) table.refresh()
            // Two decks that can't finish each other, or an endless loop.
            if (!game.isGameOver && (turn > MAX_TURNS || !waits && !watching && seconds > MAX_SECONDS)) { tooLong = true; game.setGameOver(GameEndReason.Draw) }
            if (game.isGameOver) { if (over == 0L) over = System.nanoTime() else if (System.nanoTime() - over > 15e9) { thread.interrupt(); break } }
        }
        if (stopped) return null
        val seconds = (System.nanoTime() - start) / 1e9
        val everyone = game.registeredPlayers
        val turns = game.phaseHandler.turn; val life = everyone.map(Player::getLife); val mulligans = everyone.map { it.stats.mulliganCount }
        crash?.let {
            System.err.println("Game in a series failed"); it.printStackTrace()
            return GameResult(null, first, turns, seconds, it.toString(), life, mulligans, broken = true)
        }
        val winner = players.indexOf(game.outcome?.winningPlayer).takeIf { it >= 0 }
        val lost = everyone.getOrNull(1 - (winner ?: 0))?.outcome?.lossState
        val reason = when {
            tooLong -> "Took too long"
            winner == null -> "Draw"
            else -> when (lost) {
                GameLossReason.LifeReachedZero -> "Life reached 0"
                GameLossReason.CommanderDamage -> "Commander damage"
                GameLossReason.Milled -> "Empty library"
                GameLossReason.Poisoned -> "Poison"
                else -> "Card effect"
            }
        }
        return GameResult(winner, first, turns, seconds, reason, life, mulligans)
    }

    private val waits = sides.any { it.brain != null } // for Claude's answers, so time says nothing

    /** Slows the game down while somebody watches. Forge calls this on the game's own thread. */
    @Suppress("unused", "UNUSED_PARAMETER")
    inner class Pacer {
        private fun show() { if (watching && !stopped) { table.refresh(); try { Thread.sleep(pause) } catch (_: InterruptedException) {} } }
        @Subscribe fun land(e: GameEventLandPlayed) = show()
        @Subscribe fun cast(e: GameEventSpellAbilityCast) = show()
        @Subscribe fun resolved(e: GameEventSpellResolved) = show()
        @Subscribe fun attack(e: GameEventAttackersDeclared) = show()
    }

    private val voice = object : Voice {
        override val closed get() = stopped
        override fun ready(): Boolean {
            if (ui.value.cost >= budget) stop("Stopped at your limit of $%.2f".format(java.util.Locale.ROOT, budget))
            return !stopped
        }
        override fun thinking(on: Boolean) { ui.update { it.copy(thinking = on) }; table.update { it.copy(thinking = on) } }
        override fun say(text: String) = table.update { it.copy(chat = text) }
        /** Letting Forge's AI take over here would spoil the comparison, so it's retry or stop. */
        override fun failed(problem: String): Boolean {
            val reply = CompletableFuture<Boolean>()
            answer = reply
            ui.update { it.copy(problem = problem) }
            if (stopped) reply.complete(false)
            return try { reply.get() } finally { answer = null; ui.update { it.copy(problem = null) } }
        }
        override fun steppedIn() = ui.update { it.copy(steppedIn = it.steppedIn + 1) }
    }

    companion object {
        const val MAX_TURNS = 150
        const val MAX_SECONDS = 600

        /** Deck names, told apart if they are equal. Claude shouldn't learn the other deck's name, so with Claude it's the players' names. */
        internal fun names(sides: List<Side>): List<String> {
            val kinds = sides.map { if (it.brain != null) "Claude" else "Forge AI" }
            val names = if (sides.any { it.brain != null }) kinds else sides.map { it.deckName }
            return if (names[0] == names[1]) names.mapIndexed { i, n -> "$n ${i + 1}" } else names
        }
    }
}

/** Forge's AI, with the starting player decided beforehand instead of by coin toss. */
private class ForgeSeat(name: String, private val first: Int) : LobbyPlayerAi(name, null) {
    init { aiProfile = "Default" }
    override fun createIngamePlayer(game: Game, id: Int): Player = Player(name, game, id).also {
        it.setFirstController(object : PlayerControllerAi(game, it, this) {
            override fun chooseStartingPlayer(isFirstGame: Boolean): Player = game.players[first]
        })
    }
}
