package com.wakesteps

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.SleepClassifyEvent
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.resume

/**
 * Sleep API の出来事を直近3日分だけ持つ。約10分おきに書くので、ほかの画面が読み直さないよう別のファイルにする。
 */
internal class SleepEvents(context: Context) {
    private val preferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("sleep_events", Context.MODE_PRIVATE)

    fun segmentStarts(): List<Instant> = read("segments").map { Instant.ofEpochMilli(it.getLong("start")) }

    fun guesses(): List<SleepGuess> =
        read("guesses").map { SleepGuess(Instant.ofEpochMilli(it.getLong("time")), it.getInt("confidence")) }

    fun addSegments(segments: List<Pair<Long, Long>>) = add("segments", "end", segments.map { (start, end) ->
        JSONObject().put("start", start).put("end", end)
    })

    fun addGuesses(guesses: List<Pair<Long, Int>>) = add("guesses", "time", guesses.map { (time, confidence) ->
        JSONObject().put("time", time).put("confidence", confidence)
    })

    private fun read(key: String): List<JSONObject> = runCatching {
        JSONArray(preferences.getString(key, "[]")).objects()
    }.getOrDefault(emptyList())

    private fun add(key: String, timeKey: String, rows: List<JSONObject>) = synchronized(lock) {
        if (rows.isEmpty()) return@synchronized
        val oldest = System.currentTimeMillis() - Duration.ofDays(KEEP_DAYS).toMillis()
        val kept = (read(key) + rows).filter { it.getLong(timeKey) >= oldest }.distinctBy { it.toString() }
        preferences.edit().putString(key, JSONArray(kept).toString()).apply()
    }

    companion object {
        const val KEEP_DAYS = 3L
        private val lock = Any()
    }
}

/**
 * Google Play 開発者サービスの Sleep API への登録（Android 10以降、身体活動の許可を使う。録音はしない）。
 * 使えない端末や登録の失敗は記録に残すだけで、ほかの動きは止めない。
 */
internal object SleepApi {
    /** 登録する。結果はあとから届き、記録してから [done] を呼ぶ（登録しないときはすぐ呼ぶ）。 */
    fun sync(context: Context, done: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT < 29) return done()
        // 再起動後の最初のロック解除までは、開発者サービスが使えないことがある。解除後の起動の知らせでやり直す。
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return done()
        if (!WakeStore(context).settings.enabled) {
            unsubscribe(context)
            return done()
        }
        if (context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            // 許可がない間に届かないのは故障ではないので、戻って登録できた時刻から数え直す。
            GuardStore(context).clearSleep()
            return done()
        }
        val app = context.applicationContext
        fun failed(error: Exception) {
            Log.w("WakeSteps", "Sleep API に登録できませんでした。", error)
            val reason = SleepFailure.of((error as? ApiException)?.statusCode, error is SecurityException)
            GuardStore(app).sleepFailed(reason, Instant.now())
        }
        try {
            ActivityRecognition.getClient(context)
                .requestSleepSegmentUpdates(receiver(context), SleepSegmentRequest.getDefaultSleepSegmentRequest())
                .addOnSuccessListener {
                    // 返事を待つ間にアラームがオフになっていたら、記録を残さない。
                    if (WakeStore(app).settings.enabled) GuardStore(app).sleepRegistered(Instant.now())
                    done()
                }
                .addOnFailureListener {
                    failed(it)
                    done()
                }
        } catch (error: Exception) {
            failed(error)
            done()
        }
    }

    /** [sync] して、結果が記録されるまで待つ。呼ぶ側で待つ時間を区切る。 */
    suspend fun register(context: Context) = suspendCancellableCoroutine { waiting ->
        sync(context) { if (waiting.isActive) waiting.resume(Unit) }
    }

    fun unsubscribe(context: Context) {
        if (Build.VERSION.SDK_INT < 29) return
        GuardStore(context).clearSleep()
        try {
            ActivityRecognition.getClient(context).removeSleepSegmentUpdates(receiver(context))
                .addOnFailureListener { Log.w("WakeSteps", "Sleep API の登録を外せませんでした。", it) }
        } catch (error: Exception) {
            Log.w("WakeSteps", "Sleep API の登録を外せませんでした。", error)
        }
    }

    /** 出来事は Intent に追記されて届くので、書き換えられる PendingIntent にする（宛先は明示している）。 */
    private fun receiver(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, SleepReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    )
}

/** Sleep API の出来事を受け取る。再起動（ロック解除後）とアプリの更新のあとは登録し直す。 */
class SleepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SleepApi.sync(context)
            return
        }
        try {
            if (SleepSegmentEvent.hasEvents(intent) || SleepClassifyEvent.hasEvents(intent)) {
                GuardStore(context).sleepReceived(Instant.now())
                GuardCheck.dataReceived(context)
            }
            val events = SleepEvents(context)
            if (SleepSegmentEvent.hasEvents(intent)) {
                events.addSegments(SleepSegmentEvent.extractEvents(intent)
                    .filter { it.status != SleepSegmentEvent.STATUS_NOT_DETECTED }
                    .map { it.startTimeMillis to it.endTimeMillis })
            }
            if (SleepClassifyEvent.hasEvents(intent)) {
                events.addGuesses(SleepClassifyEvent.extractEvents(intent).map { it.timestampMillis to it.confidence })
            }
        } catch (error: Exception) {
            Log.w("WakeSteps", "Sleep API の出来事を読めませんでした。", error)
        }
    }
}
