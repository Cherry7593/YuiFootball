package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.SoundCategory
import org.bukkit.entity.Player
import org.bukkit.util.Vector
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal data class FootballDashSettings(
    val enabled: Boolean = true,
    val minimumReleaseTicks: Long = 10L,
    val fullChargeTicks: Long = 50L,
    val curveExponent: Double = 2.0,
    val minimumHorizontalImpulse: Double = 0.24,
    val maximumHorizontalImpulse: Double = 0.80,
    val maxHorizontalSpeed: Double = 1.10,
    val requireGround: Boolean = false,
    val allowWhileHolding: Boolean = false,
    val sound: String = "ENTITY_PLAYER_ATTACK_SWEEP",
    val soundVolume: Float = 0.7f,
    val soundPitch: Float = 1.3f,
    val particleCount: Int = 6
)

internal object FootballDashConfigRules {
    fun finite(value: Double, default: Double, minimum: Double, maximum: Double): Double =
        if (value.isFinite()) value.coerceIn(minimum, maximum) else default

    fun normalize(settings: FootballDashSettings): FootballDashSettings {
        val bounded = settings.copy(
            minimumReleaseTicks = settings.minimumReleaseTicks.coerceIn(0L, 1200L),
            fullChargeTicks = settings.fullChargeTicks.coerceIn(1L, 1200L),
            curveExponent = finite(settings.curveExponent, 2.0, 0.1, 8.0),
            minimumHorizontalImpulse = finite(settings.minimumHorizontalImpulse, 0.24, 0.0, 2.0),
            maximumHorizontalImpulse = finite(settings.maximumHorizontalImpulse, 0.80, 0.0, 2.0),
            maxHorizontalSpeed = finite(settings.maxHorizontalSpeed, 1.10, 0.1, 2.0)
        )
        val rawReleaseValid = settings.curveExponent.isFinite() && settings.curveExponent > 0.0 &&
            settings.minimumHorizontalImpulse.isFinite() && settings.maximumHorizontalImpulse.isFinite() &&
            settings.minimumHorizontalImpulse <= settings.maximumHorizontalImpulse
        val boundedReleaseValid = bounded.fullChargeTicks > bounded.minimumReleaseTicks &&
            bounded.minimumHorizontalImpulse <= bounded.maximumHorizontalImpulse
        return if (rawReleaseValid && boundedReleaseValid) bounded else bounded.copy(
            minimumReleaseTicks = 10L,
            fullChargeTicks = 50L,
            curveExponent = 2.0,
            minimumHorizontalImpulse = 0.24,
            maximumHorizontalImpulse = 0.80
        )
    }
}

internal enum class FootballDashVelocityResult { SUCCESS, SPEED_CAP, NO_CHANGE }

internal enum class FootballDashRejection { NONE, GROUND_REQUIRED, HOLDING_BLOCKED, INVALID_STATE }

internal data class FootballDashPlayerState(
    val onGround: Boolean,
    val flying: Boolean = false,
    val gliding: Boolean = false,
    val swimming: Boolean = false,
    val insideVehicle: Boolean = false,
    val spectator: Boolean = false,
    val holding: Boolean = false
)

internal data class FootballDashVelocity(
    val result: FootballDashVelocityResult,
    val velocity: Vector
)

internal data class FootballDashInputSnapshot(
    val forwardAxis: Int,
    val strafeAxis: Int,
    val yaw: Float
)

internal data class FootballDashClaim(
    val generation: Long,
    val input: FootballDashInputSnapshot
)

internal object FootballDashPolicy {
    private const val EPSILON = 1.0e-9

    fun claimsInput(
        fields: Collection<FootballField>,
        location: FootballLocation,
        enabled: Boolean,
        temporaryBallNearby: Boolean = false,
        activeAreaSettings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ): Boolean = enabled && (temporaryBallNearby || fields.any { field ->
        field.enabled && FootballActiveAreaPolicy.contains(field, location, activeAreaSettings)
    })

    fun tracksProgress(
        fields: Collection<FootballField>,
        location: FootballLocation,
        enabled: Boolean,
        temporaryBallNearby: Boolean = false
    ): Boolean = enabled && (temporaryBallNearby || fields.any { field ->
        field.enabled && field.totalArea.contains(location)
    })

