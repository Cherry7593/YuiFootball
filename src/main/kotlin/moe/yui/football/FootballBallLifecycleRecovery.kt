package moe.yui.football

import org.bukkit.Location
import java.util.UUID

internal fun FootballBallLifecycleService.scheduleStillCheck(
    id: FootballFieldId,
    generation: Long,
    position: FootballLocation,
    settings: FootballBallSettings
) {
    val spawn = synchronized(this) {
        entries[id]?.takeIf { it.kind == FootballBallRuntimeKind.FIELD }?.field?.ballSpawn
    } ?: return
    if (!FootballRecoveryPolicy.shouldScheduleStill(position, spawn, settings.recovery.spawnSafeRadius)) return
    val dueToken = synchronized(this) {
        entries[id]?.takeIf { entry ->
            entry.generation == generation && entry.stillDue && entry.state.sleeping &&
                entry.goal == null && entry.holder == null && !entry.tickScheduled
        }?.stillToken
    }
    if (dueToken != null) {
        recoverAutomatically(id, generation, FootballRecoveryReason.STILL, expectedStillToken = dueToken)
        return
    }
    val token = synchronized(this) {
        val entry = entries[id] ?: return
        if (entry.generation != generation || !entry.state.sleeping || entry.goal != null || entry.holder != null ||
            entry.tickScheduled || entry.stillTask != null || entry.stillDue
        ) return
        entry.stillDue = false
        ++entry.stillToken
    }
    val world = module.world(position.world) ?: run {
        recoverTechnical(id, generation, "still recovery world unavailable")
        return
    }
    val task = runCatching {
        module.runAtBallLocationLater(
            Location(world, position.x, position.y, position.z),
            settings.recovery.stillTicks
        ) {
            val shouldReset = synchronized(this) {
                val entry = entries[id] ?: return@runAtBallLocationLater
                val current = entry.generation == generation && entry.stillToken == token
                if (current) entry.stillTask = null
                val eligible = FootballDelayedTaskRules.accepts(
                    entry.generation, generation, entry.stillToken, token,
                    entry.state.sleeping && entry.goal == null && entry.holder == null
                ) && FootballRecoveryPolicy.shouldScheduleStill(
                    entry.state.position,
                    entry.field.ballSpawn,
                    settings.recovery.spawnSafeRadius
                )
                if (current) entry.stillDue = eligible
                eligible && !entry.tickScheduled
            }
            if (shouldReset) {
                recoverAutomatically(id, generation, FootballRecoveryReason.STILL, expectedStillToken = token)
            }
        }
    }.getOrElse {
        recoverTechnical(id, generation, "still recovery scheduling failed")
        return
    }
    val accepted = synchronized(this) {
        val entry = entries[id]
        if (entry != null && entry.generation == generation && entry.stillToken == token &&
            entry.stillTask == null && entry.state.sleeping && entry.goal == null && entry.holder == null &&
            !entry.tickScheduled
        ) {
            entry.stillTask = task
            true
        } else false
    }
    if (!accepted) task.cancel()
}

internal fun FootballBallLifecycleService.recoverAutomatically(
    id: FootballFieldId,
    generation: Long,
    reason: FootballRecoveryReason,
    expectedStillToken: Long? = null
) {
    val snapshot = synchronized(this) {
        entries[id]?.takeIf { it.generation == generation }?.let { Triple(it.field, it.controller, module.matchGeneration(id)) }
    } ?: return
    resetForRecoveryFeedback(
        id,
        FootballBallResetExpectation(
            generation,
            stillToken = expectedStillToken,
            requireNoScheduledTick = expectedStillToken != null
        )
    ).onSuccess { recoveryLease ->
        announceRecoverySafely(snapshot.first, reason, snapshot.second, snapshot.third, recoveryLease)
    }
}

internal fun FootballBallLifecycleService.announceRecoverySafely(
    field: FootballField,
    reason: FootballRecoveryReason,
    controller: FootballController?,
    matchGeneration: Long?,
    lease: FootballBallLifecycleService.RecoveryFeedbackLease
) {
    runCatching {
        module.announceBallRecovery(field, reason, controller, matchGeneration) {
            acceptsRecoveryFeedback(lease)
        }
    }.onFailure {
        module.warnBall(
            "Failed to announce ${reason.name.lowercase()} recovery for football ${field.id.value}: " +
                (it.message ?: "feedback error")
        )
    }
}

internal fun FootballBallLifecycleService.acceptsRecoveryFeedback(
    lease: FootballBallLifecycleService.RecoveryFeedbackLease
): Boolean = synchronized(this) {
    running && serviceGeneration == lease.serviceGeneration &&
        entries[lease.fieldId]?.generation == lease.ballGeneration
}

internal fun FootballBallLifecycleService.recoverTechnical(id: FootballFieldId, generation: Long, warning: String?) {
    var temporary = false
    val removed = synchronized(this) {
        val entry = entries[id]
        if (entry == null || entry.generation != generation ||
            FootballBallRuntimePolicy.technicalDisposition(entry.kind) != FootballTechnicalDisposition.REMOVE
        ) return@synchronized null
        temporary = true
        detachTemporaryLocked(id)
    }
    if (temporary) {
        removed?.let(::removeEntities)
        if (warning != null) module.warnBall("Removed temporary football ${id.value}: $warning")
        return
    }
    reset(id, FootballBallResetExpectation(generation)).onSuccess {
        if (warning != null) module.warnBall("Recovered football ${id.value}: $warning")
    }
}

