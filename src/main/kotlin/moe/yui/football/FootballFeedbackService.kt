package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.SoundCategory
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor

internal object FootballFeedbackText {
    fun deserialize(textRenderer: TextRenderer, message: String): Component =
        textRenderer.configured(message).decoration(TextDecoration.ITALIC, false)
}

internal data class FootballGoalFeedbackKeys(val title: String, val subtitle: String)

internal object FootballGoalFeedbackPolicy {
    fun keys(side: FootballScoringSide, ownGoal: Boolean): FootballGoalFeedbackKeys = when {
        ownGoal -> FootballGoalFeedbackKeys("match_notice_own_goal_title", "match_notice_own_goal_subtitle")
        side == FootballScoringSide.RED -> FootballGoalFeedbackKeys("ball_goal_title_red", "ball_goal_subtitle")
        else -> FootballGoalFeedbackKeys("ball_goal_title_blue", "ball_goal_subtitle")
    }
}

internal object FootballOutFeedbackPolicy {
    fun playerColor(snapshot: FootballMatchSnapshot?, playerId: UUID?): NamedTextColor? {
        if (playerId == null) return null
        return when (snapshot?.roster?.sideOf(playerId)) {
            FootballMatchSide.RED -> snapshot.redTeam.color.namedTextColor()
            FootballMatchSide.BLUE -> snapshot.blueTeam.color.namedTextColor()
            null -> null
        }
    }

    fun coloredPlayerName(playerName: String, color: NamedTextColor?): String =
        color?.let { "§${legacyCode(it)}$playerName" } ?: playerName

    private fun legacyCode(color: NamedTextColor): Char = when (color) {
        NamedTextColor.DARK_GRAY -> '8'
        NamedTextColor.GRAY -> '7'
        NamedTextColor.WHITE -> 'f'
        NamedTextColor.RED -> 'c'
        NamedTextColor.GOLD -> '6'
        NamedTextColor.YELLOW -> 'e'
        NamedTextColor.GREEN -> 'a'
        NamedTextColor.AQUA -> 'b'
        NamedTextColor.BLUE -> '9'
        NamedTextColor.LIGHT_PURPLE -> 'd'
        else -> 'f'
    }

    private fun FootballMatchColor.namedTextColor(): NamedTextColor = when (this) {
        FootballMatchColor.RED -> NamedTextColor.RED
        FootballMatchColor.BLUE -> NamedTextColor.BLUE
        FootballMatchColor.YELLOW -> NamedTextColor.YELLOW
        FootballMatchColor.GREEN -> NamedTextColor.GREEN
        FootballMatchColor.GOLD -> NamedTextColor.GOLD
        FootballMatchColor.AQUA -> NamedTextColor.AQUA
        FootballMatchColor.LIGHT_PURPLE -> NamedTextColor.LIGHT_PURPLE
        FootballMatchColor.WHITE -> NamedTextColor.WHITE
        FootballMatchColor.GRAY -> NamedTextColor.GRAY
        FootballMatchColor.DARK_GRAY -> NamedTextColor.DARK_GRAY
    }
}


internal data class FootballActionBarView(
    val primary: Component,
    val secondary: Component? = null
)

internal object FootballActionBarComposer {
    const val BAR_WIDTH = 10

    fun compose(view: FootballActionBarView, separator: Component): Component =
        view.secondary?.let { view.primary.append(separator).append(it) } ?: view.primary

    fun dashBar(
        progress: Double,
        filled: Component,
        full: Component,
        empty: Component
    ): Component {
        val bounded = progress.takeIf(Double::isFinite)?.coerceIn(0.0, 1.0) ?: 0.0
        val filledCount = floor(bounded * BAR_WIDTH + 1.0e-9).toInt().coerceIn(0, BAR_WIDTH)
        val filledCell = if (filledCount == BAR_WIDTH) full else filled
        return Component.empty()
            .append(repeat(filledCell, filledCount))
            .append(repeat(empty, BAR_WIDTH - filledCount))
            .decoration(TextDecoration.ITALIC, false)
    }

    private fun repeat(component: Component, count: Int): Component {
        var result = Component.empty()
        repeat(count) { result = result.append(component) }
        return result
    }
}

internal data class FootballActionBarTransient(
    val epoch: Long,
    val expiresAtMillis: Long,
    val component: Component
)

internal class FootballActionBarTransientStore {
    private val entries = ConcurrentHashMap<UUID, FootballActionBarTransient>()

    fun put(playerId: UUID, transient: FootballActionBarTransient) {
        entries[playerId] = transient
    }

    fun current(playerId: UUID, epoch: Long, nowMillis: Long): Component? {
        val entry = entries[playerId] ?: return null
        if (entry.epoch != epoch || nowMillis >= entry.expiresAtMillis) {
            entries.remove(playerId, entry)
            return null
        }
        return entry.component
    }

    fun remove(playerId: UUID) {
        entries.remove(playerId)
    }

