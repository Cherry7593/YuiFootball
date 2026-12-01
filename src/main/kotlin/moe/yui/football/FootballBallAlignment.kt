package moe.yui.football

import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal data class FootballRenderFrame(
    val fieldId: FootballFieldId,
    val generation: Long,
    val sequence: Long,
    val previousCenter: FootballLocation,
    val center: FootballLocation,
    val pose: FootballBallPose?,
    val responsive: Boolean
)

/**
 * Pure latest-only admission state. The owner performs the actual entity work and
 * calls [complete] once that asynchronous move has settled.
 */
internal class FootballRenderLane<T>(
    private val sequenceOf: (T) -> Long
) {
    private var inFlight: T? = null
    private var pending: T? = null

    @Synchronized
    fun offer(value: T): T? {
        val sequence = sequenceOf(value)
        val newest = maxOf(
            inFlight?.let(sequenceOf) ?: Long.MIN_VALUE,
            pending?.let(sequenceOf) ?: Long.MIN_VALUE
        )
        if (sequence <= newest) return null
        if (inFlight == null) {
            inFlight = value
            return value
        }
        pending = value
        return null
    }

    @Synchronized
    fun complete(sequence: Long): T? {
        if (inFlight?.let(sequenceOf) != sequence) return null
        inFlight = null
        val next = pending
        pending = null
        if (next != null) inFlight = next
        return next
    }

    @Synchronized
    fun clear() {
        inFlight = null
        pending = null
    }

    @Synchronized
    fun snapshot(): Pair<Long?, Long?> =
        inFlight?.let(sequenceOf) to pending?.let(sequenceOf)
}

internal data class FootballAimVector(
    val x: Double,
    val y: Double,
    val z: Double
) {
    fun normalized(): FootballAimVector? {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        val lengthSquared = x * x + y * y + z * z
        if (!lengthSquared.isFinite() || lengthSquared <= EPSILON) return null
        val inverse = 1.0 / sqrt(lengthSquared)
        return FootballAimVector(x * inverse, y * inverse, z * inverse)
    }

    private companion object {
        const val EPSILON = 1.0e-12
    }
}

internal data class FootballAimRequest(
    val world: String,
    val eye: FootballLocation,
    val direction: FootballAimVector,
    val blockDistance: Double? = null
)

internal data class FootballTargetingCandidate(
    val runtimeId: FootballFieldId,
    val generation: Long,
    val hitboxId: UUID,
    val centers: List<FootballLocation>,
    val horizontalRadius: Double,
    val halfHeight: Double
)

internal data class FootballTargetingHit(
    val runtimeId: FootballFieldId,
    val generation: Long,
    val hitboxId: UUID,
    val distance: Double,
    val center: FootballLocation
)

internal object FootballCompensatedTargeting {
    private const val EPSILON = 1.0e-9

    fun nearest(
        aim: FootballAimRequest,
        maximumDistance: Double,
        candidates: Collection<FootballTargetingCandidate>
    ): FootballTargetingHit? {
        if (aim.eye.world != aim.world || !finite(aim.eye)) return null
        val direction = aim.direction.normalized() ?: return null
        if (!maximumDistance.isFinite() || maximumDistance < 0.0) return null
        if (aim.blockDistance != null && (!aim.blockDistance.isFinite() || aim.blockDistance < 0.0)) return null
        val blockLimit = aim.blockDistance
        var best: FootballTargetingHit? = null
        candidates.forEach { candidate ->
            val hit = hit(aim.eye, direction, maximumDistance, blockLimit, candidate) ?: return@forEach
            val current = best
            if (current == null || hit.distance < current.distance - EPSILON ||
                abs(hit.distance - current.distance) <= EPSILON &&
                hit.runtimeId.value < current.runtimeId.value
            ) {
                best = hit
            }
        }
        return best
    }

    private fun hit(
        eye: FootballLocation,
        direction: FootballAimVector,
        maximumDistance: Double,
        blockLimit: Double?,
        candidate: FootballTargetingCandidate
    ): FootballTargetingHit? {
        if (candidate.centers.isEmpty() ||
            !candidate.horizontalRadius.isFinite() || candidate.horizontalRadius <= 0.0 ||
            !candidate.halfHeight.isFinite() || candidate.halfHeight <= 0.0 ||
            candidate.centers.any { it.world != eye.world || !finite(it) }
        ) return null
        val scaleY = candidate.horizontalRadius / candidate.halfHeight
        if (!scaleY.isFinite() || scaleY <= 0.0) return null
        val rayStart = Point(eye.x, eye.y * scaleY, eye.z)
        val rayDirection = Point(
            direction.x,
            direction.y * scaleY,
            direction.z
        )
        val centers = if (candidate.centers.size == 1) {
            listOf(candidate.centers[0] to candidate.centers[0])
        } else {
            candidate.centers.zipWithNext()
        }
        var bestDistance: Double? = null
        var bestCenter: FootballLocation? = null
        centers.forEach { (start, end) ->
            val ballStart = Point(start.x, start.y * scaleY, start.z)
            val ballEnd = Point(end.x, end.y * scaleY, end.z)
            val intersection = rayCapsuleEntry(
                rayStart,
                rayDirection,
                ballStart,
                ballEnd,
                candidate.horizontalRadius
            ) ?: return@forEach
            val distance = intersection.distance
            if (distance > maximumDistance + EPSILON) return@forEach
            if (blockLimit != null && distance >= blockLimit - EPSILON) return@forEach
            if (bestDistance == null || distance < bestDistance!! - EPSILON) {
                bestDistance = distance
                bestCenter = interpolate(start, end, intersection.segmentTime)
            }
        }
        return bestDistance?.let {
            FootballTargetingHit(
                candidate.runtimeId,
                candidate.generation,
                candidate.hitboxId,
                it,
                bestCenter!!
            )
        }
    }

