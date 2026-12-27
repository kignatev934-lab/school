package com.school.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.dp
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

class ScheduleWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settings = Storage.getSettings(context)
        val today = LocalDate.now().dayOfWeek.value
        val isStudy = today in settings.studyDays
        val lessons = if (isStudy) Storage.getDay(context, today) else emptyList()
        val now = LocalTime.now()

        var status = "Сегодня выходной 🎉"
        var detail = "Отдыхай"
        var nextText = ""
        var finished = false

        if (isStudy) {
            if (lessons.isEmpty()) {
                status = "Нет расписания на сегодня"
                detail = "Открой приложение и загрузи фото"
            } else {
                var current: Lesson? = null
                var next: Lesson? = null
                var mins = 0L
                var isBreak = false

                for (i in lessons.indices) {
                    val l = lessons[i]
                    val st = LocalTime.parse(l.startTime)
                    val en = LocalTime.parse(l.endTime)
                    if (now in st..en) {
                        current = l; next = lessons.getOrNull(i + 1)
                        mins = Duration.between(now, en).toMinutes(); break
                    } else if (now < st) {
                        next = l; mins = Duration.between(now, st).toMinutes()
                        isBreak = true; break
                    }
                }
                if (current == null && next == null) finished = true

                when {
                    current != null -> {
                        status = "Сейчас: ${current.subject}"
                        detail = "До конца: $mins мин (${current.endTime})"
                        nextText = next?.let { "Дальше: ${it.subject} в ${it.startTime}" } ?: "Последний урок"
                    }
                    isBreak && next != null -> {
                        status = "Перемена"
                        detail = "Следующий: ${next.subject} в ${next.startTime}"
                        nextText = "Через $mins мин"
                    }
                    finished -> {
                        status = "Уроки закончены 🎉"
                        detail = "Хорошего отдыха!"
                    }
                }
            }
        }

        val nextDay = Storage.nextStudyDay(today, settings.studyDays)
        val preview = if (finished && nextDay != null) {
            val nl = Storage.getDay(context, nextDay)
            if (nl.isNotEmpty()) "Завтра: ${nl.first().subject} в ${nl.first().startTime}"
            else "Завтра расписание не загружено"
        } else ""

        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(Color(0xFF1E293B)))
                    .padding(12.dp)
                    .clickable(actionStartActivity<MainActivity>())
            ) {
                Text("${settings.className} • ${dayName(today)}",
                    style = TextStyle(color = ColorProvider(Color(0xFF94A3B8)), fontWeight = FontWeight.Medium))
                Text(status,
                    style = TextStyle(color = ColorProvider(Color.White), fontWeight = FontWeight.Bold))
                Text(detail,
                    style = TextStyle(color = ColorProvider(Color(0xFFE2E8F0))))
                if (nextText.isNotEmpty())
                    Text(nextText, style = TextStyle(color = ColorProvider(Color(0xFF38BDF8))))
                if (preview.isNotEmpty())
                    Text(preview, style = TextStyle(color = ColorProvider(Color(0xFF94A3B8))))
            }
        }
    }
}



class ScheduleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScheduleWidget()
}

class WidgetTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { ScheduleWidget().updateAll(context) } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { WidgetScheduler.start(context) }
}

object WidgetScheduler {
    fun start(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(context, 100,
            Intent(context, WidgetTickReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.setInexactRepeating(AlarmManager.RTC, System.currentTimeMillis() + 60_000, 60_000, pi)
    }
}
