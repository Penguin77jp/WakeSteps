package com.wakesteps.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.DayStatus
import kotlin.math.PI
import kotlin.math.sin

/** 朝・昼は明るく、夜は暗く。同じ部品を2つの色で描く。 */
data class Palette(
    val background: Brush,
    val text: Color,
    val muted: Color,
    val card: Color,
    val cardBorder: Color,
    val accent: Color,
    val onAccent: Color,
    val highlight: Color,
    val protect: Color,
    val track: Color,
    val dark: Boolean
)

val NightPalette = Palette(
    background = Brush.radialGradient(
        listOf(Color(0xFF3A1E2A), Color(0xFF1A1830), Color(0xFF0E1220)),
        center = Offset(540f, 560f), radius = 1500f
    ),
    text = Color(0xFFF3F1EA), muted = Color(0xFFB8BFD0), card = Color(0xB8171C2E),
    cardBorder = Color(0xFF2A3149), accent = Color(0xFFFF9F45), onAccent = Color(0xFF2A1500),
    highlight = Color(0xFFFFD27A), protect = Color(0xFF6EA8FF), track = Color(0x24FFFFFF), dark = true
)

val DayPalette = Palette(
    background = Brush.verticalGradient(listOf(Color(0xFFFFE2B8), Color(0xFFFFF4E4), Color(0xFFFFFDF8))),
    text = Color(0xFF2B2118), muted = Color(0xFF6B5A49), card = Color.White,
    cardBorder = Color(0xFFF0DCC4), accent = Color(0xFFFF9F45), onAccent = Color(0xFF2A1500),
    highlight = Color(0xFFB4530A), protect = Color(0xFF2F5BB7), track = Color(0x26B45A14), dark = false
)

val RecoveryPalette = Palette(
    background = Brush.verticalGradient(listOf(Color(0xFFDCE8FF), Color(0xFFF2F6FF), Color(0xFFFBFCFF))),
    text = Color(0xFF1C2233), muted = Color(0xFF4F5A73), card = Color.White,
    cardBorder = Color(0xFFDDE5F5), accent = Color(0xFF2F5BB7), onAccent = Color.White,
    highlight = Color(0xFF2F5BB7), protect = Color(0xFF2F5BB7), track = Color(0xFFE6ECF8), dark = false
)

/** 3層のしずく形を違う速さで揺らし、火の粉を舞い上げる炎。 */
@Composable
fun Flame(modifier: Modifier = Modifier, width: Dp = 120.dp, embers: Boolean = true, dark: Boolean = true) {
    val t = rememberInfiniteTransition(label = "flame")
    val slow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1900, easing = LinearEasing)), label = "slow")
    val mid by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "mid")
    val fast by t.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "fast")
    val breathe by t.animateFloat(1f, 1.06f, infiniteRepeatable(tween(1500), RepeatMode.Reverse), label = "breathe")
    val rise by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "rise")
    val outer = if (dark) listOf(Color(0xFFE8261A), Color(0xFFFF7A2F)) else listOf(Color(0xFFD9330F), Color(0xFFFF6A2A))
    val middle = if (dark) listOf(Color(0xFFFF8A1F), Color(0xFFFFC43D)) else listOf(Color(0xFFFF8A1F), Color(0xFFFFB938))
    val core = listOf(Color(0xFFFFE48A), Color(0xFFFFFBE8))
    Canvas(modifier.size(width, width * 4 / 3)) {
        val u = size.width / 120f
        withTransform({ scale(breathe, breathe, Offset(size.width / 2, size.height)) }) {
            if (embers) drawEmbers(rise, u)
            drawLayer(u, 6f, 96f, 150f, outer, slow, 1f)
            drawLayer(u, 52f, 64f, 104f, middle, mid, -1f)
            drawLayer(u, 92f, 36f, 60f, core, fast, 0.6f)
        }
    }
}

private fun DrawScope.drawLayer(u: Float, top: Float, w: Float, h: Float, colors: List<Color>, phase: Float, sway: Float) {
    val wave = sin(phase * 2 * PI).toFloat()
    val arcY = top + h * 0.68f
    val bottom = arcY + w / 2
    val path = Path().apply {
        moveTo(60f * u, top * u)
        cubicTo((60 + w * 0.2f) * u, (top + h * 0.25f) * u, (60 + w / 2) * u, (top + h * 0.45f) * u, (60 + w / 2) * u, arcY * u)
        arcTo(Rect(Offset((60 - w / 2) * u, (arcY - w / 2) * u), Size(w * u, w * u)), 0f, 180f, false)
        cubicTo((60 - w / 2) * u, (top + h * 0.45f) * u, (60 - w * 0.2f) * u, (top + h * 0.25f) * u, 60f * u, top * u)
        close()
    }
    val pivot = Offset(60f * u, bottom * u)
    withTransform({
        scale(1f - 0.03f * wave, 1f + 0.05f * wave, pivot)
        rotate(3f * sway * wave, pivot)
    }) {
        drawPath(path, Brush.verticalGradient(colors.reversed(), startY = top * u, endY = bottom * u))
    }
}

