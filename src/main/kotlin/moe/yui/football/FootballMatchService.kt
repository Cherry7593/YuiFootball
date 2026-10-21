package moe.yui.football

import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal interface FootballMatchListener {
    fun onMatchChanged(snapshot: FootballMatchSnapshot) = Unit
    fun onMatchLockChanged(fieldId: FootballFieldId, generation: Long, locked: Boolean) = Unit
    fun onMatchKickoff(fieldId: FootballFieldId, generation: Long) = Unit
    fun onMatchCountdown(fieldId: FootballFieldId, generation: Long, seconds: Int) = Unit
    fun onMatchStatus(snapshot: FootballMatchSnapshot) = Unit
    fun onMatchFinished(result: FootballMatchResult) = Unit
    fun onMatchCleared(fieldId: FootballFieldId) = Unit
}

internal class FootballMatchService(
    private var settings: FootballMatchSettings,
    private val clockNanos: () -> Long = System::nanoTime,
    private val listener: FootballMatchListener = object : FootballMatchListener {}
) {
    private data class Stats(
        val redGoals: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val blueGoals: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        var unknownRedGoals: Int = 0,
        var unknownBlueGoals: Int = 0,
        val outs: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val ownGoals: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val redOtherGoals: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val blueOtherGoals: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val redOuts: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val blueOuts: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        val otherOuts: MutableMap<UUID, Pair<String, Int>> = linkedMapOf(),
        var unknownOuts: Int = 0,
        val adjustments: MutableList<FootballMatchScoreAdjustment> = mutableListOf(),
        val acceptedGoalTokens: MutableSet<Long> = mutableSetOf()
    )

    private data class Session(
        val fieldId: FootballFieldId,
        val generation: Long,
        var phase: FootballMatchPhase,
        var redTeam: FootballMatchTeam,
        var blueTeam: FootballMatchTeam,
        var redScore: Int,
        var blueScore: Int,
        var regulationSeconds: Long,
        var addedSeconds: Long,
        var remainingNanos: Long,
        var deadlineNanos: Long,
        var decisionDeadlineNanos: Long,
        var lastCountdownSecond: Int = 0,
        var lastStatusMinute: Long = 0L,
        var candidates: FootballMatchRoster = FootballMatchRoster(),
        var roster: FootballMatchRoster = FootballMatchRoster(),
        val stats: Stats = Stats()
    )

    private sealed interface Effect {
        data class Changed(val snapshot: FootballMatchSnapshot) : Effect
        data class Lock(val fieldId: FootballFieldId, val generation: Long, val locked: Boolean) : Effect
        data class Kickoff(val fieldId: FootballFieldId, val generation: Long) : Effect
        data class Countdown(val fieldId: FootballFieldId, val generation: Long, val seconds: Int) : Effect
        data class Status(val snapshot: FootballMatchSnapshot) : Effect
        data class Finished(val result: FootballMatchResult) : Effect
        data class Cleared(val fieldId: FootballFieldId) : Effect
    }

    private val generations = AtomicLong()
    private val resultTokens = AtomicLong()
    private val sessions = linkedMapOf<FootballFieldId, Session>()
    private val results = linkedMapOf<FootballFieldId, FootballMatchResult>()

    @Synchronized
    fun updateSettings(settings: FootballMatchSettings) { this.settings = settings }

    fun prepare(
        fieldId: FootballFieldId,
        durationSeconds: Long = settings.defaultDurationSeconds,
        redTeam: FootballMatchTeam = FootballMatchTeam("红队", FootballMatchColor.RED),
        blueTeam: FootballMatchTeam = FootballMatchTeam("蓝队", FootballMatchColor.BLUE)
    ): FootballMatchSnapshot? = create(fieldId, FootballMatchPhase.PREPARING, durationSeconds, redTeam, blueTeam)

    fun start(
        fieldId: FootballFieldId,
        durationSeconds: Long = settings.defaultDurationSeconds,
        redTeam: FootballMatchTeam = FootballMatchTeam("红队", FootballMatchColor.RED),
        blueTeam: FootballMatchTeam = FootballMatchTeam("蓝队", FootballMatchColor.BLUE)
    ): FootballMatchSnapshot? = create(fieldId, FootballMatchPhase.COUNTDOWN, durationSeconds, redTeam, blueTeam)

    private fun create(
        fieldId: FootballFieldId,
        phase: FootballMatchPhase,
        durationSeconds: Long,
        redTeam: FootballMatchTeam,
        blueTeam: FootballMatchTeam
    ): FootballMatchSnapshot? {
        val effects = mutableListOf<Effect>()
        val snapshot = synchronized(this) {
            if (sessions.containsKey(fieldId) || !FootballMatchRules.validDuration(durationSeconds, settings) ||
                FootballMatchRules.validTeamName(redTeam.name, settings.maxTeamNameLength) == null ||
                FootballMatchRules.validTeamName(blueTeam.name, settings.maxTeamNameLength) == null ||
                redTeam.color !in settings.colors || blueTeam.color !in settings.colors || redTeam.color == blueTeam.color
            ) return null
            val now = clockNanos()
            val generation = generations.incrementAndGet()
            val countdownNanos = if (phase == FootballMatchPhase.COUNTDOWN) secondsToNanos(settings.countdownSeconds) else 0L
            val session = Session(
                fieldId, generation, phase, redTeam, blueTeam, 0, 0,
                durationSeconds, 0L, secondsToNanos(durationSeconds), safeAdd(now, countdownNanos), 0L
            )
            sessions[fieldId] = session
            results.remove(fieldId)
            effects += Effect.Lock(fieldId, generation, true)
            snapshot(session, now).also { effects += Effect.Changed(it) }
        }
        dispatch(effects)
        return snapshot
    }

    fun updateCandidates(fieldId: FootballFieldId, generation: Long, roster: FootballMatchRoster): Boolean =
        mutate(fieldId) { session, _, _ ->
            if (session.generation != generation || session.phase != FootballMatchPhase.PREPARING) return@mutate false
            val red = FootballMatchRules.sortedPlayers(roster.red)
            val redIds = red.mapTo(hashSetOf()) { it.playerId }
            val blue = FootballMatchRules.sortedPlayers(roster.blue).filterNot { it.playerId in redIds }
            session.candidates = FootballMatchRoster(red, blue)
            true
        }

    fun confirmKickoff(fieldId: FootballFieldId, generation: Long, roster: FootballMatchRoster): Boolean =
        mutate(fieldId) { session, now, _ ->
            if (session.generation != generation || session.phase != FootballMatchPhase.PREPARING) return@mutate false
            val red = FootballMatchRules.sortedPlayers(roster.red)
            val redIds = red.mapTo(hashSetOf()) { it.playerId }
            val blue = FootballMatchRules.sortedPlayers(roster.blue).filterNot { it.playerId in redIds }
            if (red.isEmpty() || blue.isEmpty()) return@mutate false
            session.candidates = FootballMatchRoster(red, blue)
            session.roster = session.candidates
            session.phase = FootballMatchPhase.COUNTDOWN
            session.deadlineNanos = safeAdd(now, secondsToNanos(settings.countdownSeconds))
            session.lastCountdownSecond = 0
            true
        }

    fun cancelPreparation(fieldId: FootballFieldId, generation: Long): Boolean {
        val removed = synchronized(this) {
            val session = sessions[fieldId] ?: return false
            if (session.generation != generation || session.phase != FootballMatchPhase.PREPARING) return false
            sessions.remove(fieldId) ?: return false
        }
        listener.onMatchLockChanged(fieldId, removed.generation, false)
        listener.onMatchCleared(fieldId)
        return true
    }

    fun updateDuration(fieldId: FootballFieldId, seconds: Long): Boolean = mutate(fieldId) { session, _, _ ->
        if (session.phase != FootballMatchPhase.PREPARING || !FootballMatchRules.validDuration(seconds, settings)) return@mutate false
        session.regulationSeconds = seconds
        session.remainingNanos = secondsToNanos(seconds)
        true
    }

    fun tick(now: Long = clockNanos()) {
        val effects = mutableListOf<Effect>()
        synchronized(this) {
            sessions.values.toList().forEach { session ->
                when (session.phase) {
                    FootballMatchPhase.PREPARING -> Unit
                    FootballMatchPhase.COUNTDOWN -> {
                        val seconds = nanosToDisplaySeconds((session.deadlineNanos - now).coerceAtLeast(0L))
                        if (seconds in 1..3 && seconds != session.lastCountdownSecond) {
                            session.lastCountdownSecond = seconds
                            effects += Effect.Countdown(session.fieldId, session.generation, seconds)
                        }
                        if (now >= session.deadlineNanos) {
                            session.phase = FootballMatchPhase.RUNNING
                            session.deadlineNanos = safeAdd(now, session.remainingNanos)
                            effects += Effect.Kickoff(session.fieldId, session.generation)
                            effects += Effect.Lock(session.fieldId, session.generation, false)
                            effects += Effect.Changed(snapshot(session, now))
                        }
                    }
                    FootballMatchPhase.RUNNING -> {
                        val statusMinute = elapsedSeconds(session, now) / settings.statusBroadcastSeconds
                        if (statusMinute > session.lastStatusMinute) {
                            session.lastStatusMinute = statusMinute
                            effects += Effect.Status(snapshot(session, now))
                        }
                        if (remainingNanos(session, now) <= 0L) {
                            session.remainingNanos = 0L
                            session.phase = FootballMatchPhase.AWAITING_DECISION
                            session.decisionDeadlineNanos = safeAdd(now, secondsToNanos(settings.decisionSeconds))
                            effects += Effect.Lock(session.fieldId, session.generation, true)
                            effects += Effect.Changed(snapshot(session, now))
                        }
                    }
                    FootballMatchPhase.AWAITING_DECISION -> if (now >= session.decisionDeadlineNanos) {
                        finishLocked(session, effects, now)
                    }
                    FootballMatchPhase.PAUSED -> Unit
                }
            }
        }
        dispatch(effects)
    }

    fun pause(fieldId: FootballFieldId): Boolean = mutate(fieldId) { session, now, effects ->
        if (session.phase != FootballMatchPhase.RUNNING) return@mutate false
        session.remainingNanos = remainingNanos(session, now)
        session.phase = FootballMatchPhase.PAUSED
        effects += Effect.Lock(fieldId, session.generation, true)
        true
    }

    fun resume(fieldId: FootballFieldId): Boolean = mutate(fieldId) { session, now, effects ->
        if (session.phase != FootballMatchPhase.PAUSED) return@mutate false
        session.phase = FootballMatchPhase.RUNNING
        session.deadlineNanos = safeAdd(now, session.remainingNanos)
        effects += Effect.Lock(fieldId, session.generation, false)
        true
    }

    fun addTime(fieldId: FootballFieldId, seconds: Long): Boolean = mutate(fieldId) { session, now, effects ->
        if (session.phase !in setOf(FootballMatchPhase.RUNNING, FootballMatchPhase.PAUSED, FootballMatchPhase.AWAITING_DECISION) ||
            !FootballMatchRules.validAddedTime(seconds, session.addedSeconds, settings)) return@mutate false
        val addedNanos = secondsToNanos(seconds)
        session.addedSeconds += seconds
        when (session.phase) {
            FootballMatchPhase.RUNNING -> session.deadlineNanos = safeAdd(session.deadlineNanos, addedNanos)
            FootballMatchPhase.PAUSED -> session.remainingNanos = safeAdd(session.remainingNanos, addedNanos)
            FootballMatchPhase.AWAITING_DECISION -> {
                session.remainingNanos = addedNanos
                session.deadlineNanos = safeAdd(now, addedNanos)
                session.phase = FootballMatchPhase.RUNNING
                session.decisionDeadlineNanos = 0L
                effects += Effect.Lock(fieldId, session.generation, false)
            }
            FootballMatchPhase.PREPARING, FootballMatchPhase.COUNTDOWN -> return@mutate false
        }
        true
    }

    fun adjustScore(fieldId: FootballFieldId, side: FootballMatchSide, delta: Int, refereeId: UUID, refereeName: String): Boolean =
        mutate(fieldId) { session, now, _ ->
            if (session.phase !in setOf(FootballMatchPhase.RUNNING, FootballMatchPhase.PAUSED, FootballMatchPhase.AWAITING_DECISION) || delta !in setOf(-1, 1)) return@mutate false
            val current = if (side == FootballMatchSide.RED) session.redScore else session.blueScore
            if (current + delta < 0) return@mutate false
            if (side == FootballMatchSide.RED) session.redScore += delta else session.blueScore += delta
            session.stats.adjustments += FootballMatchScoreAdjustment(refereeId, refereeName, side, delta, elapsedSeconds(session, now))
            true
        }

    fun recordGoal(fieldId: FootballFieldId, generation: Long, goalToken: Long, scoringSide: FootballScoringSide, scorer: FootballController?): Boolean =
        mutate(fieldId) { session, _, _ ->
            if (session.generation != generation || session.phase != FootballMatchPhase.RUNNING || !session.stats.acceptedGoalTokens.add(goalToken)) return@mutate false
            val side = FootballMatchSide.fromScoringSide(scoringSide)
            if (side == FootballMatchSide.RED) session.redScore++ else session.blueScore++
            if (scorer == null) {
                if (side == FootballMatchSide.RED) session.stats.unknownRedGoals++ else session.stats.unknownBlueGoals++
            } else {
                when (if (session.roster.red.isEmpty() && session.roster.blue.isEmpty()) side else session.roster.sideOf(scorer.playerId)) {
                    side -> increment(if (side == FootballMatchSide.RED) session.stats.redGoals else session.stats.blueGoals, scorer)
                    null -> increment(if (side == FootballMatchSide.RED) session.stats.redOtherGoals else session.stats.blueOtherGoals, scorer)
                    else -> increment(session.stats.ownGoals, scorer)
                }
            }
            true
        }

    fun recordOut(fieldId: FootballFieldId, generation: Long, controller: FootballController?): Boolean = mutate(fieldId) { session, _, _ ->
        if (session.generation != generation || session.phase != FootballMatchPhase.RUNNING) return@mutate false
        if (controller == null) session.stats.unknownOuts++ else {
            increment(session.stats.outs, controller)
            when (if (session.roster.red.isEmpty() && session.roster.blue.isEmpty()) null else session.roster.sideOf(controller.playerId)) {
                FootballMatchSide.RED -> increment(session.stats.redOuts, controller)
                FootballMatchSide.BLUE -> increment(session.stats.blueOuts, controller)
                null -> increment(session.stats.otherOuts, controller)
            }
        }
        true
    }

    fun updateTeam(fieldId: FootballFieldId, side: FootballMatchSide, name: String? = null, color: FootballMatchColor? = null): Boolean =
        mutate(fieldId) { session, _, _ ->
            val current = if (side == FootballMatchSide.RED) session.redTeam else session.blueTeam
            val other = if (side == FootballMatchSide.RED) session.blueTeam else session.redTeam
            val validatedName = name?.let { FootballMatchRules.validTeamName(it, settings.maxTeamNameLength) } ?: current.name
            if (name != null && FootballMatchRules.validTeamName(name, settings.maxTeamNameLength) == null) return@mutate false
            val selectedColor = color ?: current.color
            if (selectedColor !in settings.colors || selectedColor == other.color) return@mutate false
            val updated = FootballMatchTeam(validatedName, selectedColor)
            if (side == FootballMatchSide.RED) session.redTeam = updated else session.blueTeam = updated
            true
        }

    fun finish(fieldId: FootballFieldId): FootballMatchResult? {
        val effects = mutableListOf<Effect>()
        val result = synchronized(this) {
            val session = sessions[fieldId] ?: return null
            finishLocked(session, effects, clockNanos())
        }
        dispatch(effects)
        return result
    }

    fun clear(fieldId: FootballFieldId) {
        val removed = synchronized(this) { results.remove(fieldId); sessions.remove(fieldId) }
        if (removed != null) listener.onMatchLockChanged(fieldId, removed.generation, false)
        listener.onMatchCleared(fieldId)
    }

    fun clearAll() {
        val ids = synchronized(this) { (sessions.keys + results.keys).toSet() }
        ids.forEach(::clear)
    }

    @Synchronized fun snapshot(fieldId: FootballFieldId, now: Long = clockNanos()): FootballMatchSnapshot? = sessions[fieldId]?.let { snapshot(it, now) }
    @Synchronized fun snapshots(now: Long = clockNanos()): List<FootballMatchSnapshot> = sessions.values.map { snapshot(it, now) }
    @Synchronized fun lastResult(fieldId: FootballFieldId): FootballMatchResult? = results[fieldId]
    @Synchronized fun generation(fieldId: FootballFieldId): Long? = sessions[fieldId]?.generation
    @Synchronized fun accepts(fieldId: FootballFieldId, generation: Long): Boolean = sessions[fieldId]?.generation == generation
    @Synchronized fun isLocked(fieldId: FootballFieldId): Boolean = sessions[fieldId]?.phase != null && sessions[fieldId]?.phase != FootballMatchPhase.RUNNING
    @Synchronized fun isOwnGoal(fieldId: FootballFieldId, generation: Long, scoringSide: FootballScoringSide, scorer: FootballController?): Boolean {
        val session = sessions[fieldId]?.takeIf { it.generation == generation } ?: return false
        val playerId = scorer?.playerId ?: return false
        val scoring = FootballMatchSide.fromScoringSide(scoringSide)
        return session.roster.sideOf(playerId)?.let { it != scoring } == true
    }

    private fun mutate(fieldId: FootballFieldId, action: (Session, Long, MutableList<Effect>) -> Boolean): Boolean {
        val effects = mutableListOf<Effect>()
        val changed = synchronized(this) {
            val session = sessions[fieldId] ?: return false
            val now = clockNanos()
            if (!action(session, now, effects)) return false
            effects += Effect.Changed(snapshot(session, now))
            true
        }
        dispatch(effects)
        return changed
    }

    private fun finishLocked(session: Session, effects: MutableList<Effect>, now: Long): FootballMatchResult {
        sessions.remove(session.fieldId)
        val result = FootballMatchResult(
            resultTokens.incrementAndGet(), session.fieldId, session.redTeam, session.blueTeam,
            session.redScore, session.blueScore, session.regulationSeconds, session.addedSeconds,
            elapsedSeconds(session, now), statsSnapshot(session.stats), session.roster
        )
        results[session.fieldId] = result
        effects += Effect.Lock(session.fieldId, session.generation, false)
        effects += Effect.Finished(result)
        return result
    }

    private fun snapshot(session: Session, now: Long) = FootballMatchSnapshot(
        session.fieldId, session.generation, session.phase, session.redTeam, session.blueTeam,
        session.redScore, session.blueScore, session.regulationSeconds, session.addedSeconds,
        when (session.phase) {
            FootballMatchPhase.RUNNING -> nanosToMillis(remainingNanos(session, now))
            FootballMatchPhase.PREPARING, FootballMatchPhase.COUNTDOWN, FootballMatchPhase.PAUSED -> nanosToMillis(session.remainingNanos)
            FootballMatchPhase.AWAITING_DECISION -> 0L
        },
        when (session.phase) {
            FootballMatchPhase.COUNTDOWN -> nanosToMillis((session.deadlineNanos - now).coerceAtLeast(0L))
            FootballMatchPhase.AWAITING_DECISION -> nanosToMillis((session.decisionDeadlineNanos - now).coerceAtLeast(0L))
            else -> 0L
        },
        statsSnapshot(session.stats), session.candidates, session.roster
    )

    private fun statsSnapshot(stats: Stats) = FootballMatchStatsSnapshot(
        FootballMatchRules.sortedCounts(stats.redGoals), FootballMatchRules.sortedCounts(stats.blueGoals),
        stats.unknownRedGoals, stats.unknownBlueGoals, FootballMatchRules.sortedCounts(stats.outs), stats.unknownOuts,
        stats.adjustments.toList(), FootballMatchRules.sortedCounts(stats.ownGoals),
        FootballMatchRules.sortedCounts(stats.redOtherGoals), FootballMatchRules.sortedCounts(stats.blueOtherGoals),
        FootballMatchRules.sortedCounts(stats.redOuts), FootballMatchRules.sortedCounts(stats.blueOuts),
        FootballMatchRules.sortedCounts(stats.otherOuts)
    )

    private fun increment(map: MutableMap<UUID, Pair<String, Int>>, controller: FootballController) {
        val current = map[controller.playerId]?.second ?: 0
        map[controller.playerId] = controller.playerName to current + 1
    }

    private fun elapsedSeconds(session: Session, now: Long): Long {
        val total = secondsToNanos(session.regulationSeconds + session.addedSeconds)
        return ((total - remainingNanos(session, now)).coerceAtLeast(0L) / NANOS_PER_SECOND)
    }

    private fun remainingNanos(session: Session, now: Long): Long = when (session.phase) {
        FootballMatchPhase.RUNNING -> (session.deadlineNanos - now).coerceAtLeast(0L)
        else -> session.remainingNanos.coerceAtLeast(0L)
    }

    private fun dispatch(effects: List<Effect>) = effects.forEach { effect -> when (effect) {
        is Effect.Changed -> listener.onMatchChanged(effect.snapshot)
        is Effect.Lock -> listener.onMatchLockChanged(effect.fieldId, effect.generation, effect.locked)
        is Effect.Kickoff -> listener.onMatchKickoff(effect.fieldId, effect.generation)
        is Effect.Countdown -> listener.onMatchCountdown(effect.fieldId, effect.generation, effect.seconds)
        is Effect.Status -> listener.onMatchStatus(effect.snapshot)
        is Effect.Finished -> listener.onMatchFinished(effect.result)
        is Effect.Cleared -> listener.onMatchCleared(effect.fieldId)
    } }

    private fun nanosToDisplaySeconds(nanos: Long): Int = kotlin.math.ceil(nanos / 1_000_000_000.0).toInt()

    private fun secondsToNanos(seconds: Long): Long = seconds.coerceAtLeast(0L).coerceAtMost(Long.MAX_VALUE / NANOS_PER_SECOND) * NANOS_PER_SECOND
    private fun nanosToMillis(nanos: Long): Long = nanos.coerceAtLeast(0L) / 1_000_000L
    private fun safeAdd(left: Long, right: Long): Long = if (right > 0L && left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right

    companion object { private const val NANOS_PER_SECOND = 1_000_000_000L }
}
