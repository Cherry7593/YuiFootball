package moe.yui.football

import org.bukkit.Location
import org.bukkit.profile.PlayerProfile

internal fun FootballBallLifecycleService.createTemporaryBallImpl(
    claim: FootballTemporaryBallCreateClaim,
    location: Location,
    skinOverride: PlayerProfile? = null
): FootballTemporaryBallCreateResult {
    val currentSettings = synchronized(this) {
        if (!acceptsTemporaryBallCreate(claim)) return FootballTemporaryBallCreateResult.SUPERSEDED
        settings
    }
    val chunkLoaded = location.world.isChunkLoaded(location.blockX shr 4, location.blockZ shr 4)
    val clear = if (chunkLoaded) {
        runCatching {
            FootballBallWorldPhysics.isClear(
                location.world,
                FootballLocation.from(location),
                currentSettings.radius
            )
        }.getOrNull()
    } else null
    when (FootballTemporaryBallCreatePolicy.placementStatus(chunkLoaded, clear)) {
        FootballTemporaryBallPlacementStatus.BLOCKED ->
            return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.BLOCKED)
        FootballTemporaryBallPlacementStatus.UNAVAILABLE ->
            return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
        FootballTemporaryBallPlacementStatus.CLEAR -> Unit
    }

    val runtimeId = generateTemporaryRuntimeId()
        ?: return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
    val spawn = FootballLocation.from(location)
    val field = runCatching { FootballTemporaryBallRules.runtimeField(runtimeId, spawn) }
        .getOrElse {
            return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
        }
    if (synchronized(this) { !acceptsTemporaryBallCreate(claim) }) {
        return FootballTemporaryBallCreateResult.SUPERSEDED
    }
    val entities = runCatching {
        renderer.spawn(location, runtimeId, currentSettings, profileOverride = skinOverride)
    }
        .getOrElse {
            return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
        }
    if (!renderer.isUsable(entities, location.world)) {
        removeEntities(entities)
        return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
    }
    val nowMillis = System.nanoTime() / 1_000_000L
    val generation = synchronized(this) {
        if (!acceptsTemporaryBallCreate(claim)) null else generations.next()
    }
    if (generation == null) {
        removeEntities(entities)
        return FootballTemporaryBallCreateResult.SUPERSEDED
    }
    val idle = FootballTemporaryBallRules.create(nowMillis)
    val candidate = FootballBallLifecycleService.Entry(
        field = field,
        generation = generation,
        status = FootballBallStatus.SPAWNED,
        kind = FootballBallRuntimeKind.TEMPORARY,
        temporary = FootballBallLifecycleService.TemporaryEntryRuntime(
            runtime = FootballTemporaryBallRuntime(claim.creatorId, idle),
            runtimeGeneration = generation,
            committed = false
        ),
        entities = entities,
        tickScheduled = true,
        state = FootballBallRuntimeRules.resetState(spawn),
        pose = FootballBallRuntimeRules.resetPose(),
        progress = FootballProgressState(spawn),
        playerMovementCursors = currentPlayerMovementBaseline()
    )
    val staged = synchronized(this) {
        if (!acceptsTemporaryBallCreate(claim) || entries.containsKey(runtimeId) || module.field(runtimeId) != null) {
            false
        } else {
            entries[runtimeId] = candidate
            true
        }
    }
    if (!staged) {
        removeEntities(entities)
        return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
    }
    if (!scheduleTemporaryExpiry(runtimeId)) {
        val removedCandidate = synchronized(this) {
            entries[runtimeId]?.takeIf { it === candidate }?.let { detachTemporaryLocked(runtimeId) }
        }
        removedCandidate?.let(::removeEntities)
        return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
    }
    // Creation already owns this location region; a one-tick delayed task cannot run
    // until the current region callback has completed the committed-state transition.
    val initialTickTask = runCatching {
        module.runAtBallLocationLater(location, 1L) { tick(runtimeId, generation) }
    }.getOrElse {
        val removedCandidate = synchronized(this) {
            entries[runtimeId]?.takeIf { it === candidate }?.let { detachTemporaryLocked(runtimeId) }
        }
        removedCandidate?.let(::removeEntities)
        return currentTemporaryBallCreateResult(claim, FootballTemporaryBallCreateResult.UNAVAILABLE)
    }
    var removed: FootballBallEntities? = null
    var rejection = FootballTemporaryBallCreateResult.UNAVAILABLE
    val result = synchronized(this) {
        if (!acceptsTemporaryBallCreate(claim)) {
            rejection = FootballTemporaryBallCreateResult.SUPERSEDED
            return@synchronized null
        }
        val current = entries[runtimeId]
        if (current !== candidate || current.temporary?.expiryTask == null || module.field(runtimeId) != null) {
            return@synchronized null
        }
        val previousId = temporaryByCreator.current(claim.creatorId)
            ?.takeIf { entries[it]?.kind == FootballBallRuntimeKind.TEMPORARY }
        val previous = previousId?.let { detachTemporaryLocked(it) }
        removed = previous
        current.temporary!!.committed = true
        temporaryByCreator.put(claim.creatorId, runtimeId)
        owners[entities.visual.uniqueId] = runtimeId
        owners[entities.hitbox.uniqueId] = runtimeId
        if (previousId == null) FootballTemporaryBallCreateResult.CREATED else FootballTemporaryBallCreateResult.REPLACED
    }
    if (result == null) {
        initialTickTask.cancel()
        val removedCandidate = synchronized(this) {
            entries[runtimeId]?.takeIf { it === candidate }?.let { detachTemporaryLocked(runtimeId) }
        }
        removedCandidate?.let(::removeEntities)
        return rejection
    }
    removed?.let(::removeEntities)
    return result
}

