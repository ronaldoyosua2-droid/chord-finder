package com.ronald.chordfinder.music

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLongArray

/**
 * Unduh satu file dengan beberapa jalur sekaligus (HTTP Range). Bagian-bagian disimpan di [dir]
 * (part0, part1, …) sehingga bisa dilanjutkan setelah koneksi putus atau aplikasi ditutup.
 * Tanpa Android: bisa diuji di JVM.
 */
class Downloader(
    private val url: String,
    private val dir: File,
    private val lanesWanted: Int = 4,
    private val log: (String) -> Unit = {},
) {
    val cancel = AtomicBoolean(false)
    var total = -1L; private set
    var lanes = lanesWanted; private set
    var resumedFrom = 0L; private set
    private lateinit var starts: LongArray
    private lateinit var ends: LongArray
    private lateinit var got: AtomicLongArray

    fun bytes(): Long = if (::got.isInitialized) (0 until lanes).sumOf { got.get(it) } else 0L
    fun laneFraction(i: Int): Double =
        if (::got.isInitialized && i < lanes) got.get(i).toDouble() / (ends[i] - starts[i] + 1) else 0.0
    fun savedBytes(): Long = dir.listFiles()?.filter { it.name.startsWith("part") }?.sumOf { it.length() } ?: 0L

    companion object {
        fun open(urlStr: String, range: String?): HttpURLConnection {
            var u = URL(urlStr)
            var hops = 0
            while (true) {
                val c = u.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000; c.readTimeout = 30000
                if (range != null) c.setRequestProperty("Range", range)
                val code = c.responseCode
                if (code in 300..399 && hops < 6) {
                    u = URL(u, c.getHeaderField("Location")); c.disconnect(); hops++; continue
                }
                return c
            }
        }
    }

    /** Jalankan sampai selesai (blocking). Lempar exception kalau gagal setelah 3 kali coba per jalur. */
    fun run(out: File, knownSize: Long) {
        dir.mkdirs()
        val probe = open(url, "bytes=0-0")
        if (probe.responseCode == 206) {
            total = probe.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: knownSize
        } else {
            lanes = 1
            total = probe.contentLengthLong.takeIf { it > 0 } ?: knownSize
            dir.listFiles()?.forEach { it.delete() } // tanpa Range tidak bisa dilanjutkan
        }
        probe.disconnect()
        if (total <= 0) throw IllegalStateException("ukuran file tidak diketahui")
        val per = (total + lanes - 1) / lanes
        starts = LongArray(lanes) { it * per }
        ends = LongArray(lanes) { minOf(total, (it + 1) * per) - 1 }
        val files = Array(lanes) { File(dir, "part$it") }
        got = AtomicLongArray(lanes)
        for (i in 0 until lanes) {
            val size = ends[i] - starts[i] + 1
            if (files[i].length() > size) files[i].delete()
            got.set(i, if (files[i].exists()) files[i].length() else 0L)
        }
        resumedFrom = bytes()
        val failures = arrayOfNulls<Exception>(lanes)
        val workers = (0 until lanes).map { i ->
            Thread {
                var tries = 0
                while (!cancel.get()) {
                    val size = ends[i] - starts[i] + 1
                    if (got.get(i) >= size) break
                    try {
                        val c = open(url, if (lanes > 1) "bytes=${starts[i] + got.get(i)}-${ends[i]}" else null)
                        if (lanes > 1 && c.responseCode != 206) throw IllegalStateException("server menolak unduhan per bagian (${c.responseCode})")
                        c.inputStream.use { inp ->
                            FileOutputStream(files[i], true).use { o ->
                                val buf = ByteArray(64 * 1024)
                                while (!cancel.get()) {
                                    val n = inp.read(buf); if (n < 0) break
                                    o.write(buf, 0, n)
                                    got.addAndGet(i, n.toLong())
                                }
                            }
                        }
                        c.disconnect()
                        tries = 0
                    } catch (e: Exception) {
                        if (cancel.get()) break
                        tries++
                        log("jalur ${i + 1} terputus (${e.javaClass.simpleName}), coba lagi $tries/3")
                        if (tries > 3) { failures[i] = e; break }
                        try { Thread.sleep(1500L * tries) } catch (ie: InterruptedException) { break }
                    }
                }
            }.apply { start() }
        }
        workers.forEach { it.join() }
        if (cancel.get()) return
        failures.firstOrNull { it != null }?.let { throw it }
        out.outputStream().use { o -> for (f in files) f.inputStream().use { it.copyTo(o) } }
        if (out.length() != total) {
            out.delete(); dir.deleteRecursively()
            throw IllegalStateException("ukuran file tidak cocok")
        }
        dir.deleteRecursively()
    }
}