    fun rejection(settings: FootballDashSettings, state: FootballDashPlayerState): FootballDashRejection = when {
        state.spectator || state.flying || state.gliding || state.swimming || state.insideVehicle -> FootballDashRejection.INVALID_STATE
        !settings.allowWhileHolding && state.holding -> FootballDashRejection.HOLDING_BLOCKED
        settings.requireGround && !state.onGround -> FootballDashRejection.GROUND_REQUIRED
        else -> FootballDashRejection.NONE
    }

    fun snapshot(
        yaw: Float,
        forward: Boolean,
        backward: Boolean,
        left: Boolean,
        right: Boolean
    ): FootballDashInputSnapshot = FootballDashInputSnapshot(
        forwardAxis = forward.toAxis() - backward.toAxis(),
        strafeAxis = right.toAxis() - left.toAxis(),
        yaw = yaw
    )

    fun acceptsClaim(running: Boolean, currentGeneration: Long, claim: FootballDashClaim): Boolean =
        running && currentGeneration == claim.generation

    fun velocity(
        current: Vector,
        input: FootballDashInputSnapshot,
        impulse: Double,
        maximum: Double
    ): FootballDashVelocity {
        if (!input.yaw.isFinite() || !impulse.isFinite() || !maximum.isFinite() || maximum <= EPSILON ||
            !current.x.isFinite() || !current.y.isFinite() || !current.z.isFinite()
        ) return FootballDashVelocity(FootballDashVelocityResult.NO_CHANGE, current.clone())
        val horizontalSpeed = sqrt(current.x * current.x + current.z * current.z)
        if (horizontalSpeed > maximum + EPSILON) {
            return FootballDashVelocity(FootballDashVelocityResult.SPEED_CAP, current.clone())
        }
        if (impulse <= EPSILON) {
            return FootballDashVelocity(FootballDashVelocityResult.NO_CHANGE, current.clone())
        }

        var forwardAxis = input.forwardAxis.coerceIn(-1, 1).toDouble()
        val strafeAxis = input.strafeAxis.coerceIn(-1, 1).toDouble()
        if (forwardAxis == 0.0 && strafeAxis == 0.0) forwardAxis = 1.0

        val radians = Math.toRadians(input.yaw.toDouble())
        var directionX = -sin(radians) * forwardAxis - cos(radians) * strafeAxis
        var directionZ = cos(radians) * forwardAxis - sin(radians) * strafeAxis
        val directionLength = sqrt(directionX * directionX + directionZ * directionZ)
        if (!directionLength.isFinite() || directionLength <= EPSILON) {
            return FootballDashVelocity(FootballDashVelocityResult.NO_CHANGE, current.clone())
        }
        directionX /= directionLength
        directionZ /= directionLength

        val alignedSpeed = max(current.x * directionX + current.z * directionZ, 0.0)
        val targetSpeed = min(alignedSpeed + impulse, maximum)
        val x = directionX * targetSpeed
        val z = directionZ * targetSpeed
        val differenceSquared = (x - current.x) * (x - current.x) + (z - current.z) * (z - current.z)
        if (differenceSquared <= EPSILON * EPSILON) {
            val result = if (horizontalSpeed >= maximum - EPSILON) {
                FootballDashVelocityResult.SPEED_CAP
            } else {
                FootballDashVelocityResult.NO_CHANGE
            }
            return FootballDashVelocity(result, current.clone())
        }
        return FootballDashVelocity(FootballDashVelocityResult.SUCCESS, Vector(x, current.y, z))
    }

    private fun Boolean.toAxis(): Int = if (this) 1 else 0
}

internal enum class FootballDashReleaseResult { ARMED, TOO_EARLY, RELEASE }

internal data class FootballDashRelease(
    val result: FootballDashReleaseResult,
    val elapsedMillis: Long = 0L,
    val impulse: Double = 0.0
)

internal data class FootballDashProgressView(
    val generation: Long,
    val elapsedTicks: Long,
    val progress: Double,
    val full: Boolean
)

internal object FootballDashProgressPolicy {
    fun view(
        generation: Long,
        startedAtMillis: Long?,
        nowMillis: Long,
        fullChargeTicks: Long
    ): FootballDashProgressView? {
        if (startedAtMillis == null || fullChargeTicks <= 0L) return null
        val elapsedTicks = ((nowMillis - startedAtMillis).coerceAtLeast(0L) / 50L)
        val progress = (elapsedTicks.toDouble() / fullChargeTicks.toDouble()).coerceIn(0.0, 1.0)
        return FootballDashProgressView(
            generation = generation,
            elapsedTicks = elapsedTicks,
            progress = progress,
            full = elapsedTicks >= fullChargeTicks
        )
    }
}

