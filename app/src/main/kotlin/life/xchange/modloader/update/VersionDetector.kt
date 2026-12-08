package life.xchange.modloader.update

/** Conservative game/mod version detection. Returns null when no reliable version is present. */
object VersionDetector {
    private val patterns = listOf(
        Regex("""(?i)(?:game|version|ver|v)\s*[:=_ -]?\s*(\d+(?:\.\d+){1,4}(?:[-+][A-Za-z0-9.]+)?)"""),
        Regex("""(?<![A-Za-z0-9])(\d+\.\d+\.\d+(?:[-+][A-Za-z0-9.]+)?)(?![A-Za-z0-9])""")
    )

    fun detect(text: String): String? =
        patterns.firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) }
}
