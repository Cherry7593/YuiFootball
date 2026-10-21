package moe.yui.football

import org.bukkit.util.Vector
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FootballShotDirectionDispersionSettings(
    val enabled: Boolean = true,
    val startHorizontalSpeed: Double = DEFAULT_START_HORIZONTAL_SPEED,
    val fullHorizontalSpeed: Double = DEFAULT_FULL_HORIZONTAL_SPEED,
    val minimumAngleDegrees: Double = DEFAULT_MINIMUM_ANGLE_DEGREES,
    val maximumAngleDegrees: Double = DEFAULT_MAXIMUM_ANGLE_DEGREES,
    val curveExponent: Double = DEFAULT_CURVE_EXPONENT,
    val powerShotBaseMinimumAngleDegrees: Double = DEFAULT_POWER_SHOT_BASE_MINIMUM_ANGLE_DEGREES,
    val powerShotBaseMaximumAngleDegrees: Double = DEFAULT_POWER_SHOT_BASE_MAXIMUM_ANGLE_DEGREES
) {
    companion object {
        const val DEFAULT_START_HORIZONTAL_SPEED = 1.00
        const val DEFAULT_FULL_HORIZONTAL_SPEED = 1.80
        const val DEFAULT_MINIMUM_ANGLE_DEGREES = 10.0
        const val DEFAULT_MAXIMUM_ANGLE_DEGREES = 28.0
        const val DEFAULT_CURVE_EXPONENT = 2.0
        const val DEFAULT_POWER_SHOT_BASE_MINIMUM_ANGLE_DEGREES = 0.30
        const val DEFAULT_POWER_SHOT_BASE_MAXIMUM_ANGLE_DEGREES = 1.00
    }
}

internal data class FootballShotDirectionDispersionSamples(
    val side: Double,
    val magnitude: Double
)

internal data class FootballShotDirectionDispersionRange(
    val minimumDegrees: Double,
    val maximumDegrees: Double
)

internal object FootballShotDirectionDispersionConfigRules {
    private const val MINIMUM_SPEED = 0.0
    private const val MAXIMUM_SPEED = 2.5
    private const val MINIMUM_ANGLE = 0.0
    private const val MAXIMUM_ANGLE = 60.0
    private const val MAXIMUM_BASE_ANGLE = 10.0
    private const val MINIMUM_EXPONENT = 0.5
    private const val MAXIMUM_EXPONENT = 4.0

    fun resolve(
        enabled: Boolean,
        startHorizontalSpeed: Double,
        fullHorizontalSpeed: Double,
        minimumAngleDegrees: Double,
        maximumAngleDegrees: Double,
        curveExponent: Double,
        powerShotBaseMinimumAngleDegrees: Double,
        powerShotBaseMaximumAngleDegrees: Double
    ): FootballShotDirectionDispersionSettings {
        val valid = startHorizontalSpeed.isFinite() &&
            fullHorizontalSpeed.isFinite() &&
            minimumAngleDegrees.isFinite() &&
            maximumAngleDegrees.isFinite() &&
            curveExponent.isFinite() &&
            powerShotBaseMinimumAngleDegrees.isFinite() &&
            powerShotBaseMaximumAngleDegrees.isFinite() &&
            startHorizontalSpeed in MINIMUM_SPEED..MAXIMUM_SPEED &&
            fullHorizontalSpeed in MINIMUM_SPEED..MAXIMUM_SPEED &&
            fullHorizontalSpeed > startHorizontalSpeed &&
            minimumAngleDegrees in MINIMUM_ANGLE..MAXIMUM_ANGLE &&
            maximumAngleDegrees in MINIMUM_ANGLE..MAXIMUM_ANGLE &&
            maximumAngleDegrees >= minimumAngleDegrees &&
            curveExponent in MINIMUM_EXPONENT..MAXIMUM_EXPONENT &&
            powerShotBaseMinimumAngleDegrees in MINIMUM_ANGLE..MAXIMUM_BASE_ANGLE &&
            powerShotBaseMaximumAngleDegrees in MINIMUM_ANGLE..MAXIMUM_BASE_ANGLE &&
            powerShotBaseMaximumAngleDegrees >= powerShotBaseMinimumAngleDegrees
        if (!valid) return FootballShotDirectionDispersionSettings()
        return FootballShotDirectionDispersionSettings(
            enabled,
            startHorizontalSpeed,
            fullHorizontalSpeed,
            minimumAngleDegrees,
            maximumAngleDegrees,
            curveExponent,
            powerShotBaseMinimumAngleDegrees,
            powerShotBaseMaximumAngleDegrees
        )
    }
}

internal object FootballShotDirectionDispersion {
    private const val EPSILON = 1.0e-12

    fun range(
        velocity: Vector,
        action: FootballKickAction,
        settings: FootballShotDirectionDispersionSettings
    ): FootballShotDirectionDispersionRange? {
        if (!settings.enabled || !isFinite(velocity)) return null
        val horizontalSpeed = sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
        if (!horizontalSpeed.isFinite()) return null
        val baseMinimum = if (action == FootballKickAction.POWER_SHOT) {
            settings.powerShotBaseMinimumAngleDegrees
        } else {
            0.0
        }
        val baseMaximum = if (action == FootballKickAction.POWER_SHOT) {
            settings.powerShotBaseMaximumAngleDegrees
        } else {
            0.0
        }
        val strength = if (horizontalSpeed <= settings.startHorizontalSpeed + EPSILON) {
            0.0
        } else {
            val denominator = settings.fullHorizontalSpeed - settings.startHorizontalSpeed
            if (!denominator.isFinite() || denominator <= EPSILON) return null
            val progress =
                ((horizontalSpeed - settings.startHorizontalSpeed) / denominator).coerceIn(0.0, 1.0)
            progress.pow(settings.curveExponent)
        }
        if (!strength.isFinite()) return null
        val minimum = maxOf(baseMinimum, settings.minimumAngleDegrees * strength)
        val maximum = maxOf(baseMaximum, settings.maximumAngleDegrees * strength)
        if (maximum <= EPSILON) return null
        return FootballShotDirectionDispersionRange(
            minimum,
            maximum
        )
    }

    fun apply(
        impulse: Vector,
        referenceVelocity: Vector,
        action: FootballKickAction,
        settings: FootballShotDirectionDispersionSettings,
        samples: FootballShotDirectionDispersionSamples
    ): Vector {
        val range = range(referenceVelocity, action, settings) ?: return impulse.clone()
        if (!isFinite(impulse) || !samples.side.isFinite() || !samples.magnitude.isFinite()) {
            return impulse.clone()
        }
        val magnitudeSample = samples.magnitude.coerceIn(0.0, 1.0)
        val magnitudeDegrees = range.minimumDegrees +
            (range.maximumDegrees - range.minimumDegrees) * magnitudeSample
        val signedDegrees = if (samples.side < 0.5) -magnitudeDegrees else magnitudeDegrees
        val radians = Math.toRadians(signedDegrees)
        val cosine = cos(radians)
        val sine = sin(radians)
        return Vector(
            impulse.x * cosine - impulse.z * sine,
            impulse.y,
            impulse.x * sine + impulse.z * cosine
        )
    }

    private fun isFinite(velocity: Vector): Boolean =
        velocity.x.isFinite() && velocity.y.isFinite() && velocity.z.isFinite()
}
