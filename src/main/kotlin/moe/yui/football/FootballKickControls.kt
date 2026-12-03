package moe.yui.football

import org.bukkit.Material
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.util.Vector
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs

internal enum class FootballKickAction {
    PASS,
    POWER_SHOT
}

internal enum class FootballKickLevel {
    ONE,
    TWO
}

internal data class FootballShotImpulse(val horizontal: Double, val vertical: Double)

internal data class FootballKickProfile(
    val levelOne: FootballShotImpulse,
    val levelTwo: FootballShotImpulse
)

internal object FootballKickLevelRules {
    fun select(hotbarSlot: Int): FootballKickLevel =
        if (hotbarSlot == 1) FootballKickLevel.TWO else FootballKickLevel.ONE
}

internal object FootballKickImpulseRules {
    fun resolve(
        settings: FootballShootSettings,
        action: FootballKickAction,
        hotbarSlot: Int
    ): FootballShotImpulse {
        if (!settings.splitControlsEnabled) {
            return if (hotbarSlot == 1) {
                FootballShotImpulse(
                    settings.horizontalImpulse * settings.passHorizontalMultiplier,
                    settings.verticalImpulse * settings.passVerticalMultiplier
                )
            } else {
                FootballShotImpulse(settings.horizontalImpulse, settings.verticalImpulse)
            }
        }
        val profile = when (action) {
            FootballKickAction.PASS -> settings.pass
            FootballKickAction.POWER_SHOT -> settings.powerShot
        }
        return when (FootballKickLevelRules.select(hotbarSlot)) {
            FootballKickLevel.ONE -> profile.levelOne
            FootballKickLevel.TWO -> profile.levelTwo
        }
    }

    fun changed(before: Vector, after: Vector): Boolean =
        after.x.isFinite() && after.y.isFinite() && after.z.isFinite() &&
            (abs(after.x - before.x) > 1.0e-9 ||
                abs(after.y - before.y) > 1.0e-9 ||
                abs(after.z - before.z) > 1.0e-9)
}

internal fun ConfigurationSection.loadKickProfile(path: String, defaults: FootballKickProfile): FootballKickProfile {
    fun level(key: String, fallback: FootballShotImpulse) = FootballShotImpulse(
        finiteConfigDouble("$path.$key.horizontal-impulse", fallback.horizontal, 0.0, 5.0),
        finiteConfigDouble("$path.$key.vertical-impulse", fallback.vertical, 0.0, 3.0)
    )
    return FootballKickProfile(level("level-1", defaults.levelOne), level("level-2", defaults.levelTwo))
}

internal object FootballKickConfigRules {
    fun requiredItem(raw: String?, usableItem: (Material) -> Boolean): Material {
        val material = raw?.trim()?.takeIf(String::isNotEmpty)?.let(Material::matchMaterial)
        return material?.takeIf(usableItem) ?: Material.BRUSH
    }
}

internal enum class FootballRightClickDecision {
    CANCEL_ONLY,
    REQUIRED_ITEM_HOLD,
    LEGACY_HOLD,
    PASS
}

internal enum class FootballRightClickEventPath {
    INTERACT_AT,
    INTERACT_ENTITY
}

internal enum class FootballRightClickAction(val mask: Int) {
    PASS(1),
    HOLD(2)
}

internal fun FootballRightClickDecision.action(): FootballRightClickAction? = when (this) {
    FootballRightClickDecision.CANCEL_ONLY -> null
    FootballRightClickDecision.PASS -> FootballRightClickAction.PASS
    FootballRightClickDecision.REQUIRED_ITEM_HOLD,
    FootballRightClickDecision.LEGACY_HOLD -> FootballRightClickAction.HOLD
}

internal object FootballKickInputPolicy {
    fun leftClickAction(): FootballKickAction = FootballKickAction.POWER_SHOT

    fun decide(
        splitControlsEnabled: Boolean,
        holdingEnabled: Boolean,
        mainHand: Boolean,
        mainHandMaterial: Material,
        requiredItem: Material
    ): FootballRightClickDecision {
        if (!mainHand) return FootballRightClickDecision.CANCEL_ONLY
        if (!splitControlsEnabled) return FootballRightClickDecision.LEGACY_HOLD
        return if (holdingEnabled && mainHandMaterial == requiredItem) {
            FootballRightClickDecision.REQUIRED_ITEM_HOLD
        } else {
            FootballRightClickDecision.PASS
        }
    }
}

