package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.profile.PlayerProfile
import org.bukkit.event.entity.EntityRemoveEvent
import org.bukkit.util.Vector
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal object FootballTickContinuationPolicy {
    fun shouldContinue(
        kind: FootballBallRuntimeKind,
        sleeping: Boolean,
        pendingPlayerMovement: Boolean,
        outOfPlayGrace: Boolean,
        pendingShot: Boolean
    ): Boolean = pendingShot || when (kind) {
        FootballBallRuntimeKind.TEMPORARY -> !sleeping || pendingPlayerMovement
        FootballBallRuntimeKind.FIELD -> pendingPlayerMovement ||
            FootballRecoveryPolicy.shouldContinueTick(sleeping, outOfPlayGrace)
    }
}

internal class FootballBallLifecycleService(
    internal val module: FootballModule,
    internal val renderer: FootballBallRenderer
) {
    internal data class CompensatedHoldTarget(
        val entity: Entity,
        val center: FootballLocation
    )
    internal data class Entry(
        var field: FootballField,
        var generation: Long,
        var status: FootballBallStatus,
        val kind: FootballBallRuntimeKind = FootballBallRuntimeKind.FIELD,
        var temporary: TemporaryEntryRuntime? = null,
        var entities: FootballBallEntities? = null,
        var spawnScheduled: Boolean = false,
        var tickScheduled: Boolean = false,
        var state: FootballMotionState = FootballBallRuntimeRules.resetState(field.ballSpawn),
        var pose: FootballBallPose = FootballBallRuntimeRules.resetPose(),
        var contacts: Set<UUID> = emptySet(),
        var stopConsumedPlayers: Set<UUID> = emptySet(),
        var outsideTicks: Int = 0,
        var playOutsideTicks: Int = 0,
        var progress: FootballProgressState = FootballProgressState(field.ballSpawn),
        var controller: FootballController? = null,
        var goal: FootballGoalLock? = null,
        var stillToken: Long = 0L,
        var stillTask: ScheduledTask? = null,
        var stillDue: Boolean = false,
        var goalToken: Long = 0L,
        var goalResetTask: ScheduledTask? = null,
        var goalResetDeadlineNanos: Long = 0L,
        var goalResetRemainingTicks: Long = 0L,
        var holder: FootballBallHolder? = null,
        var matchLockGeneration: Long? = null,
        var holdToken: Long = 0L,
        var holdTask: ScheduledTask? = null,
        var releasePending: Boolean = false,
        val playerMovementCursors: MutableMap<UUID, FootballPlayerMovementCursor> = linkedMapOf(),
        val kickCooldowns: FootballKickCooldownState = FootballKickCooldownState(),
        val shots: FootballAcceptedShotQueue = FootballAcceptedShotQueue(),
        var renderSequence: Long = 0L,
        var renderPublishedSequence: Long = 0L,
        val renderCenters: ArrayDeque<FootballLocation> = ArrayDeque()
    )

    internal data class TemporaryEntryRuntime(
        var runtime: FootballTemporaryBallRuntime,
        val runtimeGeneration: Long,
        var expiryTask: ScheduledTask? = null,
        var committed: Boolean = true
    )

    internal data class TickInput(
        val field: FootballField,
        val generation: Long,
        val state: FootballMotionState,
        val pose: FootballBallPose,
        val contacts: Set<UUID>,
        val stopConsumedPlayers: Set<UUID>,
        val outsideTicks: Int,
        val playOutsideTicks: Int,
        val progress: FootballProgressState,
        val controller: FootballController?,
        val settings: FootballBallSettings,
        val shotController: FootballController?,
        val playedShot: Boolean,
        val kickCooldownFeedback: List<FootballKickCooldownFeedback>,
        val kind: FootballBallRuntimeKind,
        val scope: FootballInteractionScope,
        val playerMovementCursors: Map<UUID, FootballPlayerMovementCursor>
    )

    internal data class FootballKickCooldownFeedback(
        val playerId: UUID,
        val deadlineMillis: Long,
        val lifecycle: FootballShotLifecycleStamp,
        val feedbackGeneration: FootballKickFeedbackGeneration
    )

    private data class TickScheduleRequest(
        val fieldId: FootballFieldId,
        val generation: Long,
        val position: FootballLocation,
        val kind: FootballBallRuntimeKind
    )

    internal data class HoldFollowUpdate(
        val field: FootballField,
        val entities: FootballBallEntities,
        val center: FootballLocation,
        val controller: FootballController,
        val generation: Long,
        val token: Long,
        val moved: Boolean,
        val recoverOut: Boolean
    )

    internal data class ReleaseAttempt(
        val lease: FootballHoldLease,
        val position: FootballLocation,
        val settings: FootballBallSettings
    )

    internal data class RenderUpdate(
        val fieldId: FootballFieldId,
        val generation: Long,
        val entities: FootballBallEntities?,
        val position: FootballLocation,
        val pose: FootballBallPose? = null
    )

    internal data class RenderLease(
        val fieldId: FootballFieldId,
        val generation: Long,
        val visualId: UUID,
        val hitboxId: UUID,
        val sequence: Long,
        val holdLease: FootballHoldLease? = null
    )

    internal data class RenderCallbacks(
        val frame: FootballRenderFrame,
        val guard: () -> Boolean,
        val published: () -> Boolean,
        val failed: () -> Unit
    )

    internal data class QueuedClickShot(
        val runtimeId: FootballFieldId,
        val submission: FootballShotSubmission.Accepted,
        val lifecycle: FootballShotLifecycleStamp,
        val claim: FootballClickClaim
    )

    internal data class RecoveryFeedbackLease(
        val fieldId: FootballFieldId,
        val serviceGeneration: Long,
        val ballGeneration: Long
    )

    private data class ResetCommit(
        val removedEntities: FootballBallEntities?,
        val feedbackLease: RecoveryFeedbackLease
    )

    internal data class RenderFailureRecovery(
        val removedEntities: FootballBallEntities?,
        val temporary: Boolean,
        val recoveryDelay: Long = 0L
    )

    internal val entries = linkedMapOf<FootballFieldId, Entry>()
    internal val owners = hashMapOf<UUID, FootballFieldId>()
    internal val temporaryByCreator = FootballTemporaryBallCreatorIndex()
    internal val temporaryCreateClaims = FootballTemporaryBallCreateClaims()
    internal val clickClaims = FootballClickClaimState()
    internal val players = ConcurrentHashMap<UUID, FootballTrackedPlayerSnapshot>()
    private val playerContinuities = AtomicLong()
    internal val generations = FootballGenerationSequence()
    internal var settings = FootballBallSettings()
    internal var running = false
    internal var serviceGeneration = 0L

    fun start(fields: Collection<FootballField>, settings: FootballBallSettings) {
        synchronized(this) {
            serviceGeneration++
            running = true
            this.settings = settings
        }
        fields.forEach(::syncField)
    }

    fun reload(fields: Collection<FootballField>, settings: FootballBallSettings) { stop(); start(fields, settings) }

    fun stop() {
        val entities = synchronized(this) {
            running = false
            serviceGeneration++
            entries.values.forEach {
                it.holdTask?.cancel()
                it.stillTask?.cancel()
                it.goalResetTask?.cancel()
                it.temporary?.expiryTask?.cancel()
            }
            val result = entries.values.mapNotNull { it.entities }
            entries.clear(); owners.clear(); temporaryByCreator.clear(); temporaryCreateClaims.clear()
            clickClaims.clear(); players.clear()
            result
        }
        entities.forEach(::removeEntities)
    }

    fun isHeldBy(playerId: UUID): Boolean = synchronized(this) {
        entries.values.any { it.holder?.playerId == playerId }
    }

    fun hasTemporaryBallNear(location: FootballLocation, maxDistance: Double): Boolean = synchronized(this) {
        entries.values.any { entry ->
            entry.kind == FootballBallRuntimeKind.TEMPORARY && entry.temporary?.committed == true &&
                entry.entities != null &&
                FootballTemporaryBallRules.isNear(entry.state.position, location, maxDistance)
        }
    }

    fun claimTemporaryBallCreate(creatorId: UUID): FootballTemporaryBallCreateClaim? = synchronized(this) {
        if (!running) return null
        FootballTemporaryBallCreateClaim(
            creatorId,
            serviceGeneration,
            generations.next(),
            settings.radius,
            settings.testBall.idleTimeoutTicks
        ).also {
            temporaryCreateClaims.put(it)
        }
    }

    fun cancelTemporaryBallCreate(claim: FootballTemporaryBallCreateClaim): Boolean = synchronized(this) {
        temporaryCreateClaims.cancel(claim, serviceGeneration)
    }

    fun completeTemporaryBallCreate(claim: FootballTemporaryBallCreateClaim): Boolean = synchronized(this) {
        temporaryCreateClaims.complete(claim, serviceGeneration)
    }

    fun consumeTemporaryBallCreateFeedback(claim: FootballTemporaryBallCreateClaim): Boolean = synchronized(this) {
        temporaryCreateClaims.consumeFeedback(claim)
    }

    fun createTemporaryBall(
        claim: FootballTemporaryBallCreateClaim,
        location: Location,
        skinOverride: PlayerProfile? = null
    ): FootballTemporaryBallCreateResult = createTemporaryBallImpl(claim, location, skinOverride)

    fun syncField(field: FootballField) {
        var removed: FootballBallEntities? = null
        var appearance: Triple<RenderLease, FootballBallEntities, FootballFieldSkinOverride?>? = null
        synchronized(this) {
            if (!running) return
            var current = entries[field.id]
            if (current?.kind == FootballBallRuntimeKind.TEMPORARY) {
                removed = detachTemporaryLocked(field.id)
                current = null
            }
            if (current != null && FootballFieldRuntimeRules.mayReuse(current.field, field)) {
                val skinChanged = current.field.ballSkin != field.ballSkin
                current.field = field
                val entities = current.entities
                if (skinChanged && current.kind == FootballBallRuntimeKind.FIELD && entities != null) {
                    val lease = RenderLease(
                        field.id,
                        current.generation,
                        entities.visual.uniqueId,
                        entities.hitbox.uniqueId,
                        current.renderSequence
                    )
                    appearance = Triple(lease, entities, field.ballSkin)
                }
            } else {
                current?.let(::clearRuntime)
                removed = current?.entities
                removed?.let(::forgetOwners)
                entries[field.id] = Entry(
                    field, generations.next(),
                    if (field.enabled) FootballBallStatus.WAITING_CHUNK else FootballBallStatus.DISABLED
                )
            }
        }
        removed?.let(::removeEntities)
        appearance?.let { (lease, entities, targetSkin) ->
            renderer.updateSkin(
                entities,
                settings,
                targetSkin,
                guard = {
                    synchronized(this) {
                        val entry = entries[field.id]
                        acceptsRenderLifecycle(entry, lease) && entry?.field?.ballSkin == targetSkin
                    }
                },
                onFailure = {
                    handleRenderFailure(lease, "skin update failed") { it.field.ballSkin == targetSkin }
                }
            )
        }
        if (field.enabled) requestSpawn(field.id, 1L)
    }

    fun removeField(id: FootballFieldId) {
        val entities = synchronized(this) {
            val current = entries[id] ?: return
            if (current.kind == FootballBallRuntimeKind.TEMPORARY) {
                detachTemporaryLocked(id)
            } else {
                entries.remove(id)
                clearRuntime(current)
                current.entities?.also(::forgetOwners)
            }
        }
        entities?.let(::removeEntities)
    }

    fun status(id: FootballFieldId): FootballBallStatus = synchronized(this) {
        entries[id]?.status ?: if (module.field(id)?.enabled == true) FootballBallStatus.WAITING_CHUNK else FootballBallStatus.DISABLED
    }

    fun feedbackViews(): List<FootballBallFeedbackView> = synchronized(this) {
        entries.values.filter { FootballBallRuntimePolicy.exposesFieldFeedback(it.kind) }
            .map { FootballBallFeedbackView(it.field, it.status, it.controller, it.goal) }
    }

    fun feedbackView(id: FootballFieldId): FootballBallFeedbackView? = synchronized(this) {
        entries[id]?.takeIf { FootballBallRuntimePolicy.exposesFieldFeedback(it.kind) }
            ?.let { FootballBallFeedbackView(it.field, it.status, it.controller, it.goal) }
    }

    fun updatePlayer(snapshot: FootballPlayerSnapshot) {
        val tracked = synchronized(this) {
            if (!running) return
            players.compute(snapshot.playerId) { _, current ->
                FootballPlayerSnapshotTimeline.updateMovement(current, snapshot, ::nextPlayerContinuity)
            } ?: FootballTrackedPlayerSnapshot(snapshot, nextPlayerContinuity())
        }
        wakeForPlayer(tracked, snapshot)
    }

    fun updatePlayerSneaking(update: FootballPlayerSnapshot) {
        val tracked = synchronized(this) {
            if (!running) return
            players.compute(update.playerId) { _, current ->
                FootballPlayerSnapshotTimeline.updateSneaking(current, update, ::nextPlayerContinuity)
            } ?: FootballTrackedPlayerSnapshot(update, nextPlayerContinuity())
        }
        wakeForPlayer(tracked, update)
    }

    private fun wakeForPlayer(
        tracked: FootballTrackedPlayerSnapshot,
        eventSnapshot: FootballPlayerSnapshot
    ) {
        val wake = synchronized(this) {
            if (!running) return
            entries.values.mapNotNull { entry ->
                refreshStopConsumption(entry, eventSnapshot)
                if (!entry.field.enabled || entry.entities == null || !entry.state.sleeping ||
                    !FootballBallInputRules.accepts(entry.goal, entry.holder) || entry.matchLockGeneration != null
                ) return@mapNotNull null
                if (entry.tickScheduled) return@mapNotNull null
                val grace = allowsTotalArea(entry)
                val overlaps = FootballBallInteraction.sweptEligibleOverlaps(
                        entry.field,
                        entry.state.position,
                        entry.state.position,
                        eventSnapshot,
                        settings,
                        grace,
                        interactionScope(entry)
                    )
                if (!overlaps) {
                    entry.playerMovementCursors[tracked.snapshot.playerId] = FootballPlayerMovementCursor(
                        eventSnapshot.current,
                        tracked.continuity
                    )
                    entry.contacts = entry.contacts - tracked.snapshot.playerId
                    return@mapNotNull null
                }
                entry.playerMovementCursors[tracked.snapshot.playerId] = FootballPlayerMovementCursor(
                    eventSnapshot.previous,
                    tracked.continuity
                )
                entry.tickScheduled = true
                TickScheduleRequest(entry.field.id, entry.generation, entry.state.position, entry.kind)
            }
        }
        wake.forEach { dispatchTick(it, 1L) }
    }

    fun removePlayer(id: UUID) {
        players.remove(id)
        synchronized(this) {
            temporaryCreateClaims.remove(id)
            entries.values.forEach { entry ->
                entry.contacts = entry.contacts - id
                entry.stopConsumedPlayers = FootballBallStopping.removePlayer(entry.stopConsumedPlayers, id)
                entry.playerMovementCursors.remove(id)
                entry.kickCooldowns.removePlayer(id)
                entry.shots.removePlayer(id)
            }
            clickClaims.removePlayer(id)
        }
    }

    internal fun queueShot(
        entity: Entity,
        request: FootballShotRequest,
        playerTick: Int
    ): FootballShotSubmission = queueShotImpl(entity, request, playerTick)

    internal fun queueCompensatedShot(
        aim: FootballAimRequest,
        request: FootballShotRequest,
        playerTick: Int
    ): FootballShotSubmission = queueCompensatedShotImpl(aim, request, playerTick)

    internal fun compensatedHoldTarget(
        aim: FootballAimRequest,
        request: FootballHoldRequest
    ): CompensatedHoldTarget? = compensatedHoldTargetImpl(aim, request)

    internal fun acceptsKickFeedback(stamp: FootballShotLifecycleStamp): Boolean = synchronized(this) {
        if (!running || serviceGeneration != stamp.serviceGeneration) return@synchronized false
        val entry = entries[stamp.fieldId] ?: return@synchronized false
        entry.generation == stamp.ballGeneration && entry.goal == null && entry.holder == null && entry.matchLockGeneration == null &&
            entry.entities != null && owners[stamp.hitboxId] == stamp.fieldId
    }

    internal fun tryHold(
        entity: Entity,
        request: FootballHoldRequest,
        task: ScheduledTask,
        playerTick: Int
    ): FootballHoldAttempt = tryHoldImpl(entity, request, task, playerTick)

    fun abortHold(lease: FootballHoldLease) {
        reset(lease.fieldId, FootballBallResetExpectation(lease.generation, holdToken = lease.token))
    }

    fun resetHeldBy(playerId: UUID) {
        val target = synchronized(this) {
            entries.values.firstNotNullOfOrNull { entry ->
                entry.holder?.takeIf { it.playerId == playerId }?.let {
                    entry.field.id to FootballBallResetExpectation(entry.generation, holdToken = it.token)
                }
            }
        } ?: return
        reset(target.first, target.second)
    }

    fun followHold(lease: FootballHoldLease, player: Player): Boolean = followHoldImpl(lease, player)

    fun requestRelease(request: FootballReleaseRequest): Boolean = requestReleaseImpl(request)

    fun reset(id: FootballFieldId): Result<Unit> = resetInternal(id, null).map { }

    fun setMatchLock(id: FootballFieldId, matchGeneration: Long, locked: Boolean): Boolean {
        var resumeGoalReset: GoalResetSchedule? = null
        val update = synchronized(this) {
            val entry = entries[id]?.takeIf { it.kind == FootballBallRuntimeKind.FIELD } ?: return false
            if (locked) {
                entry.matchLockGeneration = matchGeneration
                invalidateRenderHistory(entry)
                clearHolder(entry)
                entry.state = entry.state.copy(velocity = Vector(), sleeping = true)
                entry.contacts = emptySet()
                entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
                entry.shots.clear()
                entry.tickScheduled = false
                invalidateStillCheck(entry)
                entry.goalResetTask?.let { task ->
                    task.cancel()
                    entry.goalResetTask = null
                    entry.goalResetRemainingTicks = remainingTicks(entry.goalResetDeadlineNanos)
                    entry.goalResetDeadlineNanos = 0L
                }
            } else {
                if (entry.matchLockGeneration != matchGeneration) return false
                entry.matchLockGeneration = null
                invalidateRenderHistory(entry)
                val goal = entry.goal
                if (goal != null && entry.goalResetRemainingTicks > 0L) {
                    resumeGoalReset = GoalResetSchedule(entry.generation, goal, entry.goalResetRemainingTicks)
                    entry.goalResetRemainingTicks = 0L
                }
            }
            Triple(entry.generation, entry.entities, entry.state.position)
        }
        val entities = update.second
        val position = update.third
        if (entities != null) {
            val world = module.world(position.world) ?: return true
            renderCallbacks(
                id,
                update.first,
                entities,
                position,
                pose = null,
                responsive = !locked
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
        }
        if (!locked) {
            resumeGoalReset?.let { scheduleGoalReset(id, it.generation, it.goal, it.delayTicks) }
            if (resumeGoalReset == null) scheduleTick(id, 1L)
        }
        return true
    }

    internal fun reset(id: FootballFieldId, expectation: FootballBallResetExpectation?): Result<Unit> =
        resetInternal(id, expectation).map { }

    internal fun resetForRecoveryFeedback(
        id: FootballFieldId,
        expectation: FootballBallResetExpectation?
    ): Result<RecoveryFeedbackLease> = resetInternal(id, expectation).mapCatching { lease ->
        checkNotNull(lease) { "temporary-ball-has-no-recovery-feedback" }
    }

    private fun resetInternal(
        id: FootballFieldId,
        expectation: FootballBallResetExpectation?
    ): Result<RecoveryFeedbackLease?> {
        if (synchronized(this) { entries[id]?.kind == FootballBallRuntimeKind.TEMPORARY }) {
            return removeTemporary(id, expectation).map { null }
        }
        val target = synchronized(this) {
            val entry = entries[id] ?: return Result.failure(IllegalStateException("field-not-found"))
            if (entry.kind != FootballBallRuntimeKind.FIELD) {
                return Result.failure(IllegalStateException("field-not-formal"))
            }
            if (!entry.field.enabled) return Result.failure(IllegalStateException("field-disabled"))
            if (!FootballBallResetRules.accepts(
                    entry.generation, entry.stillToken, entry.goalToken, entry.holdToken,
                    expectation, entry.tickScheduled
                )
            ) return Result.failure(IllegalStateException("stale-generation"))
            entry.generation to entry.field.ballSpawn
        }
        val targetWorld = module.world(target.second.world)
        val commit = synchronized(this) {
            val entry = entries[id] ?: return Result.failure(IllegalStateException("field-not-found"))
            if (entry.kind != FootballBallRuntimeKind.FIELD) {
                return Result.failure(IllegalStateException("field-not-formal"))
            }
            if (!entry.field.enabled) return Result.failure(IllegalStateException("field-disabled"))
            if (entry.generation != target.first || !FootballBallResetRules.accepts(
                    entry.generation, entry.stillToken, entry.goalToken, entry.holdToken,
                    expectation, entry.tickScheduled
                )
            ) {
                return Result.failure(IllegalStateException("stale-generation"))
            }
            entry.generation = generations.next()
            val feedbackLease = RecoveryFeedbackLease(id, serviceGeneration, entry.generation)
            clearRuntime(entry)
            entry.state = FootballBallRuntimeRules.resetState(entry.field.ballSpawn)
            entry.pose = FootballBallRuntimeRules.resetPose()
            entry.progress = FootballProgressState(entry.field.ballSpawn)
            entry.playerMovementCursors.replaceWith(currentPlayerMovementBaseline())
            val removedEntities = entry.entities
            removedEntities?.let(::forgetOwners)
            entry.entities = null
            entry.status = when {
                targetWorld == null -> FootballBallStatus.FAILED
                else -> FootballBallStatus.WAITING_CHUNK
            }
            ResetCommit(removedEntities, feedbackLease)
        }
        commit.removedEntities?.let(::removeEntities)
        requestSpawn(id, 1L)
        if (targetWorld == null) return Result.failure(IllegalStateException("world-unavailable"))
        return Result.success(commit.feedbackLease)
    }

    fun wakeNear(location: Location) {
        val point = FootballLocation.from(location)
        val ids = synchronized(this) {
            entries.values.asSequence()
                .filter {
                    it.field.enabled && it.entities != null && it.state.sleeping && it.goal == null &&
                        it.holder == null && it.state.position.world == point.world
                }
                .filter {
                    val dx = it.state.position.x - point.x
                    val dy = it.state.position.y - point.y
                    val dz = it.state.position.z - point.z
                    dx * dx + dy * dy + dz * dz <= 4.0
                }
                .map { it.field.id }
                .toList()
        }
        ids.forEach { scheduleTick(it, 1L) }
    }

    fun onChunkLoad(world: String, chunkX: Int, chunkZ: Int) {
        val ids = synchronized(this) {
            if (!running) return
            entries.values.filter {
                it.kind == FootballBallRuntimeKind.FIELD && it.field.enabled && it.field.ballSpawn.world == world
            }
                .filter { chunkCoordinate(it.field.ballSpawn.x) == chunkX && chunkCoordinate(it.field.ballSpawn.z) == chunkZ }
                .onEach { it.spawnScheduled = false }
                .map { it.field.id }
        }
        ids.forEach { requestSpawn(it, 1L) }
    }

    fun onEntityRemoved(entity: Entity, cause: EntityRemoveEvent.Cause) {
        var removedTemporary: FootballBallEntities? = null
        val recovery = synchronized(this) {
            val id = owners.remove(entity.uniqueId) ?: return
            val entry = entries[id] ?: return
            val pair = entry.entities ?: return
            if (entity.uniqueId != pair.visual.uniqueId && entity.uniqueId != pair.hitbox.uniqueId) return
            if (entry.kind == FootballBallRuntimeKind.TEMPORARY) {
                removedTemporary = detachTemporaryLocked(id)
                return@synchronized null
            }
            forgetOwners(pair)
            entry.generation = generations.next()
            entry.entities = null
            entry.tickScheduled = false
            clearRuntime(entry)
            entry.status = if (entry.field.enabled) FootballBallStatus.WAITING_CHUNK else FootballBallStatus.DISABLED
            Triple(id, pair, if (cause == EntityRemoveEvent.Cause.UNLOAD) 1L else settings.recoveryDelayTicks)
        }
        removedTemporary?.let(::removeEntities)
        if (recovery == null) return
        removeEntities(recovery.second)
        requestSpawn(recovery.first, recovery.third)
    }

    internal fun requestSpawn(id: FootballFieldId, delayTicks: Long) {
        val request = synchronized(this) {
            val entry = entries[id] ?: return
            if (entry.kind != FootballBallRuntimeKind.FIELD || !running ||
                !FootballBallLifecycleRules.maySchedule(entry.field.enabled, entry.entities != null, entry.spawnScheduled)
            ) return
            entry.spawnScheduled = true
            Triple(entry.field, entry.generation, settings)
        }
        val world = module.world(request.first.ballSpawn.world)
        if (world == null) { failSpawn(id, request.second, "world unavailable"); return }
        val spawn = request.first.ballSpawn
        if (!world.isChunkLoaded(chunkCoordinate(spawn.x), chunkCoordinate(spawn.z))) {
            synchronized(this) {
                entries[id]?.takeIf { it.generation == request.second }?.let {
                    it.spawnScheduled = false
                    it.status = FootballBallStatus.WAITING_CHUNK
                }
            }
            return
        }
        val location = Location(world, spawn.x, spawn.y, spawn.z)
        runCatching {
            module.runAtBallLocationLater(location, delayTicks) {
                spawnAtLocation(id, request.second, location, request.third)
            }
        }.onFailure {
            failSpawn(id, request.second, "spawn scheduling failed")
        }
    }

    private fun spawnAtLocation(id: FootballFieldId, generation: Long, location: Location, settings: FootballBallSettings) {
        val fieldSkin = synchronized(this) {
            val entry = entries[id] ?: return
            if (entry.kind != FootballBallRuntimeKind.FIELD || entry.generation != generation || !running || !entry.field.enabled) return
            entry.spawnScheduled = false
            if (!location.world.isChunkLoaded(location.blockX shr 4, location.blockZ shr 4)) { entry.status = FootballBallStatus.WAITING_CHUNK; return }
            if (entry.entities != null) return
            entry.field.ballSkin
        }
        val stale = location.world.getNearbyEntities(location, 2.0, 2.0, 2.0)
            .filter { renderer.isOwned(it) && renderer.fieldId(it) == id }
        if (stale.isNotEmpty()) { stale.forEach(module::removeBallEntity); requestSpawn(id, 1L); return }
        val entities = runCatching {
            renderer.spawn(location, id, settings, fieldSkin = fieldSkin)
        }.getOrElse { failSpawn(id, generation, it.message ?: "spawn failed"); return }
        if (!renderer.isUsable(entities, location.world)) {
            removeEntities(entities)
            failSpawn(id, generation, "spawned entity pair became invalid")
            return
        }
        val accepted = synchronized(this) {
            val entry = entries[id]
            if (entry != null && running && FootballBallLifecycleRules.acceptsSpawn(entry.generation, generation, entry.field.enabled, entry.entities != null)) {
                entry.entities = entities; entry.status = FootballBallStatus.SPAWNED
                entry.state = FootballBallRuntimeRules.resetState(entry.field.ballSpawn)
                entry.pose = FootballBallRuntimeRules.resetPose()
                entry.progress = FootballProgressState(entry.field.ballSpawn)
                entry.playerMovementCursors.replaceWith(currentPlayerMovementBaseline())
                owners[entities.visual.uniqueId] = id; owners[entities.hitbox.uniqueId] = id
                true
            } else false
        }
        if (!accepted) removeEntities(entities) else scheduleTick(id, 1L)
    }

    internal fun scheduleTick(id: FootballFieldId, delay: Long): Boolean {
        val request = synchronized(this) {
            val entry = entries[id] ?: return false
            if (!running || !entry.field.enabled || entry.entities == null ||
                entry.goal != null || entry.holder != null || entry.matchLockGeneration != null
            ) return false
            if (entry.tickScheduled) return true
            entry.tickScheduled = true
            TickScheduleRequest(id, entry.generation, entry.state.position, entry.kind)
        }
        return dispatchTick(request, delay)
    }

    private fun dispatchTick(request: TickScheduleRequest, delay: Long): Boolean {
        val world = module.world(request.position.world) ?: run {
            failTickDispatch(request, "world unavailable")
            return false
        }
        return runCatching {
            module.runAtBallLocationLater(
                Location(world, request.position.x, request.position.y, request.position.z),
                delay
            ) { tick(request.fieldId, request.generation) }
        }.fold(
            onSuccess = { true },
            onFailure = {
                failTickDispatch(request, "tick scheduling failed")
                false
            }
        )
    }

    private fun failTickDispatch(request: TickScheduleRequest, warning: String) {
        var removedFormal: FootballBallEntities? = null
        var recoverFormal = false
        val removeTemporary = synchronized(this) {
            val entry = entries[request.fieldId]
            if (!running || entry == null || entry.generation != request.generation) return@synchronized false
            entry.tickScheduled = false
            if (entry.kind == FootballBallRuntimeKind.TEMPORARY) return@synchronized true
            recoverFormal = true
            removedFormal = entry.entities
            removedFormal?.let(::forgetOwners)
            entry.generation = generations.next()
            entry.entities = null
            clearRuntime(entry)
            entry.state = FootballBallRuntimeRules.resetState(entry.field.ballSpawn)
            entry.pose = FootballBallRuntimeRules.resetPose()
            entry.progress = FootballProgressState(entry.field.ballSpawn)
            entry.status = FootballBallStatus.WAITING_CHUNK
            false
        }
        if (removeTemporary) {
            recoverTechnical(request.fieldId, request.generation, warning)
        } else if (recoverFormal) {
            removedFormal?.let(::removeEntities)
            module.warnBall("Recovering football ${request.fieldId.value}: $warning")
            requestSpawn(request.fieldId, settings.recoveryDelayTicks)
        }
    }

    internal fun clearRuntime(entry: Entry) {
        clearHolder(entry)
        entry.pose = FootballBallRuntimeRules.resetPose()
        entry.contacts = emptySet()
        entry.stopConsumedPlayers = FootballBallStopping.clear(entry.stopConsumedPlayers)
        entry.outsideTicks = 0; entry.playOutsideTicks = 0
        entry.controller = null; entry.goal = null
        invalidateStillCheck(entry)
        entry.goalResetTask?.cancel()
        entry.goalResetTask = null
        entry.goalResetDeadlineNanos = 0L
        entry.goalResetRemainingTicks = 0L
        entry.goalToken++
        entry.playerMovementCursors.clear()
        entry.kickCooldowns.clear(); entry.shots.clear(); entry.spawnScheduled = false; entry.tickScheduled = false
        entry.renderSequence = 0L
        entry.renderPublishedSequence = 0L
        entry.renderCenters.clear()
        clickClaims.removeRuntime(entry.field.id)
    }

    internal fun invalidateRenderHistory(entry: Entry) {
        entry.renderPublishedSequence = 0L
        entry.renderCenters.clear()
        clickClaims.removeRuntime(entry.field.id)
    }

    internal fun clearHolder(entry: Entry) {
        entry.holdTask?.cancel()
        entry.holdTask = null
        entry.holder = null
        entry.releasePending = false
        entry.holdToken++
    }

    internal fun invalidateStillCheck(entry: Entry): Long {
        entry.stillTask?.cancel()
        entry.stillTask = null
        entry.stillDue = false
        return ++entry.stillToken
    }

    private data class GoalResetSchedule(val generation: Long, val goal: FootballGoalLock, val delayTicks: Long)

    private fun remainingTicks(deadlineNanos: Long): Long {
        if (deadlineNanos <= 0L) return 1L
        val remaining = (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
        return ((remaining + 49_999_999L) / 50_000_000L).coerceAtLeast(1L)
    }

    private fun refreshStopConsumption(entry: Entry, snapshot: FootballPlayerSnapshot) {
        if (snapshot.playerId !in entry.stopConsumedPlayers) return
        val allowTotalArea = allowsTotalArea(entry)
        val stillTouching = settings.stopping.enabled &&
            snapshot.sneaking &&
            FootballBallInteraction.eligible(
                entry.field,
                snapshot.current,
                snapshot.gameMode,
                allowTotalArea,
                interactionScope(entry)
            ) &&
            FootballBallInteraction.overlaps(entry.state.position, snapshot.current, settings)
        if (!stillTouching) {
            entry.stopConsumedPlayers = FootballBallStopping.removePlayer(
                entry.stopConsumedPlayers,
                snapshot.playerId
            )
        }
    }

    internal fun interactionScope(entry: Entry): FootballInteractionScope =
        FootballBallRuntimePolicy.interactionScope(entry.kind)

    /** Caller holds this service monitor. */
    internal fun shotLifecycleStamp(
        id: FootballFieldId,
        entry: Entry,
        hitboxId: UUID
    ): FootballShotLifecycleStamp = FootballShotLifecycleStamp(
        serviceGeneration,
        id,
        entry.generation,
        hitboxId
    )

    internal fun allowsTotalArea(entry: Entry): Boolean =
        FootballBallRuntimePolicy.supportsFieldLifecycle(entry.kind) && (
            entry.playOutsideTicks > 0 ||
                FootballRecoveryPolicy.isOutOfPlay(entry.field, entry.state.position, settings.radius)
            )

    internal fun currentPlayerMovementBaseline(): MutableMap<UUID, FootballPlayerMovementCursor> =
        FootballPlayerSnapshotTimeline.baseline(players.values).toMutableMap()

    internal fun MutableMap<UUID, FootballPlayerMovementCursor>.replaceWith(
        next: Map<UUID, FootballPlayerMovementCursor>
    ) {
        clear()
        putAll(next)
    }

    internal fun hasPendingPlayerMovement(id: FootballFieldId, generation: Long): Boolean = synchronized(this) {
        val entry = entries[id]?.takeIf { it.generation == generation } ?: return false
        players.values.any { tracked ->
            val cursor = entry.playerMovementCursors[tracked.snapshot.playerId]
            cursor == null || cursor.continuity != tracked.continuity || cursor.position != tracked.snapshot.current
        }
    }

    private fun nextPlayerContinuity(): Long = playerContinuities.updateAndGet { current ->
        if (current == Long.MAX_VALUE) 1L else current + 1L
    }

    internal fun forgetOwners(entities: FootballBallEntities) { owners.remove(entities.visual.uniqueId); owners.remove(entities.hitbox.uniqueId) }
    internal fun removeEntities(entities: FootballBallEntities) {
        renderer.clear(entities)
        module.removeBallEntity(entities.visual)
        module.removeBallEntity(entities.hitbox)
    }

    internal companion object {
        const val MAX_RENDER_CENTERS = 3
    }

    private fun failSpawn(id: FootballFieldId, generation: Long, reason: String) {
        val warn = synchronized(this) {
            val entry = entries[id] ?: return
            if (entry.generation != generation) return
            entry.spawnScheduled = false; entry.status = FootballBallStatus.FAILED; true
        }
        if (warn) module.warnBall("Failed to spawn football for ${id.value}: $reason")
    }

    private fun chunkCoordinate(value: Double): Int = kotlin.math.floor(value).toInt() shr 4
}
