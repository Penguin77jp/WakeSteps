package com.wakesteps.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.wakesteps.Coach
import com.wakesteps.FaceGate
import com.wakesteps.LightGate
import com.wakesteps.MorningFlow
import com.wakesteps.MorningRoutine
import com.wakesteps.MorningService
import com.wakesteps.MorningStep
import com.wakesteps.WakeService
import com.wakesteps.WakeSession
import com.wakesteps.alarmActions
import com.wakesteps.SleepLog
import com.wakesteps.WakeRepository
import com.wakesteps.WakeStore
import com.wakesteps.WidgetUpdater
import com.wakesteps.openDeadline
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private val Ground = Color(0xFFFFF4E4)
private val Ink = Color(0xFF2B2118)
private val Soft = Color(0xFF6B5A49)
private val Track = Color(0xFFF4DFC5)
private val Orange = Color(0xFFFF9F45)
private val Border = Color(0xFFF0DCC4)
private val Current = Color(0xFFB4530A)
private val Pending = Color(0xFFE5B98A)
private val PendingIcon = Color(0xFF8A5A2B)
private val OnOrange = Color(0xFF2A1500)
private val FaceGuide = Color(0xFFFFD27A)

private fun filled(path: String): ImageVector = ImageVector.Builder(
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black)).build()

private val SunIcon = filled("M12,7c-2.76,0 -5,2.24 -5,5s2.24,5 5,5 5,-2.24 5,-5 -2.24,-5 -5,-5zM2,13h2c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1H2c-0.55,0 -1,0.45 -1,1s0.45,1 1,1zM20,13h2c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1h-2c-0.55,0 -1,0.45 -1,1s0.45,1 1,1zM11,2v2c0,0.55 0.45,1 1,1s1,-0.45 1,-1V2c0,-0.55 -0.45,-1 -1,-1s-1,0.45 -1,1zM11,20v2c0,0.55 0.45,1 1,1s1,-0.45 1,-1v-2c0,-0.55 -0.45,-1 -1,-1s-1,0.45 -1,1z")
private val FaceIcon = filled("M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8zM9,9.5m-1.5,0a1.5,1.5 0,1 1,3 0a1.5,1.5 0,1 1,-3 0M15,9.5m-1.5,0a1.5,1.5 0,1 1,3 0a1.5,1.5 0,1 1,-3 0M12,17.5c2.33,0 4.31,-1.46 5.11,-3.5H6.89c0.8,2.04 2.78,3.5 5.11,3.5z")
private val ShirtIcon = filled("M16,3l-4,2 -4,-2 -5,3 2,5 3,-1v10h8V10l3,1 2,-5z")
private val DoorIcon = filled("M14,6v15H3v-2h2V3h9v1h5v15h2v2h-4V6H14zM10,11v2h2v-2H10z")
private val StepWalkIcon = filled("M13.5,5.5c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM9.8,8.9L7,23h2.1l1.8,-8 2.1,2v6h2v-7.5l-2.1,-2 0.6,-3C14.8,12 16.8,13 19,13v-2c-1.9,0 -3.5,-1 -4.3,-2.4l-1,-1.6c-0.4,-0.6 -1,-1 -1.7,-1 -0.3,0 -0.5,0.1 -0.8,0.1L6,8.3V13h2V9.6l1.8,-0.7")
private val FilledCheck = filled("M9,16.2L4.8,12l-1.4,1.4L9,19 21,7l-1.4,-1.4z")

private fun icon(step: MorningStep) = when (step) {
    MorningStep.CURTAIN -> SunIcon
    MorningStep.FACE -> FaceIcon
    MorningStep.CLOTHES -> ShirtIcon
    MorningStep.ENTRANCE -> DoorIcon
    MorningStep.OUTSIDE -> StepWalkIcon
}

/**
 * 朝のTODO。支度で静かになってから、外歩きの達成か正午まで出す。次の1つだけを大きく、残りを下に小さく出す。
 * ロック画面の上の専用画面と、アプリ内の朝の画面で共通。
 * 起床から30分を過ぎたあとは、何か操作したら「起きてる」と同じ応答になり、二度寝の確認は解除される。
 */
