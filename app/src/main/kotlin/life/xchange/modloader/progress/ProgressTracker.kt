package life.xchange.modloader.progress

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ProgressSnapshot(val stage: String = "Idle", val completed: Long = 0, val total: Long = 0, val message: String = "") {
    val fraction: Float get() = if (total <= 0) 0f else (completed.toFloat() / total).coerceIn(0f, 1f)
}
class ProgressTracker {
    private val mutable = MutableStateFlow(ProgressSnapshot())
    val state: StateFlow<ProgressSnapshot> = mutable.asStateFlow()
    fun update(stage: String, completed: Long, total: Long, message: String = "") { mutable.value = ProgressSnapshot(stage, completed, total, message) }
    fun finish(message: String = "Complete") { mutable.value = ProgressSnapshot("Complete", 1, 1, message) }
    fun reset() { mutable.value = ProgressSnapshot() }
}
