package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballBallContinuousInteractionTest {
    private val settings = FootballBallSettings()
    private val field = FootballField(
        FootballFieldId("sweep"),
        true,
        FootballCuboid("world", 0, 0, 0, 10, 6, 10),
        FootballCuboid("world", 0, 0, 0, 10, 6, 10),
        FootballCuboid("world", 0, 0, 4, 0, 3, 6),
        FootballCuboid("world", 10, 0, 4, 10, 3, 6),
        FootballLocation("world", 5.0, 1.4, 5.0)
    )

    @Test
    fun `fast ball hits a stationary player between non-overlapping endpoints`() {
        val start = FootballLocation("world", 3.0, 1.4, 5.0)
        val end = start.copy(x = 7.0)
        val player = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0)
        assertFalse(FootballBallInteraction.overlaps(start, player.current, settings))
        assertFalse(FootballBallInteraction.overlaps(end, player.current, settings))

        val result = resolve(start, end, Vector(4.0, 0.0, 0.0), listOf(player))

        val impact = assertNotNull(result.impact)
        assertEquals(player.playerId, impact.snapshot.playerId)
        assertEquals(0.325, impact.time, 1.0e-9)
        assertTrue(result.state.velocity.x < 0.0)
        assertTrue(result.acceptedSegments.single().end.x < player.current.x)
    }

    @Test
    fun `moving player crosses and wakes a stationary ball between endpoints`() {
        val ball = FootballLocation("world", 5.0, 1.4, 5.0)
        val player = snapshot(uuid(1), 3.0, 5.0, 7.0, 5.0)
        assertFalse(FootballBallInteraction.overlaps(ball, player.previous, settings))
        assertFalse(FootballBallInteraction.overlaps(ball, player.current, settings))
        assertTrue(FootballBallInteraction.sweptOverlaps(ball, ball, player, settings))

        val result = resolve(ball, ball, Vector(), listOf(player))
        assertEquals(player.playerId, result.impact?.snapshot?.playerId)
        assertTrue(result.state.velocity.x > 0.0)
    }

    @Test
    fun `interaction eligibility is evaluated at impact instead of the movement endpoint`() {
        val ball = FootballLocation("world", 0.5, 1.4, 5.0)
        val crossing = snapshot(uuid(1), 1.5, 5.0, -1.0, 5.0)
        assertFalse(FootballBallInteraction.eligible(field, crossing.current, crossing.gameMode))
        assertTrue(FootballBallInteraction.sweptEligibleOverlaps(field, ball, ball, crossing, settings))

        val result = resolve(ball, ball, Vector(), listOf(crossing))

        assertEquals(crossing.playerId, result.impact?.snapshot?.playerId)
    }

    @Test
    fun `each ball runtime advances its own pending player movement cursor`() {
        val first = snapshot(uuid(1), 3.0, 5.0, 4.0, 5.0)
        val second = snapshot(uuid(1), 4.0, 5.0, 7.0, 5.0)
        val initial = FootballPlayerSnapshotTimeline.updateMovement(null, first) { 10L }
        val tracked = FootballPlayerSnapshotTimeline.updateMovement(initial, second) { 11L }
        val firstBall = FootballPlayerSnapshotTimeline.baseline(listOf(initial))
        val secondBall = FootballPlayerSnapshotTimeline.baseline(listOf(initial))

        assertEquals(first.previous, FootballPlayerSnapshotTimeline.forRuntime(tracked, null).previous)
        assertEquals(first.current, FootballPlayerSnapshotTimeline.forRuntime(tracked, firstBall[first.playerId]).previous)
        assertEquals(first.current, FootballPlayerSnapshotTimeline.forRuntime(tracked, secondBall[first.playerId]).previous)

        val advancedFirstBall = FootballPlayerSnapshotTimeline.advance(firstBall, listOf(tracked))
        val third = snapshot(uuid(1), 7.0, 5.0, 8.0, 5.0)
        val latest = FootballPlayerSnapshotTimeline.updateMovement(tracked, third) { 12L }
        assertEquals(first.previous, FootballPlayerSnapshotTimeline.forRuntime(latest, null).previous)
        assertEquals(
            second.current,
            FootballPlayerSnapshotTimeline.forRuntime(latest, advancedFirstBall[first.playerId]).previous
        )
        assertEquals(
            first.current,
            FootballPlayerSnapshotTimeline.forRuntime(latest, secondBall[first.playerId]).previous
        )

        val discontinuous = third.copy(previous = third.previous.copy(x = 20.0))
        val reset = FootballPlayerSnapshotTimeline.updateMovement(latest, discontinuous) { 13L }
        assertEquals(13L, reset.continuity)
        assertEquals(
            discontinuous.previous,
            FootballPlayerSnapshotTimeline.forRuntime(reset, advancedFirstBall[first.playerId]).previous
        )

        val offline = uuid(2)
        val withOfflineCursor = advancedFirstBall + (
            offline to FootballPlayerMovementCursor(FootballLocation("world", 20.0, 1.0, 20.0), 99L)
        )
        val pruned = FootballPlayerSnapshotTimeline.advance(
            withOfflineCursor,
            listOf(latest),
            activePlayerIds = setOf(first.playerId)
        )
        assertFalse(offline in pruned)
    }

    @Test
    fun `relative opposing movement collides while vertical separation does not`() {
        val start = FootballLocation("world", 3.0, 1.4, 5.0)
        val end = start.copy(x = 6.0)
        val opposing = snapshot(uuid(1), 7.0, 5.0, 4.0, 5.0)
        val high = opposing.copy(
            playerId = uuid(2),
            previous = opposing.previous.copy(y = 3.0),
            current = opposing.current.copy(y = 3.0)
        )

        assertNotNull(resolve(start, end, Vector(3.0, 0.0, 0.0), listOf(opposing)).impact)
        assertNull(resolve(start, end, Vector(3.0, 0.0, 0.0), listOf(high)).impact)
    }

    @Test
    fun `earliest impact wins and uuid resolves exact ties independently of input order`() {
        val start = FootballLocation("world", 2.0, 1.4, 5.0)
        val end = start.copy(x = 8.0)
        val early = snapshot(uuid(3), 4.0, 5.0, 4.0, 5.0)
        val late = snapshot(uuid(4), 6.0, 5.0, 6.0, 5.0)
        assertEquals(early.playerId, resolve(start, end, Vector(6.0, 0.0, 0.0), listOf(late, early)).impact?.snapshot?.playerId)

        val lower = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0)
        val higher = snapshot(uuid(2), 5.0, 5.0, 5.0, 5.0)
        assertEquals(lower.playerId, resolve(start, end, Vector(6.0, 0.0, 0.0), listOf(higher, lower)).impact?.snapshot?.playerId)
        assertEquals(lower.playerId, resolve(start, end, Vector(6.0, 0.0, 0.0), listOf(lower, higher)).impact?.snapshot?.playerId)
    }

    @Test
    fun `a block-clipped trace cannot hit a player behind the wall path`() {
        val start = FootballLocation("world", 3.0, 1.4, 5.0)
        val turn = start.copy(x = 4.2)
        val end = start.copy(x = 3.5)
        val segments = listOf(
            FootballMotionSegment(start, turn, 0.0, 0.5, Vector(-1.0, 0.0, 0.0)),
            FootballMotionSegment(turn, end, 0.5, 1.0, Vector(-1.0, 0.0, 0.0))
        )
        val player = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0)

        val result = FootballBallInteraction.resolveTrace(
            FootballMotionState(start, Vector(1.2, 0.0, 0.0)),
            field,
            segments,
            listOf(player),
            emptySet(),
            settings
        )

        assertNull(result.impact)
        assertTrue(result.touches.isEmpty())
    }

    @Test
    fun `impact in a later substep keeps earlier segments and clips the hit segment at impact`() {
        val start = FootballLocation("world", 2.5, 1.4, 5.0)
        val middle = start.copy(x = 3.0)
        val end = start.copy(x = 5.0)
        val first = FootballMotionSegment(start, middle, 0.0, 0.25, Vector(2.0, 0.0, 0.0), Vector(0.5, 0.0, 0.0))
        val second = FootballMotionSegment(middle, end, 0.25, 0.75, Vector(4.0, 0.0, 0.0), Vector(2.0, 0.0, 0.0))
        val trace = listOf(first, second, FootballMotionSegment(end, end.copy(z = 6.0), 0.75, 1.0))
        val player = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0)

        val result = FootballBallInteraction.resolveTrace(
            FootballMotionState(start, Vector(2.0, 0.0, 0.0)),
            field,
            trace,
            listOf(player),
            emptySet(),
            settings
        )

        val impact = assertNotNull(result.impact)
        assertEquals(0.575, impact.time, 1.0e-9)
        assertEquals(4.0, impact.contactState.velocity.x, 1.0e-9)
        assertEquals(0.425, result.remainingTime, 1.0e-9)
        assertEquals(2, result.acceptedSegments.size)
        assertEquals(first, result.acceptedSegments[0])
        val clipped = result.acceptedSegments[1]
        assertEquals(middle, clipped.start)
        assertEquals(4.3, clipped.end.x, 1.0e-9)
        assertEquals(0.575, clipped.endTime, 1.0e-9)
        assertEquals(1.3, assertNotNull(clipped.rollingDisplacement).x, 1.0e-9)

        val missed = FootballBallInteraction.resolveTrace(
            FootballMotionState(start, Vector(2.0, 0.0, 0.0)),
            field,
            trace,
            emptyList(),
            emptySet(),
            settings
        )
        assertEquals(trace, missed.acceptedSegments)
        assertEquals(0.0, missed.remainingTime)
    }

    @Test
    fun `deep overlap correction is bounded and sustained speed blend preserves y`() {
        val ball = FootballLocation("world", 5.0, 1.4, 5.0)
        val overlapping = snapshot(uuid(1), 4.9, 5.0, 4.9, 5.0)
        val first = resolve(ball, ball, Vector(0.4, 0.3, 0.0), listOf(overlapping))
        assertTrue(first.state.position.x - ball.x <= settings.physics.maxStepDistance + 1.0e-9)
        assertEquals(0.3, first.state.velocity.y, 1.0e-9)

        val moving = snapshot(uuid(1), 4.4, 5.0, 4.6, 5.0)
        val sustained = resolve(ball, ball, Vector(0.6, 0.3, 0.0), listOf(moving), setOf(moving.playerId))
        assertEquals(0.48, sustained.state.velocity.x, 1.0e-9)
        assertEquals(0.3, sustained.state.velocity.y, 1.0e-9)
    }

    @Test
    fun `contact release margin prevents edge jitter and separation rearms`() {
        val ball = FootballLocation("world", 5.0, 1.4, 5.0)
        val player = snapshot(uuid(1), 4.27, 5.0, 4.27, 5.0)
        assertFalse(FootballBallInteraction.overlaps(ball, player.current, settings))
        assertEquals(
            setOf(player.playerId),
            FootballBallInteraction.contactsAt(ball, listOf(player), setOf(player.playerId), settings)
        )
        assertTrue(FootballBallInteraction.contactsAt(ball, listOf(player), emptySet(), settings).isEmpty())

        val separated = player.copy(previous = player.current, current = player.current.copy(x = 4.0))
        assertTrue(
            FootballBallInteraction.contactsAt(ball, listOf(separated), setOf(player.playerId), settings).isEmpty()
        )
    }

    @Test
    fun `new swept impact enters contact latch before epsilon separation`() {
        val start = FootballLocation("world", 3.0, 1.4, 5.0)
        val end = start.copy(x = 7.0)
        val player = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0)

        val first = resolve(start, end, Vector(4.0, 0.0, 0.0), listOf(player))
        assertEquals(setOf(player.playerId), first.contacts)

        val released = FootballBallInteraction.contactsAt(
            first.state.position.copy(x = 7.0),
            listOf(player),
            first.contacts,
            settings
        )
        assertTrue(released.isEmpty())
    }

    @Test
    fun `swept sneaking impact keeps stopping gates and shooter exclusion`() {
        val start = FootballLocation("world", 3.0, 1.4, 5.0)
        val end = start.copy(x = 7.0)
        val player = snapshot(uuid(1), 5.0, 5.0, 5.0, 5.0, sneaking = true)
        val impact = assertNotNull(resolve(start, end, Vector(4.0, 0.0, 0.0), listOf(player)).impact)

        assertNotNull(FootballBallStopping.candidateAtImpact(impact, emptySet(), settings))
        assertNull(FootballBallStopping.candidateAtImpact(impact, setOf(player.playerId), settings))
        assertNull(FootballBallStopping.candidateAtImpact(impact, emptySet(), settings, shooterId = player.playerId))
        val tooHigh = settings.copy(stopping = settings.stopping.copy(maxBallCenterHeight = 0.1))
        assertNull(FootballBallStopping.candidateAtImpact(impact, emptySet(), tooHigh))
        assertTrue(resolve(start, end, Vector(4.0, 0.0, 0.0), listOf(player)).state.velocity.x < 0.0)
    }

    private fun resolve(
        start: FootballLocation,
        end: FootballLocation,
        velocity: Vector,
        players: Collection<FootballPlayerSnapshot>,
        previousContacts: Set<UUID> = emptySet()
    ): FootballPlayerCollisionResult = FootballBallInteraction.resolveTrace(
        FootballMotionState(start, velocity),
        field,
        listOf(FootballMotionSegment(start, end, 0.0, 1.0, velocity.clone())),
        players,
        previousContacts,
        settings
    )

    private fun snapshot(
        id: UUID,
        fromX: Double,
        fromZ: Double,
        toX: Double,
        toZ: Double,
        sneaking: Boolean = false
    ) = FootballPlayerSnapshot(
        id,
        "Player-${id.toString().takeLast(4)}",
        "world",
        FootballLocation("world", fromX, 1.0, fromZ),
        FootballLocation("world", toX, 1.0, toZ),
        sprinting = false,
        sneaking = sneaking,
        gameMode = GameMode.SURVIVAL,
        updatedAtMillis = 1L
    )

    private fun uuid(last: Int): UUID =
        UUID.fromString("00000000-0000-0000-0000-${last.toString().padStart(12, '0')}")
}