private fun DrawScope.drawEmbers(rise: Float, u: Float) {
    val seeds = listOf(44f to -18f, 60f to 6f, 74f to 20f, 52f to -6f, 68f to -14f, 38f to 10f, 80f to -4f)
    seeds.forEachIndexed { i, (x, dx) ->
        val p = (rise + i / seeds.size.toFloat()) % 1f
        val alpha = if (p < 0.15f) p / 0.15f else 1f - (p - 0.15f) / 0.85f
        val center = Offset((x + dx * p) * u, (120f - 140f * p) * u)
        drawCircle(Color(0xFFFF9F45).copy(alpha = alpha * 0.4f), radius = (5f - 3f * p) * u * 1.8f, center = center)
        drawCircle(Color(0xFFFFD27A).copy(alpha = alpha), radius = (3f - 2f * p) * u, center = center)
    }
}

/** 進捗リング。中に数字などを置く。 */
@Composable
fun ProgressRing(
    progress: Float,
    color: Color,
    track: Color,
    size: Dp,
    stroke: Dp,
    content: @Composable BoxScope.() -> Unit
) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val s = stroke.toPx()
            val arc = Size(this.size.width - s, this.size.height - s)
            val topLeft = Offset(s / 2, s / 2)
            drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(s))
            drawArc(color, -90f, 360f * progress.coerceIn(0f, 1f), false, topLeft, arc, style = Stroke(s, cap = StrokeCap.Round))
        }
        content()
    }
}

@Composable
fun Panel(palette: Palette, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(22.dp)).background(palette.card)
            .border(1.dp, palette.cardBorder, RoundedCornerShape(22.dp))
    ) { content() }
}

/** 直近7日の○●。成功は塗り、保護は盾の色の輪、失敗はくすんだ輪、未来・判定前は点線。 */
@Composable
fun WeekRow(week: List<Pair<String, DayStatus>>, palette: Palette) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        week.forEach { (label, status) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label, color = palette.muted, fontSize = 12.sp)
                DayDot(status, palette)
            }
        }
    }
}

@Composable
private fun DayDot(status: DayStatus, palette: Palette) {
    Canvas(Modifier.size(34.dp)) {
        val r = size.minDimension / 2
        when (status) {
            DayStatus.SUCCESS -> {
                if (palette.dark) drawCircle(palette.accent.copy(alpha = 0.35f), r * 1.15f)
                drawCircle(palette.accent, r)
                val check = Path().apply {
                    moveTo(r * 0.55f, r * 1.05f); lineTo(r * 0.88f, r * 1.38f); lineTo(r * 1.45f, r * 0.68f)
                }
                drawPath(check, palette.onAccent, style = Stroke(r * 0.18f, cap = StrokeCap.Round))
            }
            DayStatus.PROTECTED -> {
                drawCircle(palette.protect, r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
                val shield = Path().apply {
                    moveTo(r, r * 0.55f); lineTo(r * 1.4f, r * 0.72f); lineTo(r * 1.4f, r * 1.0f)
                    quadraticTo(r * 1.4f, r * 1.35f, r, r * 1.5f); quadraticTo(r * 0.6f, r * 1.35f, r * 0.6f, r * 1.0f)
                    lineTo(r * 0.6f, r * 0.72f); close()
                }
                drawPath(shield, palette.protect, style = Stroke(1.6.dp.toPx()))
            }
            DayStatus.FAILURE -> drawCircle(palette.track, r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
            DayStatus.REST -> drawLine(palette.muted, Offset(r * 0.6f, r), Offset(r * 1.4f, r), 2.dp.toPx(), StrokeCap.Round)
            DayStatus.FUTURE -> drawCircle(
                palette.accent.copy(alpha = 0.5f), r - 1.dp.toPx(),
                style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            )
        }
    }
}

@Composable
fun StatTile(value: String, label: String, palette: Palette, modifier: Modifier = Modifier) {
    Panel(palette, modifier) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1行に収まらない大きな文字設定では、折り返さずに縮める。
            // 文字の種類や縮み方で3枚の高さが変わらないように、行の高さは固定する。
            val density = LocalDensity.current
            fun line(height: TextUnit) =
                Modifier.height(with(density) { height.toDp() }).wrapContentHeight(Alignment.CenterVertically)
            Text(value, modifier = line(32.sp), color = palette.highlight, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 22.sp))
            Text(label, modifier = line(18.sp), color = palette.muted, maxLines = 1, softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 11.sp, stepSize = 0.25.sp))
        }
    }
}

/** 次の節目までを区切りで見せるバー。 */
@Composable
fun MilestoneBar(filled: Int, total: Int, palette: Palette, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(total) { i ->
            Box(
                Modifier.weight(1f).size(height = 8.dp, width = 1.dp).clip(CircleShape)
                    .background(if (i < filled) palette.accent else palette.track)
            )
        }
    }
}
