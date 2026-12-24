package com.wakesteps

import android.content.Context
import com.wakesteps.ui.AlarmActions
import java.time.LocalDate

/** アラームの画面の操作を、端末の保存先とサービスにつなぐ。 */
internal fun alarmActions(context: Context, store: WakeStore, session: WakeSession) = AlarmActions(
    onSilence = { WakeService.silence(context, session.id) },
    onCode = { format, value ->
        val ok = EntranceCode.matches(store.entranceHash, format, value)
        if (ok) WakeService.scanned(context, session.id, System.currentTimeMillis())
        ok
    },
    onFallback = {
        if (store.startFallback(session.id, System.currentTimeMillis())) WakeService.refresh(context, session.id)
    },
    onRest = { WakeService.rest(context, session.id) },
    onScannerOpened = { store.scannerAt = System.currentTimeMillis() }
)

internal fun restLeft(store: WakeStore): Int = RestRules.remaining(store.restDates, LocalDate.now())

/**
 * 支度の時間（鳴り始めから30分）を過ぎて、軽い動きやボタンでは静かにしない状態か。
 * 歩数を読む許可がない端末では、歩いて静かにできないので、今までどおり音を止められるようにする。
 */
internal fun mustWalk(context: Context, session: WakeSession, now: Long = System.currentTimeMillis()): Boolean =
    session.overdue(now) && canStartHealthService(context)
