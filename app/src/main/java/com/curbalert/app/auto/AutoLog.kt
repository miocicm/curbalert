package com.curbalert.app.auto

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Small on-phone log of auto-detect activity, shown in Settings so failures can be diagnosed. */
object AutoLog {
    private const val MAX_LINES = 60
    private val TF = DateTimeFormatter.ofPattern("MMM d h:mm:ss a")

    private fun file(ctx: Context) = File(ctx.filesDir, "autopark_log.txt")

    @Synchronized
    fun add(ctx: Context, msg: String) {
        runCatching {
            val f = file(ctx)
            val lines = (if (f.exists()) f.readLines() else emptyList()) + "${LocalDateTime.now().format(TF)} — $msg"
            f.writeText(lines.takeLast(MAX_LINES).joinToString("\n"))
        }
    }

    fun read(ctx: Context): List<String> =
        runCatching { file(ctx).takeIf { it.exists() }?.readLines()?.reversed() }.getOrNull().orEmpty()

    fun clear(ctx: Context) { runCatching { file(ctx).delete() } }
}
