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
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.AlarmSettings
import com.wakesteps.AppUpdates
import com.wakesteps.BuildConfig
import com.wakesteps.Coach
import com.wakesteps.PhoneUsage
import com.wakesteps.PrepTime
import com.wakesteps.Proposal
import com.wakesteps.ProposalStatus
import com.wakesteps.SleepLine
import com.wakesteps.SettingRule
import com.wakesteps.MANUAL_EARLIEST
import com.wakesteps.MANUAL_LATEST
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
    val onTestUrl: (String) -> Unit,
    val onRegisterSleep: () -> Unit,
    val onCheckUpdate: () -> Unit,
    val onTheme: (ThemeMode) -> Unit,
    val onNightEnabled: (Boolean) -> Unit,
    /** 寝る準備と寝つきの時間の手動の分。null で自動に戻す。 */
    val onPrep: (Int?) -> Unit,
    /** 玄関のコードとして読んだ形式と値を渡す（保存はハッシュだけ）。 */
    val onEntrance: (Int, String) -> Unit
)

/** ⑥ 設定と履歴。範囲の制約は常に見せず、範囲外を選んだときだけその行に一言出す。 */
@Composable
internal fun SettingsScreen(
    ui: HomeUi,
    soundTitle: String,
    soundUri: String?,
    message: String,
    sheetUrl: String,
    syncStatus: String,
    usageAllowed: Boolean,
    theme: ThemeMode,
    music: MusicSyncModel,
    entranceSet: Boolean,
    sleep: SleepLine,
    sleepNote: String,
    actions: SettingsActions
) {
    val palette = LocalPalette.current
    var draft by remember(ui.settings, soundUri) { mutableStateOf(ui.settings.copy(soundUri = soundUri)) }
    val context = LocalContext.current
    /** 範囲外を選んだ行の名前と、その理由。次に何か変えたら消える。 */
    var notice by remember(ui.settings) { mutableStateOf<Pair<String, String>?>(null) }
    fun note(name: String) = notice?.takeIf { it.first == name }?.second
    fun step(name: String, next: Int, range: IntRange, limit: String, apply: (Int) -> AlarmSettings) {
        if (next in range) { draft = apply(next); notice = null } else notice = name to limit
    }
    fun pickTime(current: LocalTime, apply: (LocalTime) -> Unit) {
        TimePickerDialog(context, { _, h, m -> apply(LocalTime.of(h, m)) }, current.hour, current.minute, true).show()
    }
    var scanning by remember { mutableStateOf(false) }
    val caution = com.wakesteps.Coach.SHORT_SLEEP_CAUTION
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
                    SettingRow("平日の起床", clock(draft.time),
                        note("平日の起床") ?: caution.takeIf { ui.shortSleep && draft.time < ui.settings.time }, palette) {
                        pickTime(draft.time) { time ->
                            if (time !in MANUAL_EARLIEST..MANUAL_LATEST) {
                                notice = "平日の起床" to "4:00〜11:00の間で選べます"
                                return@pickTime
                            }
                            val wanted = draft.copy(time = time)
                            draft = wanted.withWeekendFollowing()
                            notice = if (draft.weekendTime != wanted.weekendTime)
                                "休日の起床" to "平日の前後60分に収まるよう ${clock(draft.weekendTime)} に合わせました" else null
                        }
                    }
                    Divider(palette)
                    SettingRow("休日の起床", clock(draft.weekendTime),
                        note("休日の起床") ?: caution.takeIf { ui.shortSleep && draft.weekendTime < ui.settings.weekendTime }, palette) {
                        pickTime(draft.weekendTime) { time ->
                            draft = draft.copy(weekendTime = time).withWeekendFollowing()
                            notice = if (draft.weekendTime != time)
                                "休日の起床" to "平日の前後60分、11:00までなので ${clock(draft.weekendTime)} にしました" else null
                        }
                    }
                    Divider(palette)
                    val sleepLimit = "7.5〜9時間の間で選べます"
                    Stepper("布団にいる時間", "%d時間%s".format(draft.sleepWindow / 60, if (draft.sleepWindow % 60 == 0) "" else "${draft.sleepWindow % 60}分"),
                        note("布団にいる時間"), palette,
                        { step("布団にいる時間", draft.sleepWindow - 15, 450..540, sleepLimit) { draft.copy(sleepWindow = it) } },
                        { step("布団にいる時間", draft.sleepWindow + 15, 450..540, sleepLimit) { draft.copy(sleepWindow = it) } })
                    Divider(palette)
                    val outdoorLimit = "5〜30分の間で選べます"
                    Stepper("外歩き", "${draft.outdoorMin}分", note("外歩き"), palette,
                        { step("外歩き", draft.outdoorMin - 1, 5..30, outdoorLimit) { draft.copy(outdoorMin = it) } },
                        { step("外歩き", draft.outdoorMin + 1, 5..30, outdoorLimit) { draft.copy(outdoorMin = it) } })
                    Divider(palette)
                    val intervalLimit = "2〜10分の間で選べます"
                    Stepper("再通知", "${draft.interval}分", note("再通知"), palette,
                        { step("再通知", draft.interval - 1, 2..10, intervalLimit) { draft.copy(interval = it) } },
                        { step("再通知", draft.interval + 1, 2..10, intervalLimit) { draft.copy(interval = it) } })
                    Divider(palette)
                    SettingRow("アラーム音", soundTitle, null, palette, actions.onPickSound)
                    Divider(palette)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("起床を少しずつ早める", color = palette.text, fontSize = 15.sp)
                            Text("週に15分ずつ、9:00まで。睡眠の余裕と起床が安定した週だけ動きます。",
                                color = palette.muted, fontSize = 12.sp)
                            ui.advanceNote?.let { Text(it, color = palette.muted, fontSize = 12.sp) }
                        }
                        Switch(
                            checked = draft.autoAdvance, onCheckedChange = { draft = draft.copy(autoAdvance = it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = palette.accent, checkedThumbColor = palette.onAccent)
                        )
                    }
                }
            }
            Button(
                onClick = { actions.onSave(draft) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = draft != ui.settings, colors = accentButton(palette),
                shape = RoundedCornerShape(16.dp)
            ) { Text("保存する", fontWeight = FontWeight.Bold) }
            if (message.isNotEmpty()) Text(message, color = palette.highlight, fontSize = 13.sp)

            Text("玄関のコード", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("玄関にある QR コードかバーコードを1つ登録します。支度のあと、このコードを読むとアラームが終わります。" +
                        "コードそのものは保存せず、照合用の値だけを端末に残します。画像も保存しません。",
                        color = palette.muted, fontSize = 13.sp)
                    Text(if (entranceSet) "登録済み" else "未登録（それまでは3分続けて歩くと終わります）", color = palette.text, fontSize = 14.sp)
                    if (ui.session != null) {
                        // 支度中に手元のコードへ登録し直して、布団の中で終わらせられないようにする。
                        Text(com.wakesteps.Coach.ENTRANCE_LOCKED, color = palette.muted, fontSize = 13.sp)
                    } else if (scanning) {
                        ScannerPanel(
                            onCode = { format, value -> scanning = false; actions.onEntrance(format, value) },
                            textColor = palette.text
                        )
                        OutlinedButton(onClick = { scanning = false }) { Text("やめる", color = palette.text) }
                    } else {
                        Button(onClick = { scanning = true }, colors = accentButton(palette)) {
                            Text(if (entranceSet) "登録し直す" else "カメラで登録")
                        }
                    }
                }
            }

            Text("音楽", color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            MusicCard(music.info, palette, music::open)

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
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("夜の声かけ", color = palette.text, fontSize = 15.sp)
                            Text("スマホを置く目標の2時間前に、今夜の終わりの時刻を決める画面を出します。ロックはしません。",
                                style = LocalTextStyle.current.merge(PhraseStyle), color = palette.muted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = ui.nightEnabled, onCheckedChange = actions.onNightEnabled,
                            modifier = Modifier.semantics { contentDescription = "夜の声かけ" },
                            colors = SwitchDefaults.colors(checkedTrackColor = palette.accent, checkedThumbColor = palette.onAccent)
                        )
                    }
                    Divider(palette)
                    Stepper("寝る準備と寝つき", ui.prepManual?.let { "${it}分" } ?: "自動", null, palette,
                        { actions.onPrep(PrepTime.step(ui.prep, -1)) },
                        { actions.onPrep(PrepTime.step(ui.prep, 1)) })
                    Text(Coach.PREP_PURPOSE, style = LocalTextStyle.current.merge(PhraseStyle), color = palette.muted, fontSize = 12.sp)
                    if (ui.prepManual != null) TextButton(onClick = { actions.onPrep(null) }) {
                        Text("自動に戻す", color = palette.highlight)
                    }
                    Divider(palette)
                    Text(sleep.text, style = LocalTextStyle.current.merge(PhraseStyle), color = palette.text, fontSize = 14.sp)
                    sleep.reason?.let { Text(it, color = palette.muted, fontSize = 13.sp) }
                    if (sleep.retry) OutlinedButton(onClick = actions.onRegisterSleep) { Text("登録し直す", color = palette.text) }
                    if (sleepNote.isNotEmpty()) Text(sleepNote, color = palette.highlight, fontSize = 13.sp)
                    Divider(palette)
                    Text("眠った時刻は、Google Play 開発者サービスの Sleep API（Android 10以降）の推定を使い、朝に直せます。録音はしません。",
                        color = palette.muted, fontSize = 13.sp)
                    Text("画面が点いていてロックを解除している時間から、前の夜にスマホを最後に使った時刻を推定します。ロックを解除せずに時計や通知を見ただけの時間は数えません。画面を点けたまま眠ると、遅めの時刻になります。",
                        color = palette.muted, fontSize = 13.sp)
                    if (!PhoneUsage.supported) Text("Android 9以降で利用できます。", color = palette.muted, fontSize = 13.sp)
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
private fun SettingRow(name: String, value: String, note: String?, palette: Palette, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = LocalTextStyle.current.merge(PhraseStyle), color = palette.text, fontSize = 15.sp)
            if (note != null) Text(note, color = palette.highlight, fontSize = 12.sp)
        }
        Text(value, color = palette.highlight, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Stepper(name: String, value: String, note: String?, palette: Palette, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = LocalTextStyle.current.merge(PhraseStyle), color = palette.text, fontSize = 15.sp)
            if (note != null) Text(note, color = palette.highlight, fontSize = 12.sp)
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
    "wake_steps" -> "起床の歩数（廃止）"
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
