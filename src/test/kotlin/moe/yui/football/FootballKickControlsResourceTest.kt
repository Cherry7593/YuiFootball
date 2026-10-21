package moe.yui.football

import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FootballKickControlsResourceTest {
    private val resourceRoot = repositoryRoot().resolve("src/main/resources").toFile()
    private val footballResource = File(resourceRoot, "config.yml")

    @Test
    fun `automatic team resources expose bounded settings and complete player feedback`() {
        val config = YamlConfiguration.loadConfiguration(footballResource)
        assertEquals(3, config.getInt("match.ready-name-limit"))
        assertEquals(0.25, config.getDouble("match.ready-dead-zone"), 1.0e-9)
        assertEquals(2.0, config.getDouble("match.ready-below-ground-tolerance"), 1.0e-9)
        assertEquals(3.0, config.getDouble("match.ready-above-ground-tolerance"), 1.0e-9)
        assertEquals(60L, config.getLong("match.status-broadcast-seconds"))
        assertEquals(80, config.getInt("match.referee-broadcast-max-length"))
        assertEquals(0.9, config.getDouble("match.countdown.base-pitch"), 1.0e-9)
        assertEquals(0.2, config.getDouble("match.countdown.pitch-step"), 1.0e-9)
        val messages = YamlConfiguration.loadConfiguration(messagesResource)
        listOf(
            "match_preparing_started", "match_kickoff_confirm", "match_kickoff_empty", "match_phase_preparing",
            "match_ready_current_team", "match_ready_unassigned", "match_countdown_tick_title", "match_countdown_kickoff_title", "match_notice_own_goal_title",
            "match_status_header", "match_status_time", "match_status_footer",
            "match_report_own_goal_suffix", "match_report_other_goal_suffix", "match_report_red_outs", "match_report_blue_outs",
            "match_report_other_outs", "match_report_unknown_outs"
        ).forEach { key -> assertTrue(messages.getString("$key").orEmpty().isNotBlank(), "missing football.$key") }
        assertFalse(messages.contains("gui_red_ready_name"))
        assertFalse(messages.contains("match_report_own_goals"))
        assertFalse(messages.contains("match_report_other_goals"))
        assertFalse(messages.contains("match_report_outs"))
        assertFalse(messages.getString("match_gui_ready_empty").orEmpty().contains("准备区"))
        assertTrue(messages.getString("match_report_red_outs").orEmpty().contains("{team}"))
        assertTrue(messages.getString("match_report_blue_outs").orEmpty().contains("{team}"))
    }
    private val messagesResource = File(resourceRoot, "messages.yml")
    private val pluginResource = File(resourceRoot, "paper-plugin.yml")

    @Test
    fun `bundled football resources expose split controls rollback keys and player guidance`() {
        val config = YamlConfiguration.loadConfiguration(footballResource)
        assertEquals(3, config.getInt("field-active-area.horizontal-margin"))
        assertTrue(config.getBoolean("shoot.split-controls-enabled"))
        assertEquals(0.54, config.getDouble("shoot.pass.level-1.horizontal-impulse"), 1.0e-9)
        assertEquals(0.03, config.getDouble("shoot.pass.level-1.vertical-impulse"), 1.0e-9)
        assertEquals(0.72, config.getDouble("shoot.pass.level-2.horizontal-impulse"), 1.0e-9)
        assertEquals(0.05, config.getDouble("shoot.pass.level-2.vertical-impulse"), 1.0e-9)
        assertEquals(0.98, config.getDouble("shoot.power-shot.level-1.horizontal-impulse"), 1.0e-9)
        assertEquals(0.55, config.getDouble("shoot.power-shot.level-1.vertical-impulse"), 1.0e-9)
        assertEquals(1.10, config.getDouble("shoot.power-shot.level-2.horizontal-impulse"), 1.0e-9)
        assertEquals(0.68, config.getDouble("shoot.power-shot.level-2.vertical-impulse"), 1.0e-9)
        assertTrue(config.getBoolean("shoot.direction-dispersion.enabled"))
        assertEquals(1.00, config.getDouble("shoot.direction-dispersion.start-horizontal-speed"), 1.0e-9)
        assertEquals(1.80, config.getDouble("shoot.direction-dispersion.full-horizontal-speed"), 1.0e-9)
        assertEquals(10.0, config.getDouble("shoot.direction-dispersion.minimum-angle-degrees"), 1.0e-9)
        assertEquals(28.0, config.getDouble("shoot.direction-dispersion.maximum-angle-degrees"), 1.0e-9)
        assertEquals(2.0, config.getDouble("shoot.direction-dispersion.curve-exponent"), 1.0e-9)
        assertEquals(
            0.30,
            config.getDouble("shoot.direction-dispersion.power-shot-base-minimum-angle-degrees"),
            1.0e-9
        )
        assertEquals(
            1.00,
            config.getDouble("shoot.direction-dispersion.power-shot-base-maximum-angle-degrees"),
            1.0e-9
        )
        assertEquals(0.94, config.getDouble("ball.render.visual-scale"), 1.0e-9)
        assertEquals(1.10, config.getDouble("shoot.hitbox-width"), 1.0e-9)
        assertEquals(1.10, config.getDouble("shoot.hitbox-height"), 1.0e-9)
        assertEquals(20L, config.getLong("shoot.player-cooldown-ticks"))
        assertEquals(0L, config.getLong("shoot.global-cooldown-ticks"))
        assertEquals(40L, config.getLong("player-abilities.dash.cooldown-ticks"))
        assertEquals(0.80, config.getDouble("player-abilities.dash.horizontal-impulse"), 1.0e-9)
        assertEquals(10L, config.getLong("player-abilities.dash.minimum-release-ticks"))
        assertEquals(50L, config.getLong("player-abilities.dash.full-charge-ticks"))
        assertEquals(2.0, config.getDouble("player-abilities.dash.curve-exponent"), 1.0e-9)
        assertEquals(0.24, config.getDouble("player-abilities.dash.minimum-horizontal-impulse"), 1.0e-9)
        assertEquals(0.80, config.getDouble("player-abilities.dash.maximum-horizontal-impulse"), 1.0e-9)
        assertEquals(1.10, config.getDouble("player-abilities.dash.max-horizontal-speed"), 1.0e-9)
        assertEquals(5L, config.getLong("feedback.actionbar-period-ticks"))
        assertEquals("BRUSH", config.getString("holding.required-item"))
        assertEquals(2.0, config.getDouble("holding.range"), 1.0e-9)
        assertEquals(2.2, config.getDouble("holding.height-offset"), 1.0e-9)
        assertEquals(600L, config.getLong("test-ball.idle-timeout-ticks"))
        assertEquals(600L, config.getLong("match.default-duration-seconds"))
        assertEquals(60L, config.getLong("match.decision-seconds"))
        assertEquals(3L, config.getLong("match.countdown-seconds"))
        assertEquals(3600L, config.getLong("match.max-total-added-seconds"))
        assertTrue(config.getStringList("match.colors").containsAll(listOf("red", "blue")))

        assertEquals(0.90, config.getDouble("shoot.horizontal-impulse"), 1.0e-9)
        assertEquals(0.42, config.getDouble("shoot.vertical-impulse"), 1.0e-9)
        assertEquals(0.60, config.getDouble("shoot.pass-horizontal-multiplier"), 1.0e-9)
        assertEquals(0.45, config.getDouble("shoot.pass-vertical-multiplier"), 1.0e-9)

        val messages = YamlConfiguration.loadConfiguration(messagesResource)
        val messageUsage = messages.getString("usage").orEmpty()
        assertTrue(messageUsage.contains("testball"))
        assertTrue(messageUsage.contains("skin"))
        assertTrue(messageUsage.contains("referee"))
        val help = messages.getString("help").orEmpty()
        assertTrue(help.contains("/yf testball [玩家 ID]"))
        assertTrue(help.contains("/yf skin <玩家 ID|reset>"))
        assertTrue(help.contains("/yf referee"))
        assertFalse(help.contains("30 秒无互动"))
        assertTrue(messages.getString("temporary_ball_skin_not_found").orEmpty().contains("{player}"))
        listOf("skin_usage", "skin_lookup_failed", "skin_save_failed", "skin_set_success", "skin_reset_success")
            .forEach { key ->
                assertTrue(messages.getString("$key").orEmpty().isNotBlank(), "$key must be nonblank")
            }
        listOf("created", "replaced", "blocked", "unavailable").forEach { result ->
            assertTrue(
                messages.getString("temporary_ball_$result").orEmpty().isNotBlank(),
                "temporary_ball_$result must be nonblank"
            )
        }
        assertTrue(messages.getString("temporary_ball_created").orEmpty().contains("{seconds}"))
        assertTrue(messages.getString("temporary_ball_replaced").orEmpty().contains("{seconds}"))
        assertFalse(
            messages.getString("temporary_ball_blocked") ==
                messages.getString("temporary_ball_unavailable")
        )
        val plugin = YamlConfiguration.loadConfiguration(pluginResource)
        assertEquals("op", plugin.getString("permissions.${FootballPermissions.REFEREE}.default"))
        assertEquals("op", plugin.getString("permissions.${FootballPermissions.ADMIN}.default"))
        assertTrue(plugin.getBoolean("permissions.${FootballPermissions.ADMIN}.children.${FootballPermissions.REFEREE}"))
        assertEquals(FootballCommand.SUBCOMMANDS.toSet(), footballSubcommands(messageUsage).toSet())
        assertTrue(messages.getString("ball_holding_unavailable").orEmpty().isNotBlank())
        listOf("too_far", "occupied", "already_holding").forEach { reason ->
            assertTrue(
                messages.getString("ball_holding_$reason").orEmpty().isNotBlank(),
                "ball_holding_$reason must be nonblank"
            )
        }
        assertTrue(messages.getString("ball_kick_cooldown").orEmpty().contains("{seconds}"))
        assertTrue(messages.getString("ball_kick_too_far").orEmpty().isNotBlank())
        listOf(
            "ball_actionbar_control", "ball_actionbar_goal", "ball_actionbar_control_prefix",
            "ball_actionbar_goal_prefix", "ball_actionbar_separator",
            "ball_actionbar_dash_label", "ball_actionbar_dash_filled",
            "ball_actionbar_dash_full", "ball_actionbar_dash_empty"
        ).forEach { key ->
            assertTrue(messages.getString("$key").orEmpty().isNotBlank(), "$key must be nonblank")
        }
        assertFalse(messages.getString("ball_actionbar_control_prefix").orEmpty().contains("{player}"))
        assertFalse(messages.getString("ball_actionbar_goal_prefix").orEmpty().contains("{scorer}"))
        listOf(
            "match_tool_name", "match_tool_lore_2", "match_tool_lore_3", "match_gui_title", "match_gui_color_title", "match_dialog_duration_title",
            "match_bossbar_remaining", "match_bossbar_decision", "match_report_header", "match_report_adjustment_note",
            "match_gui_color_selected", "match_gui_color_unavailable", "match_gui_return", "match_gui_start_lore",
            "match_gui_finish_lore", "match_phase_running", "match_color_light_purple", "match_score_updated",
            "match_referee_broadcast_title", "match_referee_broadcast_subtitle", "match_referee_broadcast_chat",
            "match_referee_broadcast_dialog_title", "match_referee_broadcast_dialog_body", "match_referee_broadcast_dialog_label",
            "match_referee_broadcast_dialog_confirm", "match_referee_broadcast_invalid"
        ).forEach { key -> assertTrue(messages.getString("$key").orEmpty().isNotBlank(), "$key must be nonblank") }
        val reportTime = messages.getString("match_report_time").orEmpty()
        assertTrue(reportTime.contains("{played}"))
        assertTrue(reportTime.contains("{total}"))
        assertTrue(reportTime.contains("{added}"))
        assertTrue(messages.getString("match_report_winner_suffix").orEmpty().contains("获胜"))
        assertTrue(messages.getString("match_shift_confirm").orEmpty().contains("{action}"))
        assertTrue(messages.getString("match_color_updated").orEmpty().contains("{color}"))
        assertTrue(messages.getString("match_gui_color_title").orEmpty().contains("{side}"))
        val splitHelp = messages.getString("gui_ball_help_1").orEmpty()
        assertTrue(splitHelp.contains("刷子右键"))
        assertTrue(splitHelp.contains("左键大力抽射"))
        assertTrue(messages.getString("gui_ball_help_2").orEmpty().contains("右键原地放球"))
        assertTrue(messages.getString("gui_ball_help_legacy_2").orEmpty().contains("右键原地放球"))
        (1..3).forEach { line ->
            assertTrue(
                messages.getString("gui_ball_help_$line").orEmpty().isNotBlank(),
                "gui_ball_help_$line must be nonblank"
            )
            assertTrue(
                messages.getString("gui_ball_help_legacy_$line").orEmpty().isNotBlank(),
                "gui_ball_help_legacy_$line must be nonblank"
            )
        }
    }

    private fun footballSubcommands(usage: String): List<String> = usage
        .substringAfter("/yf <")
        .substringBefore('>')
        .split('|')

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
