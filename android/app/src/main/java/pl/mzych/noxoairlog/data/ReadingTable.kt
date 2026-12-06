package pl.mzych.noxoairlog.data

/**
 * The stored history, kept column by column in small arrays: ~33 bytes per reading instead of
 * ~450 for a [Reading] object (a year measured ≈ 31 MB with spare room, instead of ≈ 235 MB). Values are the device's own
 * integers, scaled into a Short, so nothing is lost; a [Reading] is built only when one is read.
 *
 * Append-only. [snapshot] is a read-only list that later [add]s never change, so screens can read it
 * while a sync appends. One table is one stretch of time: a store that loads older months only on
 * demand can keep several.
 */
class ReadingTable(capacity: Int = 1024) {
    private var cols = Columns(capacity)
    private var size = 0
    // Text codes (wacd, clsc) as 1-byte indexes; fixed array, never reallocated, so snapshots can read it.
    private val codes = arrayOfNulls<String>(256).also { it[0] = "" }   // 0 = "" (not logged)
    private var codeCount = 1

    fun add(r: Reading) {
        if (size == cols.t.size) cols = cols.grownTo(size + size / 2)   // ×1.5 like ArrayList: at most ⅓ unused
        val c = cols
        c.t[size] = r.t
        VALUES.forEachIndexed { k, f -> c.v[k][size] = encode(f.get(r), SCALES[k]) }
        c.flags[size] = ((if (r.misting) 1 else 0) or (if (r.powerOn) 2 else 0)).toByte()
        c.wacd[size] = code(r.wacd)
        c.clsc[size] = code(r.clsc)
        size++
    }

    fun snapshot(): List<Reading> = Snapshot(cols, size, codes)

    private fun code(s: String): Byte {
        for (i in 0 until codeCount) if (codes[i] == s) return i.toByte()
        // shortcut: past 256 distinct codes new ones read back as "" (not logged); the device uses about 10.
        if (codeCount == codes.size) return 0
        codes[codeCount] = s
        return (codeCount++).toByte()
    }

    private class Columns(n: Int) {
        val t = LongArray(n)
        val v = Array(VALUES.size) { ShortArray(n) }
        val flags = ByteArray(n)
        val wacd = ByteArray(n)
        val clsc = ByteArray(n)

        fun grownTo(n: Int) = Columns(n).also { g ->
            t.copyInto(g.t); flags.copyInto(g.flags); wacd.copyInto(g.wacd); clsc.copyInto(g.clsc)
            v.forEachIndexed { k, col -> col.copyInto(g.v[k]) }
        }
    }

    private class Snapshot(private val c: Columns, override val size: Int, private val codes: Array<String?>) :
        AbstractList<Reading>(), RandomAccess, RowTimes {
        override fun t(i: Int) = c.t[i]

        override fun get(index: Int): Reading {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            fun v(k: Int) = decode(c.v[k][index], k)
            val flags = c.flags[index].toInt()
            return Reading(
                t = c.t[index], pm25 = v(0), pm10 = v(1), voc = v(2), nox = v(3), hcho = v(4),
                tempC = v(5), humidityPct = v(6), misting = (flags and 1) != 0, powerOn = (flags and 2) != 0,
                wacd = codes[c.wacd[index].toInt() and 0xFF]!!, hflr = v(7), cltr = v(8), wath = v(9),
                cdrr = v(10), clsc = codes[c.clsc[index].toInt() and 0xFF]!!,
            )
        }

        // Compose compares state with equals: two views of the same columns are equal when their sizes
        // are, without building every row.
        override fun equals(other: Any?) =
            if (other is Snapshot && other.c === c) other.size == size else super.equals(other)

        override fun hashCode() = super.hashCode()
    }

    private companion object {
        val VALUES = listOf(Reading::pm25, Reading::pm10, Reading::voc, Reading::nox, Reading::hcho, Reading::tempC,
            Reading::humidityPct, Reading::hflr, Reading::cltr, Reading::wath, Reading::cdrr)
        // ×10 for VOC/NOx (raw/10), ×1000 for HCHO (raw/1000), ×100 for °C (2 decimals), ×10 for humidity to be safe.
        val SCALES = intArrayOf(1, 1, 10, 10, 1000, 100, 10, 1, 1, 1, 1)
        const val MISSING = Short.MIN_VALUE

        fun encode(v: Double?, scale: Int): Short {
            if (v == null || v.isNaN()) return MISSING
            val k = Math.round(v * scale)
            return if (k > Short.MAX_VALUE || k <= MISSING) MISSING else k.toShort()   // impossible value → missing
        }

        // One shared boxed Double per stored value and scale: reading a row then allocates only the Reading,
        // not 11 boxes (the device repeats a few hundred distinct values). Filled lazily; a race only makes a twin.
        val SLOT = SCALES.map { listOf(1, 10, 100, 1000).indexOf(it) }.toIntArray()
        val BOXES = Array(4) { arrayOfNulls<Double>(65536) }

        // Division (not × 0.1) gives the same Double the collector's raw / 10 does.
        fun decode(k: Short, col: Int): Double? {
            if (k == MISSING) return null
            val boxes = BOXES[SLOT[col]]
            return boxes[k + 32768] ?: (k / SCALES[col].toDouble()).also { boxes[k + 32768] = it }
        }
    }
}

/** Duplicate timestamps (old double-logger rows): keep the last of each, like the dashboard. No copy when there are none. */
fun List<Reading>.lastPerTimestamp(): List<Reading> {
    fun dup(i: Int) = i < lastIndex && timeAt(i + 1) == timeAt(i)
    val dups = indices.count(::dup)
    if (dups == 0) return this
    val idx = IntArray(size - dups)
    var k = 0
    for (i in indices) if (!dup(i)) idx[k++] = i
    return object : AbstractList<Reading>(), RandomAccess, RowTimes {
        override val size = idx.size
        override fun get(index: Int) = this@lastPerTimestamp[idx[index]]
        override fun t(i: Int) = this@lastPerTimestamp.timeAt(idx[i])
    }
}

/** A list that can tell a row's time without building the row (the compact store and views of it). */
internal interface RowTimes {
    fun t(i: Int): Long
}

/** Time of row [i]. On the compact store, scans by time read only the time column: much faster. */
fun List<Reading>.timeAt(i: Int): Long = if (this is RowTimes) t(i) else this[i].t

/** Same as `filter { it.t in start until end }`, but builds only the rows it keeps. */
fun List<Reading>.between(start: Long, end: Long): List<Reading> {
    val out = ArrayList<Reading>()
    for (i in indices) if (timeAt(i).let { it >= start && it < end }) out += this[i]
    return out
}

/** Same as `indexOfFirst { it.t >= t }`. */
fun List<Reading>.firstAtOrAfter(t: Long): Int {
    for (i in indices) if (timeAt(i) >= t) return i
    return -1
}

/** Same as `indexOfLast { it.t <= t }`. */
fun List<Reading>.lastAtOrBefore(t: Long): Int {
    for (i in lastIndex downTo 0) if (timeAt(i) <= t) return i
    return -1
}
