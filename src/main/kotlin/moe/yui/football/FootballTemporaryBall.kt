package moe.yui.football

import java.util.UUID
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal enum class FootballBallRuntimeKind { FIELD, TEMPORARY }

internal enum class FootballInteractionScope { FIELD, OPEN_WORLD }

internal enum class FootballTechnicalDisposition { RESET, REMOVE }

internal enum class FootballTemporaryBallActivity {
    SHOT,
    BODY_TOUCH,
    STOPPING,
    HOLD,
    HOLD_MOVEMENT,
    RELEASE,
    FAILED_INPUT,
    PASSIVE_OVERLAP,
    PASSIVE_PHYSICS,
    NEARBY,
    STATIC_HOLD
}

internal object FootballTemporaryBallActivityPolicy {
    fun refreshes(activity: FootballTemporaryBallActivity): Boolean = when (activity) {
        FootballTemporaryBallActivity.SHOT,
        FootballTemporaryBallActivity.BODY_TOUCH,
        FootballTemporaryBallActivity.STOPPING,
        FootballTemporaryBallActivity.HOLD,
        FootballTemporaryBallActivity.HOLD_MOVEMENT,
        FootballTemporaryBallActivity.RELEASE -> true

        FootballTemporaryBallActivity.FAILED_INPUT,
        FootballTemporaryBallActivity.PASSIVE_OVERLAP,
        FootballTemporaryBallActivity.PASSIVE_PHYSICS,
        FootballTemporaryBallActivity.NEARBY,
        FootballTemporaryBallActivity.STATIC_HOLD -> false
    }
}

internal object FootballBallRuntimePolicy {
    fun interactionScope(kind: FootballBallRuntimeKind): FootballInteractionScope = when (kind) {
        FootballBallRuntimeKind.FIELD -> FootballInteractionScope.FIELD
        FootballBallRuntimeKind.TEMPORARY -> FootballInteractionScope.OPEN_WORLD
    }

    fun supportsFieldLifecycle(kind: FootballBallRuntimeKind): Boolean = kind == FootballBallRuntimeKind.FIELD

    fun exposesFieldFeedback(kind: FootballBallRuntimeKind): Boolean = kind == FootballBallRuntimeKind.FIELD

    fun technicalDisposition(kind: FootballBallRuntimeKind): FootballTechnicalDisposition = when (kind) {
        FootballBallRuntimeKind.FIELD -> FootballTechnicalDisposition.RESET
        FootballBallRuntimeKind.TEMPORARY -> FootballTechnicalDisposition.REMOVE
    }
}

internal data class FootballTemporaryBallSettings(
    val idleTimeoutTicks: Long = DEFAULT_IDLE_TIMEOUT_TICKS
) {
    companion object {
        const val DEFAULT_IDLE_TIMEOUT_TICKS = 600L
    }
}

internal object FootballTemporaryBallConfigRules {
    const val MIN_IDLE_TIMEOUT_TICKS = 20L
    const val MAX_IDLE_TIMEOUT_TICKS = 72_000L

    fun idleTimeoutTicks(value: Long): Long =
        value.coerceIn(MIN_IDLE_TIMEOUT_TICKS, MAX_IDLE_TIMEOUT_TICKS)
}

internal class FootballTemporaryBallCreatorIndex {
    private val runtimeByCreator = linkedMapOf<UUID, FootballFieldId>()

    fun current(creatorId: UUID): FootballFieldId? = runtimeByCreator[creatorId]

    fun put(creatorId: UUID, runtimeId: FootballFieldId): FootballFieldId? =
        runtimeByCreator.put(creatorId, runtimeId)

    fun remove(creatorId: UUID, runtimeId: FootballFieldId): Boolean =
        runtimeByCreator.remove(creatorId, runtimeId)

    fun clear() = runtimeByCreator.clear()

    fun size(): Int = runtimeByCreator.size
}

internal enum class FootballTemporaryBallCreateResult {
    CREATED,
    REPLACED,
    BLOCKED,
    UNAVAILABLE,
    SUPERSEDED
}

internal data class FootballTemporaryBallCreateClaim(
    val creatorId: UUID,
    val serviceGeneration: Long,
    val requestGeneration: Long,
    val ballRadius: Double = 0.4,
    val idleTimeoutTicks: Long = FootballTemporaryBallSettings.DEFAULT_IDLE_TIMEOUT_TICKS
)

internal enum class FootballTemporaryBallPlacementStatus { CLEAR, BLOCKED, UNAVAILABLE }

internal object FootballTemporaryBallCreatePolicy {
    fun accepts(
        current: FootballTemporaryBallCreateClaim?,
        requested: FootballTemporaryBallCreateClaim,
        serviceGeneration: Long
    ): Boolean = current == requested && requested.serviceGeneration == serviceGeneration

