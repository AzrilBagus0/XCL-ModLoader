package life.xchange.modloader.assets

/** Asset path validation shared by installation and backup code. */
object AssetPreserver {
    fun safeRelativePath(raw: String): String? {
        val normalized = raw.replace('\\', '/')
        if (normalized.startsWith('/') || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
        val parts = normalized.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }
}
