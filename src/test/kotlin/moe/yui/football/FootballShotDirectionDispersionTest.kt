package moe.yui.football

import org.bukkit.util.Vector
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballShotDirectionDispersionTest {
    private val settings = FootballShotDirectionDispersionSettings()

    @Test
    fun `disabled threshold and zero horizontal speed preserve the original vector`() {
        val velocity = Vector(0.0, 0.03, 0.60)
        assertNull(FootballShotDirectionDispersion.range(velocity, FootballKickAction.PASS, settings))
        assertEquals(
            velocity,
            FootballShotDirectionDispersion.apply(
                velocity,
                velocity,
                FootballKickAction.PASS,
                settings,
                FootballShotDirectionDispersionSamples(0.0, 1.0)
            )
        )
        assertEquals(
            velocity,
            FootballShotDirectionDispersion.apply(
                velocity,
                velocity,
                FootballKickAction.PASS,
                settings.copy(enabled = false),
                FootballShotDirectionDispersionSamples(0.0, 1.0)
            )
        )
        assertEquals(
            Vector(0.0, 0.5, 0.0),
            FootballShotDirectionDispersion.apply(
                Vector(0.0, 0.5, 0.0),
                Vector(0.0, 0.5, 0.0),
                FootballKickAction.PASS,
                settings,
                FootballShotDirectionDispersionSamples(0.0, 1.0)
            )
        )
    }

    @Test
    fun `halfway speed uses squared strength for minimum and maximum angles`() {
        val velocity = Vector(0.0, 0.4, 1.40)
        val range = requireNotNull(
            FootballShotDirectionDispersion.range(velocity, FootballKickAction.PASS, settings)
        )
        assertEquals(2.5, range.minimumDegrees, 1.0e-9)
        assertEquals(7.0, range.maximumDegrees, 1.0e-9)

        val minimum = FootballShotDirectionDispersion.apply(
            velocity,
            velocity,
            FootballKickAction.PASS,
            settings,
            FootballShotDirectionDispersionSamples(side = 1.0, magnitude = 0.0)
        )
        val maximum = FootballShotDirectionDispersion.apply(
            velocity,
            velocity,
            FootballKickAction.PASS,
            settings,
            FootballShotDirectionDispersionSamples(side = 1.0, magnitude = 1.0)
        )
        assertEquals(2.5, yawOffsetDegrees(minimum), 1.0e-9)
        assertEquals(7.0, yawOffsetDegrees(maximum), 1.0e-9)
    }

    @Test
    fun `low speed passes stay precise while power shots use only the base range`() {
        listOf(0.0, 0.54, 0.72, 0.98).forEach { speed ->
            assertNull(
                FootballShotDirectionDispersion.range(
                    Vector(0.0, 0.0, speed),
                    FootballKickAction.PASS,
                    settings
                )
            )
        }

        val powerShot = requireNotNull(
            FootballShotDirectionDispersion.range(
                Vector(0.0, 0.0, 0.98),
                FootballKickAction.POWER_SHOT,
                settings
            )
        )
        assertEquals(0.30, powerShot.minimumDegrees, 1.0e-9)
        assertEquals(1.00, powerShot.maximumDegrees, 1.0e-9)
    }

    @Test
    fun `full strength samples deterministic left and right nonzero ranges`() {
        val velocity = Vector(0.0, -0.2, 1.8)
        val leftMinimum = FootballShotDirectionDispersion.apply(
            velocity,
            velocity,
            FootballKickAction.PASS,
            settings,
            FootballShotDirectionDispersionSamples(side = 0.0, magnitude = 0.0)
        )
        val rightMaximum = FootballShotDirectionDispersion.apply(
            velocity,
            velocity,
            FootballKickAction.PASS,
            settings,
            FootballShotDirectionDispersionSamples(side = 1.0, magnitude = 1.0)
        )
        assertEquals(-10.0, yawOffsetDegrees(leftMinimum), 1.0e-9)
        assertEquals(28.0, yawOffsetDegrees(rightMaximum), 1.0e-9)
    }

    @Test
    fun `power shot base range yields to stronger speed range without adding angles`() {
        val halfway = requireNotNull(
            FootballShotDirectionDispersion.range(
                Vector(0.0, 0.0, 1.4),
                FootballKickAction.POWER_SHOT,
                settings
            )
        )
        assertEquals(2.5, halfway.minimumDegrees, 1.0e-9)
        assertEquals(7.0, halfway.maximumDegrees, 1.0e-9)

        val weakSpeedRange = requireNotNull(
            FootballShotDirectionDispersion.range(
                Vector(0.0, 0.0, 1.08),
                FootballKickAction.POWER_SHOT,
                settings
            )
        )
        assertEquals(0.30, weakSpeedRange.minimumDegrees, 1.0e-9)
        assertEquals(1.00, weakSpeedRange.maximumDegrees, 1.0e-9)
    }

    @Test
    fun `impulse yaw preserves horizontal impulse magnitude vertical impulse and finite output`() {
        val impulse = Vector(0.54, 0.03, -0.72)
        val referenceVelocity = Vector(1.4, 0.73, -1.8)
        listOf(
            FootballShotDirectionDispersionSamples(0.0, 0.0),
            FootballShotDirectionDispersionSamples(0.25, 0.5),
            FootballShotDirectionDispersionSamples(0.75, 0.5),
            FootballShotDirectionDispersionSamples(1.0, 1.0)
        ).forEach { samples ->
            val result = FootballShotDirectionDispersion.apply(
                impulse,
                referenceVelocity,
                FootballKickAction.PASS,
                settings,
                samples
            )
            assertEquals(horizontalSpeed(impulse), horizontalSpeed(result), 1.0e-9)
            assertEquals(impulse.y, result.y)
            assertTrue(result.x.isFinite() && result.y.isFinite() && result.z.isFinite())
        }
    }

    @Test
    fun `invalid samples and nonfinite velocity do not create a replacement vector`() {
        val velocity = Vector(0.0, 0.2, 2.2)
        assertEquals(
            velocity,
            FootballShotDirectionDispersion.apply(
                velocity,
                velocity,
                FootballKickAction.PASS,
                settings,
                FootballShotDirectionDispersionSamples(Double.NaN, 0.5)
            )
        )
        val malformed = Vector(Double.NaN, 0.2, 2.2)
        val result = FootballShotDirectionDispersion.apply(
            malformed,
            velocity,
            FootballKickAction.PASS,
            settings,
            FootballShotDirectionDispersionSamples(0.0, 1.0)
        )
        assertTrue(result.x.isNaN())
        assertEquals(malformed.y, result.y)
        assertEquals(malformed.z, result.z)
    }

    @Test
    fun `configuration accepts valid bounds and falls back as a complete group`() {
        val valid = FootballShotDirectionDispersionConfigRules.resolve(
            enabled = false,
            startHorizontalSpeed = 0.8,
            fullHorizontalSpeed = 2.4,
            minimumAngleDegrees = 5.0,
            maximumAngleDegrees = 40.0,
            curveExponent = 3.0,
            powerShotBaseMinimumAngleDegrees = 0.2,
            powerShotBaseMaximumAngleDegrees = 0.8
        )
        assertEquals(
            FootballShotDirectionDispersionSettings(false, 0.8, 2.4, 5.0, 40.0, 3.0, 0.2, 0.8),
            valid
        )

        listOf(
            doubleArrayOf(Double.NaN, 1.8, 10.0, 28.0, 2.0, 0.3, 1.0),
            doubleArrayOf(1.0, 1.0, 10.0, 28.0, 2.0, 0.3, 1.0),
            doubleArrayOf(1.0, 2.6, 10.0, 28.0, 2.0, 0.3, 1.0),
            doubleArrayOf(1.0, 1.8, 30.0, 20.0, 2.0, 0.3, 1.0),
            doubleArrayOf(1.0, 1.8, 10.0, 61.0, 2.0, 0.3, 1.0),
            doubleArrayOf(1.0, 1.8, 10.0, 28.0, 4.1, 0.3, 1.0),
            doubleArrayOf(1.0, 1.8, 10.0, 28.0, 2.0, 1.1, 1.0)
        ).forEach { values ->
            assertEquals(
                FootballShotDirectionDispersionSettings(),
                FootballShotDirectionDispersionConfigRules.resolve(
                    enabled = false,
                    startHorizontalSpeed = values[0],
                    fullHorizontalSpeed = values[1],
                    minimumAngleDegrees = values[2],
                    maximumAngleDegrees = values[3],
                    curveExponent = values[4],
                    powerShotBaseMinimumAngleDegrees = values[5],
                    powerShotBaseMaximumAngleDegrees = values[6]
                )
            )
        }
    }

    private fun horizontalSpeed(vector: Vector): Double =
        sqrt(vector.x * vector.x + vector.z * vector.z)

    private fun yawOffsetDegrees(vector: Vector): Double =
        Math.toDegrees(atan2(-vector.x, vector.z))
}
