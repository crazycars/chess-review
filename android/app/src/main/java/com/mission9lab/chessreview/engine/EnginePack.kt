package com.mission9lab.chessreview.engine

import android.content.Context
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The domestic release candidate always resolves the packaged, release-tested engine.
 * The legacy downloader below has no call sites in this distribution.
 */
object EnginePack {
    private const val TAG = "EnginePack"
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun resolveBinary(context: Context): File {
        // Release-tested engine wins over any stale on-demand build from older versions.
        val packaged = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (packaged.isFile) return packaged
        error("Stockfish binary missing — package libstockfish.so or download engine pack")
    }

    /**
     * Best-effort download of a remote engine pack. Safe to call from a background thread.
     * Returns true if a verified binary is now under filesDir/engine/.
     */
    fun ensureDownloaded(context: Context, onProgress: ((Long, Long) -> Unit)? = null): Boolean {
        val dest = File(context.filesDir, "engine/libstockfish.so")
        if (dest.isFile && dest.length() > 1_000_000) return true
        val manifest = readManifest(context) ?: return false
        val url = manifest.optString("download_url")
        val sha = manifest.optString("sha256")
        if (url.isBlank()) return false
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "libstockfish.so.part")
        try {
            val req = Request.Builder().url(url).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "download failed HTTP ${resp.code}")
                    return false
                }
                val body = resp.body ?: return false
                val total = body.contentLength()
                var read = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            read += n
                            onProgress?.invoke(read, total)
                        }
                    }
                }
            }
            if (sha.isNotBlank()) {
                val actual = sha256(tmp)
                if (!actual.equals(sha, ignoreCase = true)) {
                    Log.w(TAG, "SHA mismatch: expected $sha got $actual")
                    tmp.delete()
                    return false
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            dest.setExecutable(true)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "ensureDownloaded: ${e.message}")
            tmp.delete()
            return false
        }
    }

    private fun readManifest(context: Context): JSONObject? {
        return try {
            context.assets.open("engine-pack.json").bufferedReader().use {
                JSONObject(it.readText())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
