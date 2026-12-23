package com.wakesteps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

// 許可と Sleep API が「外れたことに気づく」ための判断と文面。端末に依存しないので単体テストする。

private val SLEEP_SILENCE = Duration.ofHours(24)
/** 登録に失敗しても、この間にデータが届いていれば受信できているので知らせない。 */
private val SLEEP_RECENT = Duration.ofHours(1)
/** 電源を切っていた間にデータが届かないのは故障ではないので、起動してからこの間は途切れとしない。 */
private val SLEEP_BOOT_GRACE = Duration.ofHours(2)

internal const val SLEEP_FAILED = "SLEEP_FAILED"
internal const val SLEEP_STALE = "SLEEP_STALE"
internal const val SETUP_NEEDED = "設定が必要"

/** 登録できなかった理由。例外の中身は本人に見せても分からないので、大きく分ける。 */
internal enum class SleepFailure(val text: String) {
    PERMISSION("身体活動の許可を確かめられませんでした。"),
    SERVICES("Google Play 開発者サービスを使えませんでした。"),
    TEMPORARY("一時的なエラーでした。少し待つと直ることがあります。"),
    OTHER("Google Play 開発者サービスで登録を受け付けませんでした。");

    companion object {
        /** [code] は Google Play 開発者サービスの CommonStatusCodes。 */
        fun of(code: Int?, denied: Boolean): SleepFailure = when {
            denied -> PERMISSION
            code == 1 || code == 2 || code == 3 || code == 9 || code == 17 -> SERVICES
            code == 7 || code == 8 || code == 14 || code == 15 -> TEMPORARY
            else -> OTHER
        }
    }
}

/** Sleep API の登録と受信の時刻。[registeredAt] は最初に登録できた時刻で、登録し直しても動かさない。 */
internal data class SleepTimes(
    val registeredAt: Instant? = null,
    val failure: SleepFailure? = null,
    val failedAt: Instant? = null,
    val lastDataAt: Instant? = null
) {
    fun registered(now: Instant) = copy(registeredAt = registeredAt ?: now, failure = null, failedAt = null)

    /** 時計が戻ると未来の時刻が残るので、今にそろえる（そのままだと、いつまでも途切れに気づけない）。 */
    fun clamped(now: Instant) = copy(
        registeredAt = registeredAt?.let { minOf(it, now) },
        failedAt = failedAt?.let { minOf(it, now) },
        lastDataAt = lastDataAt?.let { minOf(it, now) }
    )
}

internal enum class SleepState { UNSUPPORTED, OFF, RECEIVING, CHECKING, WAITING, STALE, FAILED }

/** 設定タブに出す1行と、理由、「登録し直す」を出すか。 */
internal data class SleepLine(val text: String, val reason: String? = null, val retry: Boolean = false)

/** 見つかった問題。[carried] は今回は確かめられず前の結果を残したもので、それだけでは通知しない。 */
internal data class Findings(val problems: List<String>, val carried: Set<String> = emptySet())

internal data class Notified(val date: LocalDate? = null, val keys: Set<String> = emptySet())

internal object GuardRules {
    /** [uptime] は電源を入れてからの時間（スリープ中も含む）。 */
    fun sleepState(times: SleepTimes, now: Instant, uptime: Duration, supported: Boolean, enabled: Boolean): SleepState {
        if (!supported) return SleepState.UNSUPPORTED
        if (!enabled) return SleepState.OFF
        if (times.failure != null) return SleepState.FAILED
        val safe = times.clamped(now)
        val since = safe.lastDataAt ?: safe.registeredAt
        return when {
            since == null -> SleepState.CHECKING
            uptime >= SLEEP_BOOT_GRACE && Duration.between(since, now) >= SLEEP_SILENCE -> SleepState.STALE
            safe.lastDataAt != null -> SleepState.RECEIVING
            else -> SleepState.WAITING
        }
    }

    fun sleepProblem(times: SleepTimes, now: Instant, uptime: Duration): String? =
        when (sleepState(times, now, uptime, supported = true, enabled = true)) {
        SleepState.STALE -> SLEEP_STALE
        SleepState.FAILED -> SLEEP_FAILED.takeUnless {
            times.lastDataAt?.let { Duration.between(minOf(it, now), now) <= SLEEP_RECENT } == true
        }
        else -> null
    }

    fun sleepLine(times: SleepTimes, now: ZonedDateTime, uptime: Duration, supported: Boolean, enabled: Boolean): SleepLine =
        when (sleepState(times, now.toInstant(), uptime, supported, enabled)) {
            SleepState.UNSUPPORTED -> SleepLine("眠りの推定：このスマホでは使えません")
            SleepState.OFF -> SleepLine("眠りの推定：起床アラームがオフの間は止めています")
            SleepState.RECEIVING -> {
                val at = minOf(checkNotNull(times.lastDataAt), now.toInstant()).atZone(now.zone)
                val day = when (at.toLocalDate()) {
                    now.toLocalDate() -> "今日"
                    now.toLocalDate().minusDays(1) -> "昨日"
                    else -> "${at.monthValue}月${at.dayOfMonth}日"
                }
                SleepLine("眠りの推定：受信中（最後のデータ $day ${WidgetRules.clock(at.toLocalTime())}）")
            }
            SleepState.CHECKING -> SleepLine("眠りの推定：登録を確かめています")
            SleepState.WAITING -> SleepLine("眠りの推定：登録済み。最初のデータを待っています")
            SleepState.STALE -> SleepLine("眠りの推定：24時間以上データが届いていません", retry = true)
            SleepState.FAILED -> SleepLine("眠りの推定：登録できませんでした", times.failure?.text, retry = true)
        }

