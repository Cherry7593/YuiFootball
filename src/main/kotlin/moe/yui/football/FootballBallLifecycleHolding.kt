package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.util.Vector
import java.util.UUID

internal fun FootballBallLifecycleService.queueShotImpl(
    entity: Entity,
    request: FootballShotRequest,
    playerTick: Int
): FootballShotSubmission {
    val hitboxId = entity.uniqueId
    val accepted = synchronized(this) {
        if (!running) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        }
        val id = owners[hitboxId]
            ?: return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        val entry = entries[id]
            ?: return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        if (!FootballBallInputRules.accepts(entry.goal, entry.holder) || entry.matchLockGeneration != null ||
            entry.entities?.hitbox?.uniqueId != hitboxId
        ) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED)
        }
        val acceptedCenter = entry.renderCenters.lastOrNull()
            ?: return FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED)
        val lifecycle = shotLifecycleStamp(id, entry, hitboxId)
        val submission = FootballBallInteraction.acceptShot(
            entry.field,
            acceptedCenter,
            request,
            settings,
            entry.generation,
            hitboxId,
            allowsTotalArea(entry),
            interactionScope(entry)
        )
        val shot = (submission as? FootballShotSubmission.Accepted)?.shot
            ?: return (submission as FootballShotSubmission.Rejected).copy(lifecycle = lifecycle)
        if (!entry.shots.canOffer(request.playerId)) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.QUEUE_FULL, lifecycle)
        }
        val claim = FootballClickClaim(
            request.playerId,
            id,
            entry.generation,
            actionFamily(request.action),
            playerTick
        )
        if (!clickClaims.claim(claim)) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED, lifecycle)
        }
        check(entry.shots.offer(shot))
        FootballBallLifecycleService.QueuedClickShot(id, submission, lifecycle, claim)
    }
    return if (scheduleTick(accepted.runtimeId, 1L)) {
        accepted.submission
    } else {
        synchronized(this) {
            entries[accepted.runtimeId]
                ?.takeIf { it.generation == accepted.submission.shot.generation }
                ?.shots
                ?.removePlayer(request.playerId)
            clickClaims.release(accepted.claim)
        }
        FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED, accepted.lifecycle)
    }
}

internal fun FootballBallLifecycleService.queueCompensatedShotImpl(
    aim: FootballAimRequest,
    request: FootballShotRequest,
    playerTick: Int
): FootballShotSubmission {
    val accepted = synchronized(this) {
        if (!running) return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        val target = compensatedTargetLocked(aim, request.location, request.gameMode, settings.shoot.range)
            ?: return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        val entry = entries[target.runtimeId]
            ?: return FootballShotSubmission.Rejected(FootballShotRejectReason.BALL_UNAVAILABLE)
        val lifecycle = shotLifecycleStamp(target.runtimeId, entry, target.hitboxId)
        val submission = FootballBallInteraction.acceptShot(
            entry.field,
            target.center,
            request,
            settings,
            target.generation,
            target.hitboxId,
            allowsTotalArea(entry),
            interactionScope(entry)
        )
        val shot = (submission as? FootballShotSubmission.Accepted)?.shot
            ?: return (submission as FootballShotSubmission.Rejected).copy(lifecycle = lifecycle)
        if (!entry.shots.canOffer(request.playerId)) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.QUEUE_FULL, lifecycle)
        }
        val claim = FootballClickClaim(
            request.playerId,
            target.runtimeId,
            target.generation,
            actionFamily(request.action),
            playerTick
        )
        if (!clickClaims.claim(claim)) {
            return FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED)
        }
        check(entry.shots.offer(shot))
        FootballBallLifecycleService.QueuedClickShot(target.runtimeId, submission, lifecycle, claim)
    }
    return if (scheduleTick(accepted.runtimeId, 1L)) {
        accepted.submission
    } else {
        synchronized(this) {
            entries[accepted.runtimeId]
                ?.takeIf { it.generation == accepted.submission.shot.generation }
                ?.shots
                ?.removePlayer(request.playerId)
            clickClaims.release(accepted.claim)
        }
        FootballShotSubmission.Rejected(FootballShotRejectReason.LIFECYCLE_CHANGED, accepted.lifecycle)
    }
}

private fun actionFamily(action: FootballKickAction): FootballClickActionFamily = when (action) {
    FootballKickAction.PASS -> FootballClickActionFamily.PASS
    FootballKickAction.POWER_SHOT -> FootballClickActionFamily.POWER_SHOT
}

