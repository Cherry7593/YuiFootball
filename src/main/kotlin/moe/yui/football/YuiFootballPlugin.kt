package moe.yui.football

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import org.bstats.bukkit.Metrics
import org.bukkit.plugin.java.JavaPlugin

class YuiFootballPlugin : JavaPlugin() {
    internal val textRenderer = TextRenderer()
    internal val scheduler = FootballScheduler(this)

    /** 不可变快照，重载时整体替换，任意线程可读。 */
    @Volatile
    internal lateinit var messages: FootballMessages
        private set

    private lateinit var football: FootballModule
    private var metrics: Metrics? = null

    override fun onEnable() {
        saveDefaultConfig()
        reloadFiles()
        football = FootballModule(this)
        football.enable()
        val command = FootballCommand(football)
        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register(NAME, "YuiFootball 球场管理", listOf(ALIAS), command)
        }
        metrics = Metrics(this, 36130)
        logger.info("YuiFootball ${pluginMeta.version} 已启用（球场 ${football.fields().size} 个）")
    }

    override fun onDisable() {
        metrics?.shutdown()
        metrics = null
        if (::football.isInitialized) football.disable()
    }

    /** 重新读取 config.yml 与 messages.yml；模块设置由 [FootballModule.reload] 应用。 */
    internal fun reloadFiles() {
        reloadConfig()
        messages = FootballMessages.load(this, textRenderer)
    }

    companion object {
        const val NAME = "yuifootball"
        const val ALIAS = "yf"
    }
}
