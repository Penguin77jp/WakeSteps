package com.wakesteps

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class HealthPermissionsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("歩数データの利用", style = MaterialTheme.typography.headlineSmall)
                        Text("WakeSteps は、起床後の歩数を Health Connect で読み取り、外歩きの達成と二度寝の見守りを判定します。玄関のコードを読めないときは、歩数でアラームを止めるためにも使います。画面を閉じたあとも判定するため、バックグラウンドでの読み取りを許可してください。")
                        Text("許可した場合は、朝の歩数と睡眠の記録も読み取ります。シート同期が設定されている場合は、これらの記録を公開の同期先に送信します。Health Connect には書き込みません。")
                        Button(onClick = { finish() }) { Text("閉じる") }
                    }
                }
            }
        }
    }
}
