import com.github.noamm9.event.Event
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.priority.EventPriority
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventBusTest {
    private class TestEvent: Event()

    @Test
    fun `a listener that unregisters itself later removes itself, not the last one that ran`() {
        var later: (() -> Unit)? = null
        var runs = 0
        val first = EventBus.register<TestEvent> { later = { listener.unregister() } }
        val last = EventBus.register<TestEvent>(EventPriority.LOWEST) { runs ++ }

        try {
            EventBus.post(TestEvent())
            later !!.invoke()
            assertFalse(first.isActive, "the one that asked should be gone")
            assertTrue(last.isActive, "the last one should stay")

            EventBus.post(TestEvent())
            assertEquals(2, runs)
        }
        finally {
            first.unregister()
            last.unregister()
        }
    }
}
