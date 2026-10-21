package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.SoundCategory
import org.bukkit.World
import net.kyori.adventure.text.Component
import org.bukkit.command.CommandSender
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.profile.PlayerProfile
import org.bukkit.event.entity.EntityRemoveEvent
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

private val FOOTBALL_PLAYER_NAME_PATTERN = Regex("[A-Za-z0-9_]{1,16}")

internal class FootballModule(private val plugin: YuiFootballPlugin) {
    internal fun sharedTextRenderer(): TextRenderer = plugin.textRenderer

    private val registeredListeners = mutableListOf<Listener>()
    @Volatile
    private var enabled = false

    private lateinit var repository: FootballFieldRepository
    private lateinit var selectionService: FootballSelectionService
    private lateinit var gui: FootballFieldGui
    private lateinit var effects: FootballEffectsService
    private lateinit var ballRenderer: FootballBallRenderer
    private lateinit var ballService: FootballBallLifecycleService
    private lateinit var feedbackService: FootballFeedbackService
    private lateinit var dashService: FootballDashService
    private lateinit var fieldMutations: FootballFieldMutationCoordinator
    private lateinit var ballListener: FootballBallListener
    private lateinit var matchService: FootballMatchService
    private lateinit var matchGui: FootballMatchGui
    private lateinit var matchPresentation: FootballMatchPresentation
    private val fieldSkinRequests = FootballFieldSkinRequests()
    private var matchTask: ScheduledTask? = null
    private val candidateTokens = ConcurrentHashMap<FootballFieldId, AtomicLong>()
    private val kickFeedbackLimiter = FootballKickFeedbackLimiter()
    @Volatile
    private var protectionReady = false
    @Volatile
    private var ballSettings = FootballBallSettings()
    @Volatile
    private var activeAreaSettings = FootballActiveAreaSettings()
    private var dashSettings = FootballDashSettings()
    @Volatile
    private var matchSettings = FootballMatchSettings()

    /** 读取配置并启动全部服务；中途失败时回滚已启动的任务与监听器后抛出。 */
    fun enable() {
        loadConfig()
        try {
            doEnable()
            enabled = true
        } catch (error: Exception) {
            runCatching { doDisable() }.exceptionOrNull()?.let(error::addSuppressed)
            unregisterListeners()
            throw error
        }
    }

    fun disable() {
        enabled = false
        try {
            doDisable()
        } finally {
            unregisterListeners()
        }
    }

    /** 重新读取 config.yml / messages.yml 与球场文件；未完成的创建、比赛会被取消。 */
    fun reload() {
        plugin.reloadFiles()
        loadConfig()
        doReload()
    }

    fun isEnabled(): Boolean = enabled

