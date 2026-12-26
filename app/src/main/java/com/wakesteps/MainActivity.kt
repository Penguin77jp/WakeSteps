package com.wakesteps

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import com.wakesteps.ui.PermissionGate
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
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

private const val REGISTERING = "登録しています…"

class MainActivity : ComponentActivity() {
    private val store by lazy { WakeStore(this) }
    private val schedule by lazy { AlarmSchedule(this) }
    private val repository by lazy { WakeRepository(this) }
    private var lastHealthGrants: Set<String>? = null
    private val music: MusicSyncModel by viewModels()
    private var ui by mutableStateOf<HomeUi?>(null)
    private var needs by mutableStateOf<List<Pair<Need, Boolean>>>(emptyList())
    private var healthAllowed by mutableStateOf(false)
    private var healthChecked by mutableStateOf(false)
    private var usageAllowed by mutableStateOf(false)
    private var asking: Need? = null
    private var askedAt = 0L
    private val refusals = mutableMapOf<Need, Int>()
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
    private val guard by lazy { GuardStore(this) }
    private var sleepLine by mutableStateOf(SleepLine(""))
    private var sleepNote by mutableStateOf("")
    private var proposalDismissed by mutableStateOf<String?>(null)
    private var updateJob: kotlinx.coroutines.Job? = null
    private var latestUpdateCheck: Long? = null
    private var downloadedUpdate: java.io.File? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshState() }

    private val runtimePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refreshState()
        if (!granted) openIfBlocked()
    }

    private val healthPermissions = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) {
        WakeSync.request(this)
        lifecycleScope.launch {
            refreshHealth()
            if (!healthAllowed) openIfBlocked()
        }
    }

    private val ringtonePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) chosenSound = selectedSound(it.data)?.toString()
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
        // Sleep API の登録の返事やデータは、あとから届く。
        guard.preferences.registerOnSharedPreferenceChangeListener(listener)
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
                // また鳴ったあとは、閉じていた朝のTODOをもう一度出す。
                LaunchedEffect(screen) { if (screen == Screen.ALARM) morningClosed = false }
                // アラームが鳴っている間だけは、ボトムナビを出さずに全画面で表示する。許可が欠けていても止められるように先に見る。
                if (screen == Screen.ALARM) {
                    state.session?.let { session ->
                        AlarmContent(session, isLate(session), remember(state.now) { restLeft(store) },
                            store.entranceHash != null, alarmActions(this@MainActivity, store, session))
                    }
                    return@MaterialTheme
                }
                // ホーム・運動・設定・ボトムナビは同じ配色を使う。自動なら時刻で切り替わる。
                val palette = themePalette(theme, state)
                // すべての許可が済むまで、ほかの画面は出さない。
                val gated = needs.any { !it.second }
                val onboarding = !gated && !onboarded && !state.settings.enabled
                val dark = palette.dark && !onboarding
                LaunchedEffect(dark) {
                    val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                if (gated) {
                    // Health Connect を調べ終わるまでは、許可済みでも一瞬この画面が出ないように待つ。
                    if (healthChecked) PermissionGate(needs, palette, ::ask) { open(listOf(Permissions.appInfo(this@MainActivity))) }
                    else Box(Modifier.fillMaxSize().background(palette.background))
                    return@MaterialTheme
                }
                if (onboarding) {
                    OnboardingScreen(state.settings, message, ::applySettings)
                    return@MaterialTheme
                }
                BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }
                CompositionLocalProvider(LocalPalette provides palette) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
                        when (tab) {
                            Tab.HOME -> when (screen) {
                                // 朝の外歩き中は朝のTODOと同じ画面。「閉じる」でホームへ、ホームから戻れる。
                                Screen.MORNING -> if (morningClosed) HomeScreen(state, recentForHome, { tab = Tab.SETTINGS }, onSleptAgain = ::answerSleptAgain, onSleepAnswer = { answerSleep(state, it) }, onSkip = ::skipWake, onMorning = {
                                    morningClosed = false
                                }) else MorningTodo(onClose = {
                                    MorningLauncher.dismissed(this@MainActivity)
                                    morningClosed = true
                                }, onEnd = ::refreshState)
                                Screen.RECOVERY -> RecoveryScreen(state, outdoorMinutes, ::recordSleepiness) { answerSleep(state, it) }
                                Screen.CELEBRATE -> CelebrateScreen(state) {
                                    store.preferences.edit().putString("celebrated_date", state.now.toLocalDate().toString()).apply()
                                    refreshState()
                                }
                                else -> HomeScreen(state, recentForHome, { tab = Tab.SETTINGS }, onSleptAgain = ::answerSleptAgain,
                                    onSleepAnswer = { answerSleep(state, it) }, onSkip = ::skipWake)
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
                            Tab.SETTINGS -> SettingsScreen(state, soundTitle(), chosenSound, message, store.sheetUrl, syncStatus, usageAllowed, theme, music, store.entranceHash != null, sleepLine, sleepNote, SettingsActions(
                                onBack = { tab = Tab.HOME },
                                onSave = ::applySettings,
                                onPickSound = ::chooseSound,
                                onRevert = { report(repository.revert(it), "元に戻しました。") },
                                onTestUrl = ::testSheetUrl,
                                onRegisterSleep = ::registerSleep,
                                onCheckUpdate = { checkAppUpdate(manual = true) },
                                onTheme = { mode ->
                                    theme = mode
                                    store.preferences.edit().putString("theme_mode", mode.name).apply()
                                },
                                onNightEnabled = { repository.nightEnabled = it; refreshState() },
                                onPrep = { repository.prepManual = it; refreshState() },
                                onEntrance = { format, value ->
                                    // 読み取り中にアラームが始まっていたら、登録しない。
                                    val locked = store.session != null
                                    if (!locked) store.entranceHash = EntranceCode.hash(format, value)
                                    val text = if (locked) Coach.ENTRANCE_LOCKED else "玄関のコードを登録しました。"
                                    Toast.makeText(this@MainActivity, text, Toast.LENGTH_SHORT).show()
                                    refreshState()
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
                            proposal, state.shortSleep,
                            onApprove = { proposalDismissed = proposal.id; report(repository.approve(proposal.id), "設定を変更しました。") },
                            onDecline = { proposalDismissed = proposal.id; report(repository.decline(proposal.id), null) }
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        GuardCheck.appVisible = true
    }

    override fun onStop() {
        GuardCheck.appVisible = false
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
        sleepNote = ""
        GuardCheck.requestFromApp(this)
        GymCheck.restore(this, notifyIfDue = false)
        if (tab == Tab.EXERCISE || tab == Tab.HOME) reloadExercise()
        lifecycleScope.launch {
            refreshHealth()
            val grants = healthClient(this@MainActivity, requireBackground = false)?.let {
                runCatching { it.permissionController.getGrantedPermissions() }.getOrNull()
            }
            if (lastHealthGrants != null && grants != lastHealthGrants) {
                WakeSync.request(this@MainActivity)
                // 一部だけ許可されたら、残り（バックグラウンドなど）はまた確認の画面で求められる。
                refusals.remove(Need.HEALTH)
            }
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
        if (!AppUpdates.enabled || updateJob?.isActive == true) return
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
        // インストールの許可は起動時の許可の画面で求める。許可されるまで待つ。
        if (!hasWindowFocus() || isFinishing || isDestroyed || store.session != null ||
            !packageManager.canRequestPackageInstalls()
        ) return
        try {
            downloadedUpdate = null
            startActivity(AppUpdates.installerIntent(this, update))
        } catch (_: Exception) {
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
        when (intent?.getStringExtra(GymCheck.EXTRA_TAB)) {
            GymCheck.TAB_EXERCISE -> tab = Tab.EXERCISE
            GuardCheck.TAB_SETTINGS -> tab = Tab.SETTINGS
        }
    }

    override fun onDestroy() {
        store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
        guard.preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onDestroy()
    }

    private fun refreshState() {
        ui = loadHome(repository)
        onboarded = store.preferences.getBoolean("onboarded", false)
        usageAllowed = PhoneUsage.granted(this)
        needs = Permissions.check(this, healthAllowed)
        sleepLine = GuardRules.sleepLine(
            guard.sleep, ZonedDateTime.now(), Duration.ofMillis(android.os.SystemClock.elapsedRealtime()),
            Build.VERSION.SDK_INT >= 29, store.settings.enabled
        )
    }

    private fun registerSleep() {
        if (sleepNote == REGISTERING) return
        sleepNote = REGISTERING
        lifecycleScope.launch {
            val answered = withTimeoutOrNull(10_000) { SleepApi.register(applicationContext) } != null
            refreshState()
            sleepNote = when {
                !answered -> "返事に時間がかかっています。少し待ってから、もう一度見てください。"
                guard.sleep.failure != null -> "登録できませんでした。"
                else -> "登録しました。データが届くと「受信中」に変わります。"
            }
            GuardCheck.requestFromApp(this@MainActivity)
        }
    }

    private suspend fun refreshHealth() {
        healthAllowed = healthClient(this)?.hasAllPermissions() == true
        healthChecked = true
        refreshState()
    }

    /** 許可を1つ求める。確認のダイアログ、Health Connect、設定画面のどれかを開く。 */
    private fun ask(need: Need) {
        asking = need
        askedAt = android.os.SystemClock.elapsedRealtime()
        val runtime = need.runtime
        val health = if (need == Need.HEALTH) healthClient(this) else null
        when {
            // 2回断られるとOSがダイアログを出さなくなることがある。行き止まりにならないよう、設定画面で求める。
            (refusals[need] ?: 0) >= 2 -> open(Permissions.settings(this, need))
            runtime != null && checkSelfPermission(runtime) != PackageManager.PERMISSION_GRANTED -> runtimePermission.launch(runtime)
            health != null -> runCatching { healthPermissions.launch(health.requestedPermissions()) }
                .onFailure { open(Permissions.settings(this, need)) }
            else -> open(Permissions.settings(this, need))
        }
    }

    /** 何度か断ったあとはダイアログが出ずにすぐ返ってくる。そのときだけ設定画面を開く。 */
    private fun openIfBlocked() {
        val need = asking ?: return
        refusals[need] = (refusals[need] ?: 0) + 1
        if (android.os.SystemClock.elapsedRealtime() - askedAt < 1_500) open(Permissions.settings(this, need))
    }

    private fun open(intents: List<Intent>) {
        if (intents.none { runCatching { startActivity(it) }.isSuccess })
            Toast.makeText(this, "設定画面を開けませんでした。", Toast.LENGTH_LONG).show()
    }

    private suspend fun readOutdoorMinutes(state: HomeUi): Int {
        val zone = ZoneId.systemDefault()
        val today = state.now.toLocalDate()
        val start = state.phase?.countFrom
            ?: today.atTime(state.settings.wakeTime(today)).atZone(zone).toInstant()
        val end = minOf(Instant.now(), today.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant())
        val perMinute = healthClient(this, requireBackground = false)?.stepsPerMinute(start, end) ?: return 0
        return OutdoorWalk.minutes(perMinute)
    }

    private fun isLate(session: WakeSession) =
        pastSuccessDeadline(session.date, session.scheduledWake, ZoneId.systemDefault(), Instant.now())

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

    private fun answerSleptAgain(value: Boolean) {
        repository.recordSleptAgain(LocalDate.now(), value)
        refreshState()
    }

    private fun answerSleep(state: HomeUi, answer: SleepAnswer) {
        val question = state.sleepQuestion ?: return
        MorningFlow.answer(this)
        repository.answerSleep(question, answer)
        refreshState()
    }

    /** 次の起床を1回だけ鳴らさない（[skip] が false なら元に戻す）。 */
    private fun skipWake(date: LocalDate, skip: Boolean) {
        val today = LocalDate.now()
        if (skip) report(repository.skipWake(date), Coach.skipTitle(date, today) + "。")
        else report(repository.unskipWake(date), Coach.skipUndone(date, today))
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

    private fun soundTitle(): String = chosenSound?.let {
        RingtoneManager.getRingtone(this, Uri.parse(it))?.getTitle(this)
    } ?: "WakeSteps 標準"

    private fun applySettings(settings: AlarmSettings) {
        message = when (val result = repository.updateSettings(settings.copy(soundUri = chosenSound))) {
            ChangeResult.Applied -> {
                if (settings.enabled) store.preferences.edit().putBoolean("onboarded", true).apply()
                if (settings.enabled) "保存しました。毎朝のアラームを予約しています。" else "アラームをオフにしました。"
            }
            is ChangeResult.Rejected -> result.reason
        }
        refreshState()
        // オフにしたら、残った知らせをすぐ消す。
        GuardCheck.requestFromApp(this)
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
