package life.xchange.modloader.assets

import org.junit.Assert.*
import org.junit.Test

class AssetPreserverTest {
    @Test fun preservesSafeNestedRelativePath() {
        assertEquals("images/characters/portrait.webp",
            AssetPreserver.safeRelativePath("images\\characters\\portrait.webp"))
    }

    @Test fun rejectsParentTraversal() {
        assertNull(AssetPreserver.safeRelativePath("../outside.txt"))
    }

    @Test fun rejectsAbsolutePath() {
        assertNull(AssetPreserver.safeRelativePath("/system/file"))
    }

    @Test fun rejectsDriveQualifiedPath() {
        assertNull(AssetPreserver.safeRelativePath("C:\\temp\\file.txt"))
    }
}