internal class FootballDashRhythm {
    private val lastPressByPlayer = ConcurrentHashMap<UUID, Long>()

    fun enter(playerId: UUID, nowMillis: Long) {
        lastPressByPlayer.putIfAbsent(playerId, nowMillis)
    }

    fun press(playerId: UUID, nowMillis: Long, settings: FootballDashSettings): FootballDashRelease {
        val previous = lastPressByPlayer.put(playerId, nowMillis)
            ?: return FootballDashRelease(FootballDashReleaseResult.ARMED)
        val elapsedMillis = (nowMillis - previous).coerceAtLeast(0L)
        val minimumMillis = settings.minimumReleaseTicks * 50L
        if (elapsedMillis < minimumMillis) {
            return FootballDashRelease(FootballDashReleaseResult.TOO_EARLY, elapsedMillis)
        }
        val fullMillis = settings.fullChargeTicks * 50L
        val progress = if (elapsedMillis >= fullMillis) {
            1.0
        } else {
            (elapsedMillis - minimumMillis).toDouble() / (fullMillis - minimumMillis).toDouble()
        }
        val impulse = settings.minimumHorizontalImpulse +
            (settings.maximumHorizontalImpulse - settings.minimumHorizontalImpulse) *
            progress.coerceIn(0.0, 1.0).pow(settings.curveExponent)
        return FootballDashRelease(FootballDashReleaseResult.RELEASE, elapsedMillis, impulse)
    }

    fun remove(playerId: UUID) {
        lastPressByPlayer.remove(playerId)
    }

    fun startedAt(playerId: UUID): Long? = lastPressByPlayer[playerId]

    fun clear() {
        lastPressByPlayer.clear()
    }

    fun size(): Int = lastPressByPlayer.size
}

internal class FootballDashService(private val module: FootballModule) {
    private val lifecycleLock = Any()
    private val rhythm = FootballDashRhythm()
    private val generation = AtomicLong()
    @Volatile private var settings = FootballDashSettings(enabled = false)
    @Volatile private var running = false

    fun start(settings: FootballDashSettings) {
        synchronized(lifecycleLock) {
            rhythm.clear()
            this.settings = FootballDashConfigRules.normalize(settings)
            generation.incrementAndGet()
            running = true
        }
        module.initializeOnlineDashPlayers()
    }

    fun stop() {
        synchronized(lifecycleLock) {
            running = false
            generation.incrementAndGet()
            rhythm.clear()
        }
    }

    fun removePlayer(playerId: UUID) {
        rhythm.remove(playerId)
    }

    fun progress(
        playerId: UUID,
        location: org.bukkit.Location,
        gameMode: GameMode,
        nowMillis: Long = System.nanoTime() / 1_000_000L
    ): FootballDashProgressView? {
        val current = settings
        val expectedGeneration = generation.get()
        if (!running || gameMode == GameMode.SPECTATOR || !FootballDashPolicy.claimsInput(
                module.fields().values,
                FootballLocation.from(location),
                current.enabled,
                module.hasTemporaryBallNear(location)
            )
        ) return null
        val view = FootballDashProgressPolicy.view(
            expectedGeneration,
            rhythm.startedAt(playerId),
            nowMillis,
            current.fullChargeTicks
        )
        return view?.takeIf { isCurrent(it.generation) }
    }

    fun updateLocation(playerId: UUID, location: org.bukkit.Location) {
        val current = settings
        val tracksProgress = running && FootballDashPolicy.tracksProgress(
                module.fields().values,
                FootballLocation.from(location),
                current.enabled,
                module.hasTemporaryBallNear(location)
            )
        if (tracksProgress) {
            rhythm.enter(playerId, System.nanoTime() / 1_000_000L)
        } else {
            rhythm.remove(playerId)
        }
    }

    fun claimInput(player: Player): FootballDashClaim? {
        val current = settings
        val expectedGeneration = generation.get()
        val location = player.location
        val claimed = running && FootballDashPolicy.claimsInput(
            module.fields().values,
            FootballLocation.from(location),
            current.enabled,
            module.hasTemporaryBallNear(location),
            module.currentActiveAreaSettings()
        )
        if (!claimed || !isCurrent(expectedGeneration)) return null
        val input = player.currentInput
        return FootballDashClaim(
            expectedGeneration,
            FootballDashPolicy.snapshot(
                yaw = location.yaw,
                forward = input.isForward,
                backward = input.isBackward,
                left = input.isLeft,
                right = input.isRight
            )
        ).takeIf { FootballDashPolicy.acceptsClaim(running, generation.get(), it) }
    }

