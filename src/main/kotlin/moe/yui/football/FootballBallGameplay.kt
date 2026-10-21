package moe.yui.football

import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs

internal enum class FootballScoringSide { RED, BLUE }

internal enum class FootballRecoveryReason(val messageKey: String, val showsTitle: Boolean = false) {
    OUT_OF_PLAY("ball_recovery_out", showsTitle = true),
    STILL("ball_recovery_still"),
    STUCK("ball_recovery_stuck")
}

internal enum class FootballRecoveryDecision { NONE, FORMAL_OUT, TOTAL_AREA_SAFETY }

internal enum class FootballTouchKind { BODY, SHOT, HOLD, STOPPING }

internal data class FootballController(
    val playerId: UUID,
    val playerName: String,
    val kind: FootballTouchKind
)

internal data class FootballTouchCandidate(
    val playerId: UUID,
    val playerName: String,
    val horizontalInfluence: Double
)

internal data class FootballGoalLock(
    val scoringSide: FootballScoringSide,
    val scorer: FootballController?,
    val position: FootballLocation,
    val token: Long
)

internal data class FootballGoalEntry(
    val scoringSide: FootballScoringSide,
    val segmentIndex: Int,
    val time: Double,
    val position: FootballLocation
)

internal data class FootballBallFeedbackView(
    val field: FootballField,
    val status: FootballBallStatus,
    val controller: FootballController?,
    val goal: FootballGoalLock?
)

internal data class FootballProgressState(val anchor: FootballLocation, val stuckTicks: Int = 0)

internal object FootballTouchAttribution {
    fun chooseBody(candidates: Collection<FootballTouchCandidate>): FootballTouchCandidate? =
        candidates.sortedWith(
            compareByDescending<FootballTouchCandidate> { it.horizontalInfluence }
                .thenBy { it.playerId.toString() }
        ).firstOrNull()
}

internal object FootballGoalDetector {
    fun detect(field: FootballField, previous: FootballLocation, current: FootballLocation): FootballScoringSide? {
        return detect(
            field,
            listOf(FootballMotionSegment(previous, current, 0.0, 1.0))
        )
    }

    fun detect(field: FootballField, segments: Iterable<FootballMotionSegment>): FootballScoringSide? =
        firstEntry(field, segments)?.scoringSide

    fun firstEntry(field: FootballField, segments: Iterable<FootballMotionSegment>): FootballGoalEntry? {
        segments.forEachIndexed { segmentIndex, segment ->
            val redTime = intersectionTime(field.redGoal, segment.start, segment.end)
            val blueTime = intersectionTime(field.blueGoal, segment.start, segment.end)
            val entry = when {
                redTime == null && blueTime == null -> return@forEachIndexed
                redTime != null && (blueTime == null || redTime <= blueTime) ->
                    FootballScoringSide.BLUE to redTime
                else -> FootballScoringSide.RED to requireNotNull(blueTime)
            }
            val time = segment.startTime + (segment.endTime - segment.startTime) * entry.second
            return FootballGoalEntry(entry.first, segmentIndex, time, segment.positionAt(time))
        }
        return null
    }

    fun throughEntry(
        segments: List<FootballMotionSegment>,
        entry: FootballGoalEntry
    ): List<FootballMotionSegment> = buildList {
        segments.forEachIndexed { index, segment ->
            when {
                index < entry.segmentIndex -> add(segment)
                index == entry.segmentIndex -> add(segment.clippedAt(entry.time))
            }
        }
    }

    fun intersects(cuboid: FootballCuboid, start: FootballLocation, end: FootballLocation): Boolean =
        intersectionTime(cuboid, start, end) != null

    private fun intersectionTime(
        cuboid: FootballCuboid,
        start: FootballLocation,
        end: FootballLocation
    ): Double? {
        if (start.world != cuboid.world || end.world != cuboid.world) return null
        if (!start.isFinite() || !end.isFinite()) return null
        if (cuboid.contains(start)) return 0.0
        var minTime = 0.0
        var maxTime = 1.0
        val starts = doubleArrayOf(start.x, start.y, start.z)
        val deltas = doubleArrayOf(end.x - start.x, end.y - start.y, end.z - start.z)
        val mins = doubleArrayOf(cuboid.minX.toDouble(), cuboid.minY.toDouble(), cuboid.minZ.toDouble())
        val maxs = doubleArrayOf(cuboid.maxX + 1.0, cuboid.maxY + 1.0, cuboid.maxZ + 1.0)
        for (axis in 0..2) {
            if (abs(deltas[axis]) < 1.0e-12) {
                if (starts[axis] < mins[axis] || starts[axis] > maxs[axis]) return null
                continue
            }
            var enter = (mins[axis] - starts[axis]) / deltas[axis]
            var exit = (maxs[axis] - starts[axis]) / deltas[axis]
            if (enter > exit) enter = exit.also { exit = enter }
            minTime = maxOf(minTime, enter)
            maxTime = minOf(maxTime, exit)
            if (minTime > maxTime) return null
        }
        return minTime.takeIf { maxTime >= 0.0 && it <= 1.0 }
    }
}

