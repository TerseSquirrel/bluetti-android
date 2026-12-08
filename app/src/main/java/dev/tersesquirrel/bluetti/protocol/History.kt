package dev.tersesquirrel.bluetti.protocol

import java.io.File

/** One point of history; [t] in epoch seconds. */
data class Sample(val t: Double, val powerIn: Double, val powerOut: Double, val soc: Double?)

/**
 * Reading history: every sample for the last hour, one-minute averages for 24 hours.
 *
 * Kept in memory and saved to a file, so the 24 h chart survives restarts.
 * Thread-safe: readings arrive on the monitor's thread, the chart reads on the UI's.
 */
class History(private val file: File? = null) {
    private val lock = Any()
    private var raw = ArrayList<Sample>()
    private var minutes = ArrayList<Sample>()
    private var bucket = ArrayList<Sample>()
    private var bucketStart: Double? = null

    init {
        if (file != null) load()
    }

    fun add(powerIn: Double, powerOut: Double, soc: Double?, t: Double = now()): Unit = synchronized(lock) {
        val s = Sample(t, powerIn, powerOut, soc)
        raw.add(s)
        val minute = t - t % 60
        if (bucketStart != null && minute != bucketStart) flushBucket()
        bucketStart = minute
        bucket.add(s)
        trim(t)
    }

    /** Samples for the last [seconds]: raw up to an hour, minute averages beyond. */
    fun series(seconds: Double, now: Double = now()): List<Sample> = synchronized(lock) {
        val start = now - seconds
        if (seconds <= RAW_SECONDS) return raw.filter { it.t >= start }
        val current = if (bucket.isNotEmpty()) listOf(average(bucket)) else emptyList()
        (minutes + current).filter { it.t >= start }
    }

    private fun flushBucket() {
        if (bucket.isNotEmpty()) minutes.add(average(bucket))
        bucket = ArrayList()
    }

    private fun trim(now: Double) {
        if (raw.isNotEmpty() && raw[0].t < now - RAW_SECONDS) {
            raw = ArrayList(raw.filter { it.t >= now - RAW_SECONDS })
        }
        if (minutes.isNotEmpty() && minutes[0].t < now - MINUTE_SECONDS) {
            minutes = ArrayList(minutes.filter { it.t >= now - MINUTE_SECONDS })
        }
    }

    // ----------------------------------------------------------- persistence
    // Text, one sample per line: "r|m,t,in,out,soc" (soc empty when unknown).

    fun save() {
        val f = file ?: return
        val text = synchronized(lock) {
            val sb = StringBuilder("v1\n")
            for (s in raw) sb.line('r', s)
            for (s in minutes) sb.line('m', s)
            if (bucket.isNotEmpty()) sb.line('m', average(bucket))
            sb.toString()
        }
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun load(): Unit = synchronized(lock) {
        val f = file ?: return
        try {
            if (!f.exists()) return
            val newRaw = ArrayList<Sample>()
            val newMinutes = ArrayList<Sample>()
            f.readLines().drop(1).forEach { line ->
                val p = line.split(',')
                if (p.size != 5) return@forEach
                val s = Sample(p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toDoubleOrNull())
                when (p[0]) {
                    "r" -> newRaw.add(s)
                    "m" -> newMinutes.add(s)
                }
            }
            raw = newRaw
            minutes = newMinutes
        } catch (e: Exception) {
            raw = ArrayList()
            minutes = ArrayList()
        }
        trim(now())
    }

    private fun StringBuilder.line(kind: Char, s: Sample) {
        append(kind).append(',').append(s.t).append(',').append(s.powerIn).append(',')
            .append(s.powerOut).append(',').append(s.soc ?: "").append('\n')
    }

    companion object {
        const val RAW_SECONDS = 3600.0
        const val MINUTE_SECONDS = 24 * 3600.0

        fun now(): Double = System.currentTimeMillis() / 1000.0

        private fun average(samples: List<Sample>): Sample {
            val n = samples.size
            val socs = samples.mapNotNull { it.soc }
            val t0 = samples[0].t
            return Sample(
                t = t0 - t0 % 60 + 30,
                powerIn = samples.sumOf { it.powerIn } / n,
                powerOut = samples.sumOf { it.powerOut } / n,
                soc = if (socs.isNotEmpty()) socs.sum() / socs.size else null,
            )
        }
    }
}
