package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FootballInteractionScopeTest {
    private val settings = FootballBallSettings()
    private val field = FootballField(
        FootballFieldId("scope-test"),
        true,
        FootballCuboid("world", 0, 0, 0, 10, 5, 10),
        FootballCuboid("world", 1, 0, 1, 9, 5, 9),
        FootballCuboid("world", 0, 0, 4, 1, 3, 6),
        FootballCuboid("world", 9, 0, 4, 10, 3, 6),
        FootballLocation("world", 5.0, 1.4, 5.0)
    )
    private val outsideBall = FootballLocation("world", 20.0, 1.4, 20.0)

    @Test
    fun `open world eligibility ignores cuboids but still requires field world and non spectator`() {
        val outside = FootballLocation("world", 20.0, 1.0, 20.0)

        assertFalse(FootballBallInteraction.eligible(field, outside, GameMode.SURVIVAL))
        assertTrue(
            FootballBallInteraction.eligible(
                field,
                outside,
                GameMode.SURVIVAL,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )
        assertFalse(
            FootballBallInteraction.eligible(
                field,
                outside,
                GameMode.SPECTATOR,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )
        assertFalse(
            FootballBallInteraction.eligible(
                field,
                outside.copy(world = "other"),
                GameMode.SURVIVAL,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )
    }

    @Test
    fun `field interaction clips at play and total upper faces but a temporary ball does not`() {
        fun eligible(x: Double, kind: FootballBallRuntimeKind, allowTotal: Boolean) = FootballBallInteraction.eligible(
            field, FootballLocation("world", x, 1.0, 2.0), GameMode.SURVIVAL, allowTotal,
            FootballBallRuntimePolicy.interactionScope(kind)
        )

        assertTrue(eligible(Math.nextDown(10.0), FootballBallRuntimeKind.FIELD, false))
        assertFalse(eligible(10.0, FootballBallRuntimeKind.FIELD, false))
        assertTrue(eligible(10.0, FootballBallRuntimeKind.FIELD, true))
        assertFalse(eligible(11.0, FootballBallRuntimeKind.FIELD, true))
        assertTrue(eligible(11.0, FootballBallRuntimeKind.TEMPORARY, false))
        assertTrue(eligible(11.0, FootballBallRuntimeKind.TEMPORARY, true))
    }

    @Test
    fun `open world scope enables body sweep shot hold and stopping outside field`() {
        val playerId = UUID.randomUUID()
        val snapshot = FootballPlayerSnapshot(
            playerId,
            "Player",
            "world",
            FootballLocation("world", 19.0, 1.0, 20.0),
            FootballLocation("world", 19.5, 1.0, 20.0),
            sprinting = false,
            sneaking = true,
            gameMode = GameMode.SURVIVAL,
            updatedAtMillis = 1L
        )
        val state = FootballMotionState(outsideBall, Vector(0.2, 0.0, 0.0), grounded = true)

        assertTrue(FootballBallInteraction.resolvePlayers(state, field, listOf(snapshot), emptySet(), settings).contacts.isEmpty())
        assertNotNull(
            FootballBallInteraction.resolvePlayers(
                state,
                field,
                listOf(snapshot),
                emptySet(),
                settings,
                scope = FootballInteractionScope.OPEN_WORLD
            ).impact
        )
        assertTrue(
            FootballBallInteraction.sweptEligibleOverlaps(
                field,
                outsideBall,
                outsideBall,
                snapshot,
                settings,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )

        val shot = FootballShotRequest(
            playerId,
            "Player",
            "world",
            snapshot.current,
            0.0f,
            GameMode.SURVIVAL,
            1L
        )
        assertFalse(FootballBallInteraction.shotAllowed(field, outsideBall, shot, settings))
        assertTrue(
            FootballBallInteraction.shotAllowed(
                field,
                outsideBall,
                shot,
                settings,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )

        val hold = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            snapshot.current,
            0.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        assertFalse(FootballBallHolding.canCatch(field, outsideBall, hold, settings, null, null))
        assertTrue(
            FootballBallHolding.canCatch(
                field,
                outsideBall,
                hold,
                settings,
                null,
                null,
                scope = FootballInteractionScope.OPEN_WORLD
            )
        )

        assertTrue(FootballBallStopping.evaluate(state, field, listOf(snapshot), emptySet(), settings).candidate == null)
        assertNotNull(
            FootballBallStopping.evaluate(
                state,
                field,
                listOf(snapshot),
                emptySet(),
                settings,
                scope = FootballInteractionScope.OPEN_WORLD
            ).candidate
        )
    }
}
