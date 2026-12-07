package com.havi.musiclink.core.media

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlayerNotificationTrackerTest {

    /** A Bitmap object without the Android runtime: the tracker only stores it. */
    private fun bitmap(): Bitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Bitmap::class.java) as Bitmap
    }

    private val tracker = PlayerNotificationTracker()
    private val pkg = "com.apple.android.music"

    @Test
    fun anOlderPostNeverReplacesANewerOne() {
        val newer = PlayerNotificationTracker.Entry(pkg, "k", postTime = 2_000, title = "Song B", largeIcon = bitmap())
        val older = PlayerNotificationTracker.Entry(pkg, "k", postTime = 1_000, title = "Song A", largeIcon = bitmap())
        // Icon loads finish out of order: the newer post's icon lands first.
        tracker.posted(newer)
        tracker.posted(older)
        assertSame(newer, tracker.entries.value[pkg])

        val newest = newer.copy(postTime = 3_000, title = "Song C")
        tracker.posted(newest)
        assertSame(newest, tracker.entries.value[pkg])
    }

    @Test
    fun removalOnlyDropsTheMatchingNotification() {
        val entry = PlayerNotificationTracker.Entry(pkg, "k1", postTime = 1, title = null, largeIcon = bitmap())
        tracker.posted(entry)
        tracker.removed(pkg, "other")
        assertEquals(entry, tracker.entries.value[pkg])
        tracker.removed(pkg, "k1")
        assertNull(tracker.entries.value[pkg])
    }
}
