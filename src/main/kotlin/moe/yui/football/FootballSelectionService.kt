package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.block.Action
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class FootballSelection(val first: FootballBlockPoint? = null, val second: FootballBlockPoint? = null, val touchedAt: Long = 0L) {
    fun cuboid() = if (first != null && second != null) FootballCuboid.from(first, second) else null
}

internal class FootballSelectionService(private val module: FootballModule) : Listener {
    private val selections = ConcurrentHashMap<UUID, FootballSelection>()
    private val sessions = ConcurrentHashMap<UUID, FootballCreationSession>()
    private val fieldLocks = ConcurrentHashMap<FootballFieldId, UUID>()
    private val bars = ConcurrentHashMap<UUID, BossBar>()
    private val recentPreviews = ConcurrentHashMap<UUID, Pair<FootballField, Long>>()
    private lateinit var toolKey: NamespacedKey
    private var previewTask: ScheduledTask? = null

    fun start() {
        toolKey = NamespacedKey(module.plugin(), "football_selection_tool")
        previewTask = module.runGlobalTimer(10L, 10L, ::refreshAll)
    }

    fun stop() {
        val previousTask = previewTask
        previewTask = null
        runCatching { previousTask?.cancel() }.onFailure {
            module.warnBall("Failed to cancel the football selection preview task")
        }
        sessions.keys.toList().forEach { playerId ->
            runCatching { cancel(playerId, false) }.onFailure {
                module.warnBall("Failed to finish football selection cleanup for $playerId")
            }
        }
        selections.clear(); fieldLocks.clear(); bars.clear(); recentPreviews.clear()
    }

    fun startCreation(player: Player, id: FootballFieldId): Result<FootballCreationSession> {
        if (sessions.containsKey(player.uniqueId)) return Result.failure(IllegalStateException("session-exists"))
        if (module.fieldExists(id)) return Result.failure(IllegalStateException("field-exists"))
        if (fieldLocks.putIfAbsent(id, player.uniqueId) != null) return Result.failure(IllegalStateException("field-locked"))
        val session = FootballCreationSession(player.uniqueId, id)
        sessions[player.uniqueId] = session
        giveTool(player, notify = false)
        val bar = BossBar.bossBar(Component.empty(), 0f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS)
        bars[player.uniqueId] = bar
        player.showBossBar(bar)
        updateBar(player, session)
        module.sendLiteralMsg(player, "create_started", "id" to id.value)
        module.sendLiteralMsg(player, "tool_given")
        announceCurrentStage(player)
        return Result.success(session)
    }

    fun hasSession(playerId: UUID) = sessions.containsKey(playerId)
    fun session(playerId: UUID) = sessions[playerId]
    fun selection(playerId: UUID) = selections[playerId] ?: FootballSelection()
    fun setManualPoint(player: Player, primary: Boolean, point: FootballBlockPoint = FootballBlockPoint.from(player.location)) {
        if (hasSession(player.uniqueId)) return
        val old = selection(player.uniqueId)
        val next = if (primary) FootballSelection(point, old.second, System.currentTimeMillis()) else FootballSelection(old.first, point, System.currentTimeMillis())
        if (next.first != null && next.second != null && next.first.world != next.second.world) {
            module.sendLiteralMsg(player, "selection_world_mismatch")
            return
        }
        selections[player.uniqueId] = next
        module.sendLiteralMsg(player, if (primary) "pos1_set" else "pos2_set", "x" to point.x.toString(), "y" to point.y.toString(), "z" to point.z.toString())
    }

    fun clearManual(playerId: UUID) { selections.remove(playerId) }

    fun confirm(player: Player): Result<FootballField?> {
        val current = sessions[player.uniqueId] ?: return Result.failure(IllegalStateException("no-session"))
        val errors = current.confirmationErrors()
        if (errors.isNotEmpty()) return Result.failure(IllegalStateException(errors.joinToString("|")))
        if (current.stage == FootballCreationStage.REVIEW) {
            val candidate = current.completeField() ?: return Result.failure(IllegalStateException("stage-incomplete"))
            val saved = module.createField(candidate)
            if (saved.isFailure) return Result.failure(saved.exceptionOrNull()!!)
            finish(player, current)
            return Result.success(candidate)
        }
        val next = current.advance() ?: return Result.failure(IllegalStateException("stage-incomplete"))
        sessions[player.uniqueId] = next
        updateBar(player, next)
        module.sendMsgComponent(
            player,
            "create_stage_confirmed",
            "stage" to TextReplacement.ComponentValue(stageNameComponent(current.stage)),
            "next" to TextReplacement.ComponentValue(stageNameComponent(next.stage)),
        )
        announceCurrentStage(player)
        return Result.success(null)
    }

