package com.school.schedule

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate

@Composable
private fun Page(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, style = MaterialTheme.typography.h5)
        content()
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colors.surface)
            .border(1.dp, hairline(), shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
fun TeachersScreen(settings: AppSettings, onSave: (AppSettings) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(-1) }
    var draft by rememberSaveable { mutableStateOf(arrayListOf("", "", "", "")) }
    fun clear() {
        editing = -1
        draft = arrayListOf("", "", "", "")
    }
    Page("Учителя и предметы") {
        if (settings.teachers.isEmpty()) Muted("Пока никого нет. Добавьте первого учителя ниже.")
        settings.teachers.forEachIndexed { index, t ->
            Panel {
                Text(t.subject, fontWeight = FontWeight.Bold)
                if (t.name.isNotEmpty()) Text(t.name)
                val extra = listOf(t.initials, if (t.room.isEmpty()) "" else "каб. ${t.room}")
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                if (extra.isNotEmpty()) Muted(extra)
                Row {
                    TextButton(onClick = {
                        editing = index
                        draft = arrayListOf(t.subject, t.initials, t.name, t.room)
                    }) { Text("Изменить") }
                    TextButton(onClick = {
                        clear()
                        onSave(settings.copy(teachers = settings.teachers.filterIndexed { i, _ -> i != index }))
                    }) { Text("Удалить") }
                }
            }
        }
        Panel {
            Text(if (editing < 0) "Новый учитель" else "Изменить учителя", style = MaterialTheme.typography.h6)
            listOf("Предмет (например, Англ)", "Инициалы из расписания (ОС)", "ФИО учителя", "Обычный кабинет")
                .forEachIndexed { index, label ->
                    LabeledField(label, draft[index], { value ->
                        draft = ArrayList(draft).also { it[index] = value }
                    }, Modifier.fillMaxWidth())
                }
            PrimaryButton(if (editing < 0) "Добавить" else "Сохранить", enabled = draft[0].isNotBlank()) {
                val t = Teacher(draft[0].trim(), draft[1].trim(), draft[2].trim(), draft[3].trim())
                val list = settings.teachers.toMutableList()
                if (editing in list.indices) list[editing] = t else list.add(t)
                clear()
                onSave(settings.copy(teachers = list))
            }
            if (editing >= 0) TextButton(onClick = { clear() }) { Text("Отмена") }
        }
    }
}

