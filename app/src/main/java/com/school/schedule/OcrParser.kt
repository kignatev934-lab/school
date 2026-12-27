package com.school.schedule

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.LocalTime
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object OcrParser {
    private val timeRegex = Regex("""(\d{1,2})[.:](\d{2})\s*[-–—]\s*(\d{1,2})[.:](\d{2})""")

    suspend fun recognize(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image)
            .addOnSuccessListener { cont.resume(it.text) }
            .addOnFailureListener { cont.resumeWithException(it) }
    }

    fun parse(rawText: String, s: AppSettings, day: Int): List<Lesson> {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<Lesson>()
        val maxStart = parseTime(s.maxStart)
        val maxEnd = parseTime(s.maxEnd)
        val lessonMin = Storage.lessonMinutesForDay(s, day)
        var i = 0
        var num = 1
        while (i < lines.size) {
            val match = timeRegex.find(lines[i])
            if (match != null) {
                val start = "${match.groupValues[1].padStart(2,'0')}:${match.groupValues[2]}"
                val end = "${match.groupValues[3].padStart(2,'0')}:${match.groupValues[4]}"
                val st = parseTime(start)
                val en = parseTime(end)
                if (st == null || en == null || (maxStart != null && st < maxStart) || (maxEnd != null && en > maxEnd)) {
                    i++; continue
                }
                var subj = ""
                var j = i + 1
                while (j < lines.size && !timeRegex.containsMatchIn(lines[j]) && lines[j].length < 40) {
                    val c = lines[j]
                    if (c.uppercase() !in listOf("ПИТАНИЕ", s.className.uppercase(), "КЛАСС") &&
                        !c.matches(Regex("""\d+"""))) {
                        subj = if (subj.isEmpty()) c else "$subj $c"
                    }
                    j++
                    if (subj.length > 2) break
                }
                if (subj.isEmpty()) {
                    val startMin = st.hour * 60 + st.minute
                    result.add(Lesson(num++, start, fmt(startMin + lessonMin), "Урок"))
                } else {
                    result.add(Lesson(num++, start, end, subj))
                }
                i = j
            } else i++
        }
        return result
    }

    private fun parseTime(t: String): LocalTime? = try {
        LocalTime.parse(t.padStart(5, '0'))
    } catch (_: Exception) { null }

    private fun fmt(m: Int): String = "%02d:%02d".format((m / 60) % 24, m % 60)
}
