package com.wakesteps.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.wakesteps.RecentActivity
import com.wakesteps.SettingRule
import com.wakesteps.WaitingProposal
import com.wakesteps.WakeSession
import java.time.Duration
import java.time.LocalDate
import kotlin.math.max

private val bigNumber = 80.sp

@Composable
private fun ScreenBox(palette: Palette, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) { content() }
    }
}

/** 炎の光の輪の大きさ（いちばん大きいとき）。炎の幅はこの 120/210。 */
private val glowMax = 210.dp

/** スクロールするときの光の輪の大きさ。理由や問いのカードが下に追いやられないように小さくする。 */
private val glowScroll = 96.dp

/** 炎と光の輪。幅は輪の 120/210。 */
@Composable
private fun StreakFlame(palette: Palette, glowSize: Dp) {
    Box(contentAlignment = Alignment.Center) {
        val t = rememberInfiniteTransition(label = "glow")
        val glow by t.animateFloat(0.75f, 1f, infiniteRepeatable(tween(1500), RepeatMode.Reverse), label = "g")
        Canvas(Modifier.size(glowSize)) {
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFFFF7A2F).copy(alpha = 0.55f * glow), Color.Transparent)),
                radius = size.minDimension / 2 * glow
            )
        }
        Flame(width = glowSize * 120f / 210f, embers = glowSize >= 120.dp, dark = palette.dark)
    }
}

/** 連続日数の数字、節目のバー、バッジの行。 */
@Composable
private fun StreakText(ui: HomeUi, palette: Palette) {
    val next = milestone(ui.streak)
    val span = next.next - next.previous
    val total = span.coerceAtMost(10)
    val filled = ((ui.streak - next.previous) * total) / span
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${ui.streak}", color = palette.text, fontSize = bigNumber, fontWeight = FontWeight.Bold, lineHeight = bigNumber)
            Text("日連続", color = palette.highlight, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp))
        }
        Spacer(Modifier.height(8.dp))
        MilestoneBar(filled, total, palette, Modifier.width(240.dp))
        Spacer(Modifier.height(8.dp))
        Text("あと ${next.next - ui.streak}日 で「${next.label}」バッジ", color = palette.muted, fontSize = 13.sp,
            textAlign = TextAlign.Center)
    }
}

/**
 * 日付・炎と連続日数・カードを縦に並べる。高さは実際に測る。
 * 文字とカードが [viewport] に収まるなら、炎が残りの高さを使う（小さくなりすぎるときは出さない）。
 * 収まらないときは、炎を [glowScroll] に小さくして全体を伸ばし、呼び出し側のスクロールに任せる。
 */
@Composable
private fun HomeLayout(
    viewport: Int, top: @Composable () -> Unit, flame: @Composable (Dp) -> Unit,
    text: @Composable () -> Unit, cards: @Composable () -> Unit
) {
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val full = constraints.copy(minHeight = 0)
        val head = subcompose("top", top).single().measure(full)
        val words = subcompose("text", text).single().measure(full)
        val body = subcompose("cards", cards).single().measure(full)
        val gap = 16.dp.roundToPx()
        val area = viewport - head.height - body.height - gap * 2
        val fits = area >= words.height
        val glow = if (fits) (area - words.height).toDp().coerceAtMost(glowMax) else glowScroll
        val fire = if (glow >= 48.dp) subcompose("flame") { flame(glow) }.single().measure(loose) else null
        val heroHeight = words.height + (fire?.height ?: 0)
        val heroArea = if (fits) area else heroHeight
        val bodyY = head.height + gap + heroArea + gap
        layout(constraints.maxWidth, bodyY + body.height) {
            head.placeRelative(0, 0)
            var y = head.height + gap + (heroArea - heroHeight) / 2
            fire?.let {
                it.placeRelative((constraints.maxWidth - it.width) / 2, y)
                y += it.height
            }
            words.placeRelative(0, y)
            body.placeRelative(0, bodyY)
        }
    }
}

