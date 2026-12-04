package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FootballBallHoldingTest {
    private val field = FootballField(
        FootballFieldId("test"), true,
        FootballCuboid("world", -5, 0, -5, 15, 6, 15),
        FootballCuboid("world", 0, 0, 0, 10, 5, 10),
        FootballCuboid("world", -2, 0, 4, -1, 3, 6),
        FootballCuboid("world", 11, 0, 4, 12, 3, 6),
        FootballLocation("world", 5.0, 1.4, 5.0)
    )
    private val settings = FootballBallSettings()
    private val playerId = UUID.randomUUID()

    @Test
    fun `catch accepts supported modes at exact body range and rejects spectator`() {
        val exact = FootballHoldRequest(
            playerId, "Player", "world", FootballLocation("world", 2.7, 1.0, 5.0),
            -90.0f, GameMode.CREATIVE, Material.BRUSH
        )
        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, exact, settings, null, null))
        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, exact.copy(gameMode = GameMode.SURVIVAL), settings, null, null))
        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, exact.copy(gameMode = GameMode.ADVENTURE), settings, null, null))
        assertFalse(FootballBallHolding.canCatch(field, field.ballSpawn, exact.copy(location = exact.location.copy(x = 2.69)), settings, null, null))
        assertFalse(FootballBallHolding.canCatch(field, field.ballSpawn, exact.copy(gameMode = GameMode.SPECTATOR), settings, null, null))
        assertFalse(FootballBallHolding.canCatch(field, field.ballSpawn, exact, settings.copy(holding = settings.holding.copy(enabled = false)), null, null))
    }

    @Test
    fun `catch rejection reasons distinguish range eligibility item occupancy and goal lock`() {
        val exact = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            FootballLocation("world", 2.7, 1.0, 5.0),
            0.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        assertEquals(null, FootballBallHolding.rejectReason(field, field.ballSpawn, exact, settings, null, null))
        assertEquals(
            FootballHoldRejectReason.OUT_OF_RANGE,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact.copy(location = exact.location.copy(x = 2.69)),
                settings,
                null,
                null
            )
        )
        assertEquals(
            FootballHoldRejectReason.PLAYER_INELIGIBLE,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact.copy(gameMode = GameMode.SPECTATOR),
                settings,
                null,
                null
            )
        )
        assertEquals(
            FootballHoldRejectReason.PLAYER_INELIGIBLE,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact.copy(world = "other", location = exact.location.copy(world = "other")),
                settings,
                null,
                null
            )
        )
        assertEquals(
            FootballHoldRejectReason.HOLDING_DISABLED,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact,
                settings.copy(holding = settings.holding.copy(enabled = false)),
                null,
                null
            )
        )
        assertEquals(
            FootballHoldRejectReason.REQUIRED_ITEM_MISMATCH,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact.copy(mainHandMaterial = Material.FEATHER),
                settings,
                null,
                null
            )
        )
        val holder = FootballBallHolder(UUID.randomUUID(), "Other", 7L, 3L)
        assertEquals(
            FootballHoldRejectReason.BALL_ALREADY_HELD,
            FootballBallHolding.rejectReason(field, field.ballSpawn, exact, settings, holder, null)
        )
        assertEquals(
            FootballHoldRejectReason.GOAL_LOCKED,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                exact,
                settings,
                null,
                FootballGoalLock(FootballScoringSide.RED, null, field.ballSpawn, 1L)
            )
        )
    }

    @Test
    fun `holding rejection feedback maps specific player causes and keeps operational fallback`() {
        assertEquals("ball_holding_too_far", FootballHoldFeedback.messageKey(FootballHoldRejectReason.OUT_OF_RANGE))
        assertEquals("ball_holding_occupied", FootballHoldFeedback.messageKey(FootballHoldRejectReason.BALL_ALREADY_HELD))
        assertEquals(
            "ball_holding_already_holding",
            FootballHoldFeedback.messageKey(FootballHoldRejectReason.PLAYER_ALREADY_HOLDING)
        )
        setOf(
            FootballHoldRejectReason.HOLDING_DISABLED,
            FootballHoldRejectReason.REQUIRED_ITEM_MISMATCH,
            FootballHoldRejectReason.PLAYER_INELIGIBLE,
            FootballHoldRejectReason.GOAL_LOCKED,
            FootballHoldRejectReason.BALL_UNAVAILABLE,
            FootballHoldRejectReason.TASK_UNAVAILABLE
        ).forEach { reason ->
            assertEquals("ball_holding_unavailable", FootballHoldFeedback.messageKey(reason), reason.name)
        }
    }

    @Test
    fun `hold eligibility neither checks nor mutates active kick cooldown`() {
        val request = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            FootballLocation("world", 2.7, 1.0, 5.0),
            0.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        val cooldowns = FootballKickCooldownState()
        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(
                playerId,
                100L,
                settings.shoot,
                Vector(),
                Vector(0.0, 0.03, 0.54)
            )
        )
        val globalUntil = cooldowns.globalUntil
        val playerUntil = cooldowns.playerUntil(playerId)

        assertEquals(null, FootballBallHolding.rejectReason(field, field.ballSpawn, request, settings, null, null))
        assertEquals(
            FootballHoldRejectReason.OUT_OF_RANGE,
            FootballBallHolding.rejectReason(
                field,
                field.ballSpawn,
                request.copy(location = request.location.copy(x = 2.69)),
                settings,
                null,
                null
            )
        )
        assertEquals(globalUntil, cooldowns.globalUntil)
        assertEquals(playerUntil, cooldowns.playerUntil(playerId))
        assertFalse(cooldowns.allowed(playerId, 101L))
    }

    @Test
    fun `lifecycle hold commit clears pending kicks after rejection gates without touching kick cooldown`() {
        val source = source("FootballBallLifecycleHolding.kt")
        val body = source
            .substringAfter("internal fun FootballBallLifecycleService.tryHoldImpl(")
            .substringBefore("\ninternal fun FootballBallLifecycleService.followHoldImpl(")
        val rejectionGate = body.indexOf("FootballBallHolding.rejectReason(")
        val clickClaim = body.indexOf("clickClaims.claim(")
        val generationCommit = body.indexOf("entry.generation = generations.next()")
        val pendingClear = body.indexOf("entry.shots.clear()")

        assertTrue(rejectionGate >= 0)
        assertTrue(clickClaim > rejectionGate)
        assertTrue(generationCommit > clickClaim)
        assertTrue(pendingClear > generationCommit)
        assertFalse(body.contains("kickCooldowns"))
    }

    @Test
    fun `successful throw alone extends player kick cooldown while release admission stays independent`() {
        val source = source("FootballBallLifecycleHolding.kt")
        val admission = source
            .substringAfter("internal fun FootballBallLifecycleService.requestReleaseImpl(")
            .substringBefore("\ninternal fun FootballBallLifecycleService.completeRelease(")
        val completion = source
            .substringAfter("internal fun FootballBallLifecycleService.completeRelease(")
        val lifecycleGate = completion.indexOf("FootballBallHolding.accepts")
        val throwGate = completion.indexOf("request.action == FootballReleaseAction.THROW")
        val cooldownCommit = completion.indexOf("entry.kickCooldowns.extendPlayer")
        val generationCommit = completion.indexOf("entry.generation = generations.next()")

        assertFalse(admission.contains("kickCooldowns"))
        assertTrue(lifecycleGate >= 0)
        assertTrue(throwGate > lifecycleGate)
        assertTrue(cooldownCommit > throwGate)
        assertTrue(generationCommit > cooldownCommit)
        assertTrue(completion.contains("attempt.settings.shoot.playerCooldownTicks"))
    }

    @Test
    fun `right click listener rejects offhand and paired path before reading inventory`() {
        val source = source("FootballBallListener.kt")
        val body = source
            .substringAfter("private fun handleRightClick(")
            .substringBefore("\n    private fun requestKick(")
        val handGate = body.indexOf("if (event.hand != EquipmentSlot.HAND) return")
        val pathClaim = body.indexOf("rightClickDeduplicator.begin(")
        val pairedReturn = body.indexOf(") ?: return", pathClaim)
        val inventoryRead = body.indexOf("event.player.inventory.itemInMainHand.type")

        assertTrue(handGate >= 0)
        assertTrue(pathClaim > handGate)
        assertTrue(pairedReturn > pathClaim)
        assertTrue(inventoryRead > pairedReturn)
    }

    @Test
    fun `football entity paths deduplicate before held place while other right clicks still place`() {
        val source = source("FootballBallListener.kt")
        val interactBody = source
            .substringAfter("fun onInteract(event: PlayerInteractEvent)")
            .substringBefore("\n    @EventHandler")
        val entityBody = source
            .substringAfter("fun onInteractEntity(event: PlayerInteractEntityEvent)")
            .substringBefore("\n    @EventHandler")
        val interactAtBody = source
            .substringAfter("fun onInteractAtEntity(event: PlayerInteractAtEntityEvent)")
            .substringBefore("\n    @EventHandler")

        assertTrue(interactBody.contains("Action.RIGHT_CLICK_AIR"))
        assertTrue(interactBody.contains("Action.RIGHT_CLICK_BLOCK"))
        assertTrue(interactBody.contains("FootballReleaseAction.PLACE"))
        assertTrue(interactBody.contains("setUseInteractedBlock(Event.Result.DENY)"))
        assertTrue(interactBody.contains("setUseItemInHand(Event.Result.DENY)"))
        listOf(interactAtBody, entityBody).forEach { body ->
            val ballGate = body.indexOf("module.isBallHitbox(event.rightClicked)")
            val pairedPath = body.indexOf("handleRightClick(event")
            val placeFallback = body.indexOf("releaseHeldBallOnRightClick")
            assertTrue(ballGate >= 0)
            assertTrue(pairedPath > ballGate)
            assertTrue(placeFallback > pairedPath)
        }
    }

    @Test
    fun `catch follows ordinary and out of play eligibility and accepts only one holder`() {
        val spectatorArea = FootballLocation("world", -4.0, 1.0, -4.0)
        val ball = spectatorArea.copy(y = 1.4)
        val request = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            spectatorArea,
            0.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        assertFalse(FootballBallHolding.canCatch(field, ball, request, settings, null, null))
        assertTrue(FootballBallHolding.canCatch(field, ball, request, settings, null, null, allowTotalArea = true))

        val holder = FootballBallHolder(playerId, "Player", 7L, 3L)
        assertFalse(FootballBallHolding.canCatch(field, ball, request, settings, holder, null, allowTotalArea = true))
        assertFalse(FootballBallHolding.canCatch(
            field, ball, request, settings, null,
            FootballGoalLock(FootballScoringSide.RED, null, ball, 1L), allowTotalArea = true
        ))
    }

    @Test
    fun `held center uses yaw only and configured overhead offsets`() {
        val player = FootballLocation("world", 10.0, 64.0, 20.0)
        val north = FootballBallHolding.center(player, 180.0f, settings.holding)
        val east = FootballBallHolding.center(player, -90.0f, settings.holding)
        assertEquals(10.0, north.x, 1.0e-9)
        assertEquals(19.3, north.z, 1.0e-9)
        assertEquals(66.2, north.y, 1.0e-9)
        assertTrue(north.y - settings.radius >= player.y + settings.movement.playerHeight)
        assertEquals(10.7, east.x, 1.0e-9)
        assertEquals(20.0, east.z, 1.0e-9)
    }

    @Test
    fun `split controls require configured main hand item while legacy mode ignores it`() {
        val location = FootballLocation("world", 3.2, 1.0, 5.0)
        val brushRequest = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            location,
            0.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        val featherRequest = brushRequest.copy(mainHandMaterial = Material.FEATHER)

        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, brushRequest, settings, null, null))
        assertFalse(FootballBallHolding.canCatch(field, field.ballSpawn, featherRequest, settings, null, null))

        val featherSettings = settings.copy(
            holding = settings.holding.copy(requiredItem = Material.FEATHER)
        )
        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, featherRequest, featherSettings, null, null))
        assertFalse(FootballBallHolding.canCatch(field, field.ballSpawn, brushRequest, featherSettings, null, null))

        val legacy = featherSettings.copy(
            shoot = featherSettings.shoot.copy(splitControlsEnabled = false)
        )
        assertTrue(FootballBallHolding.canCatch(field, field.ballSpawn, brushRequest, legacy, null, null))
    }

    @Test
    fun `release clearance rejects intersecting collision and accepts open space`() {
        val center = FootballLocation("world", 5.0, 1.4, 5.0)
        assertTrue(FootballBallHolding.releaseClear(center, settings.radius, emptyList()))
        assertFalse(FootballBallHolding.releaseClear(
            center, settings.radius,
            listOf(BoundingBox(4.9, 1.0, 4.9, 5.1, 2.0, 5.1))
        ))
    }

    @Test
    fun `overhead release clearance rejects a low ceiling and remains retryable in open space`() {
        val player = FootballLocation("world", 5.0, 64.0, 5.0)
        val overhead = FootballBallHolding.center(player, 0.0f, settings.holding)
        val lowCeiling = BoundingBox(4.5, 65.8, 5.2, 5.5, 66.8, 6.2)

        assertFalse(FootballBallHolding.releaseClear(overhead, settings.radius, listOf(lowCeiling)))
        assertTrue(FootballBallHolding.releaseClear(overhead, settings.radius, emptyList()))
    }

    @Test
    fun `hold lease rejects stale generation token and player`() {
        val holder = FootballBallHolder(playerId, "Player", 8L, 4L)
        val lease = FootballHoldLease(field.id, 8L, 4L, playerId)
        assertTrue(FootballBallHolding.accepts(8L, holder, lease))
        assertFalse(FootballBallHolding.accepts(9L, holder, lease))
        assertFalse(FootballBallHolding.accepts(8L, holder.copy(token = 5L), lease))
        assertFalse(FootballBallHolding.accepts(8L, holder.copy(playerId = UUID.randomUUID()), lease))
    }

    @Test
    fun `held controller and out of play progress retain holder attribution`() {
        val controller = FootballController(playerId, "Player", FootballTouchKind.HOLD)
        assertEquals(playerId, controller.playerId)
        assertEquals(FootballTouchKind.HOLD, controller.kind)
        assertEquals(1, FootballRecoveryPolicy.nextOutOfPlayTicks(0, true))
        assertEquals(0, FootballRecoveryPolicy.nextOutOfPlayTicks(20, false))
    }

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
