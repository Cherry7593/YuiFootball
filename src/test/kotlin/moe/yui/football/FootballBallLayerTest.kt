package moe.yui.football

import org.bukkit.util.BoundingBox
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballBallLayerTest {
    @Test fun `default ball keeps point eight physical diameter with a smaller visual profile`() {
        val settings = FootballBallSettings()
        assertEquals(0.8, settings.diameter)
        assertEquals(0.4, settings.radius)
        assertEquals(0.94, settings.visualScale)
        assertEquals(0.752, settings.visualDiameter, 1.0e-12)
        assertEquals(0.376, settings.visualRadius, 1.0e-12)
        assertEquals("PLAYER_HEAD", settings.material)
        assertEquals(1.0f, settings.viewRange)
        assertEquals(1.10f, settings.shoot.hitboxWidth)
        assertEquals(1.10f, settings.shoot.hitboxHeight)
        assertEquals(100, settings.recovery.playAreaOutsideTicks)
    }

    @Test fun `surface placement uses real top height for full carpet slab and snow shapes`() {
        val full = top(BoundingBox(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        val carpet = top(BoundingBox(0.0, 0.0, 0.0, 1.0, 1.0 / 16.0, 1.0))
        val slab = top(BoundingBox(0.0, 0.0, 0.0, 1.0, 0.5, 1.0))
        val snow = top(BoundingBox(0.0, 0.0, 0.0, 1.0, 3.0 / 8.0, 1.0))

        assertEquals(65.0, full)
        assertEquals(64.0 + 1.0 / 16.0, carpet)
        assertEquals(64.5, slab)
        assertEquals(64.0 + 3.0 / 8.0, snow)
        assertEquals(64.0 + 1.0 / 16.0 + 0.4, FootballBallPlacement.centerY(carpet!!, 0.8))
    }

    @Test fun `surface placement rejects shapes missing the ball center`() {
        val sideOnly = BoundingBox(0.0, 0.0, 0.0, 0.25, 1.0, 1.0)
        assertNull(top(sideOnly))
        assertNull(FootballBallPlacement.surfaceTopY(0, 64, 0, 0.5, 0.5, emptyList()))
    }

    @Test fun `lifecycle guards duplicate schedules and stale generations`() {
        assertTrue(FootballBallLifecycleRules.maySchedule(enabled = true, hasEntity = false, scheduled = false))
        assertFalse(FootballBallLifecycleRules.maySchedule(enabled = true, hasEntity = true, scheduled = false))
        assertFalse(FootballBallLifecycleRules.maySchedule(enabled = true, hasEntity = false, scheduled = true))
        assertFalse(FootballBallLifecycleRules.maySchedule(enabled = false, hasEntity = false, scheduled = false))

        assertTrue(FootballBallLifecycleRules.acceptsSpawn(4L, 4L, enabled = true, hasEntity = false))
        assertFalse(FootballBallLifecycleRules.acceptsSpawn(5L, 4L, enabled = true, hasEntity = false))
        assertFalse(FootballBallLifecycleRules.acceptsSpawn(4L, 4L, enabled = false, hasEntity = false))
        assertFalse(FootballBallLifecycleRules.acceptsSpawn(4L, 4L, enabled = true, hasEntity = true))

        val generations = FootballGenerationSequence()
        assertEquals(listOf(1L, 2L, 3L), listOf(generations.next(), generations.next(), generations.next()))

        assertTrue(FootballBallResetRules.accepts(8L, 3L, 4L, 5L, null))
        assertTrue(FootballBallResetRules.accepts(8L, 3L, 4L, 5L, FootballBallResetExpectation(8L)))
        assertTrue(FootballBallResetRules.accepts(
            8L, 3L, 4L, 5L,
            FootballBallResetExpectation(8L, stillToken = 3L, goalToken = 4L, holdToken = 5L)
        ))
        assertFalse(FootballBallResetRules.accepts(9L, 3L, 4L, 5L, FootballBallResetExpectation(8L)))
        assertFalse(FootballBallResetRules.accepts(8L, 4L, 4L, 5L, FootballBallResetExpectation(8L, stillToken = 3L)))
        assertFalse(FootballBallResetRules.accepts(8L, 3L, 5L, 5L, FootballBallResetExpectation(8L, goalToken = 4L)))
        assertFalse(FootballBallResetRules.accepts(8L, 3L, 4L, 6L, FootballBallResetExpectation(8L, holdToken = 5L)))
        val idleExpectation = FootballBallResetExpectation(
            8L,
            stillToken = 3L,
            requireNoScheduledTick = true
        )
        assertTrue(FootballBallResetRules.accepts(8L, 3L, 4L, 5L, idleExpectation, tickScheduled = false))
        assertFalse(FootballBallResetRules.accepts(8L, 3L, 4L, 5L, idleExpectation, tickScheduled = true))

        val visualId = UUID.randomUUID()
        val hitboxId = UUID.randomUUID()
        assertTrue(FootballBallEntityUpdateRules.accepts(8L, 8L, visualId, visualId, hitboxId, hitboxId))
        assertFalse(FootballBallEntityUpdateRules.accepts(9L, 8L, visualId, visualId, hitboxId, hitboxId))
        assertFalse(FootballBallEntityUpdateRules.accepts(8L, 8L, UUID.randomUUID(), visualId, hitboxId, hitboxId))
        assertFalse(FootballBallEntityUpdateRules.accepts(8L, 8L, visualId, visualId, UUID.randomUUID(), hitboxId))
    }

    @Test fun `all administrator ball states have message keys`() {
        assertEquals(
            setOf("ball_status_spawned", "ball_status_waiting_chunk", "ball_status_disabled", "ball_status_failed"),
            FootballBallStatus.entries.map { it.messageKey }.toSet()
        )
    }

    private fun top(box: BoundingBox): Double? =
        FootballBallPlacement.surfaceTopY(0, 64, 0, 0.5, 0.5, listOf(box))
}
