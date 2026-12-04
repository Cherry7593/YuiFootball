package moe.yui.football

import org.bukkit.Location

internal fun FootballBallLifecycleService.tick(id: FootballFieldId, generation: Long) {
    val input = synchronized(this) {
        val entry = entries[id] ?: return
        if (!running || entry.generation != generation || entry.entities == null ||
            entry.goal != null || entry.holder != null || entry.matchLockGeneration != null
        ) return
        val now = System.nanoTime() / 1_000_000L
        if (entry.shots.isNotEmpty) entry.kickCooldowns.pruneExpired(now)
        val queuedShots = buildList {
            while (true) add(entry.shots.poll() ?: break)
        }
        val kickBatch = FootballKickBatchProcessor.apply(
            entry.state.velocity,
            queuedShots,
            now,
            settings,
            entry.kickCooldowns
        ) { acceptedShot ->
            FootballAcceptedShotPolicy.rejectReason(
                acceptedShot,
                running,
                entry.generation,
                entry.entities?.hitbox?.uniqueId,
                owners[acceptedShot.hitboxId] == id,
                entry.holder != null,
                entry.goal != null
            ) == null
        }
        val feedbackLifecycle = entry.entities?.hitbox?.uniqueId?.let { hitboxId ->
            shotLifecycleStamp(id, entry, hitboxId)
        }
        val kickCooldownFeedback = if (feedbackLifecycle == null) {
            emptyList()
        } else {
            kickBatch.outcomes.mapNotNull { outcome ->
                when (outcome) {
                    is FootballKickAttemptOutcome.PlayerCooldown -> FootballBallLifecycleService.FootballKickCooldownFeedback(
                        outcome.shot.request.playerId,
                        outcome.deadlineMillis,
                        feedbackLifecycle,
                        outcome.shot.request.feedbackGeneration ?: return@mapNotNull null
                    )
                    is FootballKickAttemptOutcome.GlobalCooldown -> FootballBallLifecycleService.FootballKickCooldownFeedback(
                        outcome.shot.request.playerId,
                        outcome.deadlineMillis,
                        feedbackLifecycle,
                        outcome.shot.request.feedbackGeneration ?: return@mapNotNull null
                    )
                    is FootballKickAttemptOutcome.Applied,
                    is FootballKickAttemptOutcome.NoVelocityChange,
                    is FootballKickAttemptOutcome.LifecycleRejected -> null
                }
            }
        }
        if (kickBatch.playedShot) {
            entry.state = entry.state.copy(velocity = kickBatch.velocity, sleeping = false)
            invalidateStillCheck(entry)
            touchTemporary(
                entry,
                FootballTemporaryBallActivity.SHOT,
                System.nanoTime() / 1_000_000L
            )
        }
        val shotController = kickBatch.lastSuccessfulShot?.request?.let { shot ->
            FootballController(shot.playerId, shot.playerName, FootballTouchKind.SHOT)
        }
        FootballBallLifecycleService.TickInput(
            entry.field, entry.generation, entry.state.copy(velocity = entry.state.velocity.clone()),
            entry.pose,
            entry.contacts.toSet(), entry.stopConsumedPlayers.toSet(), entry.outsideTicks, entry.playOutsideTicks, entry.progress,
            entry.controller, settings, shotController, kickBatch.playedShot, kickCooldownFeedback, entry.kind, interactionScope(entry),
            entry.playerMovementCursors.toMap()
        )
    }
    input.kickCooldownFeedback.forEach { feedback ->
        module.sendKickCooldown(
            feedback.playerId,
            feedback.deadlineMillis,
            feedback.lifecycle,
            feedback.feedbackGeneration
        )
    }
    val world = module.world(input.state.position.world) ?: return recoverTechnical(id, generation, "world unavailable")
    val trackedPlayerSnapshots = players.values.toList()
    val playerSnapshots = trackedPlayerSnapshots.map { tracked ->
        FootballPlayerSnapshotTimeline.forRuntime(
            tracked,
            input.playerMovementCursors[tracked.snapshot.playerId]
        )
    }
    val outOfPlayGrace = input.kind == FootballBallRuntimeKind.FIELD && (
        input.playOutsideTicks > 0 ||
            FootballRecoveryPolicy.isOutOfPlay(input.field, input.state.position, input.settings.radius)
        )
    val retainedStopConsumedPlayers = FootballBallStopping.retainedConsumedPlayers(
        input.state,
        input.field,
        playerSnapshots,
        input.stopConsumedPlayers,
        input.settings,
        allowTotalArea = outOfPlayGrace,
        scope = input.scope
    )
    var stoppingTouch: FootballStoppingCandidate? = null
    var bodyTouches: List<FootballTouchCandidate> = emptyList()
    val motionSegments = mutableListOf<FootballMotionSegment>()
    val worldStep = runCatching {
        FootballBallWorldPhysics.trace(world, input.state, input.settings)
    }.getOrElse {
        return recoverTechnical(id, generation, "world trace failed: ${it.message ?: "unknown error"}")
    } ?: return recoverTechnical(id, generation, "ball entered an unavailable chunk or region")
    val collision = FootballBallInteraction.resolveTrace(
        worldStep.preparedState,
        input.field,
        worldStep.segments,
        playerSnapshots,
        input.contacts,
        input.settings,
        outOfPlayGrace,
        input.scope
    )
    val sweptStopping = collision.impact?.let {
        FootballBallStopping.candidateAtImpact(
            it,
            retainedStopConsumedPlayers,
            input.settings,
            input.shotController?.playerId
        )
    }
    val sweptStopped = if (sweptStopping != null) {
        runCatching {
            FootballBallWorldPhysics.stopAtGround(world, collision.impact.contactState, input.settings)
        }.getOrElse {
            return recoverTechnical(id, generation, "stopping trace failed: ${it.message ?: "unknown error"}")
        }
    } else null
    val stepped = if (sweptStopped != null) {
        stoppingTouch = sweptStopping
        motionSegments += collision.acceptedSegments
        sweptStopped
    } else if (collision.impact != null) {
        val continuation = runCatching {
            FootballBallWorldPhysics.continuePrepared(
                world,
                collision.state,
                input.settings,
                collision.remainingTime
            )
        }.getOrElse {
            return recoverTechnical(id, generation, "continuation trace failed: ${it.message ?: "unknown error"}")
        } ?: return recoverTechnical(id, generation, "ball entered an unavailable chunk or region")
        bodyTouches = collision.touches
        motionSegments += collision.acceptedSegments
        motionSegments += continuation.segments
        continuation.state
    } else {
        motionSegments += worldStep.segments
        worldStep.state
    }
    val bodyTouch = FootballTouchAttribution.chooseBody(bodyTouches)
    val goalEntry = if (input.kind == FootballBallRuntimeKind.FIELD) {
        FootballGoalDetector.firstEntry(input.field, motionSegments)
    } else null
    if (goalEntry != null) {
        val impactAtOrBeforeGoal = collision.impact?.let { impact ->
            FootballGoalAttribution.impactAtOrBeforeEntry(
                goalEntry,
                impact.time,
                collision.acceptedSegments.size
            )
        } == true
        val goalController = stoppingTouch?.takeIf { impactAtOrBeforeGoal }?.let {
            FootballController(it.playerId, it.playerName, FootballTouchKind.STOPPING)
        } ?: input.shotController
            ?: bodyTouch?.takeIf { impactAtOrBeforeGoal }?.let {
                FootballController(it.playerId, it.playerName, FootballTouchKind.BODY)
            }
            ?: input.controller
        val goalSegments = FootballGoalDetector.throughEntry(motionSegments, goalEntry)
        val goalPose = input.settings.afterMovement(input.pose, goalSegments)
        return acceptGoal(
            id,
            generation,
            stepped.copy(position = goalEntry.position),
            goalPose,
            goalPose != input.pose,
            goalController,
            goalEntry.scoringSide,
            input.playedShot,
            input.settings
        )
    }
    val eligibleSnapshots = playerSnapshots.filter {
        FootballBallInteraction.eligible(input.field, it.current, it.gameMode, outOfPlayGrace, input.scope)
    }
    val contacts = FootballBallInteraction.contactsAt(
        stepped.position,
        eligibleSnapshots,
        collision.contacts,
        input.settings
    )
    val stopConsumedPlayers = if (stoppingTouch != null) {
        retainedStopConsumedPlayers + stoppingTouch.playerId
    } else retainedStopConsumedPlayers
    val controller = stoppingTouch?.let {
        FootballController(it.playerId, it.playerName, FootballTouchKind.STOPPING)
    } ?: input.shotController
        ?: bodyTouch?.let { FootballController(it.playerId, it.playerName, FootballTouchKind.BODY) }
        ?: input.controller
    val effectiveTouch = stoppingTouch != null || input.shotController != null || bodyTouch != null
    if (!FootballBallPhysics.isFinite(stepped.position, stepped.velocity) || stepped.position.y < world.minHeight - input.settings.radius) {
        return recoverTechnical(id, generation, "invalid ball state")
    }
    val nextPose = input.settings.afterMovement(input.pose, motionSegments)
    val poseChanged = nextPose != input.pose
    val totalOutside = if (input.kind == FootballBallRuntimeKind.FIELD) {
        FootballBallRuntimeRules.outsideTicks(
            input.outsideTicks,
            FootballBallBounds.intersectsTotal(input.field, stepped.position, input.settings.radius)
        )
    } else 0
    val playOutside = if (input.kind == FootballBallRuntimeKind.FIELD) {
        FootballRecoveryPolicy.nextOutOfPlayTicks(
            input.playOutsideTicks,
            FootballRecoveryPolicy.isOutOfPlay(input.field, stepped.position, input.settings.radius)
        )
    } else 0
    if (input.kind == FootballBallRuntimeKind.FIELD) {
        when (FootballRecoveryPolicy.decision(
            playOutside, input.settings.recovery.playAreaOutsideTicks,
            totalOutside, input.settings.recovery.totalAreaOutsideTicks
        )) {
            FootballRecoveryDecision.FORMAL_OUT ->
                return recoverAutomatically(id, generation, FootballRecoveryReason.OUT_OF_PLAY)
            FootballRecoveryDecision.TOTAL_AREA_SAFETY -> return recoverTechnical(id, generation, null)
            FootballRecoveryDecision.NONE -> Unit
        }
    }
    val progress = if (input.kind == FootballBallRuntimeKind.TEMPORARY || effectiveTouch) {
        FootballProgressState(stepped.position)
    } else FootballRecoveryPolicy.nextProgress(
        input.progress, stepped.position, stepped.velocity, input.settings.physics.restSpeed,
        input.settings.recovery.stuckProgressDistance
    )
    if (input.kind == FootballBallRuntimeKind.FIELD && progress.stuckTicks >= input.settings.recovery.stuckTicks) {
        return recoverAutomatically(id, generation, FootballRecoveryReason.STUCK)
    }
    val commit = synchronized(this) {
        val entry = entries[id] ?: return
        if (entry.generation != generation || entry.entities == null || entry.goal != null || entry.holder != null || entry.matchLockGeneration != null) return
        val activePlayerIds = players.keys.toSet()
        entry.state = stepped
        entry.pose = nextPose
        entry.contacts = contacts.intersect(activePlayerIds)
        entry.stopConsumedPlayers = stopConsumedPlayers.intersect(activePlayerIds)
        entry.outsideTicks = totalOutside
        entry.playOutsideTicks = playOutside
        entry.progress = progress
        entry.controller = controller
        if ((entry.stillTask != null || entry.stillDue) && (
                effectiveTouch || stepped.position != input.state.position || !stepped.sleeping
            )
        ) invalidateStillCheck(entry)
        entry.playerMovementCursors.replaceWith(
            FootballPlayerSnapshotTimeline.advance(
                entry.playerMovementCursors,
                trackedPlayerSnapshots.filter { tracked ->
                    players[tracked.snapshot.playerId]?.continuity == tracked.continuity
                },
                activePlayerIds
            )
        )
        val temporaryActivity = when {
            stoppingTouch != null -> FootballTemporaryBallActivity.STOPPING
            bodyTouch != null -> FootballTemporaryBallActivity.BODY_TOUCH
            else -> null
        }
        if (temporaryActivity != null) {
            touchTemporary(entry, temporaryActivity, System.nanoTime() / 1_000_000L)
        }
        entry.tickScheduled = false
        entry.entities!! to entry.shots.isNotEmpty
    }
    val entities = commit.first
    val pendingShot = commit.second
    val location = Location(world, stepped.position.x, stepped.position.y, stepped.position.z)
    renderCallbacks(
        id,
        generation,
        entities,
        stepped.position,
        if (poseChanged) nextPose else null,
        responsive = true
    )?.let { callbacks ->
        renderer.update(
            entities,
            callbacks.frame,
            world,
            callbacks.guard,
            callbacks.published,
            callbacks.failed
        )
    }
    if (input.playedShot) module.playBallKick(location, input.settings.sound)
    val pendingPlayerMovement = stepped.sleeping && hasPendingPlayerMovement(id, generation)
    if (FootballTickContinuationPolicy.shouldContinue(
            input.kind,
            stepped.sleeping,
            pendingPlayerMovement,
            playOutside > 0,
            pendingShot
        )
    ) {
        scheduleTick(id, 1L)
    } else {
        val dueStillToken = synchronized(this) {
            entries[id]?.takeIf { entry ->
                entry.generation == generation && entry.stillDue && entry.state.sleeping &&
                    entry.goal == null && entry.holder == null && !entry.tickScheduled
            }?.stillToken
        }
        if (dueStillToken != null) {
            recoverAutomatically(
                id,
                generation,
                FootballRecoveryReason.STILL,
                expectedStillToken = dueStillToken
            )
        } else {
            scheduleStillCheck(id, generation, stepped.position, input.settings)
        }
    }
}

