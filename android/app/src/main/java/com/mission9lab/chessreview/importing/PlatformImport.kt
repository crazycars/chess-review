package com.mission9lab.chessreview.importing

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

data class ImportedGame(
    val id: String,
    val white: String,
    val black: String,
    val result: String,
    val playedAt: String,
    val pgn: String,
    val source: String,
    val speed: String = "",
    val userSide: String = "",
    val userOutcome: String = "",
)

data class PgnSlice(
    val pgn: String,
    val label: String,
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

    private val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val pgnResultRegex = Regex("""\[Result\s+"([^"]+)"\]""")
    private val lichessUrlRegex = Regex(
        """https?://(?:[\w-]+\.)?lichess\.org/(?:game/export/)?([A-Za-z0-9]{8,12})(?:/(white|black))?""",
        RegexOption.IGNORE_CASE,
    )
    private val chessComUrlRegex = Regex(
        """https?://(?:www\.)?chess\.com/(?:[a-z]{2}/)?(?:game/(?:live|daily)|live/game|daily/game)/(\d+)(?:\?([^\s#]*))?""",
        RegexOption.IGNORE_CASE,
    )

    fun hasSupportedGameUrl(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.contains("[Event ") || trimmed.contains("[White ")) return false
        return lichessUrlRegex.containsMatchIn(trimmed) || chessComUrlRegex.containsMatchIn(trimmed)
    }

    /** Fetch a single public game PGN from a Lichess or Chess.com URL, returning (pgn, optionalSideHint). */
    fun fetchGameByUrl(rawText: String, chessComHintUser: String = ""): Pair<String, String?> {
        val lichess = lichessUrlRegex.find(rawText)
        if (lichess != null) {
            val gameId = lichess.groupValues[1].take(8)
            val sideHint = lichess.groupValues.getOrNull(2)?.lowercase()?.takeIf { it == "white" || it == "black" }
            val url = "https://lichess.org/game/export/$gameId?clocks=false&evals=false&opening=true"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/x-chess-pgn")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Lichess HTTP ${resp.code}")
                val pgn = resp.body?.string()?.trim().orEmpty()
                check(pgn.isNotEmpty()) { "Empty PGN" }
                return pgn to sideHint
            }
        }
        val chessCom = chessComUrlRegex.find(rawText)
        if (chessCom != null) {
            val gameId = chessCom.groupValues[1]
            val query = chessCom.groupValues.getOrNull(2).orEmpty()
            val queryUser = Regex("""(?:^|&)username=([^&]+)""", RegexOption.IGNORE_CASE)
                .find(query)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
            val user = queryUser.ifBlank { chessComHintUser.trim() }
            if (user.isBlank()) error("chesscom_need_user")
            val recent = fetchChessComRecent(user, max = 80)
            val matched = recent.firstOrNull {
                it.id.endsWith(gameId) || it.pgn.contains("/$gameId\"") || it.pgn.contains("/$gameId]")
            } ?: error("Chess.com game #$gameId not found in recent archives for $user")
            return matched.pgn to matched.userSide.ifBlank { null }
        }
        error("Unsupported game URL")
    }

    /** Split a multi-game PGN text into up to [maxGames] individual games with human-readable labels. */
    fun splitMultiPgn(rawText: String, maxGames: Int = 100): List<PgnSlice> {
        val norm = rawText.replace("\r\n", "\n").replace('\r', '\n')
        val slices = ArrayList<String>()
        val cur = StringBuilder()
        var seenMovetext = false
        for (line in norm.lineSequence()) {
            val trimmed = line.trim()
            val isHeader = trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.contains('"')
            if (isHeader && seenMovetext) {
                val built = cur.toString().trim()
                if (built.isNotEmpty()) {
                    slices.add(built)
                    if (slices.size >= maxGames) {
                        cur.setLength(0)
                        break
                    }
                }
                cur.setLength(0)
                seenMovetext = false
            }
            if (!isHeader && trimmed.isNotEmpty() && !trimmed.startsWith("%")) {
                seenMovetext = true
            }
            cur.append(line).append('\n')
        }
        if (cur.isNotEmpty() && slices.size < maxGames) {
            val built = cur.toString().trim()
            if (built.isNotEmpty() && seenMovetext) slices.add(built)
        }
        if (slices.size <= 1) return emptyList()
        val whiteRx = Regex("""\[White\s+"([^"]*)"""" )
        val blackRx = Regex("""\[Black\s+"([^"]*)"""" )
        val dateRx = Regex("""\[Date\s+"([^"]*)"""" )
        return slices.mapIndexedNotNull { index, g ->
            if (g.length > 256 * 1024) return@mapIndexedNotNull null
            val w = whiteRx.find(g)?.groupValues?.get(1)?.ifBlank { "?" } ?: "?"
            val b = blackRx.find(g)?.groupValues?.get(1)?.ifBlank { "?" } ?: "?"
            val d = dateRx.find(g)?.groupValues?.get(1)?.takeIf { !it.contains('?') }.orEmpty()
            val r = extractPgnResult(g).takeIf { it != "*" }.orEmpty()
            val meta = listOf(d, r).filter { it.isNotBlank() }.joinToString(" · ")
            val label = "${index + 1}. $w vs $b" + if (meta.isNotEmpty()) " ($meta)" else ""
            PgnSlice(g, label)
        }
    }

    private fun formatEpochMillis(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        return runCatching {
            Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(dateFmt)
        }.getOrDefault("")
    }

    private fun extractPgnResult(pgn: String): String =
        pgnResultRegex.find(pgn)?.groupValues?.get(1)?.trim().orEmpty()

    private fun resolveUserSide(queriedUser: String, white: String, black: String): String {
        val q = queriedUser.trim()
        if (q.isEmpty()) return ""
        val isW = white.equals(q, ignoreCase = true)
        val isB = black.equals(q, ignoreCase = true)
        return when {
            isW && !isB -> "white"
            isB && !isW -> "black"
            else -> ""
        }
    }

    private fun resolveOutcome(userSide: String, scoreResult: String): String {
        if (userSide.isEmpty()) return ""
        return when (scoreResult) {
            "1-0" -> if (userSide == "white") "win" else "loss"
            "0-1" -> if (userSide == "black") "win" else "loss"
            "1/2-1/2" -> "draw"
            else -> ""
        }
    }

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
                        val pgn = o.optString("pgn")
                        val players = o.getJSONObject("players")
                        val white = players.getJSONObject("white").optJSONObject("user")?.optString("name")
                            ?: players.getJSONObject("white").optString("user", "?")
                        val black = players.getJSONObject("black").optJSONObject("user")?.optString("name")
                            ?: players.getJSONObject("black").optString("user", "?")
                        val score = extractPgnResult(pgn).ifBlank {
                            when (o.optString("winner")) {
                                "white" -> "1-0"
                                "black" -> "0-1"
                                else -> if (o.optString("status") in setOf("draw", "stalemate")) "1/2-1/2" else o.optString("status")
                            }
                        }
                        val side = resolveUserSide(user, white, black)
                        ImportedGame(
                            id = o.optString("id"),
                            white = white,
                            black = black,
                            result = score,
                            playedAt = formatEpochMillis(o.optLong("createdAt", 0L)),
                            pgn = pgn,
                            source = "Lichess",
                            speed = o.optString("speed").replaceFirstChar { it.uppercase() },
                            userSide = side,
                            userOutcome = resolveOutcome(side, score),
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
                    val white = g.getJSONObject("white").optString("username", "?")
                    val black = g.getJSONObject("black").optString("username", "?")
                    val score = extractPgnResult(pgn).ifBlank {
                        g.getJSONObject("white").optString("result") + "-" +
                            g.getJSONObject("black").optString("result")
                    }
                    val side = resolveUserSide(user, white, black)
                    out.add(
                        ImportedGame(
                            id = g.optString("uuid", g.optString("url")),
                            white = white,
                            black = black,
                            result = score,
                            playedAt = formatEpochMillis(g.optLong("end_time", 0L) * 1000L),
                            pgn = pgn,
                            source = "Chess.com",
                            speed = g.optString("time_class").replaceFirstChar { it.uppercase() },
                            userSide = side,
                            userOutcome = resolveOutcome(side, score),
                        )
                    )
                }
            }
        }
        return out
    }
}
