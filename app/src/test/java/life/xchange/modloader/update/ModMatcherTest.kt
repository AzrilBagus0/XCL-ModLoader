package life.xchange.modloader.update

import org.junit.Assert.*
import org.junit.Test

class ModMatcherTest {
    @Test fun sameSlotAcrossVersions() {
        val a = ModMatcher.slotKey("Cool_Mod_v1.2.xcl")
        assertEquals(a, ModMatcher.slotKey("Cool Mod 1.3.xcl"))
        assertEquals(a, ModMatcher.slotKey("cool-mod-v1.10.1-beta.zip"))
        assertEquals(a, ModMatcher.slotKey("123456789_Cool_Mod_v1.2.xcl"))
        assertEquals(a, ModMatcher.slotKey("Cool Mod v1.2 (1).xcl"))
    }

    @Test fun differentModsDiffer() {
        assertNotEquals(ModMatcher.slotKey("Alpha_v1.0.xcl"), ModMatcher.slotKey("Beta_v1.0.xcl"))
    }

    @Test fun shortVersionStripped() {
        assertEquals(ModMatcher.slotKey("Pack.zip"), ModMatcher.slotKey("Pack_v2.zip"))
    }

    @Test fun versionDetection() {
        assertEquals("1.3", ModMatcher.version("Cool_Mod_v1.3.xcl"))
        assertEquals("2", ModMatcher.version("Pack_v2.zip"))
        assertNull(ModMatcher.version("Pack.zip"))
    }

    @Test fun newerVersionIsUpdate() {
        assertTrue(ModMatcher.isUpdate("Mod_v1.3.xcl", 0L, "Mod_v1.2.xcl", 5000L))
    }

    @Test fun olderVersionIsNotUpdate() {
        assertFalse(ModMatcher.isUpdate("Mod_v1.1.xcl", 9999L, "Mod_v1.2.xcl", 5000L))
    }

    @Test fun sameVersionNeedsNewerFile() {
        assertFalse(ModMatcher.isUpdate("Mod_v1.2.xcl", 4000L, "Mod_v1.2.xcl", 5000L))
        assertTrue(ModMatcher.isUpdate("Mod_v1.2.xcl", 6000L, "Mod_v1.2.xcl", 5000L))
    }

    @Test fun unknownVersionsUseModifiedTime() {
        assertTrue(ModMatcher.isUpdate("Mod.xcl", 6000L, "Mod.xcl", 5000L))
        assertFalse(ModMatcher.isUpdate("Mod.xcl", 4000L, "Mod.xcl", 5000L))
    }

    @Test fun bestPerSlotPicksHighestVersion() {
        val files = listOf("Mod_v1.2.xcl" to 1L, "Mod_v1.10.xcl" to 2L, "Mod_v1.9.xcl" to 3L, "Other.zip" to 4L)
        val best = ModMatcher.bestPerSlot(files, { it.first }, { it.second })
        assertEquals("Mod_v1.10.xcl", best[ModMatcher.slotKey("Mod.xcl")]?.first)
        assertEquals(2, best.size)
    }

    @Test fun modFileExtensions() {
        assertTrue(ModMatcher.isModFile("a.XCL"))
        assertTrue(ModMatcher.isModFile("a.txt"))
        assertFalse(ModMatcher.isModFile("a.png"))
    }
}