@Composable
fun MorningTodo(onClose: () -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    val store = remember { WakeStore(context) }
    val repository = remember { WakeRepository(context) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ }
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val phase = remember(tick) { store.outdoorPhase }
    val session = remember(tick) { store.session }
    val saved = remember(tick) { store.checklist }
    // 外歩きを達成して終わったときだけ、全部済みを少し見せてから閉じる。正午や二度寝の鳴らし直しではすぐ閉じる。
    val reached = phase == null && session == null &&
        remember(tick) { repository.dailyRecords().firstOrNull { it.date == LocalDate.now() }?.outdoorReachedAt != null }
    val done = if (reached) MorningStep.entries.toSet() else saved
    val nowTime = remember(tick) { LocalTime.now() }
    val deadline = remember(tick) {
        val zone = java.time.ZoneId.systemDefault()
        val (date, scheduled) = phase?.let { it.date to it.scheduled } ?: session?.let { it.date to it.scheduledAt(zone) }
            ?: return@remember null
        openDeadline(date, scheduled, zone, java.time.Instant.now())
    }
    val over = phase == null && session == null
    LaunchedEffect(over) { if (over) { if (reached) delay(1_200); onEnd() } }
    BackHandler(onBack = onClose)

    var chosen by remember { mutableStateOf<MorningStep?>(null) }
    val current = chosen?.takeIf { it !in done } ?: MorningRoutine.next(done) ?: MorningStep.OUTSIDE
    val target = phase?.target ?: store.settings.outdoorMin
    val minutes = phase?.minutes ?: session?.walked ?: 0
    /** [seen] は顔を検出したとき。布団の中でもできるほかのチェックは、活動として数えない。 */
    fun check(step: MorningStep, seen: Boolean = false) {
        MorningFlow.answer(context)
        if (seen) store.session?.let { WakeService.active(context, it.id) } ?: MorningFlow.activity(context)
        store.checkStep(step)
        chosen = null
        tick++
        WidgetUpdater.update(context)
        MorningService.sync(context)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ground)) {
        val fits = maxHeight >= 600.dp && LocalDensity.current.fontScale <= 1.3f
        Column(
            Modifier.fillMaxSize().safeDrawingPadding()
                .then(if (fits) Modifier else Modifier.verticalScroll(rememberScrollState()))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(clock(nowTime), color = Soft, fontSize = 12.sp)
                    Text(
                        if (current == MorningStep.OUTSIDE && phase != null)
                            "${clock(phase.since.atZone(java.time.ZoneId.systemDefault()).toLocalTime())} 起床"
                        else "外歩き $minutes / ${target}分",
                        color = Soft, fontSize = 12.sp
                    )
                }
                deadline?.let {
                    Text(
                        Coach.deadlineText(it.atZone(java.time.ZoneId.systemDefault()).toLocalTime()),
                        color = Soft, fontSize = 12.sp
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(Coach.GREETING, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(Coach.MORNING_HEADLINE, color = Soft, fontSize = 15.sp)
            }
            Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Track)) {
                Box(Modifier.fillMaxWidth((minutes / target.toFloat()).coerceIn(0f, 1f)).height(8.dp).clip(CircleShape).background(Orange))
            }
            Box(
                (if (fits) Modifier.weight(1f) else Modifier.heightIn(min = 320.dp)).fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp)).background(Color.White).border(1.dp, Border, RoundedCornerShape(18.dp))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.then(if (fits) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (current) {
                        MorningStep.CURTAIN -> CurtainCard { check(MorningStep.CURTAIN) }
                        MorningStep.FACE -> FaceCard { seen -> check(MorningStep.FACE, seen) }
                        MorningStep.CLOTHES -> {
                            StepHead(MorningStep.CLOTHES)
                            Button(onClick = { check(MorningStep.CLOTHES) }, colors = accentButton(DayPalette)) {
                                Text(Coach.CLOTHES_BUTTON, fontWeight = FontWeight.Bold)
                            }
                        }
                        MorningStep.ENTRANCE -> session?.let { EntranceCard(it, store) }
                        MorningStep.OUTSIDE -> {
                            ProgressRing(minutes / target.toFloat(), Orange, Track, 140.dp, 12.dp) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("$minutes", color = Ink, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                                    Text("/ ${target}分", color = Soft, fontSize = 13.sp)
                                }
                            }
                            Text(Coach.stepHint(MorningStep.OUTSIDE), color = Soft, fontSize = 14.sp)
                            if (MorningStep.ENTRANCE in done && phase != null) {
                                val sleepiness = remember(tick) {
                                    repository.dailyRecords().firstOrNull { it.date == LocalDate.now() }?.sleepiness
                                }
                                if (sleepiness == null) SleepinessCard(DayPalette) {
                                    MorningFlow.answer(context)
                                    repository.recordSleepiness(LocalDate.now(), it)
                                    tick++
                                } else {
                                    // 眠気に答えたあと、同じ場所に眠った時刻を1問だけ聞く。
                                    val log = remember { SleepLog(context) }
                                    remember(tick) { log.question() }?.let { question ->
                                        SleepQuestionCard(question, DayPalette) {
                                            MorningFlow.answer(context)
                                            log.answer(question, it)
                                            tick++
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                MorningStep.entries.forEach { step ->
                    StepDot(step, done = step in done, current = step == current) {
                        MorningFlow.answer(context)
                        if (step !in done) chosen = step
                    }
                }
            }
            OutlinedButton(
                onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Pending)
            ) { Text(Coach.CLOSE, color = Ink) }
        }
    }
}

@Composable
private fun StepHead(step: MorningStep) {
    Icon(icon(step), contentDescription = null, tint = Orange, modifier = Modifier.size(64.dp))
    Text(Coach.stepTitle(step), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Coach.stepHint(step).takeIf { it.isNotEmpty() }?.let {
        Text(it, color = Soft, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StepDot(step: MorningStep, done: Boolean, current: Boolean, onClick: () -> Unit) {
    val label = Coach.stepLabel(step)
    Column(
        Modifier.clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 4.dp)
            .semantics { contentDescription = label + if (done) "、済み" else "" },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val ring = when {
            done -> Modifier.background(Orange, CircleShape)
            current -> Modifier.border(3.dp, Current, CircleShape)
            else -> Modifier.border(1.5.dp, Pending, CircleShape)
        }
        Box(Modifier.size(32.dp).then(ring), contentAlignment = Alignment.Center) {
            Icon(
                if (done) FilledCheck else icon(step), contentDescription = null, modifier = Modifier.size(18.dp),
                tint = when { done -> OnOrange; current -> Current; else -> PendingIcon }
            )
        }
        Text(label, color = if (current) Current else Soft, fontSize = 11.sp, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
    }
}

/** 光センサーで部屋の明るさを見て、80lux以上が2.5秒続いたら自動でチェック。センサーのない端末だけ手動。 */
@Composable
private fun CurtainCard(onPass: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(SensorManager::class.java) }
    val sensor = remember { manager?.getDefaultSensor(Sensor.TYPE_LIGHT) }
    var lux by remember { mutableFloatStateOf(0f) }
    StepHead(MorningStep.CURTAIN)
    if (sensor == null) {
        Button(onClick = onPass, colors = accentButton(DayPalette)) { Text("できた", fontWeight = FontWeight.Bold) }
        return
    }
    val gate = remember { LightGate() }
    DisposableEffect(sensor) {
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                lux = event.values[0]
                gate.onLux(lux, SystemClock.elapsedRealtime())
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { manager.unregisterListener(listener) }
    }
    // センサーは値が変わらないとイベントが来ないので、続いた時間はタイマーで見る。
    LaunchedEffect(gate) {
        while (true) {
            delay(250)
            if (gate.passed(SystemClock.elapsedRealtime())) { onPass(); break }
        }
    }
    val level = (lux / LightGate.LUX).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Coach.BRIGHTNESS, color = Soft, fontSize = 12.sp)
            Text("${lux.toInt()} lux", color = Soft, fontSize = 12.sp)
        }
        Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Track)
            .semantics { contentDescription = "${Coach.BRIGHTNESS} ${(level * 100).toInt()}%" }) {
            Box(Modifier.fillMaxWidth(level).height(10.dp).clip(CircleShape).background(Orange))
        }
    }
}

