package com.wakesteps.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.AlarmSettings
import com.wakesteps.AppUpdates
import com.wakesteps.BuildConfig
import com.wakesteps.PhoneUsage
import com.wakesteps.Proposal
import com.wakesteps.ProposalStatus
import com.wakesteps.SettingRule
import com.wakesteps.withWeekendFollowing
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 設定画面の外から渡す操作。権限の確認や保存は Activity 側が持つ。 */
class SettingsActions(
    val onBack: () -> Unit,
    val onSave: (AlarmSettings) -> Unit,
    val onPickSound: () -> Unit,
    val onRevert: (String) -> Unit,
    val onFixPermissions: () -> Unit,
    val onOverlay: () -> Unit,
    val onCamera: () -> Unit,
    val onTestUrl: (String) -> Unit,
    val onUsageAccess: () -> Unit,
    val onCheckUpdate: () -> Unit,
    val onTheme: (ThemeMode) -> Unit
)

/** ⑥ 設定と履歴。AI が動かせる範囲も一緒に見せる。 */
@Composable
fun SettingsScreen(
    ui: HomeUi,
    soundTitle: String,
    soundUri: String?,
    missingPermissions: List<String>,
    optionalPermissions: List<PermissionItem>,
    message: String,
    sheetUrl: String,
    syncStatus: String,
    usageAllowed: Boolean,
    theme: ThemeMode,
    music: MusicSyncModel,
    actions: SettingsActions
) {
    val palette = LocalPalette.current
    var draft by remember(ui.settings, soundUri) { mutableStateOf(ui.settings.copy(soundUri = soundUri)) }
    val context = LocalContext.current
    fun pickTime(current: LocalTime, apply: (LocalTime) -> Unit) {
        TimePickerDialog(context, { _, h, m -> apply(LocalTime.of(h, m)) }, current.hour, current.minute, true).show()
    }
    MusicSyncDialog(music, palette)
    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (AppUpdates.enabled) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("WakeSteps ${BuildConfig.VERSION_NAME}", color = palette.muted, fontSize = 13.sp)
                    TextButton(onClick = actions.onCheckUpdate) { Text("更新を確認", color = palette.highlight) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconButton(
                    onClick = actions.onBack,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(palette.card).border(1.dp, palette.cardBorder, CircleShape)
                ) { Icon(BackIcon, contentDescription = "戻る", tint = palette.muted) }
                Text("設定と履歴", color = palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }

            if (missingPermissions.isNotEmpty()) {
                Panel(palette, Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("アラームに必要な許可", color = palette.highlight, fontWeight = FontWeight.Bold)
                        missingPermissions.forEach { Text("・$it", color = palette.muted, fontSize = 13.sp) }
                        Button(onClick = actions.onFixPermissions, colors = accentButton(palette)) { Text("許可する") }
                    }
                }
            }

            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("起床アラーム", color = palette.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(
                            checked = draft.enabled, onCheckedChange = { draft = draft.copy(enabled = it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = palette.accent, checkedThumbColor = palette.onAccent)
                        )
                    }
                    Divider(palette)
                    SettingRow("平日の起床", clock(draft.time), "±15分 / 週", palette) {
                        pickTime(draft.time) { draft = draft.copy(time = it).withWeekendFollowing() }
                    }
                    Divider(palette)
                    SettingRow("休日の起床", clock(draft.weekendTime), "平日±60分以内", palette) {
                        pickTime(draft.weekendTime) { draft = draft.copy(weekendTime = it).withWeekendFollowing() }
                    }
                    Divider(palette)
                    Stepper("布団にいる時間", "%d時間%s".format(draft.sleepWindow / 60, if (draft.sleepWindow % 60 == 0) "" else "${draft.sleepWindow % 60}分"),
                        "7.5〜9時間", palette, { draft = draft.copy(sleepWindow = (draft.sleepWindow - 15).coerceAtLeast(450)) },
                        { draft = draft.copy(sleepWindow = (draft.sleepWindow + 15).coerceAtMost(540)) })
                    Divider(palette)
                    Stepper("起床の歩数", "${draft.goal}歩", "20〜100歩", palette,
                        { draft = draft.copy(goal = (draft.goal - 10).coerceAtLeast(20)) },
                        { draft = draft.copy(goal = (draft.goal + 10).coerceAtMost(100)) })
                    Divider(palette)
                    Stepper("外歩き", "${draft.outdoorMin}分", "5〜30分", palette,
                        { draft = draft.copy(outdoorMin = (draft.outdoorMin - 1).coerceAtLeast(5)) },
                        { draft = draft.copy(outdoorMin = (draft.outdoorMin + 1).coerceAtMost(30)) })
                    Divider(palette)
                    Stepper("再通知", "${draft.interval}分", "2〜10分", palette,
                        { draft = draft.copy(interval = (draft.interval - 1).coerceAtLeast(2)) },
                        { draft = draft.copy(interval = (draft.interval + 1).coerceAtMost(10)) })
                    Divider(palette)
                    SettingRow("アラーム音", soundTitle, null, palette, actions.onPickSound)
                }
            }
            Button(
                onClick = { actions.onSave(draft) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = draft != ui.settings || missingPermissions.isNotEmpty(), colors = accentButton(palette),
                shape = RoundedCornerShape(16.dp)
            ) { Text("保存する", fontWeight = FontWeight.Bold) }
            if (message.isNotEmpty()) Text(message, color = palette.highlight, fontSize = 13.sp)

            Text("音楽", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            MusicCard(music.info, palette, music::open)

            Text("任意の許可", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    optionalPermissions.forEachIndexed { index, item ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, color = palette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(item.why, color = palette.muted, fontSize = 12.sp)
                            }
                            if (item.granted) Text("許可済み", color = palette.highlight, fontSize = 13.sp)
                            else TextButton(onClick = if (index == 0) actions.onOverlay else actions.onCamera) {
                                Text("許可する", color = palette.highlight)
                            }
                        }
                    }
                }
            }

            Text("テーマ", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            val selected = mode == theme
                            Text(
                                mode.label, color = if (selected) palette.onAccent else palette.text, fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) palette.accent else palette.track)
                                    .clickable { actions.onTheme(mode) }.padding(vertical = 10.dp)
                            )
                        }
                    }
                    Text("自動は、起床時刻から18時までは明るく、それ以外は暗くします。夜に明るい画面を見ると眠気が遠のくためです。",
                        color = palette.muted, fontSize = 12.sp)
                }
            }

            Text("夜のスマホ", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("画面のオン・オフから、前の夜にスマホを最後に使った時刻を推定します。",
                        color = palette.muted, fontSize = 13.sp)
                    when {
                        !PhoneUsage.supported -> Text("Android 9以降で利用できます。", color = palette.muted, fontSize = 13.sp)
                        usageAllowed -> Text("使用状況へのアクセスを許可済み", color = palette.highlight, fontSize = 13.sp)
                        else -> Button(onClick = actions.onUsageAccess, colors = accentButton(palette)) {
                            Text("使用状況へのアクセスを許可する")
                        }
                    }
                    val last = ui.latestPhoneUse?.atZone(ui.now.zone)?.format(DateTimeFormatter.ofPattern("M月d日 H:mm"))
                    if (last != null || usageAllowed) {
                        Text(last?.let { "最後に記録した時刻 $it" } ?: "保存された記録はまだありません。",
                            color = palette.muted, fontSize = 13.sp)
                    }
                }
            }

            Text("同期先（Google スプレッドシート）", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    var url by remember(sheetUrl) { mutableStateOf(sheetUrl) }
                    OutlinedTextField(
                        value = url, onValueChange = { url = it.trim() },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Apps Script のウェブアプリ URL") },
                        placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = palette.text, unfocusedTextColor = palette.text,
                            focusedLabelColor = palette.highlight, unfocusedLabelColor = palette.muted,
                            focusedBorderColor = palette.accent, unfocusedBorderColor = palette.cardBorder
                        )
                    )
                    Button(onClick = { actions.onTestUrl(url) }, colors = accentButton(palette)) { Text("接続テストして保存") }
                    if (syncStatus.isNotEmpty()) Text(syncStatus, color = palette.muted, fontSize = 13.sp)
                    Text("空にして保存すると同期を止めます。記録は端末に残ります。", color = palette.muted, fontSize = 11.sp)
                }
            }

            Text("変更の履歴", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (ui.history.isEmpty()) Text("まだ変更はありません。", color = palette.muted, fontSize = 13.sp)
            ui.history.take(30).forEach { HistoryCard(it, palette, actions.onRevert) }
        }
    }
}

