package moe.yui.football

import org.bukkit.GameMode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballModelsTest {
    @Test fun `field ids are stable lowercase names`() {
        assertNotNull(FootballFieldId.parse("main_field-1"))
        assertNull(FootballFieldId.parse("Main")); assertNull(FootballFieldId.parse("bad id"))
    }

    @Test fun `cuboids contain half-open locations and allow adjacent totals`() {
        val a = FootballCuboid("world", 0, 0, 0, 9, 9, 9)
        val b = FootballCuboid("world", 10, 0, 0, 19, 9, 9)
        assertTrue(a.contains(FootballLocation("world", 9.999, 1.0, 1.0)))
        assertFalse(a.contains(FootballLocation("world", 10.0, 1.0, 1.0)))
        assertFalse(a.overlapsVolume(b))
    }

    @Test fun `complete field validates opposite goals containment and spawn`() {
        assertTrue(FootballFieldValidator.validate(field()).valid)
        val invalid = field().copy(ballSpawn = FootballLocation("world", -1.0, 1.0, 5.0))
        assertTrue(FootballFieldValidator.validate(invalid).errors.contains("spawn-outside-play"))
    }

    @Test fun `overlapping total reports conflicting id`() {
        val first = field("first")
        val second = field("second")
        assertEquals(listOf("total-overlap:first"), FootballFieldValidator.validate(second, listOf(first)).errors)
    }

    @Test fun `goals do not require play axis alignment`() {
        val highGoal = field().blueGoal.copy(minY = 6, maxY = 7)
        assertTrue(FootballFieldValidator.validate(field().copy(blueGoal = highGoal)).valid)
    }

    @Test fun `locator and effect policy use total and active areas separately`() {
        val field = field().copy(enabled = true)
        val thirdBlock = FootballLocation("world", -3.0, 1.0, 2.0)
        val fourthBlock = FootballLocation("world", -4.0, 1.0, 2.0)
        val remainingSpectator = FootballLocation("world", -5.0, 1.0, 2.0)
        val widerField = field.copy(totalArea = field.totalArea.copy(minX = -6))
        assertEquals(widerField, FootballFieldLocator.locate(listOf(widerField), remainingSpectator))
        assertTrue(FootballEffectPolicy.eligible(widerField, thirdBlock, true))
        assertFalse(FootballEffectPolicy.eligible(widerField, fourthBlock, true))
        assertFalse(FootballEffectPolicy.eligible(widerField, remainingSpectator, true))
        assertTrue(FootballEffectPolicy.eligible(field, field.ballSpawn, true))
        assertFalse(FootballEffectPolicy.eligible(field, field.ballSpawn, false))
    }

    @Test fun `active area config accepts whole block margins and rejects unsafe values`() {
        assertEquals(0, FootballActiveAreaConfigRules.horizontalMargin(0.0))
        assertEquals(3, FootballActiveAreaConfigRules.horizontalMargin(3.0))
        assertEquals(32, FootballActiveAreaConfigRules.horizontalMargin(32.0))
        listOf(-1.0, 2.5, 33.0, Double.NaN, Double.POSITIVE_INFINITY).forEach { invalid ->
            assertEquals(3, FootballActiveAreaConfigRules.horizontalMargin(invalid))
        }
    }

    @Test fun `active area expands xz by three uses total height and clips to total`() {
        val field = field().copy(
            enabled = true,
            totalArea = FootballCuboid("world", -2, -3, -6, 24, 9, 16)
        )
        val settings = FootballActiveAreaSettings(3)

        assertTrue(FootballActiveAreaPolicy.contains(field, FootballLocation("world", -2.0, -3.0, -3.0), settings))
        assertTrue(FootballActiveAreaPolicy.contains(field, FootballLocation("world", 23.999, 9.999, 13.999), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballLocation("world", 24.0, 1.0, 14.0), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballLocation("world", 0.0, 10.0, 0.0), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballLocation("other", 0.0, 1.0, 0.0), settings))

        assertTrue(FootballActiveAreaPolicy.contains(field, FootballBlockPoint("world", -2, -3, -3), settings))
        assertTrue(FootballActiveAreaPolicy.contains(field, FootballBlockPoint("world", 23, 9, 13), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballBlockPoint("world", 24, 9, 14), settings))
    }

    @Test fun `integer limits in field files do not wrap overlap or protection boundaries`() {
        val area = FootballCuboid("world", Int.MIN_VALUE, 0, Int.MIN_VALUE, Int.MAX_VALUE, 6, Int.MAX_VALUE)
        val field = field().copy(totalArea = area, playArea = area, enabled = true, buffs = FootballFieldBuffs(true))
        assertTrue(area.overlapsVolume(field.redGoal))
        assertTrue(field.redGoal.overlapsVolume(area))
        assertTrue(FootballBlockBreakProtectionPolicy.isProtected(field, FootballBlockPoint("world", 1, 3, 1)))
        assertTrue(FootballActiveAreaPolicy.contains(field, FootballLocation("world", Int.MAX_VALUE + 0.5, 3.0, 1.0)))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballLocation("world", Int.MAX_VALUE + 1.0, 3.0, 1.0)))
    }

    @Test fun `zero active margin keeps play area plus explicit goals`() {
        val field = field().copy(enabled = true)
        val settings = FootballActiveAreaSettings(0)

        assertTrue(FootballActiveAreaPolicy.contains(field, field.ballSpawn, settings))
        assertTrue(FootballActiveAreaPolicy.contains(field, FootballLocation("world", -0.5, 1.0, 5.0), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballLocation("world", -1.0, 1.0, 2.0), settings))
        assertFalse(FootballActiveAreaPolicy.contains(field, FootballBlockPoint("world", -1, 1, 2), settings))
    }

    @Test fun `match audience includes spectator stands above and below total area height`() {
        val field = field().copy(enabled = true)
        assertTrue(FootballMatchAudiencePolicy.contains(field, FootballLocation("world", -2.0, 80.0, 5.0)))
        assertTrue(FootballMatchAudiencePolicy.contains(field, FootballLocation("world", 5.0, -40.0, 5.0)))
        assertFalse(FootballMatchAudiencePolicy.contains(field, FootballLocation("world", 24.0, 1.0, 5.0)))
        assertFalse(FootballMatchAudiencePolicy.contains(field, FootballLocation("other", 5.0, 1.0, 5.0)))
    }

    @Test fun `locators break matching field ties by id regardless of input order`() {
        val first = field("a")
        val second = field("z")
        val fields = listOf(second, first)
        assertEquals(first, FootballFieldLocator.locate(fields, first.ballSpawn))
        val above = first.ballSpawn.copy(y = 100.0)
        assertNull(FootballFieldLocator.locate(fields, above))
        assertEquals(first, FootballMatchAudiencePolicy.locate(fields, above))
    }

    @Test fun `match audience selects the vertically nearest stacked field`() {
        val lower = field("lower").copy(enabled = true)
        val upper = field("upper").copy(
            enabled = true,
            totalArea = field().totalArea.copy(minY = 30, maxY = 39)
        )
        assertEquals(lower, FootballMatchAudiencePolicy.locate(listOf(upper, lower), FootballLocation("world", 5.0, 12.0, 5.0)))
        assertEquals(upper, FootballMatchAudiencePolicy.locate(listOf(lower, upper), FootballLocation("world", 5.0, 28.0, 5.0)))
    }

    @Test fun `effect refresh plan skips disabled and effectless fields`() {
        val disabled = field("disabled").copy(effects = FootballEffects(saturation = true))
        val effectless = field("effectless").copy(enabled = true)
        val active = field("active").copy(enabled = true, effects = FootballEffects(blindness = true))

        assertEquals(listOf(active), FootballEffectRefreshPlan.activeFields(listOf(disabled, effectless, active)))
        assertTrue(FootballEffectRefreshPlan.activeFields(listOf(disabled, effectless)).isEmpty())
    }

    @Test fun `ready roster uses goal axis ground window and stable sorting`() {
        val field = field()
        fun sample(name: String, x: Double, z: Double, mode: GameMode = GameMode.SURVIVAL, world: String = "world") =
            FootballReadyPlayerSample(UUID.nameUUIDFromBytes(name.toByteArray()), name, world, FootballLocation(world, x, 1.0, z), mode)
        val samples = listOf(
            sample("Zulu", 2.0, 2.0), sample("alpha", 2.0, 2.0, GameMode.ADVENTURE),
            sample("creative", 2.0, 2.0, GameMode.CREATIVE), sample("blue", 16.0, 7.0),
            sample("other-world", 2.0, 2.0, world = "other")
        )
        val roster = FootballReadyRosterRules.roster(field, samples)
        assertEquals(listOf("alpha", "Zulu"), roster.red.map { it.playerName })
        assertEquals(listOf("blue"), roster.blue.map { it.playerName })
        val ids = samples.mapTo(mutableSetOf()) { it.playerId }
        assertTrue(FootballReadyCollectionRound(field.id, field.hashCode(), 2L, 3L, ids, samples).complete)
        assertFalse(FootballReadyCollectionRound(field.id, field.hashCode(), 2L, 3L, ids, samples.dropLast(1)).complete)
    }

    @Test fun `ready half supports rotated fields dead zone jumps and high referee exclusion`() {
        val field = field().copy(
            playArea = FootballCuboid("world", 0, 0, 0, 10, 6, 10),
            redGoal = FootballCuboid("world", 0, 0, 0, 2, 2, 2),
            blueGoal = FootballCuboid("world", 8, 0, 8, 10, 2, 10),
            ballSpawn = FootballLocation("world", 5.5, 1.0, 5.5)
        )
        assertEquals(FootballMatchSide.RED, FootballReadyRosterRules.side(field, FootballLocation("world", 2.0, 2.0, 2.0)))
        assertEquals(FootballMatchSide.BLUE, FootballReadyRosterRules.side(field, FootballLocation("world", 9.0, 2.0, 9.0)))
        assertNull(FootballReadyRosterRules.side(field, FootballLocation("world", 5.6, 2.0, 5.6), 0.25))
        val jump = FootballReadyPlayerSample(UUID.randomUUID(), "Jump", "world", FootballLocation("world", 2.0, 3.9, 2.0), GameMode.SURVIVAL)
        val high = jump.copy(playerId = UUID.randomUUID(), playerName = "Ref", location = FootballLocation("world", 2.0, 4.1, 2.0))
        assertEquals(listOf("Jump"), FootballReadyRosterRules.roster(field, listOf(jump, high)).red.map { it.playerName })
    }

    @Test fun `ready ground window extends two blocks below ball spawn for carpeted fields`() {
        val field = field().copy(playArea = FootballCuboid("world", 0, -2, 0, 20, 6, 20))
        val included = FootballReadyPlayerSample(UUID.randomUUID(), "Carpet", "world", FootballLocation("world", 2.0, -0.9, 2.0), GameMode.SURVIVAL)
        val excluded = included.copy(playerId = UUID.randomUUID(), playerName = "TooLow", location = FootballLocation("world", 2.0, -1.1, 2.0))
        assertEquals(listOf("Carpet"), FootballReadyRosterRules.roster(field, listOf(included, excluded)).red.map { it.playerName })
    }

    @Test fun `match colors expose stable dash rgb values`() {
        assertEquals(org.bukkit.Color.fromRGB(255, 85, 85), FootballMatchColor.RED.bukkitColor())
        assertEquals(org.bukkit.Color.fromRGB(85, 85, 255), FootballMatchColor.BLUE.bukkitColor())
        assertEquals(org.bukkit.Color.WHITE, FootballMatchColor.WHITE.bukkitColor())
    }

    companion object {
        internal fun field(id: String = "main") = FootballField(
            FootballFieldId(id), false,
            FootballCuboid("world", -3, -1, -3, 23, 8, 13),
            FootballCuboid("world", 0, 0, 0, 20, 5, 10),
            FootballCuboid("world", -1, 0, 4, 0, 2, 6),
            FootballCuboid("world", 20, 0, 4, 21, 2, 6),
            FootballLocation("world", 10.5, 1.0, 5.5)
        )
    }
}
