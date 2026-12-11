package com.wakesteps.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.AlarmSettings
import com.wakesteps.MANUAL_EARLIEST
import com.wakesteps.MANUAL_LATEST
import com.wakesteps.withWeekendFollowing
import java.time.LocalTime

/** 初回起動の権限1件。[granted] で済みかどうかを表示する。 */
data class PermissionItem(val name: String, val why: String, val granted: Boolean)

/**
 * 初回起動。今の実際の起床時刻から始め、権限をまとめて許可してもらう。
 * 睡眠学では、理想の時刻を押し付けず、今の時刻から週15分ずつ動かすのが基本。
 */
@Composable
fun OnboardingScreen(
    initial: AlarmSettings,
    permissions: List<PermissionItem>,
    message: String,
    onStart: (AlarmSettings) -> Unit
) {
    val palette = DayPalette
    var step by rememberSaveable { mutableStateOf(0) }
    var weekday by rememberSaveable { mutableStateOf(initial.time.toSecondOfDay()) }
    var weekend by rememberSaveable { mutableStateOf(initial.weekendTime.toSecondOfDay()) }
    var note by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    fun settings() = initial.copy(
        enabled = true,
        time = LocalTime.ofSecondOfDay(weekday.toLong()),
        weekendTime = LocalTime.ofSecondOfDay(weekend.toLong())
    ).withWeekendFollowing()
    fun pick(current: Int, apply: (LocalTime) -> Unit) {
        val time = LocalTime.ofSecondOfDay(current.toLong())
        TimePickerDialog(context, { _, h, m -> apply(LocalTime.of(h, m)) }, time.hour, time.minute, true).show()
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(4) { i ->
                    Box(Modifier.weight(1f).height(6.dp).clip(CircleShape)
                        .background(if (i <= step) palette.accent else palette.track))
                }
            }
            when (step) {
                0 -> {
                    Spacer(Modifier.height(24.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Flame(width = 110.dp, dark = false) }
                    Text("WakeSteps へようこそ", color = palette.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Bullet("毎朝同じ時刻に起きて、体内時計をそろえる", palette)
                    Bullet("起きたら外を歩いて、朝の光を浴びる", palette)
                    Bullet("続けるほど炎が育つ。休んでも取り返せる", palette)
                    Spacer(Modifier.weight(1f))
                    Primary("はじめる", palette) { step = 1 }
                }
                1 -> {
                    Question("普段、平日は何時に起きていますか？", "理想ではなく、今の実際の時刻を選んでください。そこから少しずつ整えていきます。", palette)
                    BigTime(LocalTime.ofSecondOfDay(weekday.toLong()), palette) {
                        pick(weekday) { picked ->
                            val clamped = picked.coerceIn(MANUAL_EARLIEST, MANUAL_LATEST)
                            note = if (clamped != picked) "起床時刻は4:00〜11:00の間で選べます。" else ""
                            weekday = clamped.toSecondOfDay()
                        }
                    }
                    if (note.isNotEmpty()) Text(note, color = palette.highlight, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Primary("次へ", palette) {
                        weekend = settings().weekendTime.toSecondOfDay()
                        note = ""
                        step = 2
                    }
                }
                2 -> {
                    Question("休日は何時に起きますか？", "平日との差が大きいと、月曜の朝が時差ボケのようにつらくなります。差は60分までにしています。", palette)
                    BigTime(LocalTime.ofSecondOfDay(weekend.toLong()), palette) {
                        pick(weekend) { picked ->
                            val follow = settings().copy(weekendTime = picked).withWeekendFollowing().weekendTime
                            note = if (follow != picked) "まずは ${clock(follow)} から始めて、少しずつ近づけましょう。" else ""
                            weekend = follow.toSecondOfDay()
                        }
                    }
                    if (note.isNotEmpty()) Text(note, color = palette.highlight, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Primary("次へ", palette) { step = 3 }
                    TextButton(onClick = { step = 1 }) { Text("戻る", color = palette.muted) }
                }
                else -> {
                    Question("最後に、アラームに必要な許可を", "歩数で起床を判定し、ロック中でも確実に鳴らすために使います。", palette)
                    Panel(palette, Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            permissions.forEach { item ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(
                                        Modifier.size(28.dp).clip(CircleShape)
                                            .background(if (item.granted) palette.accent else palette.track),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (item.granted) Icon(CheckIcon, contentDescription = "許可済み", tint = palette.onAccent, modifier = Modifier.size(18.dp))
                                    }
                                    Column {
                                        Text(item.name, color = palette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        Text(item.why, color = palette.muted, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                    if (message.isNotEmpty()) Text(message, color = palette.highlight, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Primary(if (permissions.all { it.granted }) "アラームをオンにして始める" else "まとめて許可して始める", palette) {
                        onStart(settings())
                    }
                    TextButton(onClick = { step = 2 }) { Text("戻る", color = palette.muted) }
                }
            }
        }
    }
}

@Composable
private fun Bullet(text: String, palette: Palette) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(palette.accent))
        Text(text, color = palette.text, fontSize = 16.sp)
    }
}

@Composable
private fun Question(title: String, body: String, palette: Palette) {
    Spacer(Modifier.height(16.dp))
    Text(title, color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text(body, color = palette.muted, fontSize = 14.sp)
}

@Composable
private fun BigTime(time: LocalTime, palette: Palette, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color.White).clickable(onClick = onClick)
            .padding(vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(clock(time), color = palette.text, fontSize = 72.sp, fontWeight = FontWeight.Bold)
            Text("タップして変更", color = palette.muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Primary(label: String, palette: Palette, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        shape = RoundedCornerShape(18.dp), colors = accentButton(palette)
    ) { Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
}
