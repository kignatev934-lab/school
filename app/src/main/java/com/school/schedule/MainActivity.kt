package com.school.schedule

import android.app.DatePickerDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.List as ListIcon
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

private const val MAX_IMAGE_SIDE = 4000
private const val DEFAULT_SUBJECT = "Урок"

class OcrOutcome(val day: Int, val lessons: List<Lesson>, val error: String?)

/** Keeps recognition running while the activity is recreated. */
class MainViewModel : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var outcome by mutableStateOf<OcrOutcome?>(null)
        private set
    private var job: Job? = null

    fun recognize(context: Context, uri: Uri, settings: AppSettings, day: Int) {
        val app = context.applicationContext
        job?.cancel()
        busy = true
        outcome = null
        job = viewModelScope.launch {
            val result = try {
                val bitmap = withContext(Dispatchers.IO) { loadBitmap(app, uri) }
                val lessons = OcrParser.readSchedule(app, bitmap, settings, day)
                if (lessons.isEmpty()) {
                    OcrOutcome(day, lessons, "Уроки на фото не найдены. Проверьте класс и смену в настройках, снимите расписание ровнее и при хорошем свете или введите вручную.")
                } else {
                    OcrOutcome(day, lessons, null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OcrOutcome(day, emptyList(), "Не удалось прочитать фото. Попробуйте другое или введите расписание вручную.")
            } catch (e: OutOfMemoryError) {
                OcrOutcome(day, emptyList(), "Не хватило памяти для этого фото. Выберите фото меньшего размера.")
            }
            outcome = result
            busy = false
        }
    }

    fun cancel() {
        job?.cancel()
        busy = false
    }

    fun consumeOutcome() {
        outcome = null
    }

    fun updateWidget(context: Context) {
        val app = context.applicationContext
        viewModelScope.launch {
            try {
                ScheduleWidget().updateAll(app)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The next scheduled tick updates the widget.
            }
        }
    }
}

/** Decodes a photo upright, with the long side at most MAX_IMAGE_SIDE. */
private fun loadBitmap(context: Context, uri: Uri): Bitmap {
    val resolver = context.contentResolver
    fun open() = resolver.openInputStream(uri) ?: error("Cannot open image")

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    val longSide = maxOf(bounds.outWidth, bounds.outHeight)
    require(longSide > 0) { "Not an image" }

    var sample = 1
    while (longSide / (sample * 2) >= MAX_IMAGE_SIDE) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = open().use { BitmapFactory.decodeStream(it, null, options) } ?: error("Cannot decode image")

    val orientation = try {
        open().use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    val matrix = Matrix()
    val scale = MAX_IMAGE_SIDE.toFloat() / maxOf(decoded.width, decoded.height)
    if (scale < 1f) matrix.postScale(scale, scale)
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
    }
    if (matrix.isIdentity) return decoded
    val result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    if (result !== decoded) decoded.recycle()
    return result
}

private fun cameraFileUri(context: Context): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(context.cacheDir, "photo.jpg"))

private fun fullDayName(d: Int) = when (d) {
    1 -> "понедельник"
    2 -> "вторник"
    3 -> "среда"
    4 -> "четверг"
    5 -> "пятница"
    6 -> "суббота"
    else -> "воскресенье"
}

/** Editor rows are stored flat (start, end, subject) so they fit into saved instance state. */
private fun toRows(lessons: List<Lesson>): ArrayList<String> =
    ArrayList(lessons.flatMap { listOf(it.startTime, it.endTime, it.subject, it.room) })

/** "2026-12-31" -> "31.12.2026" */
internal fun shortDate(iso: String): String = iso.split("-").reversed().joinToString(".")

private val MONTHS = listOf(
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря"
)

/** "12 января" */
internal fun longDate(date: LocalDate): String = "${date.dayOfMonth} ${MONTHS[date.monthValue - 1]}"

private fun nowMinutes(): Int = LocalTime.now().let { it.hour * 60 + it.minute }

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WidgetScheduler.start(this)
        themeMode = Storage.getSettings(this).theme
        setContent { ScheduleTheme { AppScreen(model) } }
    }
}

