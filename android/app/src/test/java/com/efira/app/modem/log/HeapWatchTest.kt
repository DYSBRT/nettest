package com.efira.app.modem.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The heap is full when what is still needed fills it, not when garbage does. Megabytes of a Pixel 9's heap (256). */
class HeapWatchTest {
    private var needed = 0L
    private var garbage = 0L
    private var collections = 0
    private val watch = HeapWatch(
        max = 256 * MB,
        held = { (needed + garbage) * MB },
        collect = {
            collections++
            garbage = 0
        },
    )

    @Test
    fun garbageIsNotAFullHeap() {
        // The log cut at 4 h 45 min: 58 MB of it needed, the rest of 249 garbage.
        needed = 58
        garbage = 191
        assertNull(watch.full())
        assertEquals(1, collections)
    }

    @Test
    fun theHeapIsNotCollectedWhileThereIsRoom() {
        needed = 100
        garbage = 92
        assertNull(watch.full())
        assertEquals(0, collections)
    }

    @Test
    fun whatIsNeededFillsTheHeap() {
        needed = 200
        garbage = 40
        assertEquals("200 of 256 MB", watch.full())
        assertEquals(1, collections)
    }

    private companion object {
        const val MB = 1024L * 1024
    }
}