    private fun loadConfig() {
        activeAreaSettings = FootballActiveAreaSettings(
            horizontalMargin = FootballActiveAreaConfigRules.horizontalMargin(
                getConfigDouble(
                    "field-active-area.horizontal-margin",
                    FootballActiveAreaConfigRules.DEFAULT_HORIZONTAL_MARGIN.toDouble()
                )
            )
        )
        ballSettings = FootballBallSettings(
            material = getConfigString("ball.render.material", "PLAYER_HEAD"),
            skinBase64 = getConfigString("ball.render.skin-base64", FootballBallSettings.DEFAULT_SKIN_BASE64),
            diameter = finiteConfigDouble("ball.render.diameter", 0.8, 0.1, 4.0),
            visualScale = finiteConfigDouble("ball.render.visual-scale", 0.94, 0.5, 1.5),
            viewRange = finiteConfigDouble("ball.render.view-range", 1.0, 0.1, 4.0).toFloat(),
            rollingEnabled = getConfigBoolean("ball.render.rolling-enabled", true),
            rollingSpeedMultiplier = finiteConfigDouble("ball.render.rolling-speed-multiplier", 1.0, 0.0, 4.0),
            recoveryDelayTicks = getConfigLong("ball.recovery-delay-ticks", 20L).coerceIn(1L, 200L),
            physics = FootballPhysicsSettings(
                gravity = finiteConfigDouble("physics.gravity", 0.07, 0.0, 1.0),
                groundFriction = finiteConfigDouble("physics.ground-friction", 0.04, 0.0, 1.0),
                airDrag = finiteConfigDouble("physics.air-drag", 0.002, 0.0, 1.0),
                wallBounce = finiteConfigDouble("physics.wall-bounce", 0.70, 0.0, 1.0),
                groundBounce = finiteConfigDouble("physics.ground-bounce", 0.50, 0.0, 1.0),
                restSpeed = finiteConfigDouble("physics.rest-speed", 0.02, 0.001, 0.5),
                maxSpeed = finiteConfigDouble("physics.max-speed", 2.5, 0.1, 10.0),
                maxUpwardSpeed = finiteConfigDouble("physics.max-upward-speed", 1.2, 0.1, 5.0),
                maxStepDistance = finiteConfigDouble("physics.max-step-distance", 0.2, 0.05, 0.5)
            ),
            movement = FootballMovementSettings(
                walkImpulse = finiteConfigDouble("movement.walk-impulse", 0.08, 0.0, 2.0),
                sprintImpulse = finiteConfigDouble("movement.sprint-impulse", 0.14, 0.0, 2.0),
                playerRadius = finiteConfigDouble("movement.player-radius", 0.3, 0.1, 1.0),
                playerHeight = finiteConfigDouble("movement.player-height", 1.8, 0.5, 3.0),
                controlSpeedMultiplier = finiteConfigDouble("movement.control-speed-multiplier", 1.0, 0.0, 2.0),
                controlMaxSpeedChange = finiteConfigDouble("movement.control-max-speed-change", 0.12, 0.0, 1.0)
            ),
            stopping = FootballStoppingSettings(
                enabled = getConfigBoolean("stopping.enabled", true),
                maxBallCenterHeight = FootballStoppingConfigRules.nonNegativeFinite(
                    getConfigDouble("stopping.max-ball-center-height", 0.9), 0.9, 3.0
                ),
                maxGroundDrop = FootballStoppingConfigRules.nonNegativeFinite(
                    getConfigDouble("stopping.max-ground-drop", 1.0), 1.0, 8.0
                )
            ),
            shoot = FootballShootSettings(
                splitControlsEnabled = getConfigBoolean("shoot.split-controls-enabled", true),
                horizontalImpulse = FootballKickConfigRules.impulse(
                    getConfigDouble("shoot.horizontal-impulse", 0.90), 0.90, 5.0
                ),
                verticalImpulse = FootballKickConfigRules.impulse(
                    getConfigDouble("shoot.vertical-impulse", 0.42), 0.42, 3.0
                ),
                passHorizontalMultiplier = FootballShootConfigRules.unitMultiplier(
                    getConfigDouble("shoot.pass-horizontal-multiplier", 0.60), 0.60
                ),
                passVerticalMultiplier = FootballShootConfigRules.unitMultiplier(
                    getConfigDouble("shoot.pass-vertical-multiplier", 0.45), 0.45
                ),
                pass = loadKickProfile("shoot.pass", 0.54, 0.03, 0.72, 0.05),
                powerShot = loadKickProfile("shoot.power-shot", 0.98, 0.55, 1.10, 0.68),
                directionDispersion = FootballShotDirectionDispersionConfigRules.resolve(
                    enabled = getConfigBoolean("shoot.direction-dispersion.enabled", true),
                    startHorizontalSpeed = getConfigDouble(
                        "shoot.direction-dispersion.start-horizontal-speed",
                        FootballShotDirectionDispersionSettings.DEFAULT_START_HORIZONTAL_SPEED
                    ),
                    fullHorizontalSpeed = getConfigDouble(
                        "shoot.direction-dispersion.full-horizontal-speed",
                        FootballShotDirectionDispersionSettings.DEFAULT_FULL_HORIZONTAL_SPEED
                    ),
                    minimumAngleDegrees = getConfigDouble(
                        "shoot.direction-dispersion.minimum-angle-degrees",
                        FootballShotDirectionDispersionSettings.DEFAULT_MINIMUM_ANGLE_DEGREES
                    ),
                    maximumAngleDegrees = getConfigDouble(
                        "shoot.direction-dispersion.maximum-angle-degrees",
                        FootballShotDirectionDispersionSettings.DEFAULT_MAXIMUM_ANGLE_DEGREES
                    ),
                    curveExponent = getConfigDouble(
                        "shoot.direction-dispersion.curve-exponent",
                        FootballShotDirectionDispersionSettings.DEFAULT_CURVE_EXPONENT
                    ),
                    powerShotBaseMinimumAngleDegrees = getConfigDouble(
                        "shoot.direction-dispersion.power-shot-base-minimum-angle-degrees",
                        FootballShotDirectionDispersionSettings.DEFAULT_POWER_SHOT_BASE_MINIMUM_ANGLE_DEGREES
                    ),
                    powerShotBaseMaximumAngleDegrees = getConfigDouble(
                        "shoot.direction-dispersion.power-shot-base-maximum-angle-degrees",
                        FootballShotDirectionDispersionSettings.DEFAULT_POWER_SHOT_BASE_MAXIMUM_ANGLE_DEGREES
                    )
                ),
                range = finiteConfigDouble("shoot.range", 4.5, 1.0, 8.0),
                playerCooldownTicks = getConfigLong("shoot.player-cooldown-ticks", 20L).coerceIn(0L, 40L),
                globalCooldownTicks = getConfigLong("shoot.global-cooldown-ticks", 0L).coerceIn(0L, 20L),
                hitboxWidth = finiteConfigDouble("shoot.hitbox-width", 1.10, 0.2, 3.0).toFloat(),
                hitboxHeight = finiteConfigDouble("shoot.hitbox-height", 1.10, 0.2, 3.0).toFloat()
            ),
            holding = FootballHoldingSettings(
                enabled = getConfigBoolean("holding.enabled", true),
                requiredItem = FootballKickConfigRules.requiredItem(
                    getConfigString("holding.required-item", "BRUSH")
                ) { material -> material.isItem && !material.isAir },
                range = finiteConfigDouble("holding.range", 2.0, 0.1, 4.5),
                forwardOffset = finiteConfigDouble("holding.forward-offset", 0.7, 0.1, 2.0),
                heightOffset = finiteConfigDouble("holding.height-offset", 2.2, 0.1, 3.0)
            ),
            sound = FootballKickSoundSettings(
                sound = getConfigString("sound.kick", "ENTITY_PLAYER_ATTACK_STRONG"),
                volume = finiteConfigDouble("sound.volume", 0.8, 0.0, 4.0).toFloat(),
                pitch = finiteConfigDouble("sound.pitch", 0.9, 0.5, 2.0).toFloat()
            ),
            testBall = FootballTemporaryBallSettings(
                idleTimeoutTicks = FootballTemporaryBallConfigRules.idleTimeoutTicks(
                    getConfigLong("test-ball.idle-timeout-ticks", FootballTemporaryBallSettings.DEFAULT_IDLE_TIMEOUT_TICKS)
                )
            ),
            recovery = FootballRecoverySettings(
                totalAreaOutsideTicks = getConfigInt("recovery.total-area-outside-ticks", 60).coerceIn(1, 1200),
                playAreaOutsideTicks = getConfigInt("recovery.play-area-outside-ticks", 100).coerceIn(100, 1200),
                stillTicks = getConfigLong("recovery.still-ticks", 600L).coerceIn(20L, 72_000L),
                stuckTicks = getConfigInt("recovery.stuck-ticks", 100).coerceIn(20, 1200),
                stuckProgressDistance = finiteConfigDouble("recovery.stuck-progress-distance", 0.05, 0.001, 1.0),
                spawnSafeRadius = finiteConfigDouble("recovery.spawn-safe-radius", 1.0, 0.0, 16.0)
            ),
            goal = FootballGoalSettings(
                resetDelayTicks = getConfigLong("goal.reset-delay-ticks", 60L).coerceIn(1L, 1200L)
            ),
            feedback = FootballFeedbackSettings(
                actionBarEnabled = getConfigBoolean("feedback.actionbar-enabled", true),
                actionBarPeriodTicks = getConfigLong("feedback.actionbar-period-ticks", 5L).coerceIn(1L, 200L),
                goalSound = getConfigString("feedback.goal-sound", "ENTITY_PLAYER_LEVELUP"),
                goalSoundVolume = finiteConfigDouble("feedback.goal-sound-volume", 1.0, 0.0, 4.0).toFloat(),
                goalSoundPitch = finiteConfigDouble("feedback.goal-sound-pitch", 1.0, 0.5, 2.0).toFloat(),
                goalParticle = getConfigString("feedback.goal-particle", "FIREWORK"),
                goalParticleCount = getConfigInt("feedback.goal-particle-count", 24).coerceIn(0, 200),
                titleFadeInTicks = getConfigLong("feedback.title-fade-in-ticks", 5L).coerceIn(0L, 200L),
                titleStayTicks = getConfigLong("feedback.title-stay-ticks", 40L).coerceIn(1L, 1200L),
                titleFadeOutTicks = getConfigLong("feedback.title-fade-out-ticks", 10L).coerceIn(0L, 200L)
            )
        )
        dashSettings = FootballDashConfigRules.normalize(FootballDashSettings(
            enabled = getConfigBoolean("player-abilities.dash.enabled", true),
            minimumReleaseTicks = getConfigLong("player-abilities.dash.minimum-release-ticks", 10L),
            fullChargeTicks = getConfigLong("player-abilities.dash.full-charge-ticks", 50L),
            curveExponent = getConfigDouble("player-abilities.dash.curve-exponent", 2.0),
            minimumHorizontalImpulse = getConfigDouble(
                "player-abilities.dash.minimum-horizontal-impulse", 0.24
            ),
            maximumHorizontalImpulse = getConfigDouble(
                "player-abilities.dash.maximum-horizontal-impulse", 0.80
            ),
            maxHorizontalSpeed = getConfigDouble("player-abilities.dash.max-horizontal-speed", 1.10),
            requireGround = getConfigBoolean("player-abilities.dash.require-ground", false),
            allowWhileHolding = getConfigBoolean("player-abilities.dash.allow-while-holding", false),
            sound = getConfigString("player-abilities.dash.sound", "ENTITY_PLAYER_ATTACK_SWEEP"),
            soundVolume = FootballDashConfigRules.finite(
                getConfigDouble("player-abilities.dash.sound-volume", 0.7), 0.7, 0.0, 4.0
            ).toFloat(),
            soundPitch = FootballDashConfigRules.finite(
                getConfigDouble("player-abilities.dash.sound-pitch", 1.3), 1.3, 0.5, 2.0
            ).toFloat(),
            particleCount = getConfigInt("player-abilities.dash.particle-count", 6).coerceIn(0, 100)
        ))
        val matchColors = getConfigStringList("match.colors").mapNotNull(FootballMatchColor::parse).distinct()
            .takeIf { it.size >= 2 } ?: FootballMatchColor.entries
        matchSettings = FootballMatchSettings(
            defaultDurationSeconds = getConfigLong("match.default-duration-seconds", 600L).coerceIn(60L, 10_800L),
            minDurationSeconds = getConfigLong("match.min-duration-seconds", 60L).coerceIn(10L, 3_600L),
            maxDurationSeconds = getConfigLong("match.max-duration-seconds", 10_800L).coerceIn(60L, 86_400L),
            countdownSeconds = getConfigLong("match.countdown-seconds", 3L).coerceIn(1L, 30L),
            decisionSeconds = getConfigLong("match.decision-seconds", 60L).coerceIn(10L, 300L),
            minAddedSeconds = getConfigLong("match.min-added-seconds", 60L).coerceIn(1L, 600L),
            maxAddedSeconds = getConfigLong("match.max-added-seconds", 1_800L).coerceIn(60L, 7_200L),
            maxTotalAddedSeconds = getConfigLong("match.max-total-added-seconds", 3_600L).coerceIn(60L, 21_600L),
            maxTeamNameLength = getConfigInt("match.max-team-name-length", 16).coerceIn(1, 32),
            refereeBroadcastMaxLength = getConfigInt("match.referee-broadcast-max-length", 80).coerceIn(20, 200),
            bossBarPeriodTicks = getConfigLong("match.bossbar-period-ticks", 5L).coerceIn(1L, 40L),
            readyNameLimit = getConfigInt("match.ready-name-limit", 3).coerceIn(1, 8),
            readyDeadZone = finiteConfigDouble("match.ready-dead-zone", 0.25, 0.0, 2.0),
            readyBelowGroundTolerance = finiteConfigDouble("match.ready-below-ground-tolerance", 2.0, 0.0, 3.0),
            readyAboveGroundTolerance = finiteConfigDouble("match.ready-above-ground-tolerance", 3.0, 0.5, 8.0),
            statusBroadcastSeconds = getConfigLong("match.status-broadcast-seconds", 60L).coerceIn(30L, 600L),
            countdownTickSound = getConfigString("match.countdown.tick-sound", "BLOCK_NOTE_BLOCK_HAT"),
            countdownKickoffSound = getConfigString("match.countdown.kickoff-sound", "BLOCK_NOTE_BLOCK_PLING"),
            countdownSoundVolume = finiteConfigDouble("match.countdown.sound-volume", 0.8, 0.0, 1.0).toFloat(),
            countdownBasePitch = finiteConfigDouble("match.countdown.base-pitch", 0.9, 0.5, 2.0).toFloat(),
            countdownPitchStep = finiteConfigDouble("match.countdown.pitch-step", 0.2, 0.0, 0.5).toFloat(),
            countdownKickoffPitch = finiteConfigDouble("match.countdown.kickoff-pitch", 1.2, 0.5, 2.0).toFloat(),
            resultDisplaySeconds = getConfigLong("match.result-display-seconds", 10L).coerceIn(1L, 60L),
            colors = matchColors
        ).let { loaded ->
            loaded.copy(
                maxDurationSeconds = loaded.maxDurationSeconds.coerceAtLeast(loaded.minDurationSeconds),
                defaultDurationSeconds = loaded.defaultDurationSeconds.coerceIn(loaded.minDurationSeconds, loaded.maxDurationSeconds),
                maxAddedSeconds = loaded.maxAddedSeconds.coerceAtLeast(loaded.minAddedSeconds),
                maxTotalAddedSeconds = loaded.maxTotalAddedSeconds.coerceAtLeast(loaded.minAddedSeconds)
            )
        }
    }

