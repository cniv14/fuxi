package org.fcitx.fcitx5.android.input.fuxi

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.tanh

internal data class PathScore(val text: String, val decoder: Float, val parts: Int,
                              val raw: Int, val english: Int, val wubi: Int)

/** CPU port of student.py, for the order-4 checkpoint. All scoring stays on device. */
internal class Student(bytes: ByteArray) {
    private val keys: IntArray
    private val counts: FloatArray
    private val mean: FloatArray
    private val scale: FloatArray
    private val weights: FloatArray
    private val bias: FloatArray
    private val output: FloatArray
    private val latin = Regex("[A-Za-z]+")

    init {
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(input.int == 0x34535846)
        val n = input.int
        require(n > 0 && n <= input.remaining() / 8)
        keys = IntArray(n) { input.int }
        fun floats(count: Int) = FloatArray(count) { input.float }
        counts = floats(n)
        mean = floats(72)
        scale = floats(72)
        weights = floats(72 * 32)
        bias = floats(32)
        output = floats(32)
        check(!input.hasRemaining())
    }

    private fun features(p: PathScore): FloatArray {
        val text = p.text
        val s = "^" + latin.replace(text, "@") + "$"
        // Match Python's Unicode code points, including supplementary Han.
        val offsets = IntArray(s.codePointCount(0, s.length) + 1)
        for (i in 1..offsets.lastIndex)
            offsets[i] = s.offsetByCodePoints(offsets[i - 1], 1)
        val size = (offsets.lastIndex - 2).coerceAtLeast(1).toFloat()
        val x = floatArrayOf(
            p.decoder, p.decoder / size, p.parts / size, p.raw.toFloat(), p.english.toFloat(),
            p.wubi / size, text.codePointCount(0, text.length).toFloat(), size,
            text.count { it == '@' }.toFloat(), latin.findAll(text).count().toFloat(),
            if (s[1] == '@') 1f else 0f, if (s[s.lastIndex - 1] == '@') 1f else 0f
        ).copyOf(36)
        val crc = CRC32()
        var column = 12
        for (order in 1..4) {
            val freq = FloatArray((offsets.size - order).coerceAtLeast(1))
            for (i in 0 until offsets.size - order) {
                crc.reset()
                crc.update(s.substring(offsets[i], offsets[i + order]).encodeToByteArray())
                val index = keys.binarySearch(crc.value.toInt() xor Int.MIN_VALUE)
                if (index >= 0) freq[i] = counts[index]
            }
            x[column++] = freq.min()
            x[column++] = freq.max()
            x[column++] = freq.average().toFloat()
            x[column++] = freq.count { it == 0f }.toFloat() / freq.size
            x[column++] = freq.first()
            x[column++] = freq.last()
        }
        return x
    }

    fun score(paths: List<PathScore>): FloatArray {
        if (paths.size < 2) return FloatArray(paths.size)
        val rows = paths.map(::features)
        val center = FloatArray(36)
        for (row in rows) for (j in row.indices) center[j] += row[j]
        for (j in center.indices) center[j] = center[j] / rows.size
        return FloatArray(paths.size) { i ->
            val hidden = bias.copyOf()
            for (j in mean.indices) {
                val x = if (j < 36) rows[i][j] else rows[i][j - 36] - center[j - 36]
                val z = ((x - mean[j]) / scale[j]).coerceIn(-5f, 5f)
                for (k in hidden.indices) hidden[k] += weights[j * 32 + k] * z
            }
            var total = 0f
            for (k in hidden.indices) total += tanh(hidden[k]) * output[k]
            total
        }
    }
}
