package moe.yui.football

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.dialog.DialogResponseView
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.input.DialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickCallback
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.block.Action
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object FootballMatchGuiPolicy {
    private val keepsSecondaryView = setOf(
        FootballMatchGui.SLOT_RED_NAME, FootballMatchGui.SLOT_RED_COLOR,
        FootballMatchGui.SLOT_BLUE_NAME, FootballMatchGui.SLOT_BLUE_COLOR,
        FootballMatchGui.SLOT_DURATION, FootballMatchGui.SLOT_ADD_CUSTOM, FootballMatchGui.SLOT_CLOSE
    )
    fun refreshMainAfter(slot: Int): Boolean = slot !in keepsSecondaryView

    fun isControl(material: Material?): Boolean = material != null && material != Material.AIR && material != BORDER

    fun matchesView(generation: Long, phase: FootballMatchPhase?, current: FootballMatchSnapshot?): Boolean =
        generation == (current?.generation ?: 0L) && phase == current?.phase

    val BORDER = Material.BLACK_STAINED_GLASS_PANE
}

internal class FootballMatchGui(private val module: FootballModule) : Listener {
    private data class Draft(var red: FootballMatchTeam, var blue: FootballMatchTeam, var duration: Long)
    private val drafts = ConcurrentHashMap<FootballFieldId, Draft>()
    private val toolKey = NamespacedKey(module.plugin(), "football_referee_tool")

    fun giveTool(player: Player) {
        val item = ItemStack(Material.GOAT_HORN)
        item.editMeta { meta ->
            meta.displayName(uiMessage("match_tool_name"))
            meta.lore(listOf(uiMessage("match_tool_lore_1"), uiMessage("match_tool_lore_2"), uiMessage("match_tool_lore_3")))
            meta.persistentDataContainer.set(toolKey, PersistentDataType.BYTE, 1)
        }
        player.inventory.addItem(item).values.forEach { player.world.dropItemNaturally(player.location, it) }
        module.sendLiteralMsg(player, "match_tool_received")
    }

