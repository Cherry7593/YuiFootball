package moe.yui.football

import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal class FootballFieldRepository(dataFolder: File, private val warn: (String) -> Unit = {}) {
    private val fieldsDir = File(dataFolder, "fields")
    private val archiveDir = File(fieldsDir, "archive")
    private val fields = AtomicReference<Map<FootballFieldId, FootballField>>(emptyMap())

    @Synchronized
    fun reload(): Map<FootballFieldId, FootballField> {
        if (!ensureDirectory(fieldsDir, "football fields")) return snapshot()
        ensureDirectory(archiveDir, "football field archive")
        val files = fieldsDir.listFiles { f -> f.isFile && f.extension.equals("yml", true) }
        if (files == null) {
            warn("Failed to list football fields directory; preserving the current snapshot")
            return snapshot()
        }
        val loaded = linkedMapOf<FootballFieldId, FootballField>()
        files.sortedBy { it.name }.forEach { file ->
            val id = FootballFieldId.parse(file.nameWithoutExtension)
            if (id == null) warn("Ignoring invalid football field filename: ${file.name}")
            else runCatching { read(file, id) }
                .onSuccess { field ->
                    val validation = FootballFieldValidator.validate(field, loaded.values)
                    if (validation.valid) loaded[id] = field else warn("Ignoring football field ${id.value}: ${validation.errors.joinToString()}")
                }
                .onFailure { warn("Failed to load football field ${file.name}: ${it.message}") }
        }
        fields.set(immutableCopy(loaded))
        return snapshot()
    }

    fun snapshot(): Map<FootballFieldId, FootballField> = fields.get().toSortedMap(compareBy { it.value })
    internal fun currentFields(): Collection<FootballField> = fields.get().values
    fun get(id: FootballFieldId): FootballField? = fields.get()[id]
    fun ids(): List<String> = snapshot().keys.map { it.value }
    fun exists(id: FootballFieldId): Boolean = fields.get().containsKey(id) || file(id).exists()

    @Synchronized
    fun create(field: FootballField): Result<FootballField> {
        if (exists(field.id)) return Result.failure(IllegalStateException("field-exists"))
        return store(field)
    }

    @Synchronized
    fun update(id: FootballFieldId, transform: (FootballField) -> FootballField): Result<FootballField> {
        val current = fields.get()[id] ?: return Result.failure(IllegalStateException("field-not-found"))
        val candidate = runCatching { transform(current) }
            .getOrElse { return Result.failure(it) }
        if (candidate.id != id) return Result.failure(IllegalArgumentException("field-id-mismatch"))
        return store(candidate)
    }

    private fun store(field: FootballField): Result<FootballField> {
        val current = fields.get()
        val validation = FootballFieldValidator.validate(field, current.values)
        if (!validation.valid) return Result.failure(IllegalArgumentException(validation.errors.joinToString("|")))
        if (!ensureDirectory(fieldsDir, "football fields")) return Result.failure(IllegalStateException("save-failed"))
        val config = encode(field)
        val target = file(field.id)
        val temporary = File(fieldsDir, ".${field.id.value}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(config.saveToString().toByteArray(StandardCharsets.UTF_8))
                stream.channel.force(true)
            }
        } catch (e: Exception) {
            warn("Failed to save config ${target.name}: ${e.message}")
            temporary.delete()
            return Result.failure(IllegalStateException("save-failed"))
        }
        return runCatching {
            try {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            fields.set(immutableCopy(current + (field.id to field)))
            field
        }.onFailure { temporary.delete() }
    }

    @Synchronized
    fun archive(id: FootballFieldId): Result<File> {
        val source = file(id)
        if (!source.exists()) return Result.failure(IllegalStateException("field-not-found"))
        if (!ensureDirectory(archiveDir, "football field archive")) {
            return Result.failure(IllegalStateException("archive-failed"))
        }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        var target = File(archiveDir, "${id.value}-$stamp.yml")
        var suffix = 1
        while (target.exists()) target = File(archiveDir, "${id.value}-$stamp-${suffix++}.yml")
        return runCatching {
            Files.move(source.toPath(), target.toPath())
            fields.set(immutableCopy(fields.get() - id))
            target
        }
    }

    private fun file(id: FootballFieldId) = File(fieldsDir, "${id.value}.yml")

    private fun read(file: File, id: FootballFieldId): FootballField {
        val c = YamlConfiguration()
        file.reader(StandardCharsets.UTF_8).use(c::load)
        require(c.getInt("schema-version", -1) == SCHEMA_VERSION) { "unsupported-schema" }
        return FootballField(
            id, c.getBoolean("enabled", false),
            cuboid(c.getConfigurationSection("total-area")), cuboid(c.getConfigurationSection("play-area")),
            cuboid(c.getConfigurationSection("goals.red")), cuboid(c.getConfigurationSection("goals.blue")),
            location(c.getConfigurationSection("ball-spawn")),
            FootballEffects(c.getBoolean("effects.saturation"), c.getBoolean("effects.weakness"), c.getBoolean("effects.blindness")),
            FootballFieldBuffs(c.getBoolean("buffs.block-break-protection", false)),
            readSkin(c.getConfigurationSection("ball-skin"), id)
        )
    }

    private fun encode(field: FootballField) = YamlConfiguration().also { c ->
        c.set("schema-version", SCHEMA_VERSION); c.set("enabled", field.enabled)
        write(c.createSection("total-area"), field.totalArea); write(c.createSection("play-area"), field.playArea)
        write(c.createSection("goals.red"), field.redGoal); write(c.createSection("goals.blue"), field.blueGoal)
        write(c.createSection("ball-spawn"), field.ballSpawn)
        c.set("effects.saturation", field.effects.saturation); c.set("effects.weakness", field.effects.weakness); c.set("effects.blindness", field.effects.blindness)
        c.set("buffs.block-break-protection", field.buffs.blockBreakProtection)
        field.ballSkin?.let { skin ->
            c.set("ball-skin.player-uuid", skin.playerId.toString())
            c.set("ball-skin.player-name", skin.playerName)
            c.set("ball-skin.texture-url", skin.textureUrl)
        }
    }

    private fun readSkin(section: ConfigurationSection?, id: FootballFieldId): FootballFieldSkinOverride? {
        if (section == null) return null
        val playerId = runCatching {
            UUID.fromString(section.getString("player-uuid")?.trim())
        }.getOrNull()
        val skin = playerId?.let {
            FootballFieldSkinRules.create(
                it,
                section.getString("player-name"),
                section.getString("texture-url")
            )
        }
        if (skin == null) warn("Ignoring invalid football field skin override for ${id.value}")
        return skin
    }

    private fun cuboid(s: ConfigurationSection?): FootballCuboid {
        requireNotNull(s) { "missing-cuboid" }
        val world = requireNotNull(s.getString("world")?.takeIf(String::isNotBlank)) { "missing-world" }
        return FootballCuboid(world, s.getInt("min.x"), s.getInt("min.y"), s.getInt("min.z"), s.getInt("max.x"), s.getInt("max.y"), s.getInt("max.z"))
    }

    private fun location(s: ConfigurationSection?): FootballLocation {
        requireNotNull(s) { "missing-location" }
        return FootballLocation(requireNotNull(s.getString("world")?.takeIf(String::isNotBlank)), s.getDouble("x"), s.getDouble("y"), s.getDouble("z"))
    }

    private fun write(s: ConfigurationSection, c: FootballCuboid) {
        s.set("world", c.world); s.set("min.x", c.minX); s.set("min.y", c.minY); s.set("min.z", c.minZ)
        s.set("max.x", c.maxX); s.set("max.y", c.maxY); s.set("max.z", c.maxZ)
    }

    private fun write(s: ConfigurationSection, l: FootballLocation) {
        s.set("world", l.world); s.set("x", l.x); s.set("y", l.y); s.set("z", l.z)
    }

    private fun immutableCopy(source: Map<FootballFieldId, FootballField>): Map<FootballFieldId, FootballField> =
        Collections.unmodifiableMap(LinkedHashMap(source))

    private fun ensureDirectory(directory: File, label: String): Boolean {
        if (directory.isDirectory) return true
        if (directory.exists() || !directory.mkdirs() || !directory.isDirectory) {
            warn("Failed to access $label directory: ${directory.path}")
            return false
        }
        return true
    }

    companion object { const val SCHEMA_VERSION = 1 }
}
