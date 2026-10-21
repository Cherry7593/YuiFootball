package moe.yui.football

import java.util.UUID

internal enum class FootballCreationStage { TOTAL_AREA, PLAY_AREA, RED_GOAL, BLUE_GOAL, BALL_SPAWN, REVIEW }

internal data class FootballCreationSession(
    val playerId: UUID,
    val fieldId: FootballFieldId,
    val stage: FootballCreationStage = FootballCreationStage.TOTAL_AREA,
    val first: FootballBlockPoint? = null,
    val second: FootballBlockPoint? = null,
    val totalArea: FootballCuboid? = null,
    val playArea: FootballCuboid? = null,
    val redGoal: FootballCuboid? = null,
    val blueGoal: FootballCuboid? = null,
    val ballSpawn: FootballLocation? = null,
    val touchedAt: Long = System.currentTimeMillis()
) {
    fun select(point: FootballBlockPoint, primary: Boolean): FootballCreationSession = when (stage) {
        FootballCreationStage.BALL_SPAWN -> this
        FootballCreationStage.REVIEW -> this
        else -> if (primary) copy(first = point, touchedAt = System.currentTimeMillis()) else copy(second = point, touchedAt = System.currentTimeMillis())
    }

    fun selectSpawn(spawn: FootballLocation): FootballCreationSession =
        if (stage == FootballCreationStage.BALL_SPAWN) copy(ballSpawn = spawn, touchedAt = System.currentTimeMillis()) else this

    fun canConfirm(): Boolean = when (stage) {
        FootballCreationStage.BALL_SPAWN -> ballSpawn != null
        FootballCreationStage.REVIEW -> completeField() != null
        else -> first != null && second != null && first.world == second.world
    }

    fun confirmationErrors(): List<String> {
        if (first != null && second != null && first.world != second.world) return listOf("different-world")
        if (!canConfirm()) return listOf("stage-incomplete")
        val selected = if (first != null && second != null) FootballCuboid.from(first, second) else null
        return when (stage) {
            FootballCreationStage.TOTAL_AREA -> emptyList()
            FootballCreationStage.PLAY_AREA -> buildList {
                if ((selected?.height ?: 0) < 4) add("play-height")
                if (selected == null || totalArea?.contains(selected) != true) add("total-must-contain-play")
            }
            FootballCreationStage.RED_GOAL -> buildList {
                if ((selected?.height ?: 0) < 2) add("goal-height")
                if (selected == null || totalArea?.contains(selected) != true) add("total-must-contain-goals")
            }
            FootballCreationStage.BLUE_GOAL -> buildList {
                if ((selected?.height ?: 0) < 2) add("goal-height")
                if (selected == null || totalArea?.contains(selected) != true) add("total-must-contain-goals")
                if (selected != null && redGoal != null && redGoal.overlapsVolume(selected)) add("goals-overlap")
            }
            FootballCreationStage.BALL_SPAWN -> buildList {
                val spawn = ballSpawn
                if (spawn == null || totalArea?.contains(spawn) != true) add("total-must-contain-spawn")
                if (spawn == null || playArea?.contains(spawn) != true) add("spawn-outside-play")
                if (spawn != null && (redGoal?.contains(spawn) == true || blueGoal?.contains(spawn) == true)) add("spawn-inside-goal")
            }
            FootballCreationStage.REVIEW -> completeField()?.let { FootballFieldValidator.validate(it).errors } ?: listOf("stage-incomplete")
        }
    }

    fun advance(): FootballCreationSession? {
        if (confirmationErrors().isNotEmpty()) return null
        val cuboid = if (first != null && second != null) FootballCuboid.from(first, second) else null
        return when (stage) {
            FootballCreationStage.TOTAL_AREA -> copy(stage = FootballCreationStage.PLAY_AREA, totalArea = cuboid, first = null, second = null)
            FootballCreationStage.PLAY_AREA -> copy(stage = FootballCreationStage.RED_GOAL, playArea = cuboid, first = null, second = null)
            FootballCreationStage.RED_GOAL -> copy(stage = FootballCreationStage.BLUE_GOAL, redGoal = cuboid, first = null, second = null)
            FootballCreationStage.BLUE_GOAL -> copy(stage = FootballCreationStage.BALL_SPAWN, blueGoal = cuboid, first = null, second = null)
            FootballCreationStage.BALL_SPAWN -> copy(stage = FootballCreationStage.REVIEW)
            FootballCreationStage.REVIEW -> this
        }.copy(touchedAt = System.currentTimeMillis())
    }

    fun back(): FootballCreationSession = when (stage) {
        FootballCreationStage.TOTAL_AREA -> copy(first = null, second = null)
        FootballCreationStage.PLAY_AREA -> copy(stage = FootballCreationStage.TOTAL_AREA, totalArea = null, first = null, second = null)
        FootballCreationStage.RED_GOAL -> copy(stage = FootballCreationStage.PLAY_AREA, playArea = null, first = null, second = null)
        FootballCreationStage.BLUE_GOAL -> copy(stage = FootballCreationStage.RED_GOAL, redGoal = null, first = null, second = null)
        FootballCreationStage.BALL_SPAWN -> copy(stage = FootballCreationStage.BLUE_GOAL, blueGoal = null, ballSpawn = null, first = null, second = null)
        FootballCreationStage.REVIEW -> copy(stage = FootballCreationStage.BALL_SPAWN, ballSpawn = null, first = null, second = null)
    }.copy(touchedAt = System.currentTimeMillis())

    fun completeField(): FootballField? {
        return FootballField(
            fieldId, false,
            totalArea ?: return null, playArea ?: return null, redGoal ?: return null, blueGoal ?: return null,
            ballSpawn ?: return null, FootballEffects()
        )
    }
}

internal object FootballCreationProgress {
    fun value(session: FootballCreationSession): Float {
        val base = session.stage.ordinal * 0.2f
        if (session.stage == FootballCreationStage.REVIEW) return 1f
        val sub = when (session.stage) {
            FootballCreationStage.BALL_SPAWN -> if (session.ballSpawn == null) 0f else 0.15f
            else -> when { session.second != null -> 0.15f; session.first != null -> 0.08f; else -> 0f }
        }
        return (base + sub).coerceIn(0f, 1f)
    }
}

internal object FootballCreationFeedback {
    private val knownErrors = setOf(
        "session-exists", "field-exists", "field-locked", "no-session", "stage-incomplete", "different-world",
        "play-height", "goal-height", "total-must-contain-play", "total-must-contain-goals",
        "total-must-contain-spawn", "spawn-outside-play", "spawn-inside-goal", "goals-overlap",
        "total-overlap", "field-not-found", "save-failed", "archive-failed", "invalid-cuboid",
        "invalid-ball-surface"
    )

    fun step(stage: FootballCreationStage): Int = stage.ordinal + 1

    fun stateKey(session: FootballCreationSession): String = when (session.stage) {
        FootballCreationStage.REVIEW -> "stage_state_review"
        FootballCreationStage.BALL_SPAWN -> if (session.ballSpawn == null) "stage_state_select" else "stage_state_confirm"
        else -> when {
            session.second != null -> "stage_state_confirm"
            session.first != null -> "stage_state_second"
            else -> "stage_state_first"
        }
    }

    fun instructionKey(stage: FootballCreationStage): String = "stage_instruction_${stage.name.lowercase()}"

    fun errorKey(code: String): String {
        val normalized = code.substringBefore(':')
        return if (normalized in knownErrors) "error_${normalized.replace('-', '_')}" else "error_unknown"
    }
}
