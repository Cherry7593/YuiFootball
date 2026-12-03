package moe.yui.football

import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.GameMode
import org.bukkit.Color
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.hypot

internal enum class FootballMatchPhase { PREPARING, COUNTDOWN, RUNNING, PAUSED, AWAITING_DECISION }

internal enum class FootballMatchSide { RED, BLUE;
    companion object {
        fun fromScoringSide(side: FootballScoringSide): FootballMatchSide =
            if (side == FootballScoringSide.RED) RED else BLUE
    }
}

internal enum class FootballMatchColor(val configName: String, val textColor: NamedTextColor) {
    RED("red", NamedTextColor.RED), BLUE("blue", NamedTextColor.BLUE),
    YELLOW("yellow", NamedTextColor.YELLOW), GREEN("green", NamedTextColor.GREEN), GOLD("gold", NamedTextColor.GOLD),
    AQUA("aqua", NamedTextColor.AQUA), LIGHT_PURPLE("light_purple", NamedTextColor.LIGHT_PURPLE),
    WHITE("white", NamedTextColor.WHITE), GRAY("gray", NamedTextColor.GRAY), DARK_GRAY("dark_gray", NamedTextColor.DARK_GRAY);

    companion object {
        fun parse(raw: String): FootballMatchColor? = entries.firstOrNull { it.configName.equals(raw, true) }
    }
}

internal fun FootballMatchColor.bukkitColor(): Color = when (this) {
    FootballMatchColor.RED -> Color.fromRGB(255, 85, 85)
    FootballMatchColor.BLUE -> Color.fromRGB(85, 85, 255)
    FootballMatchColor.YELLOW -> Color.fromRGB(255, 255, 85)
    FootballMatchColor.GREEN -> Color.fromRGB(85, 255, 85)
    FootballMatchColor.GOLD -> Color.fromRGB(255, 170, 0)
    FootballMatchColor.AQUA -> Color.fromRGB(85, 255, 255)
    FootballMatchColor.LIGHT_PURPLE -> Color.fromRGB(255, 85, 255)
    FootballMatchColor.WHITE -> Color.WHITE
    FootballMatchColor.GRAY -> Color.fromRGB(170, 170, 170)
    FootballMatchColor.DARK_GRAY -> Color.fromRGB(85, 85, 85)
}

internal data class FootballMatchSettings(
    val defaultDurationSeconds: Long = 600L,
    val minDurationSeconds: Long = 60L,
    val maxDurationSeconds: Long = 10_800L,
    val countdownSeconds: Long = 3L,
    val decisionSeconds: Long = 60L,
    val minAddedSeconds: Long = 60L,
    val maxAddedSeconds: Long = 1_800L,
    val maxTotalAddedSeconds: Long = 3_600L,
    val maxTeamNameLength: Int = 16,
    val refereeBroadcastMaxLength: Int = 80,
    val bossBarPeriodTicks: Long = 5L,
    val readyNameLimit: Int = 3,
    val readyDeadZone: Double = 0.25,
    val readyBelowGroundTolerance: Double = 2.0,
    val readyAboveGroundTolerance: Double = 3.0,
    val statusBroadcastSeconds: Long = 60L,
    val countdownTickSound: String = "BLOCK_NOTE_BLOCK_HAT",
    val countdownKickoffSound: String = "BLOCK_NOTE_BLOCK_PLING",
    val countdownSoundVolume: Float = 0.8f,
    val countdownBasePitch: Float = 0.9f,
    val countdownPitchStep: Float = 0.2f,
    val countdownKickoffPitch: Float = 1.2f,
    val resultDisplaySeconds: Long = 10L,
    val colors: List<FootballMatchColor> = FootballMatchColor.entries
) {
    fun normalizedLimits(): FootballMatchSettings {
        val maxDuration = maxDurationSeconds.coerceAtLeast(minDurationSeconds)
        return copy(
            maxDurationSeconds = maxDuration,
            defaultDurationSeconds = defaultDurationSeconds.coerceIn(minDurationSeconds, maxDuration),
            maxAddedSeconds = maxAddedSeconds.coerceAtLeast(minAddedSeconds),
            maxTotalAddedSeconds = maxTotalAddedSeconds.coerceAtLeast(minAddedSeconds)
        )
    }
}

internal object FootballRefereeBroadcastRules {
    fun normalize(raw: String, maxLength: Int): String? = raw.trim()
        .takeIf { it.isNotEmpty() && it.length <= maxLength && it.none { char -> char == '\n' || char == '\r' || char.isISOControl() } }
}

internal data class FootballMatchTeam(
    val name: String,
    val color: FootballMatchColor
)

internal data class FootballMatchPlayer(val playerId: UUID, val playerName: String)

internal data class FootballReadyPlayerSample(
    val playerId: UUID,
    val playerName: String,
    val world: String,
    val location: FootballLocation,
    val gameMode: GameMode,
    val flying: Boolean = false,
    val gliding: Boolean = false,
    val swimming: Boolean = false,
    val insideVehicle: Boolean = false
)

