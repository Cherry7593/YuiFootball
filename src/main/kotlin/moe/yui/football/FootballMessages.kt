package moe.yui.football

import net.kyori.adventure.text.Component
import org.bukkit.ChatColor
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * messages.yml 的不可变快照，重载时整体替换。
 * 用户文件缺少的键回落到 jar 内置的 messages.yml。
 */
internal class FootballMessages private constructor(
    private val yaml: YamlConfiguration,
    private val renderer: TextRenderer,
) {
    private val prefix: String = yaml.getString("prefix", DEFAULT_PREFIX) ?: DEFAULT_PREFIX

    /** 旧式 § 颜色字符串；占位符按原文替换。 */
    @Suppress("DEPRECATION")
    fun string(key: String, vararg replacements: Pair<String, String>): String {
        var message = yaml.getString(key) ?: return ChatColor.translateAlternateColorCodes('&', "&c[Missing: $key]")
        message = message.replace("%prefix%", prefix)
        for ((name, value) in replacements) {
            message = message.replace("{$name}", value).replace("%$name%", value)
        }
        return ChatColor.translateAlternateColorCodes('&', message)
    }

    fun component(key: String, replacements: Map<String, TextReplacement>): Component {
        val template = yaml.getString(key)
            ?: return renderer.configured("&c[Missing: {path}]", mapOf("path" to TextReplacement.Literal(key)))
        return renderer.configured(template, withPrefix(replacements))
    }

    /** 多行块（`|-`）按行渲染，每行单独发送。 */
    fun lines(key: String, replacements: Map<String, TextReplacement>): List<Component> {
        val template = yaml.getString(key) ?: return listOf(component(key, replacements))
        val values = withPrefix(replacements)
        return template.split('\n').map { line -> renderer.configured(line, values) }
    }

    // 前缀由插件提供，动态值不能覆盖它。
    private fun withPrefix(replacements: Map<String, TextReplacement>): Map<String, TextReplacement> =
        replacements + ("prefix" to TextReplacement.Styled(prefix))

    companion object {
        private const val FILE = "messages.yml"
        private const val DEFAULT_PREFIX = "&6[YuiFootball]&r "

        fun load(plugin: JavaPlugin, renderer: TextRenderer): FootballMessages {
            val file = File(plugin.dataFolder, FILE)
            if (!file.exists()) plugin.saveResource(FILE, false)
            val yaml = YamlConfiguration()
            file.reader(StandardCharsets.UTF_8).use(yaml::load)
            plugin.getResource(FILE)?.use { stream ->
                yaml.setDefaults(YamlConfiguration.loadConfiguration(InputStreamReader(stream, StandardCharsets.UTF_8)))
            }
            return FootballMessages(yaml, renderer)
        }
    }
}
