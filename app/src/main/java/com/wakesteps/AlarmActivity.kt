package com.wakesteps

import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wakesteps.ui.AlarmContent
import java.time.Instant
import java.time.ZoneId

/** ロック画面の上に全画面で出すアラーム。歩いて静かになるか、玄関のコードを読むと自動で閉じる。 */
class AlarmActivity : ComponentActivity() {
    private val store by lazy { WakeStore(this) }
    private var session by mutableStateOf<WakeSession?>(null)
    private var restCount by mutableStateOf(0)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refresh()
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        setContent {
            val active = session ?: return@setContent
            val late = pastSuccessDeadline(active.date, active.scheduledWake, ZoneId.systemDefault(), Instant.now())
            AlarmContent(active, late, restCount, store.entranceHash != null, alarmActions(this, store, active))
        }
    }

    private fun refresh() {
        session = store.session
        restCount = restLeft(store)
        val preparing = session?.preparing == true
        if (session == null || preparing) {
            // 支度を始めて静かになったら、または起床が済んだら、そのまま朝のTODOへつなぐ。
            if ((preparing || store.outdoorPhase != null) && !isFinishing) startActivity(MorningLauncher.screen(this))
            finish()
        }
    }

    override fun onDestroy() {
        store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onDestroy()
    }
}
