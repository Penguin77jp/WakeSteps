package com.wakesteps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class UpdateFileProvider : FileProvider()

internal object AppUpdates {
    private const val APK_NAME = "WakeSteps.apk"
    private const val MAX_APK_BYTES = 100L * 1024 * 1024
    private val assetHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    val enabled: Boolean get() = BuildConfig.UPDATE_REPOSITORY.isNotEmpty()

    suspend fun downloadLatest(context: Context): File? = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext null
        val repository = BuildConfig.UPDATE_REPOSITORY
        val latest = get(URL("https://api.github.com/repos/$repository/releases/latest"), setOf("api.github.com")) { response ->
            JSONObject(response.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } ?: return@withContext null
        val tag = latest.getString("tag_name")
        val version = releaseVersion(tag) ?: return@withContext null
        if (version <= BuildConfig.VERSION_CODE) {
            File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() }
            return@withContext null
        }
        val assets = latest.getJSONArray("assets").objects()
        val asset = assets.singleOrNull { it.optString("name") == APK_NAME && it.optString("state") == "uploaded" }
            ?: error("The release does not contain an APK.")
        val apkUrl = "https://github.com/$repository/releases/download/$tag/$APK_NAME"
        check(asset.getString("browser_download_url").equals(apkUrl, ignoreCase = true)) { "Unexpected APK URL." }
        val size = asset.getLong("size")
        val sha = asset.getString("digest")
        check(size in 1..MAX_APK_BYTES && sha.matches(Regex("sha256:[a-f0-9]{64}"))) { "Unexpected APK metadata." }

        val dir = File(context.cacheDir, "updates")
        check(dir.isDirectory || dir.mkdirs()) { "Could not create the APK cache." }
        val apk = File(dir, "$version.apk")
        if (apk.isFile && apk.length() == size && apk.inputStream().use { it.copyAndHash(size) } == sha &&
            samePackage(context, apk, version)
        ) return@withContext apk

        val temporary = File.createTempFile("download-", ".apk", dir)
        try {
            val digest = get(URL(apkUrl), assetHosts) { response ->
                response.inputStream.use { input -> temporary.outputStream().use { input.copyAndHash(size, it) } }
            }
            check(digest == sha && samePackage(context, temporary, version)) { "APK verification failed." }
            if (apk.exists()) check(apk.delete()) { "Could not replace the cached APK." }
            check(temporary.renameTo(apk)) { "Could not save the verified APK." }
        } finally {
            temporary.delete()
        }
        dir.listFiles()?.filter { it != apk }?.forEach { it.delete() }
        apk
    }

    fun installerIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    internal fun releaseVersion(tag: String): Int? =
        Regex("apk-([1-9][0-9]*)").matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull()

    private suspend fun <T> get(url: URL, allowedHosts: Set<String>, read: suspend (HttpURLConnection) -> T): T? {
        var target = url
        repeat(5) {
            coroutineContext.ensureActive()
            check(target.protocol == "https" && target.host in allowedHosts && target.userInfo == null)
            val connection = target.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "WakeSteps/${BuildConfig.VERSION_NAME}")
                when (val status = connection.responseCode) {
                    200 -> return read(connection)
                    301, 302, 303, 307, 308 -> target = URL(target, checkNotNull(connection.getHeaderField("Location")))
                    404 -> return null
                    else -> error("GitHub returned HTTP $status.")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many GitHub redirects.")
    }

    private suspend fun InputStream.copyAndHash(size: Long, output: java.io.OutputStream? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = read(buffer)
            if (count < 0) break
            copied += count
            check(copied <= size) { "APK exceeds its published size." }
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        check(copied == size) { "Incomplete APK download." }
        return "sha256:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    @Suppress("DEPRECATION")
    private fun samePackage(context: Context, apk: File, version: Int): Boolean {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val manager = context.packageManager
        val candidate = manager.getPackageArchiveInfo(apk.path, flags) ?: return false
        val candidateVersion = if (Build.VERSION.SDK_INT >= 28) candidate.longVersionCode else candidate.versionCode.toLong()
        if (candidate.packageName != context.packageName || candidateVersion != version.toLong()) return false
        val installed = manager.getPackageInfo(context.packageName, flags)
        val expected = installed.signers()
        return expected.isNotEmpty() && candidate.signers() == expected
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.signers() =
        if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners.orEmpty().toSet() else signatures.orEmpty().toSet()
}
