package com.wakesteps

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.ui.ScannerPanel

/** 二度寝の確認（最初の30分）を、玄関のコードを読んで解く画面。ロック画面の上にも出る。 */
class ScanActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store = WakeStore(this)
        setContent {
            var hint by remember { mutableStateOf<String?>(null) }
            Column(
                Modifier.fillMaxSize().background(Color(0xFF0E1220)).safeDrawingPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(Coach.GENTLE_SCAN_BUTTON, color = Color(0xFFF3F1EA), fontSize = 20.sp)
                ScannerPanel(
                    onCode = { format, value ->
                        if (EntranceCode.matches(store.entranceHash, format, value)) {
                            MorningFlow.activity(this@ScanActivity)
                            finish()
                        } else hint = Coach.ALARM_WRONG_CODE
                    },
                    modifier = Modifier.padding(top = 16.dp)
                )
                hint?.let { Text(it, color = Color(0xFFFFD27A), fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp)) }
                OutlinedButton(onClick = { finish() }, modifier = Modifier.padding(top = 16.dp)) {
                    Text(Coach.CLOSE, color = Color(0xFFE4E7EF))
                }
            }
        }
    }
}