internal fun FootballBallLifecycleService.touchTemporary(
    entry: FootballBallLifecycleService.Entry,
    activity: FootballTemporaryBallActivity,
    nowMillis: Long
) {
    if (!FootballTemporaryBallActivityPolicy.refreshes(activity)) return
    val temporary = entry.temporary ?: return
    val nextIdle = FootballTemporaryBallRules.touchIfActive(
        temporary.runtime.idle,
        nowMillis,
        settings.testBall
    ) ?: return
    temporary.runtime = temporary.runtime.copy(idle = nextIdle)
}

internal fun FootballBallLifecycleService.acceptsTemporaryBallCreate(claim: FootballTemporaryBallCreateClaim): Boolean =
    running && temporaryCreateClaims.accepts(claim, serviceGeneration)

internal fun FootballBallLifecycleService.currentTemporaryBallCreateResult(
    claim: FootballTemporaryBallCreateClaim,
    currentResult: FootballTemporaryBallCreateResult
): FootballTemporaryBallCreateResult = synchronized(this) {
    if (acceptsTemporaryBallCreate(claim)) currentResult else FootballTemporaryBallCreateResult.SUPERSEDED
}

internal fun FootballBallLifecycleService.generateTemporaryRuntimeId(): FootballFieldId? {
    repeat(16) {
        val candidate = FootballTemporaryBallRules.newRuntimeId()
        if (module.field(candidate) == null && synchronized(this) { !entries.containsKey(candidate) }) return candidate
    }
    return null
}

internal fun FootballBallLifecycleService.removeTemporary(
    id: FootballFieldId,
    expectation: FootballBallResetExpectation?
): Result<Unit> {
    val removed = synchronized(this) {
        val entry = entries[id] ?: return Result.failure(IllegalStateException("field-not-found"))
        if (entry.kind != FootballBallRuntimeKind.TEMPORARY) {
            return Result.failure(IllegalStateException("field-not-temporary"))
        }
        if (!FootballBallResetRules.accepts(
                entry.generation,
                entry.stillToken,
                entry.goalToken,
                entry.holdToken,
                expectation,
                entry.tickScheduled
            )
        ) return Result.failure(IllegalStateException("stale-generation"))
        detachTemporaryLocked(id)
    }
    removed?.let(::removeEntities)
    return Result.success(Unit)
}

