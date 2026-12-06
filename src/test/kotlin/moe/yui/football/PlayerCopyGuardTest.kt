package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerCopyGuardTest {
    private val root = Path.of(requireNotNull(System.getProperty("yuifootball.repository.root")))
    private val messages = YamlConfiguration().also { it.load(root.resolve("src/main/resources/messages.yml").toFile()) }

    @Test
    fun `player copy stays clear and only team labels use legacy colors`() {
        val formatting = Regex("""(?i)[&§](?:#[0-9a-f]{6}|[0-9a-fk-or])""")
        val jargon = Regex("""(?i)UUID|数据库|数据存储|首期|回退命令|WebSocket|SURVIVAL|Lore|Buff|(?<!Yui)Football|BossBar|ActionBar|GUI""")
        val halfWidth = Regex("""\p{IsHan}[:();]|[:();]\p{IsHan}""")
        val palette = setOf("#FFBB55", "#E2E8F0", "#9AA3A8", "#6FDB8A", "#FFC53D", "#FF6B6B")
        val hexColor = Regex("""(?i)#[0-9a-f]{6}""")
        val legacyColor = Regex("""(?i)[&§][0-9a-f]""")
        val teamLabels = mapOf(
            "ball_goal_title_red" to "&c", "ball_goal_title_blue" to "&9",
            "match_gui_red_side" to "&c", "match_gui_blue_side" to "&9",
            "match_gui_ready_red" to "&c", "match_gui_ready_blue" to "&9",
            "match_gui_red_score" to "&c", "match_gui_blue_score" to "&9",
            "match_report_red_goals" to "&c", "match_report_blue_goals" to "&9",
            "match_report_red_outs" to "&c", "match_report_blue_outs" to "&9",
        )
        for (key in messages.getKeys(true)) {
            val raw = requireNotNull(messages.getString(key)) { key }
            val allowedHex = if (key == "prefix") palette + "#DDDDDD" else palette
            hexColor.findAll(raw).forEach { assertTrue(it.value.uppercase() in allowedHex, "$key 使用了色板外颜色：${it.value}") }
            val nonTeam = when (key) {
                "match_gui_score" -> raw.replace("&c{red}", "{red}").replace("&9{blue}", "{blue}")
                in teamLabels -> raw.removePrefix(teamLabels.getValue(key))
                else -> raw
            }
            assertFalse(legacyColor.containsMatchIn(nonTeam), "$key 出现非队色的旧色码：$raw")
            // 检查可见文字：格式码不能隔开禁词或半角标点；/yf gui 及用法枚举是实际指令。
            val copy = raw.replace(formatting, "").replace("/yf gui", "/yf").replace("|gui>", ">")
            assertFalse(jargon.containsMatchIn(copy), "$key 含开发用语：$copy")
            assertFalse(halfWidth.containsMatchIn(copy), "$key 中文旁应使用全角标点：$copy")
            assertFalse(listOf("您", "。", "点击切换").any(copy::contains), "$key 不符合文案规范：$copy")
            assertFalse(copy.lineSequence().any { it.trimEnd().endsWith('.') }, "$key 句尾不能有句号")
        }
    }

    @Test
    fun `titles bars dialogs menu labels and help lines never inherit the chat prefix`() {
        val menuChat = setOf("gui_blocked_by_creation", "gui_context_lost", "gui_ball_reset_shift", "match_dialog_unavailable")
        val surfaces = Regex("""^(?:help$|gui_|match_gui_|ball_actionbar_|match_bossbar_|match_ready_|match_dialog_|match_referee_broadcast_dialog_|create_bossbar$)|_(?:sub)?title$""")
        messages.getKeys(false).filter { surfaces.containsMatchIn(it) && it !in menuChat }.forEach { key ->
            assertFalse("%prefix%" in messages.getString(key).orEmpty(), "$key 不应带聊天前缀")
        }
    }

    @Test
    fun `item names and lore suppress italics even on explicitly styled grandchildren without losing team color`() {
        val original = Component.text("队伍", NamedTextColor.RED).decorate(TextDecoration.ITALIC)
            .append(Component.text("：").append(Component.text("主队").decorate(TextDecoration.ITALIC, TextDecoration.BOLD)))
        fun checkTree(node: Component) {
            assertEquals(TextDecoration.State.FALSE, node.decoration(TextDecoration.ITALIC))
            node.children().forEach(::checkTree)
        }
        for (fallback in listOf(FootballUi.ACCENT, FootballUi.BODY)) {
            val result = FootballUi.itemText(original, fallback)
            checkTree(result)
            assertEquals(NamedTextColor.RED, result.color())
            assertEquals(TextDecoration.State.TRUE, result.children().single().children().single().decoration(TextDecoration.BOLD))
            assertEquals(fallback, FootballUi.itemText(Component.text("设置"), fallback).color())
        }
    }

    @Test
    fun `production item metadata uses components and menus share the black pane border`() {
        val source = root.resolve("src/main/kotlin")
        val oldItemApi = Regex("""\b(?:setDisplayName|setLore)\b|\.\s*(?:displayName|lore)\s*=(?!=)""")
        val grayPane = Regex("""\b(?:LIGHT_)?GRAY_STAINED_GLASS_PANE\b""")
        Files.walk(source).use { files ->
            files.filter { it.toString().endsWith(".kt") }.forEach { file ->
                val body = Files.readString(file)
                assertFalse(oldItemApi.containsMatchIn(body), "$file 使用了旧字符串物品接口")
                assertFalse(grayPane.containsMatchIn(body), "$file 不应使用灰玻璃充当边框")
            }
        }
        assertEquals(Material.BLACK_STAINED_GLASS_PANE, FootballUi.BORDER)
        assertFalse(FootballMatchGuiPolicy.isControl(FootballUi.BORDER))
        val gui = source.resolve("moe/yui/football")
        assertTrue("FootballUi.fill(inv)" in Files.readString(gui.resolve("FootballFieldGui.kt")))
        val match = Files.readString(gui.resolve("FootballMatchGui.kt"))
        for (border in listOf("MAIN_BORDER_SLOTS", "COLOR_BORDER_SLOTS")) assertTrue("FootballUi.fill(inv, $border)" in match)
    }
}
