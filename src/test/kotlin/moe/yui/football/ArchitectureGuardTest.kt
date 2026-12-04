package moe.yui.football

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 基础架构红线守卫（对齐 TSLplugins / mc-plugins 统一标准）：
 * 1. paper-plugin.yml 必须声明 folia-supported: true；
 * 2. 全部生产 Kotlin 源码零基线禁止调用旧 BukkitScheduler。
 */
class ArchitectureGuardTest {

    @Test
    fun `paper plugin descriptor declares folia support`() {
        val descriptor = Paths.get("src/main/resources/paper-plugin.yml")
        assertTrue(Files.isRegularFile(descriptor), "Missing src/main/resources/paper-plugin.yml")
        val text = Files.readString(descriptor)
        assertTrue(
            Regex("""(?m)^\s*folia-supported\s*:\s*true\s*$""").containsMatchIn(text),
            "paper-plugin.yml 必须声明 folia-supported: true",
        )
    }

    @Test
    fun `production Kotlin never calls legacy BukkitScheduler`() {
        val srcRoot = Paths.get("src/main/kotlin")
        assertTrue(Files.isDirectory(srcRoot), "Missing src/main/kotlin")

        val forbidden = Regex("""\bBukkit\s*(?:\.|::)\s*getScheduler\b|\b(?:server|getServer\s*\(\s*\))\s*\.\s*(?:get)?[Ss]cheduler\b|\.\s*getScheduler\s*\(\s*\)""")
        val violations = mutableListOf<String>()
        Files.walk(srcRoot).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                .forEach { file ->
                    val text = Files.readString(file)
                    forbidden.findAll(text).forEach { match ->
                        val line = text.take(match.range.first).count { it == '\n' } + 1
                        violations += "$file:$line -> ${match.value}"
                    }
                }
        }
        assertTrue(violations.isEmpty(), "禁止使用旧 BukkitScheduler（Folia 不兼容）:\n${violations.joinToString("\n")}")
    }
}
