package com.mission9lab.chessreview.engine

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Bundled Stockfish spoken to over UCI on stdin/stdout, mirroring the desktop skill's
 * bundled_engine.py --verify handshake. The binary ships as jniLibs/arm64-v8a/libstockfish.so
 * and is exec'd from nativeLibraryDir as a separate process (no linking, GPLv3 kept at arm's length).
 */
class UciEngine(binary: File) : AutoCloseable {

    private val process: Process = ProcessBuilder(binary.absolutePath)
        .redirectErrorStream(true)
        .start()

    private val reader = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
    private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))

    val engineName: String

    init {
        send("uci")
        var name = "unknown"
        readUntil("uciok") { line ->
            if (line.startsWith("id name ")) name = line.removePrefix("id name ").trim()
        }
        engineName = name
    }

    fun configure(threads: Int, hashMb: Int) {
        send("setoption name Threads value $threads")
        send("setoption name Hash value $hashMb")
        send("isready")
        readUntil("readyok") { }
    }

    data class EvalInfo(val cp: Int?, val mate: Int?, val depth: Int?, val pvUci: List<String>)

    fun evaluate(fen: String, movetimeMs: Long): EvalInfo {
        send("position fen $fen")
        send("go movetime $movetimeMs")
        var cp: Int? = null
        var mate: Int? = null
        var depth: Int? = null
        var pv: List<String> = emptyList()
        readUntil("bestmove") { line ->
            if (line.startsWith("info ") &&
                !line.contains(" lowerbound ") && !line.contains(" upperbound ") &&
                line.contains(" score ") && line.contains(" pv ")
            ) {
                depth = Regex(" depth (\\d+)").find(line)?.groupValues?.get(1)?.toInt()
                val cpMatch = Regex(" score cp (-?\\d+)").find(line)
                val mateMatch = Regex(" score mate (-?\\d+)").find(line)
                if (cpMatch != null) {
                    cp = cpMatch.groupValues[1].toInt(); mate = null
                } else if (mateMatch != null) {
                    mate = mateMatch.groupValues[1].toInt(); cp = null
                }
                pv = line.substringAfter(" pv ").trim().split(" ").filter { it.isNotEmpty() }
            }
        }
        return EvalInfo(cp, mate, depth, pv)
    }

    private fun send(cmd: String) {
        writer.write(cmd)
        writer.newLine()
        writer.flush()
    }

    private fun readUntil(stop: String, onLine: (String) -> Unit) {
        while (true) {
            val line = reader.readLine() ?: throw IllegalStateException("引擎进程提前退出（stdout 已关闭）")
            if (line.startsWith(stop)) {
                onLine(line)
                return
            }
            onLine(line)
        }
    }

    override fun close() {
        try {
            send("quit")
        } catch (_: Exception) {
        }
        try {
            process.waitFor()
        } catch (_: Exception) {
        }
        process.destroyForcibly()
    }
}
