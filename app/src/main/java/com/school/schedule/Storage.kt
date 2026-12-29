package com.school.schedule

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class Lesson(
    val number: Int,
    val startTime: String /* HH:mm */,
    val endTime: String,
    val subject: String,
    val room: String = "", // set by hand, overrides the room from the photo
    val date: String = "" // ISO date for which a room change is valid
)

data class Teacher(val subject: String, val initials: String, val name: String, val room: String)

/** Days without school; both dates are inclusive, ISO yyyy-MM-dd. */
data class Holiday(val from: String, val to: String, val name: String)

data class AppSettings(
    val className: String = "7а",
    val shift: Int = 2,
    val studyDays: Set<Int> = setOf(1, 2, 3, 4, 5), // 1 = Monday
    val maxStart: String = "12:00",
    val maxEnd: String = "16:10",
    val defaultLessonMinutes: Int = 40,
    val specialDays: Map<Int, Int> = emptyMap(),
    val theme: Int = 0, // 0 = system, 1 = dark, 2 = light
    val holidays: List<Holiday> = emptyList(),
    val teachers: List<Teacher> = emptyList()
)

class PastLesson(
    val start: String, val end: String, val title: String,
    val room: String, val teacher: String, val changed: Boolean
)

object TimeUtil {
    private val TIME = Regex("""([0-9]{1,2})\s*[:.,：]\s*([0-9]{2})""")

    /** "9:00", "9.00" -> "09:00"; anything that is not a valid time of day -> null. */
    fun normalize(t: String): String? {
        val m = TIME.matchEntire(t.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return null
        return "${h.toString().padStart(2, '0')}:${min.toString().padStart(2, '0')}"
    }

    /** Minutes since midnight, or null if [t] is not a valid time. */
    fun toMinutes(t: String): Int? =
        normalize(t)?.let { it.substring(0, 2).toInt() * 60 + it.substring(3).toInt() }
}

object Storage {
    private const val PREF = "schedule_prefs"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** Redraws widgets after a data change; bumps their state, so no stale Glance session survives. */
    private fun refreshWidgets(context: Context) {
        context.sendBroadcast(Intent(context, WidgetTickReceiver::class.java))
    }

    /**
     * Normalises times, drops lessons with an invalid time or end <= start,
     * sorts by time and renumbers from 1.
     */
    private fun clean(lessons: List<Lesson>): List<Lesson> =
        lessons.mapNotNull { l ->
            val start = TimeUtil.normalize(l.startTime)
            val end = TimeUtil.normalize(l.endTime)
            // Normalised "HH:mm" strings compare in time order.
            if (start == null || end == null || end <= start) null
            else l.copy(startTime = start, endTime = end, subject = l.subject.trim())
        }
            .sortedWith(compareBy<Lesson> { it.startTime }.thenBy { it.endTime })
            .mapIndexed { i, l -> l.copy(number = i + 1) }

    fun isPast(date: String): Boolean = date.isNotEmpty() && date < LocalDate.now().toString()

    /** A room change made by hand is dropped once its date has passed. */
    fun getDay(context: Context, day: Int): List<Lesson> =
        storedDay(context, day).map { if (isPast(it.date)) it.copy(room = "") else it }

