import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val sheetUrl = localProperties.getProperty("SHEET_URL", "").trim()
    .replace("\\", "\\\\").replace("\"", "\\\"")
val releaseCode = providers.gradleProperty("wakestepsVersionCode").orNull?.toInt() ?: 1
val updateRepository = providers.gradleProperty("wakestepsUpdateRepository").orNull.orEmpty()
require(updateRepository.isEmpty() || updateRepository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))

android {
    namespace = "com.wakesteps"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "com.wakesteps"
        minSdk = 26
        targetSdk = 36
        versionCode = releaseCode
        versionName = if (releaseCode == 1) "1.0" else "1.0.$releaseCode"
        buildConfigField("String", "SHEET_URL", "\"$sheetUrl\"")
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$updateRepository\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 単体テストでは android.jar の org.json は動かないので、本物を入れる。
    testImplementation("org.json:json:20250517")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // 朝の手順の「顔を洗う」。外カメラで鏡に映った顔を端末内で検出する（画像は保存しない）。
    val camerax = "1.5.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // 玄関のコード（QR・バーコード）を読む。端末に同梱するモデルで、画像は保存しない。
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // 眠った時刻の推定（Sleep API）。身体活動の許可だけを使い、録音はしない。
    implementation("com.google.android.gms:play-services-location:21.4.0")
    // Android Studio のプレビュー用。debug ビルドだけに入れ、配布するアプリには含めない。
    debugImplementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
