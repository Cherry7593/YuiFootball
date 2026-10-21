package moe.yui.football

import java.io.File

/**
 * Serializes durable field mutations with their ball-runtime reconciliation.
 * Repository snapshots remain lock-free for event readers; only admin control-plane writes use this gate.
 */
internal class FootballFieldMutationCoordinator(
    private val repository: FootballFieldRepository,
    private val onReconcileFailure: (FootballFieldId, Throwable) -> Unit = { _, _ -> },
    private val reconcile: (FootballFieldId, FootballField?) -> Unit
) {
    private val monitor = Any()

    fun <T> serialized(action: () -> T): T = synchronized(monitor) { action() }

    fun create(field: FootballField): Result<FootballField> = commit(field.id) {
        repository.create(field)
    }

    fun update(
        id: FootballFieldId,
        transform: (FootballField) -> FootballField
    ): Result<FootballField> = commit(id) {
        repository.update(id, transform)
    }

    fun archive(id: FootballFieldId): Result<File> = commit(id) {
        repository.archive(id)
    }

    fun disableAndArchive(id: FootballFieldId): Result<File> = serialized {
        val disabled = repository.update(id) { current -> current.copy(enabled = false) }
        if (disabled.isFailure) return@serialized Result.failure(disabled.exceptionOrNull()!!)
        reconcileCurrent(id)

        val archived = repository.archive(id)
        if (archived.isSuccess) reconcileCurrent(id)
        archived
    }

    private fun <T> commit(id: FootballFieldId, operation: () -> Result<T>): Result<T> = serialized {
        val result = operation()
        if (result.isSuccess) reconcileCurrent(id)
        result
    }

    private fun reconcileCurrent(id: FootballFieldId) {
        runCatching { reconcile(id, repository.get(id)) }
            .onFailure { failure -> runCatching { onReconcileFailure(id, failure) } }
    }
}
