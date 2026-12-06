package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FootballMessagesTest {
    private val legacy = LegacyComponentSerializer.builder().hexColors().build()
    private val plain = PlainTextComponentSerializer.plainText()

    @Test
    fun `configured and fallback prefixes keep their text colors and bold title on every path`() {
        for (prefix in listOf(PREFIX, null)) {
            val yaml = YamlConfiguration().apply {
                set("prefix", prefix)
                set("chat", "%prefix%")
                set("block", "第一行\n%prefix%")
            }
            val messages = FootballMessages(yaml, TextRenderer())
            val lines = messages.lines("block", emptyMap())
            assertEquals(listOf("第一行", "≡ YuiFootball » "), lines.map(plain::serialize))

            val string = messages.string("chat")
            assertEquals("§x§d§d§d§d§d§d≡ §x§f§f§b§b§5§5§lYuiFootball§x§d§d§d§d§d§d » §r", string)
            for (component in listOf(messages.component("chat", emptyMap()), lines.last(), legacy.deserialize(string))) {
                assertEquals("≡ YuiFootball » ", plain.serialize(component))
                assertEquals("§#dddddd≡ §#ffbb55§lYuiFootball§#dddddd » ", legacy.serialize(component))
            }
        }
    }

    @Test
    fun `legacy strings expand both template hex syntaxes but not replacement values`() {
        val yaml = YamlConfiguration().apply { set("sample", "&#11aa33主 §#445566客 {name} %name%") }
        val messages = FootballMessages(yaml, TextRenderer())
        val literal = "&#123456&c球员§#987654"
        assertEquals("§x§1§1§a§a§3§3主 §x§4§4§5§5§6§6客 $literal $literal", messages.string("sample", "name" to literal))
    }

    @Test
    fun `custom bossbar colors and legacy match templates preserve literal player names`() {
        val yaml = YamlConfiguration().apply { set("match_bossbar_ready_names", "§#ddaa55候选：{names}") }
        val renderer = TextRenderer()
        val messages = FootballMessages(yaml, renderer)
        val name = "&#123456球员"
        val bossbar = messages.component("match_bossbar_ready_names", mapOf("names" to TextReplacement.Literal(name)))
        assertEquals("候选：$name", plain.serialize(bossbar))
        assertEquals("§#ddaa55候选：$name", legacy.serialize(bossbar))
        val notice = FootballMatchPresentation.renderTemplate(
            renderer, messages.string("match_bossbar_ready_names"), mapOf("names" to Component.text(name)),
        )
        assertEquals("候选：$name", plain.serialize(notice))
        assertEquals("§#ddaa55候选：$name", legacy.serialize(notice))
    }

    @Test
    fun `bundled field and broadcast placeholders inherit their colors without interpreting player input`() {
        val bundled = YamlConfiguration().apply { load(file.toFile()) }
        val messages = FootballMessages(bundled, TextRenderer())
        val bossbar = messages.component("create_bossbar", mapOf(
            "state" to TextReplacement.ComponentValue(Component.text("确认选点")),
        ))
        assertTrue(legacy.serialize(bossbar).endsWith("§#9aa3a8· 确认选点"), legacy.serialize(bossbar))
        val broadcast = messages.component("match_referee_broadcast_chat", mapOf(
            "referee" to TextReplacement.Literal("裁判"), "content" to TextReplacement.Literal("&c开球"),
        ))
        assertTrue(legacy.serialize(broadcast).endsWith("§#9aa3a8裁判：§#e2e8f0&c开球"), legacy.serialize(broadcast))
    }

    @Test
    fun `old overrides keep their styles and missing keys fall back to bundled copy`() {
        val overrides = YamlConfiguration().apply {
            set("gui_title", "&b旧球场：{id}")
            setDefaults(YamlConfiguration().also { it.load(file.toFile()) })
        }
        val messages = FootballMessages(overrides, TextRenderer())
        val title = messages.component("gui_title", mapOf("id" to TextReplacement.Literal("old_field")))
        assertEquals("§b旧球场：old_field", legacy.serialize(title))
        assertEquals("开启", messages.string("info_on"))
        assertEquals("关闭", messages.string("info_off"))
    }

    private val file = Path.of(requireNotNull(System.getProperty("yuifootball.repository.root")), "src/main/resources/messages.yml")

    @Test
    fun `bundled messages follow the copy style`() {
        val raw = Files.readString(file, Charsets.UTF_8)
        val yaml = YamlConfiguration().apply { loadFromString(raw) }
        assertEquals(PREFIX, yaml.getString("prefix"))
        assertEquals("&#FFBB55&l◆ YuiFootball 球场管理", yaml.getString("help")?.lineSequence()?.first())
        assertEquals("&#FFBB55&l◆ 足球比赛赛况", yaml.getString("match_status_header"))
        assertEquals("&#FFBB55&l◆ 足球比赛结果", yaml.getString("match_report_header"))
        for (key in listOf("match_status_footer", "match_report_footer")) {
            assertEquals("&#9AA3A8· · · · · · · · · ·", yaml.getString(key))
        }
        // 全文禁用句号，同时覆盖块内行末、尾随颜色码，以及两句话之间的句号。
        for (token in listOf("[YuiFootball]", ">>", "<<", "━━", "您", "。")) {
            assertFalse(token in raw, "messages.yml contains $token")
        }
        assertFalse(Regex("[\\u4e00-\\u9fff]:").containsMatchIn(raw), "中文后应使用全角冒号")
    }

    private companion object {
        const val PREFIX = "&#DDDDDD≡ &#FFBB55&lYuiFootball&#DDDDDD » &r"
    }
}
