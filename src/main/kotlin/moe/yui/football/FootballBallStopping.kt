package moe.yui.football

import java.util.UUID

internal data class FootballStoppingCandidate(
    val playerId: UUID,
    val playerName: String,
    val distanceSquared: Double
)

internal data class FootballStoppingEvaluation(
    val candidate: FootballStoppingCandidate?,
    val bodyContacts: Set<UUID>,
    val activeSneakingContacts: Set<UUID>,
    val retainedConsumedPlayers: Set<UUID>
)

internal object FootballBallStopping {
    private const val EPSILON = 1.0e-9

    fun evaluate(
        state: FootballMotionState,
        field: FootballField,
        snapshots: Collection<FootballPlayerSnapshot>,
        consumedPlayers: Set<UUID>,
        settings: FootballBallSettings,
        shooterId: UUID? = null,
        allowTotalArea: Boolean = false,
        inputAllowed: Boolean = true,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): FootballStoppingEvaluation {
        if (!settings.stopping.enabled || !inputAllowed) {
            return FootballStoppingEvaluation(null, emptySet(), emptySet(), emptySet())
        }

        val bodyContacts = linkedSetOf<UUID>()
        val activeSneakingContacts = linkedSetOf<UUID>()
        val candidates = mutableListOf<FootballStoppingCandidate>()
        val moving = isMoving(state, settings.physics.restSpeed)

        snapshots.forEach { snapshot ->
            if (!FootballBallInteraction.eligible(field, snapshot.current, snapshot.gameMode, allowTotalArea, scope) ||
                !FootballBallInteraction.overlaps(state.position, snapshot.current, settings)
            ) return@forEach

            bodyContacts += snapshot.playerId
            if (!snapshot.sneaking) return@forEach
            activeSneakingContacts += snapshot.playerId
            if (!moving || snapshot.playerId == shooterId || snapshot.playerId in consumedPlayers) return@forEach

            val relativeHeight = state.position.y - snapshot.current.y
            if (relativeHeight > settings.stopping.maxBallCenterHeight + EPSILON) return@forEach
            candidates += FootballStoppingCandidate(
                snapshot.playerId,
                snapshot.playerName,
                distanceSquared(state.position, snapshot.current)
            )
        }

        val retained = consumedPlayers.filterTo(linkedSetOf()) { it in activeSneakingContacts }
        val candidate = candidates.minWithOrNull(
            compareBy<FootballStoppingCandidate> { it.distanceSquared }.thenBy { it.playerId }
        )
        return FootballStoppingEvaluation(candidate, bodyContacts, activeSneakingContacts, retained)
    }

    fun nextConsumedPlayers(evaluation: FootballStoppingEvaluation, stopped: Boolean): Set<UUID> =
        if (stopped && evaluation.candidate != null) {
            evaluation.retainedConsumedPlayers + evaluation.candidate.playerId
        } else evaluation.retainedConsumedPlayers

    fun retainedConsumedPlayers(
        state: FootballMotionState,
        field: FootballField,
        snapshots: Collection<FootballPlayerSnapshot>,
        consumedPlayers: Set<UUID>,
        settings: FootballBallSettings,
        allowTotalArea: Boolean = false,
        scope: FootballInteractionScope = FootballInteractionScope.FIELD
    ): Set<UUID> {
        if (!settings.stopping.enabled || consumedPlayers.isEmpty()) return emptySet()
        return snapshots.asSequence()
            .filter { it.playerId in consumedPlayers && it.sneaking }
            .filter { FootballBallInteraction.eligible(field, it.current, it.gameMode, allowTotalArea, scope) }
            .filter { FootballBallInteraction.overlaps(state.position, it.current, settings) }
            .mapTo(linkedSetOf()) { it.playerId }
    }

    fun candidateAtImpact(
        impact: FootballPlayerImpact,
        consumedPlayers: Set<UUID>,
        settings: FootballBallSettings,
        shooterId: UUID? = null
    ): FootballStoppingCandidate? {
        val snapshot = impact.snapshot
        if (!settings.stopping.enabled || !snapshot.sneaking || snapshot.playerId == shooterId ||
            snapshot.playerId in consumedPlayers || !isMoving(impact.contactState, settings.physics.restSpeed)
        ) return null
        val relativeHeight = impact.contactState.position.y - impact.playerPosition.y
        if (relativeHeight > settings.stopping.maxBallCenterHeight + EPSILON) return null
        return FootballStoppingCandidate(
            snapshot.playerId,
            snapshot.playerName,
            distanceSquared(impact.contactState.position, impact.playerPosition)
        )
    }

    fun removePlayer(consumedPlayers: Set<UUID>, playerId: UUID): Set<UUID> =
        if (playerId in consumedPlayers) consumedPlayers - playerId else consumedPlayers

    fun clear(consumedPlayers: Set<UUID>): Set<UUID> =
        if (consumedPlayers.isEmpty()) consumedPlayers else emptySet()

    fun isMoving(state: FootballMotionState, restSpeed: Double): Boolean =
        !state.sleeping && state.velocity.lengthSquared() > restSpeed * restSpeed

    private fun distanceSquared(first: FootballLocation, second: FootballLocation): Double {
        val dx = first.x - second.x
        val dy = first.y - second.y
        val dz = first.z - second.z
        return dx * dx + dy * dy + dz * dz
    }
}
