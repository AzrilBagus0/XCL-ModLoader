package life.xchange.modloader.update

import java.util.Locale

/**
 * Decides which saved mod an incoming file replaces, so "Cool_Mod_v1.2.xcl" and
 * "Cool Mod 1.3.xcl" land in the same slot. Pure logic, unit tested.
 */
object ModMatcher {
    val MOD_EXTENSIONS = setOf("xcl", "zip", "twee", "js", "txt")

    private val cachePrefix = Regex("""^\d{6,}_""")
    private val copySuffix = Regex("""\s*\(\d+\)$""")
    private val dottedVersion = Regex("""[\s._-]*v?\d+(?:\.\d+)+[a-z0-9.+-]*""")
    private val shortVersion = Regex("""[\s._-]*(?<![a-z0-9])v\d+(?![a-z0-9])""")
    private val nonAlnum = Regex("""[^a-z0-9]+""")
    private val bareV = Regex("""(?i)(?<![a-z0-9])v(\d+)(?![a-z0-9.])""")

    fun isModFile(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in MOD_EXTENSIONS

    /** Stable identity of a mod across versions. */
    fun slotKey(fileName: String): String {
        var s = fileName.substringBeforeLast('.').lowercase(Locale.ROOT)
        s = cachePrefix.replace(s, "")
        s = copySuffix.replace(s, "")
        s = dottedVersion.replace(s, " ")
        s = shortVersion.replace(s, " ")
        s = nonAlnum.replace(s, "")
        return s.ifEmpty { fileName.lowercase(Locale.ROOT) }
    }

    /** Best-effort version from a file name, or null. */
    fun version(fileName: String): String? {
        val bare = fileName.substringBeforeLast('.')
        return VersionDetector.detect(bare) ?: bareV.find(bare)?.groupValues?.get(1)
    }

    /**
     * True when [newName] should replace an installed mod [oldName].
     * - both versions known: only a strictly newer version counts, or the same version re-released after install
     * - otherwise: the file must have been modified after the install time
     */
    fun isUpdate(
        newName: String,
        newModified: Long,
        oldName: String,
        installedAt: Long,
    ): Boolean {
        val nv = version(newName)
        val ov = version(oldName)
        if (nv != null && ov != null) {
            val c = CompatibilityChecker.compare(nv, ov)
            if (c > 0) return true
            if (c < 0) return false
        }
        return newModified > installedAt
    }

    /** Picks the best candidate per slot: highest version, then most recently modified. */
    fun <T> bestPerSlot(items: List<T>, name: (T) -> String, modified: (T) -> Long): Map<String, T> {
        val out = LinkedHashMap<String, T>()
        for (item in items) {
            val key = slotKey(name(item))
            val cur = out[key]
            if (cur == null || better(name(item), modified(item), name(cur), modified(cur))) out[key] = item
        }
        return out
    }

    private fun better(aName: String, aMod: Long, bName: String, bMod: Long): Boolean {
        val av = version(aName)
        val bv = version(bName)
        if (av != null && bv != null) {
            val c = CompatibilityChecker.compare(av, bv)
            if (c != 0) return c > 0
        }
        return aMod > bMod
    }
}
