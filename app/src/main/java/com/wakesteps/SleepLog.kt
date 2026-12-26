package com.wakesteps

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 朝の質問に答えられる期限。 */
internal val SLEEP_QUESTION_END: LocalTime = LocalTime.of(18, 0)

/** 寝つきの記録。起床の記録、夜の記録、Sleep API の出来事を合わせて、朝の質問と推定を作る。 */
internal class SleepLog(context: Context) {
    private val context = context.applicationContext
    private val store = WakeStore(this.context)

    /** 寝る準備と寝つきの自動の値。 */
    fun autoPrep(): Int = store.locked {
        val down = store.records.values.mapNotNull { day -> day.phoneLastUse?.let { day.date to it } }.toMap()
        PrepTime.auto(PrepTime.samples(store.nights.values, down))
    }

    /** いま使う寝る準備と寝つきの時間。手動があればそれ。 */
    fun prep(): Int = store.prepManual ?: autoPrep()

    /** 朝の質問。起床の予定を過ぎてから18時までで、まだ答えていないときだけ。 */
    fun question(now: ZonedDateTime = ZonedDateTime.now()): SleepQuestion? {
        if (now.toLocalTime() >= SLEEP_QUESTION_END) return null
        val date = now.toLocalDate()
        if (store.locked { store.nights[date]?.answered } == true) return null
        val day = store.locked { store.records[date] }
        if (day?.alarmStartedAt == null && !store.settings.enabled) return null
        return build(date, day, now.zone, now.toInstant())
    }

    fun answer(question: SleepQuestion, answer: SleepAnswer) {
        store.updateNight(question.date) { SleepAnswers.apply(it, question, answer) }
        WakeSync.request(context)
    }

    /**
     * 答えていない夜を推定のまま記録する。Sleep API の区間は起きてから遅れて届くことがあるので、
     * 出来事が残っている直近の日は、推定のままの値を作り直す。
     */
    fun finalizeNights(now: ZonedDateTime = ZonedDateTime.now()) {
        val today = now.toLocalDate()
        for (back in SleepEvents.KEEP_DAYS - 1 downTo 0L) {
            val date = today.minusDays(back)
            val day = store.locked { store.records[date] }
            val night = store.locked { store.nights[date] }
            if (day == null && night == null) continue
            // 前の日までの推定は作り直さない（古い出来事が消えかけた状態で、値が変わらないように）。
            if (date != today && night?.asleepSource != null) continue
            val question = build(date, day, now.zone, now.toInstant()) ?: continue
            if (question.estimate != null) store.updateNight(date) { SleepAnswers.estimated(it, question) }
        }
    }

    private fun build(date: LocalDate, day: DayRecord?, zone: ZoneId, now: Instant): SleepQuestion? {
        // 鳴らさなかった日は起きた時刻が分からず、朝のスマホを夜の分と取り違えるので、推定しない。
        if (day?.alarmStartedAt == null && date in store.settings.skips) return null
        val scheduled = day?.scheduledWake ?: store.settings.wakeTime(date)
        val wake = day?.alarmStartedAt ?: date.atTime(scheduled).atZone(zone).toInstant()
        if (now < wake) return null
        // 起床の記録にまだ入っていなければ、あとで補うのと同じ方法でここでも数える。
        val down = day?.phoneLastUse
            ?: PhoneUsage.lastNightUse(context, day ?: DayRecord(date, scheduledWake = scheduled), zone)
            ?: return null
        val events = SleepEvents(context)
        val raw = SleepOnset.raw(down, wake, events.segmentStarts(), events.guesses())
        val correction = SleepOnset.correction(store.locked { store.nights.values.filter { it.date < date } })
        return SleepQuestion.of(date, down, wake, raw, correction, prep())
    }
}