internal fun FootballBallLifecycleService.compensatedHoldTargetImpl(
    aim: FootballAimRequest,
    request: FootballHoldRequest
): FootballBallLifecycleService.CompensatedHoldTarget? = synchronized(this) {
    if (!running) return null
    val target = compensatedTargetLocked(aim, request.location, request.gameMode, settings.shoot.range)
        ?: return null
    val entry = entries[target.runtimeId] ?: return null
    val entities = entry.entities ?: return null
    if (FootballBallHolding.rejectReason(
            entry.field,
            target.center,
            request,
            settings,
            entry.holder,
            entry.goal,
            allowsTotalArea(entry),
            interactionScope(entry)
        ) != null
    ) return null
    FootballBallLifecycleService.CompensatedHoldTarget(entities.hitbox, target.center)
}

internal fun FootballBallLifecycleService.compensatedTargetLocked(
    aim: FootballAimRequest,
    playerLocation: FootballLocation,
    gameMode: GameMode,
    maximumDistance: Double
): FootballTargetingHit? {
    val candidates = entries.mapNotNull { (id, entry) ->
        val entities = entry.entities ?: return@mapNotNull null
        if (!FootballBallInputRules.accepts(entry.goal, entry.holder) ||
            entry.matchLockGeneration != null || entry.renderCenters.isEmpty() ||
            !FootballBallInteraction.eligible(
                entry.field,
                playerLocation,
                gameMode,
                allowsTotalArea(entry),
                interactionScope(entry)
            )
        ) return@mapNotNull null
        FootballTargetingCandidate(
            id,
            entry.generation,
            entities.hitbox.uniqueId,
            entry.renderCenters.toList(),
            maxOf(settings.visualRadius, settings.shoot.hitboxWidth.toDouble() / 2.0),
            settings.shoot.hitboxHeight.toDouble() / 2.0
        )
    }
    val target = FootballCompensatedTargeting.nearest(aim, maximumDistance, candidates) ?: return null
    val entry = entries[target.runtimeId] ?: return null
    return target.takeIf {
        entry.generation == it.generation &&
            entry.entities?.hitbox?.uniqueId == it.hitboxId &&
            owners[it.hitboxId] == it.runtimeId
    }
}

internal fun FootballBallLifecycleService.tryHoldImpl(
    entity: Entity,
    request: FootballHoldRequest,
    task: ScheduledTask,
    playerTick: Int
): FootballHoldAttempt {
    val accepted = synchronized(this) {
        val id = owners[entity.uniqueId]
            ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        val entry = entries[id]
            ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        if (entry.matchLockGeneration != null) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        }
        val entities = entry.entities
            ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        if (entities.hitbox.uniqueId != entity.uniqueId) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        }
        if (entries.values.any { it.field.id != id && it.holder?.playerId == request.playerId }) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.PLAYER_ALREADY_HOLDING)
        }
        val grace = allowsTotalArea(entry)
        val acceptedCenter = request.acceptedBallCenter ?: entry.renderCenters.lastOrNull()
            ?: return FootballHoldAttempt.Rejected(FootballHoldRejectReason.BALL_UNAVAILABLE)
        FootballBallHolding.rejectReason(
            entry.field, acceptedCenter, request, settings, entry.holder, entry.goal,
            grace, interactionScope(entry)
        )?.let { return FootballHoldAttempt.Rejected(it) }
        if (!clickClaims.claim(
                FootballClickClaim(
                    request.playerId,
                    id,
                    entry.generation,
                    FootballClickActionFamily.HOLD,
                    playerTick
                )
            )
        ) {
            return FootballHoldAttempt.Rejected(FootballHoldRejectReason.DEDUPLICATED)
        }

        entry.generation = generations.next()
        invalidateRenderHistory(entry)
        val token = ++entry.holdToken
        val holder = FootballBallHolder(request.playerId, request.playerName, entry.generation, token)
        val center = FootballBallHolding.center(request.location, request.yaw, settings.holding)
        entry.holder = holder
        entry.holdTask = task
        entry.releasePending = false
        entry.state = FootballMotionState(center, Vector(), grounded = false, sleeping = true)
        entry.contacts = emptySet()
        entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
        entry.outsideTicks = 0
        entry.playOutsideTicks = if (entry.kind == FootballBallRuntimeKind.FIELD) {
            FootballRecoveryPolicy.nextOutOfPlayTicks(
                entry.playOutsideTicks,
                FootballRecoveryPolicy.isOutOfPlay(entry.field, center, settings.radius)
            )
        } else 0
        entry.progress = FootballProgressState(center)
        entry.controller = FootballController(request.playerId, request.playerName, FootballTouchKind.HOLD)
        entry.shots.clear()
        entry.playerMovementCursors.replaceWith(currentPlayerMovementBaseline())
        invalidateStillCheck(entry)
        entry.tickScheduled = false
        touchTemporary(entry, FootballTemporaryBallActivity.HOLD, System.nanoTime() / 1_000_000L)
        Triple(FootballHoldLease(id, entry.generation, token, request.playerId), entities, center)
    }
    val callbacks = renderCallbacks(
        accepted.first.fieldId,
        accepted.first.generation,
        accepted.second,
        accepted.third,
        pose = null,
        responsive = false,
        holdLease = accepted.first
    )
    if (callbacks != null) {
        module.world(accepted.third.world)?.let { world ->
            renderer.update(
                accepted.second,
                callbacks.frame,
                world,
                callbacks.guard,
                callbacks.published,
                callbacks.failed
            )
        }
    }
    return FootballHoldAttempt.Held(accepted.first)
}

