package com.wakesteps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.Coach
import com.wakesteps.NightForecast
import com.wakesteps.SleepAnswer
import com.wakesteps.SleepQuestion
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** 終わりの声かけで、選べるようになるまでの時間。 */
const val STOP_WAIT_MS = 10_000L

private val NightGround = Color(0xFF171C2E)
private val FreeColor = Color(0xFFFF9F45)
private val PrepColor = Color(0xFFFFD27A)
private val SleepColor = Color(0xFF6EA8FF)

private fun time(instant: Instant) = clock(instant.atZone(ZoneId.systemDefault()).toLocalTime())

/** 文節で折り返し、行の長さをそろえる（文節の区切りは Android 13 以降）。1文字だけの行を作らないため。 */
internal val PhraseStyle = TextStyle(
    lineBreak = LineBreak(LineBreak.Strategy.Balanced, LineBreak.Strictness.Strict, LineBreak.WordBreak.Phrase),
    localeList = LocaleList("ja")
)

/** 中央に寄せ、小さい画面や大きな文字では切らずにスクロールする。 */
@Composable
private fun NightBox(content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(NightGround).safeDrawingPadding()) {
        val height = maxHeight
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            content = content
        )
    }
}

/** 決める画面。[now] は画面を出した時刻。つまみを動かすと、すべてがその場で変わる。 */
@Composable
fun NightAskScreen(
    now: Instant, wake: Instant, prep: Int, free: Int,
    onFree: (Int) -> Unit, onPlan: (Int) -> Unit, onSkip: () -> Unit
) {
    val result = NightForecast.forecast(now, wake, free, prep)
    NightBox {
        Text("起きるまで ${NightForecast.duration(result.untilWakeMin)}", color = NightPalette.muted, fontSize = 15.sp)
        // 読点で改行し、「どの／くらい」で割れないようにする。
        Text(Coach.NIGHT_ASK_QUESTION.replace("、", "、\n"), style = PhraseStyle, color = NightPalette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center)
        Text(NightForecast.duration(free.toLong()), color = NightPalette.highlight, fontSize = 36.sp, fontWeight = FontWeight.Bold)
        Slider(
            value = free.toFloat(),
            onValueChange = { onFree((it / NightForecast.STEP_MIN).roundToInt() * NightForecast.STEP_MIN) },
            valueRange = 0f..NightForecast.MAX_FREE_MIN.toFloat(),
            steps = NightForecast.MAX_FREE_MIN / NightForecast.STEP_MIN - 1,
            colors = SliderDefaults.colors(
                thumbColor = NightPalette.accent, activeTrackColor = NightPalette.accent,
                inactiveTrackColor = NightPalette.track, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent
            ),
            modifier = Modifier.semantics {
                contentDescription = "自由に過ごす時間"
                stateDescription = NightForecast.duration(free.toLong())
            }
        )
        // 3色の帯：自由時間・寝る準備と寝つき・睡眠。
        Row(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(NightPalette.track)) {
            listOf(free.toLong() to FreeColor, prep.toLong() to PrepColor, result.sleepMin to SleepColor)
                .forEach { (minutes, color) ->
                    if (minutes > 0) Box(Modifier.weight(minutes.toFloat()).height(14.dp).background(color))
                }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Legend(FreeColor, "自由時間")
            Legend(PrepColor, "寝る準備と寝つき")
            Legend(SleepColor, "睡眠")
        }
        Text("${time(result.stop)} にスマホを置いて、${time(result.asleep)} ごろ眠る", style = PhraseStyle, color = NightPalette.text,
            fontSize = 16.sp, textAlign = TextAlign.Center)
        Text("約 ${NightForecast.duration(result.sleepMin)} 眠れる", color = NightPalette.text, fontSize = 20.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Button(
            onClick = { onPlan(free) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = accentButton(NightPalette), shape = RoundedCornerShape(16.dp)
        ) { Text("${time(result.stop)} に終わりにする", fontWeight = FontWeight.Bold) }
        TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("今は決めない", color = NightPalette.muted)
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(label, color = NightPalette.muted, fontSize = 12.sp)
    }
}

/** 終わりの声かけ。時刻、睡眠時間、延長の回数は出さない。[waited] が10秒に届くまで、数字のない帯が進む。 */
@Composable
fun NightStopScreen(waited: Long, onQuit: () -> Unit, onExtend: () -> Unit) {
    val ready = waited >= STOP_WAIT_MS
    NightBox {
        Text(Coach.NIGHT_STOP_QUESTION, style = PhraseStyle, color = NightPalette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center)
        Text(Coach.NIGHT_STOP_NOTE, style = PhraseStyle, color = NightPalette.muted, fontSize = 14.sp,
            textAlign = TextAlign.Center)
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                .background(if (ready) Color.Transparent else NightPalette.track)
                .semantics { contentDescription = if (ready) "選べます" else "少し待つと選べます" }
        ) {
            if (!ready) Box(Modifier.fillMaxWidth(waited / STOP_WAIT_MS.toFloat()).height(4.dp).background(NightPalette.muted))
        }
        Button(
            onClick = onQuit, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = NightPalette.accent, contentColor = NightPalette.onAccent,
                disabledContainerColor = NightPalette.track, disabledContentColor = NightPalette.muted
            ),
            shape = RoundedCornerShape(16.dp)
        ) { Text(Coach.NIGHT_QUIT, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        OutlinedButton(
            onClick = onExtend, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            shape = RoundedCornerShape(16.dp)
        ) { Text(Coach.NIGHT_EXTEND, color = if (ready) NightPalette.text else NightPalette.muted, fontSize = 16.sp) }
    }
}

/** 「これから寝ます」のあと。画面を消すか離れるまで出したままにする。 */
@Composable
fun GoodnightScreen(onUndo: () -> Unit) {
    NightBox {
        Text(Coach.NIGHT_GOODNIGHT, color = NightPalette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(Coach.NIGHT_GOODNIGHT_AUTO, style = PhraseStyle, color = NightPalette.text, fontSize = 15.sp,
            textAlign = TextAlign.Center)
        Text(Coach.NIGHT_GOODNIGHT_AGAIN, style = PhraseStyle, color = NightPalette.muted, fontSize = 14.sp,
            textAlign = TextAlign.Center)
        TextButton(onClick = onUndo, modifier = Modifier.padding(top = 24.dp).heightIn(min = 48.dp)) {
            Text(Coach.NIGHT_UNDO, color = NightPalette.muted, fontSize = 14.sp)
        }
    }
}

/** 朝の1問：眠った時刻。答えは記録のためだけに使い、評価しない。 */
@Composable
internal fun SleepQuestionCard(question: SleepQuestion, palette: Palette, onAnswer: (SleepAnswer) -> Unit) {
    var editing by remember(question.date) { mutableStateOf(false) }
    var chosen by remember(question.date, question.initial) { mutableStateOf(question.initial) }
    val estimate = question.estimate
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (estimate != null) Coach.sleepEstimate(time(question.phoneDown), time(estimate))
                else Coach.sleepAsk(time(question.phoneDown)),
                style = PhraseStyle, color = palette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
            if (estimate != null && !editing) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { onAnswer(SleepAnswer.Yes) }, modifier = Modifier.weight(1f), colors = accentButton(palette)) {
                        Text(Coach.SLEPT_YES)
                    }
                    OutlinedButton(onClick = { editing = true }, modifier = Modifier.weight(1f)) {
                        Text(Coach.SLEPT_NO, color = palette.text)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    TextButton(
                        onClick = { chosen = question.step(chosen, -1) },
                        modifier = Modifier.semantics { contentDescription = "15分早く" }
                    ) { Text("−", color = palette.text, fontSize = 24.sp) }
                    Text(time(chosen), color = palette.highlight, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp))
                    TextButton(
                        onClick = { chosen = question.step(chosen, 1) },
                        modifier = Modifier.semantics { contentDescription = "15分遅く" }
                    ) { Text("＋", color = palette.text, fontSize = 24.sp) }
                }
                Button(
                    onClick = { onAnswer(SleepAnswer.At(chosen)) }, modifier = Modifier.fillMaxWidth(), colors = accentButton(palette)
                ) { Text(Coach.SLEEP_DECIDE) }
            }
            TextButton(onClick = { onAnswer(SleepAnswer.Unknown) }, modifier = Modifier.fillMaxWidth()) {
                Text(Coach.SLEEP_UNKNOWN, color = palette.muted)
            }
        }
    }
}
