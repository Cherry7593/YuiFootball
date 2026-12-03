package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballBallStoppingTest {
    private val ball = FootballLocation("world", 5.0, 1.4, 5.0)
    private val field = FootballField(
        FootballFieldId("test"), true,
        FootballCuboid("world", -5, 0, -5, 15, 6, 15),
        FootballCuboid("world", 0, 0, 0, 10, 5, 10),
        FootballCuboid("world", -2, 0, 4, -1, 3, 6),
        FootballCuboid("world", 11, 0, 4, 12, 3, 6),
        ball
    )
    private val settings = FootballBallSettings()

    @Test
    fun `config defaults and finite nonnegative bounds are stable`() {
        assertTrue(settings.stopping.enabled)
        assertEquals(0.9, settings.stopping.maxBallCenterHeight)
        assertEquals(1.0, settings.stopping.maxGroundDrop)
        assertEquals(0.9, FootballNumericConfigRules.bounded(Double.NaN, 0.9, 0.0, 3.0))
        assertEquals(0.9, FootballNumericConfigRules.bounded(Double.POSITIVE_INFINITY, 0.9, 0.0, 3.0))
        assertEquals(0.9, FootballNumericConfigRules.bounded(Double.NEGATIVE_INFINITY, 0.9, 0.0, 3.0))
        assertEquals(0.0, FootballNumericConfigRules.bounded(-1.0, 0.9, 0.0, 3.0))
        assertEquals(3.0, FootballNumericConfigRules.bounded(10.0, 0.9, 0.0, 3.0))
    }

    @Test
    fun `supported modes can stop while spectator disabled hold and goal states reject`() {
        val state = movingState()
        listOf(GameMode.SURVIVAL, GameMode.CREATIVE, GameMode.ADVENTURE).forEach { mode ->
            assertTrue(evaluate(state, listOf(snapshot(mode = mode))).candidate != null)
        }
        assertNull(evaluate(state, listOf(snapshot(mode = GameMode.SPECTATOR))).candidate)
        val disabled = evaluate(
            state,
            listOf(snapshot()),
            settings.copy(stopping = settings.stopping.copy(enabled = false)),
            consumed = setOf(uuid(9))
        )
        assertNull(disabled.candidate)
        assertTrue(disabled.bodyContacts.isEmpty())
        assertTrue(FootballBallStopping.nextConsumedPlayers(disabled, stopped = false).isEmpty())

        val holder = FootballBallHolder(UUID.randomUUID(), "Holder", 1L, 1L)
        val goal = FootballGoalLock(FootballScoringSide.RED, null, ball, 1L)
        assertNull(evaluate(state, listOf(snapshot()), inputAllowed = FootballBallInputRules.accepts(null, holder)).candidate)
        assertNull(evaluate(state, listOf(snapshot()), inputAllowed = FootballBallInputRules.accepts(goal)).candidate)
    }

    @Test
    fun `height boundary accepts exact value and moving speed has no upper limit`() {
        val exact = snapshot(y = ball.y - settings.stopping.maxBallCenterHeight)
        assertTrue(evaluate(movingState(Vector(0.03, 0.0, 0.0)), listOf(exact)).candidate != null)
        assertTrue(evaluate(movingState(Vector(2.5, 0.0, 0.0)), listOf(exact)).candidate != null)
        assertNull(evaluate(movingState(), listOf(exact.copy(current = exact.current.copy(y = exact.current.y - 1.0e-5)))).candidate)

        assertNull(evaluate(FootballMotionState(ball, Vector(settings.physics.restSpeed, 0.0, 0.0)), listOf(snapshot())).candidate)
        assertNull(evaluate(FootballMotionState(ball, Vector(), grounded = true, sleeping = true), listOf(snapshot())).candidate)
        assertNull(evaluate(FootballMotionState(ball, Vector(1.0, 0.0, 0.0), grounded = true, sleeping = true), listOf(snapshot())).candidate)
    }

    @Test
    fun `one contact consumes once and rearms after separation or releasing sneak`() {
        val player = snapshot()
        val first = evaluate(movingState(), listOf(player))
        val consumed = FootballBallStopping.nextConsumedPlayers(first, stopped = true)
        assertEquals(setOf(player.playerId), consumed)
        assertNull(evaluate(movingState(), listOf(player), consumed = consumed).candidate)
        assertEquals(
            consumed,
            FootballBallStopping.retainedConsumedPlayers(
                movingState(), field, listOf(player), consumed, settings
            )
        )

        val released = evaluate(movingState(), listOf(player.copy(sneaking = false)), consumed = consumed)
        assertTrue(released.retainedConsumedPlayers.isEmpty())
        assertTrue(evaluate(movingState(), listOf(player), consumed = released.retainedConsumedPlayers).candidate != null)

        val separatedPlayer = player.copy(current = player.current.copy(x = 2.0))
        val separated = evaluate(movingState(), listOf(separatedPlayer), consumed = consumed)
        assertTrue(separated.retainedConsumedPlayers.isEmpty())
        assertTrue(
            FootballBallStopping.retainedConsumedPlayers(
                movingState(), field, listOf(separatedPlayer), consumed, settings
            ).isEmpty()
        )
        assertTrue(evaluate(movingState(), listOf(player), consumed = separated.retainedConsumedPlayers).candidate != null)

        assertTrue(FootballBallStopping.nextConsumedPlayers(first, stopped = false).isEmpty())
        assertTrue(FootballBallStopping.removePlayer(consumed, player.playerId).isEmpty())
        assertTrue(FootballBallStopping.clear(consumed).isEmpty())
    }

    @Test
    fun `lifecycle sweep uses the rearmed consumed set for a same tick impact`() {
        val lifecycle = source("FootballBallLifecycleService.kt")
        val sweptStopping = lifecycle.substringAfter("val sweptStopping = collision.impact?.let")
            .substringBefore("val sweptStopped")

        assertTrue(sweptStopping.contains("retainedStopConsumedPlayers"))
        assertFalse(sweptStopping.contains("input.stopConsumedPlayers"))
    }

    @Test
    fun `sneak update preserves pending movement and changes only safe snapshot fields`() {
        val current = snapshot(sneaking = false).copy(
            previous = FootballLocation("world", 4.1, 1.0, 5.0),
            current = FootballLocation("world", 4.5, 1.0, 5.0),
            sprinting = true
        )
        val update = snapshot(id = current.playerId, sneaking = true).copy(updatedAtMillis = 2L)
        val tracked = FootballTrackedPlayerSnapshot(current, 7L)
        val merged = FootballPlayerSnapshotTimeline.updateSneaking(tracked, update) { 8L }
        assertEquals(7L, merged.continuity)
        assertEquals(current.previous, merged.snapshot.previous)
        assertEquals(current.current, merged.snapshot.current)
        assertTrue(merged.snapshot.sprinting)
        assertTrue(merged.snapshot.sneaking)
        assertEquals(2L, merged.snapshot.updatedAtMillis)
    }

    @Test
    fun `shooter cannot stop own shot while another sneaking player can`() {
        val shooter = snapshot(id = uuid(1), x = 4.45)
        val defender = snapshot(id = uuid(2), x = 4.55)
        val evaluation = evaluate(movingState(), listOf(shooter, defender), shooterId = shooter.playerId)
        assertEquals(defender.playerId, evaluation.candidate?.playerId)
        assertNull(evaluate(movingState(), listOf(shooter), shooterId = shooter.playerId).candidate)
    }

    @Test
    fun `nearest candidate and uuid tie break are independent of snapshot order`() {
        val lower = snapshot(id = uuid(1), x = 4.5)
        val higher = snapshot(id = uuid(2), x = 4.5)
        val farther = snapshot(id = uuid(3), x = 4.4)
        assertEquals(lower.playerId, evaluate(movingState(), listOf(higher, farther, lower)).candidate?.playerId)
        assertEquals(lower.playerId, evaluate(movingState(), listOf(lower, farther, higher)).candidate?.playerId)

        val closest = snapshot(id = uuid(4), x = 4.6)
        assertEquals(closest.playerId, evaluate(movingState(), listOf(lower, closest)).candidate?.playerId)
    }

    @Test
    fun `ground search supports full carpet lower upper slab and snow heights`() {
        assertGround(2.0, BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0), 1.4)
        assertGround(1.0, BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0 / 16.0, 6.0), 0.4 + 1.0 / 16.0)
        assertGround(1.2, BoundingBox(4.0, 0.0, 4.0, 6.0, 0.5, 6.0), 0.9)
        assertGround(1.8, BoundingBox(4.0, 0.5, 4.0, 6.0, 1.0, 6.0), 1.4)
        assertGround(1.0, BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0 / 8.0, 6.0), 0.4 + 1.0 / 8.0)
        assertGround(1.2, BoundingBox(4.0, 0.0, 4.0, 6.0, 3.0 / 8.0, 6.0), 0.4 + 3.0 / 8.0)
        assertGround(1.4, BoundingBox(4.0, 0.0, 4.0, 6.0, 7.0 / 8.0, 6.0), 0.4 + 7.0 / 8.0)

        val stopped = FootballStoppingGround.stopState(
            FootballMotionState(ball.copy(y = 2.0), Vector(1.2, -0.8, 0.6), grounded = false, sleeping = false),
            settings.radius,
            1.0,
            listOf(BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0))
        )!!
        assertEquals(ball.copy(y = 1.4), stopped.position)
        assertEquals(Vector(), stopped.velocity)
        assertTrue(stopped.grounded)
        assertTrue(stopped.sleeping)
    }

    @Test
    fun `a tangent wall allows a ground stop but a protruding wall does not`() {
        val state = movingState().copy(position = ball.copy(y = 2.0))
        val support = BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0)
        fun stop(wallX: Double) = FootballStoppingGround.stopState(state, 0.5, 0.5,
            listOf(support, BoundingBox(wallX, 1.0, 4.0, 6.0, 3.0, 6.0)))
        assertEquals(FootballMotionState(ball.copy(y = 1.5), Vector(), grounded = true, sleeping = true), stop(5.5))
        assertNull(stop(5.499))
    }

    @Test
    fun `ground search uses nearest safe surface and inclusive maximum drop`() {
        val position = ball.copy(y = 2.0)
        val lower = BoundingBox(4.0, 0.0, 4.0, 6.0, 0.6, 6.0)
        val upper = BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0)
        val nearest = FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(lower, upper))
        assertEquals(1.4, nearest?.y)

        val exact = FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(lower))
        assertEquals(1.0, exact?.y)
        assertNull(FootballStoppingGround.findCenter(position.copy(y = 2.0001), settings.radius, 1.0, listOf(lower)))
    }

    @Test
    fun `world scan includes whole block support at exact drop and respects build height`() {
        // Binary-exact coordinates ensure the lower search bound is precisely a block face.
        val position = ball.copy(y = 2.5)
        val rows = FootballStoppingGround.scanRows(position.y, 0.5, 1.0, -64, 320)
        val boxes = if (0 in rows) listOf(BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0)) else emptyList()
        assertEquals(1.5, FootballStoppingGround.findCenter(position, 0.5, 1.0, boxes)?.y)
        assertNull(FootballStoppingGround.findCenter(position, 0.5, 0.99, boxes))
        assertEquals(-64..-64, FootballStoppingGround.scanRows(-63.75, 0.25, 1.0, -64, 320))
        assertTrue(FootballStoppingGround.scanRows(330.0, 0.5, 1.0, -64, 320).isEmpty())
    }

    @Test
    fun `ground search rejects no projection cliff and surrounding collision without changing xz`() {
        val position = ball.copy(y = 2.0)
        assertNull(FootballStoppingGround.findCenter(position, settings.radius, 1.0, emptyList()))
        val cliff = BoundingBox(4.0, 0.0, 4.0, 4.4, 1.0, 6.0)
        assertNull(FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(cliff)))

        val support = BoundingBox(4.0, 0.0, 4.0, 6.0, 1.0, 6.0)
        val wall = BoundingBox(5.2, 1.0, 4.0, 6.0, 2.0, 6.0)
        assertNull(FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(support, wall)))

        val safe = FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(support))!!
        assertEquals(position.x, safe.x)
        assertEquals(position.z, safe.z)
    }

    @Test
    fun `failed ground attempt preserves latch and falls back to ordinary body contact`() {
        val player = snapshot(x = 4.5)
        val state = movingState(Vector(-0.5, 0.1, 0.0))
        val stopping = evaluate(state, listOf(player))
        assertTrue(stopping.candidate != null)
        assertNull(FootballStoppingGround.findCenter(state.position, settings.radius, 1.0, emptyList()))
        assertTrue(FootballBallStopping.nextConsumedPlayers(stopping, stopped = false).isEmpty())

        val collision = FootballBallInteraction.resolvePlayers(state, field, listOf(player), emptySet(), settings)
        assertTrue(collision.touches.isNotEmpty())
        assertFalse(collision.state.velocity == Vector())
    }

    @Test
    fun `out of play grace allows stopping without resetting recovery count and attribution is explicit`() {
        val outsideBall = FootballLocation("world", -4.0, 1.4, -4.0)
        val outsidePlayer = snapshot(x = -4.5, z = -4.0)
        val state = FootballMotionState(outsideBall, Vector(0.2, 0.0, 0.0))
        assertNull(evaluate(state, listOf(outsidePlayer)).candidate)
        assertTrue(evaluate(state, listOf(outsidePlayer), allowTotalArea = true).candidate != null)
        assertEquals(43, FootballRecoveryPolicy.nextOutOfPlayTicks(42, true))

        val controller = FootballController(outsidePlayer.playerId, outsidePlayer.playerName, FootballTouchKind.STOPPING)
        assertEquals(FootballTouchKind.STOPPING, controller.kind)
        assertEquals(outsidePlayer.playerId, controller.playerId)
    }

    private fun evaluate(
        state: FootballMotionState,
        players: Collection<FootballPlayerSnapshot>,
        selectedSettings: FootballBallSettings = settings,
        consumed: Set<UUID> = emptySet(),
        shooterId: UUID? = null,
        allowTotalArea: Boolean = false,
        inputAllowed: Boolean = true
    ) = FootballBallStopping.evaluate(
        state, field, players, consumed, selectedSettings, shooterId, allowTotalArea, inputAllowed
    )

    private fun movingState(velocity: Vector = Vector(0.2, 0.0, 0.0)) =
        FootballMotionState(ball, velocity, grounded = true, sleeping = false)

    private fun snapshot(
        id: UUID = UUID.randomUUID(),
        x: Double = 4.5,
        y: Double = 1.0,
        z: Double = 5.0,
        sneaking: Boolean = true,
        mode: GameMode = GameMode.SURVIVAL
    ) = FootballPlayerSnapshot(
        id, "Player-${id.toString().takeLast(4)}", "world",
        FootballLocation("world", x, y, z), FootballLocation("world", x, y, z),
        sprinting = false, sneaking = sneaking, gameMode = mode, updatedAtMillis = 1L
    )

    private fun assertGround(positionY: Double, box: BoundingBox, expectedY: Double) {
        val position = ball.copy(y = positionY)
        val result = FootballStoppingGround.findCenter(position, settings.radius, 1.0, listOf(box))
            ?: error("expected a safe stopping ground")
        assertEquals(expectedY, result.y, 1.0e-9)
        assertEquals(position.x, result.x)
        assertEquals(position.z, result.z)
    }

    private fun uuid(last: Int): UUID = UUID.fromString("00000000-0000-0000-0000-${last.toString().padStart(12, '0')}")

    private fun source(name: String): String = repositoryRoot()
        .resolve("src/main/kotlin/moe/yui/football/$name")
        .toFile()
        .readText(Charsets.UTF_8)

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
