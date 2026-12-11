package com.wakesteps

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import com.wakesteps.ui.MorningTodo

/** 朝のTODO。ロック画面の上にも出すが、画面は点けない（画面が点いたときに出す）。操作や「閉じる」は、起きている印になる。 */
class MorningRoutineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        MorningFlow.cancelPrompt(this)
        setContent { MaterialTheme { MorningTodo(onClose = ::close, onEnd = ::finish) } }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        MorningFlow.answer(this)
    }

    /** ホームへ戻る操作も「閉じる」と同じく、10分は自動で出さない。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        MorningLauncher.dismissed(this)
    }

    private fun close() {
        MorningFlow.answer(this)
        MorningLauncher.dismissed(this)
        finish()
    }
}
