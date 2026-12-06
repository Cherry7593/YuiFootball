package moe.yui.football

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

internal object FootballUi {
    val ACCENT = TextColor.color(0xFFBB55)
    val BODY = TextColor.color(0xE2E8F0)
    val MUTED = TextColor.color(0x9AA3A8)
    val BORDER = Material.BLACK_STAINED_GLASS_PANE

    // 只补缺省色，保留配置色和队色；客户端的物品斜体则必须逐层关闭。
    fun itemText(component: Component, fallback: TextColor): Component =
        nonItalic(component.colorIfAbsent(fallback))

    private fun nonItalic(component: Component): Component = component
        .decoration(TextDecoration.ITALIC, false)
        .children(component.children().map(::nonItalic))

    fun item(material: Material, name: Component, lore: List<Component> = emptyList(), glint: Boolean = false) =
        ItemStack(material).also { stack ->
            stack.editMeta { meta ->
                meta.displayName(itemText(name, ACCENT))
                meta.lore(lore.map { itemText(it, BODY) })
                if (glint) meta.setEnchantmentGlintOverride(true)
            }
        }

    /** 先铺背景，再放控件；两种菜单共用同一种不可操作的黑玻璃。 */
    fun fill(inventory: Inventory, slots: Iterable<Int> = 0 until inventory.size) {
        val pane = ItemStack(BORDER).also { stack ->
            stack.editMeta { meta ->
                meta.displayName(nonItalic(Component.text(" ")))
                meta.isHideTooltip = true
            }
        }
        slots.forEach { inventory.setItem(it, pane) }
    }
}
