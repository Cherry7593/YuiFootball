package moe.yui.football

import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

class FootballBlockBreakProtectionResourceTest {
    @Test
    fun `football messages describe field buff scope and expose protection status`() {
        val messages = YamlConfiguration.loadConfiguration(
            repositoryRoot().resolve("src/main/resources/messages.yml").toFile()
        )

        assertTrue(messages.getString("gui_effect_help_name").orEmpty().contains("Buff"))
        (1..4).forEach { line ->
            assertTrue(
                messages.getString("gui_effect_help_$line").orEmpty().isNotBlank(),
                "gui_effect_help_$line must be nonblank"
            )
        }
        assertTrue(messages.getString("gui_effect_help_3").orEmpty().contains("两个球门"))
        val protectionHelp = (3..4).joinToString(" ") { line ->
            messages.getString("gui_effect_help_$line").orEmpty()
        }
        assertTrue(protectionHelp.contains("破坏"))
        assertTrue(protectionHelp.contains("放置"))
        assertTrue(protectionHelp.contains("创造"))
        assertTrue(messages.getString("gui_block_break_protection_name").orEmpty().contains("方块保护"))
        assertTrue(messages.getString("info").orEmpty().contains("{block_break_protection}"))
    }

    private fun repositoryRoot(): Path = Path.of(
        requireNotNull(System.getProperty("yuifootball.repository.root")) {
            "Missing yuifootball.repository.root test property"
        }
    ).toAbsolutePath().normalize()
}
