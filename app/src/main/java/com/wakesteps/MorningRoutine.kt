package com.wakesteps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** 朝の手順の4ステップ。順番どおりに並べる。 */
enum class MorningStep { CURTAIN, FACE, CLOTHES, OUTSIDE }

/**
 * 朝の覚醒セッションの段階。起床時刻から外歩き達成（か正午）までを1本として扱う。
 * ① 布団（まだ起床の歩数に届いていない） ② 半覚醒（歩数に到達） ③ 支度中（②かつ洗顔済み） ④ 完了。
 * 光（カーテン）は条件に含めない。布団の中の朝日や照明で ② になるのを防ぐため。
 */
enum class MorningStage { BED, HALF, PREP, DONE }

/** 朝の手順と、その表示・見守りの判断（端末に依存しない部分）。 */
internal object MorningRoutine {
    val INDOOR = listOf(MorningStep.CURTAIN, MorningStep.FACE, MorningStep.CLOTHES)

    fun stage(reachedGoal: Boolean, faceDone: Boolean, finished: Boolean): MorningStage = when {
        finished -> MorningStage.DONE
        !reachedGoal -> MorningStage.BED
        faceDone -> MorningStage.PREP
        else -> MorningStage.HALF
    }

    /** 静止を見る窓（分）。半覚醒は10分、支度中は15分。 */
    fun windowMin(stage: MorningStage): Long = if (stage == MorningStage.PREP) 15 else 10

    /** チェックの進捗は日付ごと。保存された日付が今日でなければ空に戻す。 */
    fun load(storedDate: LocalDate?, stored: Set<MorningStep>, today: LocalDate): Set<MorningStep> =
        if (storedDate == today) stored else emptySet()

    /** 最初の未達のステップ。外へ出るまでは「外へ」が残るので、手順の途中では null にならない。 */
    fun next(done: Set<MorningStep>): MorningStep? = MorningStep.entries.firstOrNull { it !in done }

    fun indoorDone(done: Set<MorningStep>): Boolean = done.containsAll(INDOOR)

    fun encode(done: Set<MorningStep>): String = done.joinToString(",") { it.name }

    fun decode(text: String?): Set<MorningStep> =
        text.orEmpty().split(",").mapNotNull { name -> MorningStep.entries.firstOrNull { it.name == name } }.toSet()

    /**
     * 朝のTODO画面を自動で出すか。外歩きの判定中だけ。次のときは出さない：
     * アラーム鳴動中、通話中、すでにこの画面オン中に出した、閉じて10分（優しい確認が保留中なら例外）、
     * 室内の3つが済んだ、直近3分ずっと歩いている。
     */
    fun shouldShow(
        phaseActive: Boolean, ringing: Boolean, inCall: Boolean, shownThisScreenOn: Boolean,
        dismissedAt: Instant?, now: Instant, gentlePending: Boolean, indoorDone: Boolean, walking: Boolean
    ): Boolean {
        if (!phaseActive || ringing || inCall || shownThisScreenOn || indoorDone || walking) return false
        if (!gentlePending && dismissedAt != null && now < dismissedAt.plus(Duration.ofMinutes(DISMISS_MIN))) return false
        return true
    }

    const val DISMISS_MIN = 10L
}

/**
 * 明るさの判定。[LUX] 以上が [HOLD_MS] 続いたらカーテンが開いたと見なす。途中で下回ればやり直す。
 * 光センサーは値が変わらないとイベントが来ないので、経過は [passed] を呼ぶタイマーで判定する。
 */
internal class LightGate(private val lux: Float = LUX, private val holdMs: Long = HOLD_MS) {
    private var brightSince: Long? = null

    fun onLux(value: Float, nowMs: Long) {
        if (value >= lux) { if (brightSince == null) brightSince = nowMs } else brightSince = null
    }

    fun passed(nowMs: Long): Boolean = brightSince?.let { nowMs - it >= holdMs } == true

    companion object {
        const val LUX = 80f
        const val HOLD_MS = 2_500L
    }
}

/** 顔を洗う判定。顔が見えて平均輝度が一定以上のフレームが続いたらクリア。 */
internal class FaceGate(private val needed: Int = FRAMES) {
    private var streak = 0

    fun onFrame(faceFound: Boolean, meanLuma: Float): Boolean {
        streak = if (faceFound && meanLuma >= MIN_LUMA) streak + 1 else 0
        return streak >= needed
    }

    companion object {
        const val FRAMES = 3
        const val MIN_LUMA = 70f

        /** 向きを直した画像（幅 [uw]・高さ [uh]）の座標を、センサーのままの画像（[rotation] 度回して見せている）の座標に直す。 */
        fun toSensor(x: Int, y: Int, uw: Int, uh: Int, rotation: Int): Pair<Int, Int> = when (rotation) {
            90 -> y to (uw - 1 - x)
            180 -> (uw - 1 - x) to (uh - 1 - y)
            270 -> (uh - 1 - y) to x
            else -> x to y
        }
    }
}
