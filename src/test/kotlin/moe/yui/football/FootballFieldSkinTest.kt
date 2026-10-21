package moe.yui.football

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballFieldSkinTest {
    @Test
    fun `field skin accepts canonical minecraft textures only`() {
        val playerId = UUID.randomUUID()
        val skin = FootballFieldSkinRules.create(
            playerId,
            "Player_1",
            "https://textures.minecraft.net/texture/abcdef"
        )

        assertNotNull(skin)
        assertEquals(playerId, skin.playerId)
        assertEquals("Player_1", skin.playerName)
        assertEquals("https://textures.minecraft.net/texture/abcdef", skin.textureUrl)
        assertNull(FootballFieldSkinRules.create(playerId, "invalid name", skin.textureUrl))
        assertEquals(
            "https://textures.minecraft.net/texture/abcdef",
            FootballFieldSkinRules.create(
                playerId,
                "Player",
                "http://textures.minecraft.net/texture/abcdef"
            )?.textureUrl
        )
        assertNull(FootballFieldSkinRules.create(playerId, "Player", "https://example.com/texture/abcdef"))
        assertNull(FootballFieldSkinRules.create(playerId, "Player", "https://textures.minecraft.net/texture/"))
        assertNull(FootballFieldSkinRules.create(playerId, "Player", "https://textures.minecraft.net/texture/abc?x=1"))
    }

    @Test
    fun `newer field skin request and reset supersede older callbacks`() {
        val requests = FootballFieldSkinRequests()
        val field = FootballFieldId("main")
        val player = UUID.randomUUID()
        val first = requests.claim(field, player)
        val second = requests.claim(field, player)

        assertFalse(requests.accepts(first))
        assertTrue(requests.accepts(second))
        assertFalse(requests.complete(first))
        assertEquals(1, requests.size())

        val reset = requests.claim(field, player)
        assertFalse(requests.accepts(second))
        assertTrue(requests.complete(reset))
        assertEquals(0, requests.size())
    }

    @Test
    fun `reload and archive invalidation clear bounded field requests`() {
        val requests = FootballFieldSkinRequests()
        val first = requests.claim(FootballFieldId("first"), UUID.randomUUID())
        val second = requests.claim(FootballFieldId("second"), UUID.randomUUID())

        requests.invalidate(first.fieldId)
        assertFalse(requests.accepts(first))
        assertTrue(requests.accepts(second))
        requests.clear()
        assertFalse(requests.accepts(second))
        assertEquals(0, requests.size())
    }

    @Test
    fun `current field locator includes disabled fields and rejects outside location`() {
        val disabled = FootballModelsTest.field().copy(enabled = false)

        assertEquals(
            disabled,
            FootballFieldLocator.locate(listOf(disabled), disabled.ballSpawn)
        )
        assertNull(
            FootballFieldLocator.locate(
                listOf(disabled),
                disabled.ballSpawn.copy(x = disabled.totalArea.maxX + 10.0)
            )
        )
    }
}
