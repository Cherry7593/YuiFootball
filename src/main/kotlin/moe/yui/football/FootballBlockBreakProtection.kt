package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.block.Block
import org.bukkit.block.BlockState
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDamageEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent

internal object FootballBlockBreakProtectionPolicy {
    fun isProtected(
        fields: Collection<FootballField>,
        target: FootballBlockPoint,
        activeAreaSettings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ): Boolean = fields.any { isProtected(it, target, activeAreaSettings) }

    fun isProtected(
        field: FootballField,
        target: FootballBlockPoint,
        activeAreaSettings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ): Boolean =
        field.enabled && field.buffs.blockBreakProtection &&
            FootballActiveAreaPolicy.contains(field, target, activeAreaSettings)
}

internal class FootballBlockBreakProtectionService(
    private val activeAreaSettings: () -> FootballActiveAreaSettings = { FootballActiveAreaSettings() },
    private val fields: () -> Collection<FootballField>
) : Listener {
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    fun onBlockDamage(event: BlockDamageEvent) {
        if (isProtected(event.player, event.block)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    fun onBlockDamageFinal(event: BlockDamageEvent) {
        if (!event.isCancelled) onBlockDamage(event)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    fun onBlockBreak(event: BlockBreakEvent) {
        if (isProtected(event.player, event.block)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    fun onBlockBreakFinal(event: BlockBreakEvent) {
        if (!event.isCancelled) onBlockBreak(event)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    fun onBlockPlace(event: BlockPlaceEvent) {
        if (isProtected(event.player, event)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    fun onBlockPlaceFinal(event: BlockPlaceEvent) {
        if (!event.isCancelled) onBlockPlace(event)
    }

    private fun isProtected(player: Player, block: Block): Boolean {
        if (player.gameMode == GameMode.CREATIVE) return false
        return FootballBlockBreakProtectionPolicy.isProtected(
            fields(),
            FootballBlockPoint(block.world.name, block.x, block.y, block.z),
            activeAreaSettings()
        )
    }

    private fun isProtected(player: Player, event: BlockPlaceEvent): Boolean {
        if (player.gameMode == GameMode.CREATIVE) return false
        val currentFields = fields()
        val currentActiveAreaSettings = activeAreaSettings()
        return when (event) {
            is BlockMultiPlaceEvent -> event.replacedBlockStates.any { state ->
                FootballBlockBreakProtectionPolicy.isProtected(
                    currentFields,
                    state.toPoint(),
                    currentActiveAreaSettings
                )
            }
            else -> FootballBlockBreakProtectionPolicy.isProtected(
                currentFields,
                event.blockPlaced.toPoint(),
                currentActiveAreaSettings
            )
        }
    }

    private fun Block.toPoint(): FootballBlockPoint =
        FootballBlockPoint(world.name, x, y, z)

    private fun BlockState.toPoint(): FootballBlockPoint =
        FootballBlockPoint(world.name, x, y, z)
}
