package com.wakesteps.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.ActivityRules
import com.wakesteps.ActivityTrend
import com.wakesteps.ActivityWeek
import com.wakesteps.DayActivity
import com.wakesteps.GymRules
import com.wakesteps.GymSession
import com.wakesteps.PlanDay
import com.wakesteps.WeekMode
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("ホーム", HomeIcon),
    EXERCISE("運動", DumbbellIcon),
    SETTINGS("設定", SlidersIcon)
}

/** 画面下のボトムナビゲーション。アイコンと項目名を必ず両方出す。 */
@Composable
fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val palette = LocalPalette.current
    NavigationBar(containerColor = if (palette.dark) Color(0xFF171C2E) else Color.White) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.label, fontSize = 12.sp) },
                alwaysShowLabel = true,
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = palette.onAccent, selectedTextColor = palette.highlight,
                    indicatorColor = palette.accent,
                    unselectedIconColor = palette.muted, unselectedTextColor = palette.muted
                )
            )
        }
    }
}

class ExerciseActions(
    val onStart: () -> Unit,
    val onFinish: () -> Unit,
    val onFinishAt: (Instant) -> Boolean,
    val onMode: (WeekMode) -> Unit,
    val onPlan: (DayOfWeek, PlanDay) -> Unit,
    val onChangeEnd: (GymSession, Instant) -> Boolean,
    val onDelete: (GymSession) -> Unit
)