internal fun FootballBallLifecycleService.scheduleGoalReset(
    id: FootballFieldId,
    generation: Long,
    goal: FootballGoalLock,
    delayTicks: Long
): Boolean {
    val location = synchronized(this) {
        val entry = entries[id]?.takeIf { it.generation == generation && it.goal?.token == goal.token } ?: return false
        val position = entry.goal!!.position
        val world = module.world(position.world) ?: return false
        Location(world, position.x, position.y, position.z)
    }
    val task = runCatching {
        module.runAtBallLocationLater(location, delayTicks) {
            synchronized(this) {
                entries[id]?.takeIf { it.generation == generation && it.goal?.token == goal.token }?.let {
                    it.goalResetTask = null
                    it.goalResetDeadlineNanos = 0L
                }
            }
            reset(id, FootballBallResetExpectation(generation, goalToken = goal.token))
        }
    }.getOrNull() ?: return false
    val accepted = synchronized(this) {
        val entry = entries[id]
        if (entry != null && entry.generation == generation && entry.goal?.token == goal.token && entry.matchLockGeneration == null) {
            entry.goalResetTask?.cancel()
            entry.goalResetTask = task
            entry.goalResetDeadlineNanos = System.nanoTime() + delayTicks.coerceAtLeast(1L) * 50_000_000L
            true
        } else false
    }
    if (!accepted) task.cancel()
    return accepted
}

internal fun FootballBallLifecycleService.renderCallbacks(
    id: FootballFieldId,
    generation: Long,
    entities: FootballBallEntities,
    center: FootballLocation,
    pose: FootballBallPose?,
    responsive: Boolean,
    holdLease: FootballHoldLease? = null
): FootballBallLifecycleService.RenderCallbacks? {
    val lease = synchronized(this) {
        val entry = entries[id] ?: return null
        val visualId = entities.visual.uniqueId
        val hitboxId = entities.hitbox.uniqueId
        if (!acceptsEntityUpdate(entry, generation, visualId, hitboxId) ||
            holdLease != null && !FootballBallHolding.accepts(entry.generation, entry.holder, holdLease)
        ) return null
        val previous = entry.renderCenters.lastOrNull() ?: center
        val sequence = ++entry.renderSequence
        FootballBallLifecycleService.RenderLease(id, generation, visualId, hitboxId, sequence, holdLease) to FootballRenderFrame(
            id,
            generation,
            sequence,
            previous,
            center,
            pose,
            responsive
        )
    }
    return FootballBallLifecycleService.RenderCallbacks(
        frame = lease.second,
        guard = {
            synchronized(this) {
                acceptsRenderLifecycle(entries[id], lease.first)
            }
        },
        published = {
            synchronized(this) {
                val entry = entries[id] ?: return@synchronized false
                if (!acceptsRenderLifecycle(entry, lease.first) ||
                    lease.first.sequence <= entry.renderPublishedSequence
                ) return@synchronized false
                entry.renderPublishedSequence = lease.first.sequence
                entry.renderCenters.addLast(lease.second.center)
                while (entry.renderCenters.size > FootballBallLifecycleService.MAX_RENDER_CENTERS) {
                    entry.renderCenters.removeFirst()
                }
                true
            }
        },
        failed = { handleRenderFailure(lease.first) }
    )
}

internal fun FootballBallLifecycleService.acceptsRenderLifecycle(
    entry: FootballBallLifecycleService.Entry?,
    lease: FootballBallLifecycleService.RenderLease
): Boolean {
    val current = entry ?: return false
    return acceptsEntityUpdate(current, lease.generation, lease.visualId, lease.hitboxId) &&
        (lease.holdLease == null || FootballBallHolding.accepts(
            current.generation,
            current.holder,
            lease.holdLease
        ))
}

internal fun FootballBallLifecycleService.handleRenderFailure(
    lease: FootballBallLifecycleService.RenderLease,
    reason: String = "entity movement failed",
    extraGuard: (FootballBallLifecycleService.Entry) -> Boolean = { true }
) {
    val recovery = synchronized(this) {
        val entry = entries[lease.fieldId] ?: return
        if (!acceptsRenderLifecycle(entry, lease) || !extraGuard(entry)) return
        if (entry.kind == FootballBallRuntimeKind.TEMPORARY) {
            FootballBallLifecycleService.RenderFailureRecovery(detachTemporaryLocked(lease.fieldId), temporary = true)
        } else {
            val removedEntities = entry.entities
            removedEntities?.let(::forgetOwners)
            entry.generation = generations.next()
            entry.entities = null
            clearRuntime(entry)
            entry.state = FootballBallRuntimeRules.resetState(entry.field.ballSpawn)
            entry.pose = FootballBallRuntimeRules.resetPose()
            entry.progress = FootballProgressState(entry.field.ballSpawn)
            entry.status = FootballBallStatus.WAITING_CHUNK
            FootballBallLifecycleService.RenderFailureRecovery(
                removedEntities,
                temporary = false,
                recoveryDelay = settings.recoveryDelayTicks
            )
        }
    }
    recovery.removedEntities?.let(::removeEntities)
    if (recovery.temporary) {
        module.warnBall("Removed temporary football ${lease.fieldId.value}: $reason")
    } else {
        module.warnBall("Recovering football ${lease.fieldId.value}: $reason")
        requestSpawn(lease.fieldId, recovery.recoveryDelay)
    }
}

internal fun FootballBallLifecycleService.acceptsEntityUpdate(
    entry: FootballBallLifecycleService.Entry?,
    generation: Long,
    expectedVisualId: UUID,
    expectedHitboxId: UUID
): Boolean = entry != null && FootballBallEntityUpdateRules.accepts(
    entry.generation,
    generation,
    entry.entities?.visual?.uniqueId,
    expectedVisualId,
    entry.entities?.hitbox?.uniqueId,
    expectedHitboxId
)
