package moe.yui.football

import java.util.UUID

internal data class FootballFieldSkinRequest(
    val fieldId: FootballFieldId,
    val creatorId: UUID,
    val generation: Long
)

internal class FootballFieldSkinRequests {
    private var generation = 0L
    private val current = linkedMapOf<FootballFieldId, FootballFieldSkinRequest>()

    @Synchronized
    fun claim(fieldId: FootballFieldId, creatorId: UUID): FootballFieldSkinRequest =
        FootballFieldSkinRequest(fieldId, creatorId, ++generation).also { current[fieldId] = it }

    @Synchronized
    fun accepts(request: FootballFieldSkinRequest): Boolean = current[request.fieldId] == request

    @Synchronized
    fun complete(request: FootballFieldSkinRequest): Boolean =
        if (current[request.fieldId] == request) {
            current.remove(request.fieldId)
            true
        } else false

    @Synchronized
    fun <T> withCurrent(request: FootballFieldSkinRequest, action: () -> T): T? =
        if (current[request.fieldId] == request) action() else null

    @Synchronized
    fun invalidate(fieldId: FootballFieldId) {
        generation++
        current.remove(fieldId)
    }

    @Synchronized
    fun clear() {
        generation++
        current.clear()
    }

    @Synchronized
    fun size(): Int = current.size
}
