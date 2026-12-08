package life.xchange.modloader.logging

import android.content.ContentResolver
import android.net.Uri

object ReportExporter {
    fun export(resolver: ContentResolver, destination: Uri, report: String) {
        resolver.openOutputStream(destination, "wt")?.bufferedWriter()?.use { it.write(report) } ?: error("Cannot open report destination")
    }
}
