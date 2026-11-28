package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherAppCacheTest {
    @Test fun packageChangesDuringScanAreCoalescedBeforePublishingToBothScreens() {
        val cache = LauncherAppCache<String>()
        val scans = ArrayDeque<(List<String>?) -> Unit>()
        val results = mutableListOf<List<String>?>()
        val scan: ((List<String>?) -> Unit) -> Unit = { scans.addLast(it) }
        cache.load(scan) { results.add(it) }
        cache.invalidate()
        cache.invalidate()
        cache.load(scan) { results.add(it) }
        assertEquals(1, scans.size)
        scans.removeFirst()(listOf("removed"))
        assertNull(cache.entries)
        assertEquals(emptyList<List<String>?>(), results)
        assertEquals(1, scans.size)
        scans.removeFirst()(listOf("installed"))
        cache.load(scan) { results.add(it) }
        assertEquals(List(3) { listOf("installed") }, results)
        assertFalse(scans.isNotEmpty())
    }

    @Test fun emptyListIsCachedButFailedScanCanBeRetried() {
        val cache = LauncherAppCache<String>()
        var runs = 0
        val scan: ((List<String>?) -> Unit) -> Unit = { done ->
            runs++
            done(if (runs == 1) null else emptyList())
        }
        cache.load(scan) { assertNull(it) }
        repeat(2) { cache.load(scan) { assertEquals(emptyList<String>(), it) } }
        assertEquals(2, runs)
    }
}
