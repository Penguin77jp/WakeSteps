package com.wakesteps

import android.content.Context
import android.os.UserManager
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException

internal val readSteps = HealthPermission.getReadPermission(StepsRecord::class)
internal val readSleep = HealthPermission.getReadPermission(SleepSessionRecord::class)
internal const val readHistory = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
val stepPermissions = setOf(readSteps, HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND)

fun HealthConnectClient.requestedPermissions(): Set<String> = buildSet {
    addAll(stepPermissions)
    add(readSleep)
    if (features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
        HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    ) add(readHistory)
}

fun healthClient(context: Context, requireBackground: Boolean = true): HealthConnectClient? {
    if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return null
    if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return null
    return try {
        HealthConnectClient.getOrCreate(context).takeIf {
            !requireBackground || it.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }
    } catch (error: IllegalStateException) {
        Log.w("WakeSteps", "Health Connect unavailable", error)
        null
    }
}

suspend fun HealthConnectClient.hasStepPermissions(requireBackground: Boolean = true): Boolean = try {
    val granted = permissionController.getGrantedPermissions()
    if (requireBackground) granted.containsAll(stepPermissions) else readSteps in granted
} catch (error: Exception) {
    if (error is CancellationException) throw error
    Log.w("WakeSteps", "Could not check Health Connect permissions", error)
    false
}

/** アプリが求める Health Connect の許可がすべてそろっているか。 */
suspend fun HealthConnectClient.hasAllPermissions(): Boolean = try {
    permissionController.getGrantedPermissions().containsAll(requestedPermissions())
} catch (error: Exception) {
    if (error is CancellationException) throw error
    Log.w("WakeSteps", "Could not check Health Connect permissions", error)
    false
}

/**
 * 裏で調べる用。確かめられない（ロック解除前、Health Connect が使えない・答えない）ときは null。
 * 起動時の画面と違い、外れたとは扱わない。
 */
internal suspend fun backgroundHealthGrant(context: Context): Boolean? = try {
    if (!context.getSystemService(UserManager::class.java).isUserUnlocked ||
        HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE
    ) null else {
        val client = HealthConnectClient.getOrCreate(context)
        // 起動時の画面と同じく、バックグラウンドで読めない端末は許可なしと数える。
        client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE &&
            client.permissionController.getGrantedPermissions().containsAll(client.requestedPermissions())
    }
} catch (error: Exception) {
    if (error is CancellationException) throw error
    Log.w("WakeSteps", "Could not check Health Connect permissions", error)
    null
}

suspend fun HealthConnectClient.stepsSince(startedAt: Long): Long? {
    val start = Instant.ofEpochMilli(startedAt)
    val now = Instant.now()
    if (now <= start) return 0
    return stepsBetween(start, now)
}

internal suspend fun HealthConnectClient.stepsBetween(start: Instant, end: Instant): Long? =
    try {
        aggregate(
            AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(start, end))
        )[StepsRecord.COUNT_TOTAL] ?: 0
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        Log.w("WakeSteps", "Could not read steps from Health Connect", error)
        null
    }

/** [start] から1分刻みの歩数。データのない分は0。最後の1分に満たない端数は含めない。 */
internal suspend fun HealthConnectClient.stepsPerMinute(start: Instant, end: Instant): List<Long>? {
    val size = Duration.between(start, end).toMinutes().toInt()
    if (size <= 0) return emptyList()
    return try {
        val result = MutableList(size) { 0L }
        aggregateGroupByDuration(
            AggregateGroupByDurationRequest(
                setOf(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(start, start.plus(Duration.ofMinutes(size.toLong()))),
                Duration.ofMinutes(1)
            )
        ).forEach { group ->
            val index = Duration.between(start, group.startTime).toMinutes().toInt()
            if (index in 0 until size) result[index] = group.result[StepsRecord.COUNT_TOTAL] ?: 0
        }
        result
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        Log.w("WakeSteps", "Could not read per-minute steps from Health Connect", error)
        null
    }
}
