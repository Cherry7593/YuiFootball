package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FootballDashTest {
    @Test
    fun `movement input follows yaw and preserves vertical velocity`() {
        val south = FootballDashPolicy.velocity(
            Vector(0.0, 0.25, 0.0),
            FootballDashPolicy.snapshot(0.0f, forward = true, backward = false, left = false, right = false),
            0.42,
            0.72
        )
        assertEquals(FootballDashVelocityResult.SUCCESS, south.result)
        assertEquals(0.0, south.velocity.x, 1.0e-9)
        assertEquals(0.25, south.velocity.y, 1.0e-9)
        assertEquals(0.42, south.velocity.z, 1.0e-9)

        val west = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(90.0f, forward = true, backward = false, left = false, right = false),
            0.42,
            0.72
        )
        assertEquals(-0.42, west.velocity.x, 1.0e-9)
        assertEquals(0.0, west.velocity.z, 1.0e-9)

        val north = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(180.0f, forward = true, backward = false, left = false, right = false),
            0.42,
            0.72
        )
        assertEquals(0.0, north.velocity.x, 1.0e-9)
        assertEquals(-0.42, north.velocity.z, 1.0e-9)

        val backward = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(0.0f, forward = false, backward = true, left = false, right = false),
            0.42,
            0.72
        )
        assertEquals(0.0, backward.velocity.x, 1.0e-9)
        assertEquals(-0.42, backward.velocity.z, 1.0e-9)

        val left = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(0.0f, forward = false, backward = false, left = true, right = false),
            0.42,
            0.72
        )
        assertEquals(0.42, left.velocity.x, 1.0e-9)
        assertEquals(0.0, left.velocity.z, 1.0e-9)

        val right = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(0.0f, forward = false, backward = false, left = false, right = true),
            0.42,
            0.72
        )
        assertEquals(-0.42, right.velocity.x, 1.0e-9)
        assertEquals(0.0, right.velocity.z, 1.0e-9)
    }

    @Test
    fun `all cardinal movement inputs rotate with player yaw`() {
        data class DirectionCase(
            val yaw: Float,
            val forward: Boolean = false,
            val backward: Boolean = false,
            val left: Boolean = false,
            val right: Boolean = false,
            val expectedX: Double,
            val expectedZ: Double
        )

        val cases = listOf(
            DirectionCase(0.0f, forward = true, expectedX = 0.0, expectedZ = 1.0),
            DirectionCase(0.0f, backward = true, expectedX = 0.0, expectedZ = -1.0),
            DirectionCase(0.0f, right = true, expectedX = -1.0, expectedZ = 0.0),
            DirectionCase(0.0f, left = true, expectedX = 1.0, expectedZ = 0.0),
            DirectionCase(90.0f, forward = true, expectedX = -1.0, expectedZ = 0.0),
            DirectionCase(90.0f, backward = true, expectedX = 1.0, expectedZ = 0.0),
            DirectionCase(90.0f, right = true, expectedX = 0.0, expectedZ = -1.0),
            DirectionCase(90.0f, left = true, expectedX = 0.0, expectedZ = 1.0),
            DirectionCase(180.0f, forward = true, expectedX = 0.0, expectedZ = -1.0),
            DirectionCase(180.0f, backward = true, expectedX = 0.0, expectedZ = 1.0),
            DirectionCase(180.0f, right = true, expectedX = 1.0, expectedZ = 0.0),
            DirectionCase(180.0f, left = true, expectedX = -1.0, expectedZ = 0.0)
        )

        cases.forEach { case ->
            val result = FootballDashPolicy.velocity(
                Vector(),
                FootballDashPolicy.snapshot(
                    case.yaw,
                    case.forward,
                    case.backward,
                    case.left,
                    case.right
                ),
                0.80,
                1.10
            )
            assertEquals(FootballDashVelocityResult.SUCCESS, result.result)
            assertEquals(case.expectedX * 0.80, result.velocity.x, 1.0e-9)
            assertEquals(case.expectedZ * 0.80, result.velocity.z, 1.0e-9)
        }
    }

    @Test
    fun `diagonal input is normalized and empty or cancelled input falls back forward`() {
        val diagonalCases = listOf(
            FootballDashPolicy.snapshot(0.0f, forward = true, backward = false, left = false, right = true) to (-1.0 to 1.0),
            FootballDashPolicy.snapshot(0.0f, forward = true, backward = false, left = true, right = false) to (1.0 to 1.0),
            FootballDashPolicy.snapshot(0.0f, forward = false, backward = true, left = false, right = true) to (-1.0 to -1.0),
            FootballDashPolicy.snapshot(0.0f, forward = false, backward = true, left = true, right = false) to (1.0 to -1.0)
        )
        diagonalCases.forEach { (input, signs) ->
            val diagonal = FootballDashPolicy.velocity(Vector(), input, 0.42, 0.72)
            assertEquals(0.42, diagonal.velocity.clone().setY(0.0).length(), 1.0e-9)
            assertEquals(signs.first * 0.42 / kotlin.math.sqrt(2.0), diagonal.velocity.x, 1.0e-9)
            assertEquals(signs.second * 0.42 / kotlin.math.sqrt(2.0), diagonal.velocity.z, 1.0e-9)
        }

        val cancelled = FootballDashPolicy.snapshot(
            90.0f,
            forward = true,
            backward = true,
            left = true,
            right = true
        )
        assertEquals(0, cancelled.forwardAxis)
        assertEquals(0, cancelled.strafeAxis)
        val fallback = FootballDashPolicy.velocity(Vector(), cancelled, 0.42, 0.72)
        assertEquals(-0.42, fallback.velocity.x, 1.0e-9)
        assertEquals(0.0, fallback.velocity.z, 1.0e-9)

        val idle = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(180.0f, false, false, false, false),
            0.42,
            0.72
        )
        assertEquals(0.0, idle.velocity.x, 1.0e-9)
        assertEquals(-0.42, idle.velocity.z, 1.0e-9)

        val oneAxisRemains = FootballDashPolicy.velocity(
            Vector(),
            FootballDashPolicy.snapshot(0.0f, forward = true, backward = false, left = true, right = true),
            0.42,
            0.72
        )
        assertEquals(0.0, oneAxisRemains.velocity.x, 1.0e-9)
        assertEquals(0.42, oneAxisRemains.velocity.z, 1.0e-9)
    }

    @Test
    fun `direction priority accelerates aligned motion and immediately redirects turns`() {
        val forward = FootballDashPolicy.snapshot(0.0f, true, false, false, false)
        val backward = FootballDashPolicy.snapshot(0.0f, false, true, false, false)
        val right = FootballDashPolicy.snapshot(0.0f, false, false, false, true)

        val partiallyAligned = FootballDashPolicy.velocity(Vector(0.0, 0.2, 0.20), forward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, partiallyAligned.result)
        assertEquals(1.00, partiallyAligned.velocity.z, 1.0e-9)
        assertEquals(0.2, partiallyAligned.velocity.y, 1.0e-9)

        val aligned = FootballDashPolicy.velocity(Vector(0.0, -0.2, 0.60), forward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, aligned.result)
        assertEquals(1.10, aligned.velocity.z, 1.0e-9)
        assertEquals(-0.2, aligned.velocity.y, 1.0e-9)

        val reversed = FootballDashPolicy.velocity(Vector(0.0, 0.3, 0.30), backward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, reversed.result)
        assertEquals(0.0, reversed.velocity.x, 1.0e-9)
        assertEquals(-0.80, reversed.velocity.z, 1.0e-9)
        assertEquals(0.3, reversed.velocity.y, 1.0e-9)

        val sideways = FootballDashPolicy.velocity(Vector(0.0, 0.1, 0.30), right, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, sideways.result)
        assertEquals(-0.80, sideways.velocity.x, 1.0e-9)
        assertEquals(0.0, sideways.velocity.z, 1.0e-9)
    }

    @Test
    fun `same direction cap rejects while cap turns succeed and external over speed remains unchanged`() {
        val forward = FootballDashPolicy.snapshot(0.0f, true, false, false, false)
        val backward = FootballDashPolicy.snapshot(0.0f, false, true, false, false)
        val right = FootballDashPolicy.snapshot(0.0f, false, false, false, true)

        val atCap = Vector(0.0, 0.4, 1.10)
        val rejected = FootballDashPolicy.velocity(atCap, forward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SPEED_CAP, rejected.result)
        assertEquals(atCap, rejected.velocity)

        val reversed = FootballDashPolicy.velocity(atCap, backward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, reversed.result)
        assertEquals(-0.80, reversed.velocity.z, 1.0e-9)

        val sideways = FootballDashPolicy.velocity(atCap, right, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SUCCESS, sideways.result)
        assertEquals(-0.80, sideways.velocity.x, 1.0e-9)
        assertEquals(0.0, sideways.velocity.z, 1.0e-9)

        val overCap = Vector(0.0, -0.1, 1.101)
        val overRejected = FootballDashPolicy.velocity(overCap, backward, 0.80, 1.10)
        assertEquals(FootballDashVelocityResult.SPEED_CAP, overRejected.result)
        assertEquals(overCap, overRejected.velocity)
    }

    @Test
    fun `zero impulse and config invalid values remain stable`() {
        val defaults = FootballDashSettings()
        val forward = FootballDashPolicy.snapshot(0.0f, true, false, false, false)
        val unchanged = FootballDashPolicy.velocity(Vector(0.1, 0.2, 0.1), forward, 0.0, defaults.maxHorizontalSpeed)
        assertEquals(FootballDashVelocityResult.NO_CHANGE, unchanged.result)
        assertEquals(Vector(0.1, 0.2, 0.1), unchanged.velocity)

        assertEquals(0.80, FootballNumericConfigRules.bounded(Double.NaN, defaults.maximumHorizontalImpulse, 0.0, 2.0))
        assertEquals(0.80, FootballNumericConfigRules.bounded(Double.POSITIVE_INFINITY, defaults.maximumHorizontalImpulse, 0.0, 2.0))
        assertEquals(1.10, FootballNumericConfigRules.bounded(Double.NaN, defaults.maxHorizontalSpeed, 0.1, 2.0))
        assertEquals(1.10, FootballNumericConfigRules.bounded(Double.NEGATIVE_INFINITY, defaults.maxHorizontalSpeed, 0.1, 2.0))
        assertEquals(0.0, FootballNumericConfigRules.bounded(-1.0, defaults.maximumHorizontalImpulse, 0.0, 2.0))
        assertEquals(2.0, FootballNumericConfigRules.bounded(3.0, defaults.maximumHorizontalImpulse, 0.0, 2.0))
        assertEquals(0.1, FootballNumericConfigRules.bounded(0.0, defaults.maxHorizontalSpeed, 0.1, 2.0))
        assertEquals(
            FootballDashVelocityResult.NO_CHANGE,
            FootballDashPolicy.velocity(
                Vector(),
                FootballDashPolicy.snapshot(Float.NaN, true, false, false, false),
                defaults.maximumHorizontalImpulse,
                defaults.maxHorizontalSpeed
            ).result
        )
        assertEquals(
            FootballDashVelocityResult.NO_CHANGE,
            FootballDashPolicy.velocity(Vector(), forward, Double.NaN, defaults.maxHorizontalSpeed).result
        )
        assertEquals(
            FootballDashVelocityResult.NO_CHANGE,
            FootballDashPolicy.velocity(Vector(), forward, defaults.maximumHorizontalImpulse, 0.0).result
        )
        assertEquals(
            FootballDashVelocityResult.NO_CHANGE,
            FootballDashPolicy.velocity(Vector(), forward, Double.POSITIVE_INFINITY, defaults.maxHorizontalSpeed).result
        )
        assertEquals(
            FootballDashVelocityResult.NO_CHANGE,
            FootballDashPolicy.velocity(Vector(), forward, defaults.maximumHorizontalImpulse, Double.NaN).result
        )
        val invalidCurrent = FootballDashPolicy.velocity(
            Vector(Double.NaN, 0.1, 0.0),
            forward,
            defaults.maximumHorizontalImpulse,
            defaults.maxHorizontalSpeed
        )
        assertEquals(FootballDashVelocityResult.NO_CHANGE, invalidCurrent.result)
        assertTrue(invalidCurrent.velocity.x.isNaN())
    }

    @Test
    fun `claim retains the input and yaw captured when F was pressed`() {
        val captured = FootballDashPolicy.snapshot(0.0f, forward = false, backward = true, left = false, right = false)
        val claim = FootballDashClaim(7L, captured)

        FootballDashPolicy.snapshot(180.0f, forward = true, backward = false, left = false, right = true)

        assertEquals(7L, claim.generation)
        assertEquals(0.0f, claim.input.yaw)
        assertEquals(-1, claim.input.forwardAxis)
        assertEquals(0, claim.input.strafeAxis)
        assertTrue(FootballDashPolicy.acceptsClaim(running = true, currentGeneration = 7L, claim = claim))
        assertFalse(FootballDashPolicy.acceptsClaim(running = true, currentGeneration = 8L, claim = claim))
        assertFalse(FootballDashPolicy.acceptsClaim(running = false, currentGeneration = 7L, claim = claim))
        val velocity = FootballDashPolicy.velocity(Vector(), claim.input, 0.80, 1.10)
        assertEquals(-0.80, velocity.velocity.z, 1.0e-9)
    }

    @Test
    fun `dash rhythm uses exact release boundaries and keeps players independent`() {
        val rhythm = FootballDashRhythm()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val settings = FootballDashSettings()

        rhythm.enter(first, 1_000L)
        assertEquals(FootballDashReleaseResult.TOO_EARLY, rhythm.press(first, 1_499L, settings).result)
        val minimum = rhythm.press(first, 1_999L, settings)
        assertEquals(FootballDashReleaseResult.RELEASE, minimum.result)
        assertEquals(0.24, minimum.impulse, 1.0e-9)

        rhythm.enter(second, 5_000L)
        assertEquals(FootballDashReleaseResult.RELEASE, rhythm.press(first, 4_499L, settings).result)
        assertEquals(FootballDashReleaseResult.TOO_EARLY, rhythm.press(second, 5_499L, settings).result)

        rhythm.remove(first)
        rhythm.enter(first, 8_000L)
        assertEquals(FootballDashReleaseResult.TOO_EARLY, rhythm.press(first, 8_499L, settings).result)
        assertEquals(2, rhythm.size())
        rhythm.clear()
        assertEquals(0, rhythm.size())
    }

    @Test
    fun `dash display progress reads the authoritative rhythm without changing release impulse`() {
        val rhythm = FootballDashRhythm()
        val player = UUID.randomUUID()
        val settings = FootballDashSettings()
        rhythm.enter(player, 1_000L)

        val zero = FootballDashProgressPolicy.view(7L, rhythm.startedAt(player), 1_000L, settings.fullChargeTicks)!!
        assertEquals(0L, zero.elapsedTicks)
        assertEquals(0.0, zero.progress, 1.0e-9)
        assertFalse(zero.full)

        val minimum = FootballDashProgressPolicy.view(7L, rhythm.startedAt(player), 1_500L, settings.fullChargeTicks)!!
        assertEquals(10L, minimum.elapsedTicks)
        assertEquals(0.2, minimum.progress, 1.0e-9)
        assertEquals(0.24, rhythm.press(player, 1_500L, settings).impulse, 1.0e-9)

        val middle = FootballDashProgressPolicy.view(7L, rhythm.startedAt(player), 2_750L, settings.fullChargeTicks)!!
        assertEquals(25L, middle.elapsedTicks)
        assertEquals(0.5, middle.progress, 1.0e-9)

        val full = FootballDashProgressPolicy.view(7L, rhythm.startedAt(player), 4_000L, settings.fullChargeTicks)!!
        assertEquals(50L, full.elapsedTicks)
        assertEquals(1.0, full.progress, 1.0e-9)
        assertTrue(full.full)

        val over = FootballDashProgressPolicy.view(7L, rhythm.startedAt(player), 9_000L, settings.fullChargeTicks)!!
        assertEquals(1.0, over.progress, 1.0e-9)
        assertTrue(over.full)
        assertEquals(7L, over.generation)
    }

    @Test
    fun `dash display progress handles missing cleared and backwards clocks`() {
        val rhythm = FootballDashRhythm()
        val player = UUID.randomUUID()
        assertEquals(null, FootballDashProgressPolicy.view(1L, rhythm.startedAt(player), 1_000L, 50L))

        rhythm.enter(player, 2_000L)
        val backwards = FootballDashProgressPolicy.view(1L, rhythm.startedAt(player), 1_000L, 50L)!!
        assertEquals(0L, backwards.elapsedTicks)
        assertEquals(0.0, backwards.progress, 1.0e-9)

        rhythm.remove(player)
        assertEquals(null, FootballDashProgressPolicy.view(1L, rhythm.startedAt(player), 3_000L, 50L))
        assertEquals(null, FootballDashProgressPolicy.view(1L, 0L, 3_000L, 0L))
    }

    @Test
    fun `square release curve grows from minimum to persistent full charge`() {
        val rhythm = FootballDashRhythm()
        val player = UUID.randomUUID()
        val settings = FootballDashSettings()

        rhythm.enter(player, 0L)
        val oneSecond = rhythm.press(player, 1_000L, settings)
        assertEquals(FootballDashReleaseResult.RELEASE, oneSecond.result)
        assertEquals(0.275, oneSecond.impulse, 1.0e-9)

        val oneAndHalfSeconds = rhythm.press(player, 2_500L, settings)
        assertEquals(0.38, oneAndHalfSeconds.impulse, 1.0e-9)

        val twoSeconds = rhythm.press(player, 4_500L, settings)
        assertEquals(0.555, twoSeconds.impulse, 1.0e-9)

        val full = rhythm.press(player, 7_000L, settings)
        assertEquals(0.80, full.impulse, 1.0e-9)
        val remainsFull = rhythm.press(player, 12_000L, settings)
        assertEquals(0.80, remainsFull.impulse, 1.0e-9)
    }

    @Test
    fun `nine ten forty nine and fifty tick boundaries are exact`() {
        val rhythm = FootballDashRhythm()
        val settings = FootballDashSettings()
        val player = UUID.randomUUID()

        rhythm.enter(player, 0L)
        assertEquals(FootballDashReleaseResult.TOO_EARLY, rhythm.press(player, 450L, settings).result)
        assertEquals(FootballDashReleaseResult.RELEASE, rhythm.press(player, 950L, settings).result)
        assertEquals(0.24, rhythm.press(player, 1_450L, settings).impulse, 1.0e-9)

        val fortyNineTicks = rhythm.press(player, 3_900L, settings)
        assertEquals(FootballDashReleaseResult.RELEASE, fortyNineTicks.result)
        assertTrue(fortyNineTicks.impulse < 0.80)

        val fiftyTicks = rhythm.press(player, 6_400L, settings)
        assertEquals(FootballDashReleaseResult.RELEASE, fiftyTicks.result)
        assertEquals(0.80, fiftyTicks.impulse, 1.0e-9)
    }

    @Test
    fun `rapid presses always reset and never release`() {
        val rhythm = FootballDashRhythm()
        val player = UUID.randomUUID()
        val settings = FootballDashSettings()
        rhythm.enter(player, 0L)
        (1L..10L).forEach { index ->
            assertEquals(
                FootballDashReleaseResult.TOO_EARLY,
                rhythm.press(player, index * 450L, settings).result
            )
        }
        assertEquals(
            FootballDashReleaseResult.RELEASE,
            rhythm.press(player, 5_000L, settings).result
        )
    }

    @Test
    fun `invalid release configuration falls back as one group`() {
        val invalidWindow = FootballDashConfigRules.normalize(
            FootballDashSettings(minimumReleaseTicks = 50L, fullChargeTicks = 10L)
        )
        assertEquals(10L, invalidWindow.minimumReleaseTicks)
        assertEquals(50L, invalidWindow.fullChargeTicks)
        assertEquals(2.0, invalidWindow.curveExponent)
        assertEquals(0.24, invalidWindow.minimumHorizontalImpulse)
        assertEquals(0.80, invalidWindow.maximumHorizontalImpulse)

        val invalidCurve = FootballDashConfigRules.normalize(
            FootballDashSettings(
                curveExponent = Double.NaN,
                minimumHorizontalImpulse = 0.9,
                maximumHorizontalImpulse = 0.2
            )
        )
        assertEquals(2.0, invalidCurve.curveExponent)
        assertEquals(0.24, invalidCurve.minimumHorizontalImpulse)
        assertEquals(0.80, invalidCurve.maximumHorizontalImpulse)
    }

    @Test
    fun `enter starts progress once and leave clears it`() {
        val rhythm = FootballDashRhythm()
        val player = UUID.randomUUID()
        val settings = FootballDashSettings()

        rhythm.enter(player, 0L)
        rhythm.enter(player, 2_000L)
        assertEquals(0.80, rhythm.press(player, 2_500L, settings).impulse, 1.0e-9)

        rhythm.remove(player)
        rhythm.enter(player, 10_000L)
        assertEquals(
            FootballDashReleaseResult.TOO_EARLY,
            rhythm.press(player, 10_499L, settings).result
        )
    }

    @Test
    fun `input is claimed in active area while remaining spectator space only tracks progress`() {
        val base = FootballModelsTest.field()
        val field = base.copy(enabled = true, totalArea = base.totalArea.copy(minX = -6, maxX = 26))
        val play = field.ballSpawn
        val redGoal = FootballLocation("world", -0.5, 1.0, 5.0)
        val blueGoal = FootballLocation("world", 20.5, 1.0, 5.0)
        val thirdBlock = FootballLocation("world", -3.0, 1.0, 2.0)
        val fourthBlock = FootballLocation("world", -4.0, 1.0, 2.0)
        val spectatorArea = FootballLocation("world", -5.0, 1.0, 2.0)
        val outside = FootballLocation("world", 30.0, 1.0, 2.0)

        assertTrue(FootballDashPolicy.claimsInput(listOf(field), play, true))
        assertTrue(FootballDashPolicy.claimsInput(listOf(field), redGoal, true))
        assertTrue(FootballDashPolicy.claimsInput(listOf(field), blueGoal, true))
        assertTrue(FootballDashPolicy.claimsInput(listOf(field), thirdBlock, true))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field), fourthBlock, true))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field), spectatorArea, true))
        assertTrue(FootballDashPolicy.tracksProgress(listOf(field), spectatorArea, true))
        assertTrue(FootballDashPolicy.tracksProgress(listOf(field), play, true))
        assertFalse(FootballDashPolicy.tracksProgress(listOf(field), outside, true))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field), outside, true))
        assertTrue(FootballDashPolicy.claimsInput(listOf(field), outside, true, temporaryBallNearby = true))
        assertTrue(FootballDashPolicy.tracksProgress(listOf(field), outside, true, temporaryBallNearby = true))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field), outside, false, temporaryBallNearby = true))
        assertFalse(FootballDashPolicy.tracksProgress(listOf(field), play, false))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field), play, false))
        assertFalse(FootballDashPolicy.claimsInput(listOf(field.copy(enabled = false)), play, true))
    }

    @Test
    fun `ground holding and movement states are independently rejected`() {
        val settings = FootballDashSettings()
        assertEquals(
            FootballDashRejection.GROUND_REQUIRED,
            FootballDashPolicy.rejection(settings.copy(requireGround = true), FootballDashPlayerState(onGround = false))
        )
        assertEquals(
            FootballDashRejection.HOLDING_BLOCKED,
            FootballDashPolicy.rejection(settings, FootballDashPlayerState(onGround = true, holding = true))
        )
        listOf(
            FootballDashPlayerState(onGround = true, spectator = true),
            FootballDashPlayerState(onGround = true, flying = true),
            FootballDashPlayerState(onGround = true, gliding = true),
            FootballDashPlayerState(onGround = true, swimming = true),
            FootballDashPlayerState(onGround = true, insideVehicle = true)
        ).forEach { state ->
            assertEquals(FootballDashRejection.INVALID_STATE, FootballDashPolicy.rejection(settings, state))
        }
        assertEquals(
            FootballDashRejection.NONE,
            FootballDashPolicy.rejection(settings, FootballDashPlayerState(onGround = false))
        )
        assertEquals(
            FootballDashRejection.NONE,
            FootballDashPolicy.rejection(settings.copy(allowWhileHolding = true), FootballDashPlayerState(true, holding = true))
        )
    }

    @Test
    fun `current defaults allow airborne movement and dash sweep can touch the ball`() {
        val dashSettings = FootballDashSettings()
        assertEquals(10L, dashSettings.minimumReleaseTicks)
        assertEquals(50L, dashSettings.fullChargeTicks)
        assertEquals(2.0, dashSettings.curveExponent)
        assertEquals(0.24, dashSettings.minimumHorizontalImpulse)
        assertEquals(0.80, dashSettings.maximumHorizontalImpulse)
        assertEquals(1.10, dashSettings.maxHorizontalSpeed)
        assertFalse(dashSettings.requireGround)

        val dash = FootballDashPolicy.velocity(
            Vector(0.0, 0.3, 0.0),
            FootballDashPolicy.snapshot(-90.0f, false, false, false, false),
            dashSettings.maximumHorizontalImpulse,
            dashSettings.maxHorizontalSpeed
        )
        assertEquals(FootballDashVelocityResult.SUCCESS, dash.result)
        assertEquals(0.80, dash.velocity.x, 1.0e-9)
        assertEquals(0.3, dash.velocity.y, 1.0e-9)

        val playerId = UUID.randomUUID()
        val previous = FootballLocation("world", 4.0, 1.2, 5.0)
        val current = previous.copy(x = previous.x + dash.velocity.x, y = previous.y + dash.velocity.y)
        val snapshot = FootballPlayerSnapshot(
            playerId, "Dasher", "world", previous, current,
            sprinting = true, sneaking = false, gameMode = GameMode.SURVIVAL, updatedAtMillis = 1L
        )
        val ball = FootballLocation("world", 5.0, 1.4, 5.0)
        val ballSettings = FootballBallSettings()
        val field = FootballModelsTest.field().copy(enabled = true)

        assertTrue(FootballBallInteraction.sweptOverlaps(ball, ball, snapshot, ballSettings))
        val collision = FootballBallInteraction.resolvePlayers(
            FootballMotionState(ball, Vector()), field, listOf(snapshot), emptySet(), ballSettings
        )
        assertTrue(collision.state.velocity.x > 0.0)
        assertEquals(playerId, collision.touches.single().playerId)
    }
}