@Composable
private fun AppScreen(model: MainViewModel) {
    val ctx = LocalContext.current
    var refreshKey by remember { mutableStateOf(0) }

    // The date or stored data may have changed while the app was in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                Storage.record(ctx)
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val settings = remember(refreshKey) { Storage.getSettings(ctx) }
    val today = remember(refreshKey) { LocalDate.now().dayOfWeek.value }
    val date = remember(refreshKey) { LocalDate.now() }
    val holiday = Storage.holidayOn(settings, date)
    val nextDate = Storage.nextStudyDate(settings, date)
    val nextDay = nextDate?.dayOfWeek?.value

    var menuDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var sourceDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var editDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var editRows by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var errorDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var errorText by rememberSaveable { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf(0) }

    fun dataChanged() {
        refreshKey++
        model.updateWidget(ctx)
    }

    fun openEditor(day: Int, lessons: List<Lesson>) {
        editRows = if (lessons.isEmpty()) arrayListOf("", "", "", "") else toRows(lessons)
        editDay = day
    }

    fun showError(day: Int, text: String) {
        errorDay = day
        errorText = text
    }

    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val day = pendingDay
        pendingDay = null
        if (ok && day != null) {
            model.recognize(ctx, cameraFileUri(ctx), Storage.getSettings(ctx), day)
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val day = pendingDay
        pendingDay = null
        if (uri != null && day != null) {
            model.recognize(ctx, uri, Storage.getSettings(ctx), day)
        }
    }

    val outcome = model.outcome
    LaunchedEffect(outcome) {
        if (outcome != null) {
            val message = outcome.error
            if (message == null) openEditor(outcome.day, outcome.lessons) else showError(outcome.day, message)
            model.consumeOutcome()
        }
    }

    var minute by remember { mutableStateOf(nowMinutes()) }
    LaunchedEffect(Unit) {
        while (true) {
            minute = nowMinutes()
            delay(5_000)
        }
    }

    Scaffold(
        backgroundColor = MaterialTheme.colors.background,
        bottomBar = {
            BottomNavigation(backgroundColor = MaterialTheme.colors.surface) {
                val tabs = listOf(
                    "Уроки" to Icons.Default.DateRange,
                    "Учителя" to Icons.Default.Person,
                    "История" to Icons.Default.ListIcon,
                    "Настройки" to Icons.Default.Settings
                )
                tabs.forEachIndexed { index, (label, icon) ->
                    BottomNavigationItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(icon, contentDescription = null) },
                        label = { Text(label, maxLines = 1, fontSize = 11.sp) },
                        selectedContentColor = MaterialTheme.colors.primary,
                        unselectedContentColor = MaterialTheme.colors.onSurface.copy(alpha = 0.55f)
                    )
                }
            }
        }
    ) { insets ->
    Box(Modifier.fillMaxSize().padding(insets)) {
        when (tab) {
        1 -> TeachersScreen(settings) { Storage.saveSettings(ctx, it); dataChanged() }
        2 -> HistoryScreen(refreshKey)
        3 -> SettingsScreen(settings) {
            Storage.saveSettings(ctx, it)
            themeMode = it.theme
            dataChanged()
        }
        else -> Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Расписание", style = MaterialTheme.typography.h5)
                    Muted("${settings.className} класс · ${settings.shift} смена")
                }
            }

            val todayLessons = remember(refreshKey, today) { Storage.getDay(ctx, today) }
            val studyToday = today in settings.studyDays && holiday == null
            DayCard(
                title = when {
                    holiday != null -> if (holiday.from == holiday.to) "Сегодня праздник" else "Сегодня каникулы"
                    !studyToday -> "Сегодня выходной"
                    else -> "Сегодня"
                },
                subtitle = "${fullDayName(today)}, ${longDate(date)}",
                lessons = todayLessons,
                settings = settings,
                dayOff = !studyToday,
                dayOffText = holiday?.let { "${it.name.ifBlank { "Каникулы" }} — в школу не надо." }
                    ?: "Можно отдохнуть.",
                now = minute,
                onUpload = { sourceDay = today },
                onLongClick = { menuDay = today }
            )

            if (nextDay != null) {
                val nextLessons = remember(refreshKey, nextDay) { Storage.getDay(ctx, nextDay) }
                val tomorrow = nextDate == date.plusDays(1)
                DayCard(
                    title = if (tomorrow) "Завтра" else fullDayName(nextDay).replaceFirstChar { it.uppercase() },
                    subtitle = nextDate?.let {
                        if (tomorrow) "${fullDayName(nextDay)}, ${longDate(it)}" else longDate(it)
                    }.orEmpty(),
                    lessons = nextLessons,
                    settings = settings,
                    dayOff = false,
                    onUpload = { sourceDay = nextDay },
                    onLongClick = { menuDay = nextDay }
                )
                if (holiday != null && nextLessons.isNotEmpty()) {
                    Muted("Это расписание сохранено до каникул. Перед школой проверьте новое.")
                }
            } else {
                Muted("Не выбраны учебные дни. Отметьте их в настройках.")
            }

            Muted("Удерживайте карточку, чтобы изменить или удалить расписание.")
        }
        }
        Snowfall(
            if (MaterialTheme.colors.isLight) Color(0x998AA9C4) else Color(0xAAFFFFFF),
            Modifier.fillMaxSize()
        )
    }
    }

    menuDay?.let { day ->
        AppDialog(
            title = "Расписание: ${fullDayName(day)}",
            onDismiss = { menuDay = null },
            buttons = { TextButton(onClick = { menuDay = null }) { Text("Отмена") } }
        ) {
            ChoiceRow("Изменить (фото)") {
                menuDay = null
                sourceDay = day
            }
            ChoiceRow("Вручную") {
                menuDay = null
                openEditor(day, Storage.getDay(ctx, day))
            }
            ChoiceRow("Удалить", MaterialTheme.colors.error) {
                menuDay = null
                Storage.deleteDay(ctx, day)
                dataChanged()
            }
        }
    }

    sourceDay?.let { day ->
        AppDialog(
            title = "Фото расписания",
            onDismiss = { sourceDay = null },
            buttons = { TextButton(onClick = { sourceDay = null }) { Text("Отмена") } }
        ) {
            ChoiceRow("Камера") {
                sourceDay = null
                pendingDay = day
                try {
                    takePhoto.launch(cameraFileUri(ctx))
                } catch (_: Exception) {
                    pendingDay = null
                    showError(day, "Не удалось открыть камеру. Выберите фото из галереи или введите вручную.")
                }
            }
            ChoiceRow("Галерея") {
                sourceDay = null
                pendingDay = day
                try {
                    pickImage.launch("image/*")
                } catch (_: Exception) {
                    pendingDay = null
                    showError(day, "Не удалось открыть галерею.")
                }
            }
        }
    }

    if (model.busy) {
        AppDialog(
            title = "Читаю расписание",
            onDismiss = {},
            buttons = { TextButton(onClick = { model.cancel() }) { Text("Отмена") } }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(16.dp))
                Text("Это может занять некоторое время…")
            }
        }
    }

    val message = errorText
    val failedDay = errorDay
    if (message != null && failedDay != null) {
        AppDialog(
            title = "Не получилось",
            onDismiss = { errorText = null },
            buttons = {
                TextButton(onClick = { errorText = null }) { Text("Закрыть") }
                TextButton(onClick = {
                    errorText = null
                    openEditor(failedDay, Storage.getDay(ctx, failedDay))
                }) { Text("Вручную") }
            }
        ) {
            Text(message)
        }
    }

    editDay?.let { day ->
        LessonEditorDialog(
            day = day,
            rows = editRows,
            onRowsChange = { editRows = it },
            onDismiss = { editDay = null },
            onSave = { lessons ->
                Storage.saveDay(ctx, day, lessons)
                editDay = null
                dataChanged()
            }
        )
    }


}