@Composable
private fun Divider(palette: Palette) = HorizontalDivider(color = palette.cardBorder)

@Composable
private fun SettingRow(name: String, value: String, rule: String?, palette: Palette, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, color = palette.text, fontSize = 15.sp)
            if (rule != null) Text("AIの調整 $rule", color = palette.muted, fontSize = 11.sp)
        }
        Text(value, color = palette.highlight, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Stepper(name: String, value: String, rule: String, palette: Palette, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = palette.text, fontSize = 15.sp)
            Text("AIの調整 $rule", color = palette.muted, fontSize = 11.sp)
        }
        TextButton(onClick = minus) { Text("−", color = palette.text, fontSize = 20.sp) }
        Text(value, color = palette.highlight, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        TextButton(onClick = plus) { Text("＋", color = palette.text, fontSize = 20.sp) }
    }
}

private fun keyName(key: String) = when (key) {
    SettingRule.WEEKDAY.key -> "平日の起床"
    SettingRule.WEEKEND.key -> "休日の起床"
    SettingRule.SLEEP.key -> "布団にいる時間（分）"
    SettingRule.STEPS.key -> "起床の歩数"
    SettingRule.OUTDOOR.key -> "外歩き（分）"
    SettingRule.REALARM.key -> "再通知（分）"
    else -> key
}

@Composable
private fun HistoryCard(proposal: Proposal, palette: Palette, onRevert: (String) -> Unit) {
    val (label, color) = when (proposal.status) {
        ProposalStatus.accepted -> (if (proposal.proposer == "user") "手動" else "承認") to
            (if (proposal.proposer == "user") palette.protect else palette.accent)
        ProposalStatus.rejected_rule -> "ルール外" to palette.muted
        ProposalStatus.declined -> "見送り" to palette.muted
        ProposalStatus.expired -> "期限切れ" to palette.muted
        ProposalStatus.reverted -> "元に戻した" to palette.muted
        ProposalStatus.waiting_user -> "確認待ち" to palette.highlight
        ProposalStatus.pending -> "審査待ち" to palette.muted
    }
    val date = (proposal.decidedAt ?: proposal.createdAt).atZone(ZoneId.systemDefault())
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${date.monthValue}/${date.dayOfMonth} · ${if (proposal.proposer == "user") "あなた" else proposal.proposer}",
                    color = palette.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.border(1.dp, color, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Text("${keyName(proposal.key)} ${proposal.oldValue ?: ""} → ${proposal.value}", color = palette.text, fontSize = 15.sp)
            Text(proposal.resultReason ?: proposal.reason, color = palette.muted, fontSize = 12.sp)
            if (proposal.status == ProposalStatus.accepted) {
                OutlinedButton(onClick = { onRevert(proposal.id) }) { Text("元に戻す", color = palette.text, fontSize = 13.sp) }
            }
        }
    }
}
