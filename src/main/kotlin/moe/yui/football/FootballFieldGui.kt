package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import java.util.UUID

internal fun item(material: Material, name: Component, lore: List<Component> = emptyList()) = ItemStack(material).also { stack ->
    stack.editMeta { meta ->
        meta.displayName(name.decoration(TextDecoration.ITALIC, false))
        meta.lore(lore.map { it.decoration(TextDecoration.ITALIC, false) })
    }
}

internal class FootballFieldGui(private val module: FootballModule) : Listener {
    fun openCurrent(player: Player) {
        if (module.selection().hasSession(player.uniqueId)) { module.sendLiteralMsg(player, "gui_blocked_by_creation"); return }
        val field = FootballFieldLocator.locate(module.fields().values, FootballLocation.from(player.location))
        if (field == null) module.sendLiteralMsg(player, "not_in_total_area") else open(player, field.id)
    }

    fun open(player: Player, id: FootballFieldId) {
        val field = module.field(id) ?: run { module.sendLiteralMsg(player, "field_not_found", "id" to id.value); return }
        if (!field.totalArea.contains(FootballLocation.from(player.location))) { module.sendLiteralMsg(player, "not_in_total_area"); return }
        player.openInventory(build(player.uniqueId, field))
    }

    @EventHandler
    fun click(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? Holder ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return
        val player = event.whoClicked as? Player ?: return
        if (holder.playerId != player.uniqueId || !player.hasPermission(FootballPermissions.ADMIN)) { player.closeInventory(); return }
        val field = module.field(holder.fieldId)
        val clickLocation = FootballLocation.from(player.location)
        if (field == null || !field.totalArea.contains(clickLocation)) { player.closeInventory(); module.sendLiteralMsg(player, "gui_context_lost"); return }
        when (event.rawSlot) {
            SLOT_ENABLED -> update(player, field.id, clickLocation) { latest -> latest.copy(enabled = !latest.enabled) }
            SLOT_SATURATION -> update(player, field.id, clickLocation) { latest -> latest.toggle(FootballEffect.SATURATION) }
            SLOT_WEAKNESS -> update(player, field.id, clickLocation) { latest -> latest.toggle(FootballEffect.WEAKNESS) }
            SLOT_BLINDNESS -> update(player, field.id, clickLocation) { latest -> latest.toggle(FootballEffect.BLINDNESS) }
            SLOT_BLOCK_BREAK_PROTECTION -> update(player, field.id, clickLocation) { latest ->
                latest.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
            }
            SLOT_BALL_RESET -> {
                if (!event.isShiftClick || !event.isLeftClick) {
                    module.sendLiteralMsg(player, "gui_ball_reset_shift")
                    return
                }
                module.resetBall(field.id)
                    .onSuccess { module.sendLiteralMsg(player, "ball_reset_success", "id" to field.id.value); open(player, field.id) }
                    .onFailure { module.sendLiteralMsg(player, "operation_failed", "reason" to module.ballResetFailure(it.message)) }
            }
            SLOT_CLOSE -> player.closeInventory()
        }
    }

    @EventHandler
    fun drag(event: InventoryDragEvent) { if (event.view.topInventory.holder is Holder) event.isCancelled = true }

    private fun update(
        player: Player,
        id: FootballFieldId,
        clickLocation: FootballLocation,
        transform: (FootballField) -> FootballField
    ) {
        module.updateField(id) { latest ->
            check(latest.totalArea.contains(clickLocation)) { "gui-context-lost" }
            transform(latest)
        }.onSuccess { saved ->
            open(player, saved.id)
        }.onFailure { error ->
            if (error.message == "gui-context-lost" || error.message == "field-not-found") {
                player.closeInventory()
                module.sendLiteralMsg(player, "gui_context_lost")
            } else {
                module.sendLiteralMsg(player, "operation_failed", "reason" to module.describeFailure(error.message))
            }
        }
    }

