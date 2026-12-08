package top.supergeoff.dictee

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update

/** Compte publié avant le démarrage du service et après la sortie de chaque travail. */
internal class ActiveWork {
    private val count = MutableStateFlow(0)
    val value: Int get() = count.value
    val changes: StateFlow<Int> get() = count
    fun begin() { count.update { it + 1 } }
    fun end() { count.update { it - 1 } }

    suspend fun <T> track(block: suspend () -> T): T {
        begin()
        try { return block() } finally { end() }
    }
}

internal suspend fun <T> observeServiceWork(ui: StateFlow<T>, jobs: ActiveWork, onUpdate: (T, Int) -> Unit) {
    combine(ui, jobs.changes) { _, _ -> Unit }.collect { onUpdate(ui.value, jobs.value) }
}
