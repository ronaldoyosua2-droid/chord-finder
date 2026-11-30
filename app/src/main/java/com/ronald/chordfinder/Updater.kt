package com.ronald.chordfinder

import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.ronald.chordfinder.music.ReleaseText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class Release(val tag: String, val build: Int, val body: String, val apkUrl: String, val size: Long,
                   val date: String = "", val items: List<Pair<String, String>> = emptyList())

/** Satu versi di garis waktu: [items] = (new|fix, teks). */
data class VerEntry(val v: String, val date: String, val items: List<Pair<String, String>>, val note: String = "")

/** Cek & pasang update dari halaman Releases GitHub. */
object Updater {
    private const val API = "https://api.github.com/repos/ronaldoyosua2-droid/chord-finder/releases/latest"
    private const val CHANGELOG = "https://raw.githubusercontent.com/ronaldoyosua2-droid/chord-finder/main/app/src/main/assets/changelog.json"
    private const val DAY = 24L * 60 * 60 * 1000
    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pendingApk: File? = null

    fun currentBuild(a: AppCompatActivity): Int {
        val pi = a.packageManager.getPackageInfo(a.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    }

    fun versionName(a: AppCompatActivity): String = a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "?"

    private fun sp(a: AppCompatActivity) = a.getSharedPreferences("prefs", AppCompatActivity.MODE_PRIVATE)

    /** Dipanggil saat aplikasi dibuka: maksimal sekali sehari. */
    fun autoCheck(a: AppCompatActivity) {
        val last = sp(a).getLong("updCheck", 0)
        if (System.currentTimeMillis() - last < DAY) return
        check(a, manual = false)
    }

    fun check(a: AppCompatActivity, manual: Boolean) {
        if (manual) Toast.makeText(a, "Mengecek update…", Toast.LENGTH_SHORT).show()
        pool.execute {
            val r = try { fetch() } catch (e: Exception) { AppLog.e("Gagal cek update", e); null }
            main.post {
                if (a.isFinishing) return@post
                if (r == null) {
                    if (manual) Toast.makeText(a, "Gagal mengecek update. Periksa internet.", Toast.LENGTH_LONG).show()
                    return@post
                }
                sp(a).edit().putLong("updCheck", System.currentTimeMillis()).apply()
                val cur = currentBuild(a)
                AppLog.i("Cek update: terbaru di GitHub ${r.tag}, terpasang v${versionName(a)}")
                val skipped = sp(a).getInt("updSkip", 0)
                when {
                    r.build <= cur -> if (manual) Toast.makeText(a, "Sudah versi terbaru (v${versionName(a)})", Toast.LENGTH_LONG).show()
                    !manual && r.build == skipped -> {}
                    else -> showCard(a, r)
                }
            }
        }
    }

    private fun fetch(): Release? {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        val text = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        val o = JSONObject(text)
        val tag = o.optString("tag_name")
        val build = ReleaseText.buildOf(tag) ?: return null
        val assets = o.optJSONArray("assets") ?: JSONArray()
        for (i in 0 until assets.length()) {
            val x = assets.getJSONObject(i)
            if (x.optString("name").endsWith(".apk")) {
                val ver = tag.removePrefix("v")
                // NEW/FIX untuk versi baru: dari changelog.json di GitHub; kalau gagal, dari deskripsi rilis
                val items = try { entriesFrom(httpText(CHANGELOG)).firstOrNull { it.v == ver }?.items } catch (e: Exception) { null }
                    ?: ReleaseText.plain(ReleaseText.whatsNew(o.optString("body"))).lines()
                        .map { it.trim().removePrefix("•").removePrefix("-").trim() }.filter { it.isNotEmpty() }.map { "new" to it }
                return Release(tag, build, o.optString("body"), x.optString("browser_download_url"), x.optLong("size"),
                    prettyDate(o.optString("published_at")), items)
            }
        }
        return null
    }

    private fun httpText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        return try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }

    private fun prettyDate(iso: String): String = try {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso.take(10))!!
        java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale("id", "ID")).format(d)
    } catch (e: Exception) { "" }

    fun entriesFrom(json: String): List<VerEntry> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val its = o.optJSONArray("items") ?: JSONArray()
            VerEntry(o.optString("v"), o.optString("date"),
                (0 until its.length()).map { j -> its.getJSONArray(j).let { it.optString(0) to it.optString(1) } })
        }
    }

    fun localEntries(a: AppCompatActivity): List<VerEntry> =
        try { entriesFrom(a.assets.open("changelog.json").bufferedReader().readText()) } catch (e: Exception) { emptyList() }

    /**
     * Pop-up gaya garis waktu: versi pertama dengan titik kuning berpendar, sisanya lebih redup.
     * Label NEW (hijau) / FIX (biru). [buttons]: tombol terakhir = utama (kuning).
     */
    fun timelineDialog(a: AppCompatActivity, title: String, subtitle: String, entries: List<VerEntry>,
                       buttons: List<Pair<String, (Dialog) -> Unit>>, maxHeightFrac: Float = 0.55f): Dialog {
        val dlg = Dialog(a)
        val root = a.vbox().apply {
            setPadding(a.dp(20), a.dp(20), a.dp(20), a.dp(16))
            background = rounded(C.BG, a.dpf(20f), a.dp(1), C.LINE)
        }
        root.addView(a.label(title, 19f, C.TEXT, bold = true))
        root.addView(a.label(subtitle, 12.5f, C.MUTED).apply { setPadding(0, a.dp(2), 0, a.dp(6)) })
        val list = a.vbox()
        entries.forEachIndexed { idx, e ->
            val first = idx == 0
            val row = a.hbox().apply { gravity = Gravity.TOP; setPadding(0, a.dp(10), 0, 0); alpha = if (first) 1f else 0.55f }
            // titik + garis
            val rail = a.vbox().apply { gravity = Gravity.CENTER_HORIZONTAL }
            val dot = android.view.View(a).apply {
                background = rounded(if (first) C.CHORD else 0xFF555555.toInt(), a.dpf(6f))
                if (first && Build.VERSION.SDK_INT >= 28) {
                    elevation = a.dpf(6f); outlineSpotShadowColor = C.CHORD; outlineAmbientShadowColor = C.CHORD
                }
            }
            rail.addView(dot, lp(a.dp(12), a.dp(12)).apply { topMargin = a.dp(3) })
            rail.addView(android.view.View(a).apply { setBackgroundColor(C.LINE) }, lp(a.dp(2), MATCH).apply { topMargin = a.dp(4) })
            row.addView(rail, lp(a.dp(14), MATCH))
            if (first) {
                android.animation.ObjectAnimator.ofFloat(dot, "alpha", 1f, 0.45f).apply {
                    duration = 1100; repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE; start()
                }
            }
            val col = a.vbox().apply { setPadding(a.dp(12), 0, 0, a.dp(2)) }
            val head = SpannableStringBuilder("v" + e.v)
            head.setSpan(StyleSpan(Typeface.BOLD), 0, head.length, 0)
            if (e.note.isNotEmpty()) {
                val n0 = head.length; head.append(" " + e.note)
                head.setSpan(StyleSpan(Typeface.BOLD), n0, head.length, 0)
            }
            val d0 = head.length
            head.append("  " + e.date)
            head.setSpan(ForegroundColorSpan(C.MUTED), d0, head.length, 0)
            head.setSpan(RelativeSizeSpan(0.82f), d0, head.length, 0)
            col.addView(a.label("", 14.5f, C.TEXT).apply { text = head })
            for ((kind, txt) in e.items) {
                val line = a.hbox().apply { gravity = Gravity.TOP; setPadding(0, a.dp(7), 0, 0) }
                val fix = kind == "fix"
                line.addView(a.label(if (fix) "FIX" else "NEW", 10.5f, 0xFF000000.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    minWidth = a.dp(40)
                    setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2))
                    background = rounded(if (fix) C.NUMBER else C.GO, a.dpf(6f))
                }, lp(WRAP, WRAP).apply { topMargin = a.dp(1) })
                line.addView(a.label(txt, 13.5f, C.TEXT).apply { setLineSpacing(0f, 1.12f); setPadding(a.dp(10), 0, 0, 0) }, lp(0, WRAP, 1f))
                col.addView(line)
            }
            row.addView(col, lp(0, WRAP, 1f))
            list.addView(row)
        }
        val sv = ScrollView(a).apply { addView(list) }
        root.addView(sv, lp(MATCH, WRAP))
        sv.post {
            val max = (a.resources.displayMetrics.heightPixels * maxHeightFrac).toInt()
            if (sv.height > max) sv.layoutParams = lp(MATCH, max)
        }
        val btns = a.hbox(Gravity.END or Gravity.CENTER_VERTICAL).apply { setPadding(0, a.dp(18), 0, 0) }
        buttons.forEachIndexed { i, (t, run) ->
            val primary = i == buttons.size - 1
            btns.addView(a.label(t, 14.5f, if (primary) 0xFF000000.toInt() else C.MUTED, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(a.dp(if (primary) 18 else 12), a.dp(10), a.dp(if (primary) 18 else 12), a.dp(10))
                if (primary) background = rounded(C.CHORD, a.dpf(18f))
                isClickable = true
                setOnClickListener { run(dlg) }
            }, lp(WRAP, WRAP).apply { leftMargin = a.dp(6) })
        }
        root.addView(btns)
        dlg.setContentView(root)
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.window?.setLayout(minOf((a.resources.displayMetrics.widthPixels * 0.92).toInt(), a.dp(480)),
            ViewGroup.LayoutParams.WRAP_CONTENT)
        return dlg
    }

    private fun mb(b: Long) = String.format("%.1f MB", b / 1048576.0).replace('.', ',')

    private fun showCard(a: AppCompatActivity, r: Release) {
        val cur = versionName(a)
        val newEntry = VerEntry(r.tag.removePrefix("v"), listOf(r.date, if (r.size > 0) mb(r.size) else "")
            .filter { it.isNotEmpty() }.joinToString(" · "), r.items, "(baru)")
        val entries = listOf(newEntry) + localEntries(a).filter { it.v == cur }.map { it.copy(note = "· terpasang") }
        timelineDialog(a, "⬇ Update tersedia", "Terpasang: v$cur", entries, listOf(
            "Lewati" to { d: Dialog -> sp(a).edit().putInt("updSkip", r.build).apply(); d.dismiss() },
            "Nanti" to { d: Dialog -> d.dismiss() },
            "⬇ Update sekarang" to { d: Dialog -> d.dismiss(); download(a, r) },
        )).show()
    }

    private const val LANES = 4

    /** Ikuti redirect GitHub sampai alamat file sebenarnya. [range] mis. "bytes=0-0". */
    private fun open(urlStr: String, range: String?): HttpURLConnection {
        var url = URL(urlStr)
        var hops = 0
        while (true) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            if (range != null) c.setRequestProperty("Range", range)
            val code = c.responseCode
            if (code in 300..399 && hops < 6) {
                url = URL(url, c.getHeaderField("Location")); c.disconnect(); hops++; continue
            }
            return c
        }
    }

    /**
     * Unduh update dengan 4 jalur sekaligus (file dibagi 4 bagian), tampilkan kecepatan & sisa waktu,
     * dan lanjutkan dari bagian yang sudah tersimpan kalau koneksi terputus (juga setelah aplikasi ditutup).
     */
    private fun download(a: AppCompatActivity, r: Release) {
        val dlg = Dialog(a)
        val root = a.vbox().apply {
            setPadding(a.dp(20), a.dp(20), a.dp(20), a.dp(16))
            background = rounded(C.BG, a.dpf(20f), a.dp(1), C.LINE)
        }
        val title = a.label("⬇ Mengunduh ${r.tag}", 18f, C.TEXT, bold = true)
        val sub = a.label("Menyambung…", 12.5f, C.MUTED).apply { setPadding(0, a.dp(3), 0, 0) }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val lanesRow = a.hbox()
        val laneBars = (0 until LANES).map { i ->
            val col = a.vbox()
            col.addView(a.label("${i + 1}", 10.5f, C.MUTED))
            val pb = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = android.content.res.ColorStateList.valueOf(C.GO)
            }
            col.addView(pb, lp(MATCH, a.dp(6)))
            lanesRow.addView(col, lp(0, WRAP, 1f).apply { if (i > 0) leftMargin = a.dp(6) })
            pb
        }
        val big = a.label("", 15f, C.TEXT).apply { setPadding(0, a.dp(12), 0, 0) }
        val btns = a.hbox(Gravity.END or Gravity.CENTER_VERTICAL).apply { setPadding(0, a.dp(16), 0, 0) }
        root.addView(title); root.addView(sub)
        root.addView(bar, lp(MATCH, WRAP).apply { topMargin = a.dp(14) })
        root.addView(lanesRow, lp(MATCH, WRAP).apply { topMargin = a.dp(8) })
        root.addView(big); root.addView(btns)
        dlg.setContentView(root)
        dlg.setCancelable(false)
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.window?.setLayout(minOf((a.resources.displayMetrics.widthPixels * 0.92).toInt(), a.dp(480)), ViewGroup.LayoutParams.WRAP_CONTENT)

        val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        fun button(t: String, primary: Boolean, run: () -> Unit) = a.label(t, 14.5f, if (primary) 0xFF000000.toInt() else C.MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(a.dp(if (primary) 18 else 12), a.dp(10), a.dp(if (primary) 18 else 12), a.dp(10))
            if (primary) background = rounded(C.CHORD, a.dpf(18f))
            setOnClickListener { run() }
        }
        btns.addView(button("Batal", false) { cancelFlag.set(true); dlg.dismiss() })
        dlg.show()

        // Bagian-bagian disimpan per versi; versi lain dibersihkan
        val base = File(a.cacheDir, "updates").apply { mkdirs() }
        base.listFiles()?.forEach { if (it.name != r.tag) it.deleteRecursively() }
        val dir = File(base, r.tag).apply { mkdirs() }
        val out = File(base, "ChordFinder-${r.tag}.apk")

        Thread {
            var total = r.size
            var lanes = LANES
            var error: Exception? = null
            val t0 = System.currentTimeMillis()
            var startBytes = 0L
            try {
                // Cek ukuran & dukungan unduh per bagian (Range)
                val probe = open(r.apkUrl, "bytes=0-0")
                val code = probe.responseCode
                if (code == 206) {
                    probe.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { total = it }
                } else {
                    lanes = 1
                    probe.contentLengthLong.takeIf { it > 0 }?.let { total = it }
                    dir.listFiles()?.forEach { it.delete() } // tanpa Range: tidak bisa dilanjutkan
                }
                probe.disconnect()
                if (total <= 0) throw IllegalStateException("ukuran file tidak diketahui")
                val per = (total + lanes - 1) / lanes
                val starts = LongArray(lanes) { it * per }
                val ends = LongArray(lanes) { minOf(total, (it + 1) * per) - 1 }
                val files = Array(lanes) { File(dir, "part$it") }
                val got = java.util.concurrent.atomic.AtomicLongArray(lanes)
                for (i in 0 until lanes) {
                    val len = files[i].length().coerceAtMost(ends[i] - starts[i] + 1)
                    if (files[i].length() > len) files[i].delete()
                    got.set(i, if (files[i].exists()) len else 0L)
                }
                startBytes = (0 until lanes).sumOf { got.get(it) }
                if (startBytes > 0) AppLog.i("Unduh update ${r.tag}: lanjut dari ${mb(startBytes)}")
                val failures = arrayOfNulls<Exception>(lanes)

                val workers = (0 until lanes).map { i ->
                    Thread {
                        var tries = 0
                        while (!cancelFlag.get()) {
                            val size = ends[i] - starts[i] + 1
                            if (got.get(i) >= size) break
                            try {
                                val c = open(r.apkUrl, if (lanes > 1) "bytes=${starts[i] + got.get(i)}-${ends[i]}" else null)
                                if (lanes > 1 && c.responseCode != 206) throw IllegalStateException("server menolak unduhan per bagian (${c.responseCode})")
                                c.inputStream.use { inp ->
                                    java.io.FileOutputStream(files[i], true).use { o ->
                                        val buf = ByteArray(64 * 1024)
                                        while (!cancelFlag.get()) {
                                            val n = inp.read(buf); if (n < 0) break
                                            o.write(buf, 0, n)
                                            got.addAndGet(i, n.toLong())
                                        }
                                    }
                                }
                                c.disconnect()
                                tries = 0
                            } catch (e: Exception) {
                                if (cancelFlag.get()) break
                                tries++
                                AppLog.w("Unduh update: jalur ${i + 1} terputus (${e.javaClass.simpleName}), coba lagi $tries/3")
                                if (tries > 3) { failures[i] = e; break }
                                Thread.sleep(1500L * tries)
                            }
                        }
                    }.apply { start() }
                }

                // Tampilan: kecepatan dari 2 detik terakhir
                val hist = ArrayDeque<Pair<Long, Long>>()
                while (workers.any { it.isAlive } && !cancelFlag.get()) {
                    Thread.sleep(250)
                    val now = System.currentTimeMillis()
                    val sum = (0 until lanes).sumOf { got.get(it) }
                    hist.addLast(now to sum)
                    while (hist.size > 1 && now - hist.first().first > 2000) hist.removeFirst()
                    val speed = if (hist.size > 1) (sum - hist.first().second) * 1000.0 / (now - hist.first().first) else 0.0
                    val left = if (speed > 1) ((total - sum) / speed).toLong() else -1
                    val laneP = IntArray(lanes) { (got.get(it) * 1000 / (ends[it] - starts[it] + 1)).toInt() }
                    main.post {
                        bar.progress = (sum * 1000 / total).toInt()
                        sub.text = "$lanes jalur · ${"%.1f".format(speed / 1_048_576).replace('.', ',')} MB/s" +
                            if (left >= 0) " · sisa ± ${if (left >= 60) "${left / 60} menit ${left % 60} detik" else "$left detik"}" else ""
                        laneBars.forEachIndexed { k, pb -> pb.progress = if (k < lanes) laneP[k] else 0; (pb.parent as View).alpha = if (k < lanes) 1f else 0.3f }
                        big.text = android.text.SpannableStringBuilder().apply {
                            val s0 = length; append(mb(sum).removeSuffix(" MB"))
                            setSpan(ForegroundColorSpan(C.CHORD), s0, length, 0); setSpan(StyleSpan(Typeface.BOLD), s0, length, 0)
                            append(" / ${mb(total)}")
                        }
                    }
                }
                workers.forEach { it.join() }
                if (cancelFlag.get()) { AppLog.i("Unduh update ${r.tag}: dibatalkan di ${mb((0 until lanes).sumOf { got.get(it) })}"); return@Thread }
                failures.firstOrNull { it != null }?.let { throw it }
                // Gabungkan bagian-bagian
                out.outputStream().use { o -> for (f in files) f.inputStream().use { it.copyTo(o) } }
                if (out.length() != total) {
                    out.delete(); dir.deleteRecursively()
                    throw IllegalStateException("ukuran file tidak cocok")
                }
                dir.deleteRecursively()
                val secs = (System.currentTimeMillis() - t0) / 1000.0
                val avg = (total - startBytes) / 1_048_576.0 / secs.coerceAtLeast(0.1)
                AppLog.i("Unduh update ${r.tag}: ${mb(total)} dalam ${secs.toInt()} dtk · rata2 ${"%.1f".format(avg)} MB/s · $lanes jalur")
            } catch (e: Exception) {
                error = e
                AppLog.e("Gagal unduh update", e)
            }
            if (cancelFlag.get()) return@Thread
            main.post {
                if (error == null) { dlg.dismiss(); install(a, out); return@post }
                // Terputus: tawarkan lanjut dari bagian yang sudah tersimpan
                val saved = dir.listFiles()?.sumOf { it.length() } ?: 0L
                title.text = "⏸ Unduhan terputus"
                sub.text = "${mb(saved)} dari ${mb(total)} sudah tersimpan"
                bar.progress = if (total > 0) (saved * 1000 / total).toInt() else 0
                bar.progressTintList = android.content.res.ColorStateList.valueOf(0xFF777777.toInt())
                lanesRow.visibility = View.GONE
                big.text = if (saved > 0) "Koneksi terputus. Lanjutkan dari ${mb(saved)}?" else "Koneksi terputus. Coba lagi?"
                btns.removeAllViews()
                btns.addView(button("Batal", false) { dlg.dismiss() })
                btns.addView(button(if (saved > 0) "▶ Lanjutkan" else "▶ Coba lagi", true) { dlg.dismiss(); download(a, r) },
                    lp(WRAP, WRAP).apply { leftMargin = a.dp(6) })
            }
        }.start()
    }

    private fun install(a: AppCompatActivity, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            pendingApk = apk
            AlertDialog.Builder(a)
                .setTitle("Izinkan pemasangan")
                .setMessage("Android perlu izin \"Instal aplikasi tak dikenal\" untuk Chord Finder. Aktifkan di layar berikut, lalu kembali ke aplikasi.")
                .setPositiveButton("Buka pengaturan") { _, _ ->
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                }
                .setNegativeButton("Batal") { _, _ -> pendingApk = null }
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", apk)
        a.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    /** Kembali dari pengaturan izin: lanjutkan pemasangan. */
    fun onResume(a: AppCompatActivity) {
        val apk = pendingApk ?: return
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) return
        pendingApk = null
        install(a, apk)
    }

    // ------------------------------------------------------ Apa yang baru

    fun hasUnreadNews(a: AppCompatActivity) = sp(a).getInt("newsSeen", 0) < currentBuild(a)

    fun showHistory(a: AppCompatActivity, done: () -> Unit) {
        sp(a).edit().putInt("newsSeen", currentBuild(a)).apply()
        val cur = versionName(a)
        val all = localEntries(a)
        // versi terpasang di atas (berpendar), versi-versi sebelumnya di bawah
        val entries = all.filter { it.v == cur } + all.filter { it.v != cur }
        val d = timelineDialog(a, "✨ Apa yang baru", "Terpasang: v$cur", entries,
            listOf("Tutup" to { dl: Dialog -> dl.dismiss() }), maxHeightFrac = 0.62f)
        d.setOnDismissListener { done() }
        d.show()
    }

    fun showAbout(a: AppCompatActivity) {
        AlertDialog.Builder(a)
            .setTitle("Chord Finder")
            .setMessage("Versi v${versionName(a)}\n\n" +
                "Fitur EKSPERIMENTAL (masih diuji):\n" +
                "• Metronom (termasuk 🎤 Deteksi tempo dan ☰ Urutan lagu)\n" +
                "• ♩ Sinkron ke video YouTube\n" +
                "• Saran modulasi otomatis\n" +
                "Hasilnya bisa meleset. Kalau ada yang salah, kirim SS ke pembuat.\n\n" +
                "© 2026 Ronald\ngithub.com/ronaldoyosua2-droid/chord-finder")
            .setPositiveButton("OK", null)
            .show()
    }
}