internal fun FootballBallLifecycleService.followHoldImpl(lease: FootballHoldLease, player: Player): Boolean {
    val location = player.location
    val playerLocation = FootballLocation.from(location)
    var invalidHolder = false
    val update = synchronized(this) {
        val entry = entries[lease.fieldId] ?: return false
        val holder = entry.holder
        if (!FootballBallHolding.accepts(entry.generation, holder, lease)) return false
        if (player.gameMode == GameMode.SPECTATOR || playerLocation.world != entry.state.position.world) {
            invalidHolder = true
            return@synchronized null
        }
        if (entry.releasePending) return true
        val center = FootballBallHolding.center(playerLocation, location.yaw, settings.holding)
        val moved = center != entry.state.position
        val playOutside = if (entry.kind == FootballBallRuntimeKind.FIELD) {
            FootballRecoveryPolicy.nextOutOfPlayTicks(
                entry.playOutsideTicks,
                FootballRecoveryPolicy.isOutOfPlay(entry.field, center, settings.radius)
            )
        } else 0
        val controller = FootballController(holder!!.playerId, holder.playerName, FootballTouchKind.HOLD)
        entry.state = FootballMotionState(center, Vector(), grounded = false, sleeping = true)
        entry.contacts = emptySet()
        entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
        entry.outsideTicks = 0
        entry.playOutsideTicks = playOutside
        entry.progress = FootballProgressState(center)
        entry.controller = controller
        if (moved) touchTemporary(
            entry,
            FootballTemporaryBallActivity.HOLD_MOVEMENT,
            System.nanoTime() / 1_000_000L
        )
        FootballBallLifecycleService.HoldFollowUpdate(
            entry.field, entry.entities ?: return false, center, controller,
            entry.generation, holder.token, moved,
            entry.kind == FootballBallRuntimeKind.FIELD &&
                playOutside >= settings.recovery.playAreaOutsideTicks
        )
    }
    if (invalidHolder) {
        abortHold(lease)
        return false
    }
    update ?: return false
    if (update.recoverOut) {
        val matchGeneration = module.matchGeneration(update.field.id)
        resetForRecoveryFeedback(
            update.field.id,
            FootballBallResetExpectation(update.generation, holdToken = update.token)
        ).onSuccess { recoveryLease ->
            announceRecoverySafely(
                update.field,
                FootballRecoveryReason.OUT_OF_PLAY,
                update.controller,
                matchGeneration,
                recoveryLease
            )
        }
        return false
    }
    module.world(update.center.world)?.let { world ->
        if (!update.moved) return@let
        val currentLease = FootballHoldLease(
            update.field.id, update.generation, update.token, update.controller.playerId
        )
        renderCallbacks(
            update.field.id,
            update.generation,
            update.entities,
            update.center,
            pose = null,
            responsive = false,
            holdLease = currentLease
        )?.let { callbacks ->
            renderer.update(
                update.entities,
                callbacks.frame,
                world,
                callbacks.guard,
                callbacks.published,
                callbacks.failed
            )
        }
    } ?: run {
        abortHold(lease)
        return false
    }
    return true
}

