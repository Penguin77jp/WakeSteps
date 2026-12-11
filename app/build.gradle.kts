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
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Android Studio のプレビュー用。debug ビルドだけに入れ、配布するアプリには含めない。
    debugImplementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
