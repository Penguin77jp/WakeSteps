package com.wakesteps

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * 画面を操作した時刻だけを [TouchLog] に残すユーザー補助。受け取るのはタップ・長押し・スクロール・文字入力の
 * 「起きた」という知らせだけで、画面の内容や入力した文字は読まない（canRetrieveWindowContent = false）。
 * ロック中の出来事は数えない。ロック画面で時計や通知を見ただけでは「使った」にならないようにするため。
 */
class TouchWatchService : AccessibilityService() {
    override fun onServiceConnected() {
        TouchLog.started(this, System.currentTimeMillis())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType and USER_EVENTS == 0) return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        TouchLog.touched(this, System.currentTimeMillis())
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        TouchLog.stopped(this, System.currentTimeMillis())
        return super.onUnbind(intent)
    }

    companion object {
        private const val USER_EVENTS = AccessibilityEvent.TYPE_VIEW_CLICKED or
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

        fun enabled(context: Context): Boolean {
            val mine = ComponentName(context, TouchWatchService::class.java)
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it) == mine }
        }
    }
}