    fun placementStatus(chunkLoaded: Boolean, clear: Boolean?): FootballTemporaryBallPlacementStatus = when {
        !chunkLoaded || clear == null -> FootballTemporaryBallPlacementStatus.UNAVAILABLE
        !clear -> FootballTemporaryBallPlacementStatus.BLOCKED
        else -> FootballTemporaryBallPlacementStatus.CLEAR
    }
}

internal class FootballTemporaryBallCreateClaims {
    private val currentByCreator = linkedMapOf<UUID, FootballTemporaryBallCreateClaim>()
    private val feedbackByCreator = linkedMapOf<UUID, FootballTemporaryBallCreateClaim>()

    fun put(claim: FootballTemporaryBallCreateClaim) {
        feedbackByCreator.remove(claim.creatorId)
        currentByCreator[claim.creatorId] = claim
    }

    fun accepts(claim: FootballTemporaryBallCreateClaim, serviceGeneration: Long): Boolean =
        FootballTemporaryBallCreatePolicy.accepts(currentByCreator[claim.creatorId], claim, serviceGeneration)

    fun cancel(claim: FootballTemporaryBallCreateClaim, serviceGeneration: Long): Boolean {
        if (!accepts(claim, serviceGeneration)) return false
        return currentByCreator.remove(claim.creatorId, claim)
    }

    fun complete(claim: FootballTemporaryBallCreateClaim, serviceGeneration: Long): Boolean {
        if (!accepts(claim, serviceGeneration)) return false
        currentByCreator.remove(claim.creatorId)
        feedbackByCreator[claim.creatorId] = claim
        return true
    }

    fun consumeFeedback(claim: FootballTemporaryBallCreateClaim): Boolean =
        feedbackByCreator.remove(claim.creatorId, claim)

    fun remove(creatorId: UUID) {
        currentByCreator.remove(creatorId)
        feedbackByCreator.remove(creatorId)
    }

    fun clear() {
        currentByCreator.clear()
        feedbackByCreator.clear()
    }

    fun currentSize(): Int = currentByCreator.size
    fun feedbackSize(): Int = feedbackByCreator.size
}

internal data class FootballTemporaryBallIdleState(
    val lastInteractionAtMillis: Long,
    val revision: Long = 0L
)

internal data class FootballTemporaryBallRuntime(
    val creatorId: UUID,
    val idle: FootballTemporaryBallIdleState
)

internal data class FootballTemporaryBallExpiryGuard(
    val runtimeId: FootballFieldId,
    val generation: Long,
    val revision: Long,
    val deadlineMillis: Long
)

internal object FootballTemporaryBallPlacement {
    fun center(
        feet: FootballLocation,
        yaw: Float,
        ballRadius: Double,
        distance: Double = FootballTemporaryBallRules.SPAWN_DISTANCE,
        epsilon: Double = FootballTemporaryBallRules.PLACEMENT_EPSILON
    ): FootballLocation = FootballTemporaryBallRules.placementCenter(feet, yaw, ballRadius, distance, epsilon)
}

internal object FootballTemporaryBallRules {
    const val SPAWN_DISTANCE = 2.0
    const val PLACEMENT_EPSILON = 0.01
    const val MILLIS_PER_TICK = 50L

    fun placementCenter(
        feet: FootballLocation,
        yaw: Float,
        ballRadius: Double,
        distance: Double = SPAWN_DISTANCE,
        epsilon: Double = PLACEMENT_EPSILON
    ): FootballLocation {
        require(feet.isFinite() && yaw.isFinite() && ballRadius.isFinite() && distance.isFinite() && epsilon.isFinite()) {
            "non-finite-temporary-ball-placement"
        }
        require(ballRadius >= 0.0 && distance >= 0.0 && epsilon >= 0.0) { "negative-temporary-ball-placement" }
        val radians = Math.toRadians(yaw.toDouble())
        return feet.copy(
            x = feet.x - sin(radians) * distance,
            y = feet.y + ballRadius + epsilon,
            z = feet.z + cos(radians) * distance
        )
    }

    fun runtimeId(source: UUID): FootballFieldId = FootballFieldId(
        "test_${source.toString().replace("-", "")}"
    )

    fun newRuntimeId(): FootballFieldId = runtimeId(UUID.randomUUID())

