package com.school.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Reads the column of one class from a photo of a school timetable. */
object OcrParser {
    private class Word(val x: Float, val y: Float, val w: Float, val h: Float, val t: String, val c: Float) {
        val cx get() = x + w / 2
        val cy get() = y + h / 2
    }

    private class Gray(val w: Int, val h: Int, val p: IntArray)
    private class Row(val y: Float, val start: Int, val end: Int)

    private val TIME = Regex("""(?<!\d)([01]?\d|2[0-3])[.:,]?([0-5]\d)[-–—~]+(?:([01]?\d|2[0-3])[.:,]?([0-5]\d))?(?!\d)""")
    private val LATIN = mapOf('a' to 'а', 'b' to 'в', 'c' to 'с', 'e' to 'е', 'h' to 'н', 'k' to 'к',
        'm' to 'м', 'o' to 'о', 'p' to 'р', 't' to 'т', 'x' to 'х', 'y' to 'у', 'r' to 'г')

    suspend fun readSchedule(
        context: Context, bitmap: Bitmap, settings: AppSettings, day: Int
    ): List<Lesson> = withContext(Dispatchers.Default) {
        val target = classKey(settings.className) ?: return@withContext emptyList()
        val api = TessBaseAPI()
        try {
            check(api.init(prepareData(context), "rus")) { "Tesseract init failed" }
            api.setVariable("user_defined_dpi", "300")
            val rows = readBlock(api, bitmap, target)
            val from = TimeUtil.toMinutes(settings.maxStart) ?: 0
            val to = TimeUtil.toMinutes(settings.maxEnd) ?: 24 * 60
            val length = Storage.lessonMinutesForDay(settings, day)
            rows.mapNotNull { (row, subject) ->
                val end = if (row.end > row.start) row.end else row.start + length
                if (subject.isEmpty() || row.start < from || end > to) null
                else Lesson(0, clock(row.start), clock(end), subject)
            }.mapIndexed { i, l -> l.copy(number = i + 1) }
        } finally {
            api.recycle()
        }
    }

    private fun prepareData(context: Context): String {
        val dir = File(context.filesDir, "tess")
        val target = File(dir, "tessdata/rus.traineddata")
        if (!target.exists()) {
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp")
            context.assets.open("tessdata/rus.traineddata").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            check(tmp.renameTo(target)) { "Cannot save language data" }
        }
        return dir.absolutePath
    }

    private fun clock(m: Int) = "%02d:%02d".format((m / 60) % 24, m % 60)

    private fun classKey(s: String): String? {
        val t = s.lowercase().filter { it.isLetterOrDigit() }
        Regex("""(1[01]|[1-9])([a-zа-яё])""").matchEntire(t)?.let {
            val letter = it.groupValues[2][0]
            return it.groupValues[1] + (LATIN[letter] ?: letter)
        }
        // "7б" is often read as "76"
        return Regex("""([5-9])6""").matchEntire(t)?.let { it.groupValues[1] + "б" }
    }

    /** Returns start and end in minutes; end is -1 if it was not recognised. */
    private fun parseTime(s: String): Pair<Int, Int>? {
        val g = TIME.find(s.replace(" ", ""))?.groupValues ?: return null
        val start = g[1].toInt() * 60 + g[2].toInt()
        val end = if (g[3].isEmpty()) -1 else g[3].toInt() * 60 + g[4].toInt()
        return if (end == -1 || end > start) start to end else null
    }

    // ---------- image processing ----------

    private fun scaled(src: Bitmap, scale: Float): Bitmap = Bitmap.createScaledBitmap(
        src, max(1, (src.width * scale).roundToInt()), max(1, (src.height * scale).roundToInt()), true
    )

