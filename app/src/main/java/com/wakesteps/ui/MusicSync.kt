package com.wakesteps.ui

import android.app.Application
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wakesteps.Music
import com.wakesteps.MusicClient
import com.wakesteps.MusicError
import com.wakesteps.MusicInfo
import com.wakesteps.MusicPc
import com.wakesteps.MusicProtocol
import com.wakesteps.WakeStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/** 同期ダイアログの段階。 */
internal sealed interface MusicUi {
    data object Searching : MusicUi
    data class Choose(val pcs: List<MusicPc>, val last: MusicPc?, val message: String? = null) : MusicUi
    data class NeedCode(val pc: MusicPc, val message: String? = null) : MusicUi
    data class Syncing(val pc: MusicPc, val done: Int, val total: Int) : MusicUi
    data class Done(val text: String, val skipped: List<String>) : MusicUi
    data class Failed(val text: String) : MusicUi
}

/** 同期の進み。ViewModel に置いて、画面の回転で途切れないようにする。 */
class MusicSyncModel(app: Application) : AndroidViewModel(app) {
    private val store = WakeStore(app)
    private var job: Job? = null
    internal var ui by mutableStateOf<MusicUi?>(null)
        private set
    internal var info by mutableStateOf(Music.info(app))
        private set

    fun open() = search()

    internal fun search() = step {
        ui = MusicUi.Searching
        val found = MusicClient.discover()
        val last = store.lastMusicPc?.takeIf { saved -> found.none { it.id == saved.id } }
        ui = MusicUi.Choose(found, last)
    }

    internal fun pick(pc: MusicPc) = step { select(pc) }

    /** IPを直接入れたとき。PCが答えれば id が分かる。答えなければ、番号を入れたときの応答で分かる。 */
    internal fun connect(input: String) {
        val host = MusicProtocol.parseHost(input)
        if (host == null) {
            val shown = ui as? MusicUi.Choose
            ui = MusicUi.Choose(shown?.pcs.orEmpty(), shown?.last, "IPアドレスは 192.168.0.5 のような形で入れます。")
            return
        }
        step {
            ui = MusicUi.Searching
            select(MusicClient.probe(host) ?: MusicPc("", "PC", host, MusicProtocol.TCP_PORT))
        }
    }

    internal fun submitCode(pc: MusicPc, code: String) = step {
        ui = MusicUi.Syncing(pc, 0, 0)
        try {
            val (token, id, name) = MusicClient.pair(pc, code, Build.MODEL.orEmpty().take(40).ifBlank { "Android" })
            store.saveMusicToken(id, token)
            run(MusicPc(id, name, pc.host, pc.port), token)
        } catch (error: MusicError) {
            ui = when (error.reason) {
                MusicError.Reason.CODE -> MusicUi.NeedCode(pc, error.message)
                else -> MusicUi.Failed(error.message.orEmpty())
            }
        }
    }

    internal fun close() {
        job?.cancel()
        ui = null
        info = Music.info(getApplication())
    }

    private suspend fun select(pc: MusicPc) {
        val token = pc.id.takeIf { it.isNotEmpty() }?.let(store::musicToken)
        if (token == null) ui = MusicUi.NeedCode(pc) else run(pc, token)
    }

    private suspend fun run(pc: MusicPc, token: String) {
        ui = MusicUi.Syncing(pc, 0, 0)
        try {
            val result = MusicClient.sync(getApplication(), pc, token) { done, total -> ui = MusicUi.Syncing(pc, done, total) }
            store.lastMusicPc = pc
            info = Music.info(getApplication())
            ui = MusicUi.Done(result.note ?: "静か ${result.quiet}曲・通常 ${result.normal}曲を同期しました。", result.skipped)
        } catch (error: MusicError) {
            if (error.reason != MusicError.Reason.TOKEN) throw error
            store.forgetMusicToken(pc.id)
            ui = MusicUi.NeedCode(pc, error.message)
        }
    }

    private fun step(block: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: MusicError) {
                ui = MusicUi.Failed(error.message.orEmpty())
            } catch (error: Exception) {
                android.util.Log.w("WakeSteps", "Music sync failed", error)
                ui = MusicUi.Failed("同期できませんでした。")
            }
        }
    }
}

/** 設定の「音楽」カード。曲数、曲名（折りたたみ）、最後の同期、同期ボタン。 */
@Composable
internal fun MusicCard(info: MusicInfo, palette: Palette, onSync: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Panel(palette, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("静か ${info.quiet.size}曲 / 通常 ${info.normal.size}曲", color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            val synced = info.syncedAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("M月d日 H:mm")) }
            Text(
                synced?.let { "最後の同期 $it" } ?: "まだ同期していません。PCの曲をスマホに保存すると、PCが切れていても鳴ります。",
                color = palette.muted, fontSize = 13.sp
            )
            if (info.quiet.isNotEmpty() || info.normal.isNotEmpty()) {
                Text(
                    if (expanded) "曲名をたたむ" else "曲名を見る", color = palette.highlight, fontSize = 13.sp,
                    modifier = Modifier.clickable { expanded = !expanded }.heightIn(min = 32.dp)
                )
                if (expanded) {
                    listOf("静か" to info.quiet, "通常" to info.normal).filter { it.second.isNotEmpty() }.forEach { (label, names) ->
                        Text(label, color = palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        names.forEach { Text("・$it", color = palette.text, fontSize = 13.sp) }
                    }
                }
            }
            Text(
                "静かの曲は二度寝の優しい確認、通常の曲は起床アラームで鳴ります。通常の曲があるときは、上の「アラーム音」より曲が優先されます。",
                color = palette.muted, fontSize = 12.sp
            )
            Button(onClick = onSync, colors = accentButton(palette)) { Text("音楽を同期") }
        }
    }
}