    private fun doEnable() {
        protectionReady = false
        kickFeedbackLimiter.clear()
        repository = FootballFieldRepository(plugin.dataFolder, ::logWarning)
        repository.reload()
        fieldMutations = FootballFieldMutationCoordinator(
            repository = repository,
            onReconcileFailure = ::recoverBallFieldReconciliation,
            reconcile = ::reconcileBallField
        )
        ballRenderer = FootballBallRenderer(this)
        feedbackService = FootballFeedbackService(this)
        ballService = FootballBallLifecycleService(this, ballRenderer)
        matchPresentation = FootballMatchPresentation(this)
        matchService = FootballMatchService(matchSettings, listener = object : FootballMatchListener {
            override fun onMatchChanged(snapshot: FootballMatchSnapshot) {
                matchPresentation.refresh(matchService.snapshots())
            }

            override fun onMatchLockChanged(fieldId: FootballFieldId, generation: Long, locked: Boolean) {
                if (::ballService.isInitialized) ballService.setMatchLock(fieldId, generation, locked)
            }

            override fun onMatchKickoff(fieldId: FootballFieldId, generation: Long) {
                if (!matchService.accepts(fieldId, generation)) return
                resetBall(fieldId).onFailure { matchService.clear(fieldId) }
                matchService.snapshot(fieldId)?.let(matchPresentation::announceKickoff)
            }

            override fun onMatchCountdown(fieldId: FootballFieldId, generation: Long, seconds: Int) {
                if (matchService.generation(fieldId) == generation) matchPresentation.announceCountdown(fieldId, generation, seconds)
            }

            override fun onMatchStatus(snapshot: FootballMatchSnapshot) {
                matchPresentation.announceStatus(snapshot)
            }

            override fun onMatchFinished(result: FootballMatchResult) {
                matchPresentation.announceResult(result)
            }

            override fun onMatchCleared(fieldId: FootballFieldId) {
                matchPresentation.clearField(fieldId)
            }
        })
        dashService = FootballDashService(this)
        selectionService = FootballSelectionService(this).also { it.start() }
        gui = FootballFieldGui(this)
        matchGui = FootballMatchGui(this)
        effects = FootballEffectsService(this).also { it.start() }
        feedbackService.start(ballSettings.feedback)
        ballService.start(repository.snapshot().values, ballSettings)
        dashService.start(dashSettings)
        matchTask = runGlobalTimer(1L, matchSettings.bossBarPeriodTicks) {
            matchService.tick()
            matchService.snapshots().filter { it.phase == FootballMatchPhase.PREPARING }.forEach { collectMatchCandidates(it.fieldId) }
            matchPresentation.refresh(matchService.snapshots())
        }
        captureOnlinePlayers()
        registerListener(selectionService)
        registerListener(gui)
        registerListener(matchGui)
        ballListener = FootballBallListener(this)
        registerListener(ballListener)
        // Register last and use a module-level supplier so even a failed/retried enable cannot retain an old repository.
        registerListener(FootballBlockBreakProtectionService(
            activeAreaSettings = ::currentActiveAreaSettings,
            fields = ::currentProtectionFields
        ))
        protectionReady = true
    }

    private fun doReload() {
        if (!::repository.isInitialized) return
        fieldSkinRequests.clear()
        withFootballInputsPaused {
            matchService.clearAll()
            candidateTokens.clear()
            matchService.updateSettings(matchSettings)
            val loaded = repository.reload()
            feedbackService.start(ballSettings.feedback)
            ballService.reload(loaded.values, ballSettings)
            captureOnlinePlayers()
        }
    }

