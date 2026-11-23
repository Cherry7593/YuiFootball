package moe.yui.football

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.SoundCategory
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class FootballMatchPresentation(private val module: FootballModule) {
    private val bars = ConcurrentHashMap<FootballFieldId, BossBar>()
    private val shown = ConcurrentHashMap<UUID, FootballFieldId>()

    private fun renderTemplate(template: String, placeholders: Map<String, Component>): Component =
        renderTemplate(module.sharedTextRenderer(), template, placeholders)

    fun refresh(snapshots: List<FootballMatchSnapshot>) {
        val active = snapshots.associateBy { it.fieldId }
        bars.keys.filter { it !in active }.forEach(::hideField)
        active.values.forEach { snapshot ->
            val bar = bars.computeIfAbsent(snapshot.fieldId) {
                BossBar.bossBar(noItalic(Component.empty()), 0f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS)
            }
            bar.name(noItalic(title(snapshot)))
            bar.progress(snapshot.progress)
            bar.color(barColor(snapshot.phase))
        }
        val fields = module.fields()
        val onlineIds = module.onlinePlayerIds().toSet()
        shown.keys.filter { it !in onlineIds }.forEach(shown::remove)
        onlineIds.forEach { playerId ->
            module.runPlayerIfOnline(playerId) { player ->
                val location = FootballLocation.from(player.location)
                val targetField = FootballMatchAudiencePolicy.locate(
                    snapshots.mapNotNull { snapshot -> fields[snapshot.fieldId] }, location
                )
                val target = targetField?.let { field -> snapshots.firstOrNull { it.fieldId == field.id } }
                val previousId = shown[playerId]
                if (previousId != null && previousId != target?.fieldId) {
                    bars[previousId]?.let(player::hideBossBar)
                    shown.remove(playerId, previousId)
                }
                if (target != null && previousId != target.fieldId) {
                    bars[target.fieldId]?.let { bar -> player.showBossBar(bar); shown[playerId] = target.fieldId }
                }
                if (target?.phase == FootballMatchPhase.PREPARING) {
                    val side = target.candidates.sideOf(playerId)
                    val component = when (side) {
                        FootballMatchSide.RED -> renderTemplate(module.getMessage("match_ready_current_team"), mapOf("team" to team(target.redTeam)))
                        FootballMatchSide.BLUE -> renderTemplate(module.getMessage("match_ready_current_team"), mapOf("team" to team(target.blueTeam)))
                        null -> message("match_ready_unassigned")
                    }
                    module.submitFootballActionBarTransient(player.uniqueId, component)
                }
            }
        }
    }

    fun announceResult(result: FootballMatchResult) {
        val field = module.field(result.fieldId) ?: return
        module.onlinePlayerIds().forEach { playerId ->
            module.runPlayerIfOnline(playerId) { player ->
                if (!FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
                val subtitle = scoreLine(result)
                player.showTitle(Title.title(
                    message("match_result_title"),
                    noItalic(subtitle),
                    Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(module.matchSettings().resultDisplaySeconds), Duration.ofMillis(500))
                ))
                report(result).forEach(player::sendMessage)
            }
        }
        hideField(result.fieldId)
    }

    fun announceFieldAction(
        fieldId: FootballFieldId,
        titleKey: String,
        subtitleKey: String,
        chatKey: String,
        vararg placeholders: Pair<String, String>
    ) {
        val field = module.field(fieldId) ?: return
        val title = message(titleKey, *placeholders)
        val subtitle = message(subtitleKey, *placeholders)
        val chat = message(chatKey, *placeholders)
        module.onlinePlayerIds().forEach { playerId ->
            module.runPlayerIfOnline(playerId) { player ->
                if (!FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
                player.showTitle(Title.title(
                    title,
                    subtitle,
                    Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(2), Duration.ofMillis(500))
                ))
                player.sendMessage(chat)
            }
        }
    }

    fun announceRefereeBroadcast(fieldId: FootballFieldId, refereeName: String, content: String) {
        val field = module.field(fieldId) ?: return
        val literalContent = noItalic(Component.text(content, NamedTextColor.YELLOW).decorate(TextDecoration.BOLD))
        val title = renderTemplate(module.getMessage("match_referee_broadcast_title"), mapOf("content" to literalContent))
        val subtitle = message("match_referee_broadcast_subtitle")
        val chat = renderTemplate(
            module.getMessage("match_referee_broadcast_chat"),
            mapOf("referee" to noItalic(Component.text(refereeName)), "content" to noItalic(Component.text(content)))
        )
        module.onlinePlayerIds().forEach { playerId -> module.runPlayerIfOnline(playerId) { player ->
            if (!FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
            player.showTitle(Title.title(title, subtitle, Title.Times.times(Duration.ofMillis(150), Duration.ofSeconds(4), Duration.ofMillis(500))))
            player.sendMessage(chat)
        } }
    }

    fun announceMatchStarted(snapshot: FootballMatchSnapshot) = announceFieldComponents(
        snapshot.fieldId,
        "match_notice_started_title",
        "match_notice_started_subtitle",
        "match_started",
        mapOf("red" to team(snapshot.redTeam), "blue" to team(snapshot.blueTeam))
    )

    fun announceScoreAdjusted(snapshot: FootballMatchSnapshot, side: FootballMatchSide, delta: Int) = announceFieldComponents(
        snapshot.fieldId,
        "match_notice_score_title",
        "match_notice_score_subtitle",
        "match_score_updated",
        mapOf(
            "side" to message(if (side == FootballMatchSide.RED) "match_side_red" else "match_side_blue"),
            "delta" to noItalic(Component.text(if (delta > 0) "+$delta" else delta.toString(), NamedTextColor.WHITE)),
            "red" to team(snapshot.redTeam),
            "red_score" to noItalic(Component.text(snapshot.redScore.toString(), NamedTextColor.WHITE)),
            "blue" to team(snapshot.blueTeam),
            "blue_score" to noItalic(Component.text(snapshot.blueScore.toString(), NamedTextColor.WHITE))
        )
    )

    private fun announceFieldComponents(
        fieldId: FootballFieldId,
        titleKey: String,
        subtitleKey: String,
        chatKey: String,
        placeholders: Map<String, Component>
    ) {
        val field = module.field(fieldId) ?: return
        val title = renderTemplate(module.getMessage(titleKey), placeholders)
        val subtitle = renderTemplate(module.getMessage(subtitleKey), placeholders)
        val chat = renderTemplate(module.getMessage(chatKey), placeholders)
        module.onlinePlayerIds().forEach { playerId ->
            module.runPlayerIfOnline(playerId) { player ->
                if (!FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
                player.showTitle(Title.title(
                    title,
                    subtitle,
                    Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(2), Duration.ofMillis(500))
                ))
                player.sendMessage(chat)
            }
        }
    }

    fun showReport(player: org.bukkit.entity.Player, result: FootballMatchResult) = report(result).forEach(player::sendMessage)

    fun clear() {
        val previous = shown.mapNotNull { (playerId, fieldId) -> bars[fieldId]?.let { Triple(playerId, fieldId, it) } }
        shown.clear()
        previous.forEach { (playerId, _, bar) ->
            module.runPlayerIfOnline(playerId) { player -> player.hideBossBar(bar) }
        }
        bars.clear()
    }

    fun clearField(fieldId: FootballFieldId) = hideField(fieldId)

    private fun hideField(fieldId: FootballFieldId) {
        val bar = bars.remove(fieldId)
        shown.entries.filter { it.value == fieldId }.map { it.key }.forEach { playerId ->
            shown.remove(playerId, fieldId)
            if (bar != null) module.runPlayerIfOnline(playerId) { it.hideBossBar(bar) }
        }
    }

    fun announceCountdown(fieldId: FootballFieldId, generation: Long, seconds: Int) {
        if (module.matchGeneration(fieldId) != generation || seconds !in 1..3) return
        announceCountdownStep(fieldId, generation, message("match_countdown_tick_title", "seconds" to seconds.toString()),
            module.matchSettings().countdownTickSound,
            module.matchSettings().countdownBasePitch + (3 - seconds) * module.matchSettings().countdownPitchStep)
    }

    fun announceKickoff(snapshot: FootballMatchSnapshot) = announceCountdownStep(
        snapshot.fieldId, snapshot.generation, message("match_countdown_kickoff_title"),
        module.matchSettings().countdownKickoffSound, module.matchSettings().countdownKickoffPitch
    )

    private fun announceCountdownStep(fieldId: FootballFieldId, generation: Long, title: Component, soundKey: String, pitch: Float) {
        val field = module.field(fieldId) ?: return
        val sound = resolveSound(soundKey)
        module.onlinePlayerIds().forEach { playerId -> module.runPlayerIfOnline(playerId) { player ->
            if (module.matchGeneration(fieldId) != generation || !FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
            player.showTitle(Title.title(noItalic(title), Component.empty(), Title.Times.times(Duration.ZERO, Duration.ofMillis(850), Duration.ofMillis(100))))
            sound?.let { player.playSound(player.location, it, SoundCategory.PLAYERS, module.matchSettings().countdownSoundVolume, pitch.coerceIn(0.5f, 2.0f)) }
        } }
    }

    fun announceStatus(snapshot: FootballMatchSnapshot) {
        if (snapshot.phase != FootballMatchPhase.RUNNING || module.matchGeneration(snapshot.fieldId) != snapshot.generation) return
        val field = module.field(snapshot.fieldId) ?: return
        val lines = status(snapshot)
        module.onlinePlayerIds().forEach { playerId -> module.runPlayerIfOnline(playerId) { player ->
            if (module.matchGeneration(snapshot.fieldId) != snapshot.generation || !FootballMatchAudiencePolicy.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
            lines.forEach(player::sendMessage)
        } }
    }

    private fun status(snapshot: FootballMatchSnapshot): List<Component> = buildList {
        add(message("match_status_header"))
        add(team(snapshot.redTeam).append(Component.text("  ${snapshot.redScore}  -  ${snapshot.blueScore}  ", NamedTextColor.WHITE)).append(team(snapshot.blueTeam)))
        add(message("match_status_time", "time" to formatTime(snapshot.remainingDisplaySeconds)))
        addStatsSections(this, snapshot.redTeam, snapshot.blueTeam, snapshot.stats, snapshot.roster)
        add(message("match_status_footer"))
    }

    private fun title(snapshot: FootballMatchSnapshot): Component {
        if (snapshot.phase == FootballMatchPhase.PREPARING) {
            return message("match_bossbar_preparing_prefix")
                .append(team(snapshot.redTeam))
                .append(Component.text(" ", NamedTextColor.WHITE).append(rosterSummary(snapshot.candidates.red)))
                .append(Component.text("  |  ", NamedTextColor.WHITE))
                .append(team(snapshot.blueTeam))
                .append(Component.text(" ", NamedTextColor.WHITE).append(rosterSummary(snapshot.candidates.blue)))
        }
        val suffix = when (snapshot.phase) {
            FootballMatchPhase.PREPARING -> message("match_phase_preparing")
            FootballMatchPhase.COUNTDOWN -> message("match_bossbar_countdown", "seconds" to snapshot.decisionDisplaySeconds.coerceAtLeast(1).toString())
            FootballMatchPhase.RUNNING -> message("match_bossbar_remaining", "time" to formatTime(snapshot.remainingDisplaySeconds))
            FootballMatchPhase.PAUSED -> message("match_bossbar_paused", "time" to formatTime(snapshot.remainingDisplaySeconds))
            FootballMatchPhase.AWAITING_DECISION -> message("match_bossbar_decision", "seconds" to snapshot.decisionDisplaySeconds.toString())
        }
        return team(snapshot.redTeam).append(Component.text(" ${snapshot.redScore}  vs  ${snapshot.blueScore} ", NamedTextColor.WHITE))
            .append(team(snapshot.blueTeam)).append(Component.text(" · ", NamedTextColor.GOLD).append(suffix))
    }

    private fun rosterSummary(players: List<FootballMatchPlayer>): Component {
        if (players.isEmpty()) return message("match_bossbar_ready_empty")
        val limit = module.matchSettings().readyNameLimit
        val names = players.take(limit).joinToString("、") { it.playerName }
        val remaining = players.size - limit
        return message(
            if (remaining > 0) "match_bossbar_ready_more" else "match_bossbar_ready_names",
            "count" to players.size.toString(), "names" to names, "remaining" to remaining.coerceAtLeast(0).toString()
        )
    }

    private fun report(result: FootballMatchResult): List<Component> = buildList {
        add(message("match_report_header"))
        add(scoreLine(result))
        add(noItalic(module.getLiteralMessageComponent(
            "match_report_time",
            "played" to formatTime(result.playedSeconds),
            "total" to formatTime(result.scheduledTotalSeconds),
            "regulation" to formatTime(result.regulationSeconds),
            "added" to formatTime(result.addedSeconds)
        )))
        add(outcomeLine(result))
        addStatsSections(this, result.redTeam, result.blueTeam, result.stats, result.roster)
        add(message("match_report_footer"))
    }

    private fun addStatsSections(target: MutableList<Component>, red: FootballMatchTeam, blue: FootballMatchTeam, stats: FootballMatchStatsSnapshot, roster: FootballMatchRoster) {
        addGoalSection(target, "match_report_red_goals", red, FootballMatchReportRules.goalLines(FootballMatchSide.RED, stats, roster), stats.unknownRedGoals)
        addGoalSection(target, "match_report_blue_goals", blue, FootballMatchReportRules.goalLines(FootballMatchSide.BLUE, stats, roster), stats.unknownBlueGoals)
        addTeamPlayerSection(target, "match_report_red_outs", red, stats.redOuts)
        addTeamPlayerSection(target, "match_report_blue_outs", blue, stats.blueOuts)
        addSimplePlayerSection(target, "match_report_other_outs", stats.otherOuts)
        if (stats.unknownOuts > 0) {
            target += message("match_report_unknown_outs")
            target += noItalic(Component.text("  ${module.getMessage("match_unknown_player")} ×${stats.unknownOuts}", NamedTextColor.GRAY))
        }
        if (stats.adjustments.isNotEmpty()) {
            target += message("match_report_adjustments")
            stats.adjustments.forEach { adjustment ->
                val teamName = if (adjustment.side == FootballMatchSide.RED) red.name else blue.name
                val delta = if (adjustment.delta > 0) "+${adjustment.delta}" else adjustment.delta.toString()
                target += noItalic(Component.text("  $teamName $delta · ${adjustment.refereeName}", NamedTextColor.GRAY))
            }
            target += message("match_report_adjustment_note")
        }
    }

    private fun addGoalSection(
        target: MutableList<Component>, key: String, team: FootballMatchTeam,
        lines: List<FootballMatchGoalLine>, unknown: Int
    ) {
        if (lines.isEmpty() && unknown <= 0) return
        target += noItalic(module.getMessageComponent(
            key,
            "team" to TextReplacement.ComponentValue(Component.text(team.name, textColor(team.color))),
        ))
        lines.forEach { line ->
            var component = noItalic(Component.text("  ${line.player.playerName} ×${line.player.count}", NamedTextColor.GRAY))
            if (line.ownGoal) component = component.append(message("match_report_own_goal_suffix"))
            if (line.otherPlayer) component = component.append(message("match_report_other_goal_suffix"))
            target += component
        }
        if (unknown > 0) target += noItalic(Component.text("  ${module.getMessage("match_unknown_player")} ×$unknown", NamedTextColor.GRAY))
    }

    private fun resolveSound(raw: String): Sound? {
        val key = NamespacedKey.fromString(raw.lowercase())
        return key?.let(Registry.SOUNDS::get) ?: runCatching { Sound.valueOf(raw.uppercase()) }.getOrNull()
    }

    private fun addSimplePlayerSection(target: MutableList<Component>, key: String, players: List<FootballMatchPlayerCount>) {
        if (players.isEmpty()) return
        target += message(key)
        players.forEach { target += noItalic(Component.text("  ${it.playerName} ×${it.count}", NamedTextColor.GRAY)) }
    }

    private fun addTeamPlayerSection(
        target: MutableList<Component>, key: String, team: FootballMatchTeam, players: List<FootballMatchPlayerCount>
    ) {
        if (players.isEmpty()) return
        target += noItalic(module.getMessageComponent(
            key,
            "team" to TextReplacement.ComponentValue(Component.text(team.name, textColor(team.color))),
        ))
        players.forEach { target += noItalic(Component.text("  ${it.playerName} ×${it.count}", NamedTextColor.GRAY)) }
    }

    private fun scoreLine(result: FootballMatchResult): Component = team(result.redTeam)
        .append(Component.text("  ${result.redScore}  -  ${result.blueScore}  ", NamedTextColor.WHITE)).append(team(result.blueTeam))

    private fun outcomeLine(result: FootballMatchResult): Component = when {
        result.redScore > result.blueScore -> team(result.redTeam).append(Component.text(module.getMessage("match_report_winner_suffix"), NamedTextColor.GOLD))
        result.blueScore > result.redScore -> team(result.blueTeam).append(Component.text(module.getMessage("match_report_winner_suffix"), NamedTextColor.GOLD))
        else -> noItalic(Component.text(module.getMessage("match_report_draw"), NamedTextColor.GOLD))
    }

    private fun team(team: FootballMatchTeam) = noItalic(Component.text(team.name, textColor(team.color)))
    private fun message(key: String, vararg placeholders: Pair<String, String>): Component =
        noItalic(module.getLiteralMessageComponent(key, *placeholders))
    private fun noItalic(component: Component): Component = component.decoration(TextDecoration.ITALIC, false)
    private fun textColor(color: FootballMatchColor): NamedTextColor = when (color) {
        FootballMatchColor.RED -> NamedTextColor.RED; FootballMatchColor.BLUE -> NamedTextColor.BLUE
        FootballMatchColor.YELLOW -> NamedTextColor.YELLOW; FootballMatchColor.GREEN -> NamedTextColor.GREEN
        FootballMatchColor.GOLD -> NamedTextColor.GOLD; FootballMatchColor.AQUA -> NamedTextColor.AQUA
        FootballMatchColor.LIGHT_PURPLE -> NamedTextColor.LIGHT_PURPLE; FootballMatchColor.WHITE -> NamedTextColor.WHITE
        FootballMatchColor.GRAY -> NamedTextColor.GRAY; FootballMatchColor.DARK_GRAY -> NamedTextColor.DARK_GRAY
    }
    private fun barColor(phase: FootballMatchPhase) = when (phase) {
        FootballMatchPhase.PREPARING -> BossBar.Color.BLUE
        FootballMatchPhase.COUNTDOWN, FootballMatchPhase.PAUSED -> BossBar.Color.YELLOW
        FootballMatchPhase.RUNNING -> BossBar.Color.GREEN
        FootballMatchPhase.AWAITING_DECISION -> BossBar.Color.PURPLE
    }
    companion object {
        fun formatTime(seconds: Long): String = "%02d:%02d".format(seconds.coerceAtLeast(0L) / 60L, seconds.coerceAtLeast(0L) % 60L)

        internal fun renderTemplate(
            textRenderer: TextRenderer,
            template: String,
            placeholders: Map<String, Component>,
        ): Component {
            var remaining = template
            var result = Component.empty()
            while (true) {
                val match = placeholders.keys.mapNotNull { key ->
                    remaining.indexOf("{$key}").takeIf { it >= 0 }?.let { Triple(it, key, placeholders.getValue(key)) }
                }.minByOrNull { it.first } ?: break
                result = result.append(
                    FootballFeedbackText.deserialize(textRenderer, remaining.substring(0, match.first)),
                ).append(match.third)
                remaining = remaining.substring(match.first + match.second.length + 2)
            }
            return result.append(FootballFeedbackText.deserialize(textRenderer, remaining))
                .decoration(TextDecoration.ITALIC, false)
        }
    }
}