@Composable
fun HistoryScreen(refreshKey: Int) {
    val context = LocalContext.current
    val weeks = remember(refreshKey) {
        Storage.history(context).groupBy { it.first.with(DayOfWeek.MONDAY) }.toList()
    }
    var open by rememberSaveable { mutableStateOf("") }
    Page("История") {
        if (weeks.isEmpty()) Muted("Здесь появятся прошедшие учебные дни.")
        for ((monday, days) in weeks) {
            Text(
                "Неделя ${shortDate(monday.toString())} – ${shortDate(monday.plusDays(6).toString())}",
                style = MaterialTheme.typography.h6
            )
            for ((date, lessons) in days.sortedBy { it.first }) {
                val key = date.toString()
                Panel {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = if (open == key) "" else key },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${dayName(date.dayOfWeek.value)}, ${shortDate(key)}", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Muted(if (open == key) "скрыть" else "уроков: ${lessons.size}")
                    }
                    if (open == key) lessons.forEach { l ->
                        Column {
                            Text(l.title)
                            Muted(
                                listOf("${l.start}–${l.end}", if (l.room.isEmpty()) "" else "каб. ${l.room}", l.teacher)
                                    .filter { it.isNotEmpty() }.joinToString(" · ")
                            )
                            if (l.changed) Text("Был другой кабинет", color = MaterialTheme.colors.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(current: AppSettings, onSave: (AppSettings) -> Unit) {
    var className by rememberSaveable { mutableStateOf(current.className) }
    var shift by rememberSaveable { mutableStateOf(current.shift) }
    var theme by rememberSaveable { mutableStateOf(current.theme) }
    var days by rememberSaveable { mutableStateOf(ArrayList(current.studyDays)) }
    var maxStart by rememberSaveable { mutableStateOf(current.maxStart) }
    var maxEnd by rememberSaveable { mutableStateOf(current.maxEnd) }
    var length by rememberSaveable { mutableStateOf(current.defaultLessonMinutes.toString()) }
    var special by rememberSaveable {
        mutableStateOf(ArrayList((1..7).map { current.specialDays[it]?.toString() ?: "" }))
    }
    var holidays by rememberSaveable {
        mutableStateOf(ArrayList(current.holidays.map { "${it.from}|${it.to}|${it.name}" }))
    }
    var holidayName by rememberSaveable { mutableStateOf("") }
    var holidayFrom by rememberSaveable { mutableStateOf("") }
    var holidayTo by rememberSaveable { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    val context = LocalContext.current

    fun pickDate(initial: String, onPick: (String) -> Unit) {
        val start = if (initial.isEmpty()) LocalDate.now() else LocalDate.parse(initial)
        DatePickerDialog(
            context,
            { _, year, month, day -> onPick(LocalDate.of(year, month + 1, day).toString()) },
            start.year, start.monthValue - 1, start.dayOfMonth
        ).show()
    }

    fun minutes(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..240 }
    val start = TimeUtil.normalize(maxStart)
    val end = TimeUtil.normalize(maxEnd)
    val valid = className.isNotBlank() && start != null && end != null && start < end &&
        minutes(length) != null && days.all { special[it - 1].isEmpty() || minutes(special[it - 1]) != null }

    Page("Настройки") {
        Panel {
            Muted("Тема приложения и виджета")
            listOf("Системная", "Тёмная", "Светлая").forEachIndexed { index, label ->
                Row(Modifier.fillMaxWidth().clickable { theme = index }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = theme == index, onClick = { theme = index })
                    Text(label)
                }
            }
        }
        Panel {
            LabeledField("Класс", className, { className = it }, Modifier.fillMaxWidth(), isError = className.isBlank())
            Muted("Смена")
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (option in 1..2) {
                    RadioButton(selected = shift == option, onClick = { shift = option })
                    Text("$option", Modifier.padding(end = 24.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledField("Учёба с", maxStart, { maxStart = it }, Modifier.weight(1f), isError = start == null)
                LabeledField("до", maxEnd, { maxEnd = it }, Modifier.weight(1f), isError = end == null)
            }
            LabeledField("Длина урока, мин", length, { length = it }, Modifier.fillMaxWidth(), isError = minutes(length) == null)
        }
        Panel {
            Muted("Учебные дни (справа своя длина урока, если другая)")
            for (d in 1..7) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = d in days,
                        onCheckedChange = { c -> days = ArrayList(if (c) days + d else days - d) }
                    )
                    Text(dayName(d), Modifier.width(40.dp))
                    if (d in days) LabeledField("Минут", special[d - 1], { v ->
                        special = ArrayList(special).also { it[d - 1] = v }
                    }, Modifier.weight(1f), placeholder = length)
                }
            }
        }
        Panel {
            Muted("Каникулы и праздники")
            holidays.forEachIndexed { index, item ->
                val (from, to, name) = item.split("|", limit = 3)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name.ifBlank { "Каникулы" })
                        Muted(if (from == to) shortDate(from) else "${shortDate(from)} – ${shortDate(to)}")
                    }
                    TextButton(onClick = { holidays = ArrayList(holidays.filterIndexed { i, _ -> i != index }) }) {
                        Text("Удалить")
                    }
                }
            }
            LabeledField("Название", holidayName, { holidayName = it }, Modifier.fillMaxWidth(), placeholder = "Зимние каникулы")
            TextButton(onClick = { pickDate(holidayFrom) { holidayFrom = it } }) {
                Text(if (holidayFrom.isEmpty()) "Первый день" else "С ${shortDate(holidayFrom)}")
            }
            TextButton(onClick = { pickDate(holidayTo.ifEmpty { holidayFrom }) { holidayTo = it } }) {
                Text(if (holidayTo.isEmpty()) "Последний день (если несколько)" else "По ${shortDate(holidayTo)}")
            }
            PrimaryButton("Добавить", enabled = holidayFrom.isNotEmpty() && (holidayTo.isEmpty() || holidayTo >= holidayFrom)) {
                holidays = ArrayList((holidays + "$holidayFrom|${holidayTo.ifEmpty { holidayFrom }}|${holidayName.trim()}").sorted())
                holidayName = ""
                holidayFrom = ""
                holidayTo = ""
            }
        }
        PrimaryButton("Сохранить настройки", Modifier.fillMaxWidth(), enabled = valid) {
            onSave(
                current.copy(
                    className = className.trim(), shift = shift, theme = theme, studyDays = days.toSet(),
                    maxStart = start!!, maxEnd = end!!, defaultLessonMinutes = minutes(length)!!,
                    specialDays = (1..7).mapNotNull { d -> minutes(special[d - 1])?.let { d to it } }.toMap(),
                    holidays = holidays.map { it.split("|", limit = 3) }.map { Holiday(it[0], it[1], it[2]) }
                )
            )
            saved = true
        }
        if (saved) Muted("Сохранено.")
    }
}
