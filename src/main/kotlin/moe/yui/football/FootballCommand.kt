package moe.yui.football

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object FootballCommandPermissionPolicy {
    fun allows(action: String?, admin: Boolean, referee: Boolean): Boolean = when (action) {
        FootballCommand.REFEREE_SUBCOMMAND -> admin || referee
        else -> admin
    }

    fun subcommands(admin: Boolean, referee: Boolean): List<String> = when {
        admin -> FootballCommand.SUBCOMMANDS
        referee -> listOf(FootballCommand.REFEREE_SUBCOMMAND)
        else -> emptyList()
    }
}

/** `/yuifootball`（别名 `/yf`）。 */
internal class FootballCommand(private val module: FootballModule) : BasicCommand {
    private val deleteConfirmations = ConcurrentHashMap<Pair<UUID, FootballFieldId>, Long>()

    override fun execute(source: CommandSourceStack, args: Array<out String>) {
        handle(source.sender, args)
    }

    override fun suggest(source: CommandSourceStack, args: Array<out String>): Collection<String> =
        tabComplete(source.sender, args)

    fun handle(sender: CommandSender, args: Array<out String>) {
        val action = args.firstOrNull()?.lowercase()
        val permitted = FootballCommandPermissionPolicy.allows(
            action,
            sender.hasPermission(FootballPermissions.ADMIN),
            sender.hasPermission(FootballPermissions.REFEREE)
        )
        if (!permitted) { module.sendLiteralMsg(sender, "no_permission"); return }
        if (args.isEmpty()) { module.sendLines(sender, "help"); return }
        when (action) {
            "tool" -> player(sender)?.let { module.selection().giveTool(it) }
            "referee" -> player(sender)?.let(module::giveRefereeTool)
            "create" -> create(sender, args)
            "confirm" -> player(sender)?.let(::confirm)
            "back" -> player(sender)?.let { if (!module.selection().back(it)) module.sendLiteralMsg(it, "no_creation") }
            "cancel" -> player(sender)?.let { if (!module.selection().cancel(it.uniqueId)) module.sendLiteralMsg(it, "no_creation") }
            "pos1" -> player(sender)?.let { module.selection().setManualPoint(it, true) }
            "pos2" -> player(sender)?.let { module.selection().setManualPoint(it, false) }
            "settotal", "setfield", "setredgoal", "setbluegoal" -> setRegion(sender, args)
            "setball" -> setBall(sender, args)
            "enable", "disable" -> setEnabled(sender, args, args[0].equals("enable", true))
            "info" -> info(sender, args)
            "reset" -> reset(sender, args)
            "skin" -> player(sender)?.let { module.setCurrentFieldSkin(it, args.getOrNull(1)) }
            "testball" -> player(sender)?.let { module.spawnTemporaryBall(it, args.getOrNull(1)) }
            "delete" -> delete(sender, args)
            "reload" -> reload(sender)
            "gui" -> player(sender)?.let(module::openGui)
            else -> module.sendLines(sender, "help")
        }
    }

    private fun reload(sender: CommandSender) {
        runCatching { module.reload() }
            .onSuccess { module.sendLiteralMsg(sender, "reload_success", "count" to module.fields().size.toString()) }
            .onFailure { error ->
                module.plugin().logger.log(java.util.logging.Level.WARNING, "Failed to reload YuiFootball", error)
                module.sendLiteralMsg(sender, "operation_failed", "reason" to module.getMessage("error_unknown"))
            }
    }

    private fun create(sender: CommandSender, args: Array<out String>) {
        val p = player(sender) ?: return
        val id = id(sender, args.getOrNull(1)) ?: return
        if (module.fieldExists(id)) { module.sendLiteralMsg(sender, "field_exists", "id" to id.value); return }
        module.selection().startCreation(p, id)
            .onFailure { module.sendLiteralMsg(p, "operation_failed", "reason" to module.describeFailure(it.message)) }
    }

    private fun confirm(player: Player) {
        module.selection().confirm(player)
            .onFailure { module.sendLiteralMsg(player, "operation_failed", "reason" to module.describeFailure(it.message)) }
    }

    private fun setRegion(sender: CommandSender, args: Array<out String>) {
        val p = player(sender) ?: return
        if (module.selection().hasSession(p.uniqueId)) { module.sendLiteralMsg(p, "manual_blocked_by_creation"); return }
        val id = id(sender, args.getOrNull(1)) ?: return
        val region = module.selection().selection(p.uniqueId).cuboid() ?: run { module.sendLiteralMsg(p, "selection_incomplete"); return }
        val action = args[0].lowercase()
        module.updateField(id) { field -> when (action) {
            "settotal" -> field.copy(totalArea = region)
            "setfield" -> field.copy(playArea = region)
            "setredgoal" -> field.copy(redGoal = region)
            else -> field.copy(blueGoal = region)
        }}.onSuccess {
            module.selection().clearManual(p.uniqueId); module.sendLiteralMsg(p, "field_updated", "id" to id.value)
        }.onFailure { module.sendLiteralMsg(p, "operation_failed", "reason" to module.describeFailure(it.message)) }
    }

    private fun setBall(sender: CommandSender, args: Array<out String>) {
        val p = player(sender) ?: return
        if (module.selection().hasSession(p.uniqueId)) { module.sendLiteralMsg(p, "manual_blocked_by_creation"); return }
        val id = id(sender, args.getOrNull(1)) ?: return
        module.updateField(id) { it.copy(ballSpawn = FootballLocation.from(p.location)) }
            .onSuccess { module.sendLiteralMsg(p, "field_updated", "id" to id.value) }
            .onFailure { module.sendLiteralMsg(p, "operation_failed", "reason" to module.describeFailure(it.message)) }
    }

