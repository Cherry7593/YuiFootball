package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer

/** 配置模板占位符的信任类型：动态字符串默认按字面量处理，不能注入格式。 */
sealed interface TextReplacement {
    data class Literal(val value: String) : TextReplacement
    data class ComponentValue(val value: Component) : TextReplacement
    data class Styled(val value: String) : TextReplacement
}

/**
 * 把管理员可编辑的 `&` 颜色代码 / `<gradient:#hex:#hex>` 模板渲染成 Component。
 * 无状态、不依赖 Bukkit，任意线程可用。
 */
class TextRenderer {
    private val serializer = LegacyComponentSerializer.builder()
        .character('&')
        .hexColors()
        .useUnusualXRepeatedCharacterHexFormat()
        .build()

    fun configured(
        template: String,
        replacements: Map<String, TextReplacement> = emptyMap(),
    ): Component {
        if (replacements.isEmpty()) return renderTrusted(template)
        val marked = markReplacements(template, replacements)
        val parsed = renderTrusted(marked.text)
        return replaceMarkers(parsed, marked.values).withNonItalicDefaultDeep()
    }

    fun literal(raw: String): Component = Component.text(raw).withNonItalicDefaultDeep()

    private fun containsMarkup(raw: String): Boolean = MARKUP_HINT.containsMatchIn(raw)

    private fun renderTrusted(raw: String): Component {
        if (!containsMarkup(raw)) return literal(raw)
        val normalized = SECTION_CODE.replace(raw, "&")
        return serializer.deserialize(expandGradients(normalized))
            .withNonItalicDefaultDeep()
    }

    private fun expandGradients(raw: String): String {
        var result = raw
        while (true) {
            val match = GRADIENT_TAG.find(result) ?: break
            val (_, fromHex, toHex, inner) = match.destructured
            if (inner.length > MAX_GRADIENT_LENGTH) {
                // 超长内容保持字面量，避免对同一个标签反复扫描。
                break
            }
            val replacement = legacyGradient(fromHex, toHex, inner)
            result = result.substring(0, match.range.first) + replacement +
                result.substring(match.range.last + 1)
        }
        return result
    }

    private fun legacyGradient(fromHex: String, toHex: String, text: String): String {
        if (text.isEmpty()) return ""
        val from = channels(fromHex)
        val to = channels(toHex)
        val steps = maxOf(text.length - 1, 1)
        return buildString(text.length * 15) {
            text.forEachIndexed { index, character ->
                val ratio = index.toDouble() / steps
                append("&x")
                interpolatedHex(from, to, ratio).forEach { append('&').append(it) }
                append(character)
            }
        }
    }

    private fun channels(hex: String): List<Int> = hex.chunked(2).map { it.toInt(16) }

    private fun interpolatedHex(from: List<Int>, to: List<Int>, ratio: Double): String {
        val rgb = from.indices.map { channel ->
            (from[channel] + (to[channel] - from[channel]) * ratio).toInt().coerceIn(0, 255)
        }
        return "%02x%02x%02x".format(rgb[0], rgb[1], rgb[2])
    }

    private data class MarkedTemplate(
        val text: String,
        val values: Map<Int, TextReplacement>,
    )

    private fun markReplacements(
        template: String,
        replacements: Map<String, TextReplacement>,
    ): MarkedTemplate {
        require(MARKER_START !in template && MARKER_END !in template) {
            "Template contains reserved replacement markers"
        }
        val tokens = replacements.keys.flatMap { key -> listOf("{$key}", "%$key%") }
        val output = StringBuilder(template.length)
        val values = linkedMapOf<Int, TextReplacement>()
        var cursor = 0
        while (cursor < template.length) {
            val next = tokens.mapNotNull { token ->
                val index = template.indexOf(token, cursor)
                if (index < 0) null else token to index
            }.minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length })
            if (next == null) {
                output.append(template, cursor, template.length)
                break
            }
            output.append(template, cursor, next.second)
            val key = next.first.drop(1).dropLast(1)
            val markerIndex = values.size
            values[markerIndex] = requireNotNull(replacements[key])
            output.append(MARKER_START).append(markerIndex).append(MARKER_END)
            cursor = next.second + next.first.length
        }
        return MarkedTemplate(output.toString(), values)
    }

    private fun replaceMarkers(component: Component, values: Map<Int, TextReplacement>): Component {
        var result = Component.empty()
        visit(component, Style.empty(), values) { result = result.append(it) }
        return result
    }

    private fun visit(
        component: Component,
        inherited: Style,
        values: Map<Int, TextReplacement>,
        append: (Component) -> Unit,
    ) {
        val effective = component.style().merge(
            inherited,
            Style.Merge.Strategy.IF_ABSENT_ON_TARGET,
            Style.Merge.all(),
        )
        if (component is TextComponent) {
            appendMarkedText(component.content(), effective, values, append)
        }
        component.children().forEach { visit(it, effective, values, append) }
    }

    private fun appendMarkedText(
        text: String,
        style: Style,
        values: Map<Int, TextReplacement>,
        append: (Component) -> Unit,
    ) {
        var cursor = 0
        MARKER_PATTERN.findAll(text).forEach { match ->
            if (match.range.first > cursor) {
                append(Component.text(text.substring(cursor, match.range.first)).style(style))
            }
            val replacement = requireNotNull(values[match.groupValues[1].toInt()])
            val component = when (replacement) {
                is TextReplacement.Literal -> Component.text(replacement.value)
                    .style(style)
                    .withNonItalicDefaultDeep()
                is TextReplacement.ComponentValue -> replacement.value.applyFallbackStyle(style)
                is TextReplacement.Styled -> renderTrusted(replacement.value)
            }
            append(component)
            cursor = match.range.last + 1
        }
        if (cursor < text.length) append(Component.text(text.substring(cursor)).style(style))
    }

    private fun Component.withNonItalicDefaultDeep(): Component {
        val ownStyle = style()
        val styled = if (ownStyle.decoration(TextDecoration.ITALIC) == TextDecoration.State.NOT_SET) {
            style(ownStyle.decoration(TextDecoration.ITALIC, false))
        } else {
            this
        }
        return styled.children(styled.children().map { child -> child.withNonItalicDefaultDeep() })
    }

    private companion object {
        const val MAX_GRADIENT_LENGTH = 256
        const val MARKER_START = '\uE200'
        const val MARKER_END = '\uE201'
        val MARKUP_HINT = Regex("[&§]|<(?:gradient|g):", RegexOption.IGNORE_CASE)
        val SECTION_CODE = Regex("§(?=[0-9a-fk-orx]|#[0-9a-f]{6})", RegexOption.IGNORE_CASE)
        val GRADIENT_TAG = Regex(
            """<(gradient|g):#([0-9a-fA-F]{6}):#([0-9a-fA-F]{6})>(.*?)</\1>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        val MARKER_PATTERN = Regex("$MARKER_START(\\d+)$MARKER_END")
    }
}
