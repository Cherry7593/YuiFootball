package moe.yui.football

import org.bukkit.Location
import java.net.URI
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

@JvmInline
internal value class FootballFieldId(val value: String) {
    init { require(value == value.lowercase() && value.matches(Regex("[a-z0-9][a-z0-9_-]{0,63}"))) { "invalid-field-id" } }
    override fun toString(): String = value

    companion object {
        private val pattern = Regex("[a-z0-9][a-z0-9_-]{0,63}")
        fun parse(raw: String): FootballFieldId? = raw.takeIf { it == it.lowercase() && pattern.matches(it) }?.let(::FootballFieldId)
    }
}

internal data class FootballBlockPoint(val world: String, val x: Int, val y: Int, val z: Int) {
    companion object {
        fun from(location: Location) = FootballBlockPoint(location.world.name, location.blockX, location.blockY, location.blockZ)
    }
}

internal data class FootballLocation(val world: String, val x: Double, val y: Double, val z: Double) {
    fun isFinite() = x.isFinite() && y.isFinite() && z.isFinite()
    companion object {
        fun from(location: Location) = FootballLocation(location.world.name, location.x, location.y, location.z)
    }
}

internal data class FootballCuboid(
    val world: String,
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int
) {
    init {
        require(world.isNotBlank() && minX <= maxX && minY <= maxY && minZ <= maxZ) { "invalid-cuboid" }
    }

    val height: Int get() = maxY - minY + 1

    fun contains(point: FootballLocation): Boolean = point.world == world &&
        point.x >= minX && point.x < maxX + 1.0 &&
        point.y >= minY && point.y < maxY + 1.0 &&
        point.z >= minZ && point.z < maxZ + 1.0

    fun contains(point: FootballBlockPoint): Boolean = point.world == world &&
        point.x in minX..maxX && point.y in minY..maxY && point.z in minZ..maxZ

    fun contains(other: FootballCuboid): Boolean = world == other.world &&
        minX <= other.minX && maxX >= other.maxX && minY <= other.minY && maxY >= other.maxY &&
        minZ <= other.minZ && maxZ >= other.maxZ

    fun overlapsVolume(other: FootballCuboid): Boolean = world == other.world &&
        minX < other.maxX + 1 && maxX + 1 > other.minX &&
        minY < other.maxY + 1 && maxY + 1 > other.minY &&
        minZ < other.maxZ + 1 && maxZ + 1 > other.minZ

    companion object {
        fun from(first: FootballBlockPoint, second: FootballBlockPoint): FootballCuboid? {
            if (first.world != second.world) return null
            return FootballCuboid(
                first.world,
                min(first.x, second.x), min(first.y, second.y), min(first.z, second.z),
                max(first.x, second.x), max(first.y, second.y), max(first.z, second.z)
            )
        }
    }
}

internal data class FootballEffects(
    val saturation: Boolean = false,
    val weakness: Boolean = false,
    val blindness: Boolean = false
)

internal enum class FootballEffect { SATURATION, WEAKNESS, BLINDNESS }

internal data class FootballFieldBuffs(
    val blockBreakProtection: Boolean = false
)

internal data class FootballFieldSkinOverride(
    val playerId: UUID,
    val playerName: String,
    val textureUrl: String
)

internal object FootballFieldSkinRules {
    private const val TEXTURE_HOST = "textures.minecraft.net"
    private val playerNamePattern = Regex("[A-Za-z0-9_]{1,16}")

    fun create(playerId: UUID, playerName: String?, textureUrl: String?): FootballFieldSkinOverride? {
        val normalizedName = playerName?.trim()?.takeIf(playerNamePattern::matches) ?: return null
        val normalizedUrl = normalizeTextureUrl(textureUrl) ?: return null
        return FootballFieldSkinOverride(playerId, normalizedName, normalizedUrl)
    }

