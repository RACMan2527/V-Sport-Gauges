package timber.log

import android.util.Log
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class TimberCompatibilityTest {
    private data class Entry(val priority: Int, val tag: String?, val message: String, val error: Throwable?)
    private class Capture : Timber.Tree() {
        val entries = mutableListOf<Entry>()
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            entries.add(Entry(priority, tag, message, t))
        }
    }
    @Before fun reset() = Timber.uprootAll()
    @After fun clear() = Timber.uprootAll()

    @Test fun plantedTreesReceivePrioritiesAndFormattedMessages() {
        val first = Capture()
        val second = Capture()
        Timber.plant(first, second)
        Timber.i("RPM=%d", 650)
        assertEquals(first.entries, second.entries)
        assertEquals(Log.INFO, first.entries.single().priority)
        assertEquals("RPM=650", first.entries.single().message)
    }
    @Test fun explicitTagAppliesToOnlyOneLogCall() {
        val tree = Capture()
        Timber.plant(tree)
        Timber.tag("PID").w("first")
        Timber.w("second")
        assertEquals("PID", tree.entries[0].tag)
        assertNull(tree.entries[1].tag)
    }
    @Test fun exceptionIsPreservedForDiagnosticTree() {
        val tree = Capture()
        Timber.plant(tree)
        val error = IllegalStateException("probe")
        Timber.e(error, "failed")
        val entry = tree.entries.single()
        assertEquals(Log.ERROR, entry.priority)
        assertSame(error, entry.error)
        assertTrue(entry.message.contains("failed"))
        assertTrue(entry.message.contains("probe"))
    }
    @Test fun uprootStopsDeliveryToRemovedTree() {
        val tree = Capture()
        Timber.plant(tree)
        Timber.d("before")
        Timber.uproot(tree)
        Timber.d("after")
        assertEquals(1, tree.entries.size)
        assertTrue(Timber.forest().isEmpty())
    }
}
