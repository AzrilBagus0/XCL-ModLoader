package life.xchange.modloader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-wide state so the Activity UI can observe a patch job that runs inside [PatchService].
 */
object JobBus {
    data class Snapshot(
        val busy: Boolean = false,
        val status: String = "Idle",
        val lines: List<String> = emptyList(),
        /** 0f..1f when known; -1f means indeterminate. */
        val progress: Float = -1f,
        /** Optional "1234 / 5000" style label. */
        val progressLabel: String = "",
        val clearedModPaths: List<String> = emptyList(),
        val clearTick: Int = 0,
    )

    private val mutable = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = mutable.asStateFlow()

    private val lineBuffer = CopyOnWriteArrayList<String>()
    private const val MAX_LINES = 400

    fun resetForNewJob() {
        lineBuffer.clear()
        mutable.value = Snapshot(busy = true, status = "Starting…", progress = -1f, progressLabel = "")
    }

    fun log(line: String) {
        lineBuffer.add(line)
        while (lineBuffer.size > MAX_LINES) lineBuffer.removeAt(0)
        mutable.update { it.copy(lines = lineBuffer.toList()) }
    }

    fun status(text: String) {
        mutable.update { it.copy(status = text) }
    }

    /**
     * Publish a determinate progress value.
     * @param fraction 0f..1f, or negative to mark indeterminate
     */
    fun progress(fraction: Float, completed: Long = -1, total: Long = -1, status: String? = null) {
        mutable.update { cur ->
            val f = if (fraction < 0f) -1f else fraction.coerceIn(0f, 1f)
            val label = if (completed >= 0 && total > 0) "$completed / $total" else cur.progressLabel
            cur.copy(
                progress = f,
                progressLabel = label,
                status = status ?: cur.status,
                lines = lineBuffer.toList(),
            )
        }
    }

    fun finish(finalStatus: String) {
        mutable.update {
            it.copy(
                busy = false,
                status = finalStatus,
                progress = if (finalStatus == "Complete") 1f else it.progress,
                progressLabel = if (finalStatus == "Complete") "Done" else it.progressLabel,
                lines = lineBuffer.toList(),
            )
        }
    }

    fun notifyModsCleared(paths: List<String>) {
        mutable.update {
            it.copy(
                clearedModPaths = paths,
                clearTick = it.clearTick + 1,
                lines = lineBuffer.toList(),
            )
        }
    }

    fun isBusy(): Boolean = mutable.value.busy
}
