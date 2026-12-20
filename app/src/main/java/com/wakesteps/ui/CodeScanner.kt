package com.wakesteps.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.wakesteps.Coach
import com.wakesteps.WakeStore
import kotlinx.coroutines.delay
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * QR コードやバーコードを読むカメラ。端末の中だけで読み取り、画像は保存しない。
 * カメラの許可がないときは許可のボタン、カメラを使えないときは案内を出す。
 */
@Composable
internal fun ScannerPanel(
    onCode: (format: Int, value: String) -> Unit,
    modifier: Modifier = Modifier,
    textColor: Color = Color(0xFFF3F1EA)
) {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var denied by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) }
    var resumed by remember { mutableStateOf(true) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        denied = !ok
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val open = allowed && !unavailable && resumed
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            unavailable -> Text(Coach.ALARM_NO_CAMERA, color = textColor, fontSize = 14.sp, textAlign = TextAlign.Center)
            !allowed -> {
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text(Coach.ALARM_ALLOW_CAMERA) }
                if (denied) OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("設定を開く", color = textColor) }
            }
            open -> BarcodeCamera(onCode, onUnavailable = { unavailable = true })
        }
    }
}

@Composable
private fun BarcodeCamera(onCode: (Int, String) -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    // 同じコードを続けて拾っても、1.5秒は同じ値を無視する。
    val last = remember { arrayOf<Pair<String, Long>?>(null) }
    DisposableEffect(owner) {
        val executor: ExecutorService = Executors.newSingleThreadExecutor()
        val scanner = BarcodeScanning.getClient()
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
                    .also {
                        it.setAnalyzer(executor) { image ->
                            analyze(image, scanner) { format, value ->
                                val now = SystemClock.elapsedRealtime()
                                val before = last[0]
                                if (before == null || before.first != value || now - before.second > 1_500L) {
                                    last[0] = value to now
                                    onCode(format, value)
                                }
                            }
                        }
                    }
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
            scanner.close()
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp))) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
    }
}

/** 1フレームを調べる。画像は保存せず、ImageProxy は必ず閉じる。 */
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
private fun analyze(proxy: ImageProxy, scanner: BarcodeScanner, onCode: (Int, String) -> Unit) {
    val media = proxy.image
    if (media == null) {
        proxy.close()
        return
    }
    try {
        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { codes ->
                codes.firstNotNullOfOrNull { code -> code.rawValue?.let { code.format to it } }?.let { (format, value) ->
                    onCode(format, value)
                }
            }
            .addOnCompleteListener { proxy.close() }
    } catch (error: Exception) {
        proxy.close()
    }
}