    fun submit(playerId: UUID, claim: FootballDashClaim) {
        if (!FootballDashPolicy.acceptsClaim(running, generation.get(), claim)) return
        module.runPlayerIfOnline(playerId) { player -> attempt(player, claim) }
    }

    private fun attempt(player: Player, claim: FootballDashClaim) {
        val expectedGeneration = claim.generation
        val current = settings
        if (!isCurrent(expectedGeneration) || !FootballDashPolicy.claimsInput(
                module.fields().values,
                FootballLocation.from(player.location),
                current.enabled,
                module.hasTemporaryBallNear(player.location),
                module.currentActiveAreaSettings()
            )
        ) return

        val nowMillis = System.nanoTime() / 1_000_000L
        val release = synchronized(lifecycleLock) {
            if (!isCurrent(expectedGeneration)) return
            rhythm.press(player.uniqueId, nowMillis, current)
        }
        val rejection = FootballDashPolicy.rejection(current, FootballDashPlayerState(
            onGround = player.isOnGround,
            flying = player.isFlying,
            gliding = player.isGliding,
            swimming = player.isSwimming,
            insideVehicle = player.isInsideVehicle,
            spectator = player.gameMode == GameMode.SPECTATOR,
            holding = module.isBallHeldBy(player.uniqueId)
        ))
        when (rejection) {
            FootballDashRejection.GROUND_REQUIRED -> feedback(player, expectedGeneration, "dash_ground_required")
            FootballDashRejection.HOLDING_BLOCKED -> feedback(player, expectedGeneration, "dash_holding_blocked")
            FootballDashRejection.INVALID_STATE -> feedback(player, expectedGeneration, "dash_invalid_state")
            FootballDashRejection.NONE -> Unit
        }
        if (rejection != FootballDashRejection.NONE) return
        if (release.result != FootballDashReleaseResult.RELEASE) return

        val velocity = FootballDashPolicy.velocity(
            player.velocity,
            claim.input,
            release.impulse,
            current.maxHorizontalSpeed
        )
        when (velocity.result) {
            FootballDashVelocityResult.SPEED_CAP -> {
                feedback(player, expectedGeneration, "dash_speed_cap")
                return
            }
            FootballDashVelocityResult.NO_CHANGE -> {
                feedback(player, expectedGeneration, "dash_invalid_state")
                return
            }
            FootballDashVelocityResult.SUCCESS -> Unit
        }

        val applied = synchronized(lifecycleLock) {
            if (!isCurrent(expectedGeneration)) false else {
                player.velocity = velocity.velocity
                true
            }
        }
        if (applied) playSuccessFeedback(player, current, expectedGeneration)
    }

    private fun feedback(
        player: Player,
        expectedGeneration: Long,
        key: String,
        vararg replacements: Pair<String, String>
    ) {
        synchronized(lifecycleLock) {
            if (isCurrent(expectedGeneration)) {
                module.submitFootballActionBarTransient(player.uniqueId, key, *replacements)
            }
        }
    }

    private fun playSuccessFeedback(
        player: Player,
        settings: FootballDashSettings,
        expectedGeneration: Long
    ) {
        synchronized(lifecycleLock) {
            if (!isCurrent(expectedGeneration)) return
            resolveSound(settings.sound)?.let { sound ->
                runCatching {
                    player.playSound(player.location, sound, SoundCategory.PLAYERS, settings.soundVolume, settings.soundPitch)
                }
            }
            if (settings.particleCount <= 0) return
            val feet = player.location.clone().add(0.0, 0.1, 0.0)
            runCatching {
                player.world.spawnParticle(
                    Particle.DUST, feet, settings.particleCount, 0.25, 0.05, 0.25, 0.01,
                    Particle.DustOptions(module.dashParticleColor(player.uniqueId, FootballLocation.from(player.location)), 1.0f)
                )
            }
        }
    }

    private fun resolveSound(raw: String): Sound? {
        val key = NamespacedKey.fromString(raw.lowercase())
        return key?.let(Registry.SOUNDS::get) ?: runCatching { Sound.valueOf(raw.uppercase()) }.getOrNull()
    }

    private fun isCurrent(expectedGeneration: Long): Boolean = running && generation.get() == expectedGeneration

}