    private fun storedDay(context: Context, day: Int): List<Lesson> {
        val arr = try {
            JSONArray(prefs(context).getString("day_$day", null) ?: "[]")
        } catch (_: Exception) {
            return emptyList()
        }
        val list = mutableListOf<Lesson>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                Lesson(
                    o.optInt("number", i + 1),
                    o.optString("startTime"),
                    o.optString("endTime"),
                    o.optString("subject"),
                    o.optString("room"),
                    o.optString("date")
                )
            )
        }
        return clean(list)
    }

    fun saveDay(context: Context, day: Int, list: List<Lesson>) {
        record(context) // keep past days as they were before this change
        val arr = JSONArray()
        // New or edited lessons apply to the coming date of this weekday; untouched ones keep theirs.
        val old = getDay(context, day)
        val today = LocalDate.now()
        val coming = today.plusDays(((day - today.dayOfWeek.value + 7) % 7).toLong()).toString()
        clean(list).map { l ->
            val same = old.firstOrNull { it.startTime == l.startTime && it.subject == l.subject && it.room == l.room }
            l.copy(date = same?.date ?: coming)
        }.forEach { l ->
            arr.put(
                JSONObject()
                    .put("number", l.number)
                    .put("startTime", l.startTime)
                    .put("endTime", l.endTime)
                    .put("subject", l.subject)
                    .put("room", l.room)
                    .put("date", l.date)
            )
        }
        prefs(context).edit().putString("day_$day", arr.toString()).apply()
        record(context)
        refreshWidgets(context)
    }

    fun deleteDay(context: Context, day: Int) {
        record(context)
        prefs(context).edit().remove("day_$day").apply()
        record(context)
        refreshWidgets(context)
    }

    /**
     * Writes down what was taught on each date up to today. Past dates are written once,
     * today is refreshed on every call.
     */
    @Synchronized
    fun record(context: Context) {
        val sp = prefs(context)
        val settings = getSettings(context)
        val today = LocalDate.now()
        var date = try {
            LocalDate.parse(sp.getString("recorded", null) ?: today.toString())
        } catch (_: Exception) {
            today
        }
        if (date.isBefore(today.minusDays(60))) date = today.minusDays(60)
        val edit = sp.edit()
        while (!date.isAfter(today)) {
            val key = "hist_$date"
            if (date == today || !sp.contains(key)) {
                val day = date.dayOfWeek.value
                val lessons = if (day in settings.studyDays && holidayOn(settings, date) == null) {
                    storedDay(context, day)
                } else emptyList()
                if (lessons.isEmpty()) {
                    if (date == today) edit.remove(key)
                } else {
                    val arr = JSONArray()
                    for (l in lessons) {
                        val info = Rooms.info(l, settings, date.toString())
                        arr.put(
                            JSONObject().put("start", l.startTime).put("end", l.endTime).put("title", info.title)
                                .put("room", info.room).put("teacher", info.teacher).put("changed", info.changed)
                        )
                    }
                    edit.putString(key, arr.toString())
                }
            }
            date = date.plusDays(1)
        }
        edit.putString("recorded", today.toString()).apply()
    }

    /** Recorded days, newest first. */
    fun history(context: Context): List<Pair<LocalDate, List<PastLesson>>> =
        prefs(context).all.mapNotNull { (key, value) ->
            if (!key.startsWith("hist_") || value !is String) return@mapNotNull null
            try {
                val arr = JSONArray(value)
                LocalDate.parse(key.removePrefix("hist_")) to List(arr.length()) {
                    val o = arr.getJSONObject(it)
                    PastLesson(
                        o.optString("start"), o.optString("end"), o.optString("title"),
                        o.optString("room"), o.optString("teacher"), o.optBoolean("changed")
                    )
                }
            } catch (_: Exception) {
                null
            }
        }.sortedByDescending { it.first }

    fun getSettings(context: Context): AppSettings {
        val sp = prefs(context)
        val def = AppSettings()
        // The typed getters throw ClassCastException if the stored type differs.
        fun string(key: String): String? = try { sp.getString(key, null) } catch (_: Exception) { null }
        fun int(key: String): Int? = try {
            if (sp.contains(key)) sp.getInt(key, 0) else null
        } catch (_: Exception) { null }

        val days = string("study_days")
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.filter { it in 1..7 }
            ?.toSet()

        val special = mutableMapOf<Int, Int>()
        try {
            val obj = JSONObject(string("special_days") ?: "{}")
            obj.keys().forEach { k ->
                val day = k.toIntOrNull()
                val minutes = obj.optInt(k, 0)
                if (day != null && day in 1..7 && minutes > 0) special[day] = minutes
            }
        } catch (_: Exception) {
        }

        val holidays = mutableListOf<Holiday>()
        try {
            val arr = JSONArray(string("holidays") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                holidays.add(Holiday(o.optString("from"), o.optString("to"), o.optString("name")))
            }
        } catch (_: Exception) {
        }

        val teachers = mutableListOf<Teacher>()
        try {
            val arr = JSONArray(string("teachers") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                teachers.add(Teacher(o.optString("subject"), o.optString("initials"), o.optString("name"), o.optString("room")))
            }
        } catch (_: Exception) {
        }

        return AppSettings(
            className = string("class_name") ?: def.className,
            shift = int("shift")?.takeIf { it in 1..2 } ?: def.shift,
            studyDays = days ?: def.studyDays,
            maxStart = string("max_start")?.let { TimeUtil.normalize(it) } ?: def.maxStart,
            maxEnd = string("max_end")?.let { TimeUtil.normalize(it) } ?: def.maxEnd,
            defaultLessonMinutes = int("lesson_minutes")?.takeIf { it > 0 } ?: def.defaultLessonMinutes,
            specialDays = special,
            theme = int("theme")?.takeIf { it in 0..2 } ?: 0,
            holidays = holidays,
            teachers = teachers
        )
    }

    fun saveSettings(context: Context, s: AppSettings) {
        val obj = JSONObject()
        s.specialDays.forEach { (k, v) -> obj.put(k.toString(), v) }
        val free = JSONArray()
        s.holidays.forEach { free.put(JSONObject().put("from", it.from).put("to", it.to).put("name", it.name)) }
        val staff = JSONArray()
        s.teachers.forEach {
            staff.put(JSONObject().put("subject", it.subject).put("initials", it.initials).put("name", it.name).put("room", it.room))
        }
        prefs(context).edit()
            .putString("teachers", staff.toString())
            .putString("holidays", free.toString())
            .putString("study_days", s.studyDays.sorted().joinToString(","))
            .putString("class_name", s.className)
            .putInt("shift", s.shift)
            .putString("max_start", TimeUtil.normalize(s.maxStart) ?: s.maxStart)
            .putString("max_end", TimeUtil.normalize(s.maxEnd) ?: s.maxEnd)
            .putInt("lesson_minutes", s.defaultLessonMinutes)
            .putString("special_days", obj.toString())
            .putInt("theme", s.theme)
            .apply()
        refreshWidgets(context)
    }

    /** First study day strictly after [today]; wraps around the week (may be [today] itself). */
    fun nextStudyDay(today: Int, days: Set<Int>): Int? {
        var d = today
        repeat(7) {
            d = if (d >= 7) 1 else d + 1
            if (d in days) return d
        }
        return null
    }

    fun holidayOn(s: AppSettings, date: LocalDate): Holiday? {
        val day = date.toString() // ISO dates compare in date order
        return s.holidays.firstOrNull { day >= it.from && day <= it.to }
    }

    /** First date after [today] that is a study weekday and not a holiday. */
    fun nextStudyDate(s: AppSettings, today: LocalDate): LocalDate? =
        (1L..400L).map { today.plusDays(it) }
            .firstOrNull { it.dayOfWeek.value in s.studyDays && holidayOn(s, it) == null }

    fun lessonMinutesForDay(s: AppSettings, day: Int): Int = s.specialDays[day] ?: s.defaultLessonMinutes
}

fun dayName(d: Int): String = when (d) {
    1 -> "Пн"
    2 -> "Вт"
    3 -> "Ср"
    4 -> "Чт"
    5 -> "Пт"
    6 -> "Сб"
    else -> "Вс"
}
