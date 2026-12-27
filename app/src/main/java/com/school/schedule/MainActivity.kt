package com.school.schedule

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WidgetScheduler.start(this)
        setContent { MaterialTheme { AppScreen() } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableStateOf(0) }
    val settings = remember(refreshKey) { Storage.getSettings(ctx) }
    val today = LocalDate.now().dayOfWeek.value
    val isStudyToday = today in settings.studyDays
    val nextDay = remember(refreshKey) { Storage.nextStudyDay(today, settings.studyDays) }

    var dialogDay by remember { mutableStateOf<Int?>(null) }
    var uploadDay by remember { mutableStateOf<Int?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var editLessons by remember { mutableStateOf<List<Lesson>?>(null) }
    var editForDay by remember { mutableStateOf<Int?>(null) }

    fun refresh() {
        refreshKey++
        scope.launch { ScheduleWidget().updateAll(ctx) }
    }

    val cameraUri = remember { mutableStateOf<Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && cameraUri.value != null && uploadDay.value != null) {
            val day = uploadDay.value!!
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(cameraUri.value!!)?.use { BitmapFactory.decodeStream(it) }
                }
                if (bmp != null) {
                    val text = withContext(Dispatchers.IO) { OcrParser.recognize(bmp) }
                    editLessons = OcrParser.parse(text, settings, day)
                    editForDay = day
                }
            }
        }
        uploadDay = null
    }
    val pickGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && uploadDay.value != null) {
            val day = uploadDay.value!!
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }
                if (bmp != null) {
                    val text = withContext(Dispatchers.IO) { OcrParser.recognize(bmp) }
                    editLessons = OcrParser.parse(text, settings, day)
                    editForDay = day
                }
            }
        }
        uploadDay = null
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${settings.className} • ${settings.shift} смена", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { showSettings = true }) { Text("⚙ Настройки") }
        }
        Spacer(Modifier.height(8.dp))
        DayCard(
            title = if (isStudyToday) "Сегодня (${dayName(today)})" else "Сегодня (${dayName(today)}) — выходной",
            lessons = if (isStudyToday) Storage.getDay(ctx, today) else emptyList(),
            enabled = isStudyToday,
            onUpload = { uploadDay = today },
            onLongClick = { if (isStudyToday) dialogDay = today }
        )
        Spacer(Modifier.height(12.dp))
        if (nextDay != null) {
            DayCard(
                title = "Завтра (${dayName(nextDay)})",
                lessons = Storage.getDay(ctx, nextDay),
                enabled = true,
                onUpload = { uploadDay = nextDay },
                onLongClick = { dialogDay = nextDay }
            )
        }
    }

    dialogDay?.let { day ->
        AlertDialog(
            onDismissRequest = { dialogDay = null },
            title = { Text("Расписание на ${dayName(day)}") },
            text = { Text("Что сделать?") },
            confirmButton = { TextButton(onClick = { uploadDay = day; dialogDay = null }) { Text("Изменить (фото)") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { Storage.deleteDay(ctx, day); dialogDay = null; refresh() }) {
                        Text("Удалить", color = Color.Red)
                    }
                    TextButton(onClick = { editLessons = Storage.getDay(ctx, day); editForDay = day; dialogDay = null }) {
                        Text("Вручную")
                    }
                }
            }
        )
    }

    uploadDay?.let { day ->
        AlertDialog(
            onDismissRequest = { uploadDay = null },
            title = { Text("Загрузить на ${dayName(day)}") },
            text = { Text("Выбери способ") },
            confirmButton = {
                TextButton(onClick = {
                    val file = File(ctx.cacheDir, "photo_${System.currentTimeMillis()}.jpg")
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                    cameraUri.value = uri
                    takePhoto.launch(uri)
                }) { Text("📷 Камера") }
            },
            dismissButton = { TextButton(onClick = { pickGallery.launch("image/*") }) { Text("🖼 Галерея") } }
        )
    }

    editLessons?.let { list ->
        LessonEditorDialog(
            initial = list,
            onDismiss = { editLessons = null; editForDay = null },
            onSave = { newList ->
                val day = editForDay ?: LocalDate.now().dayOfWeek.value
                Storage.saveDay(ctx, day, newList)
                editLessons = null; editForDay = null
                refresh()
            }
        )
    }

    if (showSettings) {
        SettingsDialog(
            current = settings,
            onDismiss = { showSettings = false },
            onSave = { Storage.saveSettings(ctx, it); showSettings = false; refresh() }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DayCard(title: String, lessons: List<Lesson>, enabled: Boolean, onUpload: () -> Unit, onLongClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(
            onClick = { if (enabled && lessons.isEmpty()) onUpload() },
            onLongClick = onLongClick
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            if (!enabled) Text("Выходной", color = Color.Gray)
            else if (lessons.isEmpty()) {
                Text("Расписание не загружено")
                Spacer(Modifier.height(8.dp))
                Button(onClick = onUpload) { Text("Загрузить фото") }
            } else {
                lessons.forEach { l -> Text("${l.startTime}–${l.endTime}  ${l.subject}") }
                Spacer(Modifier.height(4.dp))
                Text("Зажми карточку для изменения/удаления", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
fun LessonEditorDialog(initial: List<Lesson>, onDismiss: () -> Unit, onSave: (List<Lesson>) -> Unit) {
    var lessons by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Проверь расписание") },
        text = {
            LazyColumn(Modifier.heightIn(max = 350.dp)) {
                items(lessons.size) { idx ->
                    val l = lessons[idx]
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(l.startTime, { v -> lessons = lessons.toMutableList().also { it[idx] = l.copy(startTime = v) } }, label = { Text("Нач") }, modifier = Modifier.width(72.dp))
                        Spacer(Modifier.width(4.dp))
                        OutlinedTextField(l.endTime, { v -> lessons = lessons.toMutableList().also { it[idx] = l.copy(endTime = v) } }, label = { Text("Кон") }, modifier = Modifier.width(72.dp))
                        Spacer(Modifier.width(4.dp))
                        OutlinedTextField(l.subject, { v -> lessons = lessons.toMutableList().also { it[idx] = l.copy(subject = v) } }, label = { Text("Предмет") }, modifier = Modifier.weight(1f))
                    }
                }
                item { TextButton(onClick = { lessons = lessons + Lesson(lessons.size + 1, "12:00", "12:40", "Новый урок") }) { Text("+ Добавить") } }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(lessons) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
fun SettingsDialog(current: AppSettings, onDismiss: () -> Unit, onSave: (AppSettings) -> Unit) {
    var className by remember { mutableStateOf(current.className) }
    var shift by remember { mutableStateOf(current.shift) }
    var days by remember { mutableStateOf(current.studyDays) }
    var maxStart by remember { mutableStateOf(current.maxStart) }
    var maxEnd by remember { mutableStateOf(current.maxEnd) }
    var lessonMin by remember { mutableStateOf(current.defaultLessonMinutes) }
    var special by remember { mutableStateOf(current.specialDays) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки") },
        text = {
            LazyColumn(Modifier.heightIn(max = 450.dp)) {
                item { OutlinedTextField(className, { className = it }, label = { Text("Класс на фото (7а)") }) }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Смена: ")
                        FilterChip(selected = shift == 1, onClick = { shift = 1 }, label = { Text("1") })
                        Spacer(Modifier.width(4.dp))
                        FilterChip(selected = shift == 2, onClick = { shift = 2 }, label = { Text("2") })
                    }
                }
                item {
                    Row {
                        OutlinedTextField(maxStart, { maxStart = it }, label = { Text("Начало макс") }, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(4.dp))
                        OutlinedTextField(maxEnd, { maxEnd = it }, label = { Text("Конец макс") }, modifier = Modifier.weight(1f))
                    }
                }
                item { OutlinedTextField(lessonMin.toString(), { lessonMin = it.toIntOrNull() ?: 40 }, label = { Text("Длина урока (мин)") }) }
                item {
                    Text("Учебные дни:")
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        (1..7).forEach { d ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Checkbox(checked = d in days, onCheckedChange = { c -> days = if (c) days + d else days - d })
                                Text(dayName(d), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                item {
                    Text("Особые дни (мин):")
                    (1..7).forEach { d ->
                        if (d in days) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(dayName(d), modifier = Modifier.width(30.dp))
                                OutlinedTextField((special[d] ?: lessonMin).toString(), { v ->
                                    val n = v.toIntOrNull()
                                    special = if (n == null) special - d else special + (d to n)
                                }, modifier = Modifier.width(90.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(AppSettings(className.ifBlank { "7а" }, shift, days, maxStart, maxEnd, lessonMin, special))
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