internal data class FootballReadyCollectionRound(
    val fieldId: FootballFieldId,
    val fieldRevision: Int,
    val matchGeneration: Long,
    val collectionToken: Long,
    val expectedPlayerIds: Set<UUID>,
    val samples: List<FootballReadyPlayerSample>
) {
    val complete: Boolean get() = samples.mapTo(mutableSetOf()) { it.playerId } == expectedPlayerIds
}

internal object FootballReadyRosterRules {
    fun roster(
        field: FootballField,
        samples: Collection<FootballReadyPlayerSample>,
        deadZone: Double = 0.25,
        belowGroundTolerance: Double = 2.0,
        aboveGroundTolerance: Double = 3.0
    ): FootballMatchRoster {
        val eligible = samples.asSequence()
            .filter { it.world == field.totalArea.world }
            .filter { it.gameMode == GameMode.SURVIVAL || it.gameMode == GameMode.ADVENTURE }
            .filterNot { it.flying || it.gliding || it.swimming || it.insideVehicle }
            .filter { sample ->
                val point = sample.location
                point.x >= field.playArea.minX && point.x < field.playArea.maxX + 1.0 &&
                    point.z >= field.playArea.minZ && point.z < field.playArea.maxZ + 1.0 &&
                    point.y >= field.playArea.minY && point.y < field.playArea.maxY + 1.0 &&
                    point.y >= field.ballSpawn.y - belowGroundTolerance &&
                    point.y <= field.ballSpawn.y + aboveGroundTolerance
            }
            .sortedWith(compareBy<FootballReadyPlayerSample, String>(String.CASE_INSENSITIVE_ORDER) { it.playerName }
                .thenBy { it.playerId.toString() })
        val red = mutableListOf<FootballMatchPlayer>()
        val blue = mutableListOf<FootballMatchPlayer>()
        eligible.forEach { sample ->
            val player = FootballMatchPlayer(sample.playerId, sample.playerName)
            when (side(field, sample.location, deadZone)) {
                FootballMatchSide.RED -> red += player
                FootballMatchSide.BLUE -> blue += player
                null -> Unit
            }
        }
        return FootballMatchRoster(red, blue)
    }

    fun side(field: FootballField, location: FootballLocation, deadZone: Double = 0.25): FootballMatchSide? {
        if (location.world != field.totalArea.world) return null
        val redX = (field.redGoal.minX + field.redGoal.maxX + 1.0) / 2.0
        val redZ = (field.redGoal.minZ + field.redGoal.maxZ + 1.0) / 2.0
        val blueX = (field.blueGoal.minX + field.blueGoal.maxX + 1.0) / 2.0
        val blueZ = (field.blueGoal.minZ + field.blueGoal.maxZ + 1.0) / 2.0
        val axisX = blueX - redX
        val axisZ = blueZ - redZ
        val length = hypot(axisX, axisZ)
        if (!length.isFinite() || length < 1.0e-6) return null
        val distance = (location.x - field.ballSpawn.x) * axisX / length +
            (location.z - field.ballSpawn.z) * axisZ / length
        return when {
            !distance.isFinite() || kotlin.math.abs(distance) <= deadZone.coerceAtLeast(0.0) -> null
            distance < 0.0 -> FootballMatchSide.RED
            else -> FootballMatchSide.BLUE
        }
    }
}

internal data class FootballMatchRoster(
    val red: List<FootballMatchPlayer> = emptyList(),
    val blue: List<FootballMatchPlayer> = emptyList()
) {
    fun normalized(): FootballMatchRoster {
        val redPlayers = FootballMatchRules.sortedPlayers(red)
        val redIds = redPlayers.mapTo(hashSetOf()) { it.playerId }
        return FootballMatchRoster(redPlayers, FootballMatchRules.sortedPlayers(blue.filterNot { it.playerId in redIds }))
    }

    fun sideOf(playerId: UUID): FootballMatchSide? = when {
        red.any { it.playerId == playerId } -> FootballMatchSide.RED
        blue.any { it.playerId == playerId } -> FootballMatchSide.BLUE
        else -> null
    }
}

internal data class FootballMatchPlayerCount(
    val playerId: UUID,
    val playerName: String,
    val count: Int
)

internal data class FootballMatchGoalLine(
    val player: FootballMatchPlayerCount,
    val ownGoal: Boolean = false,
    val otherPlayer: Boolean = false
)

internal object FootballMatchReportRules {
    fun goalLines(side: FootballMatchSide, stats: FootballMatchStatsSnapshot, roster: FootballMatchRoster): List<FootballMatchGoalLine> {
        val normal = if (side == FootballMatchSide.RED) stats.redGoals else stats.blueGoals
        val defendingSide = if (side == FootballMatchSide.RED) FootballMatchSide.BLUE else FootballMatchSide.RED
        val other = if (side == FootballMatchSide.RED) stats.redOtherGoals else stats.blueOtherGoals
        return (normal.map { FootballMatchGoalLine(it) } + stats.ownGoals
            .filter { roster.sideOf(it.playerId) == defendingSide }
            .map { FootballMatchGoalLine(it, ownGoal = true) } +
            other.map { FootballMatchGoalLine(it, otherPlayer = true) })
            .sortedWith(compareBy<FootballMatchGoalLine> { it.player.playerName.lowercase() }.thenBy { it.player.playerId })
    }
}