/** 運動タブ。いつもは今週の量と見通しを、ジム中は経過時間を主役にする。 */
@Composable
fun ExerciseScreen(ui: ExerciseUi?, actions: ExerciseActions) {
    val palette = LocalPalette.current
    var showRecords by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(palette.background)) {
        if (ui == null) return@Box
        if (showRecords) {
            RecordsScreen(ui.sessions, actions, onBack = { showRecords = false })
            return@Box
        }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Header(ui.week, actions.onMode)
                if (ui.running != null) RunningCard(ui.running, ui.week, actions)
                WeekCard(ui.week, ui.stepsAvailable, compact = ui.running != null)
                WeekStrip(ui.week, actions.onPlan)
                if (ui.running == null) {
                    TrendCard(ui.trend)
                    Text("記録を見る・直す ›", color = palette.highlight, fontSize = 14.sp,
                        modifier = Modifier.clickable { showRecords = true }.padding(vertical = 6.dp))
                }
            }
            if (ui.running == null) {
                Button(
                    onClick = actions.onStart,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 52.dp),
                    colors = accentButton(palette), shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(DumbbellIcon, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("ジム開始", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun Header(week: ActivityWeek, onMode: (WeekMode) -> Unit) {
    val palette = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("運動", color = palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Box {
            Text(
                "今週：${week.mode.label} ▾", color = palette.highlight, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(palette.card)
                    .clickable { open = true }.padding(horizontal = 12.dp, vertical = 6.dp)
            )
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                WeekMode.entries.forEach { mode ->
                    val range = mode.range(ActivityRules.WEEKLY_TARGET)
                    DropdownMenuItem(
                        text = { Text("${mode.label}　${range.first}〜${range.last}分") },
                        onClick = { open = false; onMode(mode) }
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekCard(week: ActivityWeek, stepsAvailable: Boolean, compact: Boolean) {
    val palette = LocalPalette.current
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${week.total}", color = palette.text, fontSize = if (compact) 24.sp else 36.sp, fontWeight = FontWeight.Bold)
                Text("分 ／ 幅 ${week.range.first}〜${week.range.last}分", color = palette.muted, fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
            RangeBar(week.total, week.range)
            Text("ジム ${week.gymMin}分 · 散歩 ${week.walkMin}分 · ${ActivityRules.progressLine(week)}",
                color = palette.muted, fontSize = 13.sp)
            if (!stepsAvailable) {
                Text("散歩の分は、Health Connect の歩数から数えます。", color = palette.muted, fontSize = 12.sp)
            }
        }
    }
}

/** 0 から幅の上の端までの帯。幅の部分を薄く、今週の量を濃く塗る。 */
@Composable
private fun RangeBar(total: Int, range: IntRange) {
    val palette = LocalPalette.current
    val max = range.last.coerceAtLeast(1).toFloat()
    Box(Modifier.fillMaxWidth().height(10.dp).drawBehind {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(palette.track, cornerRadius = r)
        val lowX = size.width * (range.first / max)
        drawRoundRect(palette.accent.copy(alpha = 0.3f), topLeft = androidx.compose.ui.geometry.Offset(lowX, 0f),
            size = androidx.compose.ui.geometry.Size(size.width - lowX, size.height), cornerRadius = r)
        val filled = size.width * (total / max).coerceIn(0f, 1f)
        if (filled > 0f) drawRoundRect(palette.accent, size = androidx.compose.ui.geometry.Size(filled, size.height), cornerRadius = r)
    })
}

/** 月〜日。ジムの日はダンベル、歩いた日は歩く人。予定は破線、予備日は点線の枠。タップで予定を切り替える。 */
@Composable
private fun WeekStrip(week: ActivityWeek, onPlan: (DayOfWeek, PlanDay) -> Unit) {
    val palette = LocalPalette.current
    val today = LocalDate.now()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DayOfWeek.entries.forEach { dow ->
                val date = week.monday.plusDays((dow.value - 1).toLong())
                val day = week.days.firstOrNull { it.date == date }
                val plan = week.plan[dow] ?: PlanDay.OFF
                DayCell(date, day, plan, date == today, date > today, Modifier.weight(1f)) { onPlan(dow, plan.next()) }
            }
        }
        Text("曜日をタップすると、ジムの予定（行く・予備日・休み）を切り替えられます。", color = palette.muted, fontSize = 11.sp)
    }
}

@Composable
private fun DayCell(date: LocalDate, day: DayActivity?, plan: PlanDay, isToday: Boolean, future: Boolean, modifier: Modifier, onTap: () -> Unit) {
    val palette = LocalPalette.current
    val icon: ImageVector? = when {
        day?.gym == true -> DumbbellIcon
        plan != PlanDay.OFF && (future || isToday) -> DumbbellIcon
        (day?.walkMin ?: 0) > 0 -> WalkIcon
        else -> null
    }
    val tint = when {
        day?.gym == true -> palette.highlight
        else -> palette.muted
    }
    val dash = when (plan) {
        PlanDay.GO -> floatArrayOf(10f, 6f)
        PlanDay.RESERVE -> floatArrayOf(3f, 5f)
        PlanDay.OFF -> null
    }
    Column(modifier.clickable(onClick = onTap), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(dayLabel(date), color = if (isToday) palette.text else palette.muted, fontSize = 12.sp,
            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal)
        Box(Modifier.size(38.dp).drawBehind {
            if (dash != null && day?.gym != true) drawRoundRect(
                palette.muted, cornerRadius = CornerRadius(8.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(dash))
            )
        }, contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            else Text("·", color = palette.muted, fontSize = 16.sp)
        }
        val caption = when {
            day != null && day.total > 0 -> "${day.total}"
            plan == PlanDay.GO && (future || isToday) -> "予定"
            plan == PlanDay.RESERVE && (future || isToday) -> "予備"
            else -> " "
        }
        Text(caption, color = palette.muted, fontSize = 11.sp)
    }
}

@Composable
private fun TrendCard(trend: ActivityTrend) {
    val palette = LocalPalette.current
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (trend.weeks.isEmpty()) {
                Text("4週の流れ", color = palette.muted, fontSize = 13.sp)
                Text("週がたまると、ここに流れが出ます。睡眠への効果は、数週間の平均で決まります。", color = palette.muted, fontSize = 12.sp)
                return@Column
            }
            Text("${trend.weeks.size}週の平均 ${trend.average}分", color = palette.muted, fontSize = 13.sp)
            val max = (trend.weeks + ActivityRules.WEEKLY_TARGET).max().coerceAtLeast(1).toFloat()
            Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                trend.weeks.forEach { total ->
                    Box(Modifier.weight(1f).fillMaxHeight((total / max).coerceAtLeast(0.04f))
                        .clip(RoundedCornerShape(4.dp)).background(palette.accent.copy(alpha = 0.7f)))
                }
            }
            trend.sleepiness?.let { (active, quiet) ->
                Text("よく動いた週の朝の眠気は %.1f（そうでない週は %.1f）".format(active, quiet), color = palette.muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun RunningCard(start: Instant, week: ActivityWeek, actions: ExerciseActions) {
    val palette = LocalPalette.current
    val zone = ZoneId.systemDefault()
    val context = LocalContext.current
    var now by remember { mutableStateOf(Instant.now()) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(start) {
        while (true) {
            now = Instant.now()
            delay(30_000)
        }
    }
    val todayGym = week.days.firstOrNull { it.date == LocalDate.now() }?.gym == true
    val count = week.gymDays + if (todayGym) 0 else 1
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${clock(start.atZone(zone).toLocalTime())} から", color = palette.muted, fontSize = 14.sp)
            Text(elapsed(Duration.between(start, now)), color = palette.text, fontSize = 48.sp, fontWeight = FontWeight.Bold)
            Text("今週 ${count}回目のジム", color = palette.muted, fontSize = 13.sp)
            Button(
                onClick = actions.onFinish, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = accentButton(palette), shape = RoundedCornerShape(16.dp)
            ) { Text("終了", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            Text("もう終わっていた時刻を入れる", color = palette.highlight, fontSize = 14.sp, modifier = Modifier.clickable {
                val current = LocalTime.now(zone)
                TimePickerDialog(context, { _, h, m ->
                    val end = start.atZone(zone).toLocalDate().atTime(h, m).atZone(zone).toInstant()
                    error = if (actions.onFinishAt(end)) "" else "開始より後で、今より前の時刻を選んでね。"
                }, current.hour, current.minute, true).show()
            }.padding(6.dp))
            if (error.isNotEmpty()) Text(error, color = palette.highlight, fontSize = 13.sp)
        }
    }
}

/** 記録を見る・直す。20分未満は「短い記録」として回数に数えない。 */
@Composable
private fun RecordsScreen(sessions: List<GymSession>, actions: ExerciseActions, onBack: () -> Unit) {
    val palette = LocalPalette.current
    val zone = ZoneId.systemDefault()
    val context = LocalContext.current
    var selected by remember { mutableStateOf<GymSession?>(null) }
    var confirmDelete by remember { mutableStateOf<GymSession?>(null) }
    var error by remember { mutableStateOf("") }
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onBack) { Icon(BackIcon, contentDescription = "戻る", tint = palette.muted) }
            Text("ジムの記録", color = palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        if (error.isNotEmpty()) Text(error, color = palette.highlight, fontSize = 13.sp)
        if (sessions.isEmpty()) Text("まだ記録はありません。", color = palette.muted, fontSize = 14.sp)
        sessions.sortedByDescending { it.start }.forEach { session ->
            val s = session.start.atZone(zone)
            val e = session.end.atZone(zone)
            Panel(palette, Modifier.fillMaxWidth().clickable { selected = session }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${s.monthValue}/${s.dayOfMonth}（${dayLabel(s.toLocalDate())}）", color = palette.text, fontSize = 15.sp)
                        Text("${clock(s.toLocalTime())}〜${clock(e.toLocalTime())}", color = palette.muted, fontSize = 13.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${session.minutes}分", color = palette.text, fontSize = 15.sp)
                        val badge = when {
                            session.estimated -> "推定"
                            session.minutes < GymRules.MIN_SESSION_MIN -> "短い記録"
                            else -> null
                        }
                        if (badge != null) Text(badge, color = palette.highlight, fontSize = 12.sp)
                    }
                }
            }
        }
        Text("20分未満の記録は、ジムの回数に数えません。", color = palette.muted, fontSize = 12.sp, textAlign = TextAlign.Start)
    }
    selected?.let { session ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("この記録を直す") },
            text = { Text(if (session.estimated) "終了時刻は推定です。実際の時刻に直せます。" else "終了時刻を直すか、記録を消せます。") },
            confirmButton = {
                TextButton(onClick = {
                    selected = null
                    val end = session.end.atZone(zone)
                    TimePickerDialog(context, { _, h, m ->
                        val changed = session.start.atZone(zone).toLocalDate().atTime(h, m).atZone(zone).toInstant()
                        error = if (actions.onChangeEnd(session, changed)) "" else "開始より後で、今より前の時刻を選んでね。"
                    }, end.hour, end.minute, true).show()
                }) { Text("終了時刻を直す") }
            },
            dismissButton = {
                TextButton(onClick = { selected = null; confirmDelete = session }) { Text("消す") }
            }
        )
    }
    confirmDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("この記録を消しますか？") },
            text = { Text("消した記録は元に戻せません。") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; actions.onDelete(session) }) { Text("消す") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("やめる") } }
        )
    }
}

private fun elapsed(d: Duration): String {
    val minutes = d.toMinutes().coerceAtLeast(0)
    return "%d:%02d".format(minutes / 60, minutes % 60)
}