    // 全程有 isInitialized/null 守卫，对 doEnable 中途失败的半初始化状态安全幂等。
    private fun doDisable() {
        protectionReady = false
        fieldSkinRequests.clear()
        if (::ballListener.isInitialized) ballListener.clearTransientInputs()
        else kickFeedbackLimiter.clear()
        val stopServices = {
            matchTask?.cancel()
            matchTask = null
            if (::matchService.isInitialized) matchService.clearAll()
            candidateTokens.clear()
            if (::matchPresentation.isInitialized) matchPresentation.clear()
            if (::selectionService.isInitialized) selectionService.stop()
            if (::effects.isInitialized) effects.stop()
            if (::feedbackService.isInitialized) feedbackService.stop()
            if (::dashService.isInitialized) dashService.stop()
            if (::ballService.isInitialized) ballService.stop()
        }
        if (::fieldMutations.isInitialized) fieldMutations.serialized(stopServices) else stopServices()
    }

    fun plugin(): YuiFootballPlugin = plugin
    fun fields() = repository.snapshot()
    fun field(id: FootballFieldId) = repository.get(id)
    fun fieldExists(id: FootballFieldId) = repository.exists(id)
    fun fieldIds() = repository.ids()
    fun createField(field: FootballField) = fieldMutations.create(field)
    fun updateField(id: FootballFieldId, transform: (FootballField) -> FootballField) =
        fieldMutations.update(id, transform)
    fun archiveField(id: FootballFieldId) =
        fieldSkinRequests.invalidate(id).let { fieldMutations.archive(id) }
    fun disableAndArchiveField(id: FootballFieldId): Result<java.io.File> = runCatching {
        fieldSkinRequests.invalidate(id)
        fieldMutations.disableAndArchive(id).getOrThrow()
    }

    private fun <T> withFootballInputsPaused(action: () -> T): T = fieldMutations.serialized {
        var dashStopped = false
        var selectionStopped = false
        var primaryFailure: Throwable? = null
        try {
            if (::ballListener.isInitialized) ballListener.clearTransientInputs()
            dashService.stop()
            dashStopped = true
            selectionService.stop()
            selectionStopped = true
            action()
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            if (::ballListener.isInitialized) ballListener.clearTransientInputs()
            var restartFailure: Throwable? = null
            if (selectionStopped) {
                runCatching { selectionService.start() }.onFailure { restartFailure = it }
            }
            if (dashStopped) {
                runCatching { dashService.start(dashSettings) }.onFailure { error ->
                    restartFailure?.addSuppressed(error) ?: run { restartFailure = error }
                }
            }
            restartFailure?.let { error ->
                primaryFailure?.addSuppressed(error) ?: throw error
            }
        }
    }
    fun selection() = selectionService
    fun matches() = matchService

