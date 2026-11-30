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

    private fun download(a: AppCompatActivity, r: Release) {
        val dlg = Dialog(a)
        val root = a.vbox().apply {
            setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(16))
            background = rounded(C.SURFACE, a.dpf(20f), a.dp(1), C.CHORD)
        }
        root.addView(a.label("⬇ Mengunduh ${r.tag}", 17f, C.CHORD, bold = true))
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        root.addView(bar, lp(MATCH, WRAP).apply { topMargin = a.dp(12) })
        val info = a.label("", 12.5f, C.MUTED)
        root.addView(info)
        dlg.setContentView(root)
        dlg.setCancelable(false)
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.window?.setLayout((a.resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dlg.show()
        val dir = File(a.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "ChordFinder-${r.tag}.apk")
        pool.execute {
            var ok = false
            try {
                var url = URL(r.apkUrl)
                var c: HttpURLConnection
                var hops = 0
                while (true) {
                    c = url.openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 15000; c.readTimeout = 30000
                    val code = c.responseCode
                    if (code in 300..399 && hops < 5) {
                        url = URL(url, c.getHeaderField("Location")); c.disconnect(); hops++; continue
                    }
                    break
                }
                val total = c.contentLengthLong.takeIf { it > 0 } ?: r.size
                var got = 0L
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(32 * 1024)
                        var lastUi = 0L
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); got += n
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 100) {
                                lastUi = now
                                val g = got
                                main.post {
                                    if (total > 0) bar.progress = (g * 1000 / total).toInt()
                                    info.text = "${mb(g)} / ${mb(total)}" + if (total > 0) " · ${g * 100 / total}%" else ""
                                }
                            }
                        }
                    }
                }
                c.disconnect()
                ok = total <= 0 || got >= total
            } catch (e: Exception) { ok = false; AppLog.e("Gagal unduh update", e) }
            main.post {
                dlg.dismiss()
                if (!ok) {
                    Toast.makeText(a, "Unduhan gagal. Coba lagi lewat ⋮ → Cek update.", Toast.LENGTH_LONG).show()
                } else install(a, out)
            }
        }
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