/** Access is serialized by [FootballBallLifecycleService]. */
internal class FootballAcceptedShotQueue(maximumSize: Int = 128) {
    private val limit = maximumSize.coerceAtLeast(1)
    private val requests = ArrayDeque<FootballAcceptedShot>()
    private val pendingPlayers = hashSetOf<UUID>()

    val size: Int get() = requests.size
    val isNotEmpty: Boolean get() = requests.isNotEmpty()

    fun canOffer(playerId: UUID): Boolean =
        playerId !in pendingPlayers && requests.size < limit

    fun offer(shot: FootballAcceptedShot): Boolean {
        if (!canOffer(shot.request.playerId)) return false
        requests.addLast(shot)
        pendingPlayers += shot.request.playerId
        return true
    }

    fun poll(): FootballAcceptedShot? {
        val shot = requests.pollFirst() ?: return null
        pendingPlayers -= shot.request.playerId
        return shot
    }

    fun removePlayer(playerId: UUID) {
        if (!pendingPlayers.remove(playerId)) return
        requests.removeIf { it.request.playerId == playerId }
    }

    fun clear() {
        requests.clear()
        pendingPlayers.clear()
    }
}

internal sealed interface FootballKickCooldownResult {
    data object Applied : FootballKickCooldownResult
    data class PlayerCooldown(val remainingMillis: Long) : FootballKickCooldownResult
    data class GlobalCooldown(val remainingMillis: Long) : FootballKickCooldownResult
    data object NoVelocityChange : FootballKickCooldownResult
}

internal class FootballRightClickDeduplicator {
    private companion object {
        const val MAX_ENTITIES_PER_PLAYER_TICK = 8
    }

    data class Claim internal constructor(
        val playerId: UUID,
        val entityId: UUID,
        val playerTick: Int,
        internal val sequence: Long
    )

    private data class EntityStamp(
        val pendingPath: FootballRightClickEventPath?,
        val acceptedActions: Int,
        val sequence: Long
    )

    private data class PlayerStamp(
        val playerTick: Int,
        val entities: LinkedHashMap<UUID, EntityStamp> = linkedMapOf()
    )

    private val stamps = hashMapOf<UUID, PlayerStamp>()
    private var sequenceCounter = 0L

    @Synchronized
    fun begin(
        playerId: UUID,
        entityId: UUID,
        playerTick: Int,
        path: FootballRightClickEventPath
    ): Claim? {
        val playerStamp = stamps[playerId]?.takeIf { it.playerTick == playerTick }
            ?: PlayerStamp(playerTick).also { stamps[playerId] = it }
        val current = playerStamp.entities[entityId]
        if (current?.pendingPath != null && current.pendingPath != path) {
            playerStamp.entities[entityId] = current.copy(pendingPath = null)
            return null
        }

        if (current == null && playerStamp.entities.size >= MAX_ENTITIES_PER_PLAYER_TICK) return null
        val sequence = nextSequence()
        playerStamp.entities[entityId] = EntityStamp(path, current?.acceptedActions ?: 0, sequence)
        return Claim(playerId, entityId, playerTick, sequence)
    }

    @Synchronized
    fun accept(claim: Claim, action: FootballRightClickAction): Boolean {
        val playerStamp = stamps[claim.playerId] ?: return false
        if (playerStamp.playerTick != claim.playerTick) return false
        val current = playerStamp.entities[claim.entityId] ?: return false
        if (current.sequence != claim.sequence || current.acceptedActions and action.mask != 0
        ) return false
        playerStamp.entities[claim.entityId] = current.copy(acceptedActions = current.acceptedActions or action.mask)
        return true
    }

    @Synchronized
    fun removePlayer(playerId: UUID) {
        stamps.remove(playerId)
    }

    @Synchronized
    fun clear() {
        stamps.clear()
    }

    private fun nextSequence(): Long {
        sequenceCounter = if (sequenceCounter == Long.MAX_VALUE) 1L else sequenceCounter + 1L
        return sequenceCounter
    }
}

internal class FootballKickCooldownState {
    var globalUntil: Long = 0L
        private set
    private val playerUntil = hashMapOf<UUID, Long>()

    fun allowed(playerId: UUID, now: Long): Boolean =
        FootballShotCooldown.allowed(now, globalUntil, playerUntil[playerId] ?: 0L)