internal fun FootballBallLifecycleService.acceptGoal(
    id: FootballFieldId,
    generation: Long,
    stepped: FootballMotionState,
    pose: FootballBallPose,
    poseChanged: Boolean,
    controller: FootballController?,
    scoringSide: FootballScoringSide,
    playedShot: Boolean,
    settings: FootballBallSettings
) {
    val matchGeneration = module.matchGeneration(id)
    val accepted = synchronized(this) {
        val entry = entries[id] ?: return
        if (entry.generation != generation || entry.entities == null || entry.goal != null || entry.holder != null || entry.matchLockGeneration != null) return
        val token = ++entry.goalToken
        val frozen = stepped.copy(velocity = org.bukkit.util.Vector(), sleeping = true)
        val goal = FootballGoalLock(scoringSide, controller, frozen.position, token)
        entry.state = frozen
        entry.pose = pose
        entry.contacts = emptySet()
        entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
        entry.controller = controller
        entry.goal = goal
        entry.tickScheduled = false
        invalidateStillCheck(entry)
        entry.shots.clear()
        Triple(entry.field, entry.entities!!, goal)
    }
    val world = module.world(accepted.third.position.world) ?: return recoverTechnical(id, generation, "goal world unavailable")
    val location = Location(world, accepted.third.position.x, accepted.third.position.y, accepted.third.position.z)
    if (playedShot) module.playBallKick(location, settings.sound)
    renderCallbacks(
        id,
        generation,
        accepted.second,
        accepted.third.position,
        if (poseChanged) pose else null,
        responsive = true
    )?.let { callbacks ->
        renderer.update(
            accepted.second,
            callbacks.frame,
            world,
            callbacks.guard,
            callbacks.published,
            callbacks.failed
        )
    }
    val resetScheduled = scheduleGoalReset(id, generation, accepted.third, settings.goal.resetDelayTicks)
    if (!resetScheduled) {
        recoverTechnical(id, generation, "goal reset scheduling failed")
        return
    }
    runCatching {
        module.announceBallGoal(
            accepted.first,
            accepted.third,
            location,
            settings.feedback,
            matchGeneration
        ) {
            synchronized(this) {
                val entry = entries[id]
                entry?.generation == generation && entry.goal?.token == accepted.third.token
            }
        }
    }.onFailure {
        module.warnBall("Failed to announce goal for football ${id.value}: ${it.message ?: "feedback error"}")
    }
}
