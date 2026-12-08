package life.xchange.modloader.update

import java.io.File

/** One mod remembered in the saved setup. [slot] stays the same across versions of the same mod. */
data class SavedMod(
    val slot: String,
    val displayName: String,
    /** File name inside the app's private mod library (a copy kept so updates only need the changed mod). */
    val libraryFile: String,
    val enabled: Boolean,
    val installedAt: Long,
)

/** Everything needed to rebuild the modded game without picking files again. */
data class SetupProfile(
    val gameUri: String,
    val gameName: String,
    val folderUri: String?,
    val outputUri: String,
    val updatesFolderUri: String?,
    val mods: List<SavedMod>,
    val updatedAt: Long,
)

/** A mod file that should replace (or be added to) the saved setup. */
data class Replacement(
    val slot: String,
    val displayName: String,
    val file: File,
    val isNew: Boolean,
)
