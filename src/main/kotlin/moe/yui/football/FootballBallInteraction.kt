package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FootballPlayerSnapshot(
    val playerId: UUID,
    val playerName: String,
    val world: String,
    val previous: FootballLocation,
    val current: FootballLocation,
    val sprinting: Boolean,
    val sneaking: Boolean,
    val gameMode: GameMode,
    val updatedAtMillis: Long
)

internal data class FootballShotRequest(
    val playerId: UUID,
    val playerName: String,
    val world: String,
    val location: FootballLocation,
    val yaw: Float,
    val gameMode: GameMode,
    val requestedAtMillis: Long,
    val action: FootballKickAction = FootballKickAction.POWER_SHOT,
    val hotbarSlot: Int = 0,
    val bounds: FootballBounds = FootballBounds.point(location),
    /** Null is fail-closed for synthetic requests: no delayed ActionBar may be emitted. */
    val feedbackGeneration: FootballKickFeedbackGeneration? = null
)

/** Immutable click-time player bounds. No Bukkit entity is retained across schedulers. */
internal data class FootballBounds(
    val minX: Double,
    val minY: Double,
    val minZ: Double,
    val maxX: Double,
    val maxY: Double,
    val maxZ: Double
) {
    fun nearestDistanceSquared(point: FootballLocation): Double? {
        if (!isValid() || !point.x.isFinite() || !point.y.isFinite() || !point.z.isFinite()) return null
        val dx = axisDistance(point.x, minX, maxX)
        val dy = axisDistance(point.y, minY, maxY)
        val dz = axisDistance(point.z, minZ, maxZ)
        val distance = dx * dx + dy * dy + dz * dz
        return distance.takeIf(Double::isFinite)
    }

    private fun isValid(): Boolean =
        minX.isFinite() && minY.isFinite() && minZ.isFinite() &&
            maxX.isFinite() && maxY.isFinite() && maxZ.isFinite() &&
            minX <= maxX && minY <= maxY && minZ <= maxZ

    private fun axisDistance(value: Double, minimum: Double, maximum: Double): Double = when {
        value < minimum -> minimum - value
        value > maximum -> value - maximum
        else -> 0.0
    }

    companion object {
        fun point(location: FootballLocation): FootballBounds = FootballBounds(
            location.x,
            location.y,
            location.z,
            location.x,
            location.y,
            location.z
        )
    }
}

internal data class FootballAcceptedShot(
    val request: FootballShotRequest,
    val generation: Long,
    val acceptedBallCenter: FootballLocation,
    val hitboxId: UUID
)

internal enum class FootballShotRejectReason {
    BALL_UNAVAILABLE,
    PLAYER_INELIGIBLE,
    OUT_OF_RANGE,
    QUEUE_FULL,
    LIFECYCLE_CHANGED
}

internal data class FootballShotLifecycleStamp(
    val serviceGeneration: Long,
    val fieldId: FootballFieldId,
    val ballGeneration: Long,
    val hitboxId: UUID
)

internal sealed interface FootballShotSubmission {
    data class Accepted(val shot: FootballAcceptedShot) : FootballShotSubmission
    data class Rejected(
        val reason: FootballShotRejectReason,
        val lifecycle: FootballShotLifecycleStamp? = null
    ) : FootballShotSubmission
}

internal object FootballAcceptedShotPolicy {
    fun rejectReason(
        shot: FootballAcceptedShot,
        running: Boolean,
        currentGeneration: Long,
        currentHitboxId: UUID?,
        ownerMatches: Boolean,
        holderPresent: Boolean,
        goalLocked: Boolean
    ): FootballShotRejectReason? = if (
        !running || holderPresent || goalLocked || shot.generation != currentGeneration ||
        shot.hitboxId != currentHitboxId || !ownerMatches
    ) {
        FootballShotRejectReason.LIFECYCLE_CHANGED
    } else {
        null
    }
}