    private fun build(playerId: UUID, field: FootballField): Inventory {
        val holder = Holder(playerId, field.id)
        val inv = Bukkit.createInventory(holder, SIZE, Component.text(module.getMessage("gui_title", "id" to field.id.value)))
        holder.backingInventory = inv
        inv.setItem(SLOT_INFO, item(Material.PAPER, module.getMessage("gui_info_name"), listOf(
            module.getMessage("gui_info_id", "id" to field.id.value),
            module.getMessage("gui_info_world", "world" to field.totalArea.world),
            module.getMessage("gui_info_ball", "status" to module.ballRuntimeText(field.id)),
            module.getMessage("gui_info_controller", "player" to module.ballControllerText(field.id))
        )))
        inv.setItem(SLOT_ENABLED, toggle(Material.LEVER, module.getMessage("gui_enabled_name"), field.enabled))
        inv.setItem(SLOT_EFFECT_HELP, item(Material.BOOK, module.getMessage("gui_effect_help_name"), listOf(
            module.getMessage("gui_effect_help_1"), module.getMessage("gui_effect_help_2"),
            module.getMessage("gui_effect_help_3"), module.getMessage("gui_effect_help_4")
        )))
        inv.setItem(SLOT_SATURATION, toggle(Material.GOLDEN_CARROT, module.getMessage("gui_saturation_name"), field.effects.saturation))
        inv.setItem(SLOT_WEAKNESS, toggle(Material.FERMENTED_SPIDER_EYE, module.getMessage("gui_weakness_name"), field.effects.weakness))
        inv.setItem(SLOT_BLINDNESS, toggle(Material.INK_SAC, module.getMessage("gui_blindness_name"), field.effects.blindness))
        inv.setItem(SLOT_BLOCK_BREAK_PROTECTION, toggle(
            Material.IRON_PICKAXE,
            module.getMessage("gui_block_break_protection_name"),
            field.buffs.blockBreakProtection
        ))
        val ballHelpPrefix = if (module.usesSplitKickControls()) "gui_ball_help" else "gui_ball_help_legacy"
        inv.setItem(SLOT_BALL_HELP, item(Material.SLIME_BALL, module.getMessage("gui_ball_help_name"), listOf(
            module.getMessage("${ballHelpPrefix}_1"),
            module.getMessage("${ballHelpPrefix}_2"),
            module.getMessage("${ballHelpPrefix}_3")
        )))
        inv.setItem(SLOT_BALL_RESET, item(Material.RECOVERY_COMPASS, module.getMessage("gui_ball_reset_name"), listOf(
            module.getMessage("gui_info_ball", "status" to module.ballRuntimeText(field.id)),
            module.getMessage("gui_info_controller", "player" to module.ballControllerText(field.id)),
            module.getMessage("gui_ball_reset_lore")
        )))
        inv.setItem(SLOT_CLOSE, item(Material.BARRIER, module.getMessage("gui_close")))
        return inv
    }

    private fun toggle(material: Material, name: String, enabled: Boolean) = item(material, name, listOf(module.getMessage(if (enabled) "gui_on" else "gui_off")))
    private fun item(material: Material, name: String, lore: List<String> = emptyList()) =
        item(material, Component.text(name), lore.map { Component.text(it) })

    private class Holder(val playerId: UUID, val fieldId: FootballFieldId) : InventoryHolder {
        lateinit var backingInventory: Inventory
        override fun getInventory(): Inventory = backingInventory
    }

    companion object {
        const val SIZE = 54; const val SLOT_INFO = 11; const val SLOT_ENABLED = 15; const val SLOT_EFFECT_HELP = 18
        const val SLOT_SATURATION = 19; const val SLOT_WEAKNESS = 20; const val SLOT_BLINDNESS = 21
        const val SLOT_BLOCK_BREAK_PROTECTION = 22
        const val SLOT_BALL_HELP = 27; const val SLOT_BALL_RESET = 28; const val SLOT_CLOSE = 49
    }
}
