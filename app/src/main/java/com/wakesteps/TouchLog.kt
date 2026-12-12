package com.wakesteps

import android.content.Context
import android.os.UserManager
import java.io.File
import java.time.Duration

/**
 * ユーザー補助で記録した「画面を操作した時刻」。タップ・スクロール・文字入力があった分だけを1分に1件まで残す。
 * 画面が点いているだけ（時計を見た、通知で光った、動画を流したまま）では記録しない。
 *
 * ファイルは1行1件で、`T<ミリ秒>` が操作、`S<ミリ秒>` が記録の開始（サービスの接続）、`E<ミリ秒>` が停止。
 * 開始と停止の印から、ある夜を通して記録していたか（操作がなかったのか、記録していなかったのか）を見分ける。
 */
internal object TouchLog {
    private const val FILE = "touch_log.txt"
    private val KEEP: Duration = Duration.ofDays(8)
    private const val MAX_BYTES = 512 * 1024L
    private var lastMinute = -1L

    data class Entries(val touches: List<Long>, val marks: List<Pair<Long, Boolean>>)

    /** 設定画面に出す記録の様子。[recording] はサービスが接続済みで止まっていないこと。 */
    data class Status(val recording: Boolean, val since: Long?, val lastTouch: Long?, val todayCount: Int)

    fun status(entries: Entries, dayStart: Long): Status {
        val mark = entries.marks.lastOrNull()
        val recording = mark?.second == true
        return Status(
            recording = recording,
            since = mark?.first?.takeIf { recording },
            lastTouch = entries.touches.lastOrNull(),
            todayCount = entries.touches.count { it >= dayStart }
        )
    }

    private fun file(context: Context) = File(context.filesDir, FILE)

    private fun writable(context: Context) = context.getSystemService(UserManager::class.java).isUserUnlocked

    @Synchronized
    fun touched(context: Context, at: Long) {
        val minute = at / 60_000L
        if (minute == lastMinute || !writable(context)) return
        lastMinute = minute
        append(context, "T$at")
    }

    @Synchronized
    fun started(context: Context, at: Long) {
        if (!writable(context)) return
        prune(context, at)
        append(context, "S$at")
    }

    @Synchronized
    fun stopped(context: Context, at: Long) {
        if (writable(context)) append(context, "E$at")
    }

    @Synchronized
    fun read(context: Context): Entries {
        val f = file(context)
        if (!writable(context) || !f.exists()) return Entries(emptyList(), emptyList())
        return parse(f.readLines())
    }

    private fun append(context: Context, line: String) {
        val f = file(context)
        f.appendText(line + "\n")
        if (f.length() > MAX_BYTES) prune(context, System.currentTimeMillis())
    }

    /** 8日より前の行を消す。ただし最後の開始・停止の印は、記録の続き具合を判断するのに要るので残す。 */
    private fun prune(context: Context, now: Long) {
        val f = file(context)
        if (!f.exists()) return
        val cutoff = now - KEEP.toMillis()
        val lines = f.readLines().filter { it.length > 1 }
        val lastMark = lines.lastOrNull { (it[0] == 'S' || it[0] == 'E') && (it.substring(1).toLongOrNull() ?: 0) < cutoff }
        val kept = lines.filter { (it.substring(1).toLongOrNull() ?: 0) >= cutoff }
        f.writeText((listOfNotNull(lastMark) + kept).joinToString("") { it + "\n" })
    }

    fun parse(lines: List<String>): Entries {
        val touches = mutableListOf<Long>()
        val marks = mutableListOf<Pair<Long, Boolean>>()
        for (line in lines) {
            if (line.length < 2) continue
            val time = line.substring(1).toLongOrNull() ?: continue
            when (line[0]) {
                'T' -> touches += time
                'S' -> marks += time to true
                'E' -> marks += time to false
            }
        }
        return Entries(touches.sorted(), marks.sortedBy { it.first })
    }

    /** [start] の時点で記録が動いていて、[end] まで止まらなかったか。 */
    fun covered(marks: List<Pair<Long, Boolean>>, start: Long, end: Long): Boolean {
        val before = marks.lastOrNull { it.first <= start } ?: return false
        return before.second && marks.none { it.first in (start + 1)..end && !it.second }
    }

    /**
     * 操作の時刻の並びから、[start]〜[end] のあいだで最も長く操作がなかった区間の、直前の操作の時刻を返す。
     * 区間の終わりは次の操作か [end]。[minGap] より短ければ眠った区間とはみなさず null。
     */
    fun lastTouchBeforeSleep(touches: List<Long>, start: Long, end: Long, minGap: Long): Long? {
        val inWindow = touches.filter { it in start until end }.sorted()
        var best: Long? = null
        var bestLength = 0L
        for ((i, time) in inWindow.withIndex()) {
            val length = (inWindow.getOrNull(i + 1) ?: end) - time
            if (length > bestLength) { bestLength = length; best = time }
        }
        return best.takeIf { bestLength >= minGap }
    }
}
