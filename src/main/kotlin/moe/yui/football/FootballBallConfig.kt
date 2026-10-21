package moe.yui.football

import org.bukkit.Material
import java.util.UUID

internal data class FootballBallSettings(
    val material: String = "PLAYER_HEAD",
    val skinBase64: String = DEFAULT_SKIN_BASE64,
    val diameter: Double = 0.8,
    val visualScale: Double = 0.94,
    val viewRange: Float = 1.0f,
    val rollingEnabled: Boolean = true,
    val rollingSpeedMultiplier: Double = 1.0,
    val recoveryDelayTicks: Long = 20L,
    val physics: FootballPhysicsSettings = FootballPhysicsSettings(),
    val movement: FootballMovementSettings = FootballMovementSettings(),
    val stopping: FootballStoppingSettings = FootballStoppingSettings(),
    val shoot: FootballShootSettings = FootballShootSettings(),
    val holding: FootballHoldingSettings = FootballHoldingSettings(),
    val sound: FootballKickSoundSettings = FootballKickSoundSettings(),
    val testBall: FootballTemporaryBallSettings = FootballTemporaryBallSettings(),
    val recovery: FootballRecoverySettings = FootballRecoverySettings(),
    val goal: FootballGoalSettings = FootballGoalSettings(),
    val feedback: FootballFeedbackSettings = FootballFeedbackSettings()
) {
    val radius: Double get() = diameter / 2.0
    val visualDiameter: Double get() = diameter * visualScale
    val visualRadius: Double get() = visualDiameter / 2.0

    internal fun afterMovement(
        pose: FootballBallPose,
        segments: Iterable<FootballMotionSegment>
    ): FootballBallPose = pose.afterMovement(
        segments,
        visualRadius,
        rollingEnabled,
        rollingSpeedMultiplier
    )

    companion object {
        const val DEFAULT_SKIN_BASE64 =
            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHBzOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzhlNGE3MGI3YmJjZDdhOGMzMjJkNTIyNTIwNDkxYTI3ZWE2YjgzZDYwZWNmOTYxZDJiNGVmYmJmOWY2MDVkIn19fQ=="
    }
}

internal data class FootballPhysicsSettings(
    val gravity: Double = 0.07,
    val groundFriction: Double = 0.04,
    val airDrag: Double = 0.002,
    val wallBounce: Double = 0.70,
    val groundBounce: Double = 0.50,
    val restSpeed: Double = 0.02,
    val maxSpeed: Double = 2.5,
    val maxUpwardSpeed: Double = 1.2,
    val maxStepDistance: Double = 0.2
)

internal data class FootballMovementSettings(
    val walkImpulse: Double = 0.08,
    val sprintImpulse: Double = 0.14,
    val playerRadius: Double = 0.3,
    val playerHeight: Double = 1.8,
    val controlSpeedMultiplier: Double = 1.0,
    val controlMaxSpeedChange: Double = 0.12
)

internal data class FootballStoppingSettings(
    val enabled: Boolean = true,
    val maxBallCenterHeight: Double = 0.9,
    val maxGroundDrop: Double = 1.0
)

internal object FootballNumericConfigRules {
    fun bounded(value: Double, default: Double, minimum: Double, maximum: Double): Double =
        if (value.isFinite()) value.coerceIn(minimum, maximum) else default
}

internal object FootballStoppingConfigRules {
    fun nonNegativeFinite(value: Double, default: Double, maximum: Double): Double =
        if (value.isFinite()) value.coerceIn(0.0, maximum) else default
}

internal data class FootballShootSettings(
    val splitControlsEnabled: Boolean = true,
    val horizontalImpulse: Double = 0.90,
    val verticalImpulse: Double = 0.42,
    val passHorizontalMultiplier: Double = 0.60,
    val passVerticalMultiplier: Double = 0.45,
    val pass: FootballKickProfile = FootballKickProfile(
        FootballShotImpulse(0.54, 0.03),
        FootballShotImpulse(0.72, 0.05)
    ),
    val powerShot: FootballKickProfile = FootballKickProfile(
        FootballShotImpulse(0.98, 0.55),
        FootballShotImpulse(1.10, 0.68)
    ),
    val directionDispersion: FootballShotDirectionDispersionSettings =
        FootballShotDirectionDispersionSettings(),
    val range: Double = 4.5,
    val playerCooldownTicks: Long = 20L,
    val globalCooldownTicks: Long = 0L,
    val hitboxWidth: Float = 1.10f,
    val hitboxHeight: Float = 1.10f
)

