package life.xchange.modloader.update

/** Reports known compatibility risks without treating unknown metadata as a pass. */
object CompatibilityChecker {
    data class Result(val compatible: Boolean?, val message: String)

    fun check(gameVersion: String?, minVersion: String?, maxVersion: String? = null): Result {
        if (gameVersion.isNullOrBlank()) {
            return Result(null, "Unknown game version; compatibility cannot be verified.")
        }
        if (!minVersion.isNullOrBlank() && compare(gameVersion, minVersion) < 0) {
            return Result(false, "Game $gameVersion is older than mod minimum $minVersion.")
        }
        if (!maxVersion.isNullOrBlank() && compare(gameVersion, maxVersion) > 0) {
            return Result(false, "Game $gameVersion is newer than mod maximum $maxVersion.")
        }
        return Result(true, "No version-range conflict detected for game $gameVersion.")
    }

    fun compare(a: String, b: String): Int {
        val x = Regex("""\d+""").findAll(a).map { it.value.toBigInteger() }.toList()
        val y = Regex("""\d+""").findAll(b).map { it.value.toBigInteger() }.toList()
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { java.math.BigInteger.ZERO }
                .compareTo(y.getOrElse(i) { java.math.BigInteger.ZERO })
            if (c != 0) return c
        }
        return 0
    }
}
