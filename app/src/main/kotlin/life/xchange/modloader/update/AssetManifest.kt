package life.xchange.modloader.update

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Records which game-folder files each mod installed.
 * origin: "" = the file did not exist before (safe to delete when stale);
 *         anything else = name of the XCL_Backups snapshot holding the ORIGINAL game file.
 * Plain-text format (no JSON) so it is testable on a plain JVM.
 */
class AssetManifest(val slots: MutableMap<String, MutableMap<String, String>> = linkedMapOf()) {

    fun has(path: String): Boolean = slots.values.any { path in it }

    /** null = path unknown to the manifest. */
    fun originOf(path: String): String? = slots.values.firstNotNullOfOrNull { it[path] }

    fun record(slot: String, path: String, origin: String) {
        slots.getOrPut(slot) { linkedMapOf() }[path] = origin
    }

    fun allPaths(): Set<String> = slots.values.flatMapTo(LinkedHashSet()) { it.keys }

    fun copy(): AssetManifest =
        AssetManifest(slots.mapValuesTo(linkedMapOf()) { LinkedHashMap(it.value) })

    fun serialize(): String = buildString {
        for ((slot, m) in slots) for ((path, origin) in m) {
            append(enc(slot)).append('\t').append(enc(path)).append('\t').append(enc(origin)).append('\n')
        }
    }

    companion object {
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

        fun parse(text: String): AssetManifest {
            val m = AssetManifest()
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                val p = line.split('\t')
                if (p.size != 3) continue
                m.record(dec(p[0]), dec(p[1]), dec(p[2]))
            }
            return m
        }

        /** Files installed before but not by the new set: (path, origin). */
        fun stale(previous: AssetManifest, current: AssetManifest): List<Pair<String, String>> {
            val keep = current.allPaths()
            val seen = HashSet<String>()
            val out = ArrayList<Pair<String, String>>()
            for (m in previous.slots.values) for ((path, origin) in m) {
                if (path !in keep && seen.add(path)) out += path to origin
            }
            return out
        }
    }
}

/**
 * Tracks assets during one install run.
 * rebuild = true  -> [current] starts empty (full rebuild; stale files can be diffed against [previous]).
 * rebuild = false -> [current] starts as a copy of [previous] (normal run adds to what is already installed).
 */
class AssetTracker(val previous: AssetManifest, val rebuild: Boolean) {
    val current: AssetManifest = if (rebuild) AssetManifest() else previous.copy()

    fun knownOrigin(path: String): String? = current.originOf(path) ?: previous.originOf(path)
}