/** 玄関のコードを読む。読むと起床が済んで「外へ」に進む。読めないときと、コードを登録していないときは、続けて歩いて終える。 */
@Composable
private fun EntranceCard(session: WakeSession, store: WakeStore) {
    val context = LocalContext.current
    val actions = alarmActions(context, store, session)
    var scanning by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    if (session.fallback) {
        val remaining = (session.goal - session.steps).coerceAtLeast(0)
        ProgressRing(session.steps / session.goal.toFloat(), Orange, Track, 140.dp, 12.dp) {
            Column(
                Modifier.semantics { contentDescription = "あと${remaining}分" },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("あと", color = Soft, fontSize = 13.sp)
                Text("$remaining", color = Ink, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                Text("分", color = Soft, fontSize = 13.sp)
            }
        }
        Text(Coach.alarmFallbackHint(session.goal), color = Soft, fontSize = 14.sp, textAlign = TextAlign.Center)
        if (store.entranceHash == null) Text(Coach.ALARM_NO_CODE, color = Soft, fontSize = 12.sp, textAlign = TextAlign.Center)
        return
    }
    if (scanning) {
        ScannerPanel(
            onCode = { format, value -> wrong = !actions.onCode(format, value) },
            modifier = Modifier.fillMaxWidth(), textColor = Ink
        )
        if (wrong) Text(Coach.ALARM_WRONG_CODE, color = Current, fontSize = 14.sp, textAlign = TextAlign.Center)
    } else {
        StepHead(MorningStep.ENTRANCE)
        Button(onClick = { scanning = true }, colors = accentButton(DayPalette)) {
            Text(Coach.CAMERA_BUTTON, fontWeight = FontWeight.Bold)
        }
    }
    TextButton(onClick = actions.onFallback) { Text(Coach.ALARM_FALLBACK_BUTTON, color = Soft) }
}

/** 外カメラを鏡に向けて、映った自分の顔を端末の中だけで検出する。画像は保存しない。[onPass] には、顔を検出したかを渡す。 */
@Composable
private fun FaceCard(onPass: (seen: Boolean) -> Unit) {
    val context = LocalContext.current
    var cameraOn by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) cameraOn = true else denied = true
    }
    // 画面を離れたらカメラを止める。
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) cameraOn = false }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (cameraOn && !unavailable) {
        FaceCamera(
            onPass = { cameraOn = false; onPass(true) },
            onUnavailable = { cameraOn = false; unavailable = true }
        )
        Text(Coach.CAMERA_GUIDE, color = Ink, fontSize = 14.sp, textAlign = TextAlign.Center)
        Text("画像は保存しません", color = Soft, fontSize = 12.sp)
        return
    }
    StepHead(MorningStep.FACE)
    if (unavailable) {
        Button(onClick = { onPass(false) }, colors = accentButton(DayPalette)) { Text("できた", fontWeight = FontWeight.Bold) }
        return
    }
    Button(
        onClick = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cameraOn = true
            else permission.launch(Manifest.permission.CAMERA)
        },
        colors = accentButton(DayPalette)
    ) { Text(Coach.CAMERA_BUTTON, fontWeight = FontWeight.Bold) }
    if (denied) {
        OutlinedButton(onClick = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }) { Text("設定を開く", color = Ink) }
    }
}

