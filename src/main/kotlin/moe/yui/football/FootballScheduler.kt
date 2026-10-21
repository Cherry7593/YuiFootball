package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.function.Consumer

/**
 * Folia 区域调度的薄封装。延迟与周期至少为 1 tick；
 * 玩家 / 实体任务在目标离线或失效时静默跳过（周期任务会自行取消）。
 */
internal class FootballScheduler(private val plugin: Plugin) {

    fun runGlobal(action: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().run(plugin) { action() }

    fun runGlobalLater(delayTicks: Long, action: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, { action() }, delayTicks.coerceAtLeast(1L))

    fun runGlobalTimer(initialDelayTicks: Long, periodTicks: Long, action: () -> Unit): ScheduledTask =
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(
            plugin,
            { action() },
            initialDelayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L),
        )

    /** 在全局线程按 UUID 解析玩家，再切到该玩家所在区域执行。 */
    fun runIfOnline(playerId: UUID, action: (Player) -> Unit) {
        runGlobal {
            val player = Bukkit.getPlayer(playerId) ?: return@runGlobal
            player.scheduler.run(plugin, Consumer { if (player.isOnline) action(player) }, null)
        }
    }

    fun runPlayerLater(player: Player, delayTicks: Long, action: (Player) -> Unit): ScheduledTask? =
        player.scheduler.runDelayed(
            plugin,
            Consumer { if (player.isOnline) action(player) },
            null,
            delayTicks.coerceAtLeast(1L),
        )

    fun runPlayerTimer(
        player: Player,
        initialDelayTicks: Long,
        periodTicks: Long,
        action: (Player, ScheduledTask) -> Unit,
    ): ScheduledTask? =
        player.scheduler.runAtFixedRate(
            plugin,
            Consumer { task -> if (player.isOnline) action(player, task) else task.cancel() },
            null,
            initialDelayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L),
        )

    fun runEntity(entity: Entity, action: (Entity) -> Unit): ScheduledTask? =
        entity.scheduler.run(plugin, Consumer { if (entity.isValid) action(entity) }, null)

    fun runAtLocation(location: Location, action: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().run(plugin, location) { action() }

    fun runAtLocationLater(location: Location, delayTicks: Long, action: () -> Unit): ScheduledTask =
        Bukkit.getRegionScheduler().runDelayed(plugin, location, { action() }, delayTicks.coerceAtLeast(1L))
}