@Composable
private fun TopBar(ui: HomeUi, palette: Palette) {
    Text("${ui.now.monthValue}月${ui.now.dayOfMonth}日（${dayLabel(ui.now.toLocalDate())}）",
        color = palette.muted, fontSize = 14.sp, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun StatsRow(ui: HomeUi, palette: Palette) {
    val minutes = ui.stats.totalOutdoorMin
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("${ui.stats.lightDaysThisMonth}日", "今月 光を浴びた", palette, Modifier.weight(1f))
        StatTile(if (minutes >= 60) "${minutes / 60}h${minutes % 60}m" else "${minutes}分", "累計 朝の散歩", palette, Modifier.weight(1f))
        StatTile(ui.stats.wakeSpreadMin?.let { "±${it}分" } ?: "—", "起床のブレ", palette, Modifier.weight(1f))
    }
}

/**
 * ① ホーム。夜は明日に向けて、昼は今朝の結果を見せる。
 * 1画面に収まるときは炎が残りの高さを使い、収まらないときはスクロールにする（[HomeLayout]）。
 */
@Composable
fun HomeScreen(
    ui: HomeUi, recent: RecentActivity?, onSettings: () -> Unit, onMorning: (() -> Unit)? = null,
    onSleptAgain: ((Boolean) -> Unit)? = null, onSleepAnswer: ((com.wakesteps.SleepAnswer) -> Unit)? = null,
    onSkip: ((LocalDate, Boolean) -> Unit)? = null
) {
    val palette = LocalPalette.current
    Box(Modifier.fillMaxSize().background(palette.background)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val viewport = with(LocalDensity.current) { constraints.maxHeight - 32.dp.roundToPx() }
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                HomeLayout(
                    viewport,
                    top = { TopBar(ui, palette) },
                    flame = { StreakFlame(palette, it) },
                    text = { StreakText(ui, palette) },
                    cards = { HomeCards(ui, recent, onSettings, palette, onMorning, onSleptAgain, onSleepAnswer, onSkip) }
                )
            }
        }
    }
}

@Composable
private fun HomeCards(
    ui: HomeUi, recent: RecentActivity?, onSettings: () -> Unit, palette: Palette, onMorning: (() -> Unit)?,
    onSleptAgain: ((Boolean) -> Unit)?, onSleepAnswer: ((com.wakesteps.SleepAnswer) -> Unit)?,
    onSkip: ((LocalDate, Boolean) -> Unit)?
) {
    val day = isDaytime(ui)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 朝のTODOを閉じたあと、ここから戻れる。
        if (onMorning != null) {
            Button(onClick = onMorning, modifier = Modifier.fillMaxWidth(), colors = accentButton(palette)) {
                Text(com.wakesteps.Coach.MORNING_HEADLINE, fontWeight = FontWeight.Bold)
            }
        }
        // 眠った時刻の質問（18時まで）。問いのカードは一度に1つだけにして、二度寝の自己申告はそのあとに出す。
        val sleepQuestion = ui.sleepQuestion.takeIf { onSleepAnswer != null }
        if (sleepQuestion != null) SleepQuestionCard(sleepQuestion, palette) { onSleepAnswer?.invoke(it) }
        // 正午以降、答えるまで出す自己申告。
        if (sleepQuestion == null && ui.sleptAsk && onSleptAgain != null) {
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(com.wakesteps.Coach.SLEPT_TITLE, color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(com.wakesteps.Coach.SLEPT_BODY, color = palette.muted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { onSleptAgain(true) }, colors = accentButton(palette)) { Text(com.wakesteps.Coach.SLEPT_YES) }
                        OutlinedButton(onClick = { onSleptAgain(false) }) { Text(com.wakesteps.Coach.SLEPT_NO, color = palette.text) }
                    }
                }
            }
        }
        if (!ui.settings.enabled) {
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("アラームはオフです", color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("設定から起床時刻を決めて、オンにしましょう。", color = palette.muted, fontSize = 13.sp)
                    Button(onClick = onSettings, colors = accentButton(palette)) { Text("設定を開く") }
                }
            }
        } else if (day && ui.today?.success == true) {
            TodayCard(ui, palette)
            // 昼のうちにも、明日を鳴らさないと決められるように出す。炎の高さを残すため、小さくする。
            if (onSkip != null) NextWakeRow(ui, palette, onSkip)
        } else {
            val missed = missedToday(ui)
            if (missed != null) MissedCard(ui, missed, palette)
            NextWakeCard(ui, palette, onSkip)
        }
        WeekRow(ui.week, palette)
        if (ui.settings.enabled) RecentActivityCard(recent, palette)
        StatsRow(ui, palette)
    }
}