    fun clear() {
        entries.clear()
    }

    fun size(): Int = entries.size
}

internal class FootballFeedbackService(
    private val module: FootballModule
) {
    companion object {
        private const val TRANSIENT_TICKS = 30L
    }

    private var task: ScheduledTask? = null
    @Volatile private var running = false
    @Volatile private var settings = FootballFeedbackSettings()
    private val epochs = AtomicLong()
    private val transients = FootballActionBarTransientStore()

    @Synchronized
    fun start(settings: FootballFeedbackSettings) {
        val nextEpoch = epochs.get() + 1L
        val nextTask = if (settings.actionBarEnabled) {
            // Schedule before publishing the new epoch. A rejected schedule therefore leaves the
            // previous feedback runtime intact instead of producing running=true without a task.
            module.runGlobalTimer(settings.actionBarPeriodTicks, settings.actionBarPeriodTicks) {
                broadcastStatus(nextEpoch)
            }
        } else null
        val previousTask = task
        running = false
        epochs.set(nextEpoch)
        transients.clear()
        this.settings = settings
        task = nextTask
        running = true
        runCatching { previousTask?.cancel() }.onFailure {
            module.warnBall("Failed to cancel the previous football feedback task")
        }
    }

    @Synchronized
    fun stop() {
        running = false
        epochs.incrementAndGet()
        transients.clear()
        val previousTask = task
        task = null
        runCatching { previousTask?.cancel() }.onFailure {
            module.warnBall("Failed to cancel the football feedback task")
        }
    }

    fun submitTransient(
        playerId: UUID,
        key: String,
        vararg replacements: Pair<String, String>
    ) = submitTransient(
        playerId,
        module.getLiteralMessageComponent(key, *replacements)
    )

    fun submitTransient(playerId: UUID, component: Component) {
        val epoch = epochs.get()
        if (!accepts(epoch) || !settings.actionBarEnabled) return
        val nowMillis = monotonicMillis()
        transients.put(
            playerId,
            FootballActionBarTransient(
                epoch,
                nowMillis + TRANSIENT_TICKS * 50L,
                component.decoration(TextDecoration.ITALIC, false)
            )
        )
    }

    fun removePlayer(playerId: UUID) {
        transients.remove(playerId)
    }

    fun announceRecovery(
        field: FootballField,
        reason: FootballRecoveryReason,
        controller: FootballController?,
        guard: () -> Boolean = { true }
    ) {
        val epoch = epochs.get()
        if (!accepts(epoch) || !guard()) return
        val lastTouch = controller?.playerName
        val playerColor = FootballOutFeedbackPolicy.playerColor(
            module.matches().snapshot(field.id),
            controller?.playerId
        )
        val lastTouchComponent = lastTouch?.let(Component::text)
            ?: module.getLiteralMessageComponent("ball_scorer_unknown")
        val coloredLastTouch = lastTouchComponent.color(playerColor)
        val title = module.getLiteralMessageComponent("ball_out_title")
        val subtitle = module.getMessageComponent(
            "ball_out_subtitle",
            "player" to TextReplacement.ComponentValue(coloredLastTouch),
        )
        val titleTimes = Title.Times.times(
            Duration.ofMillis(settings.titleFadeInTicks * 50L),
            Duration.ofMillis(settings.titleStayTicks * 50L),
            Duration.ofMillis(settings.titleFadeOutTicks * 50L)
        )
        module.runFootballGlobal {
            if (!accepts(epoch) || !guard()) return@runFootballGlobal
            module.onlinePlayerIds().forEach { playerId ->
                module.runPlayerIfOnline(playerId) { player ->
                    if (!accepts(epoch) || !guard()) return@runPlayerIfOnline
                    if (FootballFeedbackScope.receivesRecovery(
                            field, FootballLocation.from(player.location), player.uniqueId, reason, controller
                        )
                    ) {
                        submitTransient(player.uniqueId, reason.messageKey)
                        if (reason.showsTitle) {
                            player.showTitle(Title.title(title, subtitle, titleTimes))
                            player.sendMessage(module.getMessageComponent(
                                "ball_out_chat", "player" to TextReplacement.ComponentValue(lastTouchComponent)
                            ))
                        }
                    }
                }
            }
        }
    }

    fun announceGoal(
        field: FootballField,
        goal: FootballGoalLock,
        location: Location,
        settings: FootballFeedbackSettings,
        ownGoal: Boolean = false,
        guard: () -> Boolean = { true }
    ) {
        val epoch = epochs.get()
        if (!accepts(epoch) || !guard()) return
        spawnParticles(location, settings)
        val side = sideTextComponent(goal.scoringSide)
        val scorerName = goal.scorer?.playerName
        val scorer = scorerName?.let(Component::text) ?: module.getLiteralMessageComponent("ball_scorer_unknown")
        val keys = FootballGoalFeedbackPolicy.keys(goal.scoringSide, ownGoal)
        val title = module.getLiteralMessageComponent(keys.title)
        val subtitle = module.getMessageComponent(
            keys.subtitle,
            "scorer" to TextReplacement.ComponentValue(scorer),
            "player" to TextReplacement.ComponentValue(scorer),
        )
        val times = Title.Times.times(
            Duration.ofMillis(settings.titleFadeInTicks * 50L),
            Duration.ofMillis(settings.titleStayTicks * 50L),
            Duration.ofMillis(settings.titleFadeOutTicks * 50L)
        )
        module.runFootballGlobal {
            if (!accepts(epoch) || !guard()) return@runFootballGlobal
            module.onlinePlayerIds().forEach { playerId ->
                module.runPlayerIfOnline(playerId) { player ->
                    if (!accepts(epoch) || !guard()) return@runPlayerIfOnline
                    if (!FootballFeedbackScope.contains(field, FootballLocation.from(player.location))) return@runPlayerIfOnline
                    player.showTitle(Title.title(title, subtitle, times))
                    player.sendMessage(module.getMessageComponent(
                        "ball_goal_chat",
                        "side" to TextReplacement.ComponentValue(side),
                        "scorer" to TextReplacement.ComponentValue(scorer),
                    ))
                    if (ownGoal) player.sendMessage(module.getMessageComponent(
                        "match_own_goal",
                        "player" to TextReplacement.ComponentValue(scorer),
                    ))
                    resolveSound(settings.goalSound)?.let {
                        player.playSound(player.location, it, SoundCategory.PLAYERS, settings.goalSoundVolume, settings.goalSoundPitch)
                    }
                }
            }
        }
    }

    private fun broadcastStatus(epoch: Long) {
        if (!accepts(epoch)) return
        val views = module.ballFeedbackViews().filter { it.field.enabled && it.status == FootballBallStatus.SPAWNED }
        module.onlinePlayerIds().forEach { playerId ->
            module.runPlayerIfOnline(playerId) { player ->
                if (!accepts(epoch)) return@runPlayerIfOnline
                val point = FootballLocation.from(player.location)
                val view = views.firstOrNull { FootballFeedbackScope.contains(it.field, point) }
                val dash = module.dashProgress(player, monotonicMillis())
                val nowMillis = monotonicMillis()
                val transient = transients.current(player.uniqueId, epoch, nowMillis)
                if (view == null && dash == null && transient == null) return@runPlayerIfOnline
                val primary = view?.goal?.let { goal ->
                    module.getMessageComponent(
                        "ball_actionbar_goal_prefix",
                        "side" to TextReplacement.ComponentValue(sideTextComponent(goal.scoringSide)),
                    ).append(
                        Component.text(
                            goal.scorer?.playerName ?: module.getMessage("ball_scorer_unknown"),
                            NamedTextColor.WHITE
                        ).decoration(TextDecoration.ITALIC, false)
                    )
                } ?: module.getLiteralMessageComponent("ball_actionbar_control_prefix").append(
                    Component.text(
                        view?.controller?.playerName ?: module.getMessage("ball_controller_none"),
                        NamedTextColor.WHITE
                    ).decoration(TextDecoration.ITALIC, false)
                )
                val secondary = transient ?: dash?.let(::dashComponent)
                player.sendActionBar(
                    FootballActionBarComposer.compose(
                        FootballActionBarView(primary, secondary),
                        module.getLiteralMessageComponent("ball_actionbar_separator")
                    )
                )
            }
        }
    }

    private fun dashComponent(progress: FootballDashProgressView): Component =
        module.getLiteralMessageComponent("ball_actionbar_dash_label").append(
            FootballActionBarComposer.dashBar(
                progress.progress,
                module.getLiteralMessageComponent("ball_actionbar_dash_filled"),
                module.getLiteralMessageComponent("ball_actionbar_dash_full"),
                module.getLiteralMessageComponent("ball_actionbar_dash_empty")
            )
        )

    private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L

    private fun sideTextComponent(side: FootballScoringSide): Component =
        module.getLiteralMessageComponent(if (side == FootballScoringSide.RED) "ball_side_red" else "ball_side_blue")

    private fun accepts(epoch: Long): Boolean = running && epochs.get() == epoch

    private fun spawnParticles(location: Location, settings: FootballFeedbackSettings) {
        if (settings.goalParticleCount <= 0) return
        val particle = runCatching { Particle.valueOf(settings.goalParticle.uppercase()) }.getOrNull() ?: return
        runCatching {
            location.world.spawnParticle(particle, location, settings.goalParticleCount, 0.6, 0.6, 0.6, 0.04)
        }
    }

    private fun resolveSound(raw: String): Sound? {
        val key = NamespacedKey.fromString(raw.lowercase())
        return key?.let(Registry.SOUNDS::get) ?: runCatching { Sound.valueOf(raw.uppercase()) }.getOrNull()
    }
}