    fun collectMatchCandidates(fieldId: FootballFieldId, complete: ((FootballMatchRoster) -> Unit)? = null) {
        val snapshot = matchService.snapshot(fieldId)?.takeIf { it.phase == FootballMatchPhase.PREPARING } ?: return
        val field = field(fieldId) ?: return
        val token = candidateTokens.computeIfAbsent(fieldId) { AtomicLong() }.incrementAndGet()
        val ids = onlinePlayerIds()
        if (ids.isEmpty()) {
            val roster = FootballMatchRoster()
            if (candidateTokens[fieldId]?.get() == token) matchService.updateCandidates(fieldId, snapshot.generation, roster)
            complete?.invoke(roster)
            return
        }
        val remaining = AtomicInteger(ids.size)
        val finalized = AtomicBoolean()
        val samples = java.util.Collections.synchronizedList(mutableListOf<FootballReadyPlayerSample>())
        val fieldRevision = field.hashCode()
        val finalizeRoster = {
            if (finalized.compareAndSet(false, true) && remaining.get() == 0) {
                val round = FootballReadyCollectionRound(fieldId, fieldRevision, snapshot.generation, token, ids.toSet(), samples.toList())
                val currentField = field(fieldId)
                if (round.complete && currentField?.hashCode() == round.fieldRevision &&
                    candidateTokens[fieldId]?.get() == round.collectionToken &&
                    matchService.generation(fieldId) == round.matchGeneration
                ) {
                    val roster = FootballReadyRosterRules.roster(
                        currentField, round.samples, matchSettings.readyDeadZone,
                        matchSettings.readyBelowGroundTolerance, matchSettings.readyAboveGroundTolerance
                    )
                    matchService.updateCandidates(fieldId, round.matchGeneration, roster)
                    complete?.invoke(roster)
                }
            }
        }
        runFootballGlobalLater(2L) { finalizeRoster() }
        ids.forEach { playerId ->
            runPlayerIfOnline(playerId) { player ->
                val mode = player.gameMode
                val location = FootballLocation.from(player.location)
                samples += FootballReadyPlayerSample(
                    player.uniqueId, player.name, player.world.name, location, mode,
                    player.isFlying, player.isGliding, player.isSwimming, player.isInsideVehicle
                )
                if (remaining.decrementAndGet() == 0) {
                    finalizeRoster()
                }
            }
        }
    }
    fun matchGeneration(id: FootballFieldId): Long? = if (::matchService.isInitialized) matchService.generation(id) else null
    fun preparingAt(location: FootballLocation): Boolean = if (!::matchService.isInitialized) false else
        matchService.snapshots().asSequence().filter { it.phase == FootballMatchPhase.PREPARING }
            .mapNotNull { snapshot -> field(snapshot.fieldId) }
            .any { FootballMatchAudiencePolicy.contains(it, location) }
    fun dashParticleColor(playerId: UUID, location: FootballLocation): org.bukkit.Color {
        if (!::matchService.isInitialized) return org.bukkit.Color.WHITE
        val fieldId = FootballFieldLocator.locate(fields().values, location)?.id
        return FootballMatchRosterColorRules.color(matchService.snapshots(), fieldId, playerId)
    }
    fun matchSettings() = matchSettings
    fun giveRefereeTool(player: Player) = matchGui.giveTool(player)
    fun openMatchGui(player: Player) = matchGui.openCurrent(player)
    fun isRefereeTool(item: org.bukkit.inventory.ItemStack?) = ::matchGui.isInitialized && matchGui.isTool(item)
    fun showMatchReport(player: Player, result: FootballMatchResult) = matchPresentation.showReport(player, result)
    fun announceMatchAction(
        fieldId: FootballFieldId,
        titleKey: String,
        subtitleKey: String,
        chatKey: String,
        vararg placeholders: Pair<String, String>
    ) = matchPresentation.announceFieldAction(fieldId, titleKey, subtitleKey, chatKey, *placeholders)
    fun announceMatchStarted(snapshot: FootballMatchSnapshot) = matchPresentation.announceMatchStarted(snapshot)
    fun announceScoreAdjusted(snapshot: FootballMatchSnapshot, side: FootballMatchSide, delta: Int) =
        matchPresentation.announceScoreAdjusted(snapshot, side, delta)
    fun announceRefereeBroadcast(fieldId: FootballFieldId, refereeName: String, content: String) =
        matchPresentation.announceRefereeBroadcast(fieldId, refereeName, content)
    fun openGui(player: Player, id: FootballFieldId? = null) { if (id == null) gui.openCurrent(player) else gui.open(player, id) }
    fun runGlobalTimer(initial: Long, period: Long, action: () -> Unit): ScheduledTask = plugin.scheduler.runGlobalTimer(initial, period, action)
    fun runFootballGlobal(action: () -> Unit): ScheduledTask = plugin.scheduler.runGlobal(action)
    fun runFootballGlobalLater(delay: Long, action: () -> Unit): ScheduledTask = plugin.scheduler.runGlobalLater(delay, action)
    fun runPlayerIfOnline(id: UUID, action: (Player) -> Unit) = plugin.scheduler.runIfOnline(id, action)
    fun runPlayerLater(player: Player, delay: Long, action: (Player) -> Unit) = plugin.scheduler.runPlayerLater(player, delay, action)
    fun runPlayerTimer(player: Player, initial: Long, period: Long, action: (Player, ScheduledTask) -> Unit) =
        plugin.scheduler.runPlayerTimer(player, initial, period, action)
    fun runAtBallLocation(location: Location, action: () -> Unit) = plugin.scheduler.runAtLocation(location, action)
    fun runAtBallLocationLater(location: Location, delay: Long, action: () -> Unit) = plugin.scheduler.runAtLocationLater(location, delay, action)
    fun runBallEntity(entity: Entity, guard: () -> Boolean = { true }, action: (Entity) -> Unit) =
        plugin.scheduler.runEntity(entity) { current -> if (guard()) action(current) }
    fun removeBallEntity(entity: Entity) { plugin.scheduler.runEntity(entity) { it.remove() } }
    fun moveBallEntity(
        entity: Entity,
        location: Location,
        guard: () -> Boolean = { true },
        onFailure: () -> Unit = {},
        beforeMove: (Entity) -> Unit = {}
    ) {
        val task = plugin.scheduler.runEntity(entity) { current ->
            if (!guard()) return@runEntity
            if (runCatching { beforeMove(current) }.isFailure) {
                reportBallEntityFailure(onFailure)
                return@runEntity
            }
            val future = runCatching { current.teleportAsync(location) }.getOrElse {
                reportBallEntityFailure(onFailure)
                return@runEntity
            }
            future.whenComplete { moved, error ->
                if (error != null || moved != true) reportBallEntityFailure(onFailure)
            }
        }
        if (task == null) reportBallEntityFailure(onFailure)
    }
    fun reportBallEntityFailure(action: () -> Unit) {
        runCatching { plugin.scheduler.runGlobal(action) }
    }
    fun playBallKick(location: Location, settings: FootballKickSoundSettings) {
        val key = NamespacedKey.fromString(settings.sound.lowercase())
        val sound = key?.let(Registry.SOUNDS::get)
            ?: runCatching { Sound.valueOf(settings.sound.uppercase()) }.getOrNull()
            ?: return
        location.world.playSound(location, sound, SoundCategory.PLAYERS, settings.volume, settings.pitch)
    }
    fun onlinePlayerIds(): List<UUID> = Bukkit.getOnlinePlayers().map { it.uniqueId }
    fun onlinePlayer(id: UUID): Player? = Bukkit.getPlayer(id)?.takeIf { it.isOnline }
    fun world(name: String): World? = Bukkit.getWorld(name)
    fun ballStatus(id: FootballFieldId): FootballBallStatus =
        if (::ballService.isInitialized) ballService.status(id) else FootballBallStatus.DISABLED
    fun ballStatusText(id: FootballFieldId): String = getMessage(ballStatus(id).messageKey)
    fun ballRuntimeText(id: FootballFieldId): String {
        val view = if (::ballService.isInitialized) ballService.feedbackView(id) else null
        return if (view?.goal != null) getMessage("ball_runtime_goal_locked") else ballStatusText(id)
    }
    fun ballControllerText(id: FootballFieldId): String =
        if (::ballService.isInitialized) ballService.feedbackView(id)?.controller?.playerName ?: getMessage("ball_controller_none")
        else getMessage("ball_controller_none")
    fun ballFeedbackViews(): List<FootballBallFeedbackView> =
        if (::ballService.isInitialized) ballService.feedbackViews() else emptyList()
    fun ballDiameter(): Double = ballSettings.diameter
    fun onBallChunkLoad(world: String, chunkX: Int, chunkZ: Int) {
        if (::ballService.isInitialized) ballService.onChunkLoad(world, chunkX, chunkZ)
    }
    fun onBallEntityRemoved(entity: Entity, cause: EntityRemoveEvent.Cause) {
        if (::ballService.isInitialized) ballService.onEntityRemoved(entity, cause)
    }
    fun updateBallPlayer(snapshot: FootballPlayerSnapshot) { if (::ballService.isInitialized) ballService.updatePlayer(snapshot) }
    fun updateBallPlayerSneaking(snapshot: FootballPlayerSnapshot) {
        if (::ballService.isInitialized) ballService.updatePlayerSneaking(snapshot)
    }
    fun removeBallPlayer(id: UUID) {
        if (::ballService.isInitialized) ballService.removePlayer(id)
        kickFeedbackLimiter.removePlayer(id)
    }
    fun isBallHeldBy(id: UUID): Boolean = ::ballService.isInitialized && ballService.isHeldBy(id)
    fun hasTemporaryBallNear(location: Location): Boolean =
        ::ballService.isInitialized && ballService.hasTemporaryBallNear(FootballLocation.from(location), ballSettings.shoot.range)
    internal fun claimDashInput(player: Player): FootballDashClaim? =
        if (::dashService.isInitialized) dashService.claimInput(player) else null
    internal fun submitDash(playerId: UUID, claim: FootballDashClaim) {
        if (::dashService.isInitialized) dashService.submit(playerId, claim)
    }
    internal fun dashProgress(player: Player, nowMillis: Long): FootballDashProgressView? =
        if (::dashService.isInitialized) {
            dashService.progress(player.uniqueId, player.location, player.gameMode, nowMillis)
        } else null
    internal fun submitFootballActionBarTransient(
        playerId: UUID,
        key: String,
        vararg replacements: Pair<String, String>
    ) {
        if (::feedbackService.isInitialized) feedbackService.submitTransient(playerId, key, *replacements)
    }
    internal fun submitFootballActionBarTransient(playerId: UUID, component: net.kyori.adventure.text.Component) {
        if (::feedbackService.isInitialized) feedbackService.submitTransient(playerId, component)
    }
    fun updateDashPlayerLocation(playerId: UUID, location: Location) {
        if (::dashService.isInitialized) dashService.updateLocation(playerId, location)
    }
    fun initializeOnlineDashPlayers() {
        runCatching {
            runFootballGlobal {
                onlinePlayerIds().forEach { playerId ->
                    runPlayerIfOnline(playerId) { player ->
                        updateDashPlayerLocation(player.uniqueId, player.location)
                    }
                }
            }
        }.onFailure {
            warnBall("Failed to initialize online football dash progress")
        }
    }
    fun removeDashPlayer(playerId: UUID) {
        if (::dashService.isInitialized) dashService.removePlayer(playerId)
        if (::feedbackService.isInitialized) feedbackService.removePlayer(playerId)
    }
    internal fun shootBall(
        entity: Entity,
        request: FootballShotRequest,
        playerTick: Int
    ): FootballShotSubmission =
        if (::ballService.isInitialized) ballService.queueShot(entity, request, playerTick)
        else FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
    internal fun shootCompensatedBall(
        aim: FootballAimRequest,
        request: FootballShotRequest,
        playerTick: Int
    ): FootballShotSubmission = if (::ballService.isInitialized) {
        ballService.queueCompensatedShot(aim, request, playerTick)
    } else {
        FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
    }

    internal fun kickFeedbackGeneration(playerId: UUID): FootballKickFeedbackGeneration =
        kickFeedbackLimiter.generation(playerId)

