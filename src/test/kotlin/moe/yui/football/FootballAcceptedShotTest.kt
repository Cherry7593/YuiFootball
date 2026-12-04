package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.util.Vector
import java.nio.file.Path
import java.util.UUID
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballAcceptedShotTest {
    private val settings = FootballBallSettings()
    private val field = FootballField(
        FootballFieldId("accepted-shot"),
        true,
        FootballCuboid("world", 0, 0, 0, 10, 10, 10),
        FootballCuboid("world", 1, 0, 1, 9, 10, 9),
        FootballCuboid("world", 0, 0, 4, 1, 4, 6),
        FootballCuboid("world", 9, 0, 4, 10, 4, 6),
        FootballLocation("world", 5.0, 1.4, 5.0)
    )

    @Test
    fun `body bounds accept a clicked aerial ball that the old feet distance rejects`() {
        val ball = FootballLocation("world", 5.0, 6.0, 5.0)
        val feet = FootballLocation("world", 5.0, 1.0, 5.0)
        val pointRequest = request(feet)
        val bodyRequest = pointRequest.copy(
            bounds = FootballBounds(4.7, 1.0, 4.7, 5.3, 2.8, 5.3)
        )

        assertFalse(FootballBallInteraction.shotAllowed(field, ball, pointRequest, settings))
        assertTrue(FootballBallInteraction.shotAllowed(field, ball, bodyRequest, settings))
        assertNull(FootballBallInteraction.shotRejectReason(field, ball, bodyRequest, settings))
    }

    @Test
    fun `accepted claim freezes ball center generation hitbox action and slot`() {
        val ballAtClick = FootballLocation("world", 5.0, 6.0, 5.0)
        val hitboxId = UUID.randomUUID()
        val playerId = UUID.randomUUID()
        val feedbackGeneration = FootballKickFeedbackGeneration(playerId, 3L, 5L)
        val request = request(FootballLocation("world", 5.0, 1.0, 5.0)).copy(
            playerId = playerId,
            yaw = 91.0f,
            action = FootballKickAction.POWER_SHOT,
            hotbarSlot = 1,
            bounds = FootballBounds(4.7, 1.0, 4.7, 5.3, 2.8, 5.3),
            feedbackGeneration = feedbackGeneration
        )

        val accepted = assertIs<FootballShotSubmission.Accepted>(
            FootballBallInteraction.acceptShot(field, ballAtClick, request, settings, 17L, hitboxId)
        ).shot
        val movedBall = FootballLocation("world", 5.0, 9.0, 5.0)

        assertFalse(FootballBallInteraction.shotAllowed(field, movedBall, request, settings))
        assertEquals(ballAtClick, accepted.acceptedBallCenter)
        assertEquals(17L, accepted.generation)
        assertEquals(hitboxId, accepted.hitboxId)
        assertEquals(FootballKickAction.POWER_SHOT, accepted.request.action)
        assertEquals(1, accepted.request.hotbarSlot)
        assertEquals(91.0f, accepted.request.yaw)
        assertEquals(feedbackGeneration, accepted.request.feedbackGeneration)

        assertNull(
            FootballAcceptedShotPolicy.rejectReason(
                accepted,
                running = true,
                currentGeneration = 17L,
                currentHitboxId = hitboxId,
                ownerMatches = true,
                holderPresent = false,
                goalLocked = false
            )
        )
        listOf(
            FootballAcceptedShotPolicy.rejectReason(accepted, false, 17L, hitboxId, true, false, false),
            FootballAcceptedShotPolicy.rejectReason(accepted, true, 18L, hitboxId, true, false, false),
            FootballAcceptedShotPolicy.rejectReason(accepted, true, 17L, UUID.randomUUID(), true, false, false),
            FootballAcceptedShotPolicy.rejectReason(accepted, true, 17L, hitboxId, false, false, false),
            FootballAcceptedShotPolicy.rejectReason(accepted, true, 17L, hitboxId, true, true, false),
            FootballAcceptedShotPolicy.rejectReason(accepted, true, 17L, hitboxId, true, false, true)
        ).forEach { rejection ->
            assertEquals(FootballShotRejectReason.LIFECYCLE_CHANGED, rejection)
        }
    }

    @Test
    fun `body distance boundary is inclusive and malformed coordinates reject safely`() {
        val body = FootballBounds(1.0, 1.0, 1.0, 1.6, 2.8, 1.6)
        val request = request(FootballLocation("world", 1.3, 1.0, 1.3)).copy(bounds = body)

        assertTrue(
            FootballBallInteraction.shotAllowed(
                field,
                FootballLocation("world", 6.1, 2.0, 1.3),
                request,
                settings
            )
        )
        assertEquals(
            FootballShotRejectReason.OUT_OF_RANGE,
            FootballBallInteraction.shotRejectReason(
                field,
                FootballLocation("world", 6.1001, 2.0, 1.3),
                request,
                settings
            )
        )
        assertEquals(
            FootballShotRejectReason.OUT_OF_RANGE,
            FootballBallInteraction.shotRejectReason(
                field,
                FootballLocation("world", 1.0, 2.0, 1.0),
                request.copy(bounds = body.copy(maxY = Double.NaN)),
                settings
            )
        )
        assertEquals(
            FootballShotRejectReason.PLAYER_INELIGIBLE,
            FootballBallInteraction.shotRejectReason(
                field,
                FootballLocation("other", 1.0, 2.0, 1.0),
                request,
                settings
            )
        )
    }

    @Test
    fun `zero global cooldown applies different players in FIFO order and clamps each step`() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val hitboxId = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        val firstShot = accepted(first, hitboxId, yaw = 0.0f)
        val secondShot = accepted(second, hitboxId, yaw = 180.0f)

        val batch = FootballKickBatchProcessor.apply(
            Vector(),
            listOf(firstShot, secondShot),
            500L,
            settings,
            cooldowns
        ) { true }

        assertIs<FootballKickAttemptOutcome.Applied>(batch.outcomes[0])
        assertIs<FootballKickAttemptOutcome.Applied>(batch.outcomes[1])
        assertEquals(0.0, batch.velocity.z, 1.0e-9)
        assertEquals(0.06, batch.velocity.y, 1.0e-9)
        assertTrue(batch.playedShot)
        assertEquals(secondShot, batch.lastSuccessfulShot)
        assertEquals(500L, cooldowns.globalUntil)
        assertEquals(1500L, cooldowns.playerUntil(first))
        assertEquals(1500L, cooldowns.playerUntil(second))
    }

    @Test
    fun `successful held throw extends only the player cooldown without shortening an existing deadline`() {
        val player = UUID.randomUUID()
        val other = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()

        assertEquals(1500L, cooldowns.extendPlayer(player, 500L, 20L))
        assertEquals(1500L, cooldowns.playerUntil(player))
        assertEquals(0L, cooldowns.playerUntil(other))
        assertFalse(cooldowns.allowed(player, 1499L))
        assertTrue(cooldowns.allowed(player, 1500L))

        assertEquals(2500L, cooldowns.extendPlayer(player, 500L, 40L))
        assertEquals(2500L, cooldowns.extendPlayer(player, 1000L, 0L))
        assertEquals(2500L, cooldowns.playerUntil(player))
    }

    @Test
    fun `accepted shot queue exposes capacity before an atomic click claim`() {
        val queue = FootballAcceptedShotQueue(maximumSize = 1)
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val shot = accepted(first, UUID.randomUUID())

        assertTrue(queue.canOffer(first))
        assertTrue(queue.offer(shot))
        assertFalse(queue.canOffer(first))
        assertFalse(queue.canOffer(second))
        assertEquals(shot, queue.poll())
        assertTrue(queue.canOffer(first))
        assertTrue(queue.canOffer(second))
    }

    @Test
    fun `zero global cooldown supports same direction accumulation and per request speed limiting`() {
        fun applyTwo(currentSettings: FootballBallSettings): FootballKickBatchResult {
            val cooldowns = FootballKickCooldownState()
            val hitboxId = UUID.randomUUID()
            val accumulationSettings = currentSettings.copy(
                shoot = currentSettings.shoot.copy(
                    directionDispersion = currentSettings.shoot.directionDispersion.copy(enabled = false)
                )
            )
            return FootballKickBatchProcessor.apply(
                Vector(),
                listOf(
                    accepted(UUID.randomUUID(), hitboxId, yaw = 0.0f),
                    accepted(UUID.randomUUID(), hitboxId, yaw = 0.0f)
                ),
                500L,
                accumulationSettings,
                cooldowns
            ) { true }.also { result ->
                assertTrue(result.outcomes.all { it is FootballKickAttemptOutcome.Applied })
            }
        }

        val accumulated = applyTwo(settings)
        assertEquals(1.08, accumulated.velocity.z, 1.0e-9)
        assertEquals(0.06, accumulated.velocity.y, 1.0e-9)
        assertTrue(accumulated.playedShot)

        val limited = applyTwo(settings.copy(physics = settings.physics.copy(maxSpeed = 0.6)))
        assertEquals(0.6, limited.velocity.length(), 1.0e-9)
    }

    @Test
    fun `single power shots disperse slightly while passes stay effectively precise`() {
        listOf(
            Triple(FootballKickAction.PASS, 0, 0),
            Triple(FootballKickAction.PASS, 1, 0),
            Triple(FootballKickAction.POWER_SHOT, 0, 1),
            Triple(FootballKickAction.POWER_SHOT, 1, 1)
        ).forEach { (action, slot, expectedSamples) ->
            val shot = accepted(UUID.randomUUID(), UUID.randomUUID(), action = action, hotbarSlot = slot)
            var sampleCalls = 0
            val samples = FootballShotDirectionDispersionSamples(side = 1.0, magnitude = 1.0)
            val batch = FootballKickBatchProcessor.apply(
                Vector(),
                listOf(shot),
                500L,
                settings,
                FootballKickCooldownState(),
                dispersionSamples = {
                    sampleCalls += 1
                    samples
                }
            ) { true }

            assertIs<FootballKickAttemptOutcome.Applied>(batch.outcomes.single())
            assertEquals(expectedSamples, sampleCalls)
            val impulse = FootballBallPhysics.shotImpulse(
                shot.request.yaw,
                settings.shoot,
                action,
                slot
            )
            val expected = FootballShotDirectionDispersion.apply(
                impulse,
                Vector(),
                action,
                settings.shoot.directionDispersion,
                samples
            )
            assertEquals(
                FootballBallPhysics.addShotImpulse(Vector(), expected, settings.physics),
                batch.velocity
            )
        }
    }

    @Test
    fun `high speed successful kicks disperse impulses sequentially without rotating old inertia`() {
        val first = accepted(UUID.randomUUID(), UUID.randomUUID(), action = FootballKickAction.PASS)
        val second = accepted(UUID.randomUUID(), first.hitboxId, action = FootballKickAction.PASS)
        val samples = ArrayDeque(
            listOf(
                FootballShotDirectionDispersionSamples(1.0, 1.0),
                FootballShotDirectionDispersionSamples(0.0, 0.0)
            )
        )
        val initial = Vector(0.0, 0.2, 1.2)
        val firstImpulse = FootballBallPhysics.shotImpulse(
            first.request.yaw,
            settings.shoot,
            first.request.action,
            first.request.hotbarSlot
        )
        val firstDispersedImpulse = FootballShotDirectionDispersion.apply(
            firstImpulse,
            initial,
            first.request.action,
            settings.shoot.directionDispersion,
            samples.first()
        )
        val firstExpected = FootballBallPhysics.addShotImpulse(
            initial,
            firstDispersedImpulse,
            settings.physics
        )
        val secondImpulse = FootballBallPhysics.shotImpulse(
            second.request.yaw,
            settings.shoot,
            second.request.action,
            second.request.hotbarSlot
        )
        val secondDispersedImpulse = FootballShotDirectionDispersion.apply(
            secondImpulse,
            firstExpected,
            second.request.action,
            settings.shoot.directionDispersion,
            samples.last()
        )
        val secondExpected = FootballBallPhysics.addShotImpulse(
            firstExpected,
            secondDispersedImpulse,
            settings.physics
        )

        val batch = FootballKickBatchProcessor.apply(
            initial,
            listOf(first, second),
            500L,
            settings,
            FootballKickCooldownState(),
            dispersionSamples = { samples.removeFirst() }
        ) { true }

        assertTrue(batch.outcomes.all { it is FootballKickAttemptOutcome.Applied })
        assertEquals(secondExpected.x, batch.velocity.x, 1.0e-9)
        assertEquals(secondExpected.y, batch.velocity.y)
        assertEquals(secondExpected.z, batch.velocity.z, 1.0e-9)
        assertEquals(
            horizontalSpeed(secondImpulse),
            horizontalSpeed(secondDispersedImpulse),
            1.0e-9
        )
        assertTrue(
            kotlin.math.abs(firstExpected.x) < 0.3,
            "偏航应只改变本次 0.54 水平冲量，不得把已有 1.2 水平惯性整体旋转"
        )
        assertTrue(samples.isEmpty())
        assertEquals(second, batch.lastSuccessfulShot)
    }

    @Test
    fun `high speed carried into a later batch still disperses without a tick window`() {
        val hitboxId = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        var sampleCalls = 0
        val samples = {
            sampleCalls += 1
            FootballShotDirectionDispersionSamples(side = 1.0, magnitude = 1.0)
        }
        val first = FootballKickBatchProcessor.apply(
            Vector(0.0, 0.0, 1.2),
            listOf(accepted(UUID.randomUUID(), hitboxId, action = FootballKickAction.PASS)),
            500L,
            settings,
            cooldowns,
            dispersionSamples = samples
        ) { true }
        val second = FootballKickBatchProcessor.apply(
            first.velocity,
            listOf(accepted(UUID.randomUUID(), hitboxId, action = FootballKickAction.PASS)),
            550L,
            settings,
            cooldowns,
            dispersionSamples = samples
        ) { true }

        assertIs<FootballKickAttemptOutcome.Applied>(first.outcomes.single())
        assertIs<FootballKickAttemptOutcome.Applied>(second.outcomes.single())
        assertEquals(2, sampleCalls)
        assertNotEquals(first.velocity, second.velocity)
    }

    @Test
    fun `disabled and rejected kicks preserve old direction and do not sample`() {
        val shot = accepted(UUID.randomUUID(), UUID.randomUUID(), action = FootballKickAction.PASS)
        val initial = Vector(0.0, 0.2, 1.2)
        val disabled = settings.copy(
            shoot = settings.shoot.copy(
                directionDispersion = settings.shoot.directionDispersion.copy(enabled = false)
            )
        )
        var sampleCalls = 0
        val applied = FootballKickBatchProcessor.apply(
            initial,
            listOf(shot),
            500L,
            disabled,
            FootballKickCooldownState(),
            dispersionSamples = {
                sampleCalls += 1
                FootballShotDirectionDispersionSamples(0.0, 1.0)
            }
        ) { true }
        assertEquals(
            FootballBallPhysics.addShot(
                initial,
                shot.request.yaw,
                disabled,
                shot.request.action,
                shot.request.hotbarSlot
            ),
            applied.velocity
        )

        val rejected = FootballKickBatchProcessor.apply(
            initial,
            listOf(shot),
            500L,
            settings,
            FootballKickCooldownState(),
            dispersionSamples = {
                sampleCalls += 1
                FootballShotDirectionDispersionSamples(0.0, 1.0)
            }
        ) { false }
        assertIs<FootballKickAttemptOutcome.LifecycleRejected>(rejected.outcomes.single())
        assertEquals(initial, rejected.velocity)
        assertEquals(0, sampleCalls)
    }

    @Test
    fun `batch rejects stale claims without cooldown sound signal or ownership`() {
        val player = UUID.randomUUID()
        val shot = accepted(player, UUID.randomUUID())
        val cooldowns = FootballKickCooldownState()

        val batch = FootballKickBatchProcessor.apply(
            Vector(),
            listOf(shot),
            500L,
            settings,
            cooldowns
        ) { false }

        assertIs<FootballKickAttemptOutcome.LifecycleRejected>(batch.outcomes.single())
        assertEquals(Vector(), batch.velocity)
        assertFalse(batch.playedShot)
        assertNull(batch.lastSuccessfulShot)
        assertEquals(0L, cooldowns.playerUntil(player))
    }

    @Test
    fun `kick feedback throttle is five ticks bounded and invalidated by lifecycle cleanup`() {
        val player = UUID.randomUUID()
        val other = UUID.randomUUID()
        val limiter = FootballKickFeedbackLimiter()
        val originalGeneration = limiter.generation(player)

        val first = requireNotNull(limiter.claim(player, 1000L, expectedGeneration = originalGeneration))
        assertTrue(limiter.accepts(first))
        assertNull(limiter.claim(player, 1249L, expectedGeneration = originalGeneration))
        val second = requireNotNull(limiter.claim(player, 1250L, expectedGeneration = originalGeneration))
        assertFalse(limiter.accepts(first))
        assertTrue(limiter.accepts(second))
        assertEquals(1, limiter.size())

        val otherGeneration = limiter.generation(other)
        val otherClaim = requireNotNull(limiter.claim(other, 1000L, expectedGeneration = otherGeneration))

        limiter.removePlayer(player)
        assertFalse(limiter.accepts(second))
        assertNull(limiter.claim(player, 1250L, expectedGeneration = originalGeneration))
        assertTrue(limiter.accepts(otherClaim))
        val afterQuitGeneration = limiter.generation(player)
        assertNotEquals(originalGeneration, afterQuitGeneration)
        val afterQuit = requireNotNull(limiter.claim(player, 1250L, expectedGeneration = afterQuitGeneration))
        limiter.clear()
        assertFalse(limiter.accepts(afterQuit))
        assertFalse(limiter.accepts(otherClaim))
        assertNull(limiter.claim(player, 1500L, expectedGeneration = afterQuitGeneration))
        assertEquals(0, limiter.size())
        assertEquals("ball_kick_too_far", FootballKickFeedback.messageKey(FootballShotRejectReason.OUT_OF_RANGE))
        assertNull(FootballKickFeedback.messageKey(FootballShotRejectReason.BALL_UNAVAILABLE))
        assertEquals("1.0", FootballKickFeedback.formatSeconds(1000L))
    }

    @Test
    fun `brush left uses power shot levels and the shared twenty tick player cooldown`() {
        val player = UUID.randomUUID()
        val hitboxId = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        val first = accepted(
            player,
            hitboxId,
            action = FootballKickInputPolicy.leftClickAction(),
            hotbarSlot = 0
        )

        val applied = FootballKickBatchProcessor.apply(
            Vector(),
            listOf(first),
            500L,
            settings,
            cooldowns
        ) { true }
        assertIs<FootballKickAttemptOutcome.Applied>(applied.outcomes.single())
        assertEquals(1500L, cooldowns.playerUntil(player))

        val second = accepted(
            player,
            hitboxId,
            action = FootballKickInputPolicy.leftClickAction(),
            hotbarSlot = 1
        )
        val coolingDown = FootballKickBatchProcessor.apply(
            Vector(),
            listOf(second),
            1499L,
            settings,
            cooldowns
        ) { true }
        val rejection = assertIs<FootballKickAttemptOutcome.PlayerCooldown>(coolingDown.outcomes.single())
        assertEquals(1500L, rejection.deadlineMillis)
        assertEquals(Vector(), coolingDown.velocity)

        val levelTwo = FootballKickBatchProcessor.apply(
            Vector(),
            listOf(second),
            1500L,
            settings,
            cooldowns,
            dispersionSamples = { FootballShotDirectionDispersionSamples(1.0, 1.0) }
        ) { true }
        assertIs<FootballKickAttemptOutcome.Applied>(levelTwo.outcomes.single())
        val expected = FootballShotDirectionDispersion.apply(
            FootballBallPhysics.shotImpulse(
                second.request.yaw,
                settings.shoot,
                FootballKickAction.POWER_SHOT,
                1
            ),
            Vector(),
            FootballKickAction.POWER_SHOT,
            settings.shoot.directionDispersion,
            FootballShotDirectionDispersionSamples(1.0, 1.0)
        )
        assertEquals(
            FootballBallPhysics.addShotImpulse(Vector(), expected, settings.physics),
            levelTwo.velocity
        )
    }

    @Test
    fun `pending shot keeps one next tick after the current tick commits its new position`() {
        FootballBallRuntimeKind.entries.forEach { kind ->
            assertTrue(
                FootballTickContinuationPolicy.shouldContinue(
                    kind,
                    sleeping = true,
                    pendingPlayerMovement = false,
                    outOfPlayGrace = false,
                    pendingShot = true
                )
            )
        }
        assertFalse(
            FootballTickContinuationPolicy.shouldContinue(
                FootballBallRuntimeKind.FIELD,
                sleeping = true,
                pendingPlayerMovement = false,
                outOfPlayGrace = false,
                pendingShot = false
            )
        )
        assertFalse(
            FootballTickContinuationPolicy.shouldContinue(
                FootballBallRuntimeKind.TEMPORARY,
                sleeping = true,
                pendingPlayerMovement = false,
                outOfPlayGrace = false,
                pendingShot = false
            )
        )
    }

    @Test
    fun `listener keeps brush left on material agnostic power shot path and tick never rechecks range`() {
        val listener = source("FootballBallListener.kt")
        val attack = listener.substringAfter("fun onAttack").substringBefore("fun onBlockBreak")
        assertTrue(attack.contains("requestKick(event.entity, player, FootballKickInputPolicy.leftClickAction())"))
        assertFalse(attack.contains("itemInMainHand"))
        assertFalse(attack.contains("Material."))

        val lifecycle = source("FootballBallLifecycleService.kt")
        val holding = source("FootballBallLifecycleHolding.kt")
        val tickSource = source("FootballBallLifecycleTick.kt")
        val queue = holding.substringAfter("internal fun FootballBallLifecycleService.queueShotImpl").substringBefore("internal fun FootballBallLifecycleService.tryHoldImpl")
        val tick = tickSource.substringAfter("internal fun FootballBallLifecycleService.tick(").substringBefore("internal fun FootballBallLifecycleService.acceptGoal")
        val tickStart = tick.substringBefore("val now =")
        val tickCommit = tick.substringAfter("val commit = synchronized(this)")
            .substringBefore("val entities = commit.first")
        assertFalse(tickStart.contains("entry.tickScheduled = false"))
        assertTrue(tickCommit.indexOf("entry.state = stepped") < tickCommit.indexOf("entry.tickScheduled = false"))
        assertTrue(tick.contains("pendingShot"))
        assertTrue(tick.contains("FootballTickContinuationPolicy.shouldContinue"))
        assertTrue(queue.contains("FootballBallInteraction.acceptShot"))
        assertTrue(queue.contains("val acceptedCenter = entry.renderCenters.lastOrNull()"))
        assertFalse(
            queue.substringAfter("internal fun FootballBallLifecycleService.queueShotImpl(")
                .substringBefore("internal fun FootballBallLifecycleService.queueCompensatedShotImpl(")
                .contains("entry.state.position")
        )
        assertTrue(queue.contains("entry.shots.canOffer"))
        assertTrue(queue.indexOf("FootballBallInteraction.acceptShot") < queue.indexOf("clickClaims.claim"))
        assertTrue(queue.indexOf("entry.shots.canOffer") < queue.indexOf("clickClaims.claim"))
        assertTrue(queue.contains("if (scheduleTick(accepted.runtimeId, 1L))"))
        assertTrue(queue.contains("clickClaims.release(accepted.claim)"))
        assertTrue(queue.contains("it.generation == accepted.submission.shot.generation"))
        assertTrue(queue.contains("FootballShotRejectReason.LIFECYCLE_CHANGED"))
        assertTrue(tick.contains("FootballKickBatchProcessor.apply"))
        assertTrue(tick.contains("FootballAcceptedShotPolicy.rejectReason"))
        assertFalse(tick.contains("FootballBallInteraction.shotAllowed"))
        assertFalse(tick.contains("module.kickFeedbackGeneration"))
        assertTrue(tick.contains("outcome.shot.request.feedbackGeneration"))
        assertTrue(tick.contains("kickBatch.lastSuccessfulShot"))
        assertTrue(tick.contains("if (input.playedShot) module.playBallKick"))
        assertFalse(tick.contains(".inventory"))
        assertFalse(tick.contains("Bukkit.getPlayer"))
        val appliedBatch = tick.substringAfter("if (kickBatch.playedShot)")
            .substringBefore("val shotController")
        assertTrue(appliedBatch.contains("invalidateStillCheck(entry)"))

        val scoringBranch = tick.substringAfter("if (goalEntry != null)")
            .substringBefore("val eligibleSnapshots")
        assertTrue(scoringBranch.contains("input.playedShot"))
        assertTrue(scoringBranch.contains("FootballGoalDetector.throughEntry"))
        assertTrue(scoringBranch.contains("stepped.copy(position = goalEntry.position)"))
        assertTrue(scoringBranch.contains("goalController"))
        assertFalse(scoringBranch.contains("playBallKick"))
        val goal = tickSource.substringAfter("internal fun FootballBallLifecycleService.acceptGoal(")
        assertTrue(goal.indexOf("val accepted = synchronized(this)") < goal.indexOf("if (playedShot) module.playBallKick"))

        val feedbackAcceptance = lifecycle.substringAfter("internal fun acceptsKickFeedback")
            .substringBefore("internal fun tryHold")
        assertTrue(feedbackAcceptance.contains("owners[stamp.hitboxId] == stamp.fieldId"))
        assertFalse(feedbackAcceptance.contains("hitbox?.uniqueId"))
        val hold = holding.substringAfter("internal fun FootballBallLifecycleService.tryHoldImpl")
            .substringBefore("internal fun FootballBallLifecycleService.followHoldImpl")
        val goalCommit = tickSource.substringAfter("internal fun FootballBallLifecycleService.acceptGoal(")
        val clearRuntime = lifecycle.substringAfter("internal fun clearRuntime")
            .substringBefore("internal fun clearHolder")
        assertTrue(hold.contains("entry.shots.clear()"))
        assertTrue(goalCommit.contains("entry.shots.clear()"))
        assertTrue(clearRuntime.contains("entry.kickCooldowns.clear(); entry.shots.clear()"))

        val module = source("FootballModule.kt")
        val removePlayer = module.substringAfter("fun removeBallPlayer").substringBefore("fun isBallHeldBy")
        assertTrue(removePlayer.indexOf("ballService.removePlayer") < removePlayer.indexOf("kickFeedbackLimiter.removePlayer"))
        val rejectedFeedback = module.substringAfter("internal fun sendKickRejected")
            .substringBefore("internal fun sendKickCooldown")
        val cooldownFeedback = module.substringAfter("internal fun sendKickCooldown")
            .substringBefore("internal fun clearKickFeedback")
        assertTrue(rejectedFeedback.indexOf("kickFeedbackLimiter.claim") < rejectedFeedback.indexOf("runPlayerIfOnline"))
        assertTrue(cooldownFeedback.indexOf("kickFeedbackLimiter.claim") < cooldownFeedback.indexOf("runPlayerIfOnline"))
    }

    private fun horizontalSpeed(vector: Vector): Double =
        sqrt(vector.x * vector.x + vector.z * vector.z)

    private fun accepted(
        playerId: UUID,
        hitboxId: UUID,
        yaw: Float = 0.0f,
        action: FootballKickAction = FootballKickAction.PASS,
        hotbarSlot: Int = 0
    ): FootballAcceptedShot = FootballAcceptedShot(
        request = request(FootballLocation("world", 5.0, 1.0, 5.0)).copy(
            playerId = playerId,
            yaw = yaw,
            action = action,
            hotbarSlot = hotbarSlot
        ),
        generation = 17L,
        acceptedBallCenter = FootballLocation("world", 5.0, 1.4, 5.0),
        hitboxId = hitboxId
    )

    private fun request(location: FootballLocation): FootballShotRequest = FootballShotRequest(
        playerId = UUID.randomUUID(),
        playerName = "Player",
        world = location.world,
        location = location,
        yaw = 0.0f,
        gameMode = GameMode.SURVIVAL,
        requestedAtMillis = 1L,
        action = FootballKickAction.PASS,
        hotbarSlot = 0
    )

    private fun source(name: String): String = repositoryRoot()
        .resolve("src/main/kotlin/moe/yui/football/$name")
        .toFile()
        .readText(Charsets.UTF_8)

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
