package com.mission9lab.chessreview.engine

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Bundled Stockfish spoken to over UCI on stdin/stdout, mirroring the desktop skill's
 * bundled_engine.py --verify handshake. The binary ships as jniLibs/arm64-v8a/libstockfish.so
 * and is exec'd from nativeLibraryDir as a separate process (no linking, GPLv3 kept at arm's length).
 */
class UciEngine(binary: File, private val checkCancelled: () -> Unit = {}) : AutoCloseable {

    private val process: Process = ProcessBuilder(binary.absolutePath)
        .redirectErrorStream(true)
        .start()

    private val reader = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
    private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))
    private val output = LinkedBlockingQueue<String>(1024)
    @Volatile private var readerFinished = false
    private val outputThread = thread(name = "stockfish-output", isDaemon = true) {
        try {
            while (true) output.put(reader.readLine() ?: break)
        } catch (_: Exception) {
            // Process exit and cancellation close stdout.
        } finally {
            readerFinished = true
        }
    }

    val engineName: String

    init {
        var name = "unknown"
        try {
            send("uci")
            readUntil("uciok") { line ->
                if (line.startsWith("id name ")) name = line.removePrefix("id name ").trim()
            }
        } catch (e: Exception) {
            close()
            throw e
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
        readUntil("bestmove", movetimeMs.coerceAtLeast(1) + 15_000) { line ->
            if (line.startsWith("info ") &&
                !line.contains(" lowerbound ") && !line.contains(" upperbound ") &&
                line.contains(" score ")
            ) {
                depth = Regex(" depth (\\d+)").find(line)?.groupValues?.get(1)?.toInt()
                val cpMatch = Regex(" score cp (-?\\d+)").find(line)
                val mateMatch = Regex(" score mate (-?\\d+)").find(line)
                if (cpMatch != null) {
                    cp = cpMatch.groupValues[1].toInt(); mate = null
                } else if (mateMatch != null) {
                    mate = mateMatch.groupValues[1].toInt(); cp = null
                }
                pv = if (line.contains(" pv ")) {
                    line.substringAfter(" pv ").trim().split(" ").filter { it.isNotEmpty() }
                } else emptyList()
            }
        }
        return EvalInfo(cp, mate, depth, pv)
    }

    private fun send(cmd: String) {
        writer.write(cmd)
        writer.newLine()
        writer.flush()
    }

    private fun readUntil(stop: String, timeoutMs: Long = 15_000, onLine: (String) -> Unit) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            checkCancelled()
            if (System.nanoTime() >= deadline) error("引擎响应超时（等待 $stop）")
            val line = output.poll(50, TimeUnit.MILLISECONDS)
            if (line == null) {
                if (readerFinished) error("引擎进程提前退出（stdout 已关闭）")
                continue
            }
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
            if (!process.waitFor(300, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        } catch (_: Exception) {
        }
        process.destroyForcibly()
        outputThread.interrupt()
    }
}
