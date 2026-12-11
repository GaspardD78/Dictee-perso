package top.supergeoff.dictee

import kotlinx.coroutines.CompletableDeferred

/** Type d'une opération GATT : chaque rappel d'Android ne termine que l'opération de son type. */
enum class GattOpKind { MTU, SERVICES, DESCRIPTOR, WRITE }

/**
 * L'unique opération GATT en attente. Android peut rappeler deux fois (un second échange de MTU, par exemple) : un rappel d'un autre type
 * que l'opération en cours, ou sans opération en cours, est ignoré au lieu de la terminer trop tôt.
 */
class GattOps {
    private val lock = Any()
    private var pending: Pair<GattOpKind, CompletableDeferred<Int>>? = null

    /** Ouvre l'attente d'une opération de type [kind] ; la précédente est oubliée. */
    fun begin(kind: GattOpKind): CompletableDeferred<Int> = CompletableDeferred<Int>().also { d ->
        synchronized(lock) { pending = kind to d }
    }

    /** Termine l'opération en cours si elle est de type [kind]. Faux si le rappel est ignoré. */
    fun complete(kind: GattOpKind, status: Int): Boolean {
        val d = synchronized(lock) {
            val current = pending
            if (current == null || current.first != kind) return false
            pending = null
            current.second
        }
        return d.complete(status)
    }

    /** Liaison perdue : l'opération en cours, quel qu'en soit le type, se termine avec -1. */
    fun abort() {
        val d = synchronized(lock) { pending?.second.also { pending = null } }
        d?.complete(-1)
    }

    /** Oublie [operation] (délai dépassé ou démarrage refusé). */
    fun clear(operation: CompletableDeferred<Int>) {
        synchronized(lock) { if (pending?.second === operation) pending = null }
    }
}
