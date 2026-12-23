package com.wakesteps

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

internal object WakeSync {
    private const val DAILY_JOB = 7101
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    fun request(context: Context) {
        val app = context.applicationContext
        scope.launch { run(app) }
    }

    fun scheduleDaily(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(DAILY_JOB) != null) return
        scheduler.schedule(JobInfo.Builder(DAILY_JOB, ComponentName(context, WakeSyncJob::class.java))
            .setPersisted(true)
            .setPeriodic(Duration.ofDays(1).toMillis())
            .build())
    }

    /** URL に接続できるか確かめる。成功なら null、失敗なら理由。 */
    suspend fun test(url: String): String? = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://")) return@withContext "https:// で始まる URL を入力してください。"
        try {
            WakeSheet(trimmed).readProposals()
            null
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            "接続できませんでした（${error.message ?: error.javaClass.simpleName}）。URL とデプロイの公開範囲（全員）を確認してください。"
        }
    }

    suspend fun run(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return@withLock
            // 以前の版が残した、画面を操作した時刻のファイルを消す（ないときは何もしない）。
            File(context.filesDir, "touch_log.txt").delete()
            HealthBackfill(context).run()
            PhoneUsage.backfill(context)
            SleepLog(context).finalizeNights()
            val repository = WakeRepository(context)
            repository.proposalHistory()
            val url = WakeStore(context).sheetUrl
            if (url.isEmpty()) return@withLock
            try {
                val sheet = WakeSheet(url)
                repository.mergeProposals(sheet.readProposals())
                val now = ZonedDateTime.now()
                var payload: JSONObject?
                do {
                    val activity = loadActivity(context, now.toLocalDate(), now.zone, requireBackground = true)
                    payload = repository.sheetPayload(activity, now)
                } while (payload == null)
                sheet.write(payload)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Log.w("WakeSteps", "シートに同期できませんでした（${error.javaClass.simpleName}）。")
            }
        }
    }
}

class WakeSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = scope.launch {
            try {
                // 同期より先に調べる。同期の途中で失敗しても、許可の確認は抜けない。
                GuardCheck.run(applicationContext)
                WakeSync.run(applicationContext)
            } finally {
                if (kotlin.coroutines.coroutineContext[Job]?.isCancelled != true) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}

internal class WakeSheet(private val endpoint: String) {
    fun readProposals(): List<Proposal> {
        val separator = if ('?' in endpoint) "&" else "?"
        val rows = request(URL(endpoint + separator + "action=read")).getJSONArray("proposals")
        // シートは誰でも編集できるので、読めない行は無視する。
        return rows.objects().mapNotNull { runCatching { proposalFromJson(it) }.getOrNull() }
    }

    fun write(payload: JSONObject) {
        check(request(URL(endpoint), payload.toString()).optBoolean("ok")) { "シートの更新に失敗しました。" }
    }

    private fun request(url: URL, body: String? = null): JSONObject {
        var target = url
        var post = body
        repeat(6) {
            require(target.protocol == "https" || target.protocol == "http")
            val connection = target.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                if (post != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connection.outputStream.use { it.write(checkNotNull(post).toByteArray(Charsets.UTF_8)) }
                }
                when (val status = connection.responseCode) {
                    in 200..299 -> {
                        val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val result = JSONObject(response)
                        check(!result.has("error")) { "シートがリクエストを受け付けませんでした。" }
                        return result
                    }
                    301, 302, 303 -> {
                        val location = checkNotNull(connection.getHeaderField("Location"))
                        target = URL(target, location)
                        post = null
                    }
                    else -> error("HTTP $status")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("リダイレクト回数を超えました。")
    }

    companion object {
        private const val GUIDE_ASSET = "muse_guide.md"
        private const val URL_PLACEHOLDER = "{{SYNC_URL}}"

        /** アプリに持つ Muse 向け指示書の全文。同期のたびに guide セルを置き換える。 */
        fun guide(context: Context, syncUrl: String): String =
            fillGuide(context.assets.open(GUIDE_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }, syncUrl)

        /** 指示書の中の同期先 URL を差し込む。クエリは指示書の側で付けるので、末尾の ? や / は落とす。 */
        fun fillGuide(template: String, syncUrl: String): String =
            template.replace(URL_PLACEHOLDER, syncUrl.trim().trimEnd('?', '/'))

        /** 手動・自動の変更はシートにまだ行がないので、行全体を送る。AI の提案は状態だけを更新する。 */
        fun fullRow(id: String): Boolean = id.startsWith("user-") || id.startsWith("auto-")

        fun payload(settings: AlarmSettings, log: List<JSONObject>, history: List<Proposal>, guide: String, now: ZonedDateTime): JSONObject {
            val settingsRows = SettingRule.entries.map { rule ->
                JSONObject().apply {
                    put("key", rule.key)
                    put("value", rule.value(settings))
                    put("min", if (rule == SettingRule.WEEKEND) settings.time.minusHours(1).toString() else rule.min)
                    put("max", if (rule == SettingRule.WEEKEND) minOf(settings.time.plusHours(1), MANUAL_LATEST).toString() else rule.max)
                    put("step_limit", rule.stepLimit)
                    put("rationale", rule.rationale)
                }
            } + JSONObject().apply {
                // 読み取り専用。夜にスマホを置く目標の時刻（次の起床 − 起床の何分前か）。
                put("key", "phone_target")
                put("value", PhoneTarget.time(settings.nextWake(now).toLocalTime(), settings.phoneLead).toString())
                put("min", "")
                put("max", "")
                put("step_limit", "読み取りのみ")
                put("rationale", "夜にスマホを置く目標の時刻。起床の6時間30分前から、少しずつ早まる")
            }
            return JSONObject()
                .put("settings", JSONArray(settingsRows))
                .put("guide", guide)
                .put("log", JSONArray(log))
                .put("proposals", JSONArray(history.map { it.toJson(full = fullRow(it.id)) }))
        }
    }
}

internal data class SheetActivityDay(val activeMin: Int?, val weekActiveMin: Int?)

internal fun sheetActivityDays(snapshot: ActivitySnapshot, today: LocalDate, zone: ZoneId): Map<LocalDate, SheetActivityDay> {
    val firstCachedMonday = (snapshot.walk.keys + snapshot.steps.keys).minOrNull()?.let(ActivityRules::monday)
    val from = minOf(snapshot.from, firstCachedMonday ?: snapshot.from)
    val gym = snapshot.sessions.groupBy { it.start.atZone(zone).toLocalDate() }
    val days = linkedMapOf<LocalDate, SheetActivityDay>()
    var date = from
    var weekTotal: Int? = 0
    while (date <= today) {
        if (date == ActivityRules.monday(date)) weekTotal = 0
        val activeMin = snapshot.walk[date]
        val gymMin = gym[date].orEmpty().sumOf { it.minutes }.toInt()
        weekTotal = weekTotal?.let { total -> activeMin?.let { total + it + gymMin } }
        days[date] = SheetActivityDay(activeMin, weekTotal)
        date = date.plusDays(1)
    }
    return days
}