    fun consumeIfAllowedAndChanged(
        playerId: UUID,
        now: Long,
        settings: FootballShootSettings,
        before: Vector,
        after: Vector
    ): FootballKickCooldownResult {
        if (!FootballKickImpulseRules.changed(before, after)) return FootballKickCooldownResult.NoVelocityChange
        val playerRemaining = (playerUntil(playerId) - now).coerceAtLeast(0L)
        val globalRemaining = (globalUntil - now).coerceAtLeast(0L)
        if (playerRemaining > 0L && playerRemaining >= globalRemaining) {
            return FootballKickCooldownResult.PlayerCooldown(playerRemaining)
        }
        if (globalRemaining > 0L) {
            return FootballKickCooldownResult.GlobalCooldown(globalRemaining)
        }
        globalUntil = FootballShotCooldown.expiresAt(now, settings.globalCooldownTicks)
        playerUntil[playerId] = FootballShotCooldown.expiresAt(now, settings.playerCooldownTicks)
        return FootballKickCooldownResult.Applied
    }

    fun playerUntil(playerId: UUID): Long = playerUntil[playerId] ?: 0L

    fun extendPlayer(playerId: UUID, now: Long, ticks: Long): Long {
        val deadline = maxOf(playerUntil(playerId), FootballShotCooldown.expiresAt(now, ticks))
        if (deadline > now) {
            playerUntil[playerId] = deadline
        } else {
            playerUntil.remove(playerId)
        }
        return deadline
    }

    fun pruneExpired(now: Long) {
        FootballShotCooldown.pruneExpired(playerUntil, now)
    }

    fun removePlayer(playerId: UUID) {
        playerUntil.remove(playerId)
    }

    fun clear() {
        globalUntil = 0L
        playerUntil.clear()
    }
}

internal sealed interface FootballKickAttemptOutcome {
    val shot: FootballAcceptedShot

    data class Applied(override val shot: FootballAcceptedShot) : FootballKickAttemptOutcome
    data class PlayerCooldown(
        override val shot: FootballAcceptedShot,
        val deadlineMillis: Long
    ) : FootballKickAttemptOutcome
    data class GlobalCooldown(
        override val shot: FootballAcceptedShot,
        val deadlineMillis: Long
    ) : FootballKickAttemptOutcome
    data class NoVelocityChange(override val shot: FootballAcceptedShot) : FootballKickAttemptOutcome
    data class LifecycleRejected(override val shot: FootballAcceptedShot) : FootballKickAttemptOutcome
}

internal data class FootballKickBatchResult(
    val velocity: Vector,
    val outcomes: List<FootballKickAttemptOutcome>,
    val lastSuccessfulShot: FootballAcceptedShot?
) {
    val playedShot: Boolean get() = lastSuccessfulShot != null
}

/** Applies one ball tick's immutable claims in queue order. */
internal object FootballKickBatchProcessor {
    fun apply(
        initialVelocity: Vector,
        shots: List<FootballAcceptedShot>,
        nowMillis: Long,
        settings: FootballBallSettings,
        cooldowns: FootballKickCooldownState,
        dispersionSamples: () -> FootballShotDirectionDispersionSamples = {
            val random = ThreadLocalRandom.current()
            FootballShotDirectionDispersionSamples(random.nextDouble(), random.nextDouble())
        },
        accepts: (FootballAcceptedShot) -> Boolean
    ): FootballKickBatchResult {
        var velocity = initialVelocity.clone()
        var lastSuccessful: FootballAcceptedShot? = null
        val outcomes = ArrayList<FootballKickAttemptOutcome>(shots.size)
        shots.forEach { shot ->
            if (!accepts(shot)) {
                outcomes += FootballKickAttemptOutcome.LifecycleRejected(shot)
                return@forEach
            }
            val request = shot.request
            val velocityBeforeShot = velocity.clone()
            val nextVelocity = FootballBallPhysics.addShot(
                velocityBeforeShot,
                request.yaw,
                settings,
                request.action,
                request.hotbarSlot
            )
            when (val result = cooldowns.consumeIfAllowedAndChanged(
                request.playerId,
                nowMillis,
                settings.shoot,
                velocity,
                nextVelocity
            )) {
                FootballKickCooldownResult.Applied -> {
                    velocity = if (FootballShotDirectionDispersion.range(
                            velocityBeforeShot,
                            request.action,
                            settings.shoot.directionDispersion
                        ) == null
                    ) {
                        nextVelocity
                    } else {
                        val baseImpulse = FootballBallPhysics.shotImpulse(
                            request.yaw,
                            settings.shoot,
                            request.action,
                            request.hotbarSlot
                        )
                        val dispersedImpulse = FootballShotDirectionDispersion.apply(
                            baseImpulse,
                            velocityBeforeShot,
                            request.action,
                            settings.shoot.directionDispersion,
                            dispersionSamples()
                        )
                        FootballBallPhysics.addShotImpulse(
                            velocityBeforeShot,
                            dispersedImpulse,
                            settings.physics
                        )
                    }
                    lastSuccessful = shot
                    outcomes += FootballKickAttemptOutcome.Applied(shot)
                }
                is FootballKickCooldownResult.PlayerCooldown -> {
                    outcomes += FootballKickAttemptOutcome.PlayerCooldown(
                        shot,
                        deadline(nowMillis, result.remainingMillis)
                    )
                }
                is FootballKickCooldownResult.GlobalCooldown -> {
                    outcomes += FootballKickAttemptOutcome.GlobalCooldown(
                        shot,
                        deadline(nowMillis, result.remainingMillis)
                    )
                }
                FootballKickCooldownResult.NoVelocityChange -> {
                    outcomes += FootballKickAttemptOutcome.NoVelocityChange(shot)
                }
            }
        }
        return FootballKickBatchResult(velocity, outcomes, lastSuccessful)
    }

