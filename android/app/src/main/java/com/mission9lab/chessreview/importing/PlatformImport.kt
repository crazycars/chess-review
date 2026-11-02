package com.mission9lab.chessreview.importing

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ImportedGame(
    val id: String,
    val white: String,
    val black: String,
    val result: String,
    val playedAt: String,
    val pgn: String,
    val source: String,
)

/**
 * Public read-only import helpers (no OAuth required for username history).
 * Lichess: ndjson export. Chess.com: published monthly archives.
 */
object PlatformImport {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun fetchLichessRecent(username: String, max: Int = 20): List<ImportedGame> {
        val user = username.trim().trimStart('@')
        require(user.isNotBlank()) { "Lichess username required" }
        val url =
            "https://lichess.org/api/games/user/$user?max=$max&pgnInJson=true&clocks=false&evals=false&opening=true"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/x-ndjson")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Lichess HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            return body.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { line ->
                    runCatching {
                        val o = JSONObject(line)
                        val players = o.getJSONObject("players")
                        val white = players.getJSONObject("white").optJSONObject("user")?.optString("name")
                            ?: players.getJSONObject("white").optString("user", "?")
                        val black = players.getJSONObject("black").optJSONObject("user")?.optString("name")
                            ?: players.getJSONObject("black").optString("user", "?")
                        ImportedGame(
                            id = o.optString("id"),
                            white = white,
                            black = black,
                            result = o.optString("status"),
                            playedAt = o.opt("createdAt")?.toString() ?: "",
                            pgn = o.optString("pgn"),
                            source = "lichess",
                        )
                    }.getOrNull()
                }
                .filter { it.pgn.isNotBlank() }
                .toList()
        }
    }

    fun fetchChessComRecent(username: String, max: Int = 20): List<ImportedGame> {
        val user = username.trim().lowercase()
        require(user.isNotBlank()) { "Chess.com username required" }
        val archivesUrl = "https://api.chess.com/pub/player/$user/games/archives"
        val archivesReq = Request.Builder().url(archivesUrl).header("User-Agent", "ChessReviewOpen/1.2").build()
        val archiveUrls = http.newCall(archivesReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Chess.com archives HTTP ${resp.code}")
            val arr = JSONObject(resp.body!!.string()).getJSONArray("archives")
            (0 until arr.length()).map { arr.getString(it) }.takeLast(3).reversed()
        }
        val out = ArrayList<ImportedGame>()
        for (monthUrl in archiveUrls) {
            if (out.size >= max) break
            val req = Request.Builder().url(monthUrl).header("User-Agent", "ChessReviewOpen/1.2").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val games = JSONObject(resp.body!!.string()).optJSONArray("games") ?: JSONArray()
                for (i in games.length() - 1 downTo 0) {
                    if (out.size >= max) break
                    val g = games.getJSONObject(i)
                    val pgn = g.optString("pgn")
                    if (pgn.isBlank()) continue
                    out.add(
                        ImportedGame(
                            id = g.optString("uuid", g.optString("url")),
                            white = g.getJSONObject("white").optString("username", "?"),
                            black = g.getJSONObject("black").optString("username", "?"),
                            result = g.getJSONObject("white").optString("result") + "-" +
                                g.getJSONObject("black").optString("result"),
                            playedAt = g.opt("end_time")?.toString() ?: "",
                            pgn = pgn,
                            source = "chesscom",
                        )
                    )
                }
            }
        }
        return out
    }
}