internal fun FootballBallLifecycleService.detachTemporaryLocked(id: FootballFieldId): FootballBallEntities? {
    val entry = entries[id] ?: return null
    if (entry.kind != FootballBallRuntimeKind.TEMPORARY) return null
    entries.remove(id)
    entry.temporary?.let { temporary ->
        temporary.expiryTask?.cancel()
        temporary.expiryTask = null
        temporaryByCreator.remove(temporary.runtime.creatorId, id)
    }
    clearRuntime(entry)
    return entry.entities?.also(::forgetOwners)
}

internal fun FootballBallLifecycleService.scheduleTemporaryExpiry(id: FootballFieldId): Boolean {
    val request = synchronized(this) {
        val entry = entries[id] ?: return false
        val temporary = entry.temporary ?: return false
        if (!running || entry.kind != FootballBallRuntimeKind.TEMPORARY || temporary.expiryTask != null) {
            return false
        }
        val timeoutSettings = settings.testBall
        val delay = FootballTemporaryBallRules.remainingTicks(
            temporary.runtime.idle,
            System.nanoTime() / 1_000_000L,
            timeoutSettings
        ).coerceAtLeast(1L)
        Triple(
            FootballTemporaryBallRules.expiryGuard(
                id,
                temporary.runtimeGeneration,
                temporary.runtime.idle,
                timeoutSettings
            ),
            timeoutSettings,
            delay
        )
    }
    val task = runCatching {
        module.runFootballGlobalLater(request.third) {
            checkTemporaryExpiry(request.first, request.second)
        }
    }.getOrElse {
        val removed = synchronized(this) {
            entries[request.first.runtimeId]?.takeIf { entry ->
                entry.temporary?.runtimeGeneration == request.first.generation
            }?.let { detachTemporaryLocked(request.first.runtimeId) }
        }
        removed?.let(::removeEntities)
        if (removed != null) {
            module.warnBall("Removed temporary football ${request.first.runtimeId.value}: expiry scheduling failed")
        }
        return false
    }
    val accepted = synchronized(this) {
        val entry = entries[id]
        val temporary = entry?.temporary
        if (running && entry?.kind == FootballBallRuntimeKind.TEMPORARY &&
            temporary?.runtimeGeneration == request.first.generation && temporary.expiryTask == null
        ) {
            temporary.expiryTask = task
            true
        } else false
    }
    if (!accepted) task.cancel()
    return accepted
}

internal fun FootballBallLifecycleService.checkTemporaryExpiry(
    guard: FootballTemporaryBallExpiryGuard,
    timeoutSettings: FootballTemporaryBallSettings
) {
    var removed: FootballBallEntities? = null
    var reschedule = false
    synchronized(this) {
        val entry = entries[guard.runtimeId] ?: return
        val temporary = entry.temporary ?: return
        if (!running || entry.kind != FootballBallRuntimeKind.TEMPORARY ||
            temporary.runtimeGeneration != guard.generation
        ) return
        temporary.expiryTask = null
        val nowMillis = System.nanoTime() / 1_000_000L
        val currentGuard = FootballTemporaryBallRules.acceptsExpiry(
            guard,
            guard.runtimeId,
            temporary.runtimeGeneration,
            temporary.runtime.idle,
            timeoutSettings
        )
        if (!temporary.committed || !currentGuard || !FootballTemporaryBallRules.expired(
                temporary.runtime.idle,
                nowMillis,
                timeoutSettings
            )
        ) {
            reschedule = true
        } else removed = detachTemporaryLocked(guard.runtimeId)
    }
    removed?.let(::removeEntities)
    if (reschedule) scheduleTemporaryExpiry(guard.runtimeId)
}
