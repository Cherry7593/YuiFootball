package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.entity.EntityRemoveEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.EquipmentSlot

internal class FootballBallListener(private val module: FootballModule) : Listener {
    private val rightClickDeduplicator = FootballRightClickDeduplicator()

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        module.onBallChunkLoad(event.world.name, event.chunk.x, event.chunk.z)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onEntityRemove(event: EntityRemoveEvent) {
        module.onBallEntityRemoved(event.entity, event.cause)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        val to = event.to
        if (event is PlayerTeleportEvent) {
            val current = FootballLocation.from(to)
            module.updateBallPlayer(snapshot(event.player, current, current))
            module.updateDashPlayerLocation(event.player.uniqueId, to)
            return
        }
        if (event.from.world == to.world && event.from.x == to.x && event.from.y == to.y && event.from.z == to.z) return
        module.updateBallPlayer(snapshot(event.player, FootballLocation.from(event.from), FootballLocation.from(to)))
        module.updateDashPlayerLocation(event.player.uniqueId, to)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        val current = FootballLocation.from(event.player.location)
        module.updateBallPlayer(snapshot(event.player, current, current))
        module.updateDashPlayerLocation(event.player.uniqueId, event.player.location)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onToggleSneak(event: PlayerToggleSneakEvent) {
        val current = FootballLocation.from(event.player.location)
        module.updateBallPlayerSneaking(snapshot(event.player, current, current, event.isSneaking))
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        module.resetHeldBall(event.player.uniqueId)
        module.removeBallPlayer(event.player.uniqueId)
        module.removeDashPlayer(event.player.uniqueId)
        val current = FootballLocation.from(event.player.location)
        module.updateBallPlayer(snapshot(event.player, current, current))
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        if (event.newGameMode == GameMode.SPECTATOR) {
            module.resetHeldBall(event.player.uniqueId)
            module.removeBallPlayer(event.player.uniqueId)
        }
        val current = FootballLocation.from(event.player.location)
        module.updateBallPlayer(FootballPlayerSnapshot(
            event.player.uniqueId, event.player.name, event.player.world.name, current, current,
            event.player.isSprinting, event.player.isSneaking, event.newGameMode, System.currentTimeMillis()
        ))
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        rightClickDeduplicator.removePlayer(event.player.uniqueId)
        module.resetHeldBall(event.player.uniqueId)
        module.removeBallPlayer(event.player.uniqueId)
        module.removeDashPlayer(event.player.uniqueId)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSwapHands(event: PlayerSwapHandItemsEvent) {
        val claim = module.claimDashInput(event.player) ?: return
        event.isCancelled = true
        module.submitDash(event.player.uniqueId, claim)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDeath(event: PlayerDeathEvent) {
        module.resetHeldBall(event.entity.uniqueId)
        module.removeBallPlayer(event.entity.uniqueId)
        module.removeDashPlayer(event.entity.uniqueId)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInteractAtEntity(event: PlayerInteractAtEntityEvent) {
        if (module.isBallHitbox(event.rightClicked)) {
            handleRightClick(event, FootballRightClickEventPath.INTERACT_AT)
            return
        }
        if (releaseHeldBallOnRightClick(event.player, event.hand)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        if (event is PlayerInteractAtEntityEvent) return
        if (module.isBallHitbox(event.rightClicked)) {
            handleRightClick(event, FootballRightClickEventPath.INTERACT_ENTITY)
            return
        }
        if (releaseHeldBallOnRightClick(event.player, event.hand)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (module.isRefereeTool(event.item)) return
        val releaseAction = when (event.action) {
            org.bukkit.event.block.Action.LEFT_CLICK_AIR,
            org.bukkit.event.block.Action.LEFT_CLICK_BLOCK -> FootballReleaseAction.THROW
            org.bukkit.event.block.Action.RIGHT_CLICK_AIR,
            org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK -> FootballReleaseAction.PLACE
            else -> return
        }
        if (module.releaseHeldBall(event.player, releaseAction)) {
            event.setUseInteractedBlock(Event.Result.DENY)
            event.setUseItemInHand(Event.Result.DENY)
            return
        }
        val aim = aimRequest(event) ?: return
        val material = event.player.inventory.itemInMainHand.type
        val accepted = when (releaseAction) {
            FootballReleaseAction.THROW -> {
                module.shootCompensatedBall(
                    aim,
                    shotRequest(event.player, FootballKickAction.POWER_SHOT),
                    event.player.ticksLived
                ) is FootballShotSubmission.Accepted
            }
            FootballReleaseAction.PLACE -> when (module.rightClickDecision(mainHand = true, material)) {
                FootballRightClickDecision.PASS -> module.shootCompensatedBall(
                    aim,
                    shotRequest(event.player, FootballKickAction.PASS),
                    event.player.ticksLived
                ) is FootballShotSubmission.Accepted
                FootballRightClickDecision.LEGACY_HOLD,
                FootballRightClickDecision.REQUIRED_ITEM_HOLD ->
                    module.holdCompensatedBall(aim, event.player, material) is FootballHoldAttempt.Held
                FootballRightClickDecision.CANCEL_ONLY -> false
            }
        }
        if (accepted) consume(event)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onAttack(event: EntityDamageByEntityEvent) {
        val player = event.damager as? org.bukkit.entity.Player ?: return
        if (module.releaseHeldBall(player, FootballReleaseAction.THROW)) {
            event.isCancelled = true
            return
        }
        if (!module.isBallHitbox(event.entity)) return
        event.isCancelled = true
        requestKick(event.entity, player, FootballKickInputPolicy.leftClickAction())
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockBreak(event: BlockBreakEvent) {
        module.wakeBallNear(event.block.location)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        module.wakeBallNear(event.block.location)
    }

    internal fun clearTransientInputs() {
        rightClickDeduplicator.clear()
        module.clearKickFeedback()
    }

    private fun releaseHeldBallOnRightClick(player: Player, hand: EquipmentSlot): Boolean =
        hand == EquipmentSlot.HAND && module.releaseHeldBall(player, FootballReleaseAction.PLACE)

    private fun handleRightClick(event: PlayerInteractEntityEvent, path: FootballRightClickEventPath) {
        if (!module.isBallHitbox(event.rightClicked)) return
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return
        val claim = rightClickDeduplicator.begin(
            event.player.uniqueId,
            event.rightClicked.uniqueId,
            event.player.ticksLived,
            path
        ) ?: return
        val material = event.player.inventory.itemInMainHand.type
        val decision = module.rightClickDecision(mainHand = true, material)
        val action = decision.action() ?: return
        if (!rightClickDeduplicator.accept(claim, action)) return
        when (decision) {
            FootballRightClickDecision.CANCEL_ONLY -> Unit
            FootballRightClickDecision.PASS -> requestKick(event.rightClicked, event.player, FootballKickAction.PASS)
            FootballRightClickDecision.LEGACY_HOLD ->
                module.holdBall(event.rightClicked, event.player, material, playerTick = event.player.ticksLived)
            FootballRightClickDecision.REQUIRED_ITEM_HOLD -> {
                when (val attempt = module.holdBall(
                    event.rightClicked,
                    event.player,
                    material,
                    playerTick = event.player.ticksLived
                )) {
                    is FootballHoldAttempt.Held -> Unit
                    is FootballHoldAttempt.Rejected -> if (
                        attempt.reason != FootballHoldRejectReason.DEDUPLICATED
                    ) {
                        module.sendHoldingRejected(event.player, attempt.reason)
                    }
                }
            }
        }
    }

    private fun requestKick(entity: Entity, player: Player, action: FootballKickAction) {
        val feedbackGeneration = module.kickFeedbackGeneration(player.uniqueId)
        val submission = module.shootBall(
            entity,
            shotRequest(player, action, feedbackGeneration),
            player.ticksLived
        )
        if (submission is FootballShotSubmission.Rejected) {
            module.sendKickRejected(
                player.uniqueId,
                submission.reason,
                submission.lifecycle,
                feedbackGeneration
            )
        }
    }

    private fun shotRequest(
        player: Player,
        action: FootballKickAction,
        feedbackGeneration: FootballKickFeedbackGeneration = module.kickFeedbackGeneration(player.uniqueId)
    ): FootballShotRequest {
        val location = player.location
        val body = player.boundingBox
        return FootballShotRequest(
            playerId = player.uniqueId,
            playerName = player.name,
            world = location.world.name,
            location = FootballLocation.from(location),
            yaw = location.yaw,
            gameMode = player.gameMode,
            requestedAtMillis = System.currentTimeMillis(),
            action = action,
            hotbarSlot = player.inventory.heldItemSlot,
            bounds = FootballBounds(
                body.minX,
                body.minY,
                body.minZ,
                body.maxX,
                body.maxY,
                body.maxZ
            ),
            feedbackGeneration = feedbackGeneration
        )
    }

    private fun aimRequest(event: PlayerInteractEvent): FootballAimRequest? {
        val eye = event.player.eyeLocation
        val direction = eye.direction
        val interactionPoint = event.interactionPoint
        val blockDistance = interactionPoint?.let {
            if (it.world != eye.world) return null
            it.distance(eye)
        }
        return FootballAimRequest(
            eye.world.name,
            FootballLocation.from(eye),
            FootballAimVector(direction.x, direction.y, direction.z),
            blockDistance
        )
    }

    private fun consume(event: PlayerInteractEvent) {
        event.isCancelled = true
        event.setUseInteractedBlock(Event.Result.DENY)
        event.setUseItemInHand(Event.Result.DENY)
    }

    private fun snapshot(
        player: org.bukkit.entity.Player,
        previous: FootballLocation,
        current: FootballLocation,
        sneaking: Boolean = player.isSneaking
    ) = FootballPlayerSnapshot(
        playerId = player.uniqueId,
        playerName = player.name,
        world = current.world,
        previous = previous,
        current = current,
        sprinting = player.isSprinting,
        sneaking = sneaking,
        gameMode = player.gameMode,
        updatedAtMillis = System.currentTimeMillis()
    )
}