    private fun setEnabled(sender: CommandSender, args: Array<out String>, enabled: Boolean) {
        val id = id(sender, args.getOrNull(1)) ?: return
        module.updateField(id) { it.copy(enabled = enabled) }
            .onSuccess { module.sendLiteralMsg(sender, if (enabled) "field_enabled" else "field_disabled", "id" to id.value) }
            .onFailure { module.sendLiteralMsg(sender, "operation_failed", "reason" to module.describeFailure(it.message)) }
    }

    private fun info(sender: CommandSender, args: Array<out String>) {
        val id = id(sender, args.getOrNull(1)) ?: return
        val field = module.field(id) ?: run { module.sendLiteralMsg(sender, "field_not_found", "id" to id.value); return }
        fun state(enabled: Boolean) = TextReplacement.ComponentValue(
            module.getLiteralMessageComponent(if (enabled) "info_on" else "info_off")
        )
        module.sendLines(sender, "info",
            "id" to TextReplacement.Literal(id.value), "world" to TextReplacement.Literal(field.totalArea.world),
            "enabled" to state(field.enabled),
            "ball" to TextReplacement.ComponentValue(module.ballRuntimeText(id)),
            "controller" to TextReplacement.ComponentValue(module.ballControllerText(id)),
            "saturation" to state(field.effects.saturation), "weakness" to state(field.effects.weakness),
            "blindness" to state(field.effects.blindness), "block_break_protection" to state(field.buffs.blockBreakProtection))
    }

    private fun reset(sender: CommandSender, args: Array<out String>) {
        val id = id(sender, args.getOrNull(1)) ?: return
        module.resetBall(id)
            .onSuccess { module.sendLiteralMsg(sender, "ball_reset_success", "id" to id.value) }
            .onFailure { module.sendLiteralMsg(sender, "operation_failed", "reason" to module.ballResetFailure(it.message)) }
    }

    private fun delete(sender: CommandSender, args: Array<out String>) {
        val p = player(sender) ?: return
        val id = id(sender, args.getOrNull(1)) ?: return
        if (module.field(id) == null) { module.sendLiteralMsg(p, "field_not_found", "id" to id.value); return }
        val key = p.uniqueId to id
        val now = System.nanoTime() / 1_000_000L
        deleteConfirmations.entries.removeIf { now - it.value > DELETE_CONFIRM_MILLIS }
        if (!args.getOrNull(2).equals("confirm", true) || deleteConfirmations[key]?.let { now - it <= DELETE_CONFIRM_MILLIS } != true) {
            deleteConfirmations[key] = now
            p.sendMessage(module.getLiteralMessageComponent("delete_confirm", "id" to id.value)
                .clickEvent(ClickEvent.suggestCommand("/yf delete ${id.value} confirm")))
            return
        }
        module.disableAndArchiveField(id).onSuccess { module.sendLiteralMsg(p, "field_archived", "id" to id.value) }
            .onFailure { module.sendLiteralMsg(p, "operation_failed", "reason" to module.describeFailure(it.message)) }
        deleteConfirmations.remove(key)
    }

    private fun player(sender: CommandSender): Player? = (sender as? Player) ?: run { module.sendLiteralMsg(sender, "player_only"); null }
    private fun id(sender: CommandSender, raw: String?): FootballFieldId? {
        if (raw == null) { module.sendLiteralMsg(sender, "usage"); return null }
        return FootballFieldId.parse(raw) ?: run { module.sendLiteralMsg(sender, "invalid_id", "id" to raw); null }
    }

    fun tabComplete(sender: CommandSender, args: Array<out String>): List<String> {
        val admin = sender.hasPermission(FootballPermissions.ADMIN)
        return when (args.size) {
            0, 1 -> FootballCommandPermissionPolicy.subcommands(admin, sender.hasPermission(FootballPermissions.REFEREE))
                .filter { it.startsWith(args.firstOrNull().orEmpty(), true) }
            2 -> when {
                admin && args[0].lowercase() in FIELD_COMMANDS ->
                    module.fieldIds().filter { it.startsWith(args[1], true) }
                admin && args[0].equals("testball", true) ->
                    module.onlinePlayerNames().filter { it.startsWith(args[1], true) }
                admin && args[0].equals("skin", true) ->
                    (listOf("reset") + module.onlinePlayerNames()).filter { it.startsWith(args[1], true) }
                else -> emptyList()
            }
            3 -> if (admin && args[0].equals("delete", true)) {
                listOf("confirm").filter { it.startsWith(args[2], true) }
            } else emptyList()
            else -> emptyList()
        }
    }

    companion object {
        const val DELETE_CONFIRM_MILLIS = 30_000L
        const val REFEREE_SUBCOMMAND = "referee"
        internal val SUBCOMMANDS = listOf("create", "confirm", "back", "cancel", "tool", "referee", "pos1", "pos2", "settotal", "setfield", "setredgoal", "setbluegoal", "setball", "info", "reset", "skin", "testball", "enable", "disable", "delete", "reload", "gui")
        internal val FIELD_COMMANDS = setOf("settotal", "setfield", "setredgoal", "setbluegoal", "setball", "info", "reset", "enable", "disable", "delete")
    }
}