@Composable
internal fun hairline(): Color = MaterialTheme.colors.onSurface.copy(alpha = 0.14f)

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.body2,
        color = MaterialTheme.colors.onSurface.copy(alpha = 0.64f)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DayCard(
    title: String,
    subtitle: String,
    lessons: List<Lesson>,
    settings: AppSettings,
    dayOff: Boolean,
    now: Int = -1,
    dayOffText: String = "",
    onUpload: () -> Unit,
    onLongClick: () -> Unit
) {
    val shape = MaterialTheme.shapes.large
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colors.surface)
            .border(1.dp, hairline(), shape)
            .combinedClickable(onClick = {}, onLongClick = onLongClick, onLongClickLabel = "Действия с расписанием")
            .padding(20.dp)
    ) {
        Text(title, style = MaterialTheme.typography.h6)
        Muted(subtitle)
        Spacer(Modifier.height(16.dp))
        when {
            dayOff -> Text(dayOffText)
            lessons.isEmpty() -> {
                Text("Расписания пока нет.")
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Загрузить фото", onClick = onUpload)
            }
            else -> lessons.forEachIndexed { index, lesson ->
                val active = now >= (TimeUtil.toMinutes(lesson.startTime) ?: 0) &&
                    now < (TimeUtil.toMinutes(lesson.endTime) ?: 0)
                val accent = MaterialTheme.colors.primary
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(if (active) accent.copy(alpha = 0.14f) else Color.Transparent)
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (active) accent else accent.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "${index + 1}",
                            color = if (active) MaterialTheme.colors.onPrimary else accent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    val info = Rooms.info(lesson, settings)
                    Column(Modifier.weight(1f)) {
                        Text(info.title, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                        val details = listOf(if (info.room.isEmpty()) "" else "каб. ${info.room}", info.teacher)
                            .filter { it.isNotEmpty() }.joinToString(" · ")
                        if (details.isNotEmpty()) Muted(details)
                        if (info.changed) {
                            Text(
                                "Другой кабинет! Обычно ${info.usualRoom}",
                                style = MaterialTheme.typography.body2,
                                color = MaterialTheme.colors.error,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(lesson.startTime, style = MaterialTheme.typography.body2)
                        Muted(lesson.endTime)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        elevation = ButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp)
    ) { Text(text) }
}

@Composable
private fun ChoiceRow(text: String, color: Color = Color.Unspecified, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Text(
        text,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .border(1.dp, hairline(), shape)
            .clickable(onClick = onClick)
            .padding(16.dp)
    )
}

@Composable
private fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnClickOutside = false)) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colors.background,
            contentColor = MaterialTheme.colors.onBackground,
            border = BorderStroke(1.dp, hairline())
        ) {
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).padding(20.dp)) {
                Text(title, style = MaterialTheme.typography.h6)
                Spacer(Modifier.height(16.dp))
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    content = content
                )
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, content = buttons)
            }
        }
    }
}