internal fun FootballBallLifecycleService.requestReleaseImpl(request: FootballReleaseRequest): Boolean {
    val attempt = synchronized(this) {
        val entry = entries.values.firstOrNull { it.holder?.playerId == request.playerId } ?: return false
        if (entry.matchLockGeneration != null) return false
        val holder = entry.holder ?: return false
        if (entry.releasePending) return true
        if (request.gameMode == GameMode.SPECTATOR || request.world != entry.state.position.world) {
            return@synchronized FootballBallLifecycleService.ReleaseAttempt(
                FootballHoldLease(entry.field.id, entry.generation, holder.token, holder.playerId),
                entry.state.position, settings
            )
        }
        entry.releasePending = true
        FootballBallLifecycleService.ReleaseAttempt(
            FootballHoldLease(entry.field.id, entry.generation, holder.token, holder.playerId),
            entry.state.position, settings
        )
    }
    if (request.gameMode == GameMode.SPECTATOR || request.world != attempt.position.world) {
        abortHold(attempt.lease)
        return true
    }
    val world = module.world(attempt.position.world)
    if (world == null) {
        abortHold(attempt.lease)
        return true
    }
    runCatching {
        module.runAtBallLocation(Location(world, attempt.position.x, attempt.position.y, attempt.position.z)) {
            completeRelease(attempt, request)
        }
    }.onFailure {
        synchronized(this) {
            entries[attempt.lease.fieldId]?.takeIf { entry ->
                FootballBallHolding.accepts(entry.generation, entry.holder, attempt.lease)
            }?.releasePending = false
        }
        module.warnBall("Failed to schedule held football release for ${attempt.lease.fieldId.value}")
    }
    return true
}

internal fun FootballBallLifecycleService.completeRelease(
    attempt: FootballBallLifecycleService.ReleaseAttempt,
    request: FootballReleaseRequest
) {
    val world = module.world(attempt.position.world) ?: run {
        abortHold(attempt.lease)
        return
    }
    if (FootballBallWorldPhysics.isClear(world, attempt.position, attempt.settings.radius) != true) {
        synchronized(this) {
            entries[attempt.lease.fieldId]?.takeIf {
                FootballBallHolding.accepts(it.generation, it.holder, attempt.lease)
            }?.releasePending = false
        }
        return
    }
    val update = synchronized(this) {
        val entry = entries[attempt.lease.fieldId] ?: return
        if (!FootballBallHolding.accepts(entry.generation, entry.holder, attempt.lease) || !entry.releasePending) return
        val entities = entry.entities ?: return
        val holder = entry.holder ?: return
        val completedAtMillis = System.nanoTime() / 1_000_000L
        if (request.action == FootballReleaseAction.THROW) {
            entry.kickCooldowns.extendPlayer(
                holder.playerId,
                completedAtMillis,
                attempt.settings.shoot.playerCooldownTicks
            )
        }
        entry.generation = generations.next()
        invalidateRenderHistory(entry)
        clearHolder(entry)
        entry.state = FootballMotionState(
            attempt.position,
            FootballReleasePolicy.velocity(request, attempt.settings),
            grounded = false,
            sleeping = false
        )
        entry.contacts = emptySet()
        entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
        entry.outsideTicks = 0
        entry.progress = FootballProgressState(attempt.position)
        entry.controller = FootballController(
            holder.playerId,
            holder.playerName,
            FootballReleasePolicy.touchKind(request.action)
        )
        entry.shots.clear()
        entry.playerMovementCursors.replaceWith(currentPlayerMovementBaseline())
        invalidateStillCheck(entry)
        touchTemporary(entry, FootballTemporaryBallActivity.RELEASE, completedAtMillis)
        FootballBallLifecycleService.RenderUpdate(entry.field.id, entry.generation, entities, attempt.position)
    }
    val entities = update.entities!!
    val callbacks = renderCallbacks(
        update.fieldId,
        update.generation,
        entities,
        update.position,
        pose = null,
        responsive = true
    )
    val location = Location(world, update.position.x, update.position.y, update.position.z)
    if (callbacks != null) {
        renderer.update(
            entities,
            callbacks.frame,
            world,
            callbacks.guard,
            callbacks.published,
            callbacks.failed
        )
    }
    if (FootballReleasePolicy.playsKickSound(request.action)) {
        module.playBallKick(location, attempt.settings.sound)
    }
    scheduleTick(update.fieldId, 1L)
}
