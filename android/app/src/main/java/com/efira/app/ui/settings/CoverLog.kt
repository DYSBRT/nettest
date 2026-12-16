package com.efira.app.ui.settings

import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Events of the screenshot covers ([ScreenshotCover]) in this app run, plus recent frame counts of the window and its
 * copy, for the debug archive. Written on the main thread, read from any.
 */
internal object CoverLog {
    private const val TAG = "EfiraCover"
    private const val LINES_MAX = 200
    private const val FRAMES_MAX = 600

    private class Line(val at: Long, val text: String)

    private val lines = ArrayDeque<Line>()
    private val frames = ArrayDeque<Long>()
    private val copies = ArrayDeque<Long>()

    @Synchronized
    fun add(text: String) {
        Log.i(TAG, text)
        lines.addLast(Line(System.currentTimeMillis(), text))
        while (lines.size > LINES_MAX) lines.removeFirst()
    }

    /** Records a window frame at [now] (uptime). */
    @Synchronized
    fun frame(now: Long) = frames.put(now)

    /** Records a copy frame at [now] (uptime). */
    @Synchronized
    fun copy(now: Long) = copies.put(now)

    private fun ArrayDeque<Long>.put(now: Long) {
        addLast(now)
        while (size > FRAMES_MAX) removeFirst()
    }

    @Synchronized
    fun text(): String = buildString {
        val now = SystemClock.uptimeMillis()
        for (seconds in listOf(1, 5, 30)) {
            fun ArrayDeque<Long>.since() = count { now - it <= seconds * 1000L }
            append("Last ").append(seconds).append(" s: ").append(frames.since()).append(" frames of the window, ").append(copies.since()).append(" of the copy\n")
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        for (line in lines) append(time.format(Date(line.at))).append("  ").append(line.text).append('\n')
    }
}
