package com.ronald.chordfinder

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Menu samping tersembunyi. Di tepi kiri ada garis kuning yang berpendar pelan sebagai tanda.
 * Buka: ketuk garis atau geser dari tepi kiri. Tutup: ketuk di luar menu, pilih item, atau tombol Kembali.
 * Setelah menu pernah dibuka 3 kali, pendarnya meredup (garis tetap ada).
 */
@SuppressLint("ViewConstructor")
class SideMenu(
    ctx: Context,
    content: View,
    private val pages: List<String>,
    private val actions: List<Pair<String, () -> Unit>>,
    private val onPage: (Int) -> Unit,
    /** Keterangan kecil di kanan tiap halaman (mis. "42 lagu"), dibaca setiap menu dibuka. */
    private val info: (Int) -> String,
) : FrameLayout(ctx) {
    var isOpen = false
        private set
    private var current = 0
    private val glow: View
    private val handle: View
    private val touch: View
    private val dim: View
    private val drawer: LinearLayout
    private val pageViews = ArrayList<Pair<TextView, TextView>>()
    private val pageRows = ArrayList<LinearLayout>()
    private var pulse: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var edgeDrag = false
    private val panelW: Int

    private val prefs = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    init {
        addView(content, LayoutParams(MATCH, MATCH))
        val c = ctx
        // Pendar di belakang garis
        glow = View(c).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = c.dpf(34f)
                colors = intArrayOf(0xCCFFC24A.toInt(), 0x00FFC24A)
                setGradientCenter(0f, 0.5f)
            }
            isClickable = false
        }
        addView(glow, LayoutParams(c.dp(44), c.dp(150), Gravity.START))
        handle = View(c).apply {
            background = GradientDrawable().apply {
                setColor(C.CHORD)
                cornerRadii = floatArrayOf(0f, 0f, c.dpf(8f), c.dpf(8f), c.dpf(8f), c.dpf(8f), 0f, 0f)
            }
        }
        addView(handle, LayoutParams(c.dp(6), c.dp(96), Gravity.START))
        touch = View(c).apply {
            contentDescription = "Buka menu"
            setOnClickListener { open() }
        }
        addView(touch, LayoutParams(c.dp(26), c.dp(130), Gravity.START))

        dim = View(c).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { close() }
        }
        addView(dim, LayoutParams(MATCH, MATCH))

        panelW = minOf(c.dp(280), (c.resources.displayMetrics.widthPixels * 0.8).toInt())
        drawer = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val panel = c.vbox().apply {
            setBackgroundColor(C.BG)
            setPadding(c.dp(14), c.dp(26), c.dp(14), c.dp(16))
            isClickable = true
        }
        panel.addView(c.label("🎹 Chord Finder", 19f, C.TEXT, bold = true).apply { setPadding(c.dp(6), 0, 0, c.dp(16)) })
        pages.forEachIndexed { i, name ->
            val row = c.hbox().apply {
                setPadding(c.dp(12), c.dp(13), c.dp(12), c.dp(13))
                isClickable = true
                setOnClickListener { select(i); close() }
            }
            val t = c.label(name, 15.5f, C.TEXT)
            val s = c.label("", 11.5f, C.MUTED)
            row.addView(t, lp(0, WRAP, 1f))
            row.addView(s)
            panel.addView(row, lp(MATCH, WRAP).apply { bottomMargin = c.dp(6) })
            pageRows.add(row)
            pageViews.add(t to s)
        }
        panel.addView(View(c).apply { setBackgroundColor(C.LINE) }, lp(MATCH, 1).apply { setMargins(c.dp(6), c.dp(8), c.dp(6), c.dp(8)) })
        for ((name, run) in actions) {
            panel.addView(c.label(name, 13.5f, C.MUTED).apply {
                setPadding(c.dp(12), c.dp(12), c.dp(12), c.dp(12))
                setOnClickListener { close(); run() }
            }, lp(MATCH, WRAP))
        }
        drawer.addView(panel, LinearLayout.LayoutParams(panelW, MATCH))
        // bayangan kuning tipis di sisi kanan menu
        drawer.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x40FFC24A, 0x00FFC24A))
        }, LinearLayout.LayoutParams(c.dp(18), MATCH))
        drawer.translationX = -(panelW + c.dp(18)).toFloat()
        drawer.visibility = View.INVISIBLE
        addView(drawer, LayoutParams(WRAP, MATCH))
        paintPages()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // garis di sekitar 40% tinggi layar
        val h = b - t
        val y = (h * 0.40f).toInt()
        handle.translationY = (y - handle.height / 2).toFloat()
        glow.translationY = (y - glow.height / 2).toFloat()
        touch.translationY = (y - touch.height / 2).toFloat()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPulse()
    }

    override fun onDetachedFromWindow() {
        pulse?.cancel()
        super.onDetachedFromWindow()
    }

    private fun startPulse() {
        pulse?.cancel()
        val faded = prefs.getInt("menuOpens", 0) >= 3
        val lo = if (faded) 0.12f else 0.35f
        val hi = if (faded) 0.35f else 1f
        pulse = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val f = it.animatedValue as Float
                glow.alpha = lo + (hi - lo) * f
                handle.alpha = (if (faded) 0.6f else 0.75f) + 0.25f * f
            }
            start()
        }
    }

    fun select(i: Int) {
        current = i
        paintPages()
        onPage(i)
    }

    /** Ubah halaman aktif tanpa memanggil [onPage] (mis. saat aplikasi memilih halaman sendiri). */
    fun markCurrent(i: Int) { current = i; paintPages() }

    private fun paintPages() {
        pageRows.forEachIndexed { i, row ->
            val on = i == current
            row.background = if (on) rounded(C.CHORD, context.dpf(14f)) else null
            if (Build.VERSION.SDK_INT >= 28) {
                row.elevation = if (on) context.dpf(8f) else 0f
                row.outlineSpotShadowColor = C.CHORD
                row.outlineAmbientShadowColor = C.CHORD
            }
            val (t, s) = pageViews[i]
            t.setTextColor(if (on) 0xFF000000.toInt() else C.TEXT)
            t.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            s.setTextColor(if (on) 0xFF333333.toInt() else C.MUTED)
        }
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        prefs.edit().putInt("menuOpens", prefs.getInt("menuOpens", 0) + 1).apply()
        pageViews.forEachIndexed { i, (_, s) -> s.text = info(i) }
        paintPages()
        dim.visibility = View.VISIBLE
        dim.animate().alpha(0.55f).setDuration(350).start()
        drawer.visibility = View.VISIBLE
        drawer.animate().translationX(0f).setDuration(380).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        dim.animate().alpha(0f).setDuration(260).withEndAction { dim.visibility = View.GONE }.start()
        drawer.animate().translationX(-(panelW + context.dp(18)).toFloat()).setDuration(260)
            .withEndAction { drawer.visibility = View.INVISIBLE }.start()
        startPulse() // meredup setelah 3 kali dibuka
    }

    // Geser dari tepi kiri untuk membuka
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (isOpen) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                edgeDrag = e.x < context.dp(22)
            }
            MotionEvent.ACTION_MOVE -> if (edgeDrag) {
                val dx = e.x - downX
                if (dx > context.dp(18) && abs(e.y - downY) < dx) {
                    edgeDrag = false
                    open()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> edgeDrag = false
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean = isOpen || super.onTouchEvent(e)

    /** Kotak garis penanda di layar (untuk panduan). */
    fun handleView(): View = touch
}
