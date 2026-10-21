package moe.yui.football

import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballBallRecoveryGoalTest {
    private val field = FootballField(
        FootballFieldId("test"), true,
        FootballCuboid("world", -5, 0, -5, 15, 6, 15),
        FootballCuboid("world", 0, 0, 0, 10, 5, 10),
        FootballCuboid("world", -2, 0, 4, -1, 3, 6),
        FootballCuboid("world", 11, 0, 4, 12, 3, 6),
        FootballLocation("world", 5.0, 1.4, 5.0)
    )

    @Test fun `goal uses center entry and swept segment but not radius-only touch`() {
        assertEquals(
            FootballScoringSide.BLUE,
            FootballGoalDetector.detect(
                field,
                FootballLocation("world", 1.0, 1.4, 5.0),
                FootballLocation("world", -1.5, 1.4, 5.0)
            )
        )
        assertEquals(
            FootballScoringSide.RED,
            FootballGoalDetector.detect(
                field,
                FootballLocation("world", 9.0, 1.4, 5.0),
                FootballLocation("world", 13.0, 1.4, 5.0)
            )
        )
        assertNull(
            FootballGoalDetector.detect(
                field,
                FootballLocation("world", -0.5, 4.5, 5.0),
                FootballLocation("world", -0.5, 4.5, 5.0)
            )
        )
        assertNull(
            FootballGoalDetector.detect(
                field,
                FootballLocation("world", -0.5, 1.4, 3.7),
                FootballLocation("world", -0.5, 1.4, 3.7)
            )
        )
    }

    @Test fun `goal detection has no travel direction requirement`() {
        assertEquals(
            FootballScoringSide.BLUE,
            FootballGoalDetector.detect(
                field,
                FootballLocation("world", -2.5, 1.4, 5.0),
                FootballLocation("world", -1.5, 1.4, 5.0)
            )
        )
    }

    @Test fun `formal out requires whole horizontal sphere outside play and no goal`() {
        assertFalse(FootballRecoveryPolicy.isOutOfPlay(field, FootballLocation("world", -0.3, 1.4, 2.0), 0.4))
        assertTrue(FootballRecoveryPolicy.isOutOfPlay(field, FootballLocation("world", -0.5, 1.4, 2.0), 0.4))
        val activeMargin = FootballLocation("world", -2.0, 1.4, 2.0)
        assertTrue(FootballActiveAreaPolicy.contains(field, activeMargin))
        assertTrue(FootballRecoveryPolicy.isOutOfPlay(field, activeMargin, 0.4))
        assertFalse(FootballRecoveryPolicy.isOutOfPlay(field, FootballLocation("world", -1.5, 1.4, 5.0), 0.4))
        assertFalse(FootballRecoveryPolicy.isOutOfPlay(field, FootballLocation("world", -1.5, 4.5, 5.0), 0.4))
        assertEquals(60, FootballRecoveryPolicy.nextOutOfPlayTicks(59, true))
        assertEquals(0, FootballRecoveryPolicy.nextOutOfPlayTicks(59, false))
        assertTrue(FootballRecoveryPolicy.shouldContinueTick(sleeping = true, outOfPlayGrace = true))
        assertFalse(FootballRecoveryPolicy.shouldContinueTick(sleeping = true, outOfPlayGrace = false))
        assertTrue(FootballRecoveryReason.OUT_OF_PLAY.showsTitle)
        assertFalse(FootballRecoveryReason.STILL.showsTitle)
        assertEquals(FootballRecoveryDecision.NONE, FootballRecoveryPolicy.decision(60, 100, 60, 60))
        assertEquals(FootballRecoveryDecision.FORMAL_OUT, FootballRecoveryPolicy.decision(100, 100, 100, 60))
        assertEquals(FootballRecoveryDecision.TOTAL_AREA_SAFETY, FootballRecoveryPolicy.decision(0, 60, 60, 60))
    }

    @Test fun `fast goal segment remains detectable when endpoint is already out`() {
        val previous = FootballLocation("world", 9.0, 1.4, 5.0)
        val current = FootballLocation("world", 15.0, 1.4, 5.0)
        assertEquals(FootballScoringSide.RED, FootballGoalDetector.detect(field, previous, current))
        assertTrue(FootballRecoveryPolicy.isOutOfPlay(field, current, 0.4))
    }

    @Test fun `segmented goal detection follows accepted path instead of endpoint chord`() {
        val start = FootballLocation("world", 9.0, 1.4, 5.0)
        val aboveGoal = FootballLocation("world", 10.0, 1.4, 8.0)
        val pastGoal = FootballLocation("world", 14.0, 1.4, 8.0)
        val end = FootballLocation("world", 14.0, 1.4, 5.0)
        val segments = listOf(
            FootballMotionSegment(start, aboveGoal, 0.0, 0.25),
            FootballMotionSegment(aboveGoal, pastGoal, 0.25, 0.75),
            FootballMotionSegment(pastGoal, end, 0.75, 1.0)
        )

        assertEquals(FootballScoringSide.RED, FootballGoalDetector.detect(field, start, end))
        assertNull(FootballGoalDetector.detect(field, segments))
    }

    @Test fun `segmented goal detection keeps intermediate crossings and path order`() {
        val start = FootballLocation("world", 9.0, 1.4, 5.0)
        val throughBlueGoal = FootballLocation("world", 14.0, 1.4, 5.0)
        val end = FootballLocation("world", 9.0, 1.4, 8.0)
        assertEquals(
            FootballScoringSide.RED,
            FootballGoalDetector.detect(
                field,
                listOf(
                    FootballMotionSegment(start, throughBlueGoal, 0.0, 0.5),
                    FootballMotionSegment(throughBlueGoal, end, 0.5, 1.0)
                )
            )
        )

        assertEquals(
            FootballScoringSide.RED,
            FootballGoalDetector.detect(
                field,
                listOf(FootballMotionSegment(
                    FootballLocation("world", 14.0, 1.4, 5.0),
                    FootballLocation("world", -4.0, 1.4, 5.0),
                    0.0,
                    1.0
                ))
            )
        )
    }

    @Test fun `goal entry preserves first crossing position and clips later travel`() {
        val start = FootballLocation("world", 9.0, 1.4, 5.0)
        val outside = FootballLocation("world", 15.0, 1.4, 5.0)
        val later = FootballLocation("world", 15.0, 1.4, 8.0)
        val segments = listOf(
            FootballMotionSegment(start, outside, 0.2, 0.8),
            FootballMotionSegment(outside, later, 0.8, 1.0)
        )

        val entry = requireNotNull(FootballGoalDetector.firstEntry(field, segments))
        assertEquals(FootballScoringSide.RED, entry.scoringSide)
        assertEquals(0, entry.segmentIndex)
        assertEquals(0.4, entry.time, 1.0e-9)
        assertEquals(FootballLocation("world", 11.0, 1.4, 5.0), entry.position)

        val accepted = FootballGoalDetector.throughEntry(segments, entry)
        assertEquals(1, accepted.size)
        assertEquals(start, accepted.single().start)
        assertEquals(entry.position, accepted.single().end)
        assertEquals(entry.time, accepted.single().endTime, 1.0e-9)
    }

    @Test fun `goal attribution excludes impacts after entry and accepts impact or continuation before entry`() {
        val beforeImpact = FootballGoalEntry(
            FootballScoringSide.RED,
            segmentIndex = 0,
            time = 0.4,
            position = FootballLocation("world", 11.0, 1.4, 5.0)
        )
        val atImpact = beforeImpact.copy(segmentIndex = 1, time = 0.6)
        val afterImpact = beforeImpact.copy(segmentIndex = 2, time = 0.1)

        assertFalse(FootballGoalAttribution.impactAtOrBeforeEntry(beforeImpact, 0.6, acceptedSegmentCount = 2))
        assertTrue(FootballGoalAttribution.impactAtOrBeforeEntry(atImpact, 0.6, acceptedSegmentCount = 2))
        assertTrue(FootballGoalAttribution.impactAtOrBeforeEntry(afterImpact, 0.6, acceptedSegmentCount = 2))
        assertFalse(FootballGoalAttribution.impactAtOrBeforeEntry(atImpact, Double.NaN, acceptedSegmentCount = 2))
        assertFalse(FootballGoalAttribution.impactAtOrBeforeEntry(atImpact, 0.6, acceptedSegmentCount = 0))
    }

    @Test fun `stuck progress is cumulative and resets on rest or meaningful movement`() {
        val start = FootballLocation("world", 2.0, 1.4, 2.0)
        val first = FootballRecoveryPolicy.nextProgress(FootballProgressState(start), start.copy(x = 2.01), Vector(0.1, 0.0, 0.0), 0.02, 0.05)
        assertEquals(1, first.stuckTicks)
        val moved = FootballRecoveryPolicy.nextProgress(first, start.copy(x = 2.06), Vector(0.1, 0.0, 0.0), 0.02, 0.05)
        assertEquals(0, moved.stuckTicks)
        val rested = FootballRecoveryPolicy.nextProgress(first, start.copy(x = 2.01), Vector(0.01, 0.0, 0.0), 0.02, 0.05)
        assertEquals(0, rested.stuckTicks)
    }

    @Test fun `still recovery excludes spawn safe radius`() {
        assertFalse(FootballRecoveryPolicy.shouldScheduleStill(field.ballSpawn, field.ballSpawn, 1.0))
        assertFalse(FootballRecoveryPolicy.shouldScheduleStill(field.ballSpawn.copy(x = 6.0), field.ballSpawn, 1.0))
        assertTrue(FootballRecoveryPolicy.shouldScheduleStill(field.ballSpawn.copy(x = 6.01), field.ballSpawn, 1.0))
    }

    @Test fun `body attribution uses greatest influence and deterministic uuid tie break`() {
        val lower = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val higher = UUID.fromString("00000000-0000-0000-0000-000000000002")
        assertEquals(
            higher,
            FootballTouchAttribution.chooseBody(
                listOf(
                    FootballTouchCandidate(lower, "Low", 0.1),
                    FootballTouchCandidate(higher, "High", 0.2)
                )
            )?.playerId
        )
        assertEquals(
            lower,
            FootballTouchAttribution.chooseBody(
                listOf(
                    FootballTouchCandidate(higher, "High", 0.2),
                    FootballTouchCandidate(lower, "Low", 0.2)
                )
            )?.playerId
        )
    }

    @Test fun `delayed reset requires matching generation token and live condition`() {
        assertTrue(FootballDelayedTaskRules.accepts(5, 5, 9, 9, true))
        assertFalse(FootballDelayedTaskRules.accepts(6, 5, 9, 9, true))
        assertFalse(FootballDelayedTaskRules.accepts(5, 5, 10, 9, true))
        assertFalse(FootballDelayedTaskRules.accepts(5, 5, 9, 9, false))
        assertTrue(FootballBallInputRules.accepts(null))
        assertFalse(FootballBallInputRules.accepts(
            null,
            FootballBallHolder(UUID.randomUUID(), "Holder", 1L, 1L)
        ))
        assertFalse(
            FootballBallInputRules.accepts(
                FootballGoalLock(FootballScoringSide.RED, null, field.ballSpawn, 1L)
            )
        )
    }

    @Test fun `own goal selects one special title instead of the normal scoring title`() {
        assertEquals(
            FootballGoalFeedbackKeys("match_notice_own_goal_title", "match_notice_own_goal_subtitle"),
            FootballGoalFeedbackPolicy.keys(FootballScoringSide.RED, ownGoal = true)
        )
        assertEquals("ball_goal_title_red", FootballGoalFeedbackPolicy.keys(FootballScoringSide.RED, ownGoal = false).title)
        assertEquals("ball_goal_title_blue", FootballGoalFeedbackPolicy.keys(FootballScoringSide.BLUE, ownGoal = false).title)
    }

    @Test fun `field runtime reuse allows effects and buffs only but rejects geometry changes`() {
        assertTrue(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            effects = FootballEffects(saturation = true)
        )))
        assertTrue(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            buffs = FootballFieldBuffs(blockBreakProtection = true)
        )))
        assertTrue(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            ballSkin = FootballFieldSkinOverride(
                UUID.randomUUID(),
                "Player",
                "https://textures.minecraft.net/texture/abcdef"
            )
        )))
        assertFalse(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            playArea = field.playArea.copy(maxX = field.playArea.maxX - 1)
        )))
        assertFalse(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            blueGoal = field.blueGoal.copy(maxZ = field.blueGoal.maxZ - 1)
        )))
        assertFalse(FootballFieldRuntimeRules.mayReuse(field, field.copy(
            ballSpawn = field.ballSpawn.copy(x = field.ballSpawn.x + 1.0)
        )))
    }

    @Test fun `feedback scope is enabled total area only`() {
        assertTrue(FootballFeedbackScope.contains(field, FootballLocation("world", -4.0, 1.0, -4.0)))
        assertFalse(FootballFeedbackScope.contains(field, FootballLocation("world", 20.0, 1.0, 20.0)))
        assertFalse(FootballFeedbackScope.contains(field.copy(enabled = false), field.ballSpawn))
    }

    @Test fun `out feedback parses section colors and reaches last toucher outside total area`() {
        val playerId = UUID.randomUUID()
        val controller = FootballController(playerId, "Player", FootballTouchKind.BODY)
        val outside = FootballLocation("world", 30.0, 1.0, 30.0)

        assertEquals(NamedTextColor.RED, FootballFeedbackText.deserialize(TextRenderer(), "§c出界").color())
        assertTrue(FootballFeedbackScope.receivesRecovery(field, outside, playerId, FootballRecoveryReason.OUT_OF_PLAY, controller))
        assertFalse(FootballFeedbackScope.receivesRecovery(field, outside, UUID.randomUUID(), FootballRecoveryReason.OUT_OF_PLAY, controller))
    }

    @Test fun `out feedback uses the last toucher's configured team color`() {
        val redPlayer = FootballMatchPlayer(UUID.randomUUID(), "Red")
        val bluePlayer = FootballMatchPlayer(UUID.randomUUID(), "Blue")
        val snapshot = FootballMatchSnapshot(
            field.id, 1L, FootballMatchPhase.RUNNING,
            FootballMatchTeam("红队", FootballMatchColor.GOLD),
            FootballMatchTeam("蓝队", FootballMatchColor.AQUA),
            0, 0, 600L, 0L, 600_000L, 0L,
            FootballMatchStatsSnapshot(emptyList(), emptyList(), 0, 0, emptyList(), 0, emptyList()),
            roster = FootballMatchRoster(red = listOf(redPlayer), blue = listOf(bluePlayer))
        )

        assertEquals(NamedTextColor.GOLD, FootballOutFeedbackPolicy.playerColor(snapshot, redPlayer.playerId))
        assertEquals(NamedTextColor.AQUA, FootballOutFeedbackPolicy.playerColor(snapshot, bluePlayer.playerId))
        assertNull(FootballOutFeedbackPolicy.playerColor(snapshot, UUID.randomUUID()))
        assertEquals(
            NamedTextColor.GOLD,
            FootballFeedbackText.deserialize(
                TextRenderer(),
                FootballOutFeedbackPolicy.coloredPlayerName("Red", NamedTextColor.GOLD),
            ).color()
        )
        assertEquals("Player", FootballOutFeedbackPolicy.coloredPlayerName("Player", null))
    }
}