/** 同期の手順を見せるダイアログ。出ているあいだは画面を消さない。 */
@Composable
internal fun MusicSyncDialog(model: MusicSyncModel, palette: Palette) {
    val ui = model.ui ?: return
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val syncing = ui is MusicUi.Syncing || ui is MusicUi.Searching
    AlertDialog(
        onDismissRequest = model::close,
        containerColor = if (palette.dark) Color(0xFF171C2E) else Color.White,
        title = { Text("音楽を同期", color = palette.text, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (ui) {
                    MusicUi.Searching -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = palette.accent, strokeWidth = 2.dp)
                        Text("PCを探しています…", color = palette.text)
                    }
                    is MusicUi.Choose -> ChooseStep(ui, model, palette)
                    is MusicUi.NeedCode -> CodeStep(ui, model, palette)
                    is MusicUi.Syncing -> {
                        Text(if (ui.total == 0) "つないでいます…" else "${ui.done} / ${ui.total}曲", color = palette.text, fontWeight = FontWeight.Bold)
                        if (ui.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth(), color = palette.accent, trackColor = palette.track)
                        else LinearProgressIndicator({ ui.done.toFloat() / ui.total }, Modifier.fillMaxWidth(), color = palette.accent, trackColor = palette.track)
                        Text("${ui.pc.name} から保存しています。", color = palette.muted, fontSize = 13.sp)
                    }
                    is MusicUi.Done -> {
                        Text(ui.text, color = palette.text)
                        if (ui.skipped.isNotEmpty()) {
                            Text("鳴らせなかったので飛ばした曲", color = palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            ui.skipped.forEach { Text("・$it", color = palette.muted, fontSize = 13.sp) }
                        }
                    }
                    is MusicUi.Failed -> Text(ui.text, color = palette.text)
                }
            }
        },
        confirmButton = {
            when (ui) {
                is MusicUi.Done -> TextButton(onClick = model::close) { Text("閉じる", color = palette.highlight) }
                is MusicUi.Failed -> TextButton(onClick = model::search) { Text("もう一度探す", color = palette.highlight) }
                else -> Unit
            }
        },
        dismissButton = if (ui is MusicUi.Done) null else ({
            TextButton(onClick = model::close) { Text(if (syncing) "やめる" else "閉じる", color = palette.muted) }
        })
    )
}

@Composable
private fun ChooseStep(ui: MusicUi.Choose, model: MusicSyncModel, palette: Palette) {
    if (ui.pcs.isEmpty()) {
        Text(
            "PCが見つかりませんでした。PCで music_sync を起動して、スマホと同じWi-Fiにつなぐと見つかります。",
            color = palette.text, fontSize = 14.sp
        )
    } else {
        Text("同期するPCを選びます。", color = palette.muted, fontSize = 13.sp)
        ui.pcs.forEach { PcRow(it, "", palette) { model.pick(it) } }
    }
    ui.last?.let { PcRow(it, "前回 ", palette) { model.pick(it) } }
    var host by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = host, onValueChange = { host = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text("PCのIPアドレス") },
        placeholder = { Text("192.168.0.5") },
        isError = ui.message != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = fieldColors(palette)
    )
    ui.message?.let { Text(it, color = palette.highlight, fontSize = 12.sp) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { model.connect(host) }, enabled = host.isNotEmpty(), colors = accentButton(palette)) { Text("つなぐ") }
        TextButton(onClick = model::search) { Text("もう一度探す", color = palette.highlight) }
    }
}

@Composable
private fun PcRow(pc: MusicPc, prefix: String, palette: Palette, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.track).clickable(onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(prefix + pc.name, color = palette.text, fontWeight = FontWeight.Bold)
        Text(pc.host, color = palette.muted, fontSize = 12.sp)
    }
}

@Composable
private fun CodeStep(ui: MusicUi.NeedCode, model: MusicSyncModel, palette: Palette) {
    var code by rememberSaveable { mutableStateOf("") }
    Text("PCの画面に出ている4桁の番号を入れると、${ui.pc.name} とつながります。", color = palette.text, fontSize = 14.sp)
    OutlinedTextField(
        value = code, onValueChange = { code = it.filter(Char::isDigit).take(4) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), label = { Text("番号") }, isError = ui.message != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        colors = fieldColors(palette)
    )
    ui.message?.let { Text(it, color = palette.highlight, fontSize = 12.sp) }
    Button(onClick = { model.submitCode(ui.pc, code) }, enabled = code.length == 4, colors = accentButton(palette)) { Text("つなぐ") }
}

@Composable
private fun fieldColors(palette: Palette) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = palette.text, unfocusedTextColor = palette.text,
    focusedLabelColor = palette.highlight, unfocusedLabelColor = palette.muted,
    focusedBorderColor = palette.accent, unfocusedBorderColor = palette.cardBorder
)