    fun isTool(item: ItemStack?): Boolean = item?.itemMeta?.persistentDataContainer?.has(toolKey, PersistentDataType.BYTE) == true

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onUse(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND || !isTool(event.item)) return
        event.isCancelled = true
        event.setUseItemInHand(Event.Result.DENY)
        event.setUseInteractedBlock(Event.Result.DENY)
        if (!FootballPermissions.canReferee(event.player)) return
        when (event.action) {
            Action.LEFT_CLICK_AIR, Action.LEFT_CLICK_BLOCK -> openBroadcastDialog(event.player)
            Action.RIGHT_CLICK_AIR, Action.RIGHT_CLICK_BLOCK -> openCurrent(event.player)
            else -> Unit
        }
    }

    fun openCurrent(player: Player) {
        val field = currentField(player) ?: run { module.sendLiteralMsg(player, "match_not_in_field"); return }
        open(player, field.id)
    }

    fun open(player: Player, fieldId: FootballFieldId) {
        val field = validContext(player, fieldId) ?: return
        player.openInventory(build(player.uniqueId, field, module.matches().snapshot(fieldId)))
    }

    @EventHandler
    fun click(event: InventoryClickEvent) {
        (event.view.topInventory.holder as? ColorHolder)?.let { holder ->
            event.isCancelled = true
            if (event.clickedInventory != event.view.topInventory) return
            val player = event.whoClicked as? Player ?: return
            val field = validContext(player, holder.fieldId) ?: run { player.closeInventory(); return }
            val current = module.matches().snapshot(field.id)
            if (holder.generation != (current?.generation ?: 0L)) { module.sendLiteralMsg(player, "match_context_changed"); open(player, field.id); return }
            if (event.rawSlot == SLOT_COLOR_RETURN) { open(player, field.id); return }
            if (event.rawSlot == SLOT_COLOR_CLOSE) { player.closeInventory(); return }
            val color = holder.colors[event.rawSlot] ?: return
            val draft = drafts.computeIfAbsent(field.id) { defaultDraft() }
            if (!selectColor(field.id, holder.side, color, draft, current)) module.sendLiteralMsg(player, "match_color_conflict")
            else module.sendLiteralMsg(player, "match_color_updated", "color" to colorName(color))
            open(player, field.id)
            return
        }
        val holder = event.view.topInventory.holder as? Holder ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return
        val player = event.whoClicked as? Player ?: return
        val field = validContext(player, holder.fieldId) ?: run { player.closeInventory(); return }
        val service = module.matches()
        val current = service.snapshot(field.id)
        if (!FootballMatchGuiPolicy.matchesView(holder.generation, holder.phase, current)) {
            module.sendLiteralMsg(player, "match_context_changed"); open(player, field.id); return
        }
        if (!FootballMatchGuiPolicy.isControl(event.currentItem?.type)) return
        val draft = drafts.computeIfAbsent(field.id) { defaultDraft() }
        when (event.rawSlot) {
            SLOT_RED_NAME -> openTextDialog(player, field.id, current?.generation ?: 0L, "match_dialog_red_title", current?.redTeam?.name ?: draft.red.name) { value ->
                if (current == null) FootballMatchRules.validTeamName(value, module.matchSettings().maxTeamNameLength)?.let { draft.red = draft.red.copy(name = it); true } ?: false
                else service.updateTeam(field.id, FootballMatchSide.RED, name = value)
            }
            SLOT_BLUE_NAME -> openTextDialog(player, field.id, current?.generation ?: 0L, "match_dialog_blue_title", current?.blueTeam?.name ?: draft.blue.name) { value ->
                if (current == null) FootballMatchRules.validTeamName(value, module.matchSettings().maxTeamNameLength)?.let { draft.blue = draft.blue.copy(name = it); true } ?: false
                else service.updateTeam(field.id, FootballMatchSide.BLUE, name = value)
            }
            SLOT_RED_COLOR -> openColorSelection(player, field.id, FootballMatchSide.RED, current?.generation ?: 0L)
            SLOT_BLUE_COLOR -> openColorSelection(player, field.id, FootballMatchSide.BLUE, current?.generation ?: 0L)
            SLOT_DURATION -> if (current == null || current.phase == FootballMatchPhase.PREPARING) openNumberDialog(player, field.id, current?.generation ?: 0L, "match_dialog_duration_title", (current?.regulationSeconds ?: draft.duration) / 60L) { minutes ->
                val seconds = minutes * 60L
                if (current == null) FootballMatchRules.validDuration(seconds, module.matchSettings()).also { if (it) draft.duration = seconds }
                else service.updateDuration(field.id, seconds)
            }
            SLOT_START -> when {
                current == null -> module.resetBall(field.id).onSuccess {
                    if (service.prepare(field.id, draft.duration, draft.red, draft.blue) != null) module.sendLiteralMsg(player, "match_preparing_started")
                    else module.sendLiteralMsg(player, "match_operation_rejected")
                    open(player, field.id)
                }.onFailure { module.sendLiteralMsg(player, "match_operation_rejected") }
                current.phase == FootballMatchPhase.PREPARING && !event.isShiftClick -> module.sendLiteralMsg(
                    player, "match_kickoff_confirm", "red" to current.candidates.red.size.toString(), "blue" to current.candidates.blue.size.toString()
                )
                current.phase == FootballMatchPhase.PREPARING -> module.collectMatchCandidates(field.id) { roster ->
                    module.runPlayerIfOnline(player.uniqueId) { referee ->
                        if (service.confirmKickoff(field.id, current.generation, roster)) {
                            service.snapshot(field.id)?.let(module::announceMatchStarted)
                        } else module.sendLiteralMsg(referee, "match_kickoff_empty")
                        open(referee, field.id)
                    }
                }
                else -> module.sendLiteralMsg(player, "match_operation_rejected")
            }
            SLOT_PAUSE -> {
                if (current?.phase == FootballMatchPhase.RUNNING && service.pause(field.id)) {
                    module.announceMatchAction(
                        field.id, "match_notice_paused_title", "match_notice_paused_subtitle", "match_paused",
                        "time" to FootballMatchPresentation.formatTime(service.snapshot(field.id)?.remainingDisplaySeconds ?: 0L)
                    )
                } else if (current?.phase == FootballMatchPhase.PAUSED && service.resume(field.id)) {
                    module.announceMatchAction(
                        field.id, "match_notice_resumed_title", "match_notice_resumed_subtitle", "match_resumed",
                        "time" to FootballMatchPresentation.formatTime(service.snapshot(field.id)?.remainingDisplaySeconds ?: 0L)
                    )
                }
            }
            SLOT_ADD_ONE -> addTime(player, field.id, 60L)
            SLOT_ADD_THREE -> addTime(player, field.id, 180L)
            SLOT_ADD_CUSTOM -> if (current != null) openNumberDialog(
                player, field.id, current.generation, "match_dialog_added_title", 1L, false
            ) { addTime(player, field.id, it * 60L) }
            SLOT_RED_SCORE -> adjust(player, field.id, FootballMatchSide.RED, event.isShiftClick, current)
            SLOT_BLUE_SCORE -> adjust(player, field.id, FootballMatchSide.BLUE, event.isShiftClick, current)
            SLOT_RESET -> if (event.isShiftClick) module.resetBall(field.id)
                .onSuccess {
                    module.announceMatchAction(
                        field.id, "match_notice_reset_title", "match_notice_reset_subtitle", "match_ball_reset"
                    )
                }
                .onFailure { module.sendLiteralMsg(player, "match_operation_rejected") }
            else module.sendLiteralMsg(player, "match_shift_confirm", "action" to module.getMessage("match_action_reset"))
            SLOT_FINISH -> if (current?.phase == FootballMatchPhase.PREPARING) {
                if (event.isShiftClick) service.cancelPreparation(field.id, current.generation)
                else module.sendLiteralMsg(player, "match_shift_confirm", "action" to module.getMessage("match_action_cancel_prepare"))
            } else if (event.isShiftClick) service.finish(field.id) else module.sendLiteralMsg(player, "match_shift_confirm", "action" to module.getMessage("match_action_finish"))
            SLOT_REPORT -> service.lastResult(field.id)?.let { module.showMatchReport(player, it) }
            SLOT_CLOSE -> player.closeInventory()
        }
        if (FootballMatchGuiPolicy.refreshMainAfter(event.rawSlot)) {
            open(player, field.id)
        }
    }

    @EventHandler fun drag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is Holder || event.view.topInventory.holder is ColorHolder) event.isCancelled = true
    }

    private fun adjust(player: Player, fieldId: FootballFieldId, side: FootballMatchSide, subtract: Boolean, current: FootballMatchSnapshot?) {
        if (current == null) return
        val delta = if (subtract) -1 else 1
        if (!module.matches().adjustScore(fieldId, side, delta, player.uniqueId, player.name)) module.sendLiteralMsg(player, "match_operation_rejected")
        else {
            val snapshot = module.matches().snapshot(fieldId) ?: return
            module.announceScoreAdjusted(snapshot, side, delta)
        }
    }

    private fun addTime(player: Player, fieldId: FootballFieldId, seconds: Long): Boolean {
        if (!module.matches().addTime(fieldId, seconds)) {
            module.sendLiteralMsg(player, "match_operation_rejected")
            return false
        }
        val snapshot = module.matches().snapshot(fieldId) ?: return false
        module.announceMatchAction(
            fieldId, "match_notice_added_title", "match_notice_added_subtitle", "match_added",
            "time" to FootballMatchPresentation.formatTime(seconds),
            "total" to FootballMatchPresentation.formatTime(snapshot.addedSeconds),
            "remaining" to FootballMatchPresentation.formatTime(snapshot.remainingDisplaySeconds)
        )
        return true
    }

    private fun selectColor(fieldId: FootballFieldId, side: FootballMatchSide, color: FootballMatchColor, draft: Draft, current: FootballMatchSnapshot?): Boolean {
        val other = if (side == FootballMatchSide.RED) current?.blueTeam?.color ?: draft.blue.color else current?.redTeam?.color ?: draft.red.color
        if (color == other || color !in module.matchSettings().colors) return false
        if (current == null) {
            if (side == FootballMatchSide.RED) draft.red = draft.red.copy(color = color) else draft.blue = draft.blue.copy(color = color)
            return true
        }
        return module.matches().updateTeam(fieldId, side, color = color)
    }

    private fun openColorSelection(player: Player, fieldId: FootballFieldId, side: FootballMatchSide, generation: Long) {
        val colors = COLOR_SLOTS.zip(module.matchSettings().colors).associate { it.first to it.second }
        val holder = ColorHolder(player.uniqueId, fieldId, generation, side, colors)
        val inv = Bukkit.createInventory(holder, 27, uiMessage(
            "match_gui_color_title",
            "side" to module.getMessage(if (side == FootballMatchSide.RED) "match_side_red" else "match_side_blue")
        ))
        holder.backingInventory = inv
        decorateBorder(inv, COLOR_BORDER_SLOTS)
        val draft = drafts.computeIfAbsent(fieldId) { defaultDraft() }
        val snapshot = module.matches().snapshot(fieldId)
        val selected = if (side == FootballMatchSide.RED) snapshot?.redTeam?.color ?: draft.red.color else snapshot?.blueTeam?.color ?: draft.blue.color
        val other = if (side == FootballMatchSide.RED) snapshot?.blueTeam?.color ?: draft.blue.color else snapshot?.redTeam?.color ?: draft.red.color
        colors.forEach { (slot, color) ->
            val state = when (color) {
                selected -> "match_gui_color_selected"
                other -> "match_gui_color_unavailable"
                else -> "match_gui_color_select"
            }
            inv.setItem(slot, item(colorMaterial(color),
                Component.text(colorName(color), textColor(color)).decorate(TextDecoration.BOLD),
                listOf(uiMessage(state))))
        }
        inv.setItem(SLOT_COLOR_RETURN, item(Material.ARROW, uiMessage("match_gui_return")))
        inv.setItem(SLOT_COLOR_CLOSE, item(Material.BARRIER, uiMessage("gui_close")))
        player.openInventory(inv)
    }

    private fun build(playerId: UUID, field: FootballField, snapshot: FootballMatchSnapshot?): Inventory {
        val holder = Holder(playerId, field.id, snapshot?.generation ?: 0L, snapshot?.phase)
        val inv = Bukkit.createInventory(holder, 54, uiMessage("match_gui_title", "id" to field.id.value))
        holder.backingInventory = inv
        decorateBorder(inv, MAIN_BORDER_SLOTS)
        val draft = drafts.computeIfAbsent(field.id) { defaultDraft() }
        val red = snapshot?.redTeam ?: draft.red; val blue = snapshot?.blueTeam ?: draft.blue
        inv.setItem(SLOT_INFO, item(Material.PAPER, uiMessage("match_gui_info"), listOf(
            uiMessage("match_gui_phase", "phase" to phaseName(snapshot?.phase)),
            uiMessage("match_gui_score", "red" to (snapshot?.redScore ?: 0).toString(), "blue" to (snapshot?.blueScore ?: 0).toString()),
            uiMessage("match_gui_time", "time" to FootballMatchPresentation.formatTime(snapshot?.remainingDisplaySeconds ?: draft.duration))
        )))
        inv.setItem(SLOT_RED_NAME, teamItem(Material.RED_BANNER, red, FootballMatchSide.RED))
        inv.setItem(SLOT_RED_COLOR, colorItem(red.color))
        inv.setItem(SLOT_BLUE_NAME, teamItem(Material.BLUE_BANNER, blue, FootballMatchSide.BLUE))
        inv.setItem(SLOT_BLUE_COLOR, colorItem(blue.color))
        if (snapshot == null || snapshot.phase == FootballMatchPhase.PREPARING) inv.setItem(SLOT_DURATION, item(Material.CLOCK, uiMessage("match_gui_duration"), listOf(
            uiMessage("match_gui_duration_value", "time" to FootballMatchPresentation.formatTime(snapshot?.regulationSeconds ?: draft.duration)), uiMessage("match_gui_duration_action"))))
        if (snapshot == null) inv.setItem(SLOT_START, item(
            Material.LIME_CONCRETE, uiMessage("match_gui_prepare"), listOf(uiMessage("match_gui_prepare_lore"))
        ))
        if (snapshot?.phase == FootballMatchPhase.PREPARING) {
            inv.setItem(SLOT_RED_SCORE, item(Material.RED_WOOL, uiMessage("match_gui_ready_red", "count" to snapshot.candidates.red.size.toString()),
                snapshot.candidates.red.map { noItalic(Component.text(it.playerName, NamedTextColor.GRAY)) }.ifEmpty { listOf(uiMessage("match_gui_ready_empty")) }))
            inv.setItem(SLOT_BLUE_SCORE, item(Material.BLUE_WOOL, uiMessage("match_gui_ready_blue", "count" to snapshot.candidates.blue.size.toString()),
                snapshot.candidates.blue.map { noItalic(Component.text(it.playerName, NamedTextColor.GRAY)) }.ifEmpty { listOf(uiMessage("match_gui_ready_empty")) }))
            inv.setItem(SLOT_START, item(Material.LIME_CONCRETE, uiMessage("match_gui_kickoff"), listOf(uiMessage("match_gui_kickoff_lore"))))
            inv.setItem(SLOT_FINISH, item(Material.RED_CONCRETE, uiMessage("match_gui_cancel_prepare"), listOf(uiMessage("match_gui_cancel_prepare_lore"))))
        }
        if (snapshot?.phase == FootballMatchPhase.RUNNING || snapshot?.phase == FootballMatchPhase.PAUSED) {
            val paused = snapshot.phase == FootballMatchPhase.PAUSED
            inv.setItem(SLOT_PAUSE, item(if (paused) Material.LIME_DYE else Material.REPEATER,
                uiMessage(if (paused) "match_gui_resume" else "match_gui_pause"),
                listOf(uiMessage(if (paused) "match_gui_resume_lore" else "match_gui_pause_lore"))))
        }
        if (snapshot != null && snapshot.phase !in setOf(FootballMatchPhase.PREPARING, FootballMatchPhase.COUNTDOWN)) {
            inv.setItem(SLOT_RED_SCORE, scoreItem(FootballMatchSide.RED, snapshot.redScore))
            inv.setItem(SLOT_BLUE_SCORE, scoreItem(FootballMatchSide.BLUE, snapshot.blueScore))
            inv.setItem(SLOT_ADD_ONE, item(Material.GOLD_NUGGET, uiMessage("match_gui_add_one"), listOf(uiMessage("match_gui_add_lore"))))
            inv.setItem(SLOT_ADD_THREE, item(Material.GOLD_INGOT, uiMessage("match_gui_add_three"), listOf(uiMessage("match_gui_add_lore"))))
            inv.setItem(SLOT_ADD_CUSTOM, item(Material.NAME_TAG, uiMessage("match_gui_add_custom"), listOf(uiMessage("match_gui_add_custom_lore"))))
            inv.setItem(SLOT_RESET, item(Material.RECOVERY_COMPASS, uiMessage("match_gui_reset"), listOf(uiMessage("match_gui_reset_lore"))))
            inv.setItem(SLOT_FINISH, item(Material.TNT, uiMessage("match_gui_finish"), listOf(uiMessage("match_gui_finish_lore"))))
        }
        if (snapshot == null && module.matches().lastResult(field.id) != null) inv.setItem(SLOT_REPORT, item(Material.WRITTEN_BOOK, uiMessage("match_gui_report"), listOf(uiMessage("match_gui_report_lore"))))
        inv.setItem(SLOT_CLOSE, item(Material.BARRIER, uiMessage("gui_close")))
        return inv
    }

    private fun openTextDialog(player: Player, fieldId: FootballFieldId, generation: Long, titleKey: String, initial: String, submit: (String) -> Boolean) =
        openDialog(player, fieldId, generation, titleKey, initial, module.matchSettings().maxTeamNameLength, submit = submit)

    private fun openBroadcastDialog(player: Player) {
        val field = currentField(player) ?: run { module.sendLiteralMsg(player, "match_not_in_field"); return }
        try {
            val dialog = Dialog.create { factory -> factory.empty().base(
                DialogBase.builder(uiMessage("match_referee_broadcast_dialog_title"))
                    .body(listOf(DialogBody.plainMessage(uiMessage("match_referee_broadcast_dialog_body"), 360)))
                    .inputs(listOf(DialogInput.text("value", uiMessage("match_referee_broadcast_dialog_label"))
                        .maxLength(module.matchSettings().refereeBroadcastMaxLength).build()))
                    .canCloseWithEscape(true).build()
            ).type(DialogType.confirmation(
                ActionButton.builder(uiMessage("match_referee_broadcast_dialog_confirm")).action(DialogAction.customClick({ response: DialogResponseView, audience ->
                    val submitter = audience as? Player ?: return@customClick
                    val raw = response.getText("value").orEmpty()
                    submitter.scheduler.run(module.plugin(), {
                        val current = validContext(submitter, field.id)
                        val content = FootballRefereeBroadcastRules.normalize(raw, module.matchSettings().refereeBroadcastMaxLength)
                        if (current == null || content == null) module.sendLiteralMsg(submitter, "match_referee_broadcast_invalid")
                        else module.announceRefereeBroadcast(field.id, submitter.name, content)
                    }, null)
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build())).build(),
                ActionButton.builder(uiMessage("match_dialog_cancel")).build()
            )) }
            showDialog(player, dialog)
        } catch (error: Throwable) { module.sendLiteralMsg(player, "match_dialog_unavailable") }
    }

    private fun openNumberDialog(
        player: Player,
        fieldId: FootballFieldId,
        generation: Long,
        titleKey: String,
        initial: Long,
        sendSettingUpdated: Boolean = true,
        submit: (Long) -> Boolean
    ) = openDialog(player, fieldId, generation, titleKey, initial.toString(), 6, sendSettingUpdated) {
        submit(it.trim().toLongOrNull() ?: return@openDialog false)
    }

    private fun openDialog(
        player: Player,
        fieldId: FootballFieldId,
        generation: Long,
        titleKey: String,
        initial: String,
        maxLength: Int,
        sendSettingUpdated: Boolean = true,
        submit: (String) -> Boolean
    ) {
        try {
            val dialog = Dialog.create { factory -> factory.empty().base(
                DialogBase.builder(uiMessage(titleKey))
                    .body(listOf(DialogBody.plainMessage(uiMessage("match_dialog_body"), 320)))
                    .inputs(listOf(DialogInput.text("value", uiMessage("match_dialog_label")).initial(initial).maxLength(maxLength).build()))
                    .canCloseWithEscape(true).build()
            ).type(DialogType.confirmation(
                ActionButton.builder(uiMessage("match_dialog_confirm")).action(DialogAction.customClick({ response: DialogResponseView, audience ->
                    val submitter = audience as? Player ?: return@customClick
                    val value = response.getText("value").orEmpty()
                    submitter.scheduler.run(module.plugin(), {
                        if (validContext(submitter, fieldId) == null || (module.matches().generation(fieldId) ?: 0L) != generation || !submit(value)) {
                            module.sendLiteralMsg(submitter, "match_invalid_input")
                        } else if (sendSettingUpdated) module.sendLiteralMsg(submitter, "match_setting_updated")
                        open(submitter, fieldId)
                    }, null)
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build())).build(),
                ActionButton.builder(uiMessage("match_dialog_cancel")).build()
            )) }
            showDialog(player, dialog)
        } catch (error: Throwable) { module.sendLiteralMsg(player, "match_dialog_unavailable") }
    }

    private fun showDialog(player: Player, dialog: Dialog) {
        val method = player.javaClass.methods.firstOrNull { it.parameterCount == 1 && (it.name == "showDialog" || it.name == "openDialog") && it.parameterTypes[0].isAssignableFrom(dialog.javaClass) }
            ?: throw UnsupportedOperationException("dialog unavailable")
        method.invoke(player, dialog)
    }

    private fun currentField(player: Player): FootballField? = FootballFieldLocator.locate(module.fields().values, FootballLocation.from(player.location))
    private fun validContext(player: Player, fieldId: FootballFieldId): FootballField? = module.field(fieldId)?.takeIf {
        FootballPermissions.canReferee(player) && it.enabled && it.totalArea.contains(FootballLocation.from(player.location))
    }
    private fun defaultDraft() = Draft(FootballMatchTeam(module.getMessage("match_default_red"), FootballMatchColor.RED), FootballMatchTeam(module.getMessage("match_default_blue"), FootballMatchColor.BLUE), module.matchSettings().defaultDurationSeconds)
    private fun teamItem(material: Material, team: FootballMatchTeam, side: FootballMatchSide): ItemStack = item(
        material,
        Component.text(team.name, textColor(team.color)).decorate(TextDecoration.BOLD),
        listOf(uiMessage(if (side == FootballMatchSide.RED) "match_gui_red_side" else "match_gui_blue_side"), uiMessage("match_gui_edit_name"))
    )
    private fun colorItem(color: FootballMatchColor): ItemStack = item(
        colorMaterial(color),
        uiMessage("match_gui_color", "color" to colorName(color)),
        listOf(uiMessage("match_gui_color_action"))
    )
    private fun scoreItem(side: FootballMatchSide, score: Int): ItemStack = item(
        if (side == FootballMatchSide.RED) Material.REDSTONE else Material.LAPIS_LAZULI,
        uiMessage(if (side == FootballMatchSide.RED) "match_gui_red_score" else "match_gui_blue_score"),
        listOf(uiMessage("match_gui_score_value", "score" to score.toString()), uiMessage("match_gui_score_click"))
    )
    private fun item(material: Material, name: Component, lore: List<Component> = emptyList()) = ItemStack(material).also { stack -> stack.editMeta { meta ->
        meta.displayName(noItalic(name)); meta.lore(lore.map(::noItalic))
    } }
    private fun decorateBorder(inventory: Inventory, slots: Set<Int>) {
        val pane = item(FootballMatchGuiPolicy.BORDER, noItalic(Component.text(" ")))
        slots.forEach { inventory.setItem(it, pane.clone()) }
    }
    private fun uiMessage(key: String, vararg placeholders: Pair<String, String>): Component =
        noItalic(module.getLiteralMessageComponent(key, *placeholders))
    private fun noItalic(component: Component): Component = component.decoration(TextDecoration.ITALIC, false)
    private fun phaseName(phase: FootballMatchPhase?): String = module.getMessage(when (phase) {
        null -> "match_phase_idle"
        FootballMatchPhase.COUNTDOWN -> "match_phase_countdown"
        FootballMatchPhase.PREPARING -> "match_phase_preparing"
        FootballMatchPhase.RUNNING -> "match_phase_running"
        FootballMatchPhase.PAUSED -> "match_phase_paused"
        FootballMatchPhase.AWAITING_DECISION -> "match_phase_decision"
    })
    private fun colorName(color: FootballMatchColor): String = module.getMessage("match_color_${color.configName}")
    private fun textColor(color: FootballMatchColor): NamedTextColor = when (color) {
        FootballMatchColor.RED -> NamedTextColor.RED; FootballMatchColor.BLUE -> NamedTextColor.BLUE
        FootballMatchColor.YELLOW -> NamedTextColor.YELLOW; FootballMatchColor.GREEN -> NamedTextColor.GREEN
        FootballMatchColor.GOLD -> NamedTextColor.GOLD; FootballMatchColor.AQUA -> NamedTextColor.AQUA
        FootballMatchColor.LIGHT_PURPLE -> NamedTextColor.LIGHT_PURPLE; FootballMatchColor.WHITE -> NamedTextColor.WHITE
        FootballMatchColor.GRAY -> NamedTextColor.GRAY; FootballMatchColor.DARK_GRAY -> NamedTextColor.DARK_GRAY
    }
    private fun colorMaterial(color: FootballMatchColor): Material = when (color) {
        FootballMatchColor.RED -> Material.RED_DYE; FootballMatchColor.BLUE -> Material.BLUE_DYE
        FootballMatchColor.YELLOW -> Material.YELLOW_DYE; FootballMatchColor.GREEN -> Material.GREEN_DYE
        FootballMatchColor.GOLD -> Material.ORANGE_DYE; FootballMatchColor.AQUA -> Material.CYAN_DYE
        FootballMatchColor.LIGHT_PURPLE -> Material.MAGENTA_DYE; FootballMatchColor.WHITE -> Material.WHITE_DYE
        FootballMatchColor.GRAY -> Material.LIGHT_GRAY_DYE; FootballMatchColor.DARK_GRAY -> Material.GRAY_DYE
    }
    private class Holder(val playerId: UUID, val fieldId: FootballFieldId, val generation: Long, val phase: FootballMatchPhase?) : InventoryHolder {
        lateinit var backingInventory: Inventory
        override fun getInventory() = backingInventory
    }
    private class ColorHolder(
        val playerId: UUID, val fieldId: FootballFieldId, val generation: Long,
        val side: FootballMatchSide, val colors: Map<Int, FootballMatchColor>
    ) : InventoryHolder {
        lateinit var backingInventory: Inventory
        override fun getInventory() = backingInventory
    }

    companion object {
        const val SLOT_INFO = 4; const val SLOT_RED_NAME = 11; const val SLOT_RED_COLOR = 12; const val SLOT_BLUE_NAME = 14; const val SLOT_BLUE_COLOR = 15
        const val SLOT_DURATION = 20; const val SLOT_START = 22; const val SLOT_PAUSE = 24; const val SLOT_RED_SCORE = 29; const val SLOT_BLUE_SCORE = 33
        const val SLOT_ADD_ONE = 38; const val SLOT_ADD_THREE = 39; const val SLOT_ADD_CUSTOM = 40; const val SLOT_RESET = 42; const val SLOT_FINISH = 44
        const val SLOT_REPORT = 48; const val SLOT_CLOSE = 49
        const val SLOT_COLOR_RETURN = 18; const val SLOT_COLOR_CLOSE = 26
        val COLOR_SLOTS = listOf(10, 11, 12, 13, 14, 15, 16, 20, 22, 24)
        val MAIN_BORDER_SLOTS: Set<Int> = (
            (0..8) + (45..53) + listOf(9, 13, 17, 18, 21, 23, 26, 27, 31, 35, 36, 41, 43, 44)
        ).toSet()
        val COLOR_BORDER_SLOTS: Set<Int> = ((0..8) + (18..26) + listOf(9, 17)).toSet()
    }
}