    /**
     * Builds a small, validator-compatible field used only as an internal runtime carrier.
     * Open-world eligibility must be decided through [FootballInteractionScope.OPEN_WORLD],
     * never by treating these compact cuboids as the actual interaction boundary.
     */
    fun runtimeField(runtimeId: FootballFieldId, spawn: FootballLocation): FootballField {
        require(spawn.world.isNotBlank() && spawn.isFinite()) { "invalid-temporary-ball-spawn" }
        val blockX = floor(spawn.x).toInt()
        val blockY = floor(spawn.y).toInt()
        val blockZ = floor(spawn.z).toInt()
        val total = FootballCuboid(
            spawn.world,
            blockX - 2,
            blockY - 1,
            blockZ - 2,
            blockX + 2,
            blockY + 3,
            blockZ + 2
        )
        return FootballField(
            id = runtimeId,
            enabled = true,
            totalArea = total,
            playArea = FootballCuboid(
                spawn.world,
                blockX - 1,
                blockY - 1,
                blockZ - 1,
                blockX + 1,
                blockY + 2,
                blockZ + 1
            ),
            redGoal = FootballCuboid(
                spawn.world,
                blockX - 2,
                blockY - 1,
                blockZ,
                blockX - 2,
                blockY,
                blockZ
            ),
            blueGoal = FootballCuboid(
                spawn.world,
                blockX + 2,
                blockY - 1,
                blockZ,
                blockX + 2,
                blockY,
                blockZ
            ),
            ballSpawn = spawn
        )
    }

    fun create(nowMillis: Long): FootballTemporaryBallIdleState =
        FootballTemporaryBallIdleState(nowMillis)

    fun touch(state: FootballTemporaryBallIdleState, nowMillis: Long): FootballTemporaryBallIdleState {
        val elapsed = nowMillis - state.lastInteractionAtMillis
        if (elapsed < 0L) return state
        return FootballTemporaryBallIdleState(nowMillis, nextRevision(state.revision))
    }

    fun touchIfActive(
        state: FootballTemporaryBallIdleState,
        nowMillis: Long,
        settings: FootballTemporaryBallSettings
    ): FootballTemporaryBallIdleState? =
        if (expired(state, nowMillis, settings)) null else touch(state, nowMillis)

    fun timeoutMillis(settings: FootballTemporaryBallSettings): Long {
        val ticks = settings.idleTimeoutTicks.coerceAtLeast(0L)
        return if (ticks > Long.MAX_VALUE / MILLIS_PER_TICK) Long.MAX_VALUE else ticks * MILLIS_PER_TICK
    }

    fun deadlineMillis(state: FootballTemporaryBallIdleState, settings: FootballTemporaryBallSettings): Long =
        state.lastInteractionAtMillis + timeoutMillis(settings)

    fun expired(
        state: FootballTemporaryBallIdleState,
        nowMillis: Long,
        settings: FootballTemporaryBallSettings
    ): Boolean {
        val timeout = timeoutMillis(settings)
        if (timeout == 0L) return true
        val elapsed = nowMillis - state.lastInteractionAtMillis
        return elapsed >= timeout
    }

    fun remainingTicks(
        state: FootballTemporaryBallIdleState,
        nowMillis: Long,
        settings: FootballTemporaryBallSettings
    ): Long {
        val timeout = timeoutMillis(settings)
        val elapsed = nowMillis - state.lastInteractionAtMillis
        val remainingMillis = when {
            timeout == 0L || elapsed >= timeout -> 0L
            elapsed <= 0L -> timeout
            else -> timeout - elapsed
        }
        return remainingMillis / MILLIS_PER_TICK +
            if (remainingMillis % MILLIS_PER_TICK == 0L) 0L else 1L
    }

    fun expiryGuard(
        runtimeId: FootballFieldId,
        generation: Long,
        state: FootballTemporaryBallIdleState,
        settings: FootballTemporaryBallSettings
    ): FootballTemporaryBallExpiryGuard = FootballTemporaryBallExpiryGuard(
        runtimeId,
        generation,
        state.revision,
        deadlineMillis(state, settings)
    )

    fun acceptsExpiry(
        guard: FootballTemporaryBallExpiryGuard,
        currentRuntimeId: FootballFieldId,
        currentGeneration: Long,
        currentState: FootballTemporaryBallIdleState,
        settings: FootballTemporaryBallSettings
    ): Boolean = guard.runtimeId == currentRuntimeId &&
        guard.generation == currentGeneration &&
        guard.revision == currentState.revision &&
        guard.deadlineMillis == deadlineMillis(currentState, settings)

    fun isNear(first: FootballLocation, second: FootballLocation, maxDistance: Double): Boolean {
        if (first.world != second.world || !first.isFinite() || !second.isFinite() ||
            !maxDistance.isFinite() || maxDistance < 0.0
        ) return false
        val dx = first.x - second.x
        val dy = first.y - second.y
        val dz = first.z - second.z
        return dx * dx + dy * dy + dz * dz <= maxDistance * maxDistance
    }

    private fun nextRevision(revision: Long): Long = if (revision == Long.MAX_VALUE) 0L else revision + 1L
}
