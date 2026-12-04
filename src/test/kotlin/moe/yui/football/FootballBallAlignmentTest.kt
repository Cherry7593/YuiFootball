package moe.yui.football

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballBallAlignmentTest {
    private data class Frame(val sequence: Long)

    @Test
    fun `render lane keeps one in flight request and only the newest pending frame`() {
        val lane = FootballRenderLane<Frame> { it.sequence }

        assertEquals(Frame(1), lane.offer(Frame(1)))
        assertNull(lane.offer(Frame(2)))
        assertNull(lane.offer(Frame(3)))
        assertEquals(1L to 3L, lane.snapshot())

        assertNull(lane.complete(2))
        assertEquals(Frame(3), lane.complete(1))
        assertEquals(3L to null, lane.snapshot())
        assertNull(lane.offer(Frame(3)))
        assertNull(lane.complete(3))
        assertEquals(null to null, lane.snapshot())
    }

    @Test
    fun `continual publishing cannot starve an older in flight frame`() {
        val lane = FootballRenderLane<Frame> { it.sequence }
        val first = lane.offer(Frame(101))
        assertEquals(Frame(101), first)

        (102L..120L).forEach { assertNull(lane.offer(Frame(it))) }

        // Publishing newer lifecycle sequences does not cancel the request that already owns
        // this lane. Once it settles, the lane jumps directly to the newest pending target.
        assertEquals(Frame(120), lane.complete(first!!.sequence))
        assertEquals(120L to null, lane.snapshot())
    }

    @Test
    fun `idle render lane rejects delayed frames older than its last completed frame`() {
        val lane = FootballRenderLane<Frame> { it.sequence }
        assertEquals(Frame(5), lane.offer(Frame(5)))
        assertNull(lane.complete(5))
        assertNull(lane.offer(Frame(4)))
        assertNull(lane.offer(Frame(5)))
        assertEquals(Frame(6), lane.offer(Frame(6)))
    }

    @Test
    fun `render lane clear permits a new generation with a lower local sequence`() {
        val lane = FootballRenderLane<Frame> { it.sequence }
        assertEquals(Frame(20), lane.offer(Frame(20)))

        lane.clear()

        assertEquals(Frame(1), lane.offer(Frame(1)))
    }

    @Test
    fun `swept capsule accepts the visible path that the latest static center misses`() {
        val runtime = FootballFieldId("fast-ball")
        val hitbox = UUID.randomUUID()
        val aim = aim()
        val static = candidate(runtime, hitbox, listOf(location(3.0, 0.0, 1.0)))
        val swept = candidate(
            runtime,
            hitbox,
            listOf(location(3.0, 0.0, -1.0), location(3.0, 0.0, 1.0))
        )

        assertNull(FootballCompensatedTargeting.nearest(aim, 5.0, listOf(static)))
        val hit = FootballCompensatedTargeting.nearest(aim, 5.0, listOf(swept))

        assertEquals(runtime, hit?.runtimeId)
        assertEquals(hitbox, hit?.hitboxId)
        assertEquals(2.7, hit!!.distance, 1.0e-9)
        assertEquals(0.0, hit.center.z, 1.0e-9)
    }

    @Test
    fun `targeting rejects occluded wrong world and out of range paths`() {
        val candidate = candidate(
            FootballFieldId("ball"),
            UUID.randomUUID(),
            listOf(location(3.0, 0.0, 0.0))
        )

        assertNull(FootballCompensatedTargeting.nearest(aim(blockDistance = 2.7), 5.0, listOf(candidate)))
        assertEquals(
            FootballFieldId("ball"),
            FootballCompensatedTargeting.nearest(aim(blockDistance = 2.8), 5.0, listOf(candidate))?.runtimeId
        )
        assertNull(FootballCompensatedTargeting.nearest(aim(), 2.5, listOf(candidate)))
        assertNull(
            FootballCompensatedTargeting.nearest(
                aim(),
                5.0,
                listOf(candidate.copy(centers = listOf(FootballLocation("other", 3.0, 0.0, 0.0))))
            )
        )
    }

    @Test
    fun `targeting chooses nearest candidate then stable runtime id on a tie`() {
        val farther = candidate(FootballFieldId("far"), UUID.randomUUID(), listOf(location(4.0, 0.0, 0.0)))
        val tieB = candidate(FootballFieldId("b"), UUID.randomUUID(), listOf(location(3.0, 0.0, 0.0)))
        val tieA = candidate(FootballFieldId("a"), UUID.randomUUID(), listOf(location(3.0, 0.0, 0.0)))

        val hit = FootballCompensatedTargeting.nearest(aim(), 5.0, listOf(farther, tieB, tieA))

        assertEquals(FootballFieldId("a"), hit?.runtimeId)
    }

    @Test
    fun `targeting honors vertical envelope tangent and finite input boundaries`() {
        val runtime = FootballFieldId("ball")
        val hitbox = UUID.randomUUID()
        val tall = candidate(runtime, hitbox, listOf(location(3.0, 0.0, 0.0)))
            .copy(halfHeight = 0.6)

        assertEquals(
            runtime,
            FootballCompensatedTargeting.nearest(
                aim().copy(eye = location(0.0, 0.55, 0.0)),
                5.0,
                listOf(tall)
            )?.runtimeId
        )
        assertNull(
            FootballCompensatedTargeting.nearest(
                aim().copy(eye = location(0.0, 0.61, 0.0)),
                5.0,
                listOf(tall)
            )
        )
        assertEquals(
            runtime,
            FootballCompensatedTargeting.nearest(
                aim().copy(eye = location(0.0, 0.0, 0.3)),
                5.0,
                listOf(tall.copy(halfHeight = 0.3))
            )?.runtimeId
        )
        assertNull(
            FootballCompensatedTargeting.nearest(
                aim().copy(direction = FootballAimVector(Double.NaN, 0.0, 0.0)),
                5.0,
                listOf(tall)
            )
        )
        assertNull(
            FootballCompensatedTargeting.nearest(
                aim().copy(direction = FootballAimVector(0.0, 0.0, 0.0)),
                5.0,
                listOf(tall)
            )
        )
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.01).forEach { invalid ->
            assertNull(
                FootballCompensatedTargeting.nearest(
                    aim(blockDistance = invalid),
                    5.0,
                    listOf(tall)
                )
            )
        }
        assertNull(
            FootballCompensatedTargeting.nearest(
                aim(blockDistance = 0.0),
                5.0,
                listOf(tall.copy(centers = listOf(location(0.0, 0.0, 0.0))))
            )
        )
    }

    @Test
    fun `three published centers cover both recent tick segments`() {
        val runtime = FootballFieldId("ball")
        val trail = candidate(
            runtime,
            UUID.randomUUID(),
            listOf(
                location(3.0, 0.0, -2.0),
                location(3.0, 0.0, -1.0),
                location(3.0, 0.0, 1.0)
            )
        )

        assertEquals(runtime, FootballCompensatedTargeting.nearest(aim(), 5.0, listOf(trail))?.runtimeId)
    }

    @Test
    fun `players with different entity ages cannot expire each other's click claims`() {
        val state = FootballClickClaimState()
        val fresh = FootballClickClaim(UUID(0, 1), FootballFieldId("arena"), 1L, FootballClickActionFamily.PASS, 20)
        assertTrue(state.claim(fresh))
        assertTrue(state.claim(fresh.copy(playerId = UUID(0, 2), playerTick = 10_000)))
        assertFalse(state.claim(fresh))
        state.removePlayer(fresh.playerId)
        assertTrue(state.claim(fresh))
    }

    @Test
    fun `click claims deduplicate one action family without suppressing another`() {
        val state = FootballClickClaimState()
        val player = UUID.randomUUID()
        val runtime = FootballFieldId("ball")
        val pass = FootballClickClaim(player, runtime, 7L, FootballClickActionFamily.PASS, 100)

        assertTrue(state.claim(pass))
        assertFalse(state.claim(pass))
        assertTrue(state.claim(pass.copy(action = FootballClickActionFamily.HOLD)))
        assertTrue(state.claim(pass.copy(generation = 8L)))
        assertTrue(state.claim(pass.copy(runtimeId = FootballFieldId("other"))))
        assertTrue(state.claim(pass.copy(playerId = UUID.randomUUID())))
        assertTrue(state.claim(pass.copy(playerTick = 104)))

        state.removeRuntime(runtime)
        assertTrue(state.claim(pass.copy(playerTick = 105)))

        val releasable = pass.copy(playerTick = 106)
        assertTrue(state.claim(releasable))
        state.release(releasable)
        assertTrue(state.claim(releasable))
    }

    @Test
    fun `stop cancels all retained ball task handles before discarding entries`() {
        val stop = source("FootballBallLifecycleService.kt").substringAfter("fun stop() {").substringBefore("entries.clear()")
        for (handle in listOf("holdTask", "stillTask", "goalResetTask", "expiryTask")) {
            assertTrue(stop.contains("$handle?.cancel()"), "stop omitted $handle")
        }
    }

    @Test
    fun `source contract keeps hitbox first shared frames lifecycle guards and accepted-only cancellation`() {
        val renderer = source("FootballBallRenderer.kt")
        val lifecycle = source("FootballBallLifecycleService.kt")
        val recovery = source("FootballBallLifecycleRecovery.kt")
        val tick = source("FootballBallLifecycleTick.kt")
        val listener = source("FootballBallListener.kt")
        val update = renderer.substringAfter("internal fun update(").substringBefore("\n    fun clear")

        assertTrue(update.indexOf("RenderEntityKind.HITBOX") < update.indexOf("RenderEntityKind.VISUAL"))
        assertEquals(2, Regex("entities,\\s+frame,").findAll(update).count())
        val lifecycleGuard = recovery
            .substringAfter("internal fun FootballBallLifecycleService.acceptsRenderLifecycle")
            .substringBefore("\ninternal fun FootballBallLifecycleService.handleRenderFailure")
        assertTrue(lifecycleGuard.contains("acceptsEntityUpdate"))
        assertTrue(lifecycleGuard.contains("FootballBallHolding.accepts"))
        assertFalse(lifecycleGuard.contains("renderSequence"))
        assertTrue(lifecycle.contains("entry.renderCenters.clear()"))
        assertTrue(tick.contains("callbacks.published"))
        assertTrue(renderer.contains("request.onPublished()"))
        assertFalse(
            recovery.substringAfter("internal fun FootballBallLifecycleService.renderCallbacks(")
                .substringBefore("return FootballBallLifecycleService.RenderCallbacks(")
                .contains("entry.renderCenters.addLast(center)")
        )
        assertFalse(listener.contains("claimBallClick"))
        assertTrue(listener.contains("if (accepted) consume(event)"))
        assertFalse(listener.substringAfter("private fun aimRequest").contains("rayTrace"))
    }

    @Test
    fun `temporary ball player skin override stays scoped and returns through Folia schedulers`() {
        val command = source("FootballCommand.kt")
        val module = source("FootballModule.kt")
        val temporary = source("FootballBallLifecycleTemporary.kt")
        val renderer = source("FootballBallRenderer.kt")

        assertTrue(command.contains("module.spawnTemporaryBall(it, args.getOrNull(1))"))
        assertTrue(command.contains("module.onlinePlayerNames()"))
        assertTrue(module.contains("val update = runCatching { profile.update() }"))
        assertTrue(module.contains("runFootballGlobalLater(TEMPORARY_SKIN_LOOKUP_TIMEOUT_TICKS)"))
        assertTrue(module.contains("update.whenComplete"))
        assertTrue(module.contains("runPlayerIfOnline(creatorId)"))
        assertTrue(module.contains("runAtBallLocation(target)"))
        assertTrue(module.contains("temporary_ball_skin_not_found"))
        assertTrue(temporary.contains("renderer.spawn(location, runtimeId, currentSettings, profileOverride = skinOverride)"))
        assertTrue(renderer.contains("profileOverride != null -> meta.setOwnerProfile(profileOverride.clone())"))
        assertTrue(renderer.contains("fieldSkin != null -> applySkinUrl(meta, fieldSkin.textureUrl)"))
        assertTrue(renderer.contains("else -> applySkin(meta, settings.skinBase64)"))
    }

    @Test
    fun `formal field skin update stays in place behind entity lifecycle guards`() {
        val command = source("FootballCommand.kt")
        val module = source("FootballModule.kt")
        val lifecycle = source("FootballBallLifecycleService.kt")
        val renderer = source("FootballBallRenderer.kt")

        assertTrue(command.contains("\"skin\" -> player(sender)?.let"))
        assertTrue(command.contains("module.setCurrentFieldSkin(it, args.getOrNull(1))"))
        assertTrue(module.contains("FootballFieldLocator.locate(fields().values"))
        assertTrue(module.contains("fieldSkinRequests.withCurrent(request)"))
        assertTrue(module.contains("fieldMutations.update(request.fieldId)"))
        assertTrue(module.contains("FIELD_SKIN_LOOKUP_TIMEOUT_TICKS = 200L"))
        assertTrue(lifecycle.contains("val skinChanged = current.field.ballSkin != field.ballSkin"))
        assertTrue(lifecycle.contains("renderer.updateSkin("))
        assertTrue(lifecycle.contains("acceptsRenderLifecycle(entry, lease) && entry?.field?.ballSkin == targetSkin"))
        assertTrue(renderer.contains("module.runBallEntity(entities.visual, guard)"))
        assertTrue(renderer.contains("visual?.setItemStack(createBallItem(settings, fieldSkin, null))"))
    }

    private fun aim(blockDistance: Double? = null) = FootballAimRequest(
        world = "world",
        eye = location(0.0, 0.0, 0.0),
        direction = FootballAimVector(1.0, 0.0, 0.0),
        blockDistance = blockDistance
    )

    private fun candidate(
        runtime: FootballFieldId,
        hitbox: UUID,
        centers: List<FootballLocation>
    ) = FootballTargetingCandidate(
        runtimeId = runtime,
        generation = 1L,
        hitboxId = hitbox,
        centers = centers,
        horizontalRadius = 0.3,
        halfHeight = 0.3
    )

    private fun location(x: Double, y: Double, z: Double) = FootballLocation("world", x, y, z)

    private fun source(name: String): String = repositoryRoot()
        .resolve("src/main/kotlin/moe/yui/football/$name")
        .toFile()
        .readText(StandardCharsets.UTF_8)

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