    private fun gray(b: Bitmap): Gray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) {
            val c = px[i]
            px[i] = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        return Gray(b.width, b.height, px)
    }

    private fun toBitmap(g: Gray): Bitmap {
        val px = IntArray(g.p.size) { Color.rgb(g.p[it], g.p[it], g.p[it]) }
        return Bitmap.createBitmap(px, g.w, g.h, Bitmap.Config.ARGB_8888)
    }

    private fun rotated(b: Bitmap, matrix: Matrix): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.LTGRAY)
        canvas.drawBitmap(b, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Pixels darker than their neighbourhood. */
    private fun inkMask(g: Gray): BooleanArray {
        val w = g.w
        val h = g.h
        val r = max(1, max(w, h) / 106)
        val sum = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var line = 0L
            for (x in 0 until w) {
                line += g.p[y * w + x]
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + line
            }
        }
        return BooleanArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val x0 = max(0, x - r)
            val x1 = min(w, x + r + 1)
            val y0 = max(0, y - r)
            val y1 = min(h, y + r + 1)
            val total = sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] -
                sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]
            g.p[i] * 100L * (x1 - x0) * (y1 - y0) < total * 85
        }
    }

    /** Keeps only straight runs of at least [n] pixels, i.e. table lines. */
    private fun runs(ink: BooleanArray, w: Int, h: Int, n: Int, vertical: Boolean): BooleanArray {
        val out = BooleanArray(ink.size)
        val length = if (vertical) h else w
        val step = if (vertical) w else 1
        for (line in 0 until (if (vertical) w else h)) {
            val first = if (vertical) line else line * w
            var from = 0
            for (i in 0..length) {
                if (i < length && ink[first + i * step]) continue
                if (i - from >= n) for (j in from until i) out[first + j * step] = true
                from = i + 1
            }
        }
        return out
    }

    /** Slope (dy/dx) of the text lines and table borders. */
    private fun skew(g: Gray): Float {
        val ink = inkMask(g)
        val lines = runs(ink, g.w, g.h, 25, false)
        var points = lines.indices.filter { lines[it] }
        if (points.size < 100) points = ink.indices.filter { ink[it] }
        var best = -1.0
        var slope = 0f
        val bins = IntArray(g.h + g.w / 5 + 4)
        for (i in -24..24) {
            val t = i * 0.004f
            bins.fill(0)
            for (p in points) {
                val v = (p / g.w - (p % g.w) * t + g.w / 10f).roundToInt()
                if (v >= 0 && v < bins.size) bins[v]++
            }
            var score = 0.0
            for (c in bins) score += c.toDouble() * c
            if (score > best) {
                best = score
                slope = t
            }
        }
        return slope
    }

    private fun degrees(slope: Float) = Math.toDegrees(atan(slope.toDouble())).toFloat()

    /** Black text on white without table lines, plus a mask of vertical borders. */
    private fun clean(g: Gray, hr: Int, vr: Int): Pair<Gray, BooleanArray> {
        val ink = inkMask(g)
        val horizontal = runs(ink, g.w, g.h, hr, false)
        val vertical = runs(ink, g.w, g.h, vr, true)
        val px = IntArray(ink.size) { if (ink[it] && !horizontal[it] && !vertical[it]) 0 else 255 }
        val wide = BooleanArray(ink.size) {
            ink[it] || (it % g.w > 0 && ink[it - 1]) || (it % g.w < g.w - 1 && ink[it + 1])
        }
        return Gray(g.w, g.h, px) to runs(wide, g.w, g.h, max(2, vr / 2), true)
    }

    // ---------- recognition ----------

    private suspend fun ocr(api: TessBaseAPI, image: Bitmap, mode: Int): List<Word> {
        coroutineContext.ensureActive()
        api.setPageSegMode(mode)
        api.setImage(image)
        api.getUTF8Text() // runs recognition
        val result = mutableListOf<Word>()
        val it = api.resultIterator ?: return result
        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
        it.begin()
        do {
            val text = it.getUTF8Text(level)?.trim().orEmpty()
            if (text.isNotEmpty()) {
                val r: Rect = it.getBoundingRect(level)
                result.add(Word(r.left.toFloat(), r.top.toFloat(), r.width().toFloat(),
                    r.height().toFloat(), text, it.confidence(level)))
            }
        } while (it.next(level))
        return result
    }

    private fun header(words: List<Word>, target: String): Word? =
        words.filter { classKey(it.t) == target }.maxByOrNull { it.c }

    private fun median(values: List<Float>): Float = values.sorted()[values.size / 2]

    private suspend fun readBlock(api: TessBaseAPI, original: Bitmap, target: String): List<Pair<Row, String>> {
        // Straighten the whole photo.
        val small = gray(scaled(original, min(1f, 1400f / max(original.width, original.height))))
        val slope = skew(small)
        val src = if (abs(slope) > 0.006f) rotated(original, Matrix().apply {
            setRotate(-degrees(slope), original.width / 2f, original.height / 2f)
        }) else original

        // Pass 1: find the class header on the whole page.
        var scale = 1f
        var words = emptyList<Word>()
        var found: Word? = null
        for (side in intArrayOf(2667, 2200, 3200)) {
            scale = side.toFloat() / max(src.width, src.height)
            val k = side / 2667f
            val image = clean(gray(scaled(src, scale)), (45 * k).toInt(), (60 * k).toInt()).first
            words = ocr(api, toBitmap(image), TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
            found = header(words, target)
            if (found != null) break
        }
        val head = found ?: return emptyList()

        // Limits of the block that belongs to this header.
        var h = head.h
        val times = words.filter { parseTime(it.t) != null && it.cx < head.x }
        val heads = words.filter { classKey(it.t) != null }
        val below = times.filter { it.cy > head.cy - h }
        val left = below.minByOrNull { it.cy }?.let { it.cx - 4 * h } ?: 0f
        val right = heads.filter {
            it.x > head.x + 4 * h && abs(it.cy - head.cy) < 3 * h + 0.06f * (it.x - head.x)
        }.minOfOrNull { it.x }?.let { it + 4 * h } ?: (head.x + 14 * h)
        val bottom = heads.filter { abs(it.x - head.x) < 3 * h && it.cy > head.cy + 4 * h }
            .minOfOrNull { it.cy }?.let { it + h } ?: (head.cy + 16 * h)
        val x0 = max(0f, left)
        val y0 = max(0f, head.cy - 2 * h)
        val x1 = min(src.width * scale, right)
        val y1 = min(src.height * scale, bottom)

        // Pass 2: enlarge the block so that the text has a comfortable size.
        val timeHeights = times.filter { it.cx >= left }.map { it.h }
        if (timeHeights.size >= 3) h = median(timeHeights) * 34f / 28f
        val zoom = 34f / h
        val cx = (x0 / scale).toInt()
        val cy = (y0 / scale).toInt()
        val cw = min(src.width - cx, ((x1 - x0) / scale).toInt())
        val ch = min(src.height - cy, ((y1 - y0) / scale).toInt())
        if (cw < 20 || ch < 20) return emptyList()
        val zs = min(zoom * scale, 2600f / max(cw, ch))
        var crop = scaled(Bitmap.createBitmap(src, cx, cy, cw, ch), zs)
        val matrix = Matrix().apply {
            setRotate(-degrees(skew(gray(crop))), crop.width / 2f, crop.height / 2f)
        }
        crop = rotated(crop, matrix)
        val th = 34f * zs / (zoom * scale)
        val (image, borders) = clean(gray(crop), (2.2f * th).toInt(), (2.2f * th).toInt())
        val page = toBitmap(image)
        val inside = ocr(api, page, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
        val newHead = header(inside, target) ?: run {
            val point = floatArrayOf((head.cx - x0) / scale * zs, (head.cy - y0) / scale * zs)
            matrix.mapPoints(point)
            Word(point[0] - head.w * zoom / 2, point[1] - th / 2, head.w * zoom, th, head.t, 0f)
        }
        return readRows(api, page, image, borders, inside, newHead, th)
    }

    /** x positions of vertical table borders between rows [from] and [to]. */
    private fun verticalLines(mask: BooleanArray, w: Int, h: Int, from: Float, to: Float): List<Float> {
        val a = max(0, from.toInt())
        val b = min(h, to.toInt())
        if (b - a < 10) return emptyList()
        val column = IntArray(w)
        for (y in a until b) for (x in 0 until w) if (mask[y * w + x]) column[x]++
        val out = mutableListOf<MutableList<Int>>()
        for (x in 0 until w) {
            var total = 0
            for (i in max(0, x - 2)..min(w - 1, x + 2)) total += column[i]
            if (total <= (b - a) * 0.5f) continue
            if (out.isNotEmpty() && x - out.last().last() <= 8) out.last().add(x) else out.add(mutableListOf(x))
        }
        return out.map { it.average().toFloat() }
    }

    private fun score(words: List<Word>): Float =
        words.fold(0f) { acc, w -> acc + (w.c - 55) * w.t.count { it.isLetterOrDigit() } }

    private fun inkShare(g: Gray, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) if (g.p[y * g.w + x] < 128) n++
        return n.toFloat() / ((x1 - x0) * (y1 - y0))
    }

    private suspend fun readRows(
        api: TessBaseAPI, page: Bitmap, image: Gray, mask: BooleanArray,
        words: List<Word>, head: Word, h: Float
    ): List<Pair<Row, String>> {
        var times = words.mapNotNull { w -> parseTime(w.t)?.let { w to it } }
            .filter { it.first.cx < head.x && it.first.cy > head.cy }
        if (times.isEmpty()) return emptyList()

        // Second look at the time column: a missed row would shift the subjects.
        val tx0 = max(0, (times.minOf { it.first.x } - 0.5f * h).toInt())
        val tx1 = min(image.w, (times.maxOf { it.first.x + it.first.w } + 0.5f * h).toInt())
        if (tx1 - tx0 > 10) {
            val column = Bitmap.createBitmap(page, tx0, 0, tx1 - tx0, image.h)
            for (w in ocr(api, column, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)) {
                val t = parseTime(w.t) ?: continue
                if (w.cy > head.cy && times.all { abs(w.cy - it.first.cy) > 0.6f * h }) {
                    times = times + (Word(w.x + tx0, w.y, w.w, w.h, w.t, w.c) to t)
                }
            }
        }

        val rows = mutableListOf<Row>()
        for ((w, t) in times.sortedBy { it.first.cy }) {
            val last = rows.lastOrNull()
            if (last != null && (t.first < last.start || w.cy - last.y > 6 * h)) break
            rows.add(Row(w.cy, t.first, t.second))
        }
        val spacing = if (rows.size > 1) median(rows.zipWithNext { a, b -> b.y - a.y }) else 3 * h

        val hx = head.x
        val nextHead = words.filter {
            classKey(it.t) != null && it.x > hx + 4 * h && abs(it.cy - head.cy) < 3 * h + 0.06f * (it.x - hx)
        }.minOfOrNull { it.x }
        val farRight = nextHead?.let { it - 0.8f * h } ?: (hx + 12 * h)

        fun borders(from: Float, to: Float, left: Float, right: Float): Pair<Float, Float> {
            val xs = verticalLines(mask, image.w, image.h, from, to)
            val l = xs.filter { it < hx + 0.5f * h && it > hx - 5 * h }.maxOrNull() ?: left
            val r = xs.filter { it > hx + 2 * h && it < farRight + 3 * h }.minOrNull() ?: right
            return l to r
        }
        val (headLeft, headRight) = borders(head.cy - h, head.cy + h, hx - h, farRight)

        return rows.mapIndexed { i, row ->
            val (left, right) = borders(row.y - 0.4f * spacing, row.y + 0.4f * spacing, headLeft, headRight)
            var cell = words.filter { w ->
                w.cx > left && w.cx < right && w.c >= 20 && (w.t.length > 1 || w.c >= 60) &&
                    w.t.any { it.isLetterOrDigit() } &&
                    rows.indices.minByOrNull { abs(rows[it].y - w.cy) } == i &&
                    abs(row.y - w.cy) <= min(0.5f * spacing, 0.85f * h)
            }
            // Read the cell on its own and keep the more confident version.
            val cy0 = max(0, (row.y - 0.8f * h).toInt())
            val cy1 = min(image.h, (row.y + 0.8f * h).toInt())
            val cx0 = max(0, (left + 6).toInt())
            val cx1 = min(image.w, (right - 6).toInt())
            if (cx1 - cx0 > h && cy1 > cy0 && inkShare(image, cx0, cy0, cx1, cy1) > 0.015f) {
                val framed = Bitmap.createBitmap(cx1 - cx0 + 24, cy1 - cy0 + 24, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(framed)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(page, Rect(cx0, cy0, cx1, cy1), Rect(12, 12, 12 + cx1 - cx0, 12 + cy1 - cy0), null)
                val alone = ocr(api, framed, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
                    .filter { w -> w.t.any { it.isLetterOrDigit() } && (w.t.length > 1 || w.c >= 60) }
                if (alone.isNotEmpty() && (cell.isEmpty() || score(alone) > score(cell))) cell = alone
            }
            row to tidy(cell.sortedBy { it.x }.joinToString(" ") { it.t })
        }
    }

    private fun tidy(s: String): String = s
        .filterNot { it in "|_‚‘’'\"«»[]{}<>=~^*" }
        .replace(Regex("""\s*-[\s-]*"""), "-")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '.', ',', ':', ';', '-', '—', '–')
}