    private data class Point(val x: Double, val y: Double, val z: Double) {
        operator fun plus(other: Point) = Point(x + other.x, y + other.y, z + other.z)
        operator fun minus(other: Point) = Point(x - other.x, y - other.y, z - other.z)
        operator fun times(value: Double) = Point(x * value, y * value, z * value)
        fun dot(other: Point): Double = x * other.x + y * other.y + z * other.z
        fun lengthSquared(): Double = dot(this)
    }

    private data class CapsuleIntersection(
        val distance: Double,
        val segmentTime: Double
    )

    /** Earliest intersection between a finite ray and a capsule around [segmentStart]-[segmentEnd]. */
    private fun rayCapsuleEntry(
        rayStart: Point,
        rayDirection: Point,
        segmentStart: Point,
        segmentEnd: Point,
        radius: Double
    ): CapsuleIntersection? {
        val segment = segmentEnd - segmentStart
        val offset = rayStart - segmentStart
        val segmentLength = segment.lengthSquared()
        val rayLength = rayDirection.lengthSquared()
        if (rayLength <= EPSILON) return null
        if (segmentLength <= EPSILON) {
            return raySphereEntry(rayStart, rayDirection, segmentStart, radius)
                ?.let { CapsuleIntersection(it, 0.0) }
        }

        val segmentRay = segment.dot(rayDirection)
        val segmentOffset = segment.dot(offset)
        val rayOffset = rayDirection.dot(offset)
        val offsetLength = offset.lengthSquared()
        val quadraticA = segmentLength * rayLength - segmentRay * segmentRay
        val quadraticB = segmentLength * rayOffset - segmentOffset * segmentRay
        val quadraticC = segmentLength * offsetLength - segmentOffset * segmentOffset -
            radius * radius * segmentLength
        val discriminant = quadraticB * quadraticB - quadraticA * quadraticC
        if (abs(quadraticA) > EPSILON && discriminant >= -EPSILON) {
            val distance = (-quadraticB - sqrt(max(0.0, discriminant))) / quadraticA
            val projection = segmentOffset + distance * segmentRay
            if (distance >= -EPSILON && projection >= -EPSILON && projection <= segmentLength + EPSILON) {
                return CapsuleIntersection(max(0.0, distance), (projection / segmentLength).coerceIn(0.0, 1.0))
            }
        }

        val startHit = raySphereEntry(rayStart, rayDirection, segmentStart, radius)
            ?.let { CapsuleIntersection(it, 0.0) }
        val endHit = raySphereEntry(rayStart, rayDirection, segmentEnd, radius)
            ?.let { CapsuleIntersection(it, 1.0) }
        return listOfNotNull(startHit, endHit).minByOrNull { it.distance }
    }

    private fun raySphereEntry(
        rayStart: Point,
        rayDirection: Point,
        center: Point,
        radius: Double
    ): Double? {
        val offset = rayStart - center
        val a = rayDirection.lengthSquared()
        val b = rayDirection.dot(offset)
        val c = offset.lengthSquared() - radius * radius
        if (c <= EPSILON) return 0.0
        val discriminant = b * b - a * c
        if (discriminant < -EPSILON) return null
        val distance = (-b - sqrt(max(0.0, discriminant))) / a
        return distance.takeIf { it >= -EPSILON }?.let { max(0.0, it) }
    }

    private fun interpolate(start: FootballLocation, end: FootballLocation, time: Double): FootballLocation {
        val clamped = time.coerceIn(0.0, 1.0)
        return start.copy(
            x = start.x + (end.x - start.x) * clamped,
            y = start.y + (end.y - start.y) * clamped,
            z = start.z + (end.z - start.z) * clamped
        )
    }

    private fun finite(location: FootballLocation): Boolean =
        location.x.isFinite() && location.y.isFinite() && location.z.isFinite()
}

internal enum class FootballClickActionFamily { PASS, HOLD, POWER_SHOT }

internal data class FootballClickClaim(
    val playerId: UUID,
    val runtimeId: FootballFieldId,
    val generation: Long,
    val action: FootballClickActionFamily,
    val playerTick: Int
)

internal class FootballClickClaimState(
    private val retentionTicks: Int = 3
) {
    private val claims = linkedSetOf<FootballClickClaim>()

    fun claim(value: FootballClickClaim): Boolean {
        // ticksLived is local to the player, not a shared server clock.
        claims.removeIf {
            it.playerId == value.playerId && value.playerTick.toLong() - it.playerTick > retentionTicks
        }
        return claims.add(value)
    }

    fun release(value: FootballClickClaim) {
        claims.remove(value)
    }

    fun removePlayer(playerId: UUID) {
        claims.removeIf { it.playerId == playerId }
    }

    fun removeRuntime(runtimeId: FootballFieldId) {
        claims.removeIf { it.runtimeId == runtimeId }
    }

    fun clear() = claims.clear()
}
