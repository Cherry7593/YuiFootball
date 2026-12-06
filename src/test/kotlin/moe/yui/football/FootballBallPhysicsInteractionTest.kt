package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FootballBallPhysicsInteractionTest {
    private val settings = FootballBallSettings()
    private val ball = FootballLocation("world", 5.0, 1.4, 5.0)
    private val field = FootballField(
        FootballFieldId("test"), true,
        FootballCuboid("world", 0, 0, 0, 10, 5, 10),
        FootballCuboid("world", 1, 0, 1, 9, 5, 9),
        FootballCuboid("world", 0, 0, 4, 1, 3, 6),
        FootballCuboid("world", 9, 0, 4, 10, 3, 6),
        ball
    )

    @Test fun `accepted defaults produce gravity drag friction and rest`() {
        val airborne = FootballBallPhysics.applyForces(Vector(1.0, 0.0, 0.0), false, settings.physics)
        assertEquals(0.998, airborne.x, 1.0e-9)
        assertEquals(-0.06986, airborne.y, 1.0e-9)

        val grounded = FootballBallPhysics.applyForces(Vector(1.0, -0.2, 0.0), true, settings.physics)
        assertEquals(0.96, grounded.x, 1.0e-9)
        assertEquals(0.0, grounded.y, 1.0e-9)
        assertTrue(FootballBallPhysics.shouldSleep(Vector(0.01, 0.0, 0.0), true, settings.physics.restSpeed))
        assertFalse(FootballBallPhysics.shouldSleep(Vector(0.03, 0.0, 0.0), true, settings.physics.restSpeed))
    }

    @Test fun `velocity clamps and wall and ground use separate bounce`() {
        val clamped = FootballBallPhysics.clamp(Vector(4.0, 2.0, 0.0), settings.physics)
        assertTrue(clamped.length() <= 2.5 + 1.0e-9)
        assertTrue(clamped.y <= 1.2 + 1.0e-9)

        val wall = FootballBallPhysics.reflect(Vector(1.0, 0.0, 0.0), Vector(-1.0, 0.0, 0.0), settings.physics)
        val ground = FootballBallPhysics.reflect(Vector(0.0, -1.0, 0.0), Vector(0.0, 1.0, 0.0), settings.physics)
        assertEquals(-0.7, wall.x, 1.0e-9)
        assertEquals(0.5, ground.y, 1.0e-9)
    }

    @Test fun `upward ground bounce is airborne until vertical speed settles`() {
        assertTrue(FootballGroundContactRules.supported(0.01, 0.0, settings.physics.restSpeed))
        assertTrue(FootballGroundContactRules.supported(0.01, 0.08, settings.physics.restSpeed))
        assertFalse(FootballGroundContactRules.supported(0.01, 0.081, settings.physics.restSpeed))
        assertFalse(FootballGroundContactRules.supported(null, 0.0, settings.physics.restSpeed))
        assertEquals(0.13, FootballWorldTraceBounds.initialReach(0.05, 0.05), 1.0e-9)
        assertEquals(0.25, FootballWorldTraceBounds.initialReach(0.05, 0.20), 1.0e-9)
    }

    @Test fun `thin collision shapes and high speed paths remain detectable`() {
        val pane = BoundingBox(5.5, 1.0, 4.0, 5.6, 2.0, 6.0)
        val collision = FootballBallPhysics.sphereBoxCollision(FootballLocation("world", 5.25, 1.4, 5.0), 0.4, pane)
        assertNotNull(collision)
        assertEquals(-1.0, collision.normal.x, 1.0e-9)
        val steps = FootballBallPhysics.substeps(Vector(2.5, 0.0, 0.0), settings.physics.maxStepDistance)
        assertEquals(13, steps)
        assertTrue(2.5 / steps <= 0.2)
    }

    @Test fun `world collision scan requires loaded chunks before current region ownership`() {
        val chunks = FootballWorldRegionGuard.chunkRectangle(
            FootballLocation("world", 15.75, 1.0, -0.25),
            0.5
        )
        assertEquals(FootballChunkRectangle(0, -1, 1, 0), chunks)

        val checks = mutableListOf<String>()
        val unavailable = FootballWorldRegionGuard.canReadBlocks(
            chunks,
            isChunkLoaded = { x, z ->
                checks += "loaded:$x:$z"
                x != 1 || z != 0
            },
            isOwnedByCurrentRegion = {
                checks += "owned"
                true
            }
        )
        assertFalse(unavailable)
        assertFalse("owned" in checks)

        checks.clear()
        val foreignRegion = FootballWorldRegionGuard.canReadBlocks(
            chunks,
            isChunkLoaded = { x, z ->
                checks += "loaded:$x:$z"
                true
            },
            isOwnedByCurrentRegion = {
                checks += "owned"
                false
            }
        )
        assertFalse(foreignRegion)
        assertEquals("owned", checks.last())

        val localRegion = FootballWorldRegionGuard.canReadBlocks(
            chunks,
            isChunkLoaded = { _, _ -> true },
            isOwnedByCurrentRegion = { true }
        )
        assertTrue(localRegion)
    }

    @Test fun `walk and sprint contacts add no vertical velocity and rearm after separation`() {
        val player = UUID.randomUUID()
        val walk = snapshot(player, 4.4, 5.0, 4.6, 5.0, false)
        val sprint = walk.copy(sprinting = true)
        val state = FootballMotionState(ball, Vector(0.0, 0.25, 0.0))
        val walkResult = FootballBallInteraction.resolvePlayers(state, field, listOf(walk), emptySet(), settings)
        val sprintResult = FootballBallInteraction.resolvePlayers(state, field, listOf(sprint), emptySet(), settings)
        assertEquals(0.25, walkResult.state.velocity.y, 1.0e-9)
        assertTrue(sprintResult.state.velocity.x > walkResult.state.velocity.x)

        val held = FootballBallInteraction.resolvePlayers(state, field, listOf(walk), setOf(player), settings)
        assertEquals(settings.movement.controlMaxSpeedChange, held.state.velocity.x, 1.0e-9)
        val separated = FootballBallInteraction.resolvePlayers(state, field, listOf(walk.copy(current = FootballLocation("world", 2.0, 1.0, 5.0))), setOf(player), settings)
        assertTrue(separated.contacts.isEmpty())
        val rearmed = FootballBallInteraction.resolvePlayers(state, field, listOf(walk), separated.contacts, settings)
        assertTrue(rearmed.state.velocity.x > 0.0)
    }

    @Test fun `sustained walking contact blends speed without a fixed lead jump or vertical lift`() {
        val player = UUID.randomUUID()
        val walking = snapshot(player, 4.8, 5.0, 5.0, 5.0, false)
        val state = FootballMotionState(ball.copy(x = 5.25), Vector(0.05, 0.18, 0.0))

        val result = FootballBallInteraction.resolvePlayers(state, field, listOf(walking), setOf(player), settings)

        assertTrue(result.state.position.x - state.position.x <= settings.physics.maxStepDistance + 1.0e-9)
        assertEquals(0.17, result.state.velocity.x, 1.0e-9)
        assertEquals(0.18, result.state.velocity.y, 1.0e-9)
    }

    @Test fun `diagonal dribbling caps the combined horizontal change and preserves lift`() {
        val player = snapshot(UUID.randomUUID(), 4.7, 4.6, 5.0, 5.0, false)
        val result = FootballBallInteraction.resolvePlayers(
            FootballMotionState(ball, Vector(0.0, 0.18, 0.0)), field, listOf(player), setOf(player.playerId), settings
        )
        // 3:4 的水平移动共用一次 0.12 的限幅，而不是每个轴各限一次。
        assertEquals(0.072, result.state.velocity.x, 1.0e-9)
        assertEquals(0.096, result.state.velocity.z, 1.0e-9)
        assertEquals(0.18, result.state.velocity.y, 1.0e-9)
        assertEquals(player.playerId, result.touches.single().playerId)
    }

    @Test fun `twenty walking ticks do not overtake or drop the ball`() {
        val player = UUID.randomUUID()
        var playerX = 5.0
        var state = FootballMotionState(ball.copy(x = 5.25), Vector(0.05, 0.0, 0.0), grounded = true)
        var contacts = setOf(player)

        repeat(20) {
            val previousX = playerX
            playerX += 0.2
            val walking = snapshot(player, previousX, 5.0, playerX, 5.0, false)
            val contact = FootballBallInteraction.resolvePlayers(state, field, listOf(walking), contacts, settings)
            contacts = contact.contacts
            val velocity = FootballBallPhysics.applyForces(contact.state.velocity, true, settings.physics)
            state = contact.state.copy(position = FootballBallPhysics.move(contact.state.position, velocity), velocity = velocity, grounded = true)
        }

        assertTrue(player in contacts)
        assertTrue(state.position.x > playerX)
        assertTrue(state.velocity.x >= 0.18)
        assertEquals(0.0, state.velocity.y, 1.0e-9)
    }

    @Test fun `stationary blockers reflect and only one contested player contributes in one tick`() {
        val stationary = snapshot(UUID.randomUUID(), 4.4, 5.0, 4.4, 5.0, false)
        val blocked = FootballBallInteraction.resolvePlayers(
            FootballMotionState(ball, Vector(-0.5, 0.2, 0.0)), field, listOf(stationary), emptySet(), settings
        )
        assertTrue(blocked.state.velocity.x > 0.0)
        assertEquals(0.2, blocked.state.velocity.y, 1.0e-9)

        val first = snapshot(UUID.randomUUID(), 4.4, 4.9, 4.6, 4.9, false)
        val second = snapshot(UUID.randomUUID(), 4.4, 5.1, 4.6, 5.1, false)
        val combined = FootballBallInteraction.resolvePlayers(FootballMotionState(ball, Vector()), field, listOf(first, second), emptySet(), settings)
        assertEquals(setOf(first.playerId, second.playerId), combined.contacts)
        assertEquals(settings.movement.walkImpulse, combined.state.velocity.x, 1.0e-9)
        assertEquals(1, combined.touches.size)
    }

    @Test fun `shooting is yaw based additive ranged and cooldown protected`() {
        assertEquals(20L, settings.shoot.playerCooldownTicks)
        assertEquals(0L, settings.shoot.globalCooldownTicks)
        val shot = FootballBallPhysics.addShot(
            Vector(0.1, 0.0, 0.0),
            0.0f,
            settings,
            FootballKickAction.POWER_SHOT,
            0
        )
        assertEquals(0.1, shot.x, 1.0e-9)
        assertEquals(0.55, shot.y, 1.0e-9)
        assertEquals(0.98, shot.z, 1.0e-9)

        val request = FootballShotRequest(UUID.randomUUID(), "Player", "world", FootballLocation("world", 5.0, 1.0, 4.0), 0.0f, GameMode.CREATIVE, 1L)
        assertTrue(FootballBallInteraction.shotAllowed(field, ball, request, settings))
        assertFalse(FootballBallInteraction.shotAllowed(field, ball, request.copy(location = FootballLocation("world", 5.0, 1.0, -1.0)), settings))
        assertFalse(FootballBallInteraction.shotAllowed(field, ball, request.copy(gameMode = GameMode.SPECTATOR), settings))
        assertTrue(FootballShotCooldown.allowed(100L, 100L, 99L))
        assertFalse(FootballShotCooldown.allowed(100L, 101L, 99L))
        assertFalse(FootballShotCooldown.allowed(1099L, 100L, 1100L))
        assertTrue(FootballShotCooldown.allowed(1100L, 100L, 1100L))
        assertEquals(1100L, FootballShotCooldown.expiresAt(100L, 20L))
        assertEquals(100L, FootballShotCooldown.expiresAt(100L, 0L))
        val cooldowns = mutableMapOf(UUID.randomUUID() to 100L, UUID.randomUUID() to 101L)
        FootballShotCooldown.pruneExpired(cooldowns, 100L)
        assertEquals(listOf(101L), cooldowns.values.toList())
    }

    @Test fun `out of play grace allows total area recovery interaction only`() {
        val spectatorArea = FootballLocation("world", 0.5, 1.0, 2.0)
        assertFalse(FootballBallInteraction.eligible(field, spectatorArea, GameMode.SURVIVAL))
        assertTrue(FootballBallInteraction.eligible(field, spectatorArea, GameMode.SURVIVAL, allowTotalArea = true))
        assertFalse(FootballBallInteraction.eligible(field, spectatorArea, GameMode.SPECTATOR, allowTotalArea = true))
        assertFalse(FootballBallInteraction.eligible(field, spectatorArea.copy(x = 20.0), GameMode.SURVIVAL, allowTotalArea = true))

        val player = snapshot(UUID.randomUUID(), 0.0, 2.0, 0.2, 2.0, false)
        val state = FootballMotionState(spectatorArea.copy(y = 1.4), Vector())
        val ordinary = FootballBallInteraction.resolvePlayers(state, field, listOf(player), emptySet(), settings)
        val grace = FootballBallInteraction.resolvePlayers(state, field, listOf(player), emptySet(), settings, allowTotalArea = true)
        assertTrue(ordinary.contacts.isEmpty())
        assertEquals(setOf(player.playerId), grace.contacts)
        assertTrue(grace.touches.isNotEmpty())

        val shot = FootballShotRequest(player.playerId, "Player", "world", player.current, 0.0f, GameMode.SURVIVAL, 1L)
        assertFalse(FootballBallInteraction.shotAllowed(field, state.position, shot, settings))
        assertTrue(FootballBallInteraction.shotAllowed(field, state.position, shot, settings, allowTotalArea = true))
    }

    @Test fun `state-only snapshot updates preserve pending movement without changing continuity`() {
        val id = UUID.randomUUID()
        val movement = snapshot(id, 4.0, 5.0, 4.2, 5.0, false)
        val tracked = FootballPlayerSnapshotTimeline.updateMovement(null, movement) { 20L }
        val stateOnly = movement.copy(previous = movement.current, sneaking = true)
        val updated = FootballPlayerSnapshotTimeline.updateMovement(tracked, stateOnly) { 21L }

        assertEquals(20L, updated.continuity)
        assertEquals(movement.previous, updated.snapshot.previous)
        assertEquals(movement.current, updated.snapshot.current)
        assertTrue(updated.snapshot.sneaking)
    }

    @Test fun `bounds and finite checks drive safe recovery policy`() {
        assertTrue(FootballBallBounds.intersectsTotal(field, ball, settings.radius))
        assertFalse(FootballBallBounds.intersectsTotal(field, ball.copy(x = 20.0), settings.radius))
        assertTrue(FootballBallPhysics.isFinite(ball, Vector()))
        assertFalse(FootballBallPhysics.isFinite(ball.copy(y = Double.NaN), Vector()))
        assertEquals(0, FootballBallRuntimeRules.outsideTicks(59, true))
        assertEquals(60, FootballBallRuntimeRules.outsideTicks(59, false))
        assertTrue(FootballBallRuntimeRules.shouldRecover(60, 60))
        val reset = FootballBallRuntimeRules.resetState(ball)
        assertEquals(ball, reset.position)
        assertEquals(Vector(), reset.velocity)
        assertFalse(reset.grounded)
        assertFalse(reset.sleeping)
    }

    @Test fun `final world penetration check accepts tangency and rejects any remaining overlap`() {
        val center = FootballLocation("world", 0.0, 0.0, 0.0)
        val tangent = BoundingBox(0.3, -1.0, -1.0, 1.0, 1.0, 1.0)
        val penetrating = BoundingBox(0.299, -1.0, -1.0, 1.0, 1.0, 1.0)

        assertTrue(FootballWorldPenetrationRules.clear(center, 0.3, emptyList()))
        assertTrue(FootballWorldPenetrationRules.clear(center, 0.3, listOf(tangent)))
        assertFalse(FootballWorldPenetrationRules.clear(center, 0.3, listOf(penetrating)))
        assertTrue(FootballBallHolding.releaseClear(center, 0.3, listOf(tangent)))
        assertFalse(FootballBallHolding.releaseClear(center, 0.3, listOf(penetrating)))
        assertFalse(
            FootballWorldPenetrationRules.clear(
                center,
                0.3,
                listOf(
                    BoundingBox(-1.0, -1.0, -1.0, -0.299, 1.0, 1.0),
                    BoundingBox(0.299, -1.0, -1.0, 1.0, 1.0, 1.0),
                    BoundingBox(-1.0, -1.0, 0.299, 1.0, 1.0, 1.0),
                    BoundingBox(-1.0, 0.299, -1.0, 1.0, 1.0, 1.0)
                )
            )
        )
    }

    @Test fun `gui reserves only the documented football control slots`() {
        assertEquals(34, FootballFieldGui.SLOT_BALL_HELP)
        assertEquals(28, FootballFieldGui.SLOT_BALL_RESET)
        assertTrue("reset" in FootballCommand.SUBCOMMANDS)
        assertTrue("reset" in FootballCommand.FIELD_COMMANDS)
        assertTrue("testball" in FootballCommand.SUBCOMMANDS)
        assertFalse("testball" in FootballCommand.FIELD_COMMANDS)
        assertTrue("skin" in FootballCommand.SUBCOMMANDS)
        assertFalse("skin" in FootballCommand.FIELD_COMMANDS)
        assertTrue(setOf("goal", "score", "match", "keeper").none(FootballCommand.SUBCOMMANDS::contains))
    }

    private fun snapshot(id: UUID, fromX: Double, fromZ: Double, toX: Double, toZ: Double, sprinting: Boolean) =
        FootballPlayerSnapshot(
            id, "Player", "world",
            FootballLocation("world", fromX, 1.0, fromZ),
            FootballLocation("world", toX, 1.0, toZ),
            sprinting, false, GameMode.SURVIVAL, 1L
        )
}
