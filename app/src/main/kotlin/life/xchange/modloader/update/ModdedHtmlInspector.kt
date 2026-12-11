package life.xchange.modloader.update

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.util.Locale

/** Reads the previous modded HTML without loading the whole file into memory. */
object ModdedHtmlInspector {
    data class Result(
        val readable: Boolean,
        val hasModListPassage: Boolean,
        val hasModdedMarker: Boolean,
        val matchedNames: List<String>,
        val missingNames: List<String>,
        val embeddedModNames: List<String>,
    )

    fun inspect(context: Context, uri: Uri, expected: List<SavedMod>): Result {
        val tokens = expected.associate { mod ->
            mod.displayName.substringBeforeLast('.', mod.displayName)
                .trim().lowercase(Locale.ROOT) to mod.displayName
        }.filterKeys { it.length >= 3 }
        val found = linkedSetOf<String>()
        var hasModsPassage = false
        var hasModdedMarker = false
        var tail = ""
        var capturingMods = false
        var captureComplete = false
        val modsBody = StringBuilder()
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return Result(false, false, false, emptyList(), tokens.values.toList(), emptyList())
            BufferedInputStream(input, 64 * 1024).use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    val chunk = String(buffer, 0, count, Charsets.UTF_8).lowercase(Locale.ROOT)
                    val scan = tail + chunk
                    if ("__mods__" in scan) hasModsPassage = true
                    if ("(modded)" in scan) hasModdedMarker = true
                    for ((token, original) in tokens) if (token in scan) found += original

                    if (!captureComplete) {
                        if (!capturingMods) {
                            val marker = scan.indexOf("name=\"__mods__\"")
                            if (marker >= 0) {
                                val bodyStart = scan.indexOf('>', marker)
                                if (bodyStart >= 0) {
                                    capturingMods = true
                                    val body = scan.substring(bodyStart + 1)
                                    val end = body.indexOf("</tw-passagedata>")
                                    if (end >= 0) {
                                        modsBody.append(body.substring(0, end))
                                        captureComplete = true
                                    } else {
                                        modsBody.append(body.take(64 * 1024))
                                    }
                                }
                            }
                        } else {
                            val end = chunk.indexOf("</tw-passagedata>")
                            if (end >= 0) {
                                modsBody.append(chunk.substring(0, end))
                                captureComplete = true
                            } else if (modsBody.length < 64 * 1024) {
                                modsBody.append(chunk.take(64 * 1024 - modsBody.length))
                            }
                        }
                    }
                    tail = scan.takeLast(16 * 1024)
                }
            }
            val embeddedNames = modsBody.toString()
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&#10;", "\n").replace("&#13;", "\r")
                .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
                .distinct().toList()
            return Result(
                readable = true,
                hasModListPassage = hasModsPassage,
                hasModdedMarker = hasModdedMarker,
                matchedNames = found.toList(),
                missingNames = tokens.values.filterNot { it in found },
                embeddedModNames = embeddedNames,
            )
        } catch (_: Throwable) {
            return Result(false, hasModsPassage, hasModdedMarker, found.toList(), tokens.values.filterNot { it in found }, emptyList())
        }
    }
}