    fun back(player: Player): Boolean {
        val current = sessions[player.uniqueId] ?: return false
        val next = current.back(); sessions[player.uniqueId] = next; updateBar(player, next)
        module.sendMsgComponent(
            player,
            "create_back",
            "stage" to TextReplacement.ComponentValue(stageNameComponent(next.stage)),
        )
        announceCurrentStage(player)
        return true
    }

    fun cancel(playerId: UUID, notify: Boolean = true): Boolean {
        val removed = sessions.remove(playerId) ?: return false
        fieldLocks.remove(removed.fieldId, playerId)
        val bar = bars.remove(playerId)
        module.runPlayerIfOnline(playerId) { player ->
            bar?.let(player::hideBossBar)
            if (notify) module.sendLiteralMsg(player, "create_cancelled")
        }
        return true
    }

    fun giveTool(player: Player, notify: Boolean = true) {
        val tool = ItemStack(Material.GOLDEN_HOE)
        tool.editMeta { meta ->
            meta.displayName(styledMessage("tool_name"))
            meta.lore(listOf(
                styledMessage("tool_lore_left"),
                styledMessage("tool_lore_right"),
                styledMessage("tool_lore_confirm"),
                Component.empty(),
                styledMessage("tool_lore_admin")
            ))
            meta.isUnbreakable = true
            meta.setEnchantmentGlintOverride(true)
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES)
            meta.persistentDataContainer.set(toolKey, PersistentDataType.BYTE, 1)
        }
        player.inventory.addItem(tool)
        if (notify) module.sendLiteralMsg(player, "tool_given")
    }

    private fun isTool(item: ItemStack?) = item?.type == Material.GOLDEN_HOE && item.itemMeta?.persistentDataContainer?.has(toolKey, PersistentDataType.BYTE) == true

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND || !isTool(event.item) || !event.player.hasPermission(FootballPermissions.ADMIN)) return
        event.isCancelled = true
        val player = event.player
        val session = sessions[player.uniqueId]
        if (FootballSelectionInput.shouldConfirm(event.action, player.isSneaking, session != null)) {
            confirm(player).onFailure { module.sendLiteralMsg(player, "operation_failed", "reason" to module.describeFailure(it.message)) }
            return
        }
        val block = event.clickedBlock ?: return
        if (session != null) {
            val primary = event.action == Action.LEFT_CLICK_BLOCK
            if (!primary && event.action != Action.RIGHT_CLICK_BLOCK) return
            if (session.stage == FootballCreationStage.BALL_SPAWN) {
                if (primary) { announceCurrentStage(player); return }
                val spawn = FootballBallPlacement.onSurface(block, module.ballDiameter())
                if (spawn == null) {
                    module.sendLiteralMsg(player, "operation_failed", "reason" to module.describeFailure("invalid-ball-surface"))
                    return
                }
                val next = session.selectSpawn(spawn)
                sessions[player.uniqueId] = next; updateBar(player, next)
                module.sendLiteralMsg(
                    player, "create_spawn_selected",
                    "x" to spawn.x.toString(), "y" to spawn.y.toString(), "z" to spawn.z.toString()
                )
                return
            }
            val point = FootballBlockPoint.from(block.location)
            val next = session.select(point, primary)
            sessions[player.uniqueId] = next; updateBar(player, next)
            when {
                session.stage == FootballCreationStage.REVIEW -> announceCurrentStage(player)
                else -> module.sendMsgComponent(
                    player, "create_point_selected",
                    "stage" to TextReplacement.ComponentValue(stageNameComponent(session.stage)),
                    "point" to TextReplacement.Literal(if (primary) "1" else "2"),
                    "x" to TextReplacement.Literal(point.x.toString()),
                    "y" to TextReplacement.Literal(point.y.toString()),
                    "z" to TextReplacement.Literal(point.z.toString()),
                )
            }
        } else {
            when (event.action) {
                Action.LEFT_CLICK_BLOCK -> setManualPoint(player, true, FootballBlockPoint.from(block.location))
                Action.RIGHT_CLICK_BLOCK -> setManualPoint(player, false, FootballBlockPoint.from(block.location))
                else -> Unit
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onBreak(event: BlockBreakEvent) { if (isTool(event.player.inventory.itemInMainHand)) event.isCancelled = true }

    @EventHandler fun onQuit(event: PlayerQuitEvent) { cancel(event.player.uniqueId, false); clearManual(event.player.uniqueId); recentPreviews.remove(event.player.uniqueId) }
    @EventHandler fun onWorldChange(event: PlayerChangedWorldEvent) { cancel(event.player.uniqueId, true); clearManual(event.player.uniqueId); recentPreviews.remove(event.player.uniqueId) }

    private fun finish(player: Player, session: FootballCreationSession) {
        sessions.remove(player.uniqueId); fieldLocks.remove(session.fieldId, player.uniqueId)
        bars.remove(player.uniqueId)?.let { bar ->
            bar.name(module.getLiteralMessageComponent("create_complete", "id" to session.fieldId.value))
            bar.progress(1f); bar.color(BossBar.Color.GREEN)
            module.runPlayerLater(player, 40L) { it.hideBossBar(bar) }
        }
        module.sendLiteralMsg(player, "create_complete_chat", "id" to session.fieldId.value)
        session.completeField()?.let { recentPreviews[player.uniqueId] = it to (System.currentTimeMillis() + MANUAL_PREVIEW_MILLIS) }
        if (session.totalArea?.contains(FootballLocation.from(player.location)) == true) module.runPlayerLater(player, 1L) { module.openGui(it, session.fieldId) }
    }

    private fun refreshAll() {
        val now = System.currentTimeMillis()
        sessions.values.toList().forEach { session ->
            if (now - session.touchedAt >= SESSION_TIMEOUT_MILLIS) cancel(session.playerId, true)
            else module.runPlayerIfOnline(session.playerId) { player -> previewSession(player, session) }
        }
        selections.entries.removeIf { now - it.value.touchedAt > MANUAL_PREVIEW_MILLIS }
        selections.forEach { (id, selection) -> module.runPlayerIfOnline(id) { player -> selection.cuboid()?.let { previewCuboid(player, it, Color.YELLOW, true) } } }
        recentPreviews.entries.removeIf { now >= it.value.second }
        recentPreviews.forEach { (id, value) -> module.runPlayerIfOnline(id) { player -> previewCompleted(player, value.first) } }
    }

    private fun previewSession(player: Player, session: FootballCreationSession) {
        val regions = listOfNotNull(
            session.totalArea?.let { Triple(it, Color.WHITE, session.stage == FootballCreationStage.TOTAL_AREA) },
            session.playArea?.let { Triple(it, Color.LIME, session.stage == FootballCreationStage.PLAY_AREA) },
            session.redGoal?.let { Triple(it, Color.RED, session.stage == FootballCreationStage.RED_GOAL) },
            session.blueGoal?.let { Triple(it, Color.BLUE, session.stage == FootballCreationStage.BLUE_GOAL) }
        )
        regions.forEach { (cuboid, color, dense) -> previewCuboid(player, cuboid, color, dense) }
        if (session.stage !in listOf(FootballCreationStage.BALL_SPAWN, FootballCreationStage.REVIEW)) {
            if (session.first != null && session.second != null) FootballCuboid.from(session.first, session.second)?.let { previewCuboid(player, it, stageColor(session.stage), true) }
        }
        session.ballSpawn?.takeIf { it.world == player.world.name }?.let { player.spawnParticle(Particle.DUST, it.x, it.y, it.z, 8, 0.15, 0.15, 0.15, Particle.DustOptions(Color.YELLOW, 1.2f)) }
    }

    private fun previewCompleted(player: Player, field: FootballField) {
        previewCuboid(player, field.totalArea, Color.WHITE, false)
        previewCuboid(player, field.playArea, Color.LIME, false)
        previewCuboid(player, field.redGoal, Color.RED, false)
        previewCuboid(player, field.blueGoal, Color.BLUE, false)
        field.ballSpawn.takeIf { it.world == player.world.name }?.let { player.spawnParticle(Particle.DUST, it.x, it.y, it.z, 6, 0.1, 0.1, 0.1, Particle.DustOptions(Color.YELLOW, 1.0f)) }
    }

    private fun previewCuboid(player: Player, c: FootballCuboid, color: Color, dense: Boolean) {
        if (player.world.name != c.world) return
        val count = if (dense) 10 else 5
        val dust = Particle.DustOptions(color, if (dense) 1.1f else 0.8f)
        val xs = samples(c.minX + 0.05, c.maxX + 0.95, count); val ys = samples(c.minY + 0.05, c.maxY + 0.95, count); val zs = samples(c.minZ + 0.05, c.maxZ + 0.95, count)
        fun p(x: Double, y: Double, z: Double) = player.spawnParticle(Particle.DUST, x, y, z, 1, 0.0, 0.0, 0.0, dust)
        xs.forEach { x -> p(x, ys.first(), zs.first()); p(x, ys.first(), zs.last()); p(x, ys.last(), zs.first()); p(x, ys.last(), zs.last()) }
        ys.forEach { y -> p(xs.first(), y, zs.first()); p(xs.first(), y, zs.last()); p(xs.last(), y, zs.first()); p(xs.last(), y, zs.last()) }
        zs.forEach { z -> p(xs.first(), ys.first(), z); p(xs.first(), ys.last(), z); p(xs.last(), ys.first(), z); p(xs.last(), ys.last(), z) }
    }

    private fun samples(min: Double, max: Double, count: Int): List<Double> = if (max <= min) listOf(min) else (0 until count).map { min + (max - min) * it / (count - 1) }

    private fun updateBar(player: Player, session: FootballCreationSession) {
        bars[player.uniqueId]?.apply {
            name(module.getMessageComponent(
                "create_bossbar",
                "id" to TextReplacement.Literal(session.fieldId.value),
                "step" to TextReplacement.Literal(FootballCreationFeedback.step(session.stage).toString()),
                "stage" to TextReplacement.ComponentValue(stageNameComponent(session.stage)),
                "state" to TextReplacement.ComponentValue(module.getLiteralMessageComponent(FootballCreationFeedback.stateKey(session))),
            ))
            progress(FootballCreationProgress.value(session)); color(stageBarColor(session.stage))
        }
    }

    fun announceCurrentStage(player: Player) {
        val session = sessions[player.uniqueId] ?: return
        module.sendMsgComponent(
            player,
            "create_stage_instruction",
            "step" to TextReplacement.Literal(FootballCreationFeedback.step(session.stage).toString()),
            "stage" to TextReplacement.ComponentValue(stageNameComponent(session.stage)),
            "instruction" to TextReplacement.ComponentValue(module.getLiteralMessageComponent(FootballCreationFeedback.instructionKey(session.stage))),
        )
    }

    private fun stageNameComponent(stage: FootballCreationStage) =
        module.getLiteralMessageComponent("stage_${stage.name.lowercase()}")

    private fun styledMessage(key: String): Component = module.getLiteralMessageComponent(key)
        .decoration(TextDecoration.ITALIC, false)

    private fun stageColor(stage: FootballCreationStage) = when (stage) {
        FootballCreationStage.TOTAL_AREA -> Color.WHITE; FootballCreationStage.PLAY_AREA -> Color.LIME
        FootballCreationStage.RED_GOAL -> Color.RED; FootballCreationStage.BLUE_GOAL -> Color.BLUE
        FootballCreationStage.BALL_SPAWN -> Color.YELLOW; FootballCreationStage.REVIEW -> Color.PURPLE
    }
    private fun stageBarColor(stage: FootballCreationStage) = when (stage) {
        FootballCreationStage.TOTAL_AREA -> BossBar.Color.WHITE; FootballCreationStage.PLAY_AREA -> BossBar.Color.GREEN
        FootballCreationStage.RED_GOAL -> BossBar.Color.RED; FootballCreationStage.BLUE_GOAL -> BossBar.Color.BLUE
        FootballCreationStage.BALL_SPAWN -> BossBar.Color.YELLOW; FootballCreationStage.REVIEW -> BossBar.Color.PURPLE
    }

    companion object { const val SESSION_TIMEOUT_MILLIS = 15 * 60 * 1000L; const val MANUAL_PREVIEW_MILLIS = 10_000L }
}

internal object FootballPermissions {
    const val ADMIN = "yuifootball.admin"
    const val REFEREE = "yuifootball.referee"

    fun canReferee(player: org.bukkit.permissions.Permissible): Boolean =
        player.hasPermission(REFEREE) || player.hasPermission(ADMIN)
}

internal object FootballSelectionInput {
    fun shouldConfirm(action: Action, sneaking: Boolean, hasSession: Boolean): Boolean {
        return hasSession && sneaking && (action == Action.RIGHT_CLICK_BLOCK || action == Action.RIGHT_CLICK_AIR)
    }
}
