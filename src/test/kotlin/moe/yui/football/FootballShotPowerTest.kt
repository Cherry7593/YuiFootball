package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballShotPowerTest {
    private val settings = FootballBallSettings()

    @Test
    fun `only first two user visible hotbar slots select distinct levels`() {
        assertEquals(FootballKickLevel.ONE, FootballKickLevelRules.select(0))
        assertEquals(FootballKickLevel.TWO, FootballKickLevelRules.select(1))
        (2..8).forEach { assertEquals(FootballKickLevel.ONE, FootballKickLevelRules.select(it)) }
        assertEquals(FootballKickLevel.ONE, FootballKickLevelRules.select(-1))
        assertEquals(FootballKickLevel.ONE, FootballKickLevelRules.select(9))
    }

    @Test
    fun `split controls resolve all four default action profiles`() {
        assertEquals(
            FootballShotImpulse(0.54, 0.03),
            FootballKickImpulseRules.resolve(settings.shoot, FootballKickAction.PASS, 0)
        )
        assertEquals(
            FootballShotImpulse(0.72, 0.05),
            FootballKickImpulseRules.resolve(settings.shoot, FootballKickAction.PASS, 1)
        )
        assertEquals(
            FootballShotImpulse(0.98, 0.55),
            FootballKickImpulseRules.resolve(settings.shoot, FootballKickAction.POWER_SHOT, 0)
        )
        assertEquals(
            FootballShotImpulse(1.10, 0.68),
            FootballKickImpulseRules.resolve(settings.shoot, FootballKickAction.POWER_SHOT, 1)
        )
        assertEquals(
            FootballShotImpulse(0.54, 0.03),
            FootballKickImpulseRules.resolve(settings.shoot, FootballKickAction.PASS, 8)
        )
    }

    @Test
    fun `pass and power shot are yaw based additive and retain vertical velocity`() {
        val northPass = FootballBallPhysics.addShot(
            Vector(0.1, 0.2, 0.3),
            0.0f,
            settings,
            FootballKickAction.PASS,
            0
        )
        assertEquals(0.1, northPass.x, 1.0e-9)
        assertEquals(0.23, northPass.y, 1.0e-9)
        assertEquals(0.84, northPass.z, 1.0e-9)

        val eastPower = FootballBallPhysics.addShot(
            Vector(),
            90.0f,
            settings,
            FootballKickAction.POWER_SHOT,
            1
        )
        assertEquals(-1.10, eastPower.x, 1.0e-9)
        assertEquals(0.68, eastPower.y, 1.0e-9)
        assertEquals(0.0, eastPower.z, 1.0e-9)

        val southPower = FootballBallPhysics.addShot(
            Vector(0.2, 0.1, 0.3),
            180.0f,
            settings,
            FootballKickAction.POWER_SHOT,
            0
        )
        assertEquals(0.2, southPower.x, 1.0e-9)
        assertEquals(0.65, southPower.y, 1.0e-9)
        assertEquals(-0.68, southPower.z, 1.0e-9)
    }

    @Test
    fun `shot application keeps upward and total speed limits and zero impulse is unchanged`() {
        val upwardLimited = settings.copy(
            physics = settings.physics.copy(maxSpeed = 10.0, maxUpwardSpeed = 0.5)
        )
        val upward = FootballBallPhysics.addShot(
            Vector(),
            0.0f,
            upwardLimited,
            FootballKickAction.POWER_SHOT,
            1
        )
        assertEquals(0.5, upward.y, 1.0e-9)

        val totalLimited = settings.copy(
            physics = settings.physics.copy(maxSpeed = 0.25, maxUpwardSpeed = 2.0)
        )
        val limited = FootballBallPhysics.addShot(
            Vector(),
            0.0f,
            totalLimited,
            FootballKickAction.POWER_SHOT,
            1
        )
        assertEquals(0.25, limited.length(), 1.0e-9)

        val zeroProfile = FootballKickProfile(FootballShotImpulse(0.0, 0.0), FootballShotImpulse(0.0, 0.0))
        val zeroSettings = totalLimited.copy(
            shoot = totalLimited.shoot.copy(pass = zeroProfile, powerShot = zeroProfile)
        )
        val alreadyFast = Vector(1.0, 0.0, 0.0)
        assertEquals(
            alreadyFast,
            FootballBallPhysics.addShot(alreadyFast, 0.0f, zeroSettings, FootballKickAction.PASS, 0)
        )
    }

    @Test
    fun `legacy mode restores old slot multipliers independent of action`() {
        val legacy = settings.copy(shoot = settings.shoot.copy(splitControlsEnabled = false))
        FootballKickAction.entries.forEach { action ->
            val full = FootballKickImpulseRules.resolve(legacy.shoot, action, 0)
            val reduced = FootballKickImpulseRules.resolve(legacy.shoot, action, 1)
            assertEquals(0.90, full.horizontal, 1.0e-9)
            assertEquals(0.42, full.vertical, 1.0e-9)
            assertEquals(0.54, reduced.horizontal, 1.0e-9)
            assertEquals(0.189, reduced.vertical, 1.0e-9)
        }

        val reduced = FootballBallPhysics.addShot(
            Vector(),
            0.0f,
            legacy,
            FootballKickAction.POWER_SHOT,
            1
        )
        assertEquals(0.54, reduced.z, 1.0e-9)
        assertEquals(0.189, reduced.y, 1.0e-9)
    }

    @Test
    fun `missing kick profiles keep each action and level default`() {
        val config = YamlConfiguration()
        assertEquals(settings.shoot.pass, config.loadKickProfile("shoot.pass", settings.shoot.pass))
        assertEquals(settings.shoot.powerShot, config.loadKickProfile("shoot.power-shot", settings.shoot.powerShot))
    }

    @Test
    fun `partial kick profiles default each component and clamp the applied shot`() {
        val config = YamlConfiguration().apply { loadFromString("""
            shoot:
              pass:
                level-1: {horizontal-impulse: .NaN}
                level-2: {vertical-impulse: -1}
              power-shot:
                level-1: {vertical-impulse: 4}
                level-2: {horizontal-impulse: 6, vertical-impulse: .inf}
        """.trimIndent()) }
        val shoot = settings.shoot.copy(
            pass = config.loadKickProfile("shoot.pass", settings.shoot.pass),
            powerShot = config.loadKickProfile("shoot.power-shot", settings.shoot.powerShot)
        )
        assertEquals(FootballShotImpulse(0.54, 0.03), shoot.pass.levelOne)
        assertEquals(FootballShotImpulse(0.72, 0.0), shoot.pass.levelTwo)
        assertEquals(FootballShotImpulse(0.98, 3.0), shoot.powerShot.levelOne)
        val impulse = FootballBallPhysics.shotImpulse(-135f, shoot, FootballKickAction.POWER_SHOT, 1)
        assertEquals(5.0 / kotlin.math.sqrt(2.0), impulse.x, 1.0e-9)
        assertEquals(0.68, impulse.y, 1.0e-9)
        assertEquals(-5.0 / kotlin.math.sqrt(2.0), impulse.z, 1.0e-9)
    }

    @Test
    fun `kick configuration clamps finite values and safely parses required material`() {
        assertEquals(0.54, FootballNumericConfigRules.bounded(Double.NaN, 0.54, 0.0, 5.0))
        assertEquals(0.54, FootballNumericConfigRules.bounded(Double.POSITIVE_INFINITY, 0.54, 0.0, 5.0))
        assertEquals(0.0, FootballNumericConfigRules.bounded(-1.0, 0.54, 0.0, 5.0))
        assertEquals(5.0, FootballNumericConfigRules.bounded(6.0, 0.54, 0.0, 5.0))
        assertEquals(3.0, FootballNumericConfigRules.bounded(3.0, 0.55, 0.0, 3.0))
        assertEquals(2.25, FootballNumericConfigRules.bounded(2.25, 0.55, 0.0, 3.0))

        val usableItem: (Material) -> Boolean = { material -> material != Material.AIR && material != Material.WATER }
        listOf(null, "", "   ", "NOT_A_MATERIAL", "AIR", "WATER").forEach { raw ->
            assertEquals(Material.BRUSH, FootballKickConfigRules.requiredItem(raw, usableItem), "raw=$raw")
        }
        assertEquals(Material.FEATHER, FootballKickConfigRules.requiredItem("FEATHER", usableItem))
        assertEquals(Material.FEATHER, FootballKickConfigRules.requiredItem("  minecraft:feather  ", usableItem))
    }

    @Test
    fun `right click policy separates main hand required item pass disabled holding and legacy mode`() {
        assertEquals(
            FootballRightClickDecision.CANCEL_ONLY,
            FootballKickInputPolicy.decide(true, true, false, Material.BRUSH, Material.BRUSH)
        )
        assertEquals(
            FootballRightClickDecision.REQUIRED_ITEM_HOLD,
            FootballKickInputPolicy.decide(true, true, true, Material.BRUSH, Material.BRUSH)
        )
        assertEquals(
            FootballRightClickDecision.PASS,
            FootballKickInputPolicy.decide(true, true, true, Material.FEATHER, Material.BRUSH)
        )
        assertEquals(
            FootballRightClickDecision.PASS,
            FootballKickInputPolicy.decide(true, false, true, Material.BRUSH, Material.BRUSH)
        )
        assertEquals(
            FootballRightClickDecision.LEGACY_HOLD,
            FootballKickInputPolicy.decide(false, false, true, Material.FEATHER, Material.BRUSH)
        )
        assertEquals(
            FootballRightClickDecision.CANCEL_ONLY,
            FootballKickInputPolicy.decide(false, true, false, Material.BRUSH, Material.BRUSH)
        )
        assertEquals(FootballRightClickAction.PASS, FootballRightClickDecision.PASS.action())
        assertEquals(FootballRightClickAction.HOLD, FootballRightClickDecision.REQUIRED_ITEM_HOLD.action())
        assertEquals(FootballRightClickAction.HOLD, FootballRightClickDecision.LEGACY_HOLD.action())
        assertNull(FootballRightClickDecision.CANCEL_ONLY.action())
    }

    @Test
    fun `shot hold and release requests preserve click time action item yaw and slot snapshots`() {
        val playerId = UUID.randomUUID()
        val location = FootballLocation("world", 1.0, 2.0, 3.0)
        val shot = FootballShotRequest(
            playerId,
            "Player",
            "world",
            location,
            37.0f,
            GameMode.CREATIVE,
            123L,
            FootballKickAction.PASS,
            1
        )
        val hold = FootballHoldRequest(
            playerId,
            "Player",
            "world",
            location,
            -20.0f,
            GameMode.SURVIVAL,
            Material.BRUSH
        )
        val release = FootballReleaseRequest(
            playerId,
            "world",
            91.0f,
            GameMode.CREATIVE,
            1,
            FootballReleaseAction.THROW
        )
        val place = release.copy(yaw = 0.0f, hotbarSlot = 0, action = FootballReleaseAction.PLACE)

        assertEquals(FootballKickAction.PASS, shot.action)
        assertEquals(1, shot.hotbarSlot)
        assertEquals(37.0f, shot.yaw)
        assertEquals(123L, shot.requestedAtMillis)
        assertEquals(Material.BRUSH, hold.mainHandMaterial)
        assertEquals(-20.0f, hold.yaw)
        assertEquals(1, release.hotbarSlot)
        assertEquals(91.0f, release.yaw)
        assertEquals(FootballReleaseAction.THROW, release.action)
        assertEquals(FootballReleaseAction.PLACE, place.action)
        assertEquals(shot, shot.copy())
        assertEquals(hold, hold.copy())
        assertEquals(release, release.copy())
    }

    @Test
    fun `place release is zero velocity hold attribution and silent while throw keeps shot policy`() {
        val playerId = UUID.randomUUID()
        val place = FootballReleaseRequest(
            playerId,
            "world",
            143.0f,
            GameMode.SURVIVAL,
            1,
            FootballReleaseAction.PLACE
        )
        val thrown = place.copy(action = FootballReleaseAction.THROW)

        assertEquals(Vector(), FootballReleasePolicy.velocity(place, settings))
        assertEquals(FootballTouchKind.HOLD, FootballReleasePolicy.touchKind(place.action))
        assertFalse(FootballReleasePolicy.playsKickSound(place.action))
        assertNotEquals(Vector(), FootballReleasePolicy.velocity(thrown, settings))
        assertEquals(FootballTouchKind.SHOT, FootballReleasePolicy.touchKind(thrown.action))
        assertTrue(FootballReleasePolicy.playsKickSound(thrown.action))
    }

    @Test
    fun `right and left kicks share personal and global cooldown without cross player leakage`() {
        val firstPlayer = UUID.randomUUID()
        val secondPlayer = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        val before = Vector()
        val afterPass = Vector(0.0, 0.03, 0.54)
        val afterPower = Vector(0.0, 0.55, 0.98)

        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(firstPlayer, 100L, settings.shoot, before, afterPass)
        )
        assertEquals(100L, cooldowns.globalUntil)
        assertEquals(1100L, cooldowns.playerUntil(firstPlayer))
        assertEquals(
            FootballKickCooldownResult.PlayerCooldown(1L),
            cooldowns.consumeIfAllowedAndChanged(firstPlayer, 1099L, settings.shoot, before, afterPower)
        )
        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(firstPlayer, 1100L, settings.shoot, before, afterPower)
        )
        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(secondPlayer, 1100L, settings.shoot, before, afterPower)
        )
        assertEquals(2100L, cooldowns.playerUntil(secondPlayer))
        assertTrue(cooldowns.allowed(firstPlayer, 2100L))
        assertFalse(cooldowns.allowed(secondPlayer, 2099L))
        assertTrue(cooldowns.allowed(secondPlayer, 2100L))
    }

    @Test
    fun `positive administrator global cooldown remains structured and compatible`() {
        val firstPlayer = UUID.randomUUID()
        val secondPlayer = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        val configured = settings.shoot.copy(globalCooldownTicks = 2L)
        val before = Vector()
        val after = Vector(0.0, 0.03, 0.54)

        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(firstPlayer, 100L, configured, before, after)
        )
        assertEquals(
            FootballKickCooldownResult.GlobalCooldown(1L),
            cooldowns.consumeIfAllowedAndChanged(secondPlayer, 199L, configured, before, after)
        )
        assertEquals(
            FootballKickCooldownResult.PlayerCooldown(900L),
            cooldowns.consumeIfAllowedAndChanged(firstPlayer, 200L, configured, before, after)
        )
        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(secondPlayer, 200L, configured, before, after)
        )
    }

    @Test
    fun `failed or unchanged kicks do not consume extend or leak cooldown state`() {
        val playerId = UUID.randomUUID()
        val cooldowns = FootballKickCooldownState()
        val before = Vector(0.1, 0.2, 0.3)

        assertEquals(
            FootballKickCooldownResult.NoVelocityChange,
            cooldowns.consumeIfAllowedAndChanged(playerId, 100L, settings.shoot, before, before.clone())
        )
        assertEquals(0L, cooldowns.globalUntil)
        assertEquals(0L, cooldowns.playerUntil(playerId))

        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(playerId, 100L, settings.shoot, before, Vector(0.1, 0.23, 0.84))
        )
        val globalUntil = cooldowns.globalUntil
        val playerUntil = cooldowns.playerUntil(playerId)
        assertEquals(
            FootballKickCooldownResult.PlayerCooldown(950L),
            cooldowns.consumeIfAllowedAndChanged(playerId, 150L, settings.shoot, before, Vector(0.1, 0.75, 1.28))
        )
        assertEquals(globalUntil, cooldowns.globalUntil)
        assertEquals(playerUntil, cooldowns.playerUntil(playerId))

        cooldowns.removePlayer(playerId)
        assertEquals(0L, cooldowns.playerUntil(playerId))
        assertTrue(cooldowns.allowed(playerId, globalUntil))
        cooldowns.clear()
        assertEquals(0L, cooldowns.globalUntil)
    }

    @Test
    fun `cooldown pruning removes expired players and preserves future expiry`() {
        val expired = UUID.randomUUID()
        val future = UUID.randomUUID()
        val zeroGlobalSettings = settings.shoot.copy(globalCooldownTicks = 0L)
        val cooldowns = FootballKickCooldownState()
        val before = Vector()
        val after = Vector(0.0, 0.03, 0.54)

        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(expired, 0L, zeroGlobalSettings, before, after)
        )
        assertEquals(
            FootballKickCooldownResult.Applied,
            cooldowns.consumeIfAllowedAndChanged(future, 100L, zeroGlobalSettings, before, after)
        )
        cooldowns.pruneExpired(1000L)
        assertEquals(0L, cooldowns.playerUntil(expired))
        assertEquals(1100L, cooldowns.playerUntil(future))
    }

    @Test
    fun `shot queue deduplicates players stays bounded and permits poll reoffer remove and clear`() {
        val hitboxId = UUID.randomUUID()
        val first = accepted(request(UUID.randomUUID(), FootballKickAction.PASS, 0), hitboxId)
        val duplicate = first.copy(request = first.request.copy(action = FootballKickAction.POWER_SHOT, hotbarSlot = 1))
        val second = accepted(request(UUID.randomUUID(), FootballKickAction.POWER_SHOT, 1), hitboxId)
        val third = accepted(request(UUID.randomUUID(), FootballKickAction.PASS, 0), hitboxId)
        val queue = FootballAcceptedShotQueue(maximumSize = 2)

        assertTrue(queue.offer(first))
        assertFalse(queue.offer(duplicate))
        assertTrue(queue.offer(second))
        assertFalse(queue.offer(third))
        assertEquals(2, queue.size)

        assertEquals(first, queue.poll())
        assertTrue(queue.offer(duplicate))
        assertEquals(second, queue.poll())
        assertEquals(duplicate, queue.poll())
        assertNull(queue.poll())
        assertFalse(queue.isNotEmpty)

        assertTrue(queue.offer(first))
        assertTrue(queue.offer(second))
        queue.removePlayer(first.request.playerId)
        assertEquals(1, queue.size)
        assertTrue(queue.offer(first))
        queue.clear()
        assertEquals(0, queue.size)
        assertFalse(queue.isNotEmpty)
        assertTrue(queue.offer(first))
    }

    @Test
    fun `right click deduplicator rejects parent child pairs before accepting actions in either order`() {
        val playerId = UUID.randomUUID()
        val entityId = UUID.randomUUID()
        val deduplicator = FootballRightClickDeduplicator()

        val atFirst = deduplicator.begin(
            playerId,
            entityId,
            10,
            FootballRightClickEventPath.INTERACT_AT
        )
        assertTrue(atFirst != null && deduplicator.accept(atFirst, FootballRightClickAction.PASS))
        assertNull(
            deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY)
        )

        val entityFirst = deduplicator.begin(
            playerId,
            entityId,
            11,
            FootballRightClickEventPath.INTERACT_ENTITY
        )
        assertTrue(entityFirst != null && deduplicator.accept(entityFirst, FootballRightClickAction.HOLD))
        assertNull(
            deduplicator.begin(playerId, entityId, 11, FootballRightClickEventPath.INTERACT_AT)
        )
    }

    @Test
    fun `right click deduplicator accepts pass then hold but rejects repeated action in one tick`() {
        val playerId = UUID.randomUUID()
        val entityId = UUID.randomUUID()
        val deduplicator = FootballRightClickDeduplicator()

        val pass = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(pass != null && deduplicator.accept(pass, FootballRightClickAction.PASS))
        assertNull(deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY))

        val hold = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(hold != null && deduplicator.accept(hold, FootballRightClickAction.HOLD))
        assertNull(deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY))

        val duplicatePass = deduplicator.begin(
            playerId,
            entityId,
            10,
            FootballRightClickEventPath.INTERACT_AT
        )
        assertTrue(duplicatePass != null)
        assertFalse(deduplicator.accept(duplicatePass, FootballRightClickAction.PASS))
        assertNull(deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY))
    }

    @Test
    fun `right click deduplicator also accepts hold then pass in one tick`() {
        val playerId = UUID.randomUUID()
        val entityId = UUID.randomUUID()
        val deduplicator = FootballRightClickDeduplicator()

        val hold = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY)
        assertTrue(hold != null && deduplicator.accept(hold, FootballRightClickAction.HOLD))
        assertNull(deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT))

        val pass = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_ENTITY)
        assertTrue(pass != null && deduplicator.accept(pass, FootballRightClickAction.PASS))
        assertNull(deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT))
    }

    @Test
    fun `right click deduplicator isolates players balls ticks stale claims and lifecycle cleanup`() {
        val playerId = UUID.randomUUID()
        val otherPlayerId = UUID.randomUUID()
        val entityId = UUID.randomUUID()
        val otherEntityId = UUID.randomUUID()
        val deduplicator = FootballRightClickDeduplicator()

        val stale = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT)
        val current = deduplicator.begin(playerId, entityId, 10, FootballRightClickEventPath.INTERACT_AT)
        requireNotNull(stale)
        requireNotNull(current)
        assertFalse(deduplicator.accept(stale, FootballRightClickAction.PASS))
        assertTrue(deduplicator.accept(current, FootballRightClickAction.PASS))

        val otherBall = deduplicator.begin(playerId, otherEntityId, 10, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(otherBall != null && deduplicator.accept(otherBall, FootballRightClickAction.PASS))
        val originalBallAgain = deduplicator.begin(
            playerId,
            entityId,
            10,
            FootballRightClickEventPath.INTERACT_AT
        )
        assertTrue(originalBallAgain != null)
        assertFalse(deduplicator.accept(originalBallAgain, FootballRightClickAction.PASS))
        val nextTick = deduplicator.begin(playerId, entityId, 11, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(nextTick != null && deduplicator.accept(nextTick, FootballRightClickAction.PASS))
        val otherPlayer = deduplicator.begin(
            otherPlayerId,
            entityId,
            11,
            FootballRightClickEventPath.INTERACT_AT
        )
        assertTrue(otherPlayer != null && deduplicator.accept(otherPlayer, FootballRightClickAction.PASS))

        deduplicator.removePlayer(playerId)
        val afterQuit = deduplicator.begin(playerId, entityId, 11, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(afterQuit != null && deduplicator.accept(afterQuit, FootballRightClickAction.PASS))
        deduplicator.clear()
        val afterReload = deduplicator.begin(otherPlayerId, entityId, 11, FootballRightClickEventPath.INTERACT_AT)
        assertTrue(afterReload != null && deduplicator.accept(afterReload, FootballRightClickAction.PASS))
    }

    @Test
    fun `right click deduplicator bounds per player entity state and resets it on next tick`() {
        val playerId = UUID.randomUUID()
        val deduplicator = FootballRightClickDeduplicator()

        repeat(8) {
            val claim = deduplicator.begin(
                playerId,
                UUID.randomUUID(),
                10,
                FootballRightClickEventPath.INTERACT_AT
            )
            assertTrue(claim != null && deduplicator.accept(claim, FootballRightClickAction.PASS))
        }
        assertNull(
            deduplicator.begin(playerId, UUID.randomUUID(), 10, FootballRightClickEventPath.INTERACT_AT)
        )
        val nextTick = deduplicator.begin(
            playerId,
            UUID.randomUUID(),
            11,
            FootballRightClickEventPath.INTERACT_AT
        )
        assertTrue(nextTick != null && deduplicator.accept(nextTick, FootballRightClickAction.PASS))
    }

    private fun request(playerId: UUID, action: FootballKickAction, hotbarSlot: Int): FootballShotRequest =
        FootballShotRequest(
            playerId = playerId,
            playerName = "Player",
            world = "world",
            location = FootballLocation("world", 1.0, 2.0, 3.0),
            yaw = 0.0f,
            gameMode = GameMode.SURVIVAL,
            requestedAtMillis = 1L,
            action = action,
            hotbarSlot = hotbarSlot
        )

    private fun accepted(request: FootballShotRequest, hitboxId: UUID): FootballAcceptedShot =
        FootballAcceptedShot(
            request,
            generation = 7L,
            acceptedBallCenter = FootballLocation("world", 1.0, 2.0, 3.0),
            hitboxId = hitboxId
        )
}
