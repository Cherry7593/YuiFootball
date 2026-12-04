package moe.yui.football

internal fun FootballModule.loadConfigImpl() {
    activeAreaSettings = FootballActiveAreaSettings(
        horizontalMargin = FootballActiveAreaConfigRules.horizontalMargin(
            getConfigDouble(
                "field-active-area.horizontal-margin",
                FootballActiveAreaConfigRules.DEFAULT_HORIZONTAL_MARGIN.toDouble()
            )
        )
    )
    val shootDefaults = FootballShootSettings()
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
            maxBallCenterHeight = finiteConfigDouble("stopping.max-ball-center-height", 0.9, 0.0, 3.0),
            maxGroundDrop = finiteConfigDouble("stopping.max-ground-drop", 1.0, 0.0, 8.0)
        ),
        shoot = FootballShootSettings(
            splitControlsEnabled = getConfigBoolean("shoot.split-controls-enabled", true),
            horizontalImpulse = finiteConfigDouble("shoot.horizontal-impulse", shootDefaults.horizontalImpulse, 0.0, 5.0),
            verticalImpulse = finiteConfigDouble("shoot.vertical-impulse", shootDefaults.verticalImpulse, 0.0, 3.0),
            passHorizontalMultiplier = finiteConfigDouble("shoot.pass-horizontal-multiplier", shootDefaults.passHorizontalMultiplier, 0.0, 1.0),
            passVerticalMultiplier = finiteConfigDouble("shoot.pass-vertical-multiplier", shootDefaults.passVerticalMultiplier, 0.0, 1.0),
            pass = plugin().config.loadKickProfile("shoot.pass", shootDefaults.pass),
            powerShot = plugin().config.loadKickProfile("shoot.power-shot", shootDefaults.powerShot),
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
        soundVolume = finiteConfigDouble("player-abilities.dash.sound-volume", 0.7, 0.0, 4.0).toFloat(),
        soundPitch = finiteConfigDouble("player-abilities.dash.sound-pitch", 1.3, 0.5, 2.0).toFloat(),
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
    ).normalizedLimits()
}