internal object FootballMatchRosterColorRules {
    fun color(snapshots: Collection<FootballMatchSnapshot>, fieldId: FootballFieldId?, playerId: UUID): Color {
        val snapshot = fieldId?.let { id -> snapshots.firstOrNull { it.fieldId == id } } ?: return Color.WHITE
        return when (snapshot.roster.sideOf(playerId)) {
            FootballMatchSide.RED -> snapshot.redTeam.color.bukkitColor()
            FootballMatchSide.BLUE -> snapshot.blueTeam.color.bukkitColor()
            null -> Color.WHITE
        }
    }
}

internal data class FootballMatchScoreAdjustment(
    val refereeId: UUID,
    val refereeName: String,
    val side: FootballMatchSide,
    val delta: Int,
    val elapsedSeconds: Long
)

internal data class FootballMatchStatsSnapshot(
    val redGoals: List<FootballMatchPlayerCount>,
    val blueGoals: List<FootballMatchPlayerCount>,
    val unknownRedGoals: Int,
    val unknownBlueGoals: Int,
    val outs: List<FootballMatchPlayerCount>,
    val unknownOuts: Int,
    val adjustments: List<FootballMatchScoreAdjustment>,
    val ownGoals: List<FootballMatchPlayerCount> = emptyList(),
    val redOtherGoals: List<FootballMatchPlayerCount> = emptyList(),
    val blueOtherGoals: List<FootballMatchPlayerCount> = emptyList(),
    val redOuts: List<FootballMatchPlayerCount> = emptyList(),
    val blueOuts: List<FootballMatchPlayerCount> = emptyList(),
    val otherOuts: List<FootballMatchPlayerCount> = emptyList()
)

internal data class FootballMatchSnapshot(
    val fieldId: FootballFieldId,
    val generation: Long,
    val phase: FootballMatchPhase,
    val redTeam: FootballMatchTeam,
    val blueTeam: FootballMatchTeam,
    val redScore: Int,
    val blueScore: Int,
    val regulationSeconds: Long,
    val addedSeconds: Long,
    val remainingMillis: Long,
    val decisionRemainingMillis: Long,
    val stats: FootballMatchStatsSnapshot,
    val candidates: FootballMatchRoster = FootballMatchRoster(),
    val roster: FootballMatchRoster = FootballMatchRoster()
) {
    val totalSeconds: Long get() = regulationSeconds + addedSeconds
    val remainingDisplaySeconds: Long get() = ceil(remainingMillis / 1000.0).toLong().coerceAtLeast(0L)
    val decisionDisplaySeconds: Long get() = ceil(decisionRemainingMillis / 1000.0).toLong().coerceAtLeast(0L)
    val progress: Float get() = if (totalSeconds <= 0L) 0f else
        (remainingMillis.toDouble() / (totalSeconds * 1000.0)).coerceIn(0.0, 1.0).toFloat()
}

internal data class FootballMatchResult(
    val token: Long,
    val fieldId: FootballFieldId,
    val redTeam: FootballMatchTeam,
    val blueTeam: FootballMatchTeam,
    val redScore: Int,
    val blueScore: Int,
    val regulationSeconds: Long,
    val addedSeconds: Long,
    val playedSeconds: Long,
    val stats: FootballMatchStatsSnapshot,
    val roster: FootballMatchRoster = FootballMatchRoster()
) {
    val scheduledTotalSeconds: Long get() = regulationSeconds + addedSeconds
}

internal object FootballMatchRules {
    fun validTeamName(raw: String, maxLength: Int): String? {
        val value = raw.trim()
        return value.takeIf {
            it.isNotEmpty() && it.length <= maxLength && it.none { ch -> ch == '\n' || ch == '\r' || ch.isISOControl() }
        }
    }

    fun validDuration(seconds: Long, settings: FootballMatchSettings): Boolean =
        seconds in settings.minDurationSeconds..settings.maxDurationSeconds

    fun validAddedTime(seconds: Long, currentTotal: Long, settings: FootballMatchSettings): Boolean =
        seconds in settings.minAddedSeconds..settings.maxAddedSeconds && currentTotal + seconds <= settings.maxTotalAddedSeconds

    fun sortedCounts(values: Map<UUID, Pair<String, Int>>): List<FootballMatchPlayerCount> = values.map { (id, value) ->
        FootballMatchPlayerCount(id, value.first, value.second)
    }.sortedWith(compareByDescending<FootballMatchPlayerCount> { it.count }.thenBy { it.playerName.lowercase() }.thenBy { it.playerId.toString() })

    fun sortedPlayers(values: Collection<FootballMatchPlayer>): List<FootballMatchPlayer> = values
        .distinctBy { it.playerId }
        .sortedWith(compareBy<FootballMatchPlayer> { it.playerName.lowercase() }.thenBy { it.playerId.toString() })
}
