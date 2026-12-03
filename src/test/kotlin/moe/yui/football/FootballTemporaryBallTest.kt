package moe.yui.football

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballTemporaryBallTest {
    @Test
    fun `placement follows yaw at two blocks and lifts center above the feet`() {
        val feet = FootballLocation("world", 10.0, 64.0, -5.0)
        val expectedY = 64.0 + 0.4 + FootballTemporaryBallRules.PLACEMENT_EPSILON

        val south = FootballTemporaryBallRules.placementCenter(feet, 0.0f, 0.4)
        assertEquals(10.0, south.x, 1.0e-9)
        assertEquals(expectedY, south.y, 1.0e-9)
        assertEquals(-3.0, south.z, 1.0e-9)

        val west = FootballTemporaryBallRules.placementCenter(feet, 90.0f, 0.4)
        assertEquals(8.0, west.x, 1.0e-9)
        assertEquals(expectedY, west.y, 1.0e-9)
        assertEquals(-5.0, west.z, 1.0e-9)

        val north = FootballTemporaryBallRules.placementCenter(feet, 180.0f, 0.4)
        assertEquals(10.0, north.x, 1.0e-9)
        assertEquals(expectedY, north.y, 1.0e-9)
        assertEquals(-7.0, north.z, 1.0e-9)
    }

    @Test
    fun `runtime ids are deterministic legal and collision-ready`() {
        val source = UUID.fromString("12345678-1234-5678-9abc-def012345678")
        val runtimeId = FootballTemporaryBallRules.runtimeId(source)
        val generated = FootballTemporaryBallRules.newRuntimeId()

        assertEquals("test_12345678123456789abcdef012345678", runtimeId.value)
        assertEquals(runtimeId, FootballFieldId.parse(runtimeId.value))
        assertEquals(generated, FootballFieldId.parse(generated.value))
        assertNotEquals(runtimeId, FootballTemporaryBallRules.runtimeId(UUID.fromString("87654321-4321-8765-cba9-876543210fed")))
    }

    @Test
    fun `creator index replaces only the same creator and removes conditionally`() {
        val index = FootballTemporaryBallCreatorIndex()
        val firstCreator = UUID.randomUUID()
        val secondCreator = UUID.randomUUID()
        val firstBall = FootballTemporaryBallRules.newRuntimeId()
        val replacement = FootballTemporaryBallRules.newRuntimeId()
        val secondBall = FootballTemporaryBallRules.newRuntimeId()

        assertEquals(null, index.put(firstCreator, firstBall))
        assertEquals(firstBall, index.put(firstCreator, replacement))
        assertEquals(null, index.put(secondCreator, secondBall))
        assertEquals(replacement, index.current(firstCreator))
        assertEquals(secondBall, index.current(secondCreator))
        assertEquals(2, index.size())

        assertFalse(index.remove(firstCreator, firstBall))
        assertTrue(index.remove(firstCreator, replacement))
        assertEquals(null, index.current(firstCreator))
        assertEquals(secondBall, index.current(secondCreator))
        index.clear()
        assertEquals(0, index.size())
    }

    @Test
    fun `runtime field is anchored to the containing block on every negative fractional axis`() {
        val spawn = FootballLocation("test_world", -0.01, -3.75, -10.999)
        val field = FootballTemporaryBallRules.runtimeField(
            FootballTemporaryBallRules.runtimeId(UUID.randomUUID()),
            spawn
        )

        assertTrue(field.enabled)
        assertEquals(spawn, field.ballSpawn)
        assertEquals(FootballCuboid("test_world", -3, -5, -13, 1, -1, -9), field.totalArea)
        assertEquals(FootballCuboid("test_world", -2, -5, -12, 0, -2, -10), field.playArea)
        assertEquals(FootballCuboid("test_world", -3, -5, -11, -3, -4, -11), field.redGoal)
        assertEquals(FootballCuboid("test_world", 1, -5, -11, 1, -4, -11), field.blueGoal)
        assertTrue(FootballFieldValidator.validate(field).valid)
    }

    @Test
    fun `six hundred tick idle timeout expires on the exact boundary`() {
        val settings = FootballTemporaryBallSettings()
        val created = FootballTemporaryBallRules.create(1_000L)

        assertEquals(600L, settings.idleTimeoutTicks)
        assertEquals(30_000L, FootballTemporaryBallRules.timeoutMillis(settings))
        assertFalse(FootballTemporaryBallRules.expired(created, 30_999L, settings))
        assertTrue(FootballTemporaryBallRules.expired(created, 31_000L, settings))
        assertEquals(0L, FootballTemporaryBallRules.remainingTicks(created, 31_000L, settings))
        assertEquals(20L, FootballTemporaryBallConfigRules.idleTimeoutTicks(Long.MIN_VALUE))
        assertEquals(600L, FootballTemporaryBallConfigRules.idleTimeoutTicks(600L))
        assertEquals(72_000L, FootballTemporaryBallConfigRules.idleTimeoutTicks(Long.MAX_VALUE))
    }

    @Test
    fun `touch renews timeout and remaining ticks round upward`() {
        val settings = FootballTemporaryBallSettings()
        val created = FootballTemporaryBallRules.create(1_000L)

        assertEquals(600L, FootballTemporaryBallRules.remainingTicks(created, 1_001L, settings))
        assertEquals(599L, FootballTemporaryBallRules.remainingTicks(created, 1_050L, settings))
        assertEquals(1L, FootballTemporaryBallRules.remainingTicks(created, 30_999L, settings))

        val touched = FootballTemporaryBallRules.touch(created, 25_000L)
        assertEquals(25_000L, touched.lastInteractionAtMillis)
        assertEquals(created.revision + 1L, touched.revision)
        assertFalse(FootballTemporaryBallRules.expired(touched, 54_999L, settings))
        assertTrue(FootballTemporaryBallRules.expired(touched, 55_000L, settings))
        assertEquals(touched, FootballTemporaryBallRules.touch(touched, 24_999L))
        assertEquals(
            touched.copy(lastInteractionAtMillis = 54_999L, revision = touched.revision + 1L),
            FootballTemporaryBallRules.touchIfActive(touched, 54_999L, settings)
        )
        assertNull(FootballTemporaryBallRules.touchIfActive(touched, 55_000L, settings))
        assertNull(FootballTemporaryBallRules.touchIfActive(touched, 60_000L, settings))
    }

    @Test
    fun `creation claims reject reload and out-of-order callbacks`() {
        val creator = UUID.randomUUID()
        val first = FootballTemporaryBallCreateClaim(creator, serviceGeneration = 4L, requestGeneration = 10L)
        val second = first.copy(requestGeneration = 11L)

        assertTrue(FootballTemporaryBallCreatePolicy.accepts(first, first, serviceGeneration = 4L))
        assertFalse(FootballTemporaryBallCreatePolicy.accepts(second, first, serviceGeneration = 4L))
        assertFalse(FootballTemporaryBallCreatePolicy.accepts(first, first, serviceGeneration = 5L))
        assertTrue(FootballTemporaryBallCreatePolicy.accepts(second, second, serviceGeneration = 4L))
    }

    @Test
    fun `terminal creation claim cannot replay and feedback is consumed once`() {
        val creator = UUID.randomUUID()
        val claims = FootballTemporaryBallCreateClaims()
        val first = FootballTemporaryBallCreateClaim(creator, 4L, 10L)
        val second = first.copy(requestGeneration = 11L)

        claims.put(first)
        assertTrue(claims.accepts(first, 4L))
        assertTrue(claims.complete(first, 4L))
        assertFalse(claims.accepts(first, 4L))
        assertFalse(claims.complete(first, 4L))
        assertEquals(0, claims.currentSize())
        assertEquals(1, claims.feedbackSize())
        assertTrue(claims.consumeFeedback(first))
        assertFalse(claims.consumeFeedback(first))

        claims.put(first)
        claims.put(second)
        assertFalse(claims.cancel(first, 4L))
        assertTrue(claims.cancel(second, 4L))
        assertEquals(0, claims.currentSize())
        claims.clear()
        assertEquals(0, claims.feedbackSize())
    }

    @Test
    fun `placement classification distinguishes blocked space from unavailable chunks`() {
        assertEquals(
            FootballTemporaryBallPlacementStatus.CLEAR,
            FootballTemporaryBallCreatePolicy.placementStatus(chunkLoaded = true, clear = true)
        )
        assertEquals(
            FootballTemporaryBallPlacementStatus.BLOCKED,
            FootballTemporaryBallCreatePolicy.placementStatus(chunkLoaded = true, clear = false)
        )
        assertEquals(
            FootballTemporaryBallPlacementStatus.UNAVAILABLE,
            FootballTemporaryBallCreatePolicy.placementStatus(chunkLoaded = false, clear = null)
        )
        assertEquals(
            FootballTemporaryBallPlacementStatus.UNAVAILABLE,
            FootballTemporaryBallCreatePolicy.placementStatus(chunkLoaded = true, clear = null)
        )
    }

    @Test
    fun `only successful player influence refreshes temporary activity`() {
        listOf(
            FootballTemporaryBallActivity.SHOT,
            FootballTemporaryBallActivity.BODY_TOUCH,
            FootballTemporaryBallActivity.STOPPING,
            FootballTemporaryBallActivity.HOLD,
            FootballTemporaryBallActivity.HOLD_MOVEMENT,
            FootballTemporaryBallActivity.RELEASE
        ).forEach { activity ->
            assertTrue(FootballTemporaryBallActivityPolicy.refreshes(activity), activity.name)
        }
        listOf(
            FootballTemporaryBallActivity.FAILED_INPUT,
            FootballTemporaryBallActivity.PASSIVE_OVERLAP,
            FootballTemporaryBallActivity.PASSIVE_PHYSICS,
            FootballTemporaryBallActivity.NEARBY,
            FootballTemporaryBallActivity.STATIC_HOLD
        ).forEach { activity ->
            assertFalse(FootballTemporaryBallActivityPolicy.refreshes(activity), activity.name)
        }
    }

    @Test
    fun `expiry guard rejects stale runtime generation revision and deadline`() {
        val settings = FootballTemporaryBallSettings()
        val runtimeId = FootballTemporaryBallRules.runtimeId(UUID.randomUUID())
        val replacementId = FootballTemporaryBallRules.runtimeId(UUID.randomUUID())
        val created = FootballTemporaryBallRules.create(10_000L)
        val guard = FootballTemporaryBallRules.expiryGuard(runtimeId, 7L, created, settings)

        assertTrue(FootballTemporaryBallRules.acceptsExpiry(guard, runtimeId, 7L, created, settings))
        assertFalse(FootballTemporaryBallRules.acceptsExpiry(guard, replacementId, 7L, created, settings))
        assertFalse(FootballTemporaryBallRules.acceptsExpiry(guard, runtimeId, 8L, created, settings))
        assertFalse(
            FootballTemporaryBallRules.acceptsExpiry(
                guard,
                runtimeId,
                7L,
                FootballTemporaryBallRules.touch(created, 11_000L),
                settings
            )
        )
        assertFalse(
            FootballTemporaryBallRules.acceptsExpiry(
                guard,
                runtimeId,
                7L,
                created,
                FootballTemporaryBallSettings(601L)
            )
        )
    }

    @Test
    fun `near rule uses bounded three dimensional same-world distance`() {
        val origin = FootballLocation("world", 1.0, 2.0, 3.0)

        assertTrue(FootballTemporaryBallRules.isNear(origin, FootballLocation("world", 4.0, 6.0, 3.0), 5.0))
        assertFalse(FootballTemporaryBallRules.isNear(origin, FootballLocation("world", 4.01, 6.0, 3.0), 5.0))
        assertFalse(FootballTemporaryBallRules.isNear(origin, FootballLocation("other", 1.0, 2.0, 3.0), 5.0))
        assertFalse(FootballTemporaryBallRules.isNear(origin, origin, Double.NaN))
        assertFalse(FootballTemporaryBallRules.isNear(origin, origin, -1.0))
    }

    @Test
    fun `runtime model exposes explicit kinds scopes and creation outcomes`() {
        assertEquals(listOf("FIELD", "TEMPORARY"), FootballBallRuntimeKind.entries.map { it.name })
        assertEquals(listOf("FIELD", "OPEN_WORLD"), FootballInteractionScope.entries.map { it.name })
        assertEquals(
            setOf("CREATED", "REPLACED", "BLOCKED", "UNAVAILABLE", "SUPERSEDED"),
            FootballTemporaryBallCreateResult.entries.mapTo(linkedSetOf()) { it.name }
        )

        val creatorId = UUID.randomUUID()
        val runtime = FootballTemporaryBallRuntime(creatorId, FootballTemporaryBallRules.create(42L))
        assertEquals(creatorId, runtime.creatorId)
        assertEquals(42L, runtime.idle.lastInteractionAtMillis)

        assertEquals(
            FootballInteractionScope.FIELD,
            FootballBallRuntimePolicy.interactionScope(FootballBallRuntimeKind.FIELD)
        )
        assertEquals(
            FootballInteractionScope.OPEN_WORLD,
            FootballBallRuntimePolicy.interactionScope(FootballBallRuntimeKind.TEMPORARY)
        )
        assertTrue(FootballBallRuntimePolicy.supportsFieldLifecycle(FootballBallRuntimeKind.FIELD))
        assertFalse(FootballBallRuntimePolicy.supportsFieldLifecycle(FootballBallRuntimeKind.TEMPORARY))
        assertTrue(FootballBallRuntimePolicy.exposesFieldFeedback(FootballBallRuntimeKind.FIELD))
        assertFalse(FootballBallRuntimePolicy.exposesFieldFeedback(FootballBallRuntimeKind.TEMPORARY))
        assertEquals(
            FootballTechnicalDisposition.RESET,
            FootballBallRuntimePolicy.technicalDisposition(FootballBallRuntimeKind.FIELD)
        )
        assertEquals(
            FootballTechnicalDisposition.REMOVE,
            FootballBallRuntimePolicy.technicalDisposition(FootballBallRuntimeKind.TEMPORARY)
        )
    }
}
