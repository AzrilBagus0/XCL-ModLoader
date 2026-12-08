package life.xchange.modloader.update

import org.junit.Assert.*
import org.junit.Test

class AssetManifestTest {
    @Test fun roundTripKeepsOddPaths() {
        val m = AssetManifest()
        m.record("mod a", "images/a b/ü.png", "")
        m.record("mod a", "x/y.ogg", "20261208-101010")
        val back = AssetManifest.parse(m.serialize())
        assertEquals("", back.originOf("images/a b/ü.png"))
        assertEquals("20261208-101010", back.originOf("x/y.ogg"))
        assertNull(back.originOf("missing"))
    }

    @Test fun staleIsPreviousMinusCurrent() {
        val prev = AssetManifest()
        prev.record("a", "keep.png", "")
        prev.record("a", "old.png", "")
        prev.record("b", "orig.png", "snap1")
        val cur = AssetManifest()
        cur.record("a", "keep.png", "")
        val stale = AssetManifest.stale(prev, cur)
        assertEquals(setOf("old.png" to "", "orig.png" to "snap1"), stale.toSet())
    }

    @Test fun assetMovedToOtherModIsNotStale() {
        val prev = AssetManifest().apply { record("a", "shared.png", "") }
        val cur = AssetManifest().apply { record("b", "shared.png", "") }
        assertTrue(AssetManifest.stale(prev, cur).isEmpty())
    }

    @Test fun trackerMergeKeepsPrevious() {
        val prev = AssetManifest().apply { record("a", "one.png", "") }
        val t = AssetTracker(prev, rebuild = false)
        t.current.record("b", "two.png", "")
        assertEquals(setOf("one.png", "two.png"), t.current.allPaths())
        assertEquals(setOf("one.png"), prev.allPaths())
    }

    @Test fun trackerRebuildStartsEmptyButRemembersOrigin() {
        val prev = AssetManifest().apply { record("a", "one.png", "snapX") }
        val t = AssetTracker(prev, rebuild = true)
        assertTrue(t.current.allPaths().isEmpty())
        assertEquals("snapX", t.knownOrigin("one.png"))
    }
}
