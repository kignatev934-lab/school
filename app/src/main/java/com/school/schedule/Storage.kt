package com.school.schedule

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Lesson(
    val number: Int,
    val startTime: String,
    val endTime: String,
    val subject: String
)

data class AppSettings(
    val className: String = "7а",
    val shift: Int = 2,
    val studyDays: Set<Int> = setOf(1, 2, 3, 4, 5),
    val maxStart: String = "12:00",
    val maxEnd: String = "16:10",
    val defaultLessonMinutes: Int = 40,
    val specialDays: Map<Int, Int> = emptyMap()
)

object Storage {
    private const val PREF = "schedule_prefs"

    fun getDay(context: Context, day: Int): List<Lesson> {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(sp.getString("day_$day", "[]") ?: "[]")
        val list = mutableListOf<Lesson>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(Lesson(
                o.optInt("number", i + 1),
                o.optString("startTime"),
                o.optString("endTime"),
                o.optString("subject")
            ))
        }
        return list.sortedBy { it.startTime }
    }

    fun saveDay(context: Context, day: Int, lessons: List<Lesson>) {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray()
        lessons.forEachIndexed { idx, l ->
            arr.put(JSONObject()
                .put("number", idx + 1)
                .put("startTime", l.startTime)
                .put("endTime", l.endTime)
                .put("subject", l.subject))
        }
        sp.edit().putString("day_$day", arr.toString()).apply()
    }

    fun deleteDay(context: Context, day: Int) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove("day_$day").apply()
    }

    fun getSettings(context: Context): AppSettings {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val days = (sp.getString("study_days", "1,2,3,4,5") ?: "1,2,3,4,5")
            .split(",").mapNotNull { it.toIntOrNull() }.toSet()
        val special = mutableMapOf<Int, Int>()
        try {
            val obj = JSONObject(sp.getString("special_days", "{}") ?: "{}")
            obj.keys().forEach { k -> special[k.toInt()] = obj.getInt(k) }
        } catch (_: Exception) {}
        return AppSettings(
            className = sp.getString("class_name", "7а") ?: "7а",
            shift = sp.getInt("shift", 2),
            studyDays = days,
            maxStart = sp.getString("max_start", "12:00") ?: "12:00",
            maxEnd = sp.getString("max_end", "16:10") ?: "16:10",
            defaultLessonMinutes = sp.getInt("lesson_minutes", 40),
            specialDays = special
        )
    }

    fun saveSettings(context: Context, s: AppSettings) {
        val obj = JSONObject()
        s.specialDays.forEach { (k, v) -> obj.put(k.toString(), v) }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("study_days", s.studyDays.joinToString(","))
            .putString("class_name", s.className)
            .putInt("shift", s.shift)
            .putString("max_start", s.maxStart)
            .putString("max_end", s.maxEnd)
            .putInt("lesson_minutes", s.defaultLessonMinutes)
            .putString("special_days", obj.toString())
            .apply()
    }

    fun nextStudyDay(today: Int, days: Set<Int>): Int? {
        if (days.isEmpty()) return null
        var d = today
        repeat(7) {
            d = if (d == 7) 1 else d + 1
            if (d in days) return d
        }
        return null
    }

    fun lessonMinutesForDay(s: AppSettings, day: Int): Int =
        s.specialDays[day] ?: s.defaultLessonMinutes
}

fun dayName(d: Int) = when (d) {
    1 -> "Пн"; 2 -> "Вт"; 3 -> "Ср"; 4 -> "Чт"; 5 -> "Пт"; 6 -> "Сб"; else -> "Вс"
}
