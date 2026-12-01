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
    private val module: FootballModule,
    private val renderer: FootballBallRenderer
) {
    internal data class CompensatedHoldTarget(
        val entity: Entity,
        val center: FootballLocation
    )
    private data class Entry(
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

    private data class TemporaryEntryRuntime(
        var runtime: FootballTemporaryBallRuntime,
        val runtimeGeneration: Long,
        var expiryTask: ScheduledTask? = null,
        var committed: Boolean = true
    )

    private data class TickInput(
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

    private data class FootballKickCooldownFeedback(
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

    private data class HoldFollowUpdate(
        val field: FootballField,
        val entities: FootballBallEntities,
        val center: FootballLocation,
        val controller: FootballController,
        val generation: Long,
        val token: Long,
        val moved: Boolean,
        val recoverOut: Boolean
    )

    private data class ReleaseAttempt(
        val lease: FootballHoldLease,
        val position: FootballLocation,
        val settings: FootballBallSettings
    )

    private data class RenderUpdate(
        val fieldId: FootballFieldId,
        val generation: Long,
        val entities: FootballBallEntities?,
        val position: FootballLocation,
        val pose: FootballBallPose? = null
    )

    private data class RenderLease(
        val fieldId: FootballFieldId,
        val generation: Long,
        val visualId: UUID,
        val hitboxId: UUID,
        val sequence: Long,
        val holdLease: FootballHoldLease? = null
    )

    private data class RenderCallbacks(
        val frame: FootballRenderFrame,
        val guard: () -> Boolean,
        val published: () -> Boolean,
        val failed: () -> Unit
    )

    private data class QueuedClickShot(
        val runtimeId: FootballFieldId,
        val submission: FootballShotSubmission.Accepted,
        val lifecycle: FootballShotLifecycleStamp,
        val claim: FootballClickClaim
    )

    private data class RecoveryFeedbackLease(
        val fieldId: FootballFieldId,
        val serviceGeneration: Long,
        val ballGeneration: Long
    )

    private data class ResetCommit(
        val removedEntities: FootballBallEntities?,
        val feedbackLease: RecoveryFeedbackLease
    )

    private data class RenderFailureRecovery(
        val removedEntities: FootballBallEntities?,
        val temporary: Boolean,
        val recoveryDelay: Long = 0L
    )

    private val entries = linkedMapOf<FootballFieldId, Entry>()
    private val owners = hashMapOf<UUID, FootballFieldId>()
    private val temporaryByCreator = FootballTemporaryBallCreatorIndex()
    private val temporaryCreateClaims = FootballTemporaryBallCreateClaims()
    private val clickClaims = FootballClickClaimState()
    private val players = ConcurrentHashMap<UUID, FootballTrackedPlayerSnapshot>()
    private val playerContinuities = AtomicLong()
    private val generations = FootballGenerationSequence()
    private var settings = FootballBallSettings()
    private var running = false
    private var serviceGeneration = 0L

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
        val candidate = Entry(
            field = field,
            generation = generation,
            status = FootballBallStatus.SPAWNED,
            kind = FootballBallRuntimeKind.TEMPORARY,
            temporary = TemporaryEntryRuntime(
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
            QueuedClickShot(id, submission, lifecycle, claim)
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

    internal fun queueCompensatedShot(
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
            QueuedClickShot(target.runtimeId, submission, lifecycle, claim)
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

    internal fun compensatedHoldTarget(
        aim: FootballAimRequest,
        request: FootballHoldRequest
    ): CompensatedHoldTarget? = synchronized(this) {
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
        CompensatedHoldTarget(entities.hitbox, target.center)
    }

    private fun compensatedTargetLocked(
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
            if (!clickClaims.claim(FootballClickClaim(
                    request.playerId,
                    id,
                    entry.generation,
                    FootballClickActionFamily.HOLD,
                    playerTick
                ))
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

    fun followHold(lease: FootballHoldLease, player: Player): Boolean {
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
            HoldFollowUpdate(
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

    fun requestRelease(request: FootballReleaseRequest): Boolean {
        val attempt = synchronized(this) {
            val entry = entries.values.firstOrNull { it.holder?.playerId == request.playerId } ?: return false
            if (entry.matchLockGeneration != null) return false
            val holder = entry.holder ?: return false
            if (entry.releasePending) return true
            if (request.gameMode == GameMode.SPECTATOR || request.world != entry.state.position.world) {
                return@synchronized ReleaseAttempt(
                    FootballHoldLease(entry.field.id, entry.generation, holder.token, holder.playerId),
                    entry.state.position, settings
                )
            }
            entry.releasePending = true
            ReleaseAttempt(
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

    private fun completeRelease(attempt: ReleaseAttempt, request: FootballReleaseRequest) {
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
            RenderUpdate(entry.field.id, entry.generation, entities, attempt.position)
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

    fun isMatchLocked(id: FootballFieldId): Boolean = synchronized(this) { entries[id]?.matchLockGeneration != null }

    private fun reset(id: FootballFieldId, expectation: FootballBallResetExpectation?): Result<Unit> =
        resetInternal(id, expectation).map { }

    private fun resetForRecoveryFeedback(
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

    private fun requestSpawn(id: FootballFieldId, delayTicks: Long) {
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

    private fun scheduleTick(id: FootballFieldId, delay: Long): Boolean {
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

    private fun tick(id: FootballFieldId, generation: Long) {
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
                        is FootballKickAttemptOutcome.PlayerCooldown -> FootballKickCooldownFeedback(
                            outcome.shot.request.playerId,
                            outcome.deadlineMillis,
                            feedbackLifecycle,
                            outcome.shot.request.feedbackGeneration ?: return@mapNotNull null
                        )
                        is FootballKickAttemptOutcome.GlobalCooldown -> FootballKickCooldownFeedback(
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
            TickInput(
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

    private fun acceptGoal(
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

    private fun scheduleStillCheck(id: FootballFieldId, generation: Long, position: FootballLocation, settings: FootballBallSettings) {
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

    private fun recoverAutomatically(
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

    private fun announceRecoverySafely(
        field: FootballField,
        reason: FootballRecoveryReason,
        controller: FootballController?,
        matchGeneration: Long?,
        lease: RecoveryFeedbackLease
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

    private fun acceptsRecoveryFeedback(lease: RecoveryFeedbackLease): Boolean = synchronized(this) {
        running && serviceGeneration == lease.serviceGeneration &&
            entries[lease.fieldId]?.generation == lease.ballGeneration
    }

    private fun recoverTechnical(id: FootballFieldId, generation: Long, warning: String?) {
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

    private fun clearRuntime(entry: Entry) {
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

    private fun invalidateRenderHistory(entry: Entry) {
        entry.renderPublishedSequence = 0L
        entry.renderCenters.clear()
        clickClaims.removeRuntime(entry.field.id)
    }

    private fun clearHolder(entry: Entry) {
        entry.holdTask?.cancel()
        entry.holdTask = null
        entry.holder = null
        entry.releasePending = false
        entry.holdToken++
    }

    private fun invalidateStillCheck(entry: Entry): Long {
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

    private fun scheduleGoalReset(id: FootballFieldId, generation: Long, goal: FootballGoalLock, delayTicks: Long): Boolean {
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

    private fun renderCallbacks(
        id: FootballFieldId,
        generation: Long,
        entities: FootballBallEntities,
        center: FootballLocation,
        pose: FootballBallPose?,
        responsive: Boolean,
        holdLease: FootballHoldLease? = null
    ): RenderCallbacks? {
        val lease = synchronized(this) {
            val entry = entries[id] ?: return null
            val visualId = entities.visual.uniqueId
            val hitboxId = entities.hitbox.uniqueId
            if (!acceptsEntityUpdate(entry, generation, visualId, hitboxId) ||
                holdLease != null && !FootballBallHolding.accepts(entry.generation, entry.holder, holdLease)
            ) return null
            val previous = entry.renderCenters.lastOrNull() ?: center
            val sequence = ++entry.renderSequence
            RenderLease(id, generation, visualId, hitboxId, sequence, holdLease) to FootballRenderFrame(
                id,
                generation,
                sequence,
                previous,
                center,
                pose,
                responsive
            )
        }
        return RenderCallbacks(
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
                    while (entry.renderCenters.size > MAX_RENDER_CENTERS) entry.renderCenters.removeFirst()
                    true
                }
            },
            failed = { handleRenderFailure(lease.first) }
        )
    }

    private fun acceptsRenderLifecycle(entry: Entry?, lease: RenderLease): Boolean {
        val current = entry ?: return false
        return acceptsEntityUpdate(current, lease.generation, lease.visualId, lease.hitboxId) &&
            (lease.holdLease == null || FootballBallHolding.accepts(
                current.generation,
                current.holder,
                lease.holdLease
            ))
    }

    private fun handleRenderFailure(
        lease: RenderLease,
        reason: String = "entity movement failed",
        extraGuard: (Entry) -> Boolean = { true }
    ) {
        val recovery = synchronized(this) {
            val entry = entries[lease.fieldId] ?: return
            if (!acceptsRenderLifecycle(entry, lease) || !extraGuard(entry)) return
            if (entry.kind == FootballBallRuntimeKind.TEMPORARY) {
                RenderFailureRecovery(detachTemporaryLocked(lease.fieldId), temporary = true)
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
                RenderFailureRecovery(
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

    private fun acceptsEntityUpdate(
        entry: Entry?,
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

    private fun interactionScope(entry: Entry): FootballInteractionScope =
        FootballBallRuntimePolicy.interactionScope(entry.kind)

    /** Caller holds this service monitor. */
    private fun shotLifecycleStamp(
        id: FootballFieldId,
        entry: Entry,
        hitboxId: UUID
    ): FootballShotLifecycleStamp = FootballShotLifecycleStamp(
        serviceGeneration,
        id,
        entry.generation,
        hitboxId
    )

    private fun allowsTotalArea(entry: Entry): Boolean =
        FootballBallRuntimePolicy.supportsFieldLifecycle(entry.kind) && (
            entry.playOutsideTicks > 0 ||
                FootballRecoveryPolicy.isOutOfPlay(entry.field, entry.state.position, settings.radius)
            )

    private fun currentPlayerMovementBaseline(): MutableMap<UUID, FootballPlayerMovementCursor> =
        FootballPlayerSnapshotTimeline.baseline(players.values).toMutableMap()

    private fun MutableMap<UUID, FootballPlayerMovementCursor>.replaceWith(
        next: Map<UUID, FootballPlayerMovementCursor>
    ) {
        clear()
        putAll(next)
    }

    private fun hasPendingPlayerMovement(id: FootballFieldId, generation: Long): Boolean = synchronized(this) {
        val entry = entries[id]?.takeIf { it.generation == generation } ?: return false
        players.values.any { tracked ->
            val cursor = entry.playerMovementCursors[tracked.snapshot.playerId]
            cursor == null || cursor.continuity != tracked.continuity || cursor.position != tracked.snapshot.current
        }
    }

    private fun nextPlayerContinuity(): Long = playerContinuities.updateAndGet { current ->
        if (current == Long.MAX_VALUE) 1L else current + 1L
    }

    private fun touchTemporary(
        entry: Entry,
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

    private fun acceptsTemporaryBallCreate(claim: FootballTemporaryBallCreateClaim): Boolean =
        running && temporaryCreateClaims.accepts(claim, serviceGeneration)

    private fun currentTemporaryBallCreateResult(
        claim: FootballTemporaryBallCreateClaim,
        currentResult: FootballTemporaryBallCreateResult
    ): FootballTemporaryBallCreateResult = synchronized(this) {
        if (acceptsTemporaryBallCreate(claim)) currentResult else FootballTemporaryBallCreateResult.SUPERSEDED
    }

    private fun generateTemporaryRuntimeId(): FootballFieldId? {
        repeat(16) {
            val candidate = FootballTemporaryBallRules.newRuntimeId()
            if (module.field(candidate) == null && synchronized(this) { !entries.containsKey(candidate) }) return candidate
        }
        return null
    }

    private fun removeTemporary(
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

    private fun detachTemporaryLocked(id: FootballFieldId): FootballBallEntities? {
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

    private fun scheduleTemporaryExpiry(id: FootballFieldId): Boolean {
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

    private fun checkTemporaryExpiry(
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

    private fun forgetOwners(entities: FootballBallEntities) { owners.remove(entities.visual.uniqueId); owners.remove(entities.hitbox.uniqueId) }
    private fun removeEntities(entities: FootballBallEntities) {
        renderer.clear(entities)
        module.removeBallEntity(entities.visual)
        module.removeBallEntity(entities.hitbox)
    }

    private companion object {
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
