package com.benzos.kovetft.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class LogEntry(val ts: Long, val dir: String, val text: String)

/** In-memory log console + continuous JSONL file log (survives app restarts / background). */
object LogStore {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val tsFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
    private const val MAX_LINES = 2000
    private const val MAX_KEEP = 1800

    val entries = mutableStateListOf<LogEntry>()
    private var baseDir: File? = null
    private var currentFile: File? = null
    private var currentDay = ""
    private var loaded = false

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        val dir = File(ctx.applicationContext.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        baseDir = dir
        // File I/O stays off the main thread: load the tail of today's log + prune old files on io.
        val f = fileForDay(dayFmt.format(Date()))
        io.execute {
            try {
                if (f.exists()) {
                    val lines = try { f.readLines().takeLast(250) } catch (_: Exception) { emptyList() }
                    val loaded = ArrayList<LogEntry>()
                    for (line in lines) {
                        try {
                            val o = JSONObject(line)
                            loaded.add(LogEntry(o.optLong("ts"), o.optString("dir", "SYS"), o.optString("text")))
                        } catch (_: Exception) {
                            loaded.add(LogEntry(System.currentTimeMillis(), "SYS", line.take(1000)))
                        }
                    }
                    main.post { loaded.forEach { if (entries.size < MAX_LINES) entries.add(it) } }
                }
            } catch (_: Exception) { }
            try {
                val cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000
                dir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
            } catch (_: Exception) { }
        }
    }

    private fun fileForDay(day: String): File = File(baseDir, "kove-tft-$day.jsonl")

    fun add(dir: String, text: String) {
        val ts = System.currentTimeMillis()
        main.post {
            entries.add(LogEntry(ts, dir, text))
            if (entries.size > MAX_LINES) {
                val drop = entries.size - MAX_KEEP
                repeat(drop.coerceAtMost(entries.size)) { if (entries.isNotEmpty()) entries.removeAt(0) }
            }
        }
        io.execute {
            try {
                synchronized(lock) {
                    val day = dayFmt.format(Date(ts))
                    if (currentFile == null || currentDay != day) {
                        currentDay = day
                        currentFile = fileForDay(day)
                    }
                    val f = currentFile!!
                    if (f.exists() && f.length() > 8L * 1024 * 1024) {
                        f.renameTo(File(baseDir, "kove-tft-$day-${ts}.jsonl"))
                    }
                    val line = JSONObject()
                        .put("ts", ts)
                        .put("iso", isoFmt.format(Date(ts)))
                        .put("dir", dir)
                        .put("text", text)
                        .toString()
                    f.appendText(line + "\n")
                }
            } catch (_: Exception) { }
        }
    }

    fun clearDisplay() {
        main.post { entries.clear() }
    }

    fun latestFile(): File? {
        val dir = baseDir ?: return null
        return dir.listFiles()?.filter { it.isFile && it.name.endsWith(".jsonl") }
            ?.maxByOrNull { it.lastModified() }
    }

    fun format(e: LogEntry): String {
        val t = tsFmt.format(Date(e.ts))
        val safe = e.text.replace("\n", " ")
        return "$t  ${e.dir.padEnd(4)}  $safe"
    }

    fun buildText(list: List<LogEntry>, max: Int = 5000): String {
        val sb = StringBuilder()
        for (e in list.takeLast(max)) sb.append(format(e)).append('\n')
        return sb.toString().trimEnd()
    }

    fun shareLatest(ctx: Context) {
        val f = latestFile()
        if (f != null && f.exists() && f.length() > 0) {
            val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Kove TFT log — ${f.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(i, "Share Kove TFT log"))
        } else {
            val text = buildText(entries)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text.ifBlank { "(empty log)" })
            }
            ctx.startActivity(Intent.createChooser(i, "Share Kove TFT log"))
        }
    }
}
