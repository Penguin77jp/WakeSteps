package com.wakesteps

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.health.connect.client.HealthConnectClient

/**
 * 使い始めるのに必要な許可。1つでも欠けていれば、アプリを開いたときに許可の画面だけを出す。
 * 端末に存在しない許可（OSのバージョンが古い、カメラがない、設定画面がないなど）は数えない。
 * 数えてしまうと、許可しようがなくて先へ進めなくなる。
 */
internal enum class Need(val label: String, val why: String, val how: String, val restrictable: Boolean = false) {
    NOTIFICATION("通知", "起床アラームと、外歩きの進みを知らせます", "出てきた確認で「許可」を選びます。"),
    ACTIVITY("身体活動", "歩いているあいだ、歩数を数え続けます", "出てきた確認で「許可」を選びます。"),
    CAMERA("カメラ", "鏡に映った顔で「顔を洗う」をチェックします。画像は保存しません", "出てきた確認で「アプリの使用時のみ」を選びます。"),
    HEALTH("Health Connect", "歩数と睡眠を読み、起床と外歩きを判定します", "「すべて許可」をオンにします。バックグラウンドと過去のデータも含みます。アプリの一覧が出たら WakeSteps を選び、追加のアクセスもオンにします。"),
    EXACT_ALARM("アラームとリマインダー", "設定した時刻ちょうどにアラームを鳴らします", "開いた画面でスイッチをオンにします。"),
    FULL_SCREEN("全画面の通知", "ロック中でも、アラームと残り歩数を大きく出します", "開いた画面でスイッチをオンにします。"),
    OVERLAY("他のアプリの上に表示", "画面を点けたときに、朝の手順を出します", "開いた画面で WakeSteps を選び、スイッチをオンにします。", restrictable = true),
    USAGE("使用状況へのアクセス", "画面のオン・オフの時刻だけを読み、前の夜に最後に使った時刻を推定します。どのアプリを使ったかは記録しません",
        "開いた画面で WakeSteps を選び、スイッチをオンにします。", restrictable = true),
    TOUCH("ユーザー補助", "画面を操作した時刻だけを記録し、前の夜に最後に使った時刻を出します。画面の内容や入力した文字は読みません",
        "開いた画面の「インストール済みアプリ」（または「ダウンロードしたアプリ」）で「WakeSteps 夜のスマホ」を選び、オンにします。", restrictable = true),
    LIVE_UPDATE("ライブ通知", "残り歩数を、ロック画面とステータスバーに出し続けます", "開いた画面でスイッチをオンにします。"),
    INSTALL("アプリのインストール", "WakeSteps の新しいバージョンを入れます", "開いた画面でスイッチをオンにします。");

    /** 確認のダイアログで求める許可。null なら設定画面や Health Connect で求める。 */
    val runtime: String? get() = when (this) {
        NOTIFICATION -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
        ACTIVITY -> if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null
        CAMERA -> Manifest.permission.CAMERA
        else -> null
    }
}

internal object Permissions {
    /** この端末で必要な許可と、済んでいるか。Health Connect は調べるのに時間がかかるので [health] を受け取る。 */
    fun check(context: Context, health: Boolean): List<Pair<Need, Boolean>> =
        Need.entries.filter { applies(context, it) }.map { it to granted(context, it, health) }

    private fun applies(context: Context, need: Need): Boolean = when (need) {
        Need.NOTIFICATION, Need.HEALTH -> true
        Need.ACTIVITY -> Build.VERSION.SDK_INT >= 29
        Need.CAMERA -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        Need.EXACT_ALARM -> Build.VERSION.SDK_INT >= 31
        Need.FULL_SCREEN -> Build.VERSION.SDK_INT >= 34
        Need.OVERLAY -> true
        Need.USAGE -> PhoneUsage.supported
        Need.TOUCH -> true
        Need.LIVE_UPDATE -> Build.VERSION.SDK_INT >= 36
        Need.INSTALL -> AppUpdates.enabled
    } && (need !in SETTINGS_ONLY || settings(context, need).any { it.resolveActivity(context.packageManager) != null })

    private fun granted(context: Context, need: Need, health: Boolean): Boolean {
        val notifications = context.getSystemService(NotificationManager::class.java)
        return when (need) {
            Need.NOTIFICATION -> canNotify(context)
            Need.ACTIVITY -> canStartHealthService(context)
            Need.CAMERA -> context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            Need.HEALTH -> health
            Need.EXACT_ALARM -> AlarmSchedule(context).canSchedule()
            Need.FULL_SCREEN -> Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
            Need.OVERLAY -> Settings.canDrawOverlays(context)
            Need.USAGE -> PhoneUsage.granted(context)
            Need.TOUCH -> TouchWatchService.enabled(context)
            Need.LIVE_UPDATE -> Build.VERSION.SDK_INT < 36 || notifications.canPostPromotedNotifications()
            Need.INSTALL -> context.packageManager.canRequestPackageInstalls()
        }
    }

    /** 設定画面だけで許可するもの。その画面が端末になければ必要な許可から外す。 */
    private val SETTINGS_ONLY = setOf(Need.EXACT_ALARM, Need.FULL_SCREEN, Need.OVERLAY, Need.USAGE, Need.TOUCH, Need.LIVE_UPDATE, Need.INSTALL)

    /** 許可できる設定画面。前から順に試す。 */
    fun settings(context: Context, need: Need): List<Intent> {
        val uri = Uri.parse("package:${context.packageName}")
        return when (need) {
            Need.NOTIFICATION -> listOf(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                appInfo(context)
            )
            Need.ACTIVITY, Need.CAMERA -> listOf(appInfo(context))
            Need.HEALTH -> listOf(
                // このアプリの許可の画面（Android 14以降）。なければ Health Connect の設定、それもなければストア。
                Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName),
                Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS),
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))
            )
            Need.EXACT_ALARM -> if (Build.VERSION.SDK_INT >= 31) listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)) else emptyList()
            Need.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34) listOf(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, uri)) else emptyList()
            Need.OVERLAY -> listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
            Need.USAGE -> listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, uri), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            Need.TOUCH -> listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Need.LIVE_UPDATE -> if (Build.VERSION.SDK_INT >= 36) listOf(
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            ) else emptyList()
            Need.INSTALL -> listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri))
        }
    }

    fun appInfo(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}
