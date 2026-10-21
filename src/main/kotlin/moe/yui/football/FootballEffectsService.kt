package moe.yui.football

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.GameMode
import org.bukkit.entity.Player
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

internal class FootballEffectsService(private val module: FootballModule) {
    private var task: ScheduledTask? = null

    fun start() {
        task = module.runGlobalTimer(FootballEffectPolicy.REFRESH_TICKS, FootballEffectPolicy.REFRESH_TICKS) {
            val fields = FootballEffectRefreshPlan.activeFields(module.fields().values)
            if (fields.isEmpty()) return@runGlobalTimer
            module.onlinePlayerIds().forEach { id -> module.runPlayerIfOnline(id) { player -> refresh(player, fields) } }
        }
    }

    fun stop() { task?.cancel(); task = null }

    private fun refresh(player: Player, fields: Collection<FootballField>) {
        val location = FootballLocation.from(player.location)
        val field = FootballFieldLocator.locate(fields, location) ?: return
        if (!FootballEffectPolicy.eligible(
                field,
                location,
                player.gameMode == GameMode.SURVIVAL,
                module.currentActiveAreaSettings()
            )
        ) return
        if (field.effects.saturation) apply(player, PotionEffectType.SATURATION, 0)
        if (field.effects.weakness) apply(player, PotionEffectType.WEAKNESS, 10)
        if (field.effects.blindness) apply(player, PotionEffectType.BLINDNESS, 0)
    }

    private fun apply(player: Player, type: PotionEffectType, amplifier: Int) {
        val existing = player.getPotionEffect(type)
        if (existing != null && existing.amplifier > amplifier) return
        player.addPotionEffect(PotionEffect(type, FootballEffectPolicy.DURATION_TICKS, amplifier, true, false, true))
    }
}

internal object FootballEffectRefreshPlan {
    fun activeFields(fields: Collection<FootballField>): List<FootballField> {
        return fields.filter { field ->
            field.enabled && with(field.effects) { saturation || weakness || blindness }
        }
    }
}
