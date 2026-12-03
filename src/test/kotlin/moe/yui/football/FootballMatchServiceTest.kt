package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballMatchServiceTest {
    private val field = FootballFieldId("arena")
    private var now = 1_000_000_000L
    private val locks = mutableListOf<Boolean>()
    private val countdowns = mutableListOf<Int>()
    private val statuses = mutableListOf<FootballMatchSnapshot>()
    private val service = FootballMatchService(
        FootballMatchSettings(defaultDurationSeconds = 60, minDurationSeconds = 10, countdownSeconds = 3, decisionSeconds = 60),
        { now },
        object : FootballMatchListener {
            override fun onMatchLockChanged(fieldId: FootballFieldId, generation: Long, locked: Boolean) { locks += locked }
            override fun onMatchCountdown(fieldId: FootballFieldId, generation: Long, seconds: Int) { countdowns += seconds }
            override fun onMatchStatus(snapshot: FootballMatchSnapshot) { statuses += snapshot }
        }
    )

    @Test
    fun `reversed configured duration bounds still admit the normalized default`() {
        val raw = FootballMatchSettings(minDurationSeconds = 3600, maxDurationSeconds = 60)
        val settings = raw.normalizedLimits()
        assertEquals(3600L, settings.maxDurationSeconds)
        assertEquals(3600L, settings.defaultDurationSeconds)
        assertNotNull(FootballMatchService(settings).prepare(field))
        assertEquals(FootballMatchSettings(), FootballMatchSettings().normalizedLimits())
    }

    @Test
    fun `preparing is unlimited candidates are stable and kickoff freezes nonempty rosters`() {
        val red = FootballMatchPlayer(UUID.fromString("00000000-0000-0000-0000-000000000002"), "beta")
        val redFirst = FootballMatchPlayer(UUID.fromString("00000000-0000-0000-0000-000000000001"), "Alpha")
        val blue = FootballMatchPlayer(UUID.randomUUID(), "Blue")
        val snapshot = assertNotNull(service.prepare(field, 60))
        assertEquals(FootballMatchPhase.PREPARING, snapshot.phase)
        now += 3_600_000_000_000L
        service.tick()
        assertEquals(FootballMatchPhase.PREPARING, service.snapshot(field)?.phase)
        assertTrue(service.updateCandidates(field, snapshot.generation, FootballMatchRoster(listOf(red, redFirst), listOf(blue))))
        assertEquals(listOf("Alpha", "beta"), service.snapshot(field)?.candidates?.red?.map { it.playerName })
        assertTrue(service.confirmKickoff(field, snapshot.generation, FootballMatchRoster(listOf(redFirst), listOf(blue))))
        assertEquals(FootballMatchPhase.COUNTDOWN, service.snapshot(field)?.phase)
        assertEquals(listOf(redFirst.playerId), service.snapshot(field)?.roster?.red?.map { it.playerId })
        assertFalse(service.updateCandidates(field, snapshot.generation, FootballMatchRoster()))
    }

    @Test
    fun `candidate preview and kickoff agree on duplicate and cross team players`() {
        val red = FootballMatchPlayer(UUID(0, 1), "Red")
        val blue = FootballMatchPlayer(UUID(0, 2), "Blue")
        val duplicate = FootballMatchRoster(listOf(red, red.copy(playerName = "later")), listOf(red))
        val generation = assertNotNull(service.prepare(field)).generation
        assertTrue(service.updateCandidates(field, generation, duplicate))
        assertEquals(FootballMatchRoster(listOf(red)), service.snapshot(field)?.candidates)
        assertFalse(service.confirmKickoff(field, generation, duplicate))
        val both = duplicate.copy(blue = listOf(red, blue, blue))
        assertTrue(service.updateCandidates(field, generation, both))
        val preview = service.snapshot(field)?.candidates
        assertEquals(FootballMatchRoster(listOf(red), listOf(blue)), preview)
        assertTrue(service.confirmKickoff(field, generation, both))
        assertEquals(preview, service.snapshot(field)?.roster)
    }

    @Test
    fun `preparing rejects empty kickoff and cancellation fences generation`() {
        val snapshot = assertNotNull(service.prepare(field, 60))
        assertFalse(service.confirmKickoff(field, snapshot.generation, FootballMatchRoster()))
        assertTrue(service.cancelPreparation(field, snapshot.generation))
        assertNull(service.snapshot(field))
        assertFalse(service.cancelPreparation(field, snapshot.generation))
    }

    @Test
    fun `late roster collection cannot overwrite or kick off a replacement preparation`() {
        val stale = assertNotNull(service.prepare(field)).generation
        assertTrue(service.cancelPreparation(field, stale))
        val replacement = assertNotNull(service.prepare(field)).generation
        val red = FootballMatchPlayer(UUID(0, 1), "Red")
        val blue = FootballMatchPlayer(UUID(0, 2), "Blue")
        val preview = FootballMatchRoster(listOf(red), listOf(blue))
        val oldCollection = FootballMatchRoster(listOf(blue), listOf(red))
        assertTrue(service.updateCandidates(field, replacement, preview))
        val before = service.snapshot(field)
        assertFalse(service.updateCandidates(field, stale, oldCollection))
        assertFalse(service.confirmKickoff(field, stale, oldCollection))
        assertEquals(before, service.snapshot(field))
    }

    @Test
    fun `idle and preparing menus invalidate each other even before kickoff`() {
        assertTrue(FootballMatchGuiPolicy.matchesView(0L, null, service.snapshot(field)))
        val prepared = assertNotNull(service.prepare(field))
        assertFalse(FootballMatchGuiPolicy.matchesView(0L, null, prepared))
        assertTrue(service.cancelPreparation(field, prepared.generation))
        assertFalse(FootballMatchGuiPolicy.matchesView(prepared.generation, prepared.phase, service.snapshot(field)))
    }

    @Test
    fun `countdown emits three two one once and running status once per minute`() {
        val red = FootballMatchPlayer(UUID.randomUUID(), "Red")
        val blue = FootballMatchPlayer(UUID.randomUUID(), "Blue")
        val prepared = assertNotNull(service.prepare(field, 180))
        assertTrue(service.confirmKickoff(field, prepared.generation, FootballMatchRoster(listOf(red), listOf(blue))))
        service.tick()
        now += 1_000_000_000L; service.tick()
        service.tick()
        now += 1_000_000_000L; service.tick()
        now += 1_000_000_000L; service.tick()
        assertEquals(listOf(3, 2, 1), countdowns)
        assertEquals(FootballMatchPhase.RUNNING, service.snapshot(field)?.phase)
        now += 60_000_000_000L; service.tick()
        service.tick()
        assertEquals(1, statuses.size)
        now += 125_000_000_000L; service.tick()
        assertEquals(2, statuses.size, "lag crossing multiple boundaries emits at most one new summary")
    }

    @Test
    fun `frozen roster classifies normal own other goals and team outs without changing goal side`() {
        val red = FootballMatchPlayer(UUID.randomUUID(), "Red")
        val blue = FootballMatchPlayer(UUID.randomUUID(), "Blue")
        val other = FootballMatchPlayer(UUID.randomUUID(), "Other")
        val prepared = assertNotNull(service.prepare(field, 60))
        assertTrue(service.confirmKickoff(field, prepared.generation, FootballMatchRoster(listOf(red), listOf(blue))))
        now += 3_000_000_000L
        service.tick()
        assertTrue(service.recordGoal(field, prepared.generation, 1, FootballScoringSide.RED, FootballController(red.playerId, red.playerName, FootballTouchKind.SHOT)))
        assertTrue(service.recordGoal(field, prepared.generation, 2, FootballScoringSide.RED, FootballController(blue.playerId, blue.playerName, FootballTouchKind.SHOT)))
        assertTrue(service.recordGoal(field, prepared.generation, 3, FootballScoringSide.BLUE, FootballController(other.playerId, other.playerName, FootballTouchKind.SHOT)))
        service.recordOut(field, prepared.generation, FootballController(red.playerId, red.playerName, FootballTouchKind.BODY))
        service.recordOut(field, prepared.generation, FootballController(other.playerId, other.playerName, FootballTouchKind.BODY))
        val snapshot = assertNotNull(service.snapshot(field))
        assertEquals(2, snapshot.redScore)
        assertEquals(1, snapshot.blueScore)
        assertEquals("Red", snapshot.stats.redGoals.single().playerName)
        assertEquals("Blue", snapshot.stats.ownGoals.single().playerName)
        val redGoalLines = FootballMatchReportRules.goalLines(FootballMatchSide.RED, snapshot.stats, snapshot.roster)
        assertEquals(listOf("Blue", "Red"), redGoalLines.map { it.player.playerName })
        assertEquals(listOf(true, false), redGoalLines.map { it.ownGoal })
        val blueGoalLines = FootballMatchReportRules.goalLines(FootballMatchSide.BLUE, snapshot.stats, snapshot.roster)
        assertEquals(listOf("Other"), blueGoalLines.map { it.player.playerName })
        assertEquals(listOf(true), blueGoalLines.map { it.otherPlayer })
        assertEquals("Other", snapshot.stats.blueOtherGoals.single().playerName)
        assertTrue(snapshot.stats.redOtherGoals.isEmpty())
        assertEquals("Red", snapshot.stats.redOuts.single().playerName)
        assertEquals("Other", snapshot.stats.otherOuts.single().playerName)
    }

    @Test
    fun `countdown running pause added time and decision use monotonic deadlines`() {
        assertNotNull(service.start(field, 60))
        assertNull(service.start(field, 60))
        assertEquals(FootballMatchPhase.COUNTDOWN, service.snapshot(field)?.phase)
        assertEquals(listOf(true), locks)

        now += 3_000_000_000L
        service.tick()
        assertEquals(FootballMatchPhase.RUNNING, service.snapshot(field)?.phase)
        assertEquals(listOf(true, false), locks)

        now += 10_000_000_000L
        assertEquals(50_000L, service.snapshot(field)?.remainingMillis)
        assertTrue(service.pause(field))
        now += 30_000_000_000L
        assertEquals(50_000L, service.snapshot(field)?.remainingMillis)
        assertTrue(service.addTime(field, 60))
        assertEquals(110_000L, service.snapshot(field)?.remainingMillis)
        assertTrue(service.resume(field))

        now += 110_000_000_000L
        service.tick()
        assertEquals(FootballMatchPhase.AWAITING_DECISION, service.snapshot(field)?.phase)
        assertEquals(60_000L, service.snapshot(field)?.decisionRemainingMillis)
        assertTrue(service.addTime(field, 60))
        assertEquals(FootballMatchPhase.RUNNING, service.snapshot(field)?.phase)
        assertEquals(60_000L, service.snapshot(field)?.remainingMillis)
    }

    @Test
    fun `goals score once only while running and manual score does not change player goals`() {
        service.start(field, 60)
        val generation = assertNotNull(service.generation(field))
        assertFalse(service.recordGoal(field, generation, 1L, FootballScoringSide.RED, null))
        now += 3_000_000_000L
        service.tick()
        val scorer = FootballController(UUID.randomUUID(), "Cherry", FootballTouchKind.SHOT)
        assertTrue(service.recordGoal(field, generation, 1L, FootballScoringSide.RED, scorer))
        assertFalse(service.recordGoal(field, generation, 1L, FootballScoringSide.RED, scorer))
        assertTrue(service.adjustScore(field, FootballMatchSide.RED, 1, UUID.randomUUID(), "Ref"))
        val snapshot = assertNotNull(service.snapshot(field))
        assertEquals(2, snapshot.redScore)
        assertEquals(1, snapshot.stats.redGoals.single().count)
        assertEquals(1, snapshot.stats.adjustments.size)
        assertFalse(service.adjustScore(field, FootballMatchSide.BLUE, -1, UUID.randomUUID(), "Ref"))
    }

    @Test
    fun `formal outs aggregate by uuid and result ordering is stable`() {
        service.start(field, 60)
        val generation = assertNotNull(service.generation(field))
        now += 3_000_000_000L
        service.tick()
        val alpha = FootballController(UUID.fromString("00000000-0000-0000-0000-000000000002"), "Alpha", FootballTouchKind.BODY)
        val beta = FootballController(UUID.fromString("00000000-0000-0000-0000-000000000001"), "Beta", FootballTouchKind.SHOT)
        service.recordOut(field, generation, beta)
        service.recordOut(field, generation, alpha)
        service.recordOut(field, generation, alpha.copy(playerName = "AlphaNew"))
        service.recordOut(field, generation, null)
        val result = assertNotNull(service.finish(field))
        assertEquals(listOf("AlphaNew", "Beta"), result.stats.outs.map { it.playerName })
        assertEquals(listOf(2, 1), result.stats.outs.map { it.count })
        assertEquals(1, result.stats.unknownOuts)
        assertEquals(result, service.lastResult(field))
    }

    @Test
    fun `decision timeout finalizes draw and stale tick cannot finish next match`() {
        service.start(field, 10)
        now += 3_000_000_000L
        service.tick()
        now += 10_000_000_000L
        service.tick()
        val oldGeneration = service.generation(field)
        now += 60_000_000_000L
        service.tick()
        assertNull(service.snapshot(field))
        assertEquals(0, service.lastResult(field)?.redScore)
        assertNotNull(service.start(field, 10))
        assertTrue(service.generation(field) != oldGeneration)
        service.tick(now - 1L)
        assertEquals(FootballMatchPhase.COUNTDOWN, service.snapshot(field)?.phase)
    }

    @Test
    fun `team validation and colors preserve distinct sides`() {
        service.start(field, 60)
        assertFalse(service.updateTeam(field, FootballMatchSide.RED, "\n", null))
        assertFalse(service.updateTeam(field, FootballMatchSide.RED, null, FootballMatchColor.BLUE))
        assertTrue(service.updateTeam(field, FootballMatchSide.RED, "樱花社", FootballMatchColor.LIGHT_PURPLE))
        assertEquals("樱花社", service.snapshot(field)?.redTeam?.name)
        assertEquals(FootballMatchSide.BLUE, FootballMatchSide.fromScoringSide(FootballScoringSide.BLUE))
    }

    @Test
    fun `start rejects invalid names and colors outside configured palette`() {
        val restricted = FootballMatchService(
            FootballMatchSettings(defaultDurationSeconds = 60, minDurationSeconds = 10, colors = listOf(FootballMatchColor.RED, FootballMatchColor.BLUE)),
            { now }
        )
        assertNull(restricted.start(field, 60, FootballMatchTeam("\n", FootballMatchColor.RED), FootballMatchTeam("蓝队", FootballMatchColor.BLUE)))
        assertNull(restricted.start(field, 60, FootballMatchTeam("红队", FootballMatchColor.GREEN), FootballMatchTeam("蓝队", FootballMatchColor.BLUE)))
        assertNull(restricted.start(field, 60, FootballMatchTeam("红队", FootballMatchColor.RED), FootballMatchTeam("蓝队", FootballMatchColor.RED)))
    }

    @Test
    fun `clearing and restarting fences stale goal and out callbacks`() {
        service.start(field, 60)
        val oldGeneration = assertNotNull(service.generation(field))
        service.clear(field)
        assertNotNull(service.start(field, 60))
        val newGeneration = assertNotNull(service.generation(field))
        now += 3_000_000_000L
        service.tick()

        assertFalse(service.recordGoal(field, oldGeneration, 77L, FootballScoringSide.RED, null))
        assertFalse(service.recordOut(field, oldGeneration, null))
        assertTrue(service.recordGoal(field, newGeneration, 77L, FootballScoringSide.RED, null))
        assertEquals(1, service.snapshot(field)?.redScore)
        assertEquals(0, service.snapshot(field)?.stats?.unknownOuts)
    }

    @Test
    fun `fields and last results stay isolated and next start replaces only its result`() {
        val other = FootballFieldId("other")
        service.start(field, 60)
        service.start(other, 60)
        val firstResult = assertNotNull(service.finish(field))
        assertNotNull(service.snapshot(other))
        assertEquals(firstResult, service.lastResult(field))

        assertNotNull(service.start(field, 60))
        assertNull(service.lastResult(field))
        assertNotNull(service.snapshot(other))
    }

    @Test
    fun `dash roster color is selected from current field instead of another active match`() {
        val otherField = FootballFieldId("other")
        val player = FootballMatchPlayer(UUID.randomUUID(), "Runner")
        val teammate = FootballMatchPlayer(UUID.randomUUID(), "Mate")
        val first = assertNotNull(service.prepare(field, 60))
        assertTrue(service.confirmKickoff(field, first.generation, FootballMatchRoster(red = listOf(player), blue = listOf(teammate))))
        val second = assertNotNull(service.prepare(otherField, 60))
        assertTrue(service.confirmKickoff(otherField, second.generation, FootballMatchRoster(red = listOf(teammate), blue = listOf(player))))

        val snapshots = service.snapshots()
        assertEquals(org.bukkit.Color.fromRGB(255, 85, 85), FootballMatchRosterColorRules.color(snapshots, field, player.playerId))
        assertEquals(org.bukkit.Color.fromRGB(85, 85, 255), FootballMatchRosterColorRules.color(snapshots, otherField, player.playerId))
        assertEquals(org.bukkit.Color.WHITE, FootballMatchRosterColorRules.color(snapshots, null, player.playerId))
    }

    @Test
    fun `result records actual played time and scheduled total including added time`() {
        service.start(field, 60)
        now += 3_000_000_000L
        service.tick()
        now += 10_000_000_000L
        val early = assertNotNull(service.finish(field))
        assertEquals(10L, early.playedSeconds)
        assertEquals(60L, early.scheduledTotalSeconds)

        service.start(field, 60)
        now += 3_000_000_000L
        service.tick()
        assertTrue(service.addTime(field, 60))
        now += 120_000_000_000L
        service.tick()
        now += 60_000_000_000L
        service.tick()
        val completed = assertNotNull(service.lastResult(field))
        assertEquals(120L, completed.playedSeconds)
        assertEquals(120L, completed.scheduledTotalSeconds)
        assertEquals(60L, completed.addedSeconds)
    }

    @Test
    fun `match menu ignores empty and decorative slots and does not reinterpret stale phase controls`() {
        assertTrue(FootballMatchGui.SLOT_FINISH in FootballMatchGui.MAIN_BORDER_SLOTS)
        assertFalse(FootballMatchGuiPolicy.isControl(FootballMatchGuiPolicy.BORDER))
        assertFalse(FootballMatchGuiPolicy.isControl(null))
        assertTrue(FootballMatchGuiPolicy.isControl(org.bukkit.Material.TNT))
        val first = assertNotNull(service.start(field, 60))
        assertTrue(FootballMatchGuiPolicy.matchesView(first.generation, first.phase, first))
        now += 3_000_000_000L
        service.tick()
        val running = assertNotNull(service.snapshot(field))
        assertTrue(service.pause(field))
        assertFalse(FootballMatchGuiPolicy.matchesView(running.generation, running.phase, service.snapshot(field)))
        service.clear(field)
        assertFalse(FootballMatchGuiPolicy.matchesView(first.generation, first.phase, service.start(field, 60)))
    }

    @Test
    fun `opening either color selector is not overwritten by main gui refresh`() {
        assertFalse(FootballMatchGuiPolicy.refreshMainAfter(FootballMatchGui.SLOT_RED_COLOR))
        assertFalse(FootballMatchGuiPolicy.refreshMainAfter(FootballMatchGui.SLOT_BLUE_COLOR))
        assertTrue(FootballMatchGuiPolicy.refreshMainAfter(FootballMatchGui.SLOT_PAUSE))
        assertEquals(FootballMatchGui.COLOR_SLOTS.size, FootballMatchGui.COLOR_SLOTS.distinct().size)
        assertFalse(FootballMatchGui.SLOT_COLOR_RETURN in FootballMatchGui.COLOR_SLOTS)
        assertFalse(FootballMatchGui.SLOT_COLOR_CLOSE in FootballMatchGui.COLOR_SLOTS)
        assertTrue((0..8).all { it in FootballMatchGui.MAIN_BORDER_SLOTS })
        assertTrue((45..53).all { it in FootballMatchGui.MAIN_BORDER_SLOTS })
        assertTrue(listOf(13, 21, 23, 31, 41, 43).all { it in FootballMatchGui.MAIN_BORDER_SLOTS })
        assertTrue((0..8).all { it in FootballMatchGui.COLOR_BORDER_SLOTS })
        assertTrue((18..26).all { it in FootballMatchGui.COLOR_BORDER_SLOTS })
    }

    @Test
    fun `referee field actions provide title subtitle and chat messages`() {
        val messages = YamlConfiguration.loadConfiguration(
            repositoryRoot().resolve("src/main/resources/messages.yml").toFile()
        )
        val keys = listOf("started", "paused", "resumed", "added", "score", "reset")
        keys.forEach { action ->
            assertTrue(messages.isString("match_notice_${action}_title"), "missing $action title")
            assertTrue(messages.isString("match_notice_${action}_subtitle"), "missing $action subtitle")
        }
        listOf("match_started", "match_paused", "match_resumed", "match_added", "match_score_updated", "match_ball_reset").forEach { key ->
            assertTrue(messages.isString("$key"), "missing $key chat message")
        }
    }

    @Test
    fun `referee permission exposes only the match tool while admin retains every command`() {
        assertTrue(FootballCommandPermissionPolicy.allows("referee", admin = false, referee = true))
        assertFalse(FootballCommandPermissionPolicy.allows("reload", admin = false, referee = true))
        assertFalse(FootballCommandPermissionPolicy.allows("referee", admin = false, referee = false))
        assertTrue(FootballCommandPermissionPolicy.allows("referee", admin = true, referee = false))
        assertEquals(listOf("referee"), FootballCommandPermissionPolicy.subcommands(admin = false, referee = true))
        assertEquals(emptyList(), FootballCommandPermissionPolicy.subcommands(admin = false, referee = false))
        assertEquals(FootballCommand.SUBCOMMANDS, FootballCommandPermissionPolicy.subcommands(admin = true, referee = false))
    }

    @Test
    fun `dynamic team names remain literal in formatted match notices`() {
        val rendered = FootballMatchPresentation.renderTemplate(
            TextRenderer(),
            "§6比赛开始：§f{team}",
            mapOf("team" to Component.text("&c樱花§l队"))
        )
        assertEquals("比赛开始：&c樱花§l队", PlainTextComponentSerializer.plainText().serialize(rendered))
    }

    @Test
    fun `referee broadcast accepts one line and rejects blank multiline control and oversized text`() {
        assertEquals("全员回到中圈", FootballRefereeBroadcastRules.normalize("  全员回到中圈  ", 80))
        assertNull(FootballRefereeBroadcastRules.normalize("   ", 80))
        assertNull(FootballRefereeBroadcastRules.normalize("第一行\n第二行", 80))
        assertNull(FootballRefereeBroadcastRules.normalize("提醒\u0007", 80))
        assertNull(FootballRefereeBroadcastRules.normalize("a".repeat(81), 80))
    }

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