internal data class FootballHoldRequest(
    val playerId: UUID,
    val playerName: String,
    val world: String,
    val location: FootballLocation,
    val yaw: Float,
    val gameMode: GameMode,
    val mainHandMaterial: Material = Material.AIR,
    val acceptedBallCenter: FootballLocation? = null
)

internal enum class FootballReleaseAction { THROW, PLACE }

internal data class FootballReleaseRequest(
    val playerId: UUID,
    val world: String,
    val yaw: Float,
    val gameMode: GameMode,
    val hotbarSlot: Int = 0,
    val action: FootballReleaseAction = FootballReleaseAction.THROW
)

internal object FootballReleasePolicy {
    fun velocity(request: FootballReleaseRequest, settings: FootballBallSettings): Vector = when (request.action) {
        FootballReleaseAction.THROW -> FootballBallPhysics.addShot(
            Vector(),
            request.yaw,
            settings,
            FootballKickAction.POWER_SHOT,
            request.hotbarSlot
        )
        FootballReleaseAction.PLACE -> Vector()
    }

    fun touchKind(action: FootballReleaseAction): FootballTouchKind = when (action) {
        FootballReleaseAction.THROW -> FootballTouchKind.SHOT
        FootballReleaseAction.PLACE -> FootballTouchKind.HOLD
    }

    fun playsKickSound(action: FootballReleaseAction): Boolean = action == FootballReleaseAction.THROW
}

internal data class FootballBallHolder(
    val playerId: UUID,
    val playerName: String,
    val generation: Long,
    val token: Long
)

internal data class FootballHoldLease(
    val fieldId: FootballFieldId,
    val generation: Long,
    val token: Long,
    val playerId: UUID
)

internal enum class FootballHoldRejectReason {
    HOLDING_DISABLED,
    REQUIRED_ITEM_MISMATCH,
    PLAYER_INELIGIBLE,
    OUT_OF_RANGE,
    BALL_ALREADY_HELD,
    PLAYER_ALREADY_HOLDING,
    GOAL_LOCKED,
    BALL_UNAVAILABLE,
    TASK_UNAVAILABLE,
    DEDUPLICATED
}

internal sealed interface FootballHoldAttempt {
    data class Held(val lease: FootballHoldLease) : FootballHoldAttempt
    data class Rejected(val reason: FootballHoldRejectReason) : FootballHoldAttempt
}

internal object FootballHoldFeedback {
    fun messageKey(reason: FootballHoldRejectReason): String = when (reason) {
        FootballHoldRejectReason.OUT_OF_RANGE -> "ball_holding_too_far"
        FootballHoldRejectReason.BALL_ALREADY_HELD -> "ball_holding_occupied"
        FootballHoldRejectReason.PLAYER_ALREADY_HOLDING -> "ball_holding_already_holding"
        else -> "ball_holding_unavailable"
    }
}

internal data class FootballPlayerCollisionResult(
    val state: FootballMotionState,
    val contacts: Set<UUID>,
    val touches: List<FootballTouchCandidate>,
    val impact: FootballPlayerImpact? = null,
    val acceptedSegments: List<FootballMotionSegment> = emptyList(),
    val remainingTime: Double = 0.0
)

internal data class FootballPlayerImpact(
    val snapshot: FootballPlayerSnapshot,
    val time: Double,
    val contactState: FootballMotionState,
    val playerPosition: FootballLocation,
    val normal: Vector,
    val previousContact: Boolean
)

internal object FootballBallInteraction {
    private const val EPSILON = 1.0e-9
    private const val CONTACT_EPSILON = 1.0e-4
    private const val CONTACT_RELEASE_MARGIN = 0.05

    private data class TimeInterval(val enter: Double, val exit: Double)

    private data class SweepCandidate(
        val snapshot: FootballPlayerSnapshot,
        val time: Double,
        val position: FootballLocation,
        val playerPosition: FootballLocation,
        val normal: Vector,
        val segmentIndex: Int,
        val velocity: Vector?
    )