internal object FootballShootConfigRules {
    fun unitMultiplier(value: Double, default: Double): Double =
        if (value.isFinite()) value.coerceIn(0.0, 1.0) else default
}

internal data class FootballHoldingSettings(
    val enabled: Boolean = true,
    val requiredItem: Material = Material.BRUSH,
    val range: Double = 2.0,
    val forwardOffset: Double = 0.7,
    val heightOffset: Double = 2.2
)

internal data class FootballKickSoundSettings(
    val sound: String = "ENTITY_PLAYER_ATTACK_STRONG",
    val volume: Float = 0.8f,
    val pitch: Float = 0.9f
)

internal data class FootballRecoverySettings(
    val totalAreaOutsideTicks: Int = 60,
    val playAreaOutsideTicks: Int = 100,
    val stillTicks: Long = 600L,
    val stuckTicks: Int = 100,
    val stuckProgressDistance: Double = 0.05,
    val spawnSafeRadius: Double = 1.0
)

internal data class FootballGoalSettings(val resetDelayTicks: Long = 60L)

internal data class FootballFeedbackSettings(
    val actionBarEnabled: Boolean = true,
    val actionBarPeriodTicks: Long = 5L,
    val goalSound: String = "ENTITY_PLAYER_LEVELUP",
    val goalSoundVolume: Float = 1.0f,
    val goalSoundPitch: Float = 1.0f,
    val goalParticle: String = "FIREWORK",
    val goalParticleCount: Int = 24,
    val titleFadeInTicks: Long = 5L,
    val titleStayTicks: Long = 40L,
    val titleFadeOutTicks: Long = 10L
)

internal enum class FootballBallStatus(val messageKey: String) {
    SPAWNED("ball_status_spawned"),
    WAITING_CHUNK("ball_status_waiting_chunk"),
    DISABLED("ball_status_disabled"),
    FAILED("ball_status_failed")
}

internal object FootballBallLifecycleRules {
    fun maySchedule(enabled: Boolean, hasEntity: Boolean, scheduled: Boolean): Boolean =
        enabled && !hasEntity && !scheduled

    fun acceptsSpawn(currentGeneration: Long, expectedGeneration: Long, enabled: Boolean, hasEntity: Boolean): Boolean =
        currentGeneration == expectedGeneration && enabled && !hasEntity
}

internal object FootballBallEntityUpdateRules {
    fun accepts(
        currentGeneration: Long,
        expectedGeneration: Long,
        currentVisualId: UUID?,
        expectedVisualId: UUID,
        currentHitboxId: UUID?,
        expectedHitboxId: UUID
    ): Boolean = currentGeneration == expectedGeneration &&
        currentVisualId == expectedVisualId && currentHitboxId == expectedHitboxId
}

internal data class FootballBallResetExpectation(
    val generation: Long,
    val stillToken: Long? = null,
    val goalToken: Long? = null,
    val holdToken: Long? = null,
    val requireNoScheduledTick: Boolean = false
)

internal object FootballBallResetRules {
    fun accepts(
        currentGeneration: Long,
        currentStillToken: Long,
        currentGoalToken: Long,
        currentHoldToken: Long,
        expectation: FootballBallResetExpectation?,
        tickScheduled: Boolean = false
    ): Boolean = expectation == null ||
        currentGeneration == expectation.generation &&
        (expectation.stillToken == null || currentStillToken == expectation.stillToken) &&
        (expectation.goalToken == null || currentGoalToken == expectation.goalToken) &&
        (expectation.holdToken == null || currentHoldToken == expectation.holdToken) &&
        (!expectation.requireNoScheduledTick || !tickScheduled)
}

internal object FootballBallRuntimeRules {
    fun resetState(spawn: FootballLocation): FootballMotionState = FootballMotionState(spawn, org.bukkit.util.Vector())
    fun resetPose(): FootballBallPose = FootballBallPose.IDENTITY
    fun outsideTicks(previous: Int, intersectsTotal: Boolean): Int = if (intersectsTotal) 0 else previous + 1
    fun shouldRecover(outsideTicks: Int, limit: Int): Boolean = outsideTicks >= limit
}

internal class FootballGenerationSequence {
    private var current = 0L
    fun next(): Long {
        current = if (current == Long.MAX_VALUE) 1L else current + 1L
        return current
    }
}
