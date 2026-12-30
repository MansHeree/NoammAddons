import com.github.noamm9.features.impl.floor7.terminals.TerminalClick
import com.github.noamm9.features.impl.floor7.terminals.TerminalListener
import com.github.noamm9.features.impl.floor7.terminals.TerminalSolver
import com.github.noamm9.features.impl.floor7.terminals.impl.*
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LastClickTest {
    private val terminals = listOf(NumberTerminal, RedGreenTerminal, RubixTerminal, MelodyTerminal)

    @BeforeTest
    @AfterTest
    fun reset() {
        terminals.forEach(Terminal::reset)
        TerminalListener.currentHandler = null
        TerminalListener.initialOpenTime = 0
    }

    @Test
    fun `only the tenth number is the last click`() {
        val slots = listOf(11, 12, 13, 14, 15, 20, 21, 22, 23, 24).shuffled()
        slots.mapTo(NumberTerminal.solution) { TerminalClick(it) }

        val last = slots.map { slot -> NumberTerminal.isLastClick(slot).also { NumberTerminal.predict(TerminalClick(slot)) } }
        assertEquals(List(9) { false } + true, last)
    }

    @Test
    fun `a terminal with one pane starts on its last click`() {
        RedGreenTerminal.solution.add(TerminalClick(12))
        assertTrue(RedGreenTerminal.isLastClick(12))
    }

    @Test
    fun `a Rubix pane that needs two clicks is not on its last one yet`() {
        RubixTerminal.solution.add(TerminalClick(12, - 2))
        assertFalse(RubixTerminal.isLastClick(12))
        RubixTerminal.predict(TerminalClick(12, 1))
        assertTrue(RubixTerminal.isLastClick(12))
    }

    @Test
    fun `Melody ends with its bottom button`() {
        assertEquals(listOf(false, false, true), MelodyTerminal.claySlots.map(MelodyTerminal::isLastClick))
    }

    @Test
    fun `the last click waits until 350 ms after the terminal opened`() {
        assertEquals(350, TerminalSolver.lastClickDelay.value)
        listOf(11, 12).mapTo(NumberTerminal.solution) { TerminalClick(it) }
        TerminalListener.currentHandler = NumberTerminal
        fun blocked(slot: Int, openFor: Long): Boolean {
            TerminalListener.initialOpenTime = System.currentTimeMillis() - openFor
            return TerminalListener.checkLastClickDelay(slot)
        }

        assertFalse(blocked(11, openFor = 0), "the first of two clicks doesn't wait")
        NumberTerminal.predict(TerminalClick(11))
        assertTrue(blocked(12, openFor = 0))
        assertTrue(blocked(12, openFor = 250))
        assertFalse(blocked(12, openFor = 350))

        TerminalListener.currentHandler = null
        assertFalse(blocked(12, openFor = 0), "no terminal is open")
    }

    companion object {
        init {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }
}
