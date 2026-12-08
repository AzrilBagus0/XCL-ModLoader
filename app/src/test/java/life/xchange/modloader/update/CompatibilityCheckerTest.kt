package life.xchange.modloader.update

import org.junit.Assert.*
import org.junit.Test

class CompatibilityCheckerTest {
    @Test fun detectsVersionWithLabel() {
        assertEquals("1.2.3", VersionDetector.detect("Game version: 1.2.3"))
    }

    @Test fun detectsBareSemanticVersion() {
        assertEquals("2.4.1", VersionDetector.detect("release 2.4.1 build"))
    }

    @Test fun detectsPrereleaseVersion() {
        assertEquals("1.2.3-beta.2", VersionDetector.detect("Version: 1.2.3-beta.2"))
    }

    @Test fun unknownVersionIsNotAssumedCompatible() {
        assertNull(CompatibilityChecker.check(null, "1.0").compatible)
    }

    @Test fun checksMinimumVersion() {
        assertFalse(CompatibilityChecker.check("1.0", "1.2").compatible!!)
    }

    @Test fun checksMaximumVersion() {
        assertFalse(CompatibilityChecker.check("2.1", "1.0", "2.0").compatible!!)
    }

    @Test fun acceptsVersionInRange() {
        assertTrue(CompatibilityChecker.check("1.5", "1.2", "2.0").compatible!!)
    }

    @Test fun comparesNumericSegmentsNumerically() {
        assertTrue(CompatibilityChecker.check("1.10.0", "1.9.9").compatible!!)
    }

    @Test fun handlesLargeNumericSegmentsWithoutOverflow() {
        assertTrue(CompatibilityChecker.check("999999999999999999999.0", "2.0").compatible!!)
    }
}
