package app.fastmtgplaytest.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class RemarkTest {
    @Test fun dropsStrayEndings() {
        // All of these were really said by Haiku.
        for ((said, tidy) in listOf(
            "Pass.}" to "Pass.", "Let's see how combat resolves.])" to "Let's see how combat resolves.", "Making some blockers.]" to "Making some blockers.",
            "Equipping the Blade.” ”," to "Equipping the Blade.", "Playing an Island.】" to "Playing an Island.", "Developing my board.))" to "Developing my board.",
            "Discarding the Signet to connive.*" to "Discarding the Signet to connive.", "Going to combat with Goblin Guide.</br>" to "Going to combat with Goblin Guide.",
        )) assertEquals(tidy, ClaudeBrain.tidy(said))
    }

    @Test fun keepsWhatBelongs() {
        for (s in listOf("", "Good game :)", "Attacking (with everything)", "I call it \"the plan\"", "He said “no”", "That was *close*", "gg!")) assertEquals(s, ClaudeBrain.tidy(s))
        assertEquals("", ClaudeBrain.tidy("}"))
    }
}
