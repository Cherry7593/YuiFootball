package moe.yui.football

import java.util.UUID
import org.bukkit.event.block.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballCreationTest {
    @Test fun `guided session advances only after complete stage and back clears later data`() {
        var session = FootballCreationSession(UUID.randomUUID(), FootballFieldId("main"))
        assertNull(session.advance())
        session = session.select(FootballBlockPoint("world", 0, 0, 0), true)
        assertFalse(session.canConfirm())
        session = session.select(FootballBlockPoint("world", 10, 10, 10), false)
        session = session.advance()!!
        assertEquals(FootballCreationStage.PLAY_AREA, session.stage)
        assertTrue(session.totalArea != null)
        session = session.back()
        assertEquals(FootballCreationStage.TOTAL_AREA, session.stage)
        assertNull(session.totalArea)
    }

    @Test fun `spawn selection stores supplied ball center and progress is monotonic`() {
        val base = FootballCreationSession(UUID.randomUUID(), FootballFieldId("main"), stage = FootballCreationStage.BALL_SPAWN)
        val center = FootballLocation("world", 4.5, 10.4625, 7.5)
        val selected = base.selectSpawn(center)
        assertEquals(center, selected.ballSpawn)
        assertTrue(FootballCreationProgress.value(selected) > FootballCreationProgress.value(base))
    }

    @Test fun `stage confirmation rejects undersized play area early`() {
        var session = FootballCreationSession(
            UUID.randomUUID(), FootballFieldId("main"), stage = FootballCreationStage.PLAY_AREA,
            totalArea = FootballCuboid("world", 0, 0, 0, 20, 10, 20)
        )
        session = session.select(FootballBlockPoint("world", 1, 1, 1), true)
            .select(FootballBlockPoint("world", 10, 2, 10), false)
        assertTrue(session.confirmationErrors().contains("play-height"))
        assertNull(session.advance())
    }

    @Test fun `gui slots keep consecutive field buff controls`() {
        assertEquals(54, FootballFieldGui.SIZE)
        assertEquals(
            listOf(19, 20, 21, 22),
            listOf(
                FootballFieldGui.SLOT_SATURATION,
                FootballFieldGui.SLOT_WEAKNESS,
                FootballFieldGui.SLOT_BLINDNESS,
                FootballFieldGui.SLOT_BLOCK_BREAK_PROTECTION
            )
        )
    }

    @Test fun `guided creation defaults block break protection off`() {
        val field = FootballModelsTest.field()
        val session = FootballCreationSession(
            playerId = UUID.randomUUID(),
            fieldId = field.id,
            stage = FootballCreationStage.REVIEW,
            totalArea = field.totalArea,
            playArea = field.playArea,
            redGoal = field.redGoal,
            blueGoal = field.blueGoal,
            ballSpawn = field.ballSpawn
        )

        assertFalse(session.completeField()!!.buffs.blockBreakProtection)
    }

    @Test fun `feedback exposes clear step state instruction and error keys`() {
        val session = FootballCreationSession(UUID.randomUUID(), FootballFieldId("main"))
        assertEquals(1, FootballCreationFeedback.step(FootballCreationStage.TOTAL_AREA))
        assertEquals("stage_state_first", FootballCreationFeedback.stateKey(session))
        assertEquals("stage_instruction_ball_spawn", FootballCreationFeedback.instructionKey(FootballCreationStage.BALL_SPAWN))
        assertEquals("error_total_overlap", FootballCreationFeedback.errorKey("total-overlap:other"))
        assertEquals("error_invalid_ball_surface", FootballCreationFeedback.errorKey("invalid-ball-surface"))
        assertEquals("error_unknown", FootballCreationFeedback.errorKey("Access denied"))
    }

    @Test fun `confirmation reports cross-world selection instead of generic incomplete stage`() {
        var session = FootballCreationSession(UUID.randomUUID(), FootballFieldId("main"))
        session = session.select(FootballBlockPoint("world", 0, 0, 0), true)
            .select(FootballBlockPoint("world_nether", 1, 1, 1), false)
        assertEquals(listOf("different-world"), session.confirmationErrors())
    }

    @Test fun `sneak right click air confirms an active guided session`() {
        assertTrue(FootballSelectionInput.shouldConfirm(Action.RIGHT_CLICK_AIR, sneaking = true, hasSession = true))
        assertTrue(FootballSelectionInput.shouldConfirm(Action.RIGHT_CLICK_BLOCK, sneaking = true, hasSession = true))
        assertFalse(FootballSelectionInput.shouldConfirm(Action.RIGHT_CLICK_AIR, sneaking = false, hasSession = true))
        assertFalse(FootballSelectionInput.shouldConfirm(Action.RIGHT_CLICK_AIR, sneaking = true, hasSession = false))
    }
}
