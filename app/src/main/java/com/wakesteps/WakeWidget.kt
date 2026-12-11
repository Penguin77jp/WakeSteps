package com.wakesteps

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import java.time.ZonedDateTime

private const val ACTION_TICK = "com.wakesteps.WIDGET_TICK"

/** ホーム画面ウィジェット（朝・昼・夜で自動で切り替わる）。4x2 と 2x2 を1つの provider でまかなう。 */
class WakeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = WidgetUpdater.update(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) {
        super.onAppWidgetOptionsChanged(context, manager, id, options)
        WidgetUpdater.update(context)
    }

    override fun onEnabled(context: Context) = WidgetUpdater.update(context)

    override fun onDisabled(context: Context) = WidgetUpdater.cancelSwitch(context)

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> WidgetUpdater.update(context)
            else -> super.onReceive(context, intent)
        }
    }
}

internal object WidgetUpdater {
    /** 表示を作り直す。ウィジェットが無ければ切り替えのアラームも止める。データがなくても落とさない。 */
    fun update(context: Context) {
        val app = context.applicationContext
        try {
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, WakeWidget::class.java))
            if (ids.isEmpty()) return cancelSwitch(app)
            val now = ZonedDateTime.now()
            val model = runCatching { load(app, now) }.getOrElse {
                Log.w("WakeSteps", "Widget data unavailable", it)
                WidgetRules.build(now, AlarmSettings(), null, 0, 0, emptyList(), null, null)
            }
            ids.forEach { id ->
                runCatching { manager.updateAppWidget(id, views(app, model, manager.getAppWidgetOptions(id))) }
                    .onFailure { Log.w("WakeSteps", "Widget update failed", it) }
            }
            scheduleSwitch(app, model.nextSwitch)
        } catch (error: Exception) {
            Log.w("WakeSteps", "Widget update failed", error)
        }
    }

    private fun load(context: Context, now: ZonedDateTime): WidgetModel {
        val repository = WakeRepository(context)
        val records = repository.dailyRecords()
        return WidgetRules.build(
            now, repository.settings, repository.outdoorPhase, repository.streak,
            records.count { it.success == true },
            repository.lastSevenDays().map { (date, status) -> WidgetRules.dayLabel(date) to status },
            records.firstOrNull { it.date == now.toLocalDate() }, repository.nextWake, WakeStore(context).checklist
        )
    }

    private fun views(context: Context, model: WidgetModel, options: Bundle): RemoteViews {
        val square = build(context, model, wide = false)
        val wide = build(context, model, wide = true)
        if (Build.VERSION.SDK_INT >= 31) {
            return RemoteViews(mapOf(SizeF(110f, 110f) to square, SizeF(250f, 110f) to wide))
        }
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        return if (width >= 200) wide else square
    }

    private fun build(context: Context, model: WidgetModel, wide: Boolean): RemoteViews {
        val pkg = context.packageName
        val views = when (model.mode) {
            WidgetMode.MORNING -> if (wide) RemoteViews(pkg, R.layout.widget_morning_wide).apply {
                setTextViewText(R.id.title, Coach.MORNING_HEADLINE)
                setTextViewText(R.id.sub, model.wokeAt?.let { "${WidgetRules.clock(it)} 起床" } ?: "")
                setTextViewText(R.id.big, "${model.minutes}")
                setTextViewText(R.id.unit, "/ ${model.target}分")
                setProgressBar(R.id.bar, 100, percent(model), false)
                val circles = intArrayOf(R.id.step0, R.id.step1, R.id.step2, R.id.step3)
                val icons = intArrayOf(R.id.icon0, R.id.icon1, R.id.icon2, R.id.icon3)
                val labels = intArrayOf(R.id.label0, R.id.label1, R.id.label2, R.id.label3)
                val glyphs = intArrayOf(R.drawable.widget_ic_sun, R.drawable.widget_ic_face, R.drawable.widget_ic_shirt, R.drawable.widget_ic_walk)
                MorningStep.entries.forEachIndexed { i, step ->
                    val done = step in model.done
                    setImageViewResource(circles[i], if (done) R.drawable.widget_step_on else R.drawable.widget_step_off)
                    setImageViewResource(icons[i], if (done) R.drawable.widget_ic_check else glyphs[i])
                    setInt(icons[i], "setColorFilter", if (done) 0xFF2A1500.toInt() else 0xFF8A5A2B.toInt())
                    setTextViewText(labels[i], Coach.stepLabel(step))
                }
            } else RemoteViews(pkg, R.layout.widget_morning_square).apply {
                setTextViewText(R.id.next, model.nextLabel)
                setTextViewText(R.id.big, "${model.minutes}")
                setTextViewText(R.id.unit, "/ ${model.target}分")
                setImageViewBitmap(R.id.ring, ring(context, percent(model) / 100f))
            }
            WidgetMode.DAY -> if (wide) RemoteViews(pkg, R.layout.widget_day_wide).apply {
                setTextViewText(R.id.big, model.dayBig)
                setTextViewText(R.id.unit, model.dayUnit.orEmpty())
                setViewVisibility(R.id.unit, if (model.dayUnit == null) android.view.View.GONE else android.view.View.VISIBLE)
                val total = model.totalText
                setViewVisibility(R.id.totalLabel, if (total == null) android.view.View.INVISIBLE else android.view.View.VISIBLE)
                setTextViewText(R.id.total, total.orEmpty())
                val dotIds = intArrayOf(R.id.dot0, R.id.dot1, R.id.dot2, R.id.dot3, R.id.dot4, R.id.dot5, R.id.dot6)
                val dayIds = intArrayOf(R.id.day0, R.id.day1, R.id.day2, R.id.day3, R.id.day4, R.id.day5, R.id.day6)
                dotIds.indices.forEach { i ->
                    val (label, kind) = model.dots.getOrNull(i) ?: ("" to DotKind.SOFT)
                    setTextViewText(dayIds[i], label)
                    setImageViewResource(dotIds[i], when (kind) {
                        DotKind.SUCCESS -> R.drawable.widget_dot_success
                        DotKind.PROTECT -> R.drawable.widget_dot_protect
                        DotKind.SOFT -> R.drawable.widget_dot_soft
                    })
                }
                setTextViewText(R.id.walk, model.todayWalk.orEmpty())
                setTextViewText(R.id.next, model.nextWakeLabel.orEmpty())
            } else RemoteViews(pkg, R.layout.widget_day_square).apply {
                setTextViewText(R.id.big, model.dayBig)
                setTextViewText(R.id.unit, model.dayUnit ?: model.dayCaption.orEmpty())
                val total = model.totalText
                setTextViewText(R.id.totalLine, total?.let { "合計 $it" }.orEmpty())
            }
            WidgetMode.NIGHT -> if (wide) RemoteViews(pkg, R.layout.widget_night_wide).apply {
                setTextViewText(R.id.title, model.nightTitle)
                setTextViewText(R.id.time, model.nightTime.orEmpty())
                setTextViewText(R.id.bedtime, model.bedtime?.let { "布団の目安 $it" }.orEmpty())
                setTextViewText(R.id.streak, model.streakText.orEmpty())
            } else RemoteViews(pkg, R.layout.widget_night_square).apply {
                setTextViewText(R.id.title, model.nightTitle)
                setTextViewText(R.id.time, model.nightTime.orEmpty())
                setTextViewText(R.id.bedtime, model.bedtime?.let { "布団の目安 $it" }.orEmpty())
            }
        }
        // 朝は朝のTODO、昼と夜はアプリ（ホーム）を開く。
        views.setOnClickPendingIntent(R.id.widget_root, if (model.mode == WidgetMode.MORNING) todoIntent(context) else openApp(context))
        return views
    }

    private fun percent(model: WidgetModel) = (model.minutes * 100 / model.target.coerceAtLeast(1)).coerceIn(0, 100)

    /** 進捗リング（92dp、太さ9dp）。 */
    private fun ring(context: Context, progress: Float): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (92 * density).toInt()
        val stroke = 9 * density
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        val box = RectF(stroke / 2, stroke / 2, size - stroke / 2, size - stroke / 2)
        paint.color = 0xFFF4DFC5.toInt()
        canvas.drawArc(box, 0f, 360f, false, paint)
        paint.color = 0xFFFF9F45.toInt()
        canvas.drawArc(box, -90f, 360f * progress, false, paint)
        return bitmap
    }

    private fun tick(context: Context, flags: Int) = PendingIntent.getBroadcast(
        context, 7, Intent(context, WakeWidget::class.java).setAction(ACTION_TICK), flags or PendingIntent.FLAG_IMMUTABLE
    )

    /** 朝・昼・夜の切り替わりに合わせて作り直す。厳密でなくてよいので、ウィジェットがあるときだけ予約する。 */
    private fun scheduleSwitch(context: Context, at: ZonedDateTime) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC, at.toInstant().toEpochMilli() + 1_000L, tick(context, PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun cancelSwitch(context: Context) {
        val pending = tick(context, PendingIntent.FLAG_NO_CREATE) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }
}
