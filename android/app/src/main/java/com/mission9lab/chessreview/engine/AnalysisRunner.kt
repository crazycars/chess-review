package com.mission9lab.chessreview.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * Kotlin port of analyze_game.py's screening loop: evaluate every position briefly, compute
 * per-move rank-score loss from the user's perspective, then refine the worst user moves.
 * Same output schema, except pv is kept as UCI ("pv_uci") — android_bridge.py converts to SAN.
 */
object AnalysisRunner {

    private const val MATE_SENTINEL = 100000L
    private const val REFINE_COUNT = 8

    /** python-chess Mate.score(mate_score=100000) semantics, flipped to the user's POV. */
    private fun rankScore(cp: Int?, mate: Int?, whiteToMove: Boolean, userIsWhite: Boolean): Long {
        val raw: Long = when {
            mate != null && mate > 0 -> MATE_SENTINEL - (mate - 1)
            mate != null && mate < 0 -> -MATE_SENTINEL - (mate + 1)
            mate != null -> -MATE_SENTINEL // mate 0: side to move has already been checkmated
            else -> cp?.toLong() ?: 0L
        }
        // Engine scores are side-to-move POV; convert like python-chess Score.pov(color).
        return if (whiteToMove == userIsWhite) raw else -raw
    }

    fun analyze(
        engine: UciEngine,
        positions: JSONObject,
        userColor: String,
        screenMs: Long,
        refineMs: Long,
        onProgress: (done: Int, total: Int) -> Unit,
    ): JSONObject {
        val states = positions.getJSONArray("states")
        val plies = positions.getInt("plies")
        val userIsWhite = userColor == "white"
        val userMoves = (0 until plies).count { states.getJSONObject(it).getString("color") == userColor }
        val total = (plies + 1) + 2 * minOf(REFINE_COUNT, userMoves)
        var done = 0

        data class E(val cp: Int?, val mate: Int?, val depth: Int?, val pv: List<String>, val rank: Long)

        fun evalState(i: Int, ms: Long): E {
            val st = states.getJSONObject(i)
            val whiteToMove = st.getString("color") == "white"
            val info = engine.evaluate(st.getString("fen"), ms)
            return E(info.cp, info.mate, info.depth, info.pvUci, rankScore(info.cp, info.mate, whiteToMove, userIsWhite))
        }

        fun evalJson(e: E): JSONObject = JSONObject()
            .put("cp", e.cp ?: JSONObject.NULL)
            .put("mate", e.mate ?: JSONObject.NULL)
            .put("rank_score", e.rank)
            .put("depth", e.depth ?: JSONObject.NULL)
            .put("pv_uci", JSONArray(e.pv))

        val evals = ArrayList<E>(plies + 1)
        for (i in 0..plies) {
            evals.add(evalState(i, screenMs))
            onProgress(++done, total)
        }

        val rows = JSONArray()
        val userLosses = ArrayList<Pair<Int, Long>>()
        for (i in 0 until plies) {
            val before = evals[i]
            val after = evals[i + 1]
            val st = states.getJSONObject(i)
            val side = st.getString("color")
            val isUser = side == userColor
            val loss = before.rank - after.rank
            val number = st.getInt("number")
            val san = states.getJSONObject(i + 1).optString("san", "")
            val label = number.toString() + (if (side == "white") ". " else "… ") + san
            rows.put(
                JSONObject()
                    .put("ply", i)
                    .put("move", label)
                    .put("side", side)
                    .put("is_user", isUser)
                    .put("before", evalJson(before))
                    .put("after", evalJson(after))
                    .put("loss_rank", loss)
            )
            if (isUser) userLosses.add(i to loss)
        }

        val refined = userLosses.sortedByDescending { it.second }.take(REFINE_COUNT)
        val refinedPlies = JSONArray()
        for ((ply, _) in refined) {
            val row = rows.getJSONObject(ply) // ply == index: rows are appended in ply order
            val beforeR = evalState(ply, refineMs)
            val afterR = evalState(ply + 1, refineMs)
            row.put("before_refined", evalJson(beforeR))
            row.put("after_refined", evalJson(afterR))
            row.put("loss_rank_refined", beforeR.rank - afterR.rank)
            refinedPlies.put(ply)
            onProgress(++done, total)
            onProgress(++done, total)
        }

        val analysis = JSONObject()
            .put("engine", engine.engineName)
            .put("perspective", userColor)
            .put("score_pov", "side_to_move")
            .put("screen_seconds", screenMs / 1000.0)
            .put("refine_seconds", refineMs / 1000.0)
            .put(
                "note",
                "Scores are from the requested player perspective. rank_score uses an internal mate sentinel; never display it as pawn evaluation. Candidate ranking is not a coaching verdict. classification/accuracy are product heuristics, not Chess.com-identical."
            )
            .put("headers", positions.getJSONObject("headers"))
            .put("rows", rows)
            .put("refined_plies", refinedPlies)

        val headers = positions.getJSONObject("headers")
        val bookPlies = LinkedHashSet<Int>()
        if (headers.optString("ECO").isNotBlank() || headers.optString("Opening").isNotBlank()) {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.optBoolean("is_user") && row.optInt("ply") < 8) {
                    bookPlies.add(row.getInt("ply"))
                }
            }
        }
        Classify.annotate(analysis, bookPlies)
        return analysis
    }
}
