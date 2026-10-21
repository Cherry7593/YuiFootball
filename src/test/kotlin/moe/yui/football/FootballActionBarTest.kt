package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FootballActionBarTest {
    private val serializer = LegacyComponentSerializer.legacySection()
    private val textRenderer = TextRenderer()

    @Test
    fun `composer keeps primary alone or adds exactly one secondary segment`() {
        val primary = FootballFeedbackText.deserialize(textRenderer, "§6控球：§fPlayer")
        val separator = FootballFeedbackText.deserialize(textRenderer, " §8│ ")
        val dash = FootballFeedbackText.deserialize(textRenderer, "§e冲刺")

        assertSame(primary, FootballActionBarComposer.compose(FootballActionBarView(primary), separator))
        val combined = serializer.serialize(
            FootballActionBarComposer.compose(FootballActionBarView(primary, dash), separator)
        )
        assertTrue(combined.contains("控球"))
        assertTrue(combined.contains("│"))
        assertTrue(combined.contains("冲刺"))
        assertEquals(1, combined.count { it == '│' })
    }

    @Test
    fun `ten cell dash bar distinguishes empty partial and full progress`() {
        val filled = FootballFeedbackText.deserialize(textRenderer, "§e■")
        val full = FootballFeedbackText.deserialize(textRenderer, "§a■")
        val empty = FootballFeedbackText.deserialize(textRenderer, "§8■")

        val zero = serializer.serialize(FootballActionBarComposer.dashBar(0.0, filled, full, empty))
        val half = serializer.serialize(FootballActionBarComposer.dashBar(0.5, filled, full, empty))
        val complete = serializer.serialize(FootballActionBarComposer.dashBar(1.0, filled, full, empty))
        val invalid = serializer.serialize(FootballActionBarComposer.dashBar(Double.NaN, filled, full, empty))

        listOf(zero, half, complete, invalid).forEach {
            assertEquals(FootballActionBarComposer.BAR_WIDTH, it.count { character -> character == '■' })
        }
        assertFalse(zero.contains("§e■"))
        assertTrue(half.contains("§e■"))
        assertTrue(half.contains("§8■"))
        assertTrue(complete.contains("§a■"))
        assertFalse(complete.contains("§8■"))
        assertEquals(zero, invalid)
    }

    @Test
    fun `transient store replaces per player expires lazily and rejects stale epochs`() {
        val store = FootballActionBarTransientStore()
        val firstPlayer = UUID.randomUUID()
        val secondPlayer = UUID.randomUUID()
        val first = Component.text("first")
        val replacement = Component.text("replacement")
        val other = Component.text("other")

        store.put(firstPlayer, FootballActionBarTransient(3L, 2_000L, first))
        store.put(secondPlayer, FootballActionBarTransient(3L, 2_000L, other))
        assertEquals(2, store.size())
        assertSame(first, store.current(firstPlayer, 3L, 1_000L))

        store.put(firstPlayer, FootballActionBarTransient(3L, 3_000L, replacement))
        assertEquals(2, store.size())
        assertSame(replacement, store.current(firstPlayer, 3L, 2_500L))
        assertNull(store.current(firstPlayer, 3L, 3_000L))
        assertEquals(1, store.size())

        assertNull(store.current(secondPlayer, 4L, 1_000L))
        assertEquals(0, store.size())
        store.put(firstPlayer, FootballActionBarTransient(4L, 9_000L, replacement))
        store.remove(firstPlayer)
        assertEquals(0, store.size())
        store.put(firstPlayer, FootballActionBarTransient(4L, 9_000L, replacement))
        store.clear()
        assertEquals(0, store.size())
    }
}