    fun eligible(
        field: FootballField,
        location: FootballLocation,
        gameMode: GameMode,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): Boolean {
        if (gameMode == GameMode.SPECTATOR || location.world != field.totalArea.world) return false
        if (scope == FootballInteractionScope.OPEN_WORLD) return true
        return if (allowTotalArea) field.totalArea.contains(location)
        else field.playArea.contains(location) || field.redGoal.contains(location) || field.blueGoal.contains(location)
    }

    fun resolvePlayers(
        state: FootballMotionState,
        field: FootballField,
        snapshots: Collection<FootballPlayerSnapshot>,
        previousContacts: Set<UUID>,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballPlayerCollisionResult {
        val segment = FootballMotionSegment(
            state.position,
            FootballBallPhysics.move(state.position, state.velocity),
            0.0,
            1.0
        )
        return resolveTrace(
            state.copy(sleeping = false),
            field,
            listOf(segment),
            snapshots,
            previousContacts,
            settings,
            allowTotalArea,
            scope
        )
    }

    fun resolveTrace(
        preparedState: FootballMotionState,
        field: FootballField,
        segments: List<FootballMotionSegment>,
        snapshots: Collection<FootballPlayerSnapshot>,
        previousContacts: Set<UUID>,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballPlayerCollisionResult {
        val eligibleSnapshots = snapshots.filter {
            it.gameMode != GameMode.SPECTATOR && it.current.world == preparedState.position.world
        }
        val contactSnapshots = eligibleSnapshots.filter {
            eligible(field, it.current, it.gameMode, allowTotalArea, scope)
        }
        val candidate = earliestCandidate(segments, eligibleSnapshots, field, settings, allowTotalArea, scope)
        if (candidate == null) {
            return FootballPlayerCollisionResult(
                preparedState,
                contactsAt(preparedState.position, contactSnapshots, previousContacts, settings),
                emptyList(),
                acceptedSegments = segments
            )
        }

        val movement = horizontalMovement(candidate.snapshot)
        val contactState = preparedState.copy(
            position = candidate.position,
            velocity = candidate.velocity?.clone() ?: preparedState.velocity.clone(),
            sleeping = false
        )
        val beforeVelocity = contactState.velocity.clone()
        val previousContact = candidate.snapshot.playerId in previousContacts
        val response = respond(contactState, candidate, movement, previousContact, settings)
        val influence = horizontalDifference(beforeVelocity, response.velocity)
        val touches = if (influence > EPSILON) {
            listOf(FootballTouchCandidate(candidate.snapshot.playerId, candidate.snapshot.playerName, influence))
        } else emptyList()
        val acceptedSegments = ArrayList<FootballMotionSegment>(candidate.segmentIndex + 1)
        segments.forEachIndexed { index, segment ->
            when {
                index < candidate.segmentIndex -> acceptedSegments += segment
                index == candidate.segmentIndex -> acceptedSegments += segment.clippedAt(candidate.time)
            }
        }
        val contactSeed = previousContacts + candidate.snapshot.playerId
        return FootballPlayerCollisionResult(
            response,
            contactsAt(response.position, contactSnapshots, contactSeed, settings),
            touches,
            FootballPlayerImpact(
                candidate.snapshot,
                candidate.time,
                contactState,
                candidate.playerPosition,
                candidate.normal.clone(),
                previousContact
            ),
            acceptedSegments,
            (1.0 - candidate.time).coerceIn(0.0, 1.0)
        )
    }

    fun overlaps(ball: FootballLocation, player: FootballLocation, settings: FootballBallSettings): Boolean {
        return overlaps(ball, player, settings, 0.0)
    }

    fun sweptOverlaps(
        ballStart: FootballLocation,
        ballEnd: FootballLocation,
        snapshot: FootballPlayerSnapshot,
        settings: FootballBallSettings
    ): Boolean {
        if (ballStart.world != ballEnd.world || ballStart.world != snapshot.current.world) return false
        return sweep(
            FootballMotionSegment(ballStart, ballEnd, 0.0, 1.0),
            snapshot,
            settings,
            0
        ) != null
    }

    fun sweptEligibleOverlaps(
        field: FootballField,
        ballStart: FootballLocation,
        ballEnd: FootballLocation,
        snapshot: FootballPlayerSnapshot,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): Boolean {
        if (ballStart.world != ballEnd.world || ballStart.world != snapshot.current.world) return false
        val candidate = sweep(
            FootballMotionSegment(ballStart, ballEnd, 0.0, 1.0),
            snapshot,
            settings,
            0
        ) ?: return false
        return eligible(field, candidate.playerPosition, snapshot.gameMode, allowTotalArea, scope)
    }

    fun contactsAt(
        ball: FootballLocation,
        snapshots: Collection<FootballPlayerSnapshot>,
        previousContacts: Set<UUID>,
        settings: FootballBallSettings
    ): Set<UUID> = snapshots.asSequence()
        .filter { it.current.world == ball.world }
        .filter {
            overlaps(
                ball,
                it.current,
                settings,
                if (it.playerId in previousContacts) CONTACT_RELEASE_MARGIN else 0.0
            )
        }
        .mapTo(linkedSetOf()) { it.playerId }

    private fun overlaps(
        ball: FootballLocation,
        player: FootballLocation,
        settings: FootballBallSettings,
        margin: Double
    ): Boolean {
        val dx = ball.x - player.x; val dz = ball.z - player.z
        val distance = settings.radius + settings.movement.playerRadius + margin
        val vertical = ball.y + settings.radius + margin >= player.y &&
            ball.y - settings.radius - margin <= player.y + settings.movement.playerHeight
        return vertical && dx * dx + dz * dz <= distance * distance
    }

    private fun earliestCandidate(
        segments: List<FootballMotionSegment>,
        snapshots: Collection<FootballPlayerSnapshot>,
        field: FootballField,
        settings: FootballBallSettings,
        allowTotalArea: Boolean,
        scope: FootballInteractionScope
    ): SweepCandidate? {
        var earliest: SweepCandidate? = null
        segments.forEachIndexed { index, segment ->
            snapshots.forEach { snapshot ->
                if (!broadPhase(segment, snapshot, settings)) return@forEach
                val candidate = sweep(segment, snapshot, settings, index) ?: return@forEach
                if (!eligible(field, candidate.playerPosition, snapshot.gameMode, allowTotalArea, scope)) return@forEach
                val current = earliest
                if (current == null || candidate.time < current.time - EPSILON ||
                    abs(candidate.time - current.time) <= EPSILON &&
                    candidate.snapshot.playerId.toString() < current.snapshot.playerId.toString()
                ) earliest = candidate
            }
        }
        return earliest
    }

    private fun broadPhase(
        segment: FootballMotionSegment,
        snapshot: FootballPlayerSnapshot,
        settings: FootballBallSettings
    ): Boolean {
        val playerStart = interpolate(snapshot.previous, snapshot.current, segment.startTime)
        val playerEnd = interpolate(snapshot.previous, snapshot.current, segment.endTime)
        val horizontalReach = settings.radius + settings.movement.playerRadius
        if (max(segment.start.x, segment.end.x) + horizontalReach < min(playerStart.x, playerEnd.x) ||
            min(segment.start.x, segment.end.x) - horizontalReach > max(playerStart.x, playerEnd.x) ||
            max(segment.start.z, segment.end.z) + horizontalReach < min(playerStart.z, playerEnd.z) ||
            min(segment.start.z, segment.end.z) - horizontalReach > max(playerStart.z, playerEnd.z)
        ) return false
        val ballMinY = min(segment.start.y, segment.end.y) - settings.radius
        val ballMaxY = max(segment.start.y, segment.end.y) + settings.radius
        val playerMinY = min(playerStart.y, playerEnd.y)
        val playerMaxY = max(playerStart.y, playerEnd.y) + settings.movement.playerHeight
        return ballMaxY >= playerMinY && ballMinY <= playerMaxY
    }

    private fun sweep(
        segment: FootballMotionSegment,
        snapshot: FootballPlayerSnapshot,
        settings: FootballBallSettings,
        segmentIndex: Int
    ): SweepCandidate? {
        val playerStart = interpolate(snapshot.previous, snapshot.current, segment.startTime)
        val playerEnd = interpolate(snapshot.previous, snapshot.current, segment.endTime)
        val startX = segment.start.x - playerStart.x
        val startZ = segment.start.z - playerStart.z
        val deltaX = (segment.end.x - segment.start.x) - (playerEnd.x - playerStart.x)
        val deltaZ = (segment.end.z - segment.start.z) - (playerEnd.z - playerStart.z)
        val radius = settings.radius + settings.movement.playerRadius
        val horizontal = horizontalInterval(startX, startZ, deltaX, deltaZ, radius) ?: return null
        val startY = segment.start.y - playerStart.y
        val deltaY = (segment.end.y - segment.start.y) - (playerEnd.y - playerStart.y)
        val vertical = linearInterval(startY, deltaY, -settings.radius, settings.movement.playerHeight + settings.radius)
            ?: return null
        val enter = max(horizontal.enter, vertical.enter).coerceAtLeast(0.0)
        val exit = min(horizontal.exit, vertical.exit).coerceAtMost(1.0)
        if (enter > exit + EPSILON) return null
        val time = segment.startTime + (segment.endTime - segment.startTime) * enter
        val ball = segment.positionAt(time)
        val player = interpolate(snapshot.previous, snapshot.current, time)
        val normal = collisionNormal(ball, player, deltaX, deltaZ, snapshot)
        return SweepCandidate(snapshot, time, ball, player, normal, segmentIndex, segment.velocity?.clone())
    }

    private fun horizontalInterval(
        startX: Double,
        startZ: Double,
        deltaX: Double,
        deltaZ: Double,
        radius: Double
    ): TimeInterval? {
        val a = deltaX * deltaX + deltaZ * deltaZ
        val c = startX * startX + startZ * startZ - radius * radius
        if (a <= EPSILON) return if (c <= EPSILON) TimeInterval(0.0, 1.0) else null
        val b = 2.0 * (startX * deltaX + startZ * deltaZ)
        val discriminant = b * b - 4.0 * a * c
        if (discriminant < -EPSILON) return null
        val root = sqrt(discriminant.coerceAtLeast(0.0))
        val first = (-b - root) / (2.0 * a)
        val second = (-b + root) / (2.0 * a)
        val enter = min(first, second).coerceAtLeast(0.0)
        val exit = max(first, second).coerceAtMost(1.0)
        return if (enter <= exit + EPSILON) TimeInterval(enter, exit) else null
    }

    private fun linearInterval(start: Double, delta: Double, minimum: Double, maximum: Double): TimeInterval? {
        if (abs(delta) <= EPSILON) {
            return if (start in minimum - EPSILON..maximum + EPSILON) TimeInterval(0.0, 1.0) else null
        }
        val first = (minimum - start) / delta
        val second = (maximum - start) / delta
        val enter = min(first, second).coerceAtLeast(0.0)
        val exit = max(first, second).coerceAtMost(1.0)
        return if (enter <= exit + EPSILON) TimeInterval(enter, exit) else null
    }

    private fun collisionNormal(
        ball: FootballLocation,
        player: FootballLocation,
        relativeDeltaX: Double,
        relativeDeltaZ: Double,
        snapshot: FootballPlayerSnapshot
    ): Vector {
        var normal = Vector(ball.x - player.x, 0.0, ball.z - player.z)
        if (normal.lengthSquared() <= EPSILON) {
            normal = Vector(-relativeDeltaX, 0.0, -relativeDeltaZ)
        }
        if (normal.lengthSquared() <= EPSILON) {
            normal = horizontalMovement(snapshot)
        }
        if (normal.lengthSquared() <= EPSILON) return Vector(1.0, 0.0, 0.0)
        return normal.normalize()
    }

    private fun respond(
        contactState: FootballMotionState,
        candidate: SweepCandidate,
        movement: Vector,
        previousContact: Boolean,
        settings: FootballBallSettings
    ): FootballMotionState {
        val player = candidate.playerPosition
        val dx = contactState.position.x - player.x
        val dz = contactState.position.z - player.z
        val distance = sqrt(dx * dx + dz * dz)
        val penetration = (settings.radius + settings.movement.playerRadius - distance).coerceAtLeast(0.0)
        val correction = if (candidate.time <= EPSILON) {
            min(penetration + CONTACT_EPSILON, settings.physics.maxStepDistance)
        } else CONTACT_EPSILON
        val position = contactState.position.copy(
            x = contactState.position.x + candidate.normal.x * correction,
            z = contactState.position.z + candidate.normal.z * correction
        )
        var velocity = contactState.velocity.clone()
        if (previousContact) {
            velocity = blendHorizontal(velocity, movement, settings.movement)
        } else {
            if (velocity.dot(candidate.normal) < 0.0) {
                velocity = FootballBallPhysics.reflect(velocity, candidate.normal, settings.physics)
            }
            if (movement.lengthSquared() > EPSILON) {
                val amount = if (candidate.snapshot.sprinting) {
                    settings.movement.sprintImpulse
                } else settings.movement.walkImpulse
                velocity.add(movement.clone().normalize().multiply(amount))
            }
        }
        return contactState.copy(
            position = position,
            velocity = FootballBallPhysics.clamp(velocity, settings.physics),
            sleeping = false
        )
    }

    private fun blendHorizontal(
        velocity: Vector,
        movement: Vector,
        settings: FootballMovementSettings
    ): Vector {
        val targetX = movement.x * settings.controlSpeedMultiplier
        val targetZ = movement.z * settings.controlSpeedMultiplier
        var deltaX = targetX - velocity.x
        var deltaZ = targetZ - velocity.z
        val difference = sqrt(deltaX * deltaX + deltaZ * deltaZ)
        val maximum = settings.controlMaxSpeedChange
        if (difference > maximum && difference > EPSILON) {
            val scale = maximum / difference
            deltaX *= scale
            deltaZ *= scale
        }
        return velocity.clone().apply {
            x += deltaX
            z += deltaZ
        }
    }

    private fun horizontalMovement(snapshot: FootballPlayerSnapshot): Vector = Vector(
        snapshot.current.x - snapshot.previous.x,
        0.0,
        snapshot.current.z - snapshot.previous.z
    )

    private fun interpolate(start: FootballLocation, end: FootballLocation, time: Double): FootballLocation =
        FootballLocation(
            start.world,
            start.x + (end.x - start.x) * time.coerceIn(0.0, 1.0),
            start.y + (end.y - start.y) * time.coerceIn(0.0, 1.0),
            start.z + (end.z - start.z) * time.coerceIn(0.0, 1.0)
        )

    internal fun shotAllowed(
        field: FootballField,
        ball: FootballLocation,
        request: FootballShotRequest,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): Boolean = shotRejectReason(field, ball, request, settings, allowTotalArea, scope) == null

    internal fun acceptShot(
        field: FootballField,
        ball: FootballLocation,
        request: FootballShotRequest,
        settings: FootballBallSettings,
        generation: Long,
        hitboxId: UUID,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballShotSubmission {
        val rejection = shotRejectReason(field, ball, request, settings, allowTotalArea, scope)
        return if (rejection == null) {
            FootballShotSubmission.Accepted(FootballAcceptedShot(request, generation, ball, hitboxId))
        } else {
            FootballShotSubmission.Rejected(rejection)
        }
    }

    internal fun shotRejectReason(
        field: FootballField,
        ball: FootballLocation,
        request: FootballShotRequest,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballShotRejectReason? {
        if (!eligible(field, request.location, request.gameMode, allowTotalArea, scope) || request.world != ball.world) {
            return FootballShotRejectReason.PLAYER_INELIGIBLE
        }
        val distanceSquared = request.bounds.nearestDistanceSquared(ball)
            ?: return FootballShotRejectReason.OUT_OF_RANGE
        val range = settings.shoot.range
        if (!range.isFinite() || range < 0.0 || distanceSquared > range * range + EPSILON) {
            return FootballShotRejectReason.OUT_OF_RANGE
        }
        return null
    }

    private fun horizontalDifference(first: Vector, second: Vector): Double {
        val dx = second.x - first.x
        val dz = second.z - first.z
        return kotlin.math.sqrt(dx * dx + dz * dz)
    }
}

internal object FootballShotCooldown {
    fun allowed(now: Long, globalUntil: Long, playerUntil: Long): Boolean = now >= globalUntil && now >= playerUntil
    fun expiresAt(now: Long, ticks: Long): Long = now + ticks.coerceAtLeast(0L) * 50L
    fun pruneExpired(cooldowns: MutableMap<UUID, Long>, now: Long) {
        cooldowns.entries.removeIf { it.value <= now }
    }
}

internal data class FootballTrackedPlayerSnapshot(
    val snapshot: FootballPlayerSnapshot,
    val continuity: Long
)

internal data class FootballPlayerMovementCursor(
    val position: FootballLocation,
    val continuity: Long
)

/**
 * Keeps player movement pending independently for every ball runtime. A shared
 * snapshot may be read by many balls, but advancing one cursor cannot consume
 * the movement for another ball running in the same or a different region.
 */
internal object FootballPlayerSnapshotTimeline {
    fun updateMovement(
        current: FootballTrackedPlayerSnapshot?,
        update: FootballPlayerSnapshot,
        nextContinuity: () -> Long
    ): FootballTrackedPlayerSnapshot {
        if (current == null) return FootballTrackedPlayerSnapshot(update, nextContinuity())
        val continuous = current.snapshot.world == update.world && current.snapshot.current == update.previous
        if (!continuous) return FootballTrackedPlayerSnapshot(update, nextContinuity())
        val snapshot = if (update.previous == update.current) {
            current.snapshot.copy(
                playerName = update.playerName,
                sprinting = update.sprinting,
                sneaking = update.sneaking,
                gameMode = update.gameMode,
                updatedAtMillis = update.updatedAtMillis
            )
        } else update.copy(previous = current.snapshot.previous)
        return FootballTrackedPlayerSnapshot(snapshot, current.continuity)
    }

    fun updateSneaking(
        current: FootballTrackedPlayerSnapshot?,
        update: FootballPlayerSnapshot,
        nextContinuity: () -> Long
    ): FootballTrackedPlayerSnapshot {
        if (current == null || current.snapshot.world != update.world) {
            return FootballTrackedPlayerSnapshot(update, nextContinuity())
        }
        return current.copy(snapshot = current.snapshot.copy(
            playerName = update.playerName,
            sneaking = update.sneaking,
            gameMode = update.gameMode,
            updatedAtMillis = update.updatedAtMillis
        ))
    }

    fun forRuntime(
        tracked: FootballTrackedPlayerSnapshot,
        cursor: FootballPlayerMovementCursor?
    ): FootballPlayerSnapshot {
        val previous = cursor?.takeIf {
            it.continuity == tracked.continuity && it.position.world == tracked.snapshot.world
        }?.position ?: tracked.snapshot.previous
        return tracked.snapshot.copy(previous = previous)
    }

    fun baseline(snapshots: Collection<FootballTrackedPlayerSnapshot>): Map<UUID, FootballPlayerMovementCursor> =
        snapshots.associate { tracked ->
            tracked.snapshot.playerId to FootballPlayerMovementCursor(tracked.snapshot.current, tracked.continuity)
        }

    fun advance(
        current: Map<UUID, FootballPlayerMovementCursor>,
        snapshots: Collection<FootballTrackedPlayerSnapshot>,
        activePlayerIds: Set<UUID> = snapshots.mapTo(linkedSetOf()) { it.snapshot.playerId }
    ): Map<UUID, FootballPlayerMovementCursor> = current.filterKeys(activePlayerIds::contains).toMutableMap().apply {
        snapshots.forEach { tracked ->
            put(
                tracked.snapshot.playerId,
                FootballPlayerMovementCursor(tracked.snapshot.current, tracked.continuity)
            )
        }
    }
}

internal object FootballBallHolding {
    fun rejectReason(
        field: FootballField,
        ball: FootballLocation,
        request: FootballHoldRequest,
        settings: FootballBallSettings,
        holder: FootballBallHolder?,
        goal: FootballGoalLock?,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballHoldRejectReason? {
        if (!settings.holding.enabled) return FootballHoldRejectReason.HOLDING_DISABLED
        if (holder != null) return FootballHoldRejectReason.BALL_ALREADY_HELD
        if (goal != null) return FootballHoldRejectReason.GOAL_LOCKED
        if (settings.shoot.splitControlsEnabled && request.mainHandMaterial != settings.holding.requiredItem) {
            return FootballHoldRejectReason.REQUIRED_ITEM_MISMATCH
        }
        if (request.world != ball.world ||
            !FootballBallInteraction.eligible(field, request.location, request.gameMode, allowTotalArea, scope)
        ) return FootballHoldRejectReason.PLAYER_INELIGIBLE
        if (!withinRange(ball, request.location, settings)) return FootballHoldRejectReason.OUT_OF_RANGE
        return null
    }

    fun canCatch(
        field: FootballField,
        ball: FootballLocation,
        request: FootballHoldRequest,
        settings: FootballBallSettings,
        holder: FootballBallHolder?,
        goal: FootballGoalLock?,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): Boolean = rejectReason(field, ball, request, settings, holder, goal, allowTotalArea, scope) == null

    fun withinRange(ball: FootballLocation, player: FootballLocation, settings: FootballBallSettings): Boolean {
        if (ball.world != player.world) return false
        val dx = ball.x - player.x
        val dz = ball.z - player.z
        val horizontalGap = max(0.0, sqrt(dx * dx + dz * dz) - settings.movement.playerRadius)
        val verticalGap = when {
            ball.y < player.y -> player.y - ball.y
            ball.y > player.y + settings.movement.playerHeight -> ball.y - player.y - settings.movement.playerHeight
            else -> 0.0
        }
        val range = settings.holding.range
        return horizontalGap * horizontalGap + verticalGap * verticalGap <= range * range + 1.0e-9
    }

    fun center(player: FootballLocation, yaw: Float, settings: FootballHoldingSettings): FootballLocation {
        val radians = Math.toRadians(yaw.toDouble())
        return player.copy(
            x = player.x - sin(radians) * settings.forwardOffset,
            y = player.y + settings.heightOffset,
            z = player.z + cos(radians) * settings.forwardOffset
        )
    }

    fun accepts(currentGeneration: Long, holder: FootballBallHolder?, lease: FootballHoldLease): Boolean =
        currentGeneration == lease.generation && holder?.generation == lease.generation &&
            holder.token == lease.token && holder.playerId == lease.playerId

    fun releaseClear(center: FootballLocation, radius: Double, boxes: Collection<BoundingBox>): Boolean =
        boxes.none { FootballBallPhysics.sphereBoxCollision(center, radius, it) != null }
}
