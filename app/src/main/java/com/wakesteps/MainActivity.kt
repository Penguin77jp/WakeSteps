package com.wakesteps

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.Modifier
import com.wakesteps.ui.BottomBar
import com.wakesteps.ui.ExerciseActions
import com.wakesteps.ui.ExerciseScreen
import com.wakesteps.ui.ExerciseUi
import com.wakesteps.ui.loadExercise
import com.wakesteps.ui.LocalPalette
import com.wakesteps.ui.ThemeMode
import com.wakesteps.ui.themePalette
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.CompositionLocalProvider
import com.wakesteps.ui.Tab
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import com.wakesteps.ui.AlarmContent
import com.wakesteps.ui.CelebrateScreen
import com.wakesteps.ui.HomeScreen
import com.wakesteps.ui.HomeUi
import com.wakesteps.ui.MorningTodo
import com.wakesteps.ui.OnboardingScreen
import com.wakesteps.ui.PermissionItem
import com.wakesteps.ui.ProposalContent
import com.wakesteps.ui.RecoveryScreen
import com.wakesteps.ui.Screen
import com.wakesteps.ui.MusicSyncModel
import com.wakesteps.ui.SettingsActions
import com.wakesteps.ui.SettingsScreen
import com.wakesteps.ui.loadHome
import com.wakesteps.ui.route
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    private val store by lazy { WakeStore(this) }
    private val schedule by lazy { AlarmSchedule(this) }
    private val repository by lazy { WakeRepository(this) }
    private var lastHealthGrants: Set<String>? = null
    private val music: MusicSyncModel by viewModels()
    private var ui by mutableStateOf<HomeUi?>(null)
    private var exactAllowed by mutableStateOf(false)
    private var activityAllowed by mutableStateOf(false)
    private var healthAllowed by mutableStateOf(false)
    private var notificationsAllowed by mutableStateOf(false)
    private var fullScreenAllowed by mutableStateOf(true)
    private var healthAvailable by mutableStateOf(false)
    private var usageAllowed by mutableStateOf(false)
    private var overlayAllowed by mutableStateOf(false)
    private var cameraAllowed by mutableStateOf(false)
    private var morningClosed by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var chosenSound by mutableStateOf<String?>(null)
    private var tab by mutableStateOf(Tab.HOME)
    private var theme by mutableStateOf(ThemeMode.AUTO)
    private val gym by lazy { GymLog(this) }
    private val activity by lazy { ActivityStore(this) }
    private var exercise by mutableStateOf<ExerciseUi?>(null)
    private var exerciseJob: kotlinx.coroutines.Job? = null
    private var onboarded by mutableStateOf(true)
    private var syncStatus by mutableStateOf("")
    private var proposalDismissed by mutableStateOf<String?>(null)
    private var pendingSave: AlarmSettings? = null
    private var updateJob: kotlinx.coroutines.Job? = null
    private var latestUpdateCheck: Long? = null
    private var downloadedUpdate: java.io.File? = null
    private var requestingInstallPermission = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshState() }

    private val runtimePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshState()
        val settings = pendingSave ?: return@registerForActivityResult
        if (activityAllowed && notificationsAllowed) requestHealthPermissions(settings)
        else {
            pendingSave = null
            message = "身体活動と通知の権限を Android のアプリ設定で許可してください。"
        }
    }

    private val healthPermissions = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        healthAllowed = granted.containsAll(stepPermissions)
        WakeSync.request(this)
        val settings = pendingSave ?: return@registerForActivityResult
        if (healthAllowed) finishSave(settings)
        else {
            pendingSave = null
            message = "Health Connect で歩数とバックグラウンド読み取りを許可してください。"
        }
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshState()
        // 拒否済みで画面が出ないときは、アプリの設定へ案内する。
        if (!it && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) openAppSettings()
    }

    private val ringtonePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) chosenSound = selectedSound(it.data)?.toString()
    }

    private val exactAlarmPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshState()
        val settings = pendingSave ?: return@registerForActivityResult
        if (exactAllowed) requestUsageAccess(settings)
        else {
            pendingSave = null
            message = "「アラームとリマインダー」の許可が必要です。"
        }
    }

    private val usageAccess = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshState()
        val settings = pendingSave ?: return@registerForActivityResult
        pendingSave = null
        if (usageAllowed) {
            WakeSync.request(this)
            applySettings(settings)
        } else message = "夜のスマホの記録には「使用状況へのアクセス」の許可が必要です。"
    }

    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        requestingInstallPermission = false
        if (!packageManager.canRequestPackageInstalls()) downloadedUpdate = null
        maybeOpenUpdate()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WakeSync.scheduleDaily(this)
        WakeSync.request(this)
        chosenSound = savedInstanceState?.getString("chosen_sound") ?: store.settings.soundUri
        // 新しく起動したとき、ジム中なら運動タブを開いて、開始時刻が残っていることをすぐ見せる。
        tab = savedInstanceState?.getString("tab")?.let { runCatching { Tab.valueOf(it) }.getOrNull() }
            ?: if (gym.running() != null) Tab.EXERCISE else Tab.HOME
        openTabFrom(intent)
        theme = store.preferences.getString("theme_mode", null)
            ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.AUTO
        refreshState()
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        setContent {
            MaterialTheme {
                val state = ui ?: return@MaterialTheme
                var outdoorMinutes by remember { mutableIntStateOf(0) }
                val celebrated = store.preferences.getString("celebrated_date", null)?.let(LocalDate::parse)
                val screen = route(state, celebrated)
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(30_000)
                        refreshState()
                    }
                }
                // ホーム（ここ7日の運動）と運動タブを開いている間は、今日の歩数を数分おきに読み直す。
                LaunchedEffect(tab) {
                    while (tab == Tab.EXERCISE || tab == Tab.HOME) {
                        reloadExercise()
                        delay(180_000)
                    }
                }
                LaunchedEffect(screen, state.phase?.since) {
                    if (screen != Screen.MORNING && screen != Screen.RECOVERY) return@LaunchedEffect
                    while (true) {
                        outdoorMinutes = readOutdoorMinutes(state)
                        delay(30_000)
                    }
                }
                if (!onboarded && !state.settings.enabled) {
                    OnboardingScreen(state.settings, permissionItems(), message) { save(it) }
                    return@MaterialTheme
                }
                // アラームが鳴っている間だけは、ボトムナビを出さずに全画面で表示する。
                if (screen == Screen.ALARM) {
                    state.session?.let { session ->
                        AlarmContent(session, isLate(session)) { WakeService.silence(this@MainActivity, session.id) }
                    }
                    return@MaterialTheme
                }
                BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }
                // ホーム・運動・設定・ボトムナビは同じ配色を使う。自動なら時刻で切り替わる。
                val palette = themePalette(theme, state)
                LaunchedEffect(palette.dark) {
                    val bars = if (palette.dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                CompositionLocalProvider(LocalPalette provides palette) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
                        when (tab) {
                            Tab.HOME -> when (screen) {
                                // 朝の外歩き中は朝のTODOと同じ画面。「閉じる」でホームへ、ホームから戻れる。
                                Screen.MORNING -> if (morningClosed) HomeScreen(state, recentForHome, { tab = Tab.SETTINGS }) {
                                    morningClosed = false
                                } else MorningTodo(onClose = {
                                    MorningLauncher.dismissed(this@MainActivity)
                                    morningClosed = true
                                }, onEnd = ::refreshState)
                                Screen.RECOVERY -> RecoveryScreen(state, outdoorMinutes, ::recordSleepiness)
                                Screen.CELEBRATE -> CelebrateScreen(state) {
                                    store.preferences.edit().putString("celebrated_date", state.now.toLocalDate().toString()).apply()
                                    refreshState()
                                }
                                else -> HomeScreen(state, recentForHome, { tab = Tab.SETTINGS })
                            }
                            Tab.EXERCISE -> ExerciseScreen(exercise, ExerciseActions(
                                onStart = {
                                    runCatching { gym.start() }.onFailure {
                                        Toast.makeText(this@MainActivity, "ジムの開始を保存できませんでした。もう一度押してください。", Toast.LENGTH_LONG).show()
                                    }
                                    reloadExercise()
                                },
                                onFinish = { finishGym(Instant.now()) },
                                onFinishAt = ::finishGym,
                                onMode = { mode ->
                                    activity.setMode(ActivityRules.monday(LocalDate.now()), mode)
                                    reloadExercise()
                                    WakeSync.request(this@MainActivity)
                                },
                                onPlan = { day, plan ->
                                    activity.plan = activity.plan + (day to plan)
                                    reloadExercise()
                                },
                                onChangeEnd = { session, end ->
                                    gym.changeEnd(session.start, end).also { if (it) refreshGymRecords() }
                                },
                                onDelete = { session ->
                                    gym.delete(session.start)
                                    refreshGymRecords()
                                }
                            ))
                            Tab.SETTINGS -> SettingsScreen(state, soundTitle(), chosenSound, missingPermissions(), optionalPermissions(), message, store.sheetUrl, syncStatus, usageAllowed, theme, music, SettingsActions(
                                onBack = { tab = Tab.HOME },
                                onSave = { save(it) },
                                onPickSound = ::chooseSound,
                                onRevert = { report(repository.revert(it), "元に戻しました。") },
                                onFixPermissions = { save(state.settings.copy(enabled = true)) },
                                onOverlay = ::openOverlaySettings,
                                onCamera = ::requestCamera,
                                onTestUrl = ::testSheetUrl,
                                onUsageAccess = { openUsageAccess { startActivity(it) } },
                                onCheckUpdate = { checkAppUpdate(manual = true) },
                                onTheme = { mode ->
                                    theme = mode
                                    store.preferences.edit().putString("theme_mode", mode.name).apply()
                                }
                            ))
                        }
                    }
                    BottomBar(tab) { tab = it }
                }
                }
                val proposal = state.proposal
                if (tab == Tab.HOME && screen == Screen.HOME && proposal != null && proposalDismissed != proposal.id) {
                    ModalBottomSheet(
                        onDismissRequest = { proposalDismissed = proposal.id },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        containerColor = Color(0xFF171C2E)
                    ) {
                        ProposalContent(
                            proposal,
                            onApprove = { proposalDismissed = proposal.id; report(repository.approve(proposal.id), "設定を変更しました。") },
                            onDecline = { proposalDismissed = proposal.id; report(repository.decline(proposal.id), null) }
                        )
                    }
                }
            }
        }
    }

    override fun onStop() {
        // 画面を離れたら同期は取りやめる（回転では続ける）。
        if (!isChangingConfigurations) music.close()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val usageWasAllowed = usageAllowed
        refreshState()
        if (!usageWasAllowed && usageAllowed) WakeSync.request(this)
        checkAppUpdate()
        schedule.ensureDaily()
        GymCheck.restore(this, notifyIfDue = false)
        if (tab == Tab.EXERCISE || tab == Tab.HOME) reloadExercise()
        lifecycleScope.launch {
            val client = healthClient(this@MainActivity)
            healthAvailable = client != null
            healthAllowed = client?.hasStepPermissions() == true
            val grants = healthClient(this@MainActivity, requireBackground = false)?.let {
                runCatching { it.permissionController.getGrantedPermissions() }.getOrNull()
            }
            if (lastHealthGrants != null && grants != lastHealthGrants) WakeSync.request(this@MainActivity)
            lastHealthGrants = grants
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("chosen_sound", chosenSound)
        outState.putString("tab", tab.name)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) maybeOpenUpdate()
    }

    private fun checkAppUpdate(manual: Boolean = false) {
        if (!AppUpdates.enabled || updateJob?.isActive == true || requestingInstallPermission) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!manual && latestUpdateCheck?.let { now - it < 4 * 60 * 60 * 1_000L } == true) return
        latestUpdateCheck = now
        if (manual) Toast.makeText(this, "アプリの更新を確認しています。", Toast.LENGTH_SHORT).show()
        updateJob = lifecycleScope.launch {
            try {
                downloadedUpdate = AppUpdates.downloadLatest(applicationContext)
                if (downloadedUpdate != null) maybeOpenUpdate()
                else if (manual) Toast.makeText(this@MainActivity, "現在のバージョンは最新です。", Toast.LENGTH_SHORT).show()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                android.util.Log.w("WakeSteps", "APK update check failed (${error.javaClass.simpleName}).")
                if (manual) Toast.makeText(this@MainActivity, "アップデートを確認できませんでした。", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun maybeOpenUpdate() {
        val update = downloadedUpdate ?: return
        if (requestingInstallPermission || !hasWindowFocus() || isFinishing || isDestroyed ||
            store.session != null || pendingSave != null
        ) return
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                requestingInstallPermission = true
                Toast.makeText(this, "更新するには WakeSteps からのアプリのインストールを許可してください。", Toast.LENGTH_LONG).show()
                installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } else {
                downloadedUpdate = null
                startActivity(AppUpdates.installerIntent(this, update))
            }
        } catch (_: Exception) {
            requestingInstallPermission = false
            downloadedUpdate = null
            Toast.makeText(this, "アップデートの画面を開けませんでした。", Toast.LENGTH_LONG).show()
        }
    }

    private fun finishGym(end: Instant): Boolean =
        gym.finish(end).also { if (it) refreshGymRecords() else reloadExercise() }

    private fun refreshGymRecords() {
        reloadExercise()
        WakeSync.request(this)
    }

    /**
     * 運動タブとホームの「ここ7日」の値を読み直す。Health Connect を読むのでバックグラウンドで行う。
     * 読み込み中に重ねて呼ばれたら、前の読み込みを止めて新しいほうだけ続ける（記録の操作の直後は最新を出したいため）。
     */
    private fun reloadExercise() {
        exerciseJob?.cancel()
        exerciseJob = lifecycleScope.launch {
            val loaded = try {
                loadExercise(this@MainActivity)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                android.util.Log.w("WakeSteps", "loadExercise failed", error)
                null
            }
            if (loaded != null) exercise = loaded
        }
    }

    /** ホームに出す「ここ7日」。読み込みが終わるまでは、今日すでに数えた値を使う。 */
    private val recentForHome: RecentActivity?
        get() = exercise?.recent ?: activity.cachedRecent(LocalDate.now())

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openTabFrom(intent)
    }

    /** 通知から開いたときは、その通知に関係するタブを開く。 */
    private fun openTabFrom(intent: Intent?) {
        if (intent?.getStringExtra(GymCheck.EXTRA_TAB) == GymCheck.TAB_EXERCISE) tab = Tab.EXERCISE
    }

    override fun onDestroy() {
        store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onDestroy()
    }

    private fun refreshState() {
        ui = loadHome(repository)
        onboarded = store.preferences.getBoolean("onboarded", false)
        exactAllowed = schedule.canSchedule()
        activityAllowed = canStartHealthService(this)
        notificationsAllowed = canNotify(this)
        usageAllowed = PhoneUsage.granted(this)
        overlayAllowed = Settings.canDrawOverlays(this)
        cameraAllowed = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        fullScreenAllowed = Build.VERSION.SDK_INT < 34 ||
            getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }

    private suspend fun readOutdoorMinutes(state: HomeUi): Int {
        val zone = ZoneId.systemDefault()
        val today = state.now.toLocalDate()
        val start = state.phase?.since
            ?: today.atTime(state.settings.wakeTime(today)).atZone(zone).toInstant()
        val end = minOf(Instant.now(), today.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant())
        val perMinute = healthClient(this, requireBackground = false)?.stepsPerMinute(start, end) ?: return 0
        return OutdoorWalk.minutes(perMinute)
    }

    private fun isLate(session: WakeSession) = System.currentTimeMillis() > session.date.atTime(session.scheduledWake)
        .atZone(ZoneId.systemDefault()).plusMinutes(30).toInstant().toEpochMilli()

    private fun testSheetUrl(url: String) {
        if (url.isBlank()) {
            store.saveSheetUrl("")
            syncStatus = "同期を止めました。"
            return
        }
        syncStatus = "接続しています…"
        lifecycleScope.launch {
            val error = WakeSync.test(url)
            if (error == null) {
                store.saveSheetUrl(url)
                WakeSync.request(this@MainActivity)
                syncStatus = "つながりました。保存して同期を始めました。"
            } else syncStatus = error
        }
    }

    private fun recordSleepiness(level: Int) {
        repository.recordSleepiness(LocalDate.now(), level)
    }

    private fun report(result: ChangeResult, success: String?) {
        val text = when (result) {
            ChangeResult.Applied -> success
            is ChangeResult.Rejected -> result.reason
        }
        if (text != null) Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        refreshState()
    }

    private fun permissionItems(): List<PermissionItem> = buildList {
        add(PermissionItem("通知", "アラームと「光を浴びた！」を知らせます", notificationsAllowed))
        add(PermissionItem("身体活動", "歩いているあいだ歩数を数え続けます", activityAllowed))
        add(PermissionItem("Health Connect", "歩数と睡眠の記録を読み、起床と外歩きを判定します", healthAvailable && healthAllowed))
        add(PermissionItem("アラームとリマインダー", "設定した時刻ちょうどに鳴らします", exactAllowed))
        if (PhoneUsage.supported) add(PermissionItem("使用状況へのアクセス", "画面のオン・オフから前夜の最終利用時刻を推定します", usageAllowed))
        add(PermissionItem("ロック画面に全画面で表示", "ロック中でも残り歩数を大きく出します", fullScreenAllowed))
    }

    /** 任意の許可。無くてもアラームは動く（画面の自動表示は通知で代わりにし、顔を洗うは手動チェックになる）。 */
    private fun optionalPermissions(): List<PermissionItem> = listOf(
        PermissionItem("他のアプリの上に表示", "画面を点けたときに朝の手順を出します", overlayAllowed),
        PermissionItem("カメラ", "鏡に映った顔で「顔を洗う」をチェックします。画像は保存しません", cameraAllowed)
    )

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            message = "この端末では「他のアプリの上に表示」の設定画面を開けません。"
        }
    }

    private fun requestCamera() {
        if (cameraAllowed) openAppSettings() else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    private fun openAppSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    private fun missingPermissions(): List<String> = buildList {
        if (!exactAllowed) add("アラームとリマインダー")
        if (!activityAllowed) add("身体活動")
        if (!notificationsAllowed) add("通知")
        if (!healthAvailable) add("Health Connect（バックグラウンド読み取り対応版）")
        else if (!healthAllowed) add("Health Connect の歩数")
        if (!fullScreenAllowed) add("ロック画面に全画面で表示")
        if (PhoneUsage.supported && !usageAllowed) add("使用状況へのアクセス（夜のスマホ）")
    }

    private fun soundTitle(): String = chosenSound?.let {
        RingtoneManager.getRingtone(this, Uri.parse(it))?.getTitle(this)
    } ?: "WakeSteps 標準"

    private fun save(settings: AlarmSettings) {
        message = ""
        if (!settings.enabled) {
            applySettings(settings)
            return
        }
        if (!healthAvailable) {
            message = "バックグラウンド読み取りに対応した Health Connect が必要です。"
            return
        }
        pendingSave = settings
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= 29 && !activityAllowed) add(Manifest.permission.ACTIVITY_RECOGNITION)
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (permissions.isNotEmpty()) runtimePermissions.launch(permissions.toTypedArray())
        else if (notificationsAllowed) requestHealthPermissions(settings)
        else {
            pendingSave = null
            message = "Android のアプリ設定で WakeSteps の通知を許可してください。"
        }
    }

    private fun requestHealthPermissions(settings: AlarmSettings) {
        val permissions = healthClient(this)?.requestedPermissions() ?: stepPermissions
        val asked = store.preferences.getBoolean("optional_health_requested", false)
        if (healthAllowed && asked) finishSave(settings)
        else {
            store.preferences.edit().putBoolean("optional_health_requested", true).apply()
            healthPermissions.launch(if (asked) stepPermissions else permissions)
        }
    }

    private fun finishSave(settings: AlarmSettings) {
        if (Build.VERSION.SDK_INT < 31 || exactAllowed) requestUsageAccess(settings)
        else {
            exactAlarmPermission.launch(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            )
        }
    }

    /** 夜のスマホの記録は必須。許可がなければ使用状況へのアクセスの設定画面を開き、戻ってきたら保存を続ける。 */
    private fun requestUsageAccess(settings: AlarmSettings) {
        if (usageAllowed || !PhoneUsage.supported) {
            pendingSave = null
            applySettings(settings)
        } else openUsageAccess { usageAccess.launch(it) }
    }

    private fun openUsageAccess(launch: (Intent) -> Unit) {
        try {
            launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            try {
                launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                pendingSave = null
                message = "この端末では「使用状況へのアクセス」の設定画面を開けません。"
            }
        }
    }

    private fun applySettings(settings: AlarmSettings) {
        message = when (val result = repository.updateSettings(settings.copy(soundUri = chosenSound))) {
            ChangeResult.Applied -> {
                if (settings.enabled) store.preferences.edit().putBoolean("onboarded", true).apply()
                if (settings.enabled) "保存しました。毎朝のアラームを予約しています。" else "アラームをオフにしました。"
            }
            is ChangeResult.Rejected -> result.reason
        }
        refreshState()
        if (settings.enabled && !fullScreenAllowed && Build.VERSION.SDK_INT >= 34) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun chooseSound() {
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "アラーム音を選ぶ")
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, chosenSound?.let(Uri::parse))
        try {
            ringtonePicker.launch(intent)
        } catch (_: ActivityNotFoundException) {
            message = "この端末ではアラーム音の選択画面を開けません。"
        }
    }

    @Suppress("DEPRECATION")
    private fun selectedSound(data: Intent?): Uri? = if (Build.VERSION.SDK_INT >= 33) {
        data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
    } else {
        data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
    }
}