    fun normalizeTextureUrl(raw: String?): String? = runCatching {
        val uri = URI(raw?.trim()?.takeIf(String::isNotEmpty) ?: return null)
        if (uri.scheme?.lowercase() !in setOf("http", "https") ||
            !uri.host.equals(TEXTURE_HOST, true) ||
            uri.userInfo != null ||
            uri.query != null ||
            uri.fragment != null ||
            !uri.path.startsWith("/texture/") ||
            uri.path.length <= "/texture/".length
        ) return null
        URI("https", null, TEXTURE_HOST, -1, uri.path, null, null).toString()
    }.getOrNull()
}

internal enum class FootballFieldBuff { BLOCK_BREAK_PROTECTION }

internal data class FootballActiveAreaSettings(
    val horizontalMargin: Int = FootballActiveAreaConfigRules.DEFAULT_HORIZONTAL_MARGIN
)

internal object FootballActiveAreaConfigRules {
    const val DEFAULT_HORIZONTAL_MARGIN = 3
    const val MAX_HORIZONTAL_MARGIN = 32

    fun horizontalMargin(value: Double): Int =
        if (value.isFinite() &&
            value >= 0.0 &&
            value <= MAX_HORIZONTAL_MARGIN.toDouble() &&
            value % 1.0 == 0.0
        ) {
            value.toInt()
        } else {
            DEFAULT_HORIZONTAL_MARGIN
        }
}

internal object FootballActiveAreaPolicy {
    fun contains(
        field: FootballField,
        point: FootballLocation,
        settings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ): Boolean = field.redGoal.contains(point) ||
        field.blueGoal.contains(point) ||
        containsExpandedPlayArea(field, point, settings.horizontalMargin)

    fun contains(
        field: FootballField,
        point: FootballBlockPoint,
        settings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ): Boolean = field.redGoal.contains(point) ||
        field.blueGoal.contains(point) ||
        containsExpandedPlayArea(field, point, settings.horizontalMargin)

    private fun containsExpandedPlayArea(
        field: FootballField,
        point: FootballLocation,
        margin: Int
    ): Boolean {
        if (point.world != field.totalArea.world) return false
        val minX = max(field.totalArea.minX, field.playArea.minX - margin)
        val maxX = min(field.totalArea.maxX, field.playArea.maxX + margin)
        val minZ = max(field.totalArea.minZ, field.playArea.minZ - margin)
        val maxZ = min(field.totalArea.maxZ, field.playArea.maxZ + margin)
        return point.x >= minX && point.x < maxX + 1.0 &&
            point.y >= field.totalArea.minY && point.y < field.totalArea.maxY + 1.0 &&
            point.z >= minZ && point.z < maxZ + 1.0
    }

    private fun containsExpandedPlayArea(
        field: FootballField,
        point: FootballBlockPoint,
        margin: Int
    ): Boolean {
        if (point.world != field.totalArea.world) return false
        val minX = max(field.totalArea.minX, field.playArea.minX - margin)
        val maxX = min(field.totalArea.maxX, field.playArea.maxX + margin)
        val minZ = max(field.totalArea.minZ, field.playArea.minZ - margin)
        val maxZ = min(field.totalArea.maxZ, field.playArea.maxZ + margin)
        return point.x in minX..maxX &&
            point.y in field.totalArea.minY..field.totalArea.maxY &&
            point.z in minZ..maxZ
    }
}

internal data class FootballField(
    val id: FootballFieldId,
    val enabled: Boolean,
    val totalArea: FootballCuboid,
    val playArea: FootballCuboid,
    val redGoal: FootballCuboid,
    val blueGoal: FootballCuboid,
    val ballSpawn: FootballLocation,
    val effects: FootballEffects = FootballEffects(),
    val buffs: FootballFieldBuffs = FootballFieldBuffs(),
    val ballSkin: FootballFieldSkinOverride? = null
) {
    fun toggle(effect: FootballEffect): FootballField = copy(effects = when (effect) {
        FootballEffect.SATURATION -> effects.copy(saturation = !effects.saturation)
        FootballEffect.WEAKNESS -> effects.copy(weakness = !effects.weakness)
        FootballEffect.BLINDNESS -> effects.copy(blindness = !effects.blindness)
    })

    fun toggle(buff: FootballFieldBuff): FootballField = copy(buffs = when (buff) {
        FootballFieldBuff.BLOCK_BREAK_PROTECTION -> buffs.copy(blockBreakProtection = !buffs.blockBreakProtection)
    })
}

