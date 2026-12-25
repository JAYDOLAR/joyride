package inc.`fun`.joyride.skydive

/**
 * Separates actions performed for the current active request turn from actions
 * completed in earlier finished turns so the model never confuses past work
 * (or a past confirmation/app) with the user's current request.
 */
internal class SessionContextTracker(private val maxHistoryItems: Int = 16) {
    internal data class RecordedAction(
        val turnId: Int,
        val atMs: Long,
        val tool: String,
        val detail: String,
        val app: String,
        val ok: Boolean,
    )

    internal data class Snapshot(
        val currentTurnId: Int,
        val currentTurnActions: List<Map<String, Any>>,
        val earlierCompletedActions: List<Map<String, Any>>,
    )

    private val actions = ArrayDeque<RecordedAction>()
    private var turnId = 1

    @Synchronized
    fun currentTurnId(): Int = turnId

    @Synchronized
    fun advanceTurn(): Int {
        turnId++
        return turnId
    }

    @Synchronized
    fun record(atMs: Long, tool: String, detail: String, app: String, ok: Boolean) {
        actions.addLast(
            RecordedAction(
                turnId = turnId,
                atMs = atMs,
                tool = tool,
                detail = detail.take(80),
                app = app.take(64),
                ok = ok,
            )
        )
        while (actions.size > maxHistoryItems) actions.removeFirst()
    }

    @Synchronized
    fun currentTurnCount(): Int = actions.count { it.turnId == turnId }

    @Synchronized
    fun earlierTurnCount(): Int = actions.count { it.turnId < turnId }

    @Synchronized
    fun currentTurnSnapshot(nowMs: Long): List<Map<String, Any>> =
        actions.filter { it.turnId == turnId }.map { it.toMap(nowMs, currentTurnId = turnId, isCurrent = true) }

    @Synchronized
    fun snapshot(nowMs: Long, limit: Int = maxHistoryItems): Snapshot {
        val recent = actions.takeLast(limit)
        val current = recent.filter { it.turnId == turnId }
            .map { it.toMap(nowMs, currentTurnId = turnId, isCurrent = true) }
        val earlier = recent.filter { it.turnId < turnId }
            .map { it.toMap(nowMs, currentTurnId = turnId, isCurrent = false) }
        return Snapshot(
            currentTurnId = turnId,
            currentTurnActions = current,
            earlierCompletedActions = earlier,
        )
    }

    private fun RecordedAction.toMap(nowMs: Long, currentTurnId: Int, isCurrent: Boolean): Map<String, Any> {
        val map = mutableMapOf<String, Any>(
            "turn" to turnId,
            "scope" to if (isCurrent) "current_request" else "past_completed_request",
            "tool" to tool,
            "detail" to detail,
            "ok" to ok,
            "seconds_ago" to ((nowMs - atMs) / 1000L).coerceAtLeast(0L),
        )
        if (!isCurrent) map["turns_ago"] = (currentTurnId - turnId).coerceAtLeast(1)
        if (app.isNotEmpty()) map["app"] = app
        return map
    }
}