internal object FootballGoalAttribution {
    private const val EPSILON = 1.0e-9

    fun impactAtOrBeforeEntry(
        entry: FootballGoalEntry,
        impactTime: Double,
        acceptedSegmentCount: Int
    ): Boolean {
        if (!impactTime.isFinite() || acceptedSegmentCount <= 0) return false
        val impactSegmentIndex = acceptedSegmentCount - 1
        return entry.segmentIndex > impactSegmentIndex ||
            entry.segmentIndex == impactSegmentIndex && entry.time + EPSILON >= impactTime
    }
}

internal object FootballRecoveryPolicy {
    fun nextOutOfPlayTicks(previous: Int, outOfPlay: Boolean): Int = if (outOfPlay) previous + 1 else 0
    fun shouldContinueTick(sleeping: Boolean, outOfPlayGrace: Boolean): Boolean = !sleeping || outOfPlayGrace

    fun decision(
        playOutsideTicks: Int,
        playOutsideLimit: Int,
        totalOutsideTicks: Int,
        totalOutsideLimit: Int
    ): FootballRecoveryDecision = when {
        playOutsideTicks >= playOutsideLimit -> FootballRecoveryDecision.FORMAL_OUT
        playOutsideTicks > 0 -> FootballRecoveryDecision.NONE
        totalOutsideTicks >= totalOutsideLimit -> FootballRecoveryDecision.TOTAL_AREA_SAFETY
        else -> FootballRecoveryDecision.NONE
    }

    fun isOutOfPlay(field: FootballField, center: FootballLocation, radius: Double): Boolean {
        if (center.world != field.playArea.world) return true
        return !intersectsHorizontally(field.playArea, center, radius) &&
            !intersectsHorizontally(field.redGoal, center, radius) &&
            !intersectsHorizontally(field.blueGoal, center, radius)
    }

    fun nextProgress(
        previous: FootballProgressState,
        current: FootballLocation,
        velocity: Vector,
        restSpeed: Double,
        minimumProgress: Double
    ): FootballProgressState {
        if (velocity.length() <= restSpeed || previous.anchor.world != current.world ||
            distanceSquared(previous.anchor, current) >= minimumProgress * minimumProgress
        ) return FootballProgressState(current)
        return previous.copy(stuckTicks = previous.stuckTicks + 1)
    }

    fun shouldScheduleStill(position: FootballLocation, spawn: FootballLocation, safeRadius: Double): Boolean =
        position.world == spawn.world && distanceSquared(position, spawn) > safeRadius * safeRadius

    private fun distanceSquared(first: FootballLocation, second: FootballLocation): Double {
        val dx = first.x - second.x
        val dy = first.y - second.y
        val dz = first.z - second.z
        return dx * dx + dy * dy + dz * dz
    }

    private fun intersectsHorizontally(cuboid: FootballCuboid, center: FootballLocation, radius: Double): Boolean =
        center.world == cuboid.world &&
            center.x + radius >= cuboid.minX && center.x - radius <= cuboid.maxX + 1.0 &&
            center.z + radius >= cuboid.minZ && center.z - radius <= cuboid.maxZ + 1.0
}

internal object FootballDelayedTaskRules {
    fun accepts(
        currentGeneration: Long,
        expectedGeneration: Long,
        currentToken: Long,
        expectedToken: Long,
        condition: Boolean
    ): Boolean = condition && currentGeneration == expectedGeneration && currentToken == expectedToken
}

internal object FootballFieldRuntimeRules {
    fun mayReuse(current: FootballField, next: FootballField): Boolean =
        current.id == next.id &&
            current.enabled == next.enabled &&
            current.totalArea == next.totalArea &&
            current.playArea == next.playArea &&
            current.redGoal == next.redGoal &&
            current.blueGoal == next.blueGoal &&
            current.ballSpawn == next.ballSpawn
}

internal object FootballBallInputRules {
    fun accepts(goal: FootballGoalLock?, holder: FootballBallHolder? = null): Boolean = goal == null && holder == null
}

internal object FootballFeedbackScope {
    fun contains(field: FootballField, player: FootballLocation): Boolean = field.enabled && field.totalArea.contains(player)

    fun receivesRecovery(
        field: FootballField,
        player: FootballLocation,
        playerId: UUID,
        reason: FootballRecoveryReason,
        controller: FootballController?
    ): Boolean = contains(field, player) ||
        (reason == FootballRecoveryReason.OUT_OF_PLAY && controller?.playerId == playerId)
}
