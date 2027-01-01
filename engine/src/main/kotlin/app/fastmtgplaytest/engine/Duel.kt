package app.fastmtgplaytest.engine

import forge.deck.Deck
import forge.game.GameType
import forge.game.player.RegisteredPlayer
import forge.gamemodes.match.HostedMatch
import forge.gui.FThreads
import forge.interfaces.IGameController
import forge.localinstance.properties.ForgePreferences.FPref
import forge.model.FModel
import forge.player.GamePlayerUtil

/** Who sits on the other side. */
sealed interface Opponent {
    /** Claude makes the decisions, through [brain]. */
    class Claude(val brain: Brain) : Opponent
    /** Forge's built-in AI: offline and free. */
    object ForgeAi : Opponent
}

/** One running game. */
class Duel private constructor(val table: Table, private val match: HostedMatch) {
    internal val game = match.game

    fun concede() {
        if (table.closed) return
        FThreads.invokeInBackgroundThread { controller()?.concede() }
        table.state.value.ask?.abandon()
    }

    /** Leaves the table; the game ends if it is still running. */
    fun close() {
        if (table.closed) return
        table.close()
        FThreads.invokeInBackgroundThread {
            if (!game.isGameOver) controller()?.concede()
            Edt.later { match.endCurrentGame() }
        }
    }

    private fun controller(): IGameController? = match.humanControllers.firstOrNull()

    companion object {
        fun start(yours: Deck, theirs: Deck, commander: Boolean, opponent: Opponent, onTable: (Table) -> Unit = {}): Duel {
            check(Engine.ready)
            fun seat(deck: Deck) = if (commander) RegisteredPlayer.forCommander(deck) else RegisteredPlayer(deck)
            val table = Table().also { it.againstClaude = opponent is Opponent.Claude }.also(onTable)
            val you = seat(yours).setPlayer(GamePlayerUtil.getGuiPlayer())
            val other = seat(theirs).setPlayer(when (opponent) {
                is Opponent.Claude -> ClaudeLobbyPlayer("Claude", Mind("Claude", opponent.brain, table))
                Opponent.ForgeAi -> GamePlayerUtil.createAiPlayer("Forge AI", 0, 0, null, "Default")
            })
            Engine.onCrash = table::crashed
            val match = HostedMatch()
            Edt.andWait {
                match.startMatch(GameType.Constructed, if (commander) setOf(GameType.Commander) else emptySet(), listOf(you, other), you, table)
            }
            table.game = match.game
            // The pauses follow the same setting as Forge's own, which the tests switch off.
            match.game.subscribeToEvents(Narrator(table, both = false) { table.tempo ?: if (FModel.getPreferences().getPrefBoolean(FPref.YIELD_SKIP_RESOLVE_DELAY)) 0.0 else 1.0 })
            return Duel(table, match)
        }
    }
}