@Composable
internal fun LabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val shape = MaterialTheme.shapes.small
    Column(modifier) {
        Muted(label)
        Spacer(Modifier.height(4.dp))
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, if (isError) MaterialTheme.colors.error else hairline(), shape),
            placeholder = { Muted(placeholder) },
            isError = isError,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            shape = shape,
            colors = TextFieldDefaults.textFieldColors(
                backgroundColor = MaterialTheme.colors.surface,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                errorIndicatorColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun LessonEditorDialog(
    day: Int,
    rows: ArrayList<String>,
    onRowsChange: (ArrayList<String>) -> Unit,
    onDismiss: () -> Unit,
    onSave: (List<Lesson>) -> Unit
) {
    val count = rows.size / 4
    val starts = List(count) { TimeUtil.normalize(rows[it * 4]) }
    val ends = List(count) { TimeUtil.normalize(rows[it * 4 + 1]) }
    // Normalized times are HH:mm, so string order is time order.
    val endBeforeStart = List(count) {
        val start = starts[it]
        val end = ends[it]
        start != null && end != null && end <= start
    }
    val valid = (0 until count).all { starts[it] != null && ends[it] != null && !endBeforeStart[it] }

    fun change(index: Int, value: String) = onRowsChange(ArrayList(rows).also { it[index] = value })

    AppDialog(
        title = "Проверьте: ${fullDayName(day)}",
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
            Spacer(Modifier.width(8.dp))
            PrimaryButton("Сохранить", enabled = valid) {
                val lessons = (0 until count)
                    .map { Lesson(0, starts[it]!!, ends[it]!!, rows[it * 4 + 2].trim().ifEmpty { DEFAULT_SUBJECT }, rows[it * 4 + 3].trim()) }
                    .sortedBy { it.startTime }
                    .mapIndexed { index, lesson -> lesson.copy(number = index + 1) }
                onSave(lessons)
            }
        }
    ) {
        for (i in 0 until count) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Урок ${i + 1}", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                TextButton(onClick = {
                    onRowsChange(ArrayList(rows.filterIndexed { index, _ -> index / 4 != i }))
                }) { Text("Удалить") }
            }
            LabeledField("Предмет", rows[i * 4 + 2], { change(i * 4 + 2, it) }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            LabeledField("Кабинет (если изменился)", rows[i * 4 + 3], { change(i * 4 + 3, it) }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledField(
                    "Начало", rows[i * 4], { change(i * 4, it) }, Modifier.weight(1f),
                    isError = starts[i] == null, placeholder = "09:00"
                )
                LabeledField(
                    "Конец", rows[i * 4 + 1], { change(i * 4 + 1, it) }, Modifier.weight(1f),
                    isError = ends[i] == null || endBeforeStart[i], placeholder = "09:40"
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        TextButton(onClick = { onRowsChange(ArrayList(rows + listOf("", "", "", ""))) }) { Text("+ Добавить урок") }
        if (!valid) {
            Text(
                "Укажите время как 09:00. Конец урока должен быть позже начала.",
                style = MaterialTheme.typography.body2,
                color = MaterialTheme.colors.error
            )
        }
    }
}