    private fun deadline(nowMillis: Long, remainingMillis: Long): Long =
        if (remainingMillis > Long.MAX_VALUE - nowMillis) Long.MAX_VALUE else nowMillis + remainingMillis
}

internal data class FootballKickFeedbackGeneration(
    val playerId: UUID,
    val lifecycleGeneration: Long,
    val playerGeneration: Long
)

internal data class FootballKickFeedbackClaim(
    val generation: FootballKickFeedbackGeneration,
    val sequence: Long
) {
    val playerId: UUID get() = generation.playerId
}

/** A bounded, scheduler-free throttle for kick ActionBars. */
internal class FootballKickFeedbackLimiter {
    private data class Stamp(val untilMillis: Long, val sequence: Long)

    private val stamps = hashMapOf<UUID, Stamp>()
    private val playerGenerations = hashMapOf<UUID, Long>()
    private var lifecycleGeneration = 0L
    private var playerGenerationSequence = 0L
    private var sequence = 0L

    @Synchronized
    fun claim(
        playerId: UUID,
        nowMillis: Long,
        expectedGeneration: FootballKickFeedbackGeneration,
        throttleTicks: Long = 5L
    ): FootballKickFeedbackClaim? {
        if (!isCurrent(expectedGeneration) || expectedGeneration.playerId != playerId) return null
        val current = stamps[playerId]
        if (current != null && current.untilMillis > nowMillis) return null
        sequence = if (sequence == Long.MAX_VALUE) 1L else sequence + 1L
        stamps[playerId] = Stamp(
            FootballShotCooldown.expiresAt(nowMillis, throttleTicks),
            sequence
        )
        return FootballKickFeedbackClaim(expectedGeneration, sequence)
    }

    @Synchronized
    fun accepts(claim: FootballKickFeedbackClaim): Boolean =
        isCurrent(claim.generation) && stamps[claim.playerId]?.sequence == claim.sequence

    @Synchronized
    fun generation(playerId: UUID): FootballKickFeedbackGeneration {
        val playerGeneration = playerGenerations.getOrPut(playerId) {
            playerGenerationSequence = next(playerGenerationSequence)
            playerGenerationSequence
        }
        return FootballKickFeedbackGeneration(playerId, lifecycleGeneration, playerGeneration)
    }

    @Synchronized
    fun isCurrent(expected: FootballKickFeedbackGeneration): Boolean =
        expected.lifecycleGeneration == lifecycleGeneration &&
            playerGenerations[expected.playerId] == expected.playerGeneration

    @Synchronized
    fun removePlayer(playerId: UUID) {
        stamps.remove(playerId)
        playerGenerations.remove(playerId)
    }

    @Synchronized
    fun clear() {
        lifecycleGeneration = next(lifecycleGeneration)
        stamps.clear()
        playerGenerations.clear()
    }

    @Synchronized
    fun size(): Int = stamps.size

    private fun next(value: Long): Long = if (value == Long.MAX_VALUE) 0L else value + 1L
}

internal object FootballKickFeedback {
    fun messageKey(reason: FootballShotRejectReason): String? = when (reason) {
        FootballShotRejectReason.OUT_OF_RANGE -> "ball_kick_too_far"
        else -> null
    }

    fun formatSeconds(remainingMillis: Long): String =
        String.format(Locale.ROOT, "%.1f", remainingMillis.coerceAtLeast(0L) / 1000.0)
}