@Composable
private fun FaceCamera(onPass: () -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val executor: ExecutorService = Executors.newSingleThreadExecutor()
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).build()
        )
        val gate = FaceGate()
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            try {
                val camera = future.get()
                provider = camera
                if (!camera.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) return@addListener onUnavailable()
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    .also { it.setAnalyzer(executor) { image -> analyze(image, detector, gate, onPass) } }
                camera.unbindAll()
                camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (error: Exception) {
                onUnavailable()
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            provider?.unbindAll()
            executor.shutdown()
            detector.close()
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(14.dp))) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width * 0.62f
            val h = size.height * 0.6f
            drawOval(
                FaceGuide, Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h),
                style = Stroke(3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 14f)))
            )
        }
    }
}

/** 1フレームを調べる。画像は保存せず、ImageProxy は必ず閉じる。 */
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
private fun analyze(proxy: ImageProxy, detector: FaceDetector, gate: FaceGate, onPass: () -> Unit) {
    val media = proxy.image
    if (media == null) {
        proxy.close()
        return
    }
    try {
        val rotation = proxy.imageInfo.rotationDegrees
        detector.process(InputImage.fromMediaImage(media, rotation))
            .addOnSuccessListener { faces ->
                val face = faces.maxByOrNull { it.boundingBox.width() }
                val luma = face?.let { meanLuma(proxy, it.boundingBox, rotation) } ?: 0f
                if (gate.onFrame(face != null, luma)) onPass()
            }
            .addOnCompleteListener { proxy.close() }
    } catch (error: Exception) {
        proxy.close()
    }
}

/** 顔の枠の中の平均輝度（0〜255）。向きを直した座標の枠を、センサーのままの Y プレーンの座標に直して数える。 */
private fun meanLuma(proxy: ImageProxy, box: android.graphics.Rect, rotation: Int): Float {
    val plane = proxy.planes[0]
    val buffer = plane.buffer
    val uw = if (rotation % 180 == 0) proxy.width else proxy.height
    val uh = if (rotation % 180 == 0) proxy.height else proxy.width
    val a = FaceGate.toSensor(box.left.coerceIn(0, uw - 1), box.top.coerceIn(0, uh - 1), uw, uh, rotation)
    val b = FaceGate.toSensor(box.right.coerceIn(0, uw - 1), box.bottom.coerceIn(0, uh - 1), uw, uh, rotation)
    val x0 = minOf(a.first, b.first).coerceIn(0, proxy.width - 1)
    val x1 = maxOf(a.first, b.first).coerceIn(0, proxy.width - 1)
    val y0 = minOf(a.second, b.second).coerceIn(0, proxy.height - 1)
    val y1 = maxOf(a.second, b.second).coerceIn(0, proxy.height - 1)
    var sum = 0L
    var count = 0
    var y = y0
    while (y <= y1) {
        var x = x0
        while (x <= x1) {
            val index = y * plane.rowStride + x * plane.pixelStride
            if (index < buffer.limit()) { sum += buffer.get(index).toInt() and 0xFF; count++ }
            x += 4
        }
        y += 4
    }
    return if (count == 0) 0f else sum.toFloat() / count
}