    /**
     * 今の問題を決める。[healthKnown] が false なら Health Connect、[sleepKnown] が false なら Sleep API の登録は
     * 確かめられなかったので、[previous]（前の結果）を残す。データの途切れは時刻だけで分かるので、いつも調べる。
     */
    fun evaluate(
        enabled: Boolean, missing: List<Need>, healthKnown: Boolean, sleepKnown: Boolean, sleepSupported: Boolean,
        times: SleepTimes, now: Instant, uptime: Duration, previous: List<String>
    ): Findings {
        if (!enabled) return Findings(emptyList())
        val carried = mutableSetOf<String>()
        val needs = missing.filter { healthKnown || it != Need.HEALTH }.toMutableSet()
        if (!healthKnown && Need.HEALTH.name in previous) {
            needs += Need.HEALTH
            carried += Need.HEALTH.name
        }
        // 身体活動がないと登録もできないので、許可の問題としてだけ出す。
        val sleep = if (!sleepSupported || Need.ACTIVITY in missing) null else {
            val found = sleepProblem(times, now, uptime)
            when {
                sleepKnown -> found
                SLEEP_FAILED in previous -> SLEEP_FAILED.also { carried += it }
                else -> found.takeIf { it == SLEEP_STALE }
            }
        }
        return Findings(needs.sorted().map { it.name } + listOfNotNull(sleep), carried)
    }

    /** 同じ内容は1日1回まで。新しく加わったものがあれば、その日のうちでも知らせる。 */
    fun shouldNotify(found: Findings, today: LocalDate, notified: Notified): Boolean {
        val fresh = found.problems.filter { it !in found.carried }
        return fresh.isNotEmpty() && (notified.date != today || !notified.keys.containsAll(fresh))
    }

    fun notified(before: Notified, today: LocalDate, posted: List<String>): Notified =
        Notified(today, (if (before.date == today) before.keys else emptySet()) + posted)

    /** アプリを開いているときは、許可の問題があれば許可の画面が出ているので、通知しない。 */
    fun mayPost(problems: List<String>, onScreen: Boolean) = !onScreen || opensSettings(problems)

    /** Sleep API だけの問題なら、通知から設定タブを開く。許可があれば、アプリを開くと許可の画面が出る。 */
    fun opensSettings(problems: List<String>) = problems.all { it == SLEEP_FAILED || it == SLEEP_STALE }

    /** 通知の見出しと本文。 */
    fun message(problems: List<String>): Pair<String, String> {
        val each = problems.map(::describe)
        each.singleOrNull()?.let { (title, stops) -> return title to "$stops。押すと直せます" }
        return "確かめたい設定が${each.size}件あります" to
            (each.map { (title, stops) -> "・$title（$stops）" } + "押すと直せます").joinToString("\n")
    }

    /** 何がオフかと、何が止まるか。 */
    private fun describe(problem: String): Pair<String, String> = when (problem) {
        SLEEP_FAILED -> "眠りの推定を登録できませんでした" to "眠った時刻を推定できません"
        SLEEP_STALE -> "眠りの推定にデータが届いていません" to "眠った時刻を推定できません"
        else -> when (Need.valueOf(problem)) {
            Need.NOTIFICATION -> "通知がオフです" to "起床アラームや朝の知らせが届きません"
            Need.ACTIVITY -> "身体活動がオフです" to "歩数と眠った時刻を記録できません"
            Need.CAMERA -> "カメラがオフです" to "朝の「顔を洗う」を確かめられません"
            Need.HEALTH -> "Health Connect の許可がオフです" to "起床と外歩きを判定できません"
            Need.EXACT_ALARM -> "アラームとリマインダーがオフです" to "起床アラームを時刻どおりに鳴らせません"
            Need.BATTERY -> "バッテリーの制限がかかっています" to "朝の見守りや夜の記録が止まることがあります"
            Need.UNUSED -> "使っていないアプリの一時停止がオンです" to "しばらく開かないと、許可やアラームが止まります"
            Need.BACKGROUND_DATA -> "データセーバーの対象になっています" to "裏でスプレッドシートと同期できません"
            Need.ALARM_CHANNEL -> "通知の種類の一部がオフか控えめです" to "アラームや朝の確認に気づけないことがあります"
            Need.FULL_SCREEN -> "全画面の通知がオフです" to "ロック中にアラームを大きく出せません"
            Need.OVERLAY -> "他のアプリの上に表示がオフです" to "朝の手順と夜の声かけの画面を出せません"
            Need.USAGE -> "使用状況へのアクセスがオフです" to "夜にスマホを最後に使った時刻を推定できません"
            Need.LIVE_UPDATE -> "ライブ通知がオフです" to "鳴っている間の状態をロック画面に出し続けられません"
            Need.INSTALL -> "アプリのインストールがオフです" to "新しいバージョンを入れられません"
        }
    }
}