internal data class FootballValidation(val valid: Boolean, val errors: List<String>) {
    companion object {
        fun ok() = FootballValidation(true, emptyList())
    }
}

internal object FootballFieldValidator {
    fun validate(field: FootballField, others: Collection<FootballField> = emptyList()): FootballValidation {
        val errors = mutableListOf<String>()
        val regions = listOf(field.playArea, field.redGoal, field.blueGoal)
        if (regions.any { it.world != field.totalArea.world } || field.ballSpawn.world != field.totalArea.world) errors += "different-world"
        if (!field.totalArea.contains(field.playArea)) errors += "total-must-contain-play"
        if (!field.totalArea.contains(field.redGoal) || !field.totalArea.contains(field.blueGoal)) errors += "total-must-contain-goals"
        if (!field.totalArea.contains(field.ballSpawn)) errors += "total-must-contain-spawn"
        if (field.playArea.height < 4) errors += "play-height"
        if (field.redGoal.height < 2 || field.blueGoal.height < 2) errors += "goal-height"
        if (!field.ballSpawn.isFinite()) errors += "spawn-not-finite"
        if (field.ballSkin?.let {
                FootballFieldSkinRules.create(it.playerId, it.playerName, it.textureUrl) != it
            } == true
        ) errors += "invalid-ball-skin"
        if (!field.playArea.contains(field.ballSpawn)) errors += "spawn-outside-play"
        if (field.redGoal.contains(field.ballSpawn) || field.blueGoal.contains(field.ballSpawn)) errors += "spawn-inside-goal"
        if (field.redGoal.overlapsVolume(field.blueGoal)) errors += "goals-overlap"
        val conflict = others.firstOrNull { it.id != field.id && it.totalArea.overlapsVolume(field.totalArea) }
        if (conflict != null) errors += "total-overlap:${conflict.id.value}"
        return FootballValidation(errors.isEmpty(), errors)
    }

}

internal object FootballFieldLocator {
    fun locate(fields: Collection<FootballField>, location: FootballLocation): FootballField? =
        fields.asSequence().filter { it.totalArea.contains(location) }.sortedBy { it.id.value }.firstOrNull()
}

internal object FootballMatchAudiencePolicy {
    fun contains(field: FootballField, location: FootballLocation): Boolean =
        location.world == field.totalArea.world &&
            location.x >= field.totalArea.minX && location.x < field.totalArea.maxX + 1.0 &&
            location.z >= field.totalArea.minZ && location.z < field.totalArea.maxZ + 1.0

    fun locate(fields: Collection<FootballField>, location: FootballLocation): FootballField? = fields.asSequence()
        .filter { contains(it, location) }
        .sortedWith(compareBy<FootballField> { verticalDistance(it.totalArea, location.y) }.thenBy { it.id.value })
        .firstOrNull()

    fun locateUnique(fields: Collection<FootballField>, location: FootballLocation): FootballField? {
        val ranked = fields.asSequence()
            .filter { contains(it, location) }
            .map { it to verticalDistance(it.totalArea, location.y) }
            .sortedWith(compareBy<Pair<FootballField, Double>> { it.second }.thenBy { it.first.id.value })
            .toList()
        val first = ranked.firstOrNull() ?: return null
        if (ranked.getOrNull(1)?.second == first.second) return null
        return first.first
    }

    private fun verticalDistance(area: FootballCuboid, y: Double): Double = when {
        y < area.minY -> area.minY - y
        y >= area.maxY + 1.0 -> y - (area.maxY + 1.0)
        else -> 0.0
    }
}

internal object FootballEffectPolicy {
    const val DURATION_TICKS = 200
    const val REFRESH_TICKS = 80L
    fun eligible(
        field: FootballField,
        location: FootballLocation,
        survival: Boolean,
        activeAreaSettings: FootballActiveAreaSettings = FootballActiveAreaSettings()
    ) = field.enabled && survival && FootballActiveAreaPolicy.contains(field, location, activeAreaSettings)
}
