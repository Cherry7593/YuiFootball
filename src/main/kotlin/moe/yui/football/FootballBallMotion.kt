package moe.yui.football

import org.bukkit.util.Vector
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FootballMotionSegment(
    val start: FootballLocation,
    val end: FootballLocation,
    val startTime: Double,
    val endTime: Double,
    val velocity: Vector? = null,
    val rollingDisplacement: Vector? = null
) {
    fun positionAt(time: Double): FootballLocation {
        if (endTime <= startTime) return start
        val fraction = ((time - startTime) / (endTime - startTime)).coerceIn(0.0, 1.0)
        return FootballLocation(
            start.world,
            start.x + (end.x - start.x) * fraction,
            start.y + (end.y - start.y) * fraction,
            start.z + (end.z - start.z) * fraction
        )
    }

    fun clippedAt(time: Double): FootballMotionSegment {
        val fraction = if (endTime <= startTime) 0.0 else {
            ((time - startTime) / (endTime - startTime)).coerceIn(0.0, 1.0)
        }
        return copy(
            end = positionAt(time),
            endTime = time,
            rollingDisplacement = rollingDisplacement?.clone()?.multiply(fraction)
        )
    }
}

internal fun List<FootballMotionSegment>.acceptedThrough(segmentIndex: Int, time: Double): List<FootballMotionSegment> = buildList {
    for ((index, segment) in this@acceptedThrough.withIndex()) {
        if (index > segmentIndex) break
        add(if (index == segmentIndex) segment.clippedAt(time) else segment)
    }
}

internal data class FootballWorldStep(
    val preparedState: FootballMotionState,
    val state: FootballMotionState,
    val segments: List<FootballMotionSegment>
)

internal data class FootballBallPose(
    val x: Double,
    val y: Double,
    val z: Double,
    val w: Double
) {
    fun afterMovement(
        segments: Iterable<FootballMotionSegment>,
        radius: Double,
        enabled: Boolean,
        multiplier: Double
    ): FootballBallPose = if (enabled) rolled(segments, radius, multiplier) else IDENTITY

    fun rolled(segments: Iterable<FootballMotionSegment>, radius: Double, multiplier: Double): FootballBallPose {
        if (!radius.isFinite() || !multiplier.isFinite() || radius <= EPSILON || multiplier <= 0.0) return this
        var result = this
        segments.forEach { segment ->
            val dx = segment.rollingDisplacement?.x ?: (segment.end.x - segment.start.x)
            val dz = segment.rollingDisplacement?.z ?: (segment.end.z - segment.start.z)
            val distance = sqrt(dx * dx + dz * dz)
            if (!distance.isFinite() || distance <= EPSILON) return@forEach
            val axisX = dz / distance
            val axisZ = -dx / distance
            val halfAngle = distance / radius * multiplier * 0.5
            val sinHalf = sin(halfAngle)
            result = quaternion(
                axisX * sinHalf,
                0.0,
                axisZ * sinHalf,
                cos(halfAngle)
            ).multiply(result).normalized()
        }
        return result
    }

    fun normalized(): FootballBallPose {
        val length = sqrt(x * x + y * y + z * z + w * w)
        if (length <= EPSILON || !length.isFinite()) return IDENTITY
        return FootballBallPose(x / length, y / length, z / length, w / length)
    }

    private fun multiply(other: FootballBallPose): FootballBallPose = FootballBallPose(
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
        w * other.w - x * other.x - y * other.y - z * other.z
    )

    companion object {
        private const val EPSILON = 1.0e-12
        val IDENTITY = FootballBallPose(0.0, 0.0, 0.0, 1.0)

        private fun quaternion(x: Double, y: Double, z: Double, w: Double) =
            FootballBallPose(x, y, z, w)
    }
}
