package com.platecam

import kotlin.math.abs

/**
 * A small QR code writer: text as bytes, medium error correction, versions 1 to 6 (up to 106 bytes).
 * That is enough for the Workbench login, and saves a library.
 */
class Qr private constructor(val size: Int) {
    private val dark = Array(size) { BooleanArray(size) }
    private val fixed = Array(size) { BooleanArray(size) }

    operator fun get(x: Int, y: Int) = dark[y][x]

    private fun set(x: Int, y: Int, on: Boolean) {
        dark[y][x] = on
        fixed[y][x] = true
    }

    private fun drawPatterns() {
        for (i in 0 until size) {
            set(6, i, i % 2 == 0)
            set(i, 6, i % 2 == 0)
        }
        for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) for (dy in -4..4) for (dx in -4..4) {
            val x = cx + dx
            val y = cy + dy
            if (x in 0 until size && y in 0 until size) set(x, y, maxOf(abs(dx), abs(dy)).let { it != 2 && it != 4 })
        }
        // One small square in the corner without a finder, from version 2 up.
        if (size > 21) for (dy in -2..2) for (dx in -2..2) set(size - 7 + dx, size - 7 + dy, maxOf(abs(dx), abs(dy)) != 1)
        drawFormat(0)
    }

    private fun drawFormat(mask: Int) {
        var rem = mask // Medium correction is written as 00.
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = (mask shl 10 or rem) xor 0x5412
        fun bit(i: Int) = bits ushr i and 1 == 1
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6))
        set(8, 8, bit(7))
        set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))
        for (i in 0..7) set(size - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true)
    }

    private fun drawData(data: ByteArray) {
        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (step in 0 until size) for (j in 0..1) {
                val x = right - j
                val up = (right + 1) and 2 == 0
                val y = if (up) size - 1 - step else step
                if (!fixed[y][x] && i < data.size * 8) {
                    dark[y][x] = data[i ushr 3].toInt() ushr (7 - (i and 7)) and 1 == 1
                    i++
                }
            }
            right -= 2
        }
    }

    private fun applyMask(mask: Int) {
        for (y in 0 until size) for (x in 0 until size) if (!fixed[y][x]) {
            val flip = when (mask) {
                0 -> (x + y) % 2
                1 -> y % 2
                2 -> x % 3
                3 -> (x + y) % 3
                4 -> (x / 3 + y / 2) % 2
                5 -> x * y % 2 + x * y % 3
                6 -> (x * y % 2 + x * y % 3) % 2
                else -> ((x + y) % 2 + x * y % 3) % 2
            } == 0
            if (flip) dark[y][x] = !dark[y][x]
        }
    }

    /** How hard this pattern is to read: long runs, blocks, false finders and too much of one colour. */
    private fun penalty(): Int {
        var score = 0
        for (turned in listOf(false, true)) for (a in 0 until size) {
            val line = BooleanArray(size) { b -> if (turned) dark[b][a] else dark[a][b] }
            var run = 1
            for (b in 1..size) {
                if (b < size && line[b] == line[b - 1]) run++
                else {
                    if (run >= 5) score += run - 2
                    run = 1
                }
            }
            for (b in 0..size - 11) if (FALSE_FINDERS.any { f -> f.indices.all { f[it] == line[b + it] } }) score += 40
        }
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = dark[y][x]
            if (c == dark[y][x + 1] && c == dark[y + 1][x] && c == dark[y + 1][x + 1]) score += 3
        }
        val share = dark.sumOf { row -> row.count { it } } * 100 / (size * size)
        return score + abs(share - 50) / 5 * 10
    }

    companion object {
        /** For each version: how many blocks, the data bytes and the correction bytes in each. */
        private val VERSIONS = listOf(Triple(1, 16, 10), Triple(1, 28, 16), Triple(1, 44, 26), Triple(2, 32, 18), Triple(2, 43, 24), Triple(4, 27, 16))
        private val FALSE_FINDERS = listOf("10111010000", "00001011101").map { s -> BooleanArray(11) { s[it] == '1' } }

        fun of(text: String): Qr? {
            val bytes = text.toByteArray()
            val v = VERSIONS.indexOfFirst { (blocks, data, _) -> bytes.size + 2 <= blocks * data }
            if (v < 0) return null
            val (blocks, data, extra) = VERSIONS[v]
            val message = message(bytes, blocks * data)
            val parts = List(blocks) { message.copyOfRange(it * data, (it + 1) * data) }
            val checks = parts.map { correction(it, extra) }
            val all = ByteArray(blocks * (data + extra)) { i ->
                if (i < blocks * data) parts[i % blocks][i / blocks] else (i - blocks * data).let { checks[it % blocks][it / blocks] }
            }
            return (0..7).map { mask ->
                Qr(21 + 4 * v).apply {
                    drawPatterns()
                    drawData(all)
                    applyMask(mask)
                    drawFormat(mask)
                }
            }.minBy { it.penalty() }
        }

        /** A header that says "bytes, this many", the bytes, and filler. */
        private fun message(bytes: ByteArray, room: Int): ByteArray {
            val nibbles = ArrayList<Int>(room * 2)
            nibbles += 4
            fun add(b: Int) { nibbles += b ushr 4 and 15; nibbles += b and 15 }
            add(bytes.size)
            bytes.forEach { add(it.toInt()) }
            nibbles += 0
            var filler = 0xEC
            while (nibbles.size < room * 2) { add(filler); filler = filler xor 0xEC xor 0x11 }
            return ByteArray(room) { (nibbles[it * 2] shl 4 or nibbles[it * 2 + 1]).toByte() }
        }

        private fun times(a: Int, b: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor ((b ushr i and 1) * a)
            }
            return z
        }

        /** Reed-Solomon bytes, so the code still reads with a reflection on part of it. */
        private fun correction(data: ByteArray, count: Int): ByteArray {
            val divisor = IntArray(count).also { it[count - 1] = 1 }
            var root = 1
            repeat(count) {
                for (j in 0 until count) {
                    divisor[j] = times(divisor[j], root)
                    if (j + 1 < count) divisor[j] = divisor[j] xor divisor[j + 1]
                }
                root = times(root, 2)
            }
            val rest = IntArray(count)
            for (b in data) {
                val factor = (b.toInt() and 255) xor rest[0]
                for (j in 0 until count) rest[j] = (if (j + 1 < count) rest[j + 1] else 0) xor times(divisor[j], factor)
            }
            return ByteArray(count) { rest[it].toByte() }
        }
    }
}
