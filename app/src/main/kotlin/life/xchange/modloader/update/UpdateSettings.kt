package life.xchange.modloader.update

import android.content.Context

class UpdateSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("xcl_update", Context.MODE_PRIVATE)

    /** Start the update by itself when a newer mod file is found in the watched folder. Off by default. */
    var autoApply: Boolean
        get() = prefs.getBoolean("auto_apply", false)
        set(v) { prefs.edit().putBoolean("auto_apply", v).apply() }

    /** Remove (or restore the original of) files that a replaced mod no longer ships. On by default. */
    var removeStale: Boolean
        get() = prefs.getBoolean("remove_stale", true)
        set(v) { prefs.edit().putBoolean("remove_stale", v).apply() }

    /**
     * Faster updates: leave a file alone when this loader already installed it earlier and it has the same size
     * as the new one. Files never installed by this loader are always written (and backed up). On by default.
     */
    var skipUnchanged: Boolean
        get() = prefs.getBoolean("skip_unchanged", true)
        set(v) { prefs.edit().putBoolean("skip_unchanged", v).apply() }

    /** Copy several files at the same time (4 workers). On by default; turn off if the phone gets hot or unstable. */
    var parallelCopy: Boolean
        get() = prefs.getBoolean("parallel_copy", true)
        set(v) { prefs.edit().putBoolean("parallel_copy", v).apply() }

    /** Write straight to the game folder when "All files access" is granted (much faster). On by default. */
    var directAccess: Boolean
        get() = prefs.getBoolean("direct_access", true)
        set(v) { prefs.edit().putBoolean("direct_access", v).apply() }
}
