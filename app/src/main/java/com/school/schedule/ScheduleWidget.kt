package com.school.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.layout.height
import androidx.glance.layout.Box
import androidx.glance.appwidget.AndroidRemoteViews
import android.widget.RemoteViews
import androidx.glance.layout.width
import androidx.glance.layout.Spacer
import androidx.glance.layout.Row
import androidx.glance.layout.Alignment
import androidx.glance.ImageProvider
import androidx.glance.currentState
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime

private val Cream = Color(0xFFFAF9F5)
private val Terracotta = Color(0xFFC96442)
private val Ink = Color(0xFF3D3929)
private val Muted = Color(0xFF77705F)

private class Palette(val ink: Color, val muted: Color, val background: Int, val snow: Int)

private fun palette(context: Context): Palette {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val theme = Storage.getSettings(context).theme
    return if (theme == 1 || (theme == 0 && night))
        Palette(Color(0xFFF0EEE6), Color(0xFFB7B2A5), R.drawable.widget_background_dark, R.layout.widget_snow_dark)
    else Palette(Ink, Muted, R.drawable.widget_background, R.layout.widget_snow_light)
}

/** Bumped on every tick so that a running Glance session recomposes. */
private val TickKey = longPreferencesKey("tick")

private data class WidgetModel(
    val header: String,
    val title: String,
    val big: String = "",
    val caption: String = "",
    val first: String = "",
    val second: String = "",
    val teacher: String = ""
)

private fun duration(minutes: Int): String = when {
    minutes < 60 -> "$minutes мин"
    minutes % 60 == 0 -> "${minutes / 60} ч"
    else -> "${minutes / 60} ч ${minutes % 60} мин"
}

private fun name(l: Lesson, s: AppSettings): String = Rooms.info(l, s).title

/** "Англ, каб. 27", with a warning sign if the room is unusual. */
private fun withRoom(l: Lesson, s: AppSettings): String {
    val info = Rooms.info(l, s)
    if (info.room.isEmpty()) return info.title
    return "${info.title}, ${if (info.changed) "⚠ " else ""}каб. ${info.room}"
}

private fun preview(context: Context, today: LocalDate, settings: AppSettings): String {
    val date = Storage.nextStudyDate(settings, today) ?: return ""
    val day = date.dayOfWeek.value
    val label = if (date == today.plusDays(1)) "Завтра"
    else "${dayName(day)}, ${longDate(date)}"
    val first = Storage.getDay(context, day).firstOrNull()
        ?: return "$label: расписание не загружено"
    return "$label с ${first.startTime}: ${name(first, settings)}"
}

private fun buildModel(context: Context, now: LocalDateTime): WidgetModel {
    val settings = Storage.getSettings(context)
    val today = now.dayOfWeek.value
    val header = "${settings.className} • ${dayName(today)}"

    val date = now.toLocalDate()
    val holiday = Storage.holidayOn(settings, date)
    if (holiday != null) {
        return WidgetModel(header, if (holiday.from == holiday.to) "Сегодня праздник" else "Сегодня каникулы", first = preview(context, date, settings))
    }
    if (today !in settings.studyDays) {
        return WidgetModel(header, "Сегодня выходной", first = preview(context, date, settings))
    }
    val lessons = Storage.getDay(context, today)
    if (lessons.isEmpty()) {
        return WidgetModel(header, "Нет расписания", first = "Открой приложение и загрузи фото")
    }

    val time = now.hour * 60 + now.minute
    fun start(l: Lesson) = TimeUtil.toMinutes(l.startTime) ?: 0
    fun end(l: Lesson) = TimeUtil.toMinutes(l.endTime) ?: 0

    val current = lessons.firstOrNull { time >= start(it) && time < end(it) }
    val next = lessons.firstOrNull { start(it) > time }
    val previous = lessons.lastOrNull { end(it) <= time }

    return when {
        current != null -> WidgetModel(
            "$header • сейчас ${current.number}-й",
            withRoom(current, settings),
            duration(end(current) - time),
            "до конца (${current.endTime})",
            if (Rooms.info(current, settings).changed) "⚠ Другой кабинет!"
            else if (next == null) "Это последний урок"
            else "Перемена: ${duration(maxOf(0, start(next) - end(current)))}",
            next?.let { "${it.startTime} ${withRoom(it, settings)}" } ?: "",
            Rooms.info(current, settings).teacher
        )
        next != null -> WidgetModel(
            header,
            if (previous == null) "Скоро уроки"
            else "Перемена ${duration(start(next) - end(previous))}",
            duration(start(next) - time),
            "до урока",
            "Дальше: ${withRoom(next, settings)}",
            "${next.startTime} – ${next.endTime}",
            Rooms.info(next, settings).teacher
        )
        else -> WidgetModel(header, "Уроки закончены", first = preview(context, date, settings))
    }
}

class ScheduleWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { WidgetContent() }
    }
}

@Composable
private fun WidgetContent() {
    currentState(TickKey) // subscribes this composable to ticks
    val model = buildModel(LocalContext.current, LocalDateTime.now())
    val colors = palette(LocalContext.current)

    val context = LocalContext.current
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(ImageProvider(colors.background))
            .clickable(actionStartActivity<MainActivity>())
    ) {
        AndroidRemoteViews(
            RemoteViews(context.packageName, colors.snow),
            GlanceModifier.fillMaxSize()
        )
        Column(GlanceModifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Line(model.header, colors.muted, 12)
            Spacer(GlanceModifier.height(2.dp))
            Line(model.title, colors.ink, 18, FontWeight.Bold)
            Line(model.teacher, colors.muted, 12)
            if (model.big.isNotEmpty()) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        model.big,
                        style = TextStyle(color = ColorProvider(Terracotta), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    )
                    Spacer(GlanceModifier.width(6.dp))
                    Line(model.caption, colors.muted, 12)
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            Line(model.first, colors.ink, 13, FontWeight.Medium)
            Line(model.second, colors.muted, 13)
        }
    }
}

@Composable
private fun Line(text: String, color: Color, size: Int, weight: FontWeight = FontWeight.Normal) {
    if (text.isEmpty()) return
    Text(
        text,
        style = TextStyle(color = ColorProvider(color), fontSize = size.sp, fontWeight = weight),
        maxLines = 1
    )
}

class ScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScheduleWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetScheduler.start(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // Runs every updatePeriodMillis too, which restores the alarm if it was lost.
        WidgetScheduler.start(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetScheduler.stop(context)
    }
}

class WidgetTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                Storage.record(app)
                val widget = ScheduleWidget()
                GlanceAppWidgetManager(app).getGlanceIds(ScheduleWidget::class.java).forEach { id ->
                    updateAppWidgetState(app, id) { it[TickKey] = System.currentTimeMillis() }
                    widget.update(app, id)
                }
            } catch (e: Exception) {
                android.util.Log.w("ScheduleWidget", "Widget update failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Boot, app update, and manual time / time zone changes. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                WidgetScheduler.start(context)
                // Redraw now instead of waiting for the first alarm.
                context.sendBroadcast(Intent(context, WidgetTickReceiver::class.java))
            }
        }
    }
}

object WidgetScheduler {
    private const val REQUEST = 100
    private const val MINUTE = 60_000L

    private fun tickIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST,
        Intent(context, WidgetTickReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /**
     * Schedules a tick about once a minute while at least one widget exists. Safe to call repeatedly.
     * Inexact and non-wakeup, so it needs no permission and does not wake a sleeping phone.
     */
    fun start(context: Context) {
        val ids = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, ScheduleWidgetReceiver::class.java))
        if (ids.isEmpty()) {
            stop(context)
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val nextMinute = (System.currentTimeMillis() / MINUTE + 1) * MINUTE
        am.setInexactRepeating(AlarmManager.RTC, nextMinute, MINUTE, tickIntent(context))
    }

    fun stop(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(tickIntent(context))
    }
}