    internal fun sendKickRejected(
        playerId: UUID,
        reason: FootballShotRejectReason,
        lifecycle: FootballShotLifecycleStamp?,
        feedbackGeneration: FootballKickFeedbackGeneration
    ) {
        val key = FootballKickFeedback.messageKey(reason) ?: return
        val expectedLifecycle = lifecycle ?: return
        if (!acceptsKickFeedback(expectedLifecycle) || !kickFeedbackLimiter.isCurrent(feedbackGeneration)) return
        val now = System.nanoTime() / 1_000_000L
        val claim = kickFeedbackLimiter.claim(
            playerId,
            now,
            expectedGeneration = feedbackGeneration
        ) ?: return
        if (!acceptsKickFeedback(expectedLifecycle) || !kickFeedbackLimiter.accepts(claim)) return
        runCatching {
            runPlayerIfOnline(playerId) { player ->
                if (!acceptsKickFeedback(expectedLifecycle) || !kickFeedbackLimiter.accepts(claim)) {
                    return@runPlayerIfOnline
                }
                submitFootballActionBarTransient(player.uniqueId, key)
            }
        }
    }

    internal fun sendKickCooldown(
        playerId: UUID,
        deadlineMillis: Long,
        lifecycle: FootballShotLifecycleStamp,
        feedbackGeneration: FootballKickFeedbackGeneration
    ) {
        if (!acceptsKickFeedback(lifecycle) || !kickFeedbackLimiter.isCurrent(feedbackGeneration)) return
        val now = System.nanoTime() / 1_000_000L
        if (deadlineMillis <= now) return
        val claim = kickFeedbackLimiter.claim(
            playerId,
            now,
            expectedGeneration = feedbackGeneration
        ) ?: return
        if (!acceptsKickFeedback(lifecycle) || !kickFeedbackLimiter.accepts(claim)) return
        runCatching {
            runPlayerIfOnline(playerId) { player ->
                val remainingMillis = deadlineMillis - System.nanoTime() / 1_000_000L
                if (remainingMillis <= 0L || !acceptsKickFeedback(lifecycle) ||
                    !kickFeedbackLimiter.accepts(claim)
                ) {
                    return@runPlayerIfOnline
                }
                submitFootballActionBarTransient(player.uniqueId, "ball_kick_cooldown",
                    "seconds" to FootballKickFeedback.formatSeconds(remainingMillis)
                )
            }
        }
    }

    internal fun clearKickFeedback() {
        kickFeedbackLimiter.clear()
    }

