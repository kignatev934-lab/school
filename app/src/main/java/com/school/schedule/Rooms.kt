package com.school.schedule

/** What to show for a lesson: clean subject name, room, teacher and whether the room is unusual. */
class LessonInfo(val title: String, val room: String, val teacher: String, val usualRoom: String) {
    val changed: Boolean
        get() = usualRoom.isNotEmpty() && room.isNotEmpty() && usualRoom !in room.split("/")
}

object Rooms {
    private val PAIR = Regex("""(?:(?<![А-ЯЁA-Z])[А-ЯЁA-Z]{2}\s?)?(?<!\d)\d{1,3}(?!\d)""")
    private val NUMBER = Regex("""(?<!\d)\d{1,3}(?!\d)""")
    private val LOOKALIKE = "ABCEHKMOPTX".zip("АВСЕНКМОРТХ").toMap()

    private fun cyrillic(s: String) = s.uppercase().map { LOOKALIKE[it] ?: it }.joinToString("")
    private fun letters(s: String) = s.lowercase().filter { it.isLetter() }

    fun info(lesson: Lesson, settings: AppSettings, on: String = java.time.LocalDate.now().toString()): LessonInfo {
        val raw = lesson.subject
        var title = raw.replace(PAIR, "")
        val key = letters(title)
        val teacher = settings.teachers.firstOrNull {
            val k = letters(it.subject)
            k.isNotEmpty() && key.isNotEmpty() && (key.startsWith(k) || k.startsWith(key))
        }

        // "англ ОС27/ВМ69": the room written next to my teacher's initials.
        var mine = ""
        val initials = cyrillic(teacher?.initials.orEmpty().trim())
        if (initials.isNotEmpty()) {
            mine = Regex(Regex.escape(initials) + """\s?(\d{1,3})""").find(cyrillic(raw))?.groupValues?.get(1).orEmpty()
        }
        val usual = teacher?.room.orEmpty().trim()
        val numbers = NUMBER.findAll(raw).map { it.value }.toList()
        val room = when {
            // A change from the timetable counts only on its own date.
            lesson.date.isNotEmpty() && lesson.date < on && usual.isNotEmpty() -> usual
            lesson.room.isNotBlank() -> lesson.room.trim()
            mine.isNotEmpty() -> mine
            usual in numbers -> usual
            numbers.isNotEmpty() -> numbers.joinToString("/")
            else -> usual
        }
        title = title.replace(Regex("""(\s*/\s*)+"""), "/").trim(' ', '/', ',', '.', '-', '(', ')')
        return LessonInfo(title.ifBlank { raw.ifBlank { "Урок" } }, room, teacher?.name.orEmpty().trim(), usual)
    }
}
