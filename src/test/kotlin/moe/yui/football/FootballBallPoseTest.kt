package moe.yui.football

import org.bukkit.util.Vector
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FootballBallPoseTest {
    @Test
    fun `x and z travel use perpendicular world rolling axes`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val alongX = FootballMotionSegment(origin, origin.copy(x = 1.0), 0.0, 1.0)
        val alongZ = FootballMotionSegment(origin, origin.copy(z = 1.0), 0.0, 1.0)

        val xPose = FootballBallPose.IDENTITY.rolled(listOf(alongX), radius = 1.0, multiplier = 1.0)
        val zPose = FootballBallPose.IDENTITY.rolled(listOf(alongZ), radius = 1.0, multiplier = 1.0)

        assertEquals(0.0, xPose.x, 1.0e-12)
        assertEquals(-sin(0.5), xPose.z, 1.0e-12)
        assertEquals(sin(0.5), zPose.x, 1.0e-12)
        assertEquals(0.0, zPose.z, 1.0e-12)
    }

    @Test
    fun `distance radius and multiplier determine angle while zero travel freezes pose`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val segment = FootballMotionSegment(origin, origin.copy(x = 0.4), 0.0, 1.0)
        val natural = FootballBallPose.IDENTITY.rolled(listOf(segment), radius = 0.4, multiplier = 1.0)
        val doubled = FootballBallPose.IDENTITY.rolled(listOf(segment), radius = 0.4, multiplier = 2.0)

        assertNotEquals(natural, doubled)
        assertEquals(FootballBallPose.IDENTITY, FootballBallPose.IDENTITY.rolled(emptyList(), 0.4, 1.0))
        assertEquals(FootballBallPose.IDENTITY, FootballBallPose.IDENTITY.rolled(listOf(segment), 0.4, 0.0))
    }

    @Test
    fun `visible radius drives natural rolling without changing the physical radius`() {
        val settings = FootballBallSettings()
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val oneVisualRadius = FootballMotionSegment(
            origin,
            origin.copy(x = settings.visualRadius),
            0.0,
            1.0
        )

        val visualPose = settings.afterMovement(FootballBallPose.IDENTITY, listOf(oneVisualRadius))
        val physicalPose = FootballBallPose.IDENTITY.rolled(
            listOf(oneVisualRadius),
            radius = settings.radius,
            multiplier = 1.0
        )

        assertEquals(0.4, settings.radius)
        assertEquals(0.376, settings.visualRadius, 1.0e-12)
        assertEquals(-sin(0.5), visualPose.z, 1.0e-12)
        assertNotEquals(physicalPose, visualPose)
    }

    @Test
    fun `segmented reversal is accumulated instead of using net displacement`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val turn = origin.copy(x = 1.0)
        val segments = listOf(
            FootballMotionSegment(origin, turn, 0.0, 0.5),
            FootballMotionSegment(turn, origin.copy(z = 1.0), 0.5, 1.0)
        )

        val segmented = FootballBallPose.IDENTITY.rolled(segments, radius = 0.4, multiplier = 1.0)
        val net = FootballBallPose.IDENTITY.rolled(
            listOf(FootballMotionSegment(origin, origin.copy(z = 1.0), 0.0, 1.0)),
            radius = 0.4,
            multiplier = 1.0
        )

        assertNotEquals(net, segmented)
    }

    @Test
    fun `many path segments remain normalized and continue from frozen pose`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val segment = FootballMotionSegment(origin, origin.copy(x = 0.17, z = 0.11), 0.0, 1.0)
        var pose = FootballBallPose.IDENTITY
        repeat(1_000) { pose = pose.rolled(listOf(segment), radius = 0.4, multiplier = 1.0) }
        val length = sqrt(pose.x * pose.x + pose.y * pose.y + pose.z * pose.z + pose.w * pose.w)
        assertEquals(1.0, length, 1.0e-9)

        val frozen = pose
        assertEquals(frozen, frozen.rolled(emptyList(), radius = 0.4, multiplier = 1.0))
        assertNotEquals(frozen, frozen.rolled(listOf(segment), radius = 0.4, multiplier = 1.0))
        assertTrue(FootballBallPose.IDENTITY.w == 1.0)
    }

    @Test
    fun `disabled rolling and lifecycle reset restore identity pose`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val segment = FootballMotionSegment(origin, origin.copy(x = 0.4), 0.0, 1.0)
        val rotated = FootballBallPose.IDENTITY.rolled(listOf(segment), radius = 0.4, multiplier = 1.0)

        assertNotEquals(FootballBallPose.IDENTITY, rotated)
        assertEquals(
            FootballBallPose.IDENTITY,
            rotated.afterMovement(listOf(segment), radius = 0.4, enabled = false, multiplier = 1.0)
        )
        assertEquals(FootballBallPose.IDENTITY, FootballBallRuntimeRules.resetPose())
    }

    @Test
    fun `new feel configuration defaults stay stable`() {
        val settings = FootballBallSettings()
        assertTrue(settings.rollingEnabled)
        assertEquals(1.0, settings.rollingSpeedMultiplier)
        assertEquals(1.0, settings.movement.controlSpeedMultiplier)
        assertEquals(0.12, settings.movement.controlMaxSpeedChange)
    }

    @Test
    fun `shared football doubles reject non finite values and clamp boundaries`() {
        assertEquals(0.8, FootballNumericConfigRules.bounded(Double.NaN, 0.8, 0.1, 4.0))
        assertEquals(0.8, FootballNumericConfigRules.bounded(Double.POSITIVE_INFINITY, 0.8, 0.1, 4.0))
        assertEquals(0.8, FootballNumericConfigRules.bounded(Double.NEGATIVE_INFINITY, 0.8, 0.1, 4.0))
        assertEquals(0.1, FootballNumericConfigRules.bounded(-1.0, 0.8, 0.1, 4.0))
        assertEquals(4.0, FootballNumericConfigRules.bounded(5.0, 0.8, 0.1, 4.0))
        assertEquals(0.94, FootballNumericConfigRules.bounded(Double.NaN, 0.94, 0.5, 1.5))
        assertEquals(0.94, FootballNumericConfigRules.bounded(Double.POSITIVE_INFINITY, 0.94, 0.5, 1.5))
        assertEquals(0.94, FootballNumericConfigRules.bounded(Double.NEGATIVE_INFINITY, 0.94, 0.5, 1.5))
        assertEquals(0.5, FootballNumericConfigRules.bounded(0.49, 0.94, 0.5, 1.5))
        assertEquals(1.5, FootballNumericConfigRules.bounded(1.51, 0.94, 0.5, 1.5))
    }

    @Test
    fun `rolling ignores non finite geometry instead of poisoning its pose`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val segment = FootballMotionSegment(origin, origin.copy(x = 0.4), 0.0, 1.0)
        val pose = FootballBallPose.IDENTITY.rolled(listOf(segment), radius = 0.4, multiplier = 1.0)
        val invalidSegment = FootballMotionSegment(origin, origin.copy(x = Double.NaN), 0.0, 1.0)

        assertEquals(pose, pose.rolled(listOf(segment), radius = Double.NaN, multiplier = 1.0))
        assertEquals(pose, pose.rolled(listOf(segment), radius = 0.4, multiplier = Double.POSITIVE_INFINITY))
        assertEquals(pose, pose.rolled(listOf(invalidSegment), radius = 0.4, multiplier = 1.0))
    }

    @Test
    fun `collision depenetration displacement does not create visual rolling`() {
        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val corrected = FootballMotionSegment(
            origin,
            origin.copy(x = 0.4),
            0.0,
            1.0,
            rollingDisplacement = org.bukkit.util.Vector()
        )

        assertEquals(
            FootballBallPose.IDENTITY,
            FootballBallPose.IDENTITY.rolled(listOf(corrected), radius = 0.4, multiplier = 1.0)
        )
    }

    @Test
    fun `wall penetration only rolls the accepted center travel`() {
        val normal = Vector(-1.0, 0.0, 0.0)
        val reachesWall = FootballRollingDisplacementRules.afterCollision(
            Vector(0.2, 0.0, 0.0),
            normal,
            penetration = 0.15
        )
        val fullyBlocked = FootballRollingDisplacementRules.afterCollision(
            Vector(0.2, 0.0, 0.0),
            normal,
            penetration = 0.2
        )
        val correctionOnly = FootballRollingDisplacementRules.afterCollision(
            Vector(),
            normal,
            penetration = 0.3
        )

        assertEquals(0.05, reachesWall.x, 1.0e-12)
        assertEquals(0.0, fullyBlocked.x, 1.0e-12)
        assertEquals(Vector(), correctionOnly)

        val origin = FootballLocation("world", 0.0, 1.0, 0.0)
        val blockedSegment = FootballMotionSegment(
            origin,
            origin.copy(x = 1.0e-4),
            0.0,
            1.0,
            rollingDisplacement = fullyBlocked
        )
        assertEquals(
            FootballBallPose.IDENTITY,
            FootballBallPose.IDENTITY.rolled(listOf(blockedSegment), radius = 0.4, multiplier = 1.0)
        )
    }
}