    private fun acceptsKickFeedback(lifecycle: FootballShotLifecycleStamp): Boolean =
        ::ballService.isInitialized && ballService.acceptsKickFeedback(lifecycle)
    fun onlinePlayerNames(): List<String> =
        Bukkit.getOnlinePlayers().map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER)

    fun setCurrentFieldSkin(player: Player, raw: String?) {
        val argument = raw?.trim()?.takeIf(String::isNotEmpty)
        if (argument == null) {
            sendLiteralMsg(player, "skin_usage")
            return
        }
        val field = FootballFieldLocator.locate(fields().values, FootballLocation.from(player.location))
        if (field == null) {
            sendLiteralMsg(player, "not_in_total_area")
            return
        }
        val request = fieldSkinRequests.claim(field.id, player.uniqueId)
        if (argument.equals("reset", true)) {
            commitFieldSkin(player, request, null, null)
            return
        }
        val profile = playerSkinProfile(argument)
        if (profile == null) {
            failFieldSkinRequest(player, request, argument)
            return
        }
        if (profile.textures.skin != null) {
            val override = fieldSkinOverride(profile, argument)
            if (override == null) failFieldSkinRequest(player, request, argument)
            else commitFieldSkin(player, request, override, argument)
            return
        }
        val update = runCatching { profile.update() }.getOrNull()
        if (update == null) {
            failFieldSkinRequest(player, request, argument)
            return
        }
        runFootballGlobalLater(FIELD_SKIN_LOOKUP_TIMEOUT_TICKS) {
            if (fieldSkinRequests.complete(request)) {
                runPlayerIfOnline(request.creatorId) { current ->
                    sendLiteralMsg(current, "skin_lookup_failed", "player" to argument)
                }
            }
        }
        update.whenComplete { updated, error ->
            runPlayerIfOnline(request.creatorId) { current ->
                if (!fieldSkinRequests.accepts(request)) return@runPlayerIfOnline
                if (error != null) {
                    failFieldSkinRequest(current, request, argument)
                    return@runPlayerIfOnline
                }
                val override = updated?.let { fieldSkinOverride(it, argument) }
                if (override == null) failFieldSkinRequest(current, request, argument)
                else commitFieldSkin(current, request, override, argument)
            }
        }
    }

    private fun commitFieldSkin(
        player: Player,
        request: FootballFieldSkinRequest,
        override: FootballFieldSkinOverride?,
        requestedPlayer: String?
    ) {
        if (!player.isOnline || !player.hasPermission(FootballPermissions.ADMIN)) {
            fieldSkinRequests.complete(request)
            return
        }
        val result = fieldSkinRequests.withCurrent(request) {
            fieldMutations.update(request.fieldId) { it.copy(ballSkin = override) }
        } ?: return
        if (!fieldSkinRequests.complete(request)) return
        if (result.isSuccess) {
            if (override == null) sendLiteralMsg(player, "skin_reset_success", "id" to request.fieldId.value)
            else sendLiteralMsg(
                player,
                "skin_set_success",
                "id" to request.fieldId.value,
                "player" to override.playerName
            )
        } else {
            sendLiteralMsg(
                player,
                "skin_save_failed",
                "id" to request.fieldId.value,
                "player" to (requestedPlayer ?: "reset")
            )
        }
    }

    private fun failFieldSkinRequest(
        player: Player,
        request: FootballFieldSkinRequest,
        requestedPlayer: String
    ) {
        if (fieldSkinRequests.complete(request)) {
            sendLiteralMsg(player, "skin_lookup_failed", "player" to requestedPlayer)
        }
    }

    private fun fieldSkinOverride(profile: PlayerProfile, fallbackName: String): FootballFieldSkinOverride? {
        val playerId = profile.uniqueId ?: return null
        val playerName = profile.name ?: fallbackName.takeIf(FOOTBALL_PLAYER_NAME_PATTERN::matches)
        return FootballFieldSkinRules.create(playerId, playerName, profile.textures.skin?.toString())
    }

    fun spawnTemporaryBall(player: Player, rawSkinPlayerId: String? = null) {
        if (!::ballService.isInitialized) {
            sendLiteralMsg(player, "temporary_ball_unavailable", "seconds" to temporaryBallSeconds())
            return
        }
        val creatorId = player.uniqueId
        val claim = ballService.claimTemporaryBallCreate(creatorId)
        if (claim == null) {
            sendLiteralMsg(player, "temporary_ball_unavailable", "seconds" to temporaryBallSeconds())
            return
        }
        if (rawSkinPlayerId == null) {
            continueTemporaryBallCreate(player, claim, null)
            return
        }
        val skinPlayerId = rawSkinPlayerId.trim()
        val profile = playerSkinProfile(skinPlayerId)
        if (profile == null) {
            ballService.cancelTemporaryBallCreate(claim)
            sendLiteralMsg(player, "temporary_ball_skin_not_found", "player" to skinPlayerId)
            return
        }
        if (profile.textures.skin != null) {
            continueTemporaryBallCreate(player, claim, profile)
            return
        }
        val update = runCatching { profile.update() }.getOrNull()
        if (update == null) {
            ballService.cancelTemporaryBallCreate(claim)
            sendLiteralMsg(player, "temporary_ball_skin_not_found", "player" to skinPlayerId)
            return
        }
        runFootballGlobalLater(TEMPORARY_SKIN_LOOKUP_TIMEOUT_TICKS) {
            if (ballService.cancelTemporaryBallCreate(claim)) {
                runPlayerIfOnline(creatorId) { current ->
                    sendLiteralMsg(current, "temporary_ball_skin_not_found", "player" to skinPlayerId)
                }
            }
        }
        update.whenComplete { updated, error ->
            runPlayerIfOnline(creatorId) { current ->
                if (error != null || updated?.textures?.skin == null) {
                    if (ballService.cancelTemporaryBallCreate(claim)) {
                        sendLiteralMsg(current, "temporary_ball_skin_not_found", "player" to skinPlayerId)
                    }
                    return@runPlayerIfOnline
                }
                continueTemporaryBallCreate(current, claim, updated)
            }
        }
    }

    private fun playerSkinProfile(raw: String): PlayerProfile? {
        if (raw.isBlank()) return null
        val uuid = runCatching { UUID.fromString(raw) }.getOrNull()
        val online = if (uuid != null) Bukkit.getPlayer(uuid) else Bukkit.getPlayerExact(raw)
        if (online != null) return online.playerProfile.clone()
        return runCatching {
            if (uuid != null) Bukkit.createPlayerProfile(uuid)
            else if (FOOTBALL_PLAYER_NAME_PATTERN.matches(raw)) Bukkit.createPlayerProfile(raw)
            else return null
        }.getOrNull()
    }

    private fun continueTemporaryBallCreate(
        player: Player,
        claim: FootballTemporaryBallCreateClaim,
        skinOverride: PlayerProfile?
    ) {
        val creatorId = player.uniqueId
        val timeoutSeconds = temporaryBallSeconds(claim.idleTimeoutTicks)
        val playerLocation = player.location
        val center = runCatching {
            FootballTemporaryBallPlacement.center(
                FootballLocation.from(playerLocation),
                playerLocation.yaw,
                claim.ballRadius
            )
        }.getOrElse {
            if (ballService.cancelTemporaryBallCreate(claim)) {
                sendLiteralMsg(player, "temporary_ball_unavailable", "seconds" to timeoutSeconds)
            }
            return
        }
        val world = world(center.world)
        if (world == null) {
            if (ballService.cancelTemporaryBallCreate(claim)) {
                sendLiteralMsg(player, "temporary_ball_unavailable", "seconds" to timeoutSeconds)
            }
            return
        }
        val target = Location(world, center.x, center.y, center.z)
        runCatching {
            runAtBallLocation(target) {
                val result = ballService.createTemporaryBall(claim, target, skinOverride)
                if (result == FootballTemporaryBallCreateResult.SUPERSEDED) return@runAtBallLocation
                if (!ballService.completeTemporaryBallCreate(claim)) return@runAtBallLocation
                runPlayerIfOnline(creatorId) { current ->
                    if (!ballService.consumeTemporaryBallCreateFeedback(claim)) return@runPlayerIfOnline
                    val key = when (result) {
                        FootballTemporaryBallCreateResult.CREATED -> "temporary_ball_created"
                        FootballTemporaryBallCreateResult.REPLACED -> "temporary_ball_replaced"
                        FootballTemporaryBallCreateResult.BLOCKED -> "temporary_ball_blocked"
                        FootballTemporaryBallCreateResult.UNAVAILABLE -> "temporary_ball_unavailable"
                        FootballTemporaryBallCreateResult.SUPERSEDED -> return@runPlayerIfOnline
                    }
                    sendLiteralMsg(current, key, "seconds" to timeoutSeconds)
                }
            }
        }.onFailure {
            if (ballService.cancelTemporaryBallCreate(claim)) {
                sendLiteralMsg(player, "temporary_ball_unavailable", "seconds" to timeoutSeconds)
            }
        }
    }
    internal fun usesSplitKickControls(): Boolean = ballSettings.shoot.splitControlsEnabled
    internal fun rightClickDecision(mainHand: Boolean, mainHandMaterial: Material): FootballRightClickDecision {
        val current = ballSettings
        return FootballKickInputPolicy.decide(
            current.shoot.splitControlsEnabled,
            current.holding.enabled,
            mainHand,
            mainHandMaterial,
            current.holding.requiredItem
        )
    }
    internal fun holdBall(
        entity: Entity,
        player: Player,
        mainHandMaterial: Material,
        acceptedBallCenter: FootballLocation? = null,
        playerTick: Int = player.ticksLived
    ): FootballHoldAttempt {
        if (!::ballService.isInitialized) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        }
        val location = player.location
        val leaseReference = AtomicReference<FootballHoldLease?>()
        val task = runPlayerTimer(player, 1L, 1L) { current, scheduled ->
            val lease = leaseReference.get() ?: return@runPlayerTimer
            if (!ballService.followHold(lease, current)) scheduled.cancel()
        } ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.TASK_UNAVAILABLE)
        val attempt = ballService.tryHold(
            entity,
            FootballHoldRequest(
                player.uniqueId,
                player.name,
                player.world.name,
                FootballLocation.from(location),
                location.yaw,
                player.gameMode,
                mainHandMaterial,
                acceptedBallCenter
            ),
            task,
            playerTick
        )
        if (attempt is FootballHoldAttempt.Rejected) {
            task.cancel()
            return attempt
        }
        leaseReference.set((attempt as FootballHoldAttempt.Held).lease)
        return attempt
    }
    internal fun holdCompensatedBall(
        aim: FootballAimRequest,
        player: Player,
        mainHandMaterial: Material
    ): FootballHoldAttempt {
        if (!::ballService.isInitialized) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        }
        val location = player.location
        val request = FootballHoldRequest(
            player.uniqueId,
            player.name,
            player.world.name,
            FootballLocation.from(location),
            location.yaw,
            player.gameMode,
            mainHandMaterial
        )
        val target = ballService.compensatedHoldTarget(aim, request)
            ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        return holdBall(target.entity, player, mainHandMaterial, target.center, player.ticksLived)
    }
    internal fun sendHoldingRejected(player: Player, reason: FootballHoldRejectReason) {
        submitFootballActionBarTransient(player.uniqueId, FootballHoldFeedback.messageKey(reason))
    }
    fun releaseHeldBall(player: Player, action: FootballReleaseAction): Boolean {
        if (!::ballService.isInitialized) return false
        val location = player.location
        val yaw = if (action == FootballReleaseAction.THROW) location.yaw else 0.0f
        val hotbarSlot = if (action == FootballReleaseAction.THROW) player.inventory.heldItemSlot else 0
        return ballService.requestRelease(FootballReleaseRequest(
            player.uniqueId,
            player.world.name,
            yaw,
            player.gameMode,
            hotbarSlot,
            action
        ))
    }
    fun resetHeldBall(playerId: UUID) { if (::ballService.isInitialized) ballService.resetHeldBy(playerId) }
    fun resetBall(id: FootballFieldId): Result<Unit> =
        if (::ballService.isInitialized) ballService.reset(id) else Result.failure(IllegalStateException("module-disabled"))
    fun ballResetFailure(code: String?): String = when (code) {
        "field-not-found" -> getMessage("error_field_not_found")
        "field-disabled" -> getMessage("error_field_disabled")
        "world-unavailable" -> getMessage("error_world_unavailable")
        else -> getMessage("error_unknown")
    }
    fun isBallHitbox(entity: Entity): Boolean = ::ballRenderer.isInitialized && ballRenderer.isHitbox(entity)
    fun wakeBallNear(location: Location) { if (::ballService.isInitialized) ballService.wakeNear(location) }
    fun warnBall(message: String) = logWarning(message)
    fun announceBallRecovery(
        field: FootballField,
        reason: FootballRecoveryReason,
        controller: FootballController?,
        matchGeneration: Long? = null,
        guard: () -> Boolean = { true }
    ) {
        if (reason == FootballRecoveryReason.OUT_OF_PLAY && matchGeneration != null && ::matchService.isInitialized) {
            matchService.recordOut(field.id, matchGeneration, controller)
        }
        if (::feedbackService.isInitialized) feedbackService.announceRecovery(field, reason, controller, guard)
    }

    private fun temporaryBallSeconds(ticks: Long = ballSettings.testBall.idleTimeoutTicks): String {
        val seconds = ticks / 20.0
        return if (seconds % 1.0 == 0.0) seconds.toLong().toString() else String.format(java.util.Locale.ROOT, "%.1f", seconds)
    }
    fun announceBallGoal(
        field: FootballField,
        goal: FootballGoalLock,
        location: Location,
        settings: FootballFeedbackSettings,
        matchGeneration: Long? = null,
        guard: () -> Boolean = { true }
    ) {
        var acceptedOwnGoal = false
        if (matchGeneration != null && ::matchService.isInitialized) {
            val ownGoal = matchService.isOwnGoal(field.id, matchGeneration, goal.scoringSide, goal.scorer)
            acceptedOwnGoal = matchService.recordGoal(field.id, matchGeneration, goal.token, goal.scoringSide, goal.scorer) && ownGoal
        }
        if (::feedbackService.isInitialized) feedbackService.announceGoal(field, goal, location, settings, acceptedOwnGoal, guard)
    }

    private fun reconcileBallField(id: FootballFieldId, field: FootballField?) {
        if (::matchService.isInitialized && (field == null || !field.enabled)) matchService.clear(id)
        if (!::ballService.isInitialized) return
        if (field == null) ballService.removeField(id) else ballService.syncField(field)
    }

    private fun recoverBallFieldReconciliation(id: FootballFieldId, failure: Throwable) {
        warnBall("Football field ${id.value} was saved but runtime reconciliation failed; retrying: ${failure.message}")
        val retry = runCatching { reconcileBallField(id, repository.get(id)) }
        if (retry.isSuccess) return
        warnBall("Targeted runtime reconciliation failed for ${id.value}; rebuilding football runtimes")
        runCatching {
            ballService.reload(repository.snapshot().values, ballSettings)
            captureOnlinePlayers()
        }
            .onFailure { recovery ->
                retry.exceptionOrNull()?.let(failure::addSuppressed)
                failure.addSuppressed(recovery)
                warnBall("Failed to rebuild football runtimes after saving ${id.value}: ${recovery.message}")
            }
    }

    private fun currentProtectionFields(): Collection<FootballField> =
        if (protectionReady && isEnabled() && ::repository.isInitialized) repository.currentFields() else emptyList()

    internal fun currentActiveAreaSettings(): FootballActiveAreaSettings = activeAreaSettings

    private fun captureOnlinePlayers() {
        runCatching {
            runFootballGlobal {
                onlinePlayerIds().forEach { id ->
                    runPlayerIfOnline(id) { player ->
                        val current = FootballLocation.from(player.location)
                        updateBallPlayer(FootballPlayerSnapshot(
                            player.uniqueId, player.name, player.world.name, current, current,
                            player.isSprinting, player.isSneaking, player.gameMode, System.currentTimeMillis()
                        ))
                        updateDashPlayerLocation(player.uniqueId, player.location)
                    }
                }
            }
        }.onFailure {
            warnBall("Failed to capture online football player snapshots after enable/reload")
        }
    }

    private fun finiteConfigDouble(
        path: String,
        default: Double,
        minimum: Double,
        maximum: Double
    ): Double = FootballNumericConfigRules.bounded(
        getConfigDouble(path, default),
        default,
        minimum,
        maximum
    )

    private fun loadKickProfile(
        path: String,
        levelOneHorizontal: Double,
        levelOneVertical: Double,
        levelTwoHorizontal: Double,
        levelTwoVertical: Double
    ): FootballKickProfile = FootballKickProfile(
        FootballShotImpulse(
            FootballKickConfigRules.impulse(
                getConfigDouble("$path.level-1.horizontal-impulse", levelOneHorizontal),
                levelOneHorizontal,
                5.0
            ),
            FootballKickConfigRules.impulse(
                getConfigDouble("$path.level-1.vertical-impulse", levelOneVertical),
                levelOneVertical,
                3.0
            )
        ),
        FootballShotImpulse(
            FootballKickConfigRules.impulse(
                getConfigDouble("$path.level-2.horizontal-impulse", levelTwoHorizontal),
                levelTwoHorizontal,
                5.0
            ),
            FootballKickConfigRules.impulse(
                getConfigDouble("$path.level-2.vertical-impulse", levelTwoVertical),
                levelTwoVertical,
                3.0
            )
        )
    )

    fun describeFailure(raw: String?): String {
        if (raw.isNullOrBlank()) return getMessage("error_unknown")
        return raw.split('|').joinToString("；") { code ->
            val conflictId = code.substringAfter(':', "")
            getMessage(FootballCreationFeedback.errorKey(code), "id" to conflictId)
        }
    }

    // ==================== 配置、消息、监听器 ====================

    private fun getConfigBoolean(key: String, default: Boolean): Boolean = plugin.config.getBoolean(key, default)
    private fun getConfigInt(key: String, default: Int): Int = plugin.config.getInt(key, default)
    private fun getConfigLong(key: String, default: Long): Long = plugin.config.getLong(key, default)
    private fun getConfigDouble(key: String, default: Double): Double = plugin.config.getDouble(key, default)
    private fun getConfigString(key: String, default: String): String = plugin.config.getString(key, default) ?: default
    private fun getConfigStringList(key: String): List<String> = plugin.config.getStringList(key)

    fun getMessage(key: String, vararg replacements: Pair<String, String>): String =
        plugin.messages.string(key, *replacements)

    fun getMessageComponent(key: String, vararg replacements: Pair<String, TextReplacement>): Component =
        plugin.messages.component(key, replacements.toMap())

    /** 所有动态字符串都按字面量插入，不能注入格式。 */
    fun getLiteralMessageComponent(key: String, vararg replacements: Pair<String, String>): Component =
        plugin.messages.component(key, literal(replacements))

    fun sendMsgComponent(sender: CommandSender?, key: String, vararg replacements: Pair<String, TextReplacement>) {
        sender?.sendMessage(getMessageComponent(key, *replacements))
    }

    fun sendLiteralMsg(sender: CommandSender?, key: String, vararg replacements: Pair<String, String>) {
        sender?.sendMessage(getLiteralMessageComponent(key, *replacements))
    }

    /** 多行消息逐行发送。 */
    fun sendLiteralRaw(sender: CommandSender?, key: String, vararg replacements: Pair<String, String>) {
        if (sender == null) return
        plugin.messages.lines(key, literal(replacements)).forEach(sender::sendMessage)
    }

    private fun literal(replacements: Array<out Pair<String, String>>): Map<String, TextReplacement> =
        replacements.associate { (name, value) -> name to TextReplacement.Literal(value) }

    private fun registerListener(listener: Listener) {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        registeredListeners.add(listener)
    }

    private fun unregisterListeners() {
        registeredListeners.forEach(HandlerList::unregisterAll)
        registeredListeners.clear()
    }

    private fun logWarning(message: String) = plugin.logger.warning(message)

    companion object {
        private const val TEMPORARY_SKIN_LOOKUP_TIMEOUT_TICKS = 200L
        private const val FIELD_SKIN_LOOKUP_TIMEOUT_TICKS = 200L
    }
}
