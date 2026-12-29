package com.school.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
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
    private class Word(val x: Int, val y: Int, val w: Int, val h: Int, val t: String)
    private class Gray(val w: Int, val h: Int, val p: ByteArray) {
        fun at(i: Int) = p[i].toInt() and 255
    }
    private class Row(val start: Int, val end: Int, val subject: String)
    private class Page(val g: Gray, val horizontal: BooleanArray, val vertical: BooleanArray)

    private const val TIME_CHARS = "0123456789.:-"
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
            val rows = readTable(api, bitmap, target)
            val length = Storage.lessonMinutesForDay(settings, day)
            rows.filter { it.subject.isNotEmpty() }.mapIndexed { index, row ->
                val end = if (row.end > row.start) row.end else row.start + length
                Lesson(index + 1, clock(row.start), clock(end), row.subject)
            }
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

    private fun scaled(src: Bitmap, side: Int): Bitmap {
        val k = side.toFloat() / max(src.width, src.height)
        return Bitmap.createScaledBitmap(
            src, max(1, (src.width * k).roundToInt()), max(1, (src.height * k).roundToInt()), true
        )
    }

    private fun gray(b: Bitmap): Gray {
        val out = ByteArray(b.width * b.height)
        val line = IntArray(b.width)
        for (y in 0 until b.height) {
            b.getPixels(line, 0, b.width, 0, y, b.width, 1)
            for (x in 0 until b.width) {
                val c = line[x]
                out[y * b.width + x] = ((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000).toByte()
            }
        }
        return Gray(b.width, b.height, out)
    }

    /** Pixels darker than their neighbourhood. */
    private fun inkMask(g: Gray): BooleanArray {
        val w = g.w
        val h = g.h
        val r = max(1, max(w, h) / 106)
        val sum = IntArray((w + 1) * (h + 1)) // differences stay correct even if a total overflows
        for (y in 0 until h) {
            var line = 0
            for (x in 0 until w) {
                line += g.at(y * w + x)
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
            g.at(i) * 100L * (x1 - x0) * (y1 - y0) < total.toLong() * 85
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
                if (i < length) {
                    val p = first + i * step
                    // lines are thickened by one pixel so that a slight tilt does not break them
                    val dark = if (vertical) {
                        ink[p] || (line > 0 && ink[p - 1]) || (line < w - 1 && ink[p + 1])
                    } else {
                        ink[p] || (line > 0 && ink[p - w])
                    }
                    if (dark) continue
                }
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
        for (i in -30..30) {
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

    private fun straighten(src: Bitmap): Bitmap {
        val slope = skew(gray(scaled(src, 1400)))
        if (abs(slope) <= 0.004f) return src
        val matrix = Matrix().apply { setRotate(-Math.toDegrees(atan(slope.toDouble())).toFloat()) }
        val bounds = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        matrix.mapRect(bounds)
        matrix.postTranslate(-bounds.left, -bounds.top)
        val out = Bitmap.createBitmap(bounds.width().toInt(), bounds.height().toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.GRAY)
        canvas.drawBitmap(src, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    // ---------- recognition ----------

    /** Class headers of one grade, searched tile by tile so that small text is not lost. */
    private suspend fun headers(api: TessBaseAPI, page: Bitmap, grade: String): List<Word> {
        val found = mutableListOf<Word>()
        for (top in 0 until max(1, page.height - 200) step 600) {
            for (left in 0 until max(1, page.width - 200) step 600) {
                coroutineContext.ensureActive()
                val part = Bitmap.createBitmap(page, left, top, min(800, page.width - left), min(800, page.height - top))
                val tile = Bitmap.createScaledBitmap(part, (part.width * 1.8f).toInt(), (part.height * 1.8f).toInt(), true)
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
                api.setImage(tile)
                api.getUTF8Text()
                val words = api.resultIterator ?: continue
                val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
                words.begin()
                do {
                    val key = classKey(words.getUTF8Text(level).orEmpty()) ?: continue
                    if (key.dropLast(1) != grade) continue
                    val r = words.getBoundingRect(level)
                    val word = Word(left + (r.left / 1.8f).toInt(), top + (r.top / 1.8f).toInt(),
                        (r.width() / 1.8f).toInt(), (r.height() / 1.8f).toInt(), key)
                    if (found.none { abs(it.x - word.x) < it.h && abs(it.y - word.y) < it.h }) found.add(word)
                } while (words.next(level))
            }
        }
        return found
    }

    /** One table cell, enlarged and cleaned; null if it is empty. */
    private fun cell(g: Gray, x0: Int, x1: Int, y0: Int, y1: Int, height: Int): Bitmap? {
        val margin = max(2, ((y1 - y0) * 0.08f).toInt())
        val left = max(0, x0 + 4)
        val top = max(0, y0 + margin)
        val w = min(g.w, x1 - 3) - left
        val h = min(g.h, y1 - margin + 1) - top
        if (w < 10 || h < 6) return null
        val source = IntArray(w * h) {
            val v = g.at((top + it / w) * g.w + left + it % w)
            Color.rgb(v, v, v)
        }
        val k = height.toFloat() / h
        val big = Bitmap.createScaledBitmap(
            Bitmap.createBitmap(source, w, h, Bitmap.Config.ARGB_8888),
            (w * k).toInt().coerceIn(1, 2400), height, true
        )
        val bw = big.width
        val bh = big.height
        val px = IntArray(bw * bh)
        big.getPixels(px, 0, bw, 0, 0, bw, bh)
        val histogram = IntArray(256)
        for (i in px.indices) {
            px[i] = Color.red(px[i])
            histogram[px[i]]++
        }
        fun percentile(share: Float): Int {
            var n = 0
            for (v in 0..255) {
                n += histogram[v]
                if (n >= px.size * share) return v
            }
            return 255
        }
        val paper = percentile(0.9f)
        val black = percentile(0.02f)
        if (paper - black < 40) return null
        for (i in px.indices) px[i] = ((px[i] - black) * 255 / (paper - black)).coerceIn(0, 255)
        // Remove leftovers of the borders.
        val rows = (0 until bh).filter { y -> (0 until bw).count { px[y * bw + it] < 128 } > bw * 0.85f }
        val columns = (0 until bw).filter { x -> (0 until bh).count { px[it * bw + x] < 128 } > bh * 0.9f }
        for (y in rows) for (x in 0 until bw) px[y * bw + x] = 255
        for (x in columns) for (y in 0 until bh) px[y * bw + x] = 255
        if (px.count { it < 128 } < px.size * 0.01f) return null
        for (i in px.indices) px[i] = Color.rgb(px[i], px[i], px[i])
        val out = Bitmap.createBitmap(bw + 32, bh + 32, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        out.setPixels(px, 0, bw, 16, 16, bw, bh)
        return out
    }

    private suspend fun read(api: TessBaseAPI, image: Bitmap, mode: Int, allowed: String = ""): Pair<String, Int> {
        coroutineContext.ensureActive()
        api.setPageSegMode(mode)
        api.setVariable("tessedit_char_whitelist", allowed)
        api.setImage(image)
        val text = api.getUTF8Text().orEmpty().trim()
        val confidence = api.meanConfidence()
        api.setVariable("tessedit_char_whitelist", "")
        return text to confidence
    }

    /** A subject cell read at two sizes; the more confident result wins. */
    private suspend fun subject(api: TessBaseAPI, g: Gray, x0: Int, x1: Int, y0: Int, y1: Int): String {
        var best = "" to -1
        for (height in intArrayOf(64, 96)) {
            val image = cell(g, x0, x1, y0, y1, height) ?: continue
            val result = read(api, image, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
            if (result.first.isNotEmpty() && result.second > best.second) best = result
            if (best.second > 85) break
        }
        return tidy(best.first).replace(Regex("""^\S\s+(?=\S{3})"""), "")
    }

    private fun tidy(s: String): String = s
        .filterNot { it in "|_‚‘’'\"`«»[]{}<>=~^*" }
        .replace(Regex("""\s*-[\s-]*"""), "-")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '.', ',', ':', ';', '-', '—', '–')

    // ---------- table geometry ----------

    private fun groups(values: List<Int>, gap: Int): List<Int> {
        val out = mutableListOf<MutableList<Int>>()
        for (v in values) {
            if (out.isNotEmpty() && v - out.last().last() <= gap) out.last().add(v) else out.add(mutableListOf(v))
        }
        return out.map { it.average().toInt() }
    }

    /** x positions of vertical borders around the text line at [y]. */
    private fun verticalBorders(page: Page, y: Int, h: Int): List<Int> {
        val w = page.g.w
        val a = max(0, y - (1.2f * h).toInt())
        val b = min(page.g.h, y + (1.8f * h).toInt())
        if (b <= a) return emptyList()
        val dark = (0 until w).filter { x -> (a until b).count { page.vertical[it * w + x] } > (b - a) * 0.6f }
        return groups(dark, max(6, (h * 0.4f).toInt()))
    }

    private fun horizontalBorders(page: Page, x0: Int, x1: Int, y0: Int, y1: Int): List<Int> {
        val w = page.g.w
        if (x1 <= x0) return emptyList()
        val dark = (y0 until y1).filter { y -> (x0 until x1).count { page.horizontal[y * w + it] } > (x1 - x0) * 0.35f }
        return groups(dark, 4)
    }

    /** Follows the horizontal border at [start] from [from] to [to]; perspective bends it. */
    private fun trace(page: Page, start: Int, from: Int, to: Int): Int {
        val w = page.g.w
        val step = if (to < from) -10 else 10
        var x = from
        var y = start
        while ((x - to) * step < 0) {
            x += step
            val left = max(0, x - 5)
            val right = min(w, x + 5)
            if (right <= left) break
            val share = (max(0, y - 4) until min(page.g.h, y + 5)).map { row ->
                row to (left until right).count { page.horizontal[row * w + it] }
            }
            val most = share.maxOfOrNull { it.second } ?: break
            if (most > (right - left) * 0.4f) {
                y = share.filter { it.second >= most * 0.9f }.minByOrNull { abs(it.first - y) }!!.first
            }
        }
        return y
    }

    /** The column of [target] in the header row where a class of the same grade was found. */
    private suspend fun column(api: TessBaseAPI, page: Page, hit: Word, target: String): Word? {
        if (hit.t == target) return hit
        val h = hit.h
        val columns = verticalBorders(page, hit.y + h / 2, h)
            .zipWithNext().filter { (a, b) -> b - a > 2.5f * h }
        val own = columns.indexOfFirst { hit.x + hit.w / 2 in it.first..it.second }
        if (own < 0) return null
        fun header(c: Pair<Int, Int>) = Word(
            c.first + (0.35f * (c.second - c.first)).toInt(), hit.y, (0.3f * (c.second - c.first)).toInt(), h, target
        )
        for (i in columns.indices.sortedBy { abs(it - own) }) {
            if (i == own || abs(i - own) > 6) continue
            val image = cell(page.g, columns[i].first, columns[i].second,
                hit.y - (0.4f * h).toInt(), hit.y + (1.4f * h).toInt(), 70) ?: continue
            if (classKey(read(api, image, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE).first) == target) {
                return header(columns[i])
            }
        }
        val order = "абв"
        if (hit.t.last() in order && target.last() in order) {
            val i = own + order.indexOf(target.last()) - order.indexOf(hit.t.last())
            if (i in columns.indices) return header(columns[i])
        }
        if (target.last() == 'а') {
            // "а" is the first class: the column right after the column with times.
            for (i in own - 1 downTo max(0, own - 6)) {
                var times = 0
                for (k in 1..4) {
                    val top = hit.y + (k * 2 * h - 0.3f * h).toInt()
                    val image = cell(page.g, columns[i].first, columns[i].second, top, top + 2 * h, 90) ?: continue
                    val text = read(api, image, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, TIME_CHARS).first
                    if (text.lines().any { parseTime(it) != null }) times++
                }
                if (times >= 2) return header(columns[i + 1])
            }
        }
        return null
    }

    private suspend fun timeIn(
        api: TessBaseAPI, g: Gray, x0: Int, x1: Int, y0: Int, y1: Int
    ): Pair<Pair<Int, Int>?, Boolean> {
        var written = false
        for ((height, allowed) in listOf(110 to TIME_CHARS, 80 to TIME_CHARS, 150 to "", 110 to "")) {
            val image = cell(g, x0, x1, y0, y1, height) ?: continue
            written = true
            val text = read(api, image, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, allowed).first
            val time = text.lines().firstNotNullOfOrNull { parseTime(it) }
            if (time != null) return time to true
        }
        return null to written
    }

    /** Walks down the class column row by row. */
    private suspend fun rows(api: TessBaseAPI, page: Page, head: Word): List<Row> {
        val g = page.g
        val h = head.h
        val cy = head.y + h / 2
        val vs = verticalBorders(page, cy, h)
        val lefts = vs.filter { it < head.x + head.w * 0.3f }
        val xl = lefts.lastOrNull() ?: return emptyList()
        val xr = vs.firstOrNull { it > head.x + head.w * 0.7f } ?: return emptyList()
        val a = xl + (xr - xl) / 5
        val b = xr - (xr - xl) / 5
        val lines = horizontalBorders(page, a, b, max(0, cy - 3 * h), min(g.h, cy + 40 * h))
            .dropWhile { it <= cy + h * 0.3f }

        // The time column is the nearest column on the left whose cells contain a time.
        var time: Pair<Int, Int>? = null
        val left = lefts.reversed()
        for (i in 1 until min(left.size, 7)) {
            val x0 = left[i]
            val x1 = left[i - 1]
            if (x1 - x0 < 2 * h) continue
            var hits = 0
            for (k in 0 until min(4, lines.size - 1)) {
                val middle = (x0 + x1) / 2
                val image = cell(g, x0, x1, trace(page, lines[k], a, middle), trace(page, lines[k + 1], a, middle), 70)
                    ?: continue
                val text = read(api, image, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, TIME_CHARS).first
                if (text.lines().any { parseTime(it) != null }) hits++
            }
            if (hits >= 2) {
                time = x0 to x1
                break
            }
        }
        val (tx0, tx1) = time ?: return emptyList()
        val middle = (tx0 + tx1) / 2

        val out = mutableListOf<Row>()
        var last = -1
        var missed = 0
        for ((top, bottom) in lines.zipWithNext()) {
            if (bottom - top < h * 0.7f) continue
            if (bottom - top > 6 * h) break
            val name = subject(api, g, xl, xr, top, bottom)
            if (name.length <= 4 && classKey(name) != null && name.last().isLetter()) break
            val (seen, written) = timeIn(api, g, tx0, tx1, trace(page, top, a, middle), trace(page, bottom, a, middle))
            var found = seen
            if (found == null && written && name.length >= 3 && out.size >= 2) {
                // Unreadable time: continue the rhythm of the two rows above.
                val before = out[out.size - 2]
                val previous = out.last()
                if (previous.end > 0 && before.end > 0) {
                    val start = previous.end + (previous.start - before.end).coerceIn(5, 20)
                    found = start to start + previous.end - previous.start
                }
            }
            if (found == null || found.first < last) {
                missed++
                if (missed >= 2 && out.isNotEmpty()) break
                continue
            }
            missed = 0
            last = found.first
            out.add(Row(found.first, found.second, name))
        }
        return out
    }

    private suspend fun readTable(api: TessBaseAPI, original: Bitmap, target: String): List<Row> {
        val src = straighten(original)
        var photo: Bitmap = scaled(src, 3200)
        var hits = headers(api, photo, target.dropLast(1))
        if (hits.isEmpty()) {
            photo = scaled(src, 4200) // small or distant sheet
            hits = headers(api, photo, target.dropLast(1))
        }
        if (hits.isEmpty()) return emptyList()
        val g = gray(photo)
        val side = max(g.w, g.h)
        val ink = inkMask(g)
        val page = Page(g, runs(ink, g.w, g.h, side / 110, false), runs(ink, g.w, g.h, side / 180, true))

        var best = emptyList<Row>()
        val tried = mutableListOf<Word>()
        for (hit in hits.sortedBy { it.t != target }.take(5)) {
            val head = column(api, page, hit, target) ?: continue
            if (tried.any { abs(it.x - head.x) < head.w && abs(it.y - head.y) < head.h * 2 }) continue
            tried.add(head)
            val result = rows(api, page, head)
            if (result.count { it.subject.isNotEmpty() } > best.count { it.subject.isNotEmpty() }) best = result
            if (best.count { it.subject.isNotEmpty() } >= 5) break
        }
        return best
    }
}