/**
 * ここ7日の運動。幅を帯で、7日の合計を線で重ねる。状態の言葉や警告色は付けず、位置関係だけで見せる。
 * [recent] が null（初回の読み込み中）のときも同じ大きさで枠だけ出し、読み終わったときに画面がずれないようにする。
 */
@Composable
internal fun RecentActivityCard(recent: RecentActivity?, palette: Palette) {
    val scale = recent?.let { max(it.range.last * 4 / 3, it.total).toFloat().coerceAtLeast(1f) } ?: 1f
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text("ここ7日の運動", color = palette.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(recent?.total?.toString() ?: "—", color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(" 分", color = palette.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            Canvas(
                Modifier.fillMaxWidth().height(12.dp).semantics {
                    contentDescription = recent?.let { "ここ7日の運動 ${it.total}分。目安 ${it.range.first}から${it.range.last}分" }
                        ?: "ここ7日の運動を読み込み中"
                }
            ) {
                val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                drawRoundRect(palette.track, cornerRadius = r)
                if (recent == null) return@Canvas
                val bandStart = size.width * recent.range.first / scale
                val bandEnd = size.width * recent.range.last / scale
                drawRect(palette.accent.copy(alpha = 0.28f), Offset(bandStart, 0f),
                    androidx.compose.ui.geometry.Size(bandEnd - bandStart, size.height))
                val line = size.height / 3
                drawRoundRect(palette.accent, Offset(0f, (size.height - line) / 2),
                    androidx.compose.ui.geometry.Size(size.width * (recent.total / scale).coerceAtMost(1f), line),
                    androidx.compose.ui.geometry.CornerRadius(line / 2))
            }
            Row(Modifier.fillMaxWidth()) {
                val note = when {
                    recent == null -> "読み込み中"
                    recent.stepsMissing -> "歩数を読めていません（ジムの分だけ）"
                    recent.recordedDays < 7 -> "記録 ${recent.recordedDays}日分"
                    else -> ""
                }
                Text(note, color = palette.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(recent?.let { "目安 ${it.range.first}〜${it.range.last}分" } ?: "", color = palette.muted, fontSize = 12.sp)
            }
        }
    }
}

/** 次の起床。[onSkip] には、日付と、鳴らさない（true）か元に戻す（false）かを渡す。 */
@Composable
private fun NextWakeCard(ui: HomeUi, palette: Palette, onSkip: ((LocalDate, Boolean) -> Unit)?) {
    val next = ui.nextWake ?: return
    val today = ui.now.toLocalDate()
    val skipped = ui.skippedWake?.toLocalDate()
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (onSkip == null) 14.dp else 4.dp)) {
            if (skipped != null) {
                Text(com.wakesteps.Coach.skipTitle(skipped, today), color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(com.wakesteps.Coach.SKIP_NOTE, color = palette.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val weekend = next.toLocalDate().dayOfWeek.value >= 6
                    Text("次の朝（${dayLabel(next.toLocalDate())}${if (weekend) "・休日" else ""}）", color = palette.muted, fontSize = 13.sp)
                    // 鳴らさない日があるときの目安は今夜のものではないので、出さない。
                    ui.bedtime?.takeIf { skipped == null }?.let {
                        Text("${clock(it)} ごろ、眠くなったら布団へ", color = palette.muted, fontSize = 13.sp)
                    }
                }
                Text(clock(next), color = palette.text, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            }
            if (onSkip != null) SkipButton(ui, next.toLocalDate(), palette, onSkip, Modifier.align(Alignment.End))
        }
    }
}

/** 次の起床の小さい表示。今朝の結果を見せる昼に使う。 */
@Composable
private fun NextWakeRow(ui: HomeUi, palette: Palette, onSkip: (LocalDate, Boolean) -> Unit) {
    val next = ui.nextWake ?: return
    val skipped = ui.skippedWake?.toLocalDate()
    Panel(palette, Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (skipped != null) {
                    Text(com.wakesteps.Coach.skipTitle(skipped, ui.now.toLocalDate()), color = palette.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("次は ${dayLabel(next.toLocalDate())} ${clock(next)}", color = palette.muted, fontSize = 13.sp)
                } else {
                    Text("次の朝", color = palette.muted, fontSize = 12.sp)
                    Text(clock(next), color = palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
            SkipButton(ui, next.toLocalDate(), palette, onSkip)
        }
    }
}

/** 次の起床 [next] を1回だけ鳴らさない。もう決めてあれば、元に戻す。 */
@Composable
private fun SkipButton(
    ui: HomeUi, next: LocalDate, palette: Palette, onSkip: (LocalDate, Boolean) -> Unit, modifier: Modifier = Modifier
) {
    val skipped = ui.skippedWake?.toLocalDate()
    TextButton(onClick = { onSkip(skipped ?: next, skipped == null) }, modifier = modifier) {
        Text(if (skipped != null) com.wakesteps.Coach.SKIP_UNDO else com.wakesteps.Coach.skipButton(next, ui.now.toLocalDate()),
            color = palette.highlight, fontSize = 14.sp)
    }
}

@Composable
private fun TodayCard(ui: HomeUi, palette: Palette) {
    val record = ui.today ?: return
    Panel(palette, Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(palette.accent), contentAlignment = Alignment.Center) {
                Icon(CheckIcon, contentDescription = null, tint = palette.onAccent)
            }
            Column {
                Text("今朝は達成！", color = palette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                // アラームを終えないまま外を歩いた日は、起床の記録がない。
                val woke = record.goalReachedAt?.atZone(ui.now.zone)?.let { "${clock(it)} 起床 · " }.orEmpty()
                Text(
                    "${woke}外歩き ${record.outdoorMinutes ?: 0}分" + (record.sleepiness?.let { " · 眠気 $it" } ?: "") +
                        (record.phoneLastUse?.let { "\n昨夜のスマホ ${clock(it.atZone(ui.now.zone))} まで" } ?: ""),
                    color = palette.muted, fontSize = 13.sp
                )
            }
        }
    }
}

/** 今朝が達成にならなかった理由。昼の間だけ出す（夜は明日に向けた表示にする）。 */
private fun missedToday(ui: HomeUi): com.wakesteps.MissReason? =
    if (!ui.settings.enabled || !isDaytime(ui)) null
    else ui.today?.let { com.wakesteps.missReason(it, ui.now.zone) }

/** 達成にならなかった朝の記録と理由。 */
@Composable
private fun MissedCard(ui: HomeUi, reason: com.wakesteps.MissReason, palette: Palette) {
    val record = ui.today ?: return
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(com.wakesteps.Coach.missTitle(record), color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(com.wakesteps.Coach.missText(reason, record, ui.settings.outdoorMin, ui.now.zone), color = palette.muted, fontSize = 13.sp)
        }
    }
}

/** アラームの画面から出す操作。コードの照合や保存は呼び出し側が持つ。 */
class AlarmActions(
    val onSilence: () -> Unit,
    /** 読んだコードを渡す。玄関のコードなら true（このあと画面が閉じる）。 */
    val onCode: (format: Int, value: String) -> Boolean,
    val onFallback: () -> Unit,
    val onRest: () -> Unit,
    /** 本人がスキャナーを開いた。音量を下げるのは、このあとの60秒だけ。 */
    val onScannerOpened: () -> Unit = {}
)

private val AlarmText = Color(0xFFF3F1EA)
private val AlarmMuted = Color(0xFFC9CFDD)
private val AlarmFaint = Color(0xFFA9B1C4)

/** ② 鳴っている間（ロック画面の全画面表示とアプリ内で共通）。歩くと静かになり、玄関のコードを読むと終わる。読めないときだけ、続けて歩いて終わる。 */
@Composable
fun AlarmContent(session: WakeSession, late: Boolean, restLeft: Int, hasCode: Boolean, actions: AlarmActions) {
    val remaining = max(0, session.goal - session.steps)
    val strict = rememberMustWalk(session)
    var hint by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(
                listOf(Color(0xFF7A3A1C), Color(0xFF2A1A2E), Color(0xFF0E1220)),
                center = Offset(540f, 2400f), radius = 2200f
            )
        )
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(if (session.ringing) "起床アラーム" else "音は止まっています", color = AlarmMuted, fontSize = 15.sp)
            Text(clock(session.scheduledWake), color = AlarmText, fontSize = 44.sp)
            if (session.fallback) {
                Spacer(Modifier.height(8.dp))
                ProgressRing(session.steps / session.goal.toFloat(), Color(0xFFFF9F45), Color(0x1AFFFFFF), 220.dp, 16.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.semantics { contentDescription = "あと${remaining}分" }) {
                        Text("あと", color = AlarmMuted, fontSize = 16.sp)
                        Text("$remaining", color = AlarmText, fontSize = 72.sp, fontWeight = FontWeight.Bold, lineHeight = 72.sp)
                        Text("分", color = AlarmMuted, fontSize = 16.sp)
                    }
                }
                Text(when {
                    late -> com.wakesteps.Coach.LATE_TITLE
                    strict -> com.wakesteps.Coach.alarmFallbackHint(session.goal)
                    else -> com.wakesteps.Coach.ALARM_SCAN_TITLE
                }, color = AlarmText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (late || !strict) Text(
                    if (late) com.wakesteps.Coach.LATE_BODY else com.wakesteps.Coach.alarmFallbackHint(session.goal),
                    color = AlarmMuted, fontSize = 14.sp, textAlign = TextAlign.Center
                )
            } else {
                Text(when {
                    late -> com.wakesteps.Coach.LATE_TITLE
                    strict -> com.wakesteps.Coach.OVERDUE_TITLE
                    else -> com.wakesteps.Coach.ALARM_SCAN_TITLE
                }, color = AlarmText, fontSize = 20.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(
                    when {
                        late -> com.wakesteps.Coach.LATE_BODY
                        strict -> com.wakesteps.Coach.OVERDUE_HINT
                        else -> com.wakesteps.Coach.ALARM_SCAN_HINT
                    },
                    color = AlarmMuted, fontSize = 14.sp, textAlign = TextAlign.Center
                )
                // カメラは本人が押すまで開かない。鳴らし直し・音を止めたときは閉じた状態に戻る。
                var scanning by remember(session.rings, session.ringing) { androidx.compose.runtime.mutableStateOf(false) }
                if (scanning) {
                    ScannerPanel(
                        onCode = { format, value ->
                            hint = if (actions.onCode(format, value)) null else com.wakesteps.Coach.ALARM_WRONG_CODE
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Button(
                        onClick = { scanning = true; actions.onScannerOpened() },
                        modifier = Modifier.fillMaxWidth().height(64.dp)
                    ) { Text(com.wakesteps.Coach.GENTLE_SCAN_BUTTON, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                }
                hint?.let { Text(it, color = Color(0xFFFFD27A), fontSize = 14.sp, textAlign = TextAlign.Center) }
            }
            if (session.ringing) {
                OutlinedButton(onClick = actions.onSilence) {
                    Text(if (strict) com.wakesteps.Coach.SOFTEN else com.wakesteps.Coach.SILENCE, color = Color(0xFFE4E7EF))
                }
                Text(
                    if (strict) com.wakesteps.Coach.OVERDUE_NOTE
                    else "止めても、${if (session.fallback) "歩く" else "コードを読む"}まで${session.interval}分ごとにまた鳴ります",
                    color = AlarmFaint, fontSize = 12.sp, textAlign = TextAlign.Center
                )
            } else {
                Text("${session.interval}分ごとにまた鳴ります", color = AlarmFaint, fontSize = 12.sp)
            }
            if (!session.fallback) {
                TextButton(onClick = actions.onFallback) {
                    Text(com.wakesteps.Coach.ALARM_FALLBACK_BUTTON, color = AlarmMuted)
                }
            } else if (!hasCode) {
                Text(com.wakesteps.Coach.ALARM_NO_CODE, color = AlarmFaint, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
            HoldToRest(restLeft, actions.onRest)
        }
    }
}

/** 支度の時間を過ぎたか。画面を開いたまま30分をまたいでも切り替わる。 */
@Composable
private fun rememberMustWalk(session: WakeSession): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    var strict by remember(session.startedAt) { androidx.compose.runtime.mutableStateOf(com.wakesteps.mustWalk(context, session)) }
    LaunchedEffect(session.startedAt) {
        while (!strict) {
            kotlinx.coroutines.delay(5_000)
            strict = com.wakesteps.mustWalk(context, session)
        }
    }
    return strict
}

/** 今日は休む。10秒押し続けると進みが満ちて、休みになる。 */
@Composable
private fun HoldToRest(left: Int, onRest: () -> Unit) {
    if (left <= 0) {
        Text(com.wakesteps.Coach.REST_USED_UP, color = AlarmFaint, fontSize = 12.sp)
        return
    }
    var heldFrom by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var progress by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    LaunchedEffect(heldFrom) {
        if (heldFrom == 0L) {
            progress = 0f
            return@LaunchedEffect
        }
        while (true) {
            val held = android.os.SystemClock.elapsedRealtime() - heldFrom
            progress = com.wakesteps.RestRules.progress(held)
            if (held >= com.wakesteps.RestRules.HOLD_MS) {
                onRest()
                break
            }
            kotlinx.coroutines.delay(50)
        }
    }
    Box(
        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp))
            .border(1.dp, AlarmFaint, RoundedCornerShape(14.dp))
            .semantics { contentDescription = "${com.wakesteps.Coach.REST_BUTTON}。10秒押し続けます" }
            .holdGesture { heldFrom = it },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.fillMaxWidth(progress).height(48.dp).background(Color(0x33FFFFFF)))
        Text(com.wakesteps.Coach.REST_BUTTON, color = AlarmMuted, fontSize = 15.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
    Text(com.wakesteps.Coach.REST_HOLD, color = AlarmFaint, fontSize = 12.sp, textAlign = TextAlign.Center)
    Text(com.wakesteps.Coach.restLeft(left), color = AlarmFaint, fontSize = 12.sp)
}

/** 押している間だけ [onHold] に押し始めの時刻を渡し、離したら 0 を渡す。 */
private fun Modifier.holdGesture(onHold: (Long) -> Unit): Modifier =
    this.pointerInput(Unit) {
        detectTapGestures(onPress = {
            onHold(android.os.SystemClock.elapsedRealtime())
            try { awaitRelease() } finally { onHold(0L) }
        })
    }

@Composable
internal fun SleepinessCard(palette: Palette, onPick: (Int) -> Unit) {
    val tint = listOf(0xFFFFF4E3, 0xFFFFF0DB, 0xFFFCEBD8, 0xFFF3E6E6, 0xFFEAE4F0)
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("今の眠気は？", color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..5).forEach { level ->
                    Button(
                        onClick = { onPick(level) },
                        modifier = Modifier.weight(1f).height(60.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(tint[level - 1]), contentColor = palette.text),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
                    ) { Text("$level", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("すっきり", color = palette.muted, fontSize = 12.sp)
                Text("とても眠い", color = palette.muted, fontSize = 12.sp)
            }
        }
    }
}

/** ④ 外歩き達成。直後に一度だけ出す。 */
@Composable
fun CelebrateScreen(ui: HomeUi, onClose: () -> Unit) {
    val record = ui.today
    val comeback = ui.yesterday == com.wakesteps.DayStatus.FAILURE || ui.yesterday == com.wakesteps.DayStatus.PROTECTED
    val pop = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessLow)) }
    val fall = rememberInfiniteTransition(label = "confetti")
    val f by fall.animateFloat(0f, 1f, infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "f")
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0xFFFFD27A), Color(0xFFFF9F45), Color(0xFFF07A2A)), center = Offset(540f, 700f), radius = 1600f)
        )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val colors = listOf(Color.White, Color(0xFF2A1500), Color(0xFFFFE7C2), Color(0xFF6EA8FF), Color(0xFFE2470F))
            repeat(18) { i ->
                val p = (f + i / 18f) % 1f
                val x = size.width * ((i * 37 % 100) / 100f)
                drawLine(colors[i % colors.size], Offset(x, p * size.height), Offset(x + 10f, p * size.height + 22f),
                    strokeWidth = if (i % 3 == 0) 12f else 7f, cap = StrokeCap.Round)
            }
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))
            Text(if (comeback) "取り戻した！" else "光を浴びた！", color = Color(0xFF5A2A00), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Box(
                Modifier.padding(top = 24.dp).size(210.dp).scale(pop.value).clip(CircleShape).background(Color(0x47FFFFFF)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Flame(width = 56.dp, embers = false, dark = false)
                    Text("${ui.streak}", color = Color(0xFF2A1500), fontSize = 72.sp, fontWeight = FontWeight.Bold, lineHeight = 72.sp)
                    Text("日連続", color = Color(0xFF2A1500), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            Text("今日の目標達成", color = Color(0xFF2A1500), fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 24.dp))
            Text("体内時計がリセットされました。いい一日を。", color = Color(0xFF4A2200), fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val woke = record?.goalReachedAt?.atZone(ui.now.zone)?.let(::clock) ?: "—"
                CelebrateTile("起床", woke, Modifier.weight(1f))
                CelebrateTile("外歩き", "${record?.outdoorMinutes ?: 0}分", Modifier.weight(1f))
                CelebrateTile("眠気", record?.sleepiness?.toString() ?: "—", Modifier.weight(1f))
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onClose, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A1500), contentColor = Color(0xFFFFE7C2))
            ) { Text("いい一日を", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun CelebrateTile(label: String, value: String, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(Color(0x66FFFFFF)).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = Color(0xFF5A2A00), fontSize = 12.sp)
        Text(value, color = Color(0xFF2A1500), fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

/** ⑤ 失敗した朝。正午までのリカバリー散歩。 */
@Composable
fun RecoveryScreen(
    ui: HomeUi, outdoorMinutes: Int, onSleepiness: (Int) -> Unit, onSleepAnswer: (com.wakesteps.SleepAnswer) -> Unit = {}
) {
    val palette = RecoveryPalette
    val target = ui.phase?.target ?: ui.settings.outdoorMin
    val noon = ui.now.toLocalDate().atTime(com.wakesteps.RECOVERY_DEADLINE).atZone(ui.now.zone)
    val left = Duration.between(ui.now, noon).coerceAtLeast(Duration.ZERO)
    val canProtect = ui.streak > 0 && ui.protections > 0
    ScreenBox(palette) {
        Spacer(Modifier.height(24.dp))
        Text(if (canProtect) "まだ間に合う" else com.wakesteps.Coach.LATE_TITLE, color = palette.text,
            fontSize = if (canProtect) 36.sp else 28.sp, fontWeight = FontWeight.Bold)
        Text(
            if (canProtect) "正午までに外を${target}分歩けば、連続${ui.streak}日はつながります。"
            else "正午までに外を${target}分歩くと、体内時計が整います。",
            color = palette.muted, fontSize = 16.sp
        )
        Panel(palette, Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ProgressRing(outdoorMinutes / target.toFloat(), palette.accent, palette.track, 180.dp, 16.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$outdoorMinutes", color = palette.text, fontSize = 52.sp, fontWeight = FontWeight.Bold)
                        Text("/ ${target}分 外歩き", color = palette.muted, fontSize = 13.sp)
                    }
                }
                Text("正午まで ${left.toHours()}:%02d".format(left.toMinutes() % 60), color = palette.text, fontSize = 14.sp,
                    modifier = Modifier.clip(CircleShape).background(Color(0xFFF2F6FF)).padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        if (canProtect) {
            Panel(palette, Modifier.fillMaxWidth()) {
                Text("歩けば休み保護を1回使って連続を守ります。今月の残りは ${ui.protections} → ${ui.protections - 1} 回。",
                    color = palette.muted, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            }
        }
        // 眠気に答えたあと、同じ場所に眠った時刻を1問だけ聞く。
        if (ui.today != null && ui.today.sleepiness == null) SleepinessCard(palette, onSleepiness)
        else if (ui.today != null) ui.sleepQuestion?.let { SleepQuestionCard(it, palette, onSleepAnswer) }
        Text("日の当たる道を選ぶと、体内時計にもよく効きます", color = palette.muted, fontSize = 13.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/** ⑦ Muse の提案。アプリを開いた時に下から出す。 */
@Composable
fun ProposalContent(proposal: WaitingProposal, shortSleep: Boolean, onApprove: () -> Unit, onDecline: () -> Unit) {
    val name = when (proposal.key) {
        SettingRule.WEEKDAY.key -> "平日の起床"
        SettingRule.WEEKEND.key -> "休日の起床"
        SettingRule.SLEEP.key -> "布団にいる時間（分）"
        "wake_steps" -> "起床の歩数（廃止）"
        SettingRule.OUTDOOR.key -> "外歩き（分）"
        SettingRule.REALARM.key -> "再通知（分）"
        else -> proposal.key
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("提案 · 健康ルールの範囲内", color = NightPalette.muted, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(name, color = NightPalette.text, fontSize = 16.sp)
            Text(proposal.oldValue, color = Color(0xFFA9B1C4), fontSize = 24.sp,
                style = androidx.compose.ui.text.TextStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough))
            Text("→", color = NightPalette.accent, fontSize = 20.sp)
            Text(proposal.newValue, color = NightPalette.highlight, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        Text(proposal.reason, color = Color(0xFFC9CFDD), fontSize = 14.sp)
        // 起床を早める提案のそばに、睡眠の余裕についての一言を添える（止めはしない）。
        if (shortSleep && (proposal.key == SettingRule.WEEKDAY.key || proposal.key == SettingRule.WEEKEND.key) &&
            proposal.newValue < proposal.oldValue
        ) Text(com.wakesteps.Coach.SHORT_SLEEP_CAUTION, color = Color(0xFFFFD27A), fontSize = 13.sp)
        Text("いつでも元に戻せます", color = Color(0xFFA9B1C4), fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onDecline, modifier = Modifier.weight(1f).height(50.dp)) { Text("見送る", color = Color(0xFFC9CFDD)) }
            Button(onClick = onApprove, modifier = Modifier.weight(1.4f).height(50.dp), colors = accentButton(NightPalette)) {
                Text("試してみる", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun accentButton(palette: Palette) =
    ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)

private fun icon(path: String, stroke: Boolean = true): ImageVector = ImageVector.Builder(
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).addPath(
    PathParser().parsePathString(path).toNodes(),
    fill = if (stroke) null else androidx.compose.ui.graphics.SolidColor(Color.Black),
    stroke = if (stroke) androidx.compose.ui.graphics.SolidColor(Color.Black) else null,
    strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round
).build()

val SlidersIcon = icon("M4 7h10M18 7h2M4 17h4M12 17h8M14 7a2 2 0 1 0 4 0a2 2 0 1 0 -4 0M8 17a2 2 0 1 0 4 0a2 2 0 1 0 -4 0")
val CheckIcon = icon("M5 12.5l4.5 4.5L19 7.5")
val BackIcon = icon("M15 5l-7 7 7 7")
val HomeIcon = icon("M4 11l8-7 8 7M6 9.5V20h12V9.5M10 20v-5h4v5")
val DumbbellIcon = icon("M3 10v4M6.5 7v10M17.5 7v10M21 10v4M6.5 12h11")
val WalkIcon = icon("M12 3.5a1.5 1.5 0 1 0 0.01 0M10 21l2-6 3 3v3M12 15l-1-6 4 2 2 2M11 9l-3 2v3")
