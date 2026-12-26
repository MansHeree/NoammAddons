import com.github.noamm9.features.impl.general.chat.MuteNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HideMuteMessageTest {
    private val dashes = "-".repeat(53)

    // The lines after the opening blank line and dashes, as they came in the game log
    private val notice = listOf(
        "You are currently muted for a Major Chat Infraction.",
        "Your mute will expire in 6d 10h 27m 22s",
        " ",
        "Find out more here: www.hypixel.net/mutes",
        "Mute ID: #0123ABCD",
        dashes,
        " ",
    )
    private val partyBox = listOf(dashes, "The party was disbanded because all invites expired and the party was empty.", dashes)
    private val relayed = "[WS] Someone: ILY ❤ a friend"

    private fun MuteNotice.feed(lines: List<String>, tick: Int = 100) = lines.map { hide(it, tick) }
    private fun all(value: Boolean, size: Int) = List(size) { value }

    @Test
    fun `hides the whole notice and nothing after it`() {
        val filter = MuteNotice()
        assertEquals(all(false, 2), filter.feed(listOf("", dashes)))
        assertEquals(all(true, notice.size), filter.feed(notice))
        assertEquals(all(false, partyBox.size), filter.feed(partyBox))
    }

    @Test
    fun `hides the rest when the muted line was taken by another feature`() {
        val filter = MuteNotice()
        assertEquals(all(false, 2), filter.feed(listOf("", dashes)))
        assertTrue(filter.hide(notice[1], 100) && filter.justStarted)
        assertEquals(all(true, notice.size - 2), filter.feed(notice.drop(2)))
        assertEquals(all(false, partyBox.size), filter.feed(partyBox))
    }

    @Test
    fun `stops at the closing dashes when no space line follows`() {
        val filter = MuteNotice()
        assertEquals(all(true, notice.size - 1), filter.feed(notice.dropLast(1)))
        assertEquals(all(false, partyBox.size), filter.feed(partyBox))
    }

    @Test
    fun `leaves other messages and their dashed lines alone`() {
        val filter = MuteNotice()
        val others = partyBox + listOf("", dashes, "Friend > Someone joined.", dashes, " ", relayed, "Party > [MVP+] Someone: You are currently muted for spam lol")
        assertEquals(all(false, others.size), filter.feed(others))
    }

    @Test
    fun `shows a stranger line that comes in the middle`() {
        val filter = MuteNotice()
        val lines = listOf(notice[0], notice[1], "Party > [MVP+] Someone: hi", notice[3], notice[4], dashes, " ")
        assertEquals(listOf(true, true, false, true, true, true, true), filter.feed(lines))
    }

    @Test
    fun `knows when the notice has just started`() {
        val filter = MuteNotice()
        filter.hide(notice[0], 100)
        assertTrue(filter.justStarted)
        filter.hide(notice[1], 100)
        assertFalse(filter.justStarted)
    }

    @Test
    fun `takes back only the notice's own blank line and dashes`() {
        assertEquals(listOf(0, 1), MuteNotice.shownStart(listOf(dashes to 100, "" to 100), 100))
        assertEquals(listOf(0, 1), MuteNotice.shownStart(listOf(dashes to 99, " " to 99), 100))
        assertEquals(listOf(1, 2), MuteNotice.shownStart(listOf(relayed to 100, dashes to 100, "" to 100), 100))
        assertEquals(listOf(2, 3), MuteNotice.shownStart(listOf(relayed to 100, "Party > a: b" to 100, dashes to 100, "" to 100), 100))
        assertEquals(listOf(0), MuteNotice.shownStart(listOf(dashes to 100, "[MVP+] Someone: hi" to 100), 100))
        assertEquals(listOf(0), MuteNotice.shownStart(listOf(dashes to 100, "" to 40), 100))
        assertEquals(listOf(0), MuteNotice.shownStart(listOf(dashes to 100), 100))
        assertEquals(emptyList(), MuteNotice.shownStart(listOf("a" to 100, "b" to 100, "c" to 100, dashes to 100), 100))
        assertEquals(emptyList(), MuteNotice.shownStart(listOf("Guild > Someone joined." to 100, "" to 100), 100))
        assertEquals(emptyList(), MuteNotice.shownStart(listOf(dashes to 40, "" to 40), 100))
        assertEquals(emptyList(), MuteNotice.shownStart(emptyList(), 100))
    }

    @Test
    fun `stops hiding when the closing dashes never come`() {
        val late = MuteNotice()
        assertTrue(late.hide(notice[0], 100))
        assertFalse(late.hide(dashes, 100 + MuteNotice.WINDOW + 1))

        val long = MuteNotice(maxLines = 3)
        assertEquals(listOf(true, true, true, false), long.feed(listOf(notice[0], " ", " ", " ")))
    }

    @Test
    fun `hides the notice when it comes as one message`() {
        assertTrue(MuteNotice().hide((listOf(dashes) + notice.take(5) + dashes).joinToString("\n"), 100))
        assertFalse(MuteNotice().hide("$dashes\n[MVP+] Someone has invited you to join their party!\n$dashes", 100))
    }

    @Test
    fun `hides every notice when they come one after another`() {
        val filter = MuteNotice()
        repeat(2) {
            assertEquals(all(false, 2), filter.feed(listOf("", dashes)))
            assertTrue(filter.hide(notice[0], 100) && filter.justStarted)
            assertEquals(all(true, notice.size - 1), filter.feed(notice.drop(1)))
        }
    }
}
