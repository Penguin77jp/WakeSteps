package com.wakesteps

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.wakesteps.ui.GoodnightScreen
import com.wakesteps.ui.NightAskScreen
import com.wakesteps.ui.NightStopScreen
import com.wakesteps.ui.STOP_WAIT_MS
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

private const val END_CHECK_MS = 30_000L

/**
 * 夜の決める画面と終わりの声かけ。ロック画面の上には出さず、画面も点けない。
 * 選ばずに離れたら閉じる（決める画面は「今は決めない」、終わりの声かけは1分後にもう一度）。
 * 「おやすみなさい」は画面を消すか離れるまで出したままにし、画面は点けたままにしない。
 */
class NightActivity : ComponentActivity() {
    private val store by lazy { WakeStore(this) }
    private var action by mutableStateOf(NightAction.STOP)
    private var night: Night? = null
    private var shownAt = Instant.now()
    private var prep = PrepTime.DEFAULT
    private var free by mutableIntStateOf(0)
    private var waited by mutableLongStateOf(0L)
    private var goodnight by mutableStateOf(false)
    /** 「これから寝ます」を押す直前の記録。「押し間違えた」で戻す。 */
    private var beforeQuit: NightRecord? = null
    /** 選んだ、または夜が終わっていて閉じる。離れたことには数えない。 */
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (!begin(intent, savedInstanceState)) return close()
        // 出したまま夜の終わりになったら閉じる。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val end = NightRules.end(night?.wake ?: return@repeatOnLifecycle)
                // 時刻の変更にも追いつくように、区切って待つ。
                while (Instant.now() < end) delay(Duration.between(Instant.now(), end).toMillis().coerceIn(0, END_CHECK_MS))
                close()
            }
        }
        // 10秒は、この画面が前に出ている間だけ数える。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var last = SystemClock.elapsedRealtime()
                while (waited < STOP_WAIT_MS) {
                    delay(100)
                    val now = SystemClock.elapsedRealtime()
                    waited = (waited + now - last).coerceAtMost(STOP_WAIT_MS)
                    last = now
                }
            }
        }
        setContent {
            MaterialTheme {
                val current = night ?: return@MaterialTheme
                when {
                    goodnight -> {
                        BackHandler { goHome() }
                        GoodnightScreen(onUndo = ::undo)
                    }
                    action == NightAction.ASK -> {
                        BackHandler { close() }
                        NightAskScreen(
                            shownAt, current.wake, prep, free,
                            onFree = { free = it }, onPlan = ::plan, onSkip = ::close
                        )
                    }
                    else -> {
                        // 戻る操作は、選ばずに離れたのと同じ。
                        BackHandler { finish() }
                        NightStopScreen(waited, onQuit = ::quit, onExtend = ::extend)
                    }
                }
            }
        }
    }

    /** 今夜の状態を読み、出したことを記録する。夜が終わっていれば false。 */
    private fun begin(intent: Intent, saved: Bundle?): Boolean {
        val now = ZonedDateTime.now()
        val settings = store.settings
        if (!settings.enabled || !store.nightEnabled || store.session != null) return false
        val current = Night.of(settings, now)
        if (!NightRules.active(now.toInstant(), current.wake, current.target, store.night(current.date))) return false
        night = current
        var wanted = NightAction.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ACTION) } ?: NightAction.STOP
        // 古い通知から開いたときは、決める画面の時刻を過ぎていれば終わりの声かけにする。
        val state = store.night(current.date)
        if (wanted == NightAction.ASK && (now.toInstant() >= current.target || state.stopPlan != null || state.quitAt != null)) {
            wanted = NightAction.STOP
        }
        action = wanted
        prep = SleepLog(this).prep()
        NightLauncher.cancelPrompt(this)
        if (saved != null) {
            // 回転などで作り直したときは、出していた画面をそのまま続ける。
            action = NightAction.entries.firstOrNull { it.name == saved.getString(EXTRA_ACTION) } ?: wanted
            shownAt = Instant.ofEpochMilli(saved.getLong("shown_at"))
            free = saved.getInt("free")
            waited = saved.getLong("waited")
            goodnight = saved.getBoolean("goodnight")
            done = goodnight
            beforeQuit = saved.getString("before_quit")?.let { NightRecord.fromJson(JSONObject(it)) }
            return true
        }
        shownAt = now.toInstant()
        waited = 0
        goodnight = false
        beforeQuit = null
        done = false
        free = NightForecast.initialFree(shownAt, current.wake, current.target, prep)
        store.updateNight(current.date) { if (wanted == NightAction.ASK) NightRules.asked(it) else NightRules.stopShown(it) }
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 通知をもう一度押したときなど。出ている画面はそのままにする。
        if (done && !goodnight) begin(intent, null)
    }

    private fun plan(minutes: Int) {
        val current = night ?: return
        if (minutes == 0) return quit()
        // ボタンに出した時刻をそのまま決めた時刻にする。
        val stop = NightForecast.forecast(shownAt, current.wake, minutes, 0).stop
        store.updateNight(current.date) { NightRules.planned(it, stop) }
        close()
    }

    private fun quit() {
        val current = night ?: return
        done = true
        store.updateNight(current.date) {
            beforeQuit = it
            NightRules.quit(it, Instant.now())
        }
        goodnight = true
        NightService.sync(this)
    }

    /** 押し間違い。記録を押す前に戻して、前の画面に戻る。10秒は待たせ直さない。 */
    private fun undo() {
        val current = night ?: return
        val before = beforeQuit ?: return
        beforeQuit = null
        store.updateNight(current.date) { NightRules.undoQuit(it, before) }
        waited = STOP_WAIT_MS
        goodnight = false
        done = false
        NightService.sync(this)
    }

    private fun extend() {
        val current = night ?: return
        store.updateNight(current.date) { NightRules.extend(it, Instant.now()) }
        close()
    }

    private fun close() {
        done = true
        finish()
        // 次の時刻を見直してもらう。
        NightService.sync(this)
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onStart() {
        super.onStart()
        NightLauncher.visible = true
    }

    override fun onStop() {
        super.onStop()
        NightLauncher.visible = false
        if (isChangingConfigurations) return
        val current = night
        if (!done && current != null) {
            done = true
            if (action == NightAction.STOP) store.updateNight(current.date) { NightRules.left(it, Instant.now()) }
            NightService.sync(this)
        }
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(EXTRA_ACTION, action.name)
        outState.putLong("shown_at", shownAt.toEpochMilli())
        outState.putInt("free", free)
        outState.putLong("waited", waited)
        outState.putBoolean("goodnight", goodnight)
        outState.putString("before_quit", beforeQuit?.toJson()?.toString())
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_ACTION = "night_action"
    }
}
