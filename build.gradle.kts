plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.shadow)
}

base.archivesName = "YuiFootball"

kotlin {
    jvmToolchain(25)
}

dependencies {
    compileOnly(libs.paper.api)
    implementation(kotlin("stdlib"))
    implementation(libs.bstats.bukkit)

    testImplementation(libs.paper.api)
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = Charsets.UTF_8.name()
    options.release = 25
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
    systemProperty("junit.jupiter.execution.timeout.default", "30s")
    // 契约测试直接读取源码，源码变化也必须使测试缓存失效
    inputs.dir("src/main").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("yuifootball.repository.root", ".")
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filteringCharset = Charsets.UTF_8.name()
    filesMatching("paper-plugin.yml") { expand(props) }
}

tasks.shadowJar {
    archiveClassifier = ""
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    // 重定位 Kotlin，避免和服务器上其他 Kotlin 插件冲突
    relocate("kotlin", "moe.yui.football.libs.kotlin")
    relocate("org.intellij.lang.annotations", "moe.yui.football.libs.annotations.intellij")
    relocate("org.jetbrains.annotations", "moe.yui.football.libs.annotations.jetbrains")
    relocate("org.bstats", "moe.yui.football.libs.bstats")
    exclude("META-INF/*.kotlin_module", "META-INF/versions/**/module-info.class", "DebugProbesKt.bin")
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

/** 构建并拷贝到本地测试服 plugins/ 目录（需要重启测试服生效）。 */
tasks.register<Copy>("deploy") {
    group = "yuifootball"
    description = "构建插件并拷贝到本地测试服"
    val serverDir = providers.gradleProperty("yuifootball.testServerDir").orElse(provider {
        throw GradleException(
            "未配置 yuifootball.testServerDir。请在 ~/.gradle/gradle.properties 加一行 " +
                "yuifootball.testServerDir=/path/to/server，或运行 ./gradlew deploy -Pyuifootball.testServerDir=/path/to/server"
        )
    })
    from(tasks.shadowJar)
    into(serverDir.map { "$it/plugins" })
    doFirst {
        val plugins = (this as Copy).destinationDir
        plugins.listFiles { f -> f.name.startsWith("YuiFootball-") && f.name.endsWith(".jar") }?.forEach { it.delete() }
    }
}
