package com.hiderlab.vd

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The macro editor drawn over the viewer.
 *
 * A macro is a list of numbered pointers (T = tap, H = hold, L = long press, S = swipe, W = swing, then the place in the sequence).
 * Pointers can only be moved or changed in Edit mode, and nothing is kept until you press Save. While a run is
 * paused, a moved pointer leaves a faint "shadow" where the run will actually press; Reset puts the pointers back
 * on their shadows. Menus are real windows (dialogs), so the keyboard types into them and not into the display.
 */
class MacroUi(
    private val act: Activity,
    private val box: FrameLayout,
    private val sv: View,
    private val pkg: () -> String?,
    private val displayId: () -> Int,
    private val geo: () -> Triple<Int, Int, Int>,
) {
    // The app's own colors, read when used, so the macro screens look like the rest of PocketScreen in light and dark.
    private val accent get() = Ui.ACCENT
    private val onAccent get() = Ui.ON_ACCENT
    private val accentC get() = Ui.ACCENT_CONT
    private val onAccentC get() = Ui.ON_ACCENT_CONT
    private val ink get() = Ui.TEXT
    private val amber get() = Ui.WARN
    private val surface get() = Ui.SURFACE
    private val soft get() = Ui.SURFACE2
    private val dim get() = Ui.MUTED

    private var set: Macro.MacSet? = null
    private var cur = Macro.Mac("Macro 1", Macro.Cfg())
    private val cfg: Macro.Cfg get() = cur.cfg
    private var loaded: String? = null
    private val markers = ArrayList<TextView>()
    private val ends = ArrayList<TextView>()   // a swipe's end point: one per pointer, shown only for swipes
    private var lines: SwipeLines? = null      // the arrows from each swipe's start to its end
    private val esize = Ui.dp(act, 30)
    private val ghosts = ArrayList<TextView>()
    private var selected = -1
    private var editMode = false
    private var open = false
    private var counting = false
    private var countLeft = 0
    private val down = HashSet<Int>()
    private val dialogs = ArrayList<Dialog>()
    private val ui = Handler(Looper.getMainLooper())
    private val msize = Ui.dp(act, 40)
    private val gap = Ui.dp(act, 12)
    private val prefs = act.getSharedPreferences("macro_ui", Context.MODE_PRIVATE)

    private lateinit var macroChip: TextView
    private lateinit var panel: LinearLayout
    private lateinit var rowB: View
    private lateinit var rowC: View
    private lateinit var hint: TextView
    private lateinit var countView: TextView
    private lateinit var bEdit: IconButton
    private lateinit var bPlay: IconButton
    private lateinit var bStop: IconButton
    private lateinit var bAdd: IconButton
    private lateinit var bDel: IconButton
    private lateinit var bSettings: IconButton
    private lateinit var bReset: IconButton
    private lateinit var saves: List<IconButton>
    private lateinit var reverts: List<IconButton>

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (open) ui.postDelayed(this, 500)
        }
    }

    private val countTick = object : Runnable {
        override fun run() {
            countLeft--
            if (countLeft <= 0) {
                counting = false
                countView.visibility = View.GONE
                val (w, h, r) = geo()
                Macro.start(displayId(), cfg, w, h, r)
                restyle()
                refresh()
            } else {
                countView.text = countLeft.toString()
                ui.postDelayed(this, 1000)
            }
        }
    }

    private val pressCb: (Int, Boolean) -> Unit = { idx, isDown -> ui.post { flash(idx, isDown) } }

    init {
        Macro.onPress = pressCb
        // A hold that went down before this screen was opened sends no new "down", so ask what is down now.
        down.addAll(Macro.pressed(displayId()))
        build()
    }

    // ---- small helpers ----

    /**
     * Nothing to do any more: the viewer's window is translucent and the display view punches its own hole
     * in the same frame it draws, so overlays never lag behind the picture (that lag was the flicker).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun hole(v: View) {}

    /** While true, the chip and the panel can't be dragged (tapping them still works). */
    var locked = false
        set(v) { field = v; grabBar?.alpha = if (v) 0.25f else 1f }
    private var grabBar: View? = null

    /** True while the user has hidden all pointers (the macro keeps running). */
    private var hidePtrs = false
    private lateinit var bHide: IconButton

    private fun applyHide() {
        val show = open && !hidePtrs
        for (m in markers) m.visibility = if (show) View.VISIBLE else View.GONE
        updateGhosts()
        syncEnds()
        if (::bHide.isInitialized) {
            bHide.gv.glyph = if (hidePtrs) GlyphView.EYE_OFF else GlyphView.EYE
            paint(bHide, if (hidePtrs) 1 else 0)
        }
    }

    private fun dp(n: Int) = Ui.dp(act, n)

    private fun tv(text: String, sp: Float = 14f, color: Int = Ui.TEXT, bold: Boolean = false): TextView = TextView(act).apply {
        this.text = text
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun toast(s: String) { Ui.toast(act, s) }

    private fun row(vararg views: View): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        for (v in views) addView(v)
    }

    /** A panel button. In a row they share the width equally. */
    private fun ib(g: Int, desc: String, onClick: () -> Unit): IconButton = IconButton(act, g, 38, 20, desc).also {
        it.layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
        it.setOnClickListener { onClick() }
    }

    /** 0 = quiet, 1 = switched on (the pencil while editing), 2 = the main action. */
    private fun paint(b: IconButton, state: Int) {
        when (state) {
            1 -> { b.fill(accentC); b.gv.tint = onAccentC }
            2 -> { b.fill(accent); b.gv.tint = onAccent }
            else -> { b.fill(soft); b.gv.tint = ink }
        }
    }

    // ---- floating pieces: where they sit, and dragging them ----

    private fun spot(key: String, dfx: Float, dfy: Float): FloatArray {
        // Portrait and landscape each keep their own spot, and moving one never moves the other.
        val land = box.width > box.height
        val s = prefs.getString(if (land) key + "_land" else key, null)?.split(",")
        return try { floatArrayOf(s!![0].toFloat(), s[1].toFloat()) } catch (_: Throwable) { floatArrayOf(dfx, dfy) }
    }

    /** The piece the finger is dragging right now. place() leaves it alone, or it would jump back to its saved spot. */
    private var dragging: View? = null

    /** Width of the camera cutout on the left and right of the window, which the exit bubble also keeps clear of, so both stop at the same edge. */
    private fun cutout(): Pair<Int, Int> {
        if (android.os.Build.VERSION.SDK_INT < 28) return 0 to 0
        val c = act.window.decorView.rootWindowInsets?.displayCutout ?: return 0 to 0
        return c.safeInsetLeft to c.safeInsetRight
    }

    private fun place(v: View, key: String, dfx: Float, dfy: Float) {
        if (v === dragging) return
        if (v.visibility != View.VISIBLE || v.width <= 0 || box.width <= 0) return
        val s = spot(key, dfx, dfy)
        val (cl, cr) = cutout()
        val fw = (box.width - v.width - 2 * gap - cl - cr).coerceAtLeast(0)
        val fh = (box.height - v.height - 2 * gap).coerceAtLeast(0)
        v.x = gap + cl + s[0].coerceIn(0f, 1f) * fw
        v.y = gap + s[1].coerceIn(0f, 1f) * fh
    }

    private fun draggable(target: View, handle: View, key: String, onTap: (() -> Unit)?) {
        var dx = 0f
        var dy = 0f
        var sx = 0f
        var sy = 0f
        var moved = false
        val slop = dp(8)
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = target.x - e.rawX; dy = target.y - e.rawY; sx = e.rawX; sy = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && Math.abs(e.rawX - sx) + Math.abs(e.rawY - sy) > slop) { moved = true; if (!locked) dragging = target }
                    if (moved && !locked) {
                        val (cl, cr) = cutout()
                        val minX = (gap + cl).toFloat()
                        val maxX = maxOf(minX, (box.width - target.width - gap - cr).toFloat())
                        val maxY = maxOf(gap, box.height - target.height - gap).toFloat()
                        target.x = (e.rawX + dx).coerceIn(minX, maxX)
                        target.y = (e.rawY + dy).coerceIn(gap.toFloat(), maxY)
                        hole(target)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved && locked) {
                        // Locked in place: a drag does nothing.
                    } else if (moved) {
                        val (cl, cr) = cutout()
                        val fw = (box.width - target.width - 2 * gap - cl - cr).coerceAtLeast(1)
                        val fh = (box.height - target.height - 2 * gap).coerceAtLeast(1)
                        prefs.edit().putString(if (box.width > box.height) key + "_land" else key, "${(target.x - gap - cl) / fw},${(target.y - gap) / fh}").apply()
                    } else onTap?.invoke()
                    dragging = null
                }
                MotionEvent.ACTION_CANCEL -> dragging = null
            }
            true
        }
    }

    // ---- the chip and the panel ----

    private fun build() {
        lines = SwipeLines().also { it.visibility = View.GONE; box.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        macroChip = tv("", 13f, ink, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), 0, dp(14), 0)
            background = Ui.shape(soft, Ui.dpf(act, 12f))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            setOnClickListener { macrosCard() }
        }
        bEdit = ib(GlyphView.EDIT, "Edit pointers") { toggleEdit() }
        bPlay = ib(GlyphView.PLAY, "Play / Pause") { togglePlay() }
        bStop = ib(GlyphView.STOP, "Stop") { stopPlay() }
        bHide = ib(GlyphView.EYE, "Hide pointers") {
            hidePtrs = !hidePtrs
            if (hidePtrs && editMode) { editMode = false; selected = -1; restyle() }
            applyHide()
            refresh()
        }
        val bClose = ib(GlyphView.CLOSE, "Close") { unsavedPrompt { setOpen(false) } }
        bClose.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
        bAdd = ib(GlyphView.ADD, "Add a pointer") { addPoint() }
        bDel = ib(GlyphView.TRASH, "Delete the selected pointer") { deleteSelected() }
        bSettings = ib(GlyphView.GEAR, "Macro settings") { settingsCard() }
        bReset = ib(GlyphView.TARGET, "Put pointers back on their shadows") { resetMoved() }
        val rv1 = ib(GlyphView.UNDO, "Revert to the saved macro") { revertPrompt() }
        val rv2 = ib(GlyphView.UNDO, "Revert to the saved macro") { revertPrompt() }
        val sv1 = ib(GlyphView.CHECK, "Save") { save() }
        val sv2 = ib(GlyphView.CHECK, "Save") { save() }
        reverts = listOf(rv1, rv2)
        saves = listOf(sv1, sv2)

        rowB = row(bAdd, bDel, bSettings, rv1, sv1)
        rowC = row(bReset, rv2, sv2)
        rowB.visibility = View.GONE
        rowC.visibility = View.GONE
        hint = tv("", 11f, dim).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(dp(8), dp(4), dp(8), dp(2))
        }
        val grab = FrameLayout(act)
        grabBar = View(act).apply {
            background = Ui.shape((Ui.MUTED and 0x00FFFFFF) or 0x80000000.toInt(), Ui.dpf(act, 2f))
            alpha = if (locked) 0.25f else 1f
        }
        grab.addView(grabBar, FrameLayout.LayoutParams(dp(32), dp(4), Gravity.CENTER))
        panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(8), 0, dp(8), dp(6))
            background = Ui.shape((Ui.SURFACE and 0x00FFFFFF) or 0xF4000000.toInt(), Ui.dpf(act, 20f), Ui.hair(), Ui.dp(act, 1))
            elevation = Ui.dpf(act, 8f)
            addView(grab, LinearLayout.LayoutParams(-1, dp(18)))
            addView(row(macroChip, bClose), LinearLayout.LayoutParams(-1, -2))
            addView(row(bEdit, bPlay, bStop, bHide), LinearLayout.LayoutParams(-1, -2))
            addView(rowB, LinearLayout.LayoutParams(-1, -2))
            addView(rowC, LinearLayout.LayoutParams(-1, -2))
            addView(hint, LinearLayout.LayoutParams(-1, -2))
        }
        box.addView(panel, FrameLayout.LayoutParams(dp(264), -2, Gravity.TOP or Gravity.START))
        draggable(panel, grab, "panel", null)
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(panel, "panel", 0.5f, 1f) }

        countView = tv("", 96f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setShadowLayer(16f, 0f, 0f, Color.BLACK)
        }
        box.addView(countView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitPanel()
            relayout()
            place(panel, "panel", 0.5f, 1f)
        }
    }

    /** The panel is the same width everywhere, narrower only on a very small window. */
    private fun fitPanel() {
        val w = minOf(dp(264), (box.width - 2 * gap).coerceAtLeast(dp(200)))
        val p = panel.layoutParams
        if (p.width != w) { p.width = w; panel.layoutParams = p }
    }

    // ---- open / close ----

    private fun ensureLoaded(): Boolean {
        val p = pkg()
        if (p == null || displayId() < 0) {
            toast("App not detected on this display yet")
            return false
        }
        if (p != loaded) {
            loaded = p
            val s = Macro.loadSet(act, p)
            set = s
            cur = s.list[s.active.coerceIn(0, s.list.lastIndex)].copy()
            rebuildMarkers()
        }
        return true
    }

    /** True while a macro is counting down, recording or playing: the button can't be hidden then. */
    fun busy(): Boolean = locked()

    /** For the viewer's macro button: opens the panel, or closes it (asking about unsaved changes first). */
    fun toggle() { if (open) unsavedPrompt { setOpen(false) } else setOpen(true) }

    fun isOpen(): Boolean = open

    /** Called whenever the panel opens or closes, so the viewer's macro bubble can show it. */
    var onOpenChanged: (() -> Unit)? = null

    private fun setOpen(on: Boolean) {
        val was = open
        setOpenInner(on)
        if (open != was) onOpenChanged?.invoke()
    }

    private fun setOpenInner(on: Boolean) {
        if (on) {
            if (!ensureLoaded()) return
            open = true
            editMode = false
            selected = -1
            panel.visibility = View.VISIBLE
            applyHide()
            restyle()
            relayout()
            refresh()
            hole(panel)
            ui.removeCallbacks(tick)
            ui.postDelayed(tick, 500)
        } else {
            open = false
            editMode = false
            panel.visibility = View.GONE
            for (m in markers) m.visibility = View.GONE
            for (g in ghosts) g.visibility = View.GONE
            syncEnds()
        }
    }

    private fun locked(): Boolean = counting || Macro.state(displayId()) != Macro.STOPPED

    private fun toggleEdit() {
        if (locked() && Macro.state(displayId()) == Macro.PLAYING) return
        if (counting) return
        if (editMode) {
            unsavedPrompt { editMode = false; selected = -1; restyle(); refresh() }
        } else {
            editMode = true
            hidePtrs = false
            applyHide()
            restyle()
            refresh()
        }
    }

    // ---- saving ----

    private fun dirty(): Boolean {
        val s = set ?: return false
        val saved = s.list.getOrNull(s.active) ?: return false
        return loaded != null && Macro.macSig(cur) != Macro.macSig(saved)
    }

    /** True when every change is saved as it is made (the default). Turn it off in Macro settings to save by hand. */
    private fun autoOn(): Boolean = prefs.getBoolean("autosave", true)

    /** True while a finger is on a pointer, so a half-finished drag isn't saved. */
    private var editing = false

    private fun save(quiet: Boolean = false) {
        val s = set ?: return
        val p = loaded ?: return
        if (!dirty()) return
        s.list[s.active] = cur.copy()
        Macro.saveSet(act, p, s)
        if (!quiet) {
            toast("Saved")
            refresh()
        }
    }

    private fun revert() {
        val s = set ?: return
        cur = s.list[s.active].copy()
        selected = -1
        rebuildMarkers()
        refresh()
    }

    private fun revertPrompt() {
        if (!dirty()) return
        confirm("Revert changes?", "\"${cur.name}\" goes back to how it was last saved.", "Revert", "Keep editing") { revert() }
    }

    /** Runs [then] straight away, or first asks what to do with unsaved changes. */
    private fun unsavedPrompt(then: () -> Unit) {
        if (autoOn()) { save(quiet = true); then(); return }
        if (!dirty()) { then(); return }
        confirm(
            "Unsaved changes", "\"${cur.name}\" has changes that aren't saved.", "Save", "Keep editing",
            "Discard" to { revert(); then() },
        ) { save(); then() }
    }

    /** For the viewer's back arrow: true if it was held back to ask about unsaved changes. */
    fun confirmLeave(then: () -> Unit): Boolean {
        if (autoOn()) { save(quiet = true); return false }
        if (!dirty()) return false
        unsavedPrompt(then)
        return true
    }

    fun dismissAll() {
        ui.removeCallbacks(tick)
        if (Macro.onPress === pressCb) Macro.onPress = null // don't keep this screen alive after it is closed
        for (d in ArrayList(dialogs)) try { d.dismiss() } catch (_: Throwable) {}
    }

    /** Arrows from each swipe's start to its end. While a run is paused or playing, a dim arrow shows where it really swipes. */
    private inner class SwipeLines : View(act) {
        private val strong = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = Ui.dpf(act, 3f); strokeCap = Paint.Cap.ROUND; color = Color.argb(235, 255, 152, 0)
        }
        private val dim = Paint(strong).apply { color = Color.argb(120, 255, 255, 255); strokeWidth = Ui.dpf(act, 2f) }

        private fun head(c: Canvas, x: Float, y: Float, a: Double, p: Paint) {
            val h = Ui.dpf(act, 13f)
            for (side in doubleArrayOf(-0.5, 0.5)) {
                val b = a + Math.PI + side
                c.drawLine(x, y, x + (h * Math.cos(b)).toFloat(), y + (h * Math.sin(b)).toFloat(), p)
            }
        }

        /** A line with a head at its end, and one at its start too when [both] (a swing goes both ways). */
        private fun arrow(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, p: Paint, both: Boolean) {
            c.drawLine(x1, y1, x2, y2, p)
            head(c, x2, y2, Math.atan2((y2 - y1).toDouble(), (x2 - x1).toDouble()), p)
            if (both) head(c, x1, y1, Math.atan2((y1 - y2).toDouble(), (x1 - x2).toDouble()), p)
        }

        override fun onDraw(c: Canvas) {
            if (sv.width <= 0 || sv.height <= 0) return
            val snap = if (Macro.state(displayId()) != Macro.STOPPED) Macro.snapshot(displayId()) else null
            fun px(f: Float) = sv.left + f * sv.width
            fun py(f: Float) = sv.top + f * sv.height
            for ((i, p) in cfg.pts.withIndex()) {
                if (p.kind == Macro.SWIPE) arrow(c, px(p.fx), py(p.fy), px(p.ex), py(p.ey), strong, p.swing)
                val s = snap?.getOrNull(i)
                if (s != null && s.kind == Macro.SWIPE && (s.kind != p.kind || s.swing != p.swing || differs(s, p))) arrow(c, px(s.fx), py(s.fy), px(s.ex), py(s.ey), dim, s.swing)
            }
        }
    }

    private fun differs(a: Macro.Pt, b: Macro.Pt): Boolean =
        Math.abs(a.fx - b.fx) > 0.01f || Math.abs(a.fy - b.fy) > 0.01f || Math.abs(a.ex - b.ex) > 0.01f || Math.abs(a.ey - b.ey) > 0.01f

    /** Shows each swipe's end point and the arrows whenever the pointers themselves are shown. */
    private fun syncEnds() {
        val show = open && !hidePtrs
        for ((i, e) in ends.withIndex()) e.visibility = if (show && cfg.pts.getOrNull(i)?.kind == Macro.SWIPE) View.VISIBLE else View.GONE
        lines?.visibility = if (show) View.VISIBLE else View.GONE
        lines?.invalidate()
    }

    private fun newEnd(): TextView {
        val e = TextView(act).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            elevation = Ui.dpf(act, 6f)
            text = "\u2192"
            setTextColor(Color.WHITE)
        }
        var dx = 0f
        var dy = 0f
        var sx = 0f
        var sy = 0f
        var moved = false
        val slop = dp(8)
        // Holding still on the end point (in Edit mode, with nothing running) opens the pointer's menu.
        val fire = Runnable {
            if (!moved && editMode && !locked()) {
                val i = ends.indexOf(e)
                if (i >= 0) { e.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); pointerCard(i) }
            }
        }
        e.setOnTouchListener { v, ev ->
            val st = Macro.state(displayId())
            if (!editMode || st == Macro.PLAYING || counting) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = v.x - ev.rawX; dy = v.y - ev.rawY
                    sx = ev.rawX; sy = ev.rawY
                    moved = false
                    editing = true
                    select(ends.indexOf(v))
                    ui.postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && Math.abs(ev.rawX - sx) + Math.abs(ev.rawY - sy) > slop) {
                        moved = true
                        ui.removeCallbacks(fire)
                    }
                    val i = ends.indexOf(v)
                    if (moved && i >= 0) {
                        val half = esize / 2f
                        v.x = (ev.rawX + dx).coerceIn(sv.left - half, sv.right - half)
                        v.y = (ev.rawY + dy).coerceIn(sv.top - half, sv.bottom - half)
                        val p = cfg.pts[i]
                        p.ex = ((v.x + half - sv.left) / sv.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        p.ey = ((v.y + half - sv.top) / sv.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        lines?.invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(fire)
                    editing = false
                    if (moved) refresh()
                }
            }
            true
        }
        box.addView(e, FrameLayout.LayoutParams(esize, esize, Gravity.TOP or Gravity.START))
        ends.add(e)
        return e
    }

    // ---- pointers ----

    private fun newMarker(): TextView {
        val m = TextView(act).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            elevation = Ui.dpf(act, 6f)
        }
        var dx = 0f
        var dy = 0f
        var sx = 0f
        var sy = 0f
        var moved = false
        val slop = dp(8)
        // Holding still on a pointer (in Edit mode, with nothing running) opens its menu.
        val fire = Runnable {
            if (!moved && editMode && !locked()) {
                val i = markers.indexOf(m)
                if (i >= 0) { m.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); pointerCard(i) }
            }
        }
        m.setOnTouchListener { v, e ->
            val st = Macro.state(displayId())
            // Outside Edit mode (or while running) pointers are only for looking at: touches go through to the display.
            if (!editMode || st == Macro.PLAYING || counting) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = v.x - e.rawX; dy = v.y - e.rawY
                    sx = e.rawX; sy = e.rawY
                    moved = false
                    editing = true
                    select(markers.indexOf(v))
                    ui.postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && Math.abs(e.rawX - sx) + Math.abs(e.rawY - sy) > slop) {
                        moved = true
                        ui.removeCallbacks(fire)
                    }
                    val i = markers.indexOf(v)
                    if (moved && i >= 0) {
                        val half = msize / 2f
                        v.x = (e.rawX + dx).coerceIn(sv.left - half, sv.right - half)
                        v.y = (e.rawY + dy).coerceIn(sv.top - half, sv.bottom - half)
                        val p = cfg.pts[i]
                        p.fx = ((v.x + half - sv.left) / sv.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        p.fy = ((v.y + half - sv.top) / sv.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        hole(v)
                        updateGhosts()
                        lines?.invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(fire)
                    editing = false
                    if (moved) refresh()
                }
            }
            true
        }
        box.addView(m, FrameLayout.LayoutParams(msize, msize, Gravity.TOP or Gravity.START))
        markers.add(m)
        return m
    }

    /** Rebuilds every pointer view from the macro. Used after anything that changes the list. */
    private fun rebuildMarkers() {
        for (m in markers) box.removeView(m)
        markers.clear()
        for (e in ends) box.removeView(e)
        ends.clear()
        for (g in ghosts) box.removeView(g)
        ghosts.clear()
        for (i in cfg.pts.indices) {
            newMarker().visibility = if (open && !hidePtrs) View.VISIBLE else View.GONE
            newEnd().visibility = View.GONE
        }
        restyle()
        relayout()
        if (markers.isNotEmpty()) hole(markers[0])
    }

    private fun select(i: Int) { selected = i; restyle() }

    private fun kindFill(kind: Int, alpha: Int): Int = when (kind) {
        Macro.HOLD -> Color.argb(alpha, 123, 31, 162)
        Macro.LONG -> Color.argb(alpha, 25, 118, 210)
        Macro.SWIPE -> Color.argb(alpha, 230, 108, 0)
        else -> Color.argb(alpha, 0, 150, 136)
    }

    private fun restyle() {
        for ((i, m) in markers.withIndex()) {
            val p = cfg.pts.getOrNull(i) ?: continue
            m.text = "${p.letter()}${i + 1}"
            // A pointer with a shadow isn't where the run presses, so the shadow is the one that flashes.
            val flashing = down.contains(i) && !hasShadow(i)
            m.setTextColor(if (flashing) Color.rgb(20, 24, 30) else Color.WHITE)
            val ring = if (i == selected) Color.rgb(255, 214, 0) else Color.WHITE
            m.background = Ui.shape(if (flashing) Color.WHITE else kindFill(p.kind, 215), Ui.dpf(act, msize / 2f), ring, if (i == selected) 5 else 2)
            m.scaleX = if (flashing) 1.25f else 1f
            m.scaleY = m.scaleX
        }
        for ((i, e) in ends.withIndex()) {
            e.background = Ui.shape(kindFill(Macro.SWIPE, 215), Ui.dpf(act, esize / 2f),
                if (i == selected) Color.rgb(255, 214, 0) else Color.WHITE, if (i == selected) 5 else 2)
        }
        updateGhosts()
        syncEnds()
    }

    private fun flash(idx: Int, isDown: Boolean) {
        if (isDown) { down.add(idx); restyle() }
        else ui.postDelayed({ down.remove(idx); restyle() }, 160)
    }

    private fun snapshotPt(i: Int): Macro.Pt? {
        if (Macro.state(displayId()) == Macro.STOPPED) return null
        return Macro.snapshot(displayId())?.getOrNull(i)
    }

    private fun moved(i: Int): Boolean {
        val s = snapshotPt(i) ?: return false
        val p = cfg.pts.getOrNull(i) ?: return false
        return Math.abs(s.fx - p.fx) > 0.01f || Math.abs(s.fy - p.fy) > 0.01f
    }

    private fun hasShadow(i: Int): Boolean = open && moved(i)

    private fun endMoved(i: Int): Boolean {
        val s = snapshotPt(i) ?: return false
        val p = cfg.pts.getOrNull(i) ?: return false
        return s.kind == Macro.SWIPE && (Math.abs(s.ex - p.ex) > 0.01f || Math.abs(s.ey - p.ey) > 0.01f)
    }

    private fun anyMoved(): Boolean = cfg.pts.indices.any { moved(it) || endMoved(it) }

    /** Shadows: where a running or paused macro really presses, for pointers that were moved since it started. */
    private fun updateGhosts() {
        if (sv.width <= 0) return
        if (hidePtrs) { for (g in ghosts) g.visibility = View.GONE; return }
        while (ghosts.size < cfg.pts.size) {
            val g = TextView(act).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                visibility = View.GONE
            }
            box.addView(g, FrameLayout.LayoutParams(msize, msize, Gravity.TOP or Gravity.START))
            ghosts.add(g)
        }
        val half = msize / 2f
        for ((i, g) in ghosts.withIndex()) {
            val p = cfg.pts.getOrNull(i)
            val s = if (p != null && hasShadow(i)) snapshotPt(i) else null
            if (p == null || s == null) {
                g.visibility = View.GONE
                continue
            }
            val flashing = down.contains(i)
            g.text = "${s.letter()}${i + 1}"
            g.setTextColor(if (flashing) Color.rgb(20, 24, 30) else Color.argb(210, 255, 255, 255))
            g.background = Ui.shape(if (flashing) Color.WHITE else kindFill(s.kind, 90), Ui.dpf(act, msize / 2f), Color.argb(170, 255, 255, 255), 2)
            g.scaleX = if (flashing) 1.25f else 1f
            g.scaleY = g.scaleX
            g.x = sv.left + s.fx * sv.width - half
            g.y = sv.top + s.fy * sv.height - half
            if (g.visibility != View.VISIBLE) { g.visibility = View.VISIBLE; hole(g) }
        }
    }

    /** Puts every pointer where its saved fraction says, inside the picture. */
    private fun relayout() {
        if (sv.width <= 0 || sv.height <= 0) return
        val half = msize / 2f
        for ((i, m) in markers.withIndex()) {
            val p = cfg.pts.getOrNull(i) ?: continue
            m.x = sv.left + p.fx * sv.width - half
            m.y = sv.top + p.fy * sv.height - half
        }
        val eh = esize / 2f
        for ((i, e) in ends.withIndex()) {
            val p = cfg.pts.getOrNull(i) ?: continue
            e.x = sv.left + p.ex * sv.width - eh
            e.y = sv.top + p.ey * sv.height - eh
        }
        lines?.invalidate()
        updateGhosts()
        if (markers.isNotEmpty()) hole(markers[0])
    }

    private fun addPoint() {
        if (!ensureLoaded() || locked()) return
        val n = cfg.pts.size
        if (n >= 30) { toast("30 pointers is the most"); return }
        val off = (n % 5) * 0.04f
        cfg.pts = cfg.pts.toMutableList().also { it.add(Macro.Pt(0.5f + off, 0.5f + off)) }
        selected = n
        rebuildMarkers()
        refresh()
    }

    private fun deleteSelected() {
        val i = if (selected in markers.indices) selected else markers.lastIndex
        deleteAt(i)
    }

    private fun deleteAt(i: Int) {
        if (locked() || i !in cfg.pts.indices) return
        cfg.pts = cfg.pts.toMutableList().also { it.removeAt(i) }
        selected = -1
        rebuildMarkers()
        refresh()
    }

    private fun duplicateAt(i: Int) {
        if (locked() || i !in cfg.pts.indices) return
        if (cfg.pts.size >= 30) { toast("30 pointers is the most"); return }
        val p = cfg.pts[i]
        val c = Macro.Pt((p.fx + 0.05f).coerceAtMost(1f), (p.fy + 0.05f).coerceAtMost(1f), p.kind, p.dur, p.wait,
            (p.ex + 0.05f).coerceAtMost(1f), (p.ey + 0.05f).coerceAtMost(1f), p.speed)
        cfg.pts = cfg.pts.toMutableList().also { it.add(i + 1, c) }
        selected = i + 1
        rebuildMarkers()
        refresh()
    }

    private fun movePoint(i: Int, j: Int) {
        if (locked() || i !in cfg.pts.indices || j !in cfg.pts.indices) return
        val l = cfg.pts.toMutableList()
        val p = l.removeAt(i)
        l.add(j, p)
        cfg.pts = l
        selected = j
        rebuildMarkers()
        refresh()
    }

    private fun resetMoved() {
        val snap = Macro.snapshot(displayId()) ?: return
        for ((i, p) in cfg.pts.withIndex()) {
            val s = snap.getOrNull(i) ?: continue
            p.fx = s.fx; p.fy = s.fy; p.ex = s.ex; p.ey = s.ey
        }
        relayout()
        refresh()
    }

    // ---- menus (dialogs) ----

    private fun landscape(): Boolean = act.resources.displayMetrics.let { it.widthPixels > it.heightPixels }

    private fun showDialog(content: View, wide: Boolean = false, onBack: (() -> Unit)? = null): Dialog {
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setContentView(content)
        val dm = act.resources.displayMetrics
        val w = minOf(dp(if (wide) 600 else 380), dm.widthPixels - 2 * dp(14))
        d.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setDimAmount(0.55f)
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            win.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        d.setCanceledOnTouchOutside(false)
        d.setOnKeyListener { _, k, ev ->
            if (k == KeyEvent.KEYCODE_BACK) {
                if (ev.action == KeyEvent.ACTION_UP) { if (onBack != null) onBack() else d.dismiss() }
                true
            } else false
        }
        d.setOnDismissListener { dialogs.remove(d); refresh() }
        dialogs.add(d)
        d.show()
        d.window?.let { win ->
            @Suppress("DEPRECATION")
            win.decorView.systemUiVisibility = act.window.decorView.systemUiVisibility
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        return d
    }

    private fun card(): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(16))
        background = Ui.shape(surface, Ui.dpf(act, 24f), Ui.hair(), Ui.dp(act, 1))
    }

    private fun lp(top: Int = 8): LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun textButton(label: String, primary: Boolean, onClick: () -> Unit): TextView = tv(label, 14f, if (primary) onAccent else ink, true).apply {
        gravity = Gravity.CENTER
        setSingleLine(true)
        setPadding(dp(22), dp(12), dp(22), dp(12))
        background = Ui.shape(if (primary) accent else soft, Ui.dpf(act, 16f))
        setOnClickListener { onClick() }
    }

    private fun footer(vararg btns: View): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        for (b in btns) addView(b, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
    }

    private fun section(label: String, content: View, right: View? = null): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv(label.uppercase(), 10.5f, dim, true).apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, -2, 1f))
        if (right != null) head.addView(right)
        addView(head)
        addView(content, lp(6))
        setPadding(0, 0, 0, dp(14))
    }

    private fun segmented(options: List<String>, sel: Int, onPick: (Int) -> Unit): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background = Ui.shape(soft, Ui.dpf(act, 16f))
        for ((i, o) in options.withIndex()) {
            addView(tv(o, 13f, if (i == sel) onAccent else ink, i == sel).apply {
                gravity = Gravity.CENTER
                setSingleLine(true)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                background = if (i == sel) Ui.shape(accent, Ui.dpf(act, 13f)) else null
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun smallPill(label: String, on: Boolean, onClick: () -> Unit): TextView = tv(label, 12f, if (on) onAccent else ink, true).apply {
        gravity = Gravity.CENTER
        setSingleLine(true)
        setPadding(dp(12), dp(5), dp(12), dp(5))
        background = Ui.shape(if (on) accent else soft, Ui.dpf(act, 14f))
        setOnClickListener { onClick() }
    }

    /** Two columns in landscape, so the menu stays short enough to never need scrolling. One column otherwise. */
    private fun twoCol(left: List<View>, right: List<View>): LinearLayout {
        if (!landscape()) return LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            for (v in left + right) addView(v)
        }
        val l = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; for (v in left) addView(v) }
        val r = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; for (v in right) addView(v) }
        return LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(l, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
            addView(r, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        }
    }

    private fun pretty(ms: Long): String {
        if (ms < 1000) return "$ms ms"
        if (ms < 60_000) return if (ms % 1000 == 0L) "${ms / 1000} s" else "${ms / 1000.0} s"
        val totalS = ms / 1000
        if (totalS < 3600) return "${totalS / 60} min" + (if (totalS % 60 > 0) " ${totalS % 60} s" else "")
        val totalM = totalS / 60
        if (totalM < 1440) return "${totalM / 60} h" + (if (totalM % 60 > 0) " ${totalM % 60} min" else "")
        val totalH = totalM / 60
        return "${totalH / 24} d" + (if (totalH % 24 > 0) " ${totalH % 24} h" else "")
    }

    private fun msStep(v: Long): Long = when {
        v < 1000 -> 50L
        v < 10_000 -> 250L
        v < 60_000 -> 1000L
        v < 600_000 -> 5000L
        else -> 60_000L
    }

    private fun stepBtn(label: String, enabled: Boolean, onStep: () -> Unit): TextView {
        val b = tv(label, 22f, ink, true).apply {
            gravity = Gravity.CENTER
            background = Ui.shape(soft, Ui.dpf(act, 14f))
        }
        val rep = object : Runnable {
            var n = 0
            override fun run() {
                onStep()
                n++
                ui.postDelayed(this, if (n < 6) 140L else 60L)
            }
        }
        b.setOnTouchListener { v, e ->
            if (enabled) when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { rep.n = 0; onStep(); ui.postDelayed(rep, 450L); v.isPressed = true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { ui.removeCallbacks(rep); v.isPressed = false }
            }
            true
        }
        return b
    }

    /** A number you can type into or nudge with - and +. Hold a button to keep going. */
    private fun stepper(
        get: () -> Long, set: (Long) -> Unit, min: Long, max: Long, suffix: String,
        step: (Long) -> Long, caption: (Long) -> String, enabled: Boolean = true,
    ): View {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val field = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(get().toString())
            gravity = Gravity.CENTER
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
            background = null
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setSelectAllOnFocus(true)
            filters = arrayOf(InputFilter.LengthFilter(11))
            isEnabled = enabled
            setPadding(0, dp(4), 0, dp(4))
        }
        val cap = tv(caption(get()), 11.5f, dim).apply { gravity = Gravity.CENTER }
        var updating = false
        fun show() {
            updating = true
            field.setText(get().toString())
            field.setSelection(field.text.length)
            updating = false
            cap.text = caption(get())
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                val v = (s?.toString()?.toLongOrNull() ?: 0L).coerceIn(min, max)
                set(v)
                cap.text = caption(v)
            }
        })
        fun nudge(dir: Int) {
            val cur = get()
            val st = step(if (dir < 0) maxOf(cur - 1, 0L) else cur)
            set((cur + dir * st).coerceIn(min, max))
            show()
        }
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(stepBtn("–", enabled) { nudge(-1) }, LinearLayout.LayoutParams(dp(46), dp(46)))
        val mid = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        mid.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        mid.addView(tv(suffix, 12f, dim).apply { setPadding(0, 0, dp(10), 0) })
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(stepBtn("+", enabled) { nudge(1) }, LinearLayout.LayoutParams(dp(46), dp(46)))
        col.addView(row)
        col.addView(cap)
        if (!enabled) col.alpha = 0.45f
        return col
    }

    private fun confirm(
        title: String, msg: String, yes: String, no: String,
        third: Pair<String, () -> Unit>? = null, onYes: () -> Unit,
    ) {
        val root = card()
        root.addView(tv(title, 18f, ink, true))
        root.addView(tv(msg, 13.5f, dim), lp(8))
        var d: Dialog? = null
        val btns = ArrayList<View>()
        if (third != null) btns.add(textButton(third.first, false) { d?.dismiss(); third.second() })
        btns.add(textButton(no, false) { d?.dismiss() })
        btns.add(textButton(yes, true) { d?.dismiss(); onYes() })
        root.addView(footer(*btns.toTypedArray()), lp(18))
        d = showDialog(root)
    }

    // ---- the pointer menu ----

    private fun pointerCard(i: Int) {
        val orig = cfg.pts.getOrNull(i) ?: return
        val d = orig.copy()
        val root = card()
        var dlg: Dialog? = null
        val lastIdx = cfg.pts.size - 1
        fun differs() = d.kind != orig.kind || d.wait != orig.wait || (d.kind != Macro.TAP && d.dur != orig.dur) ||
            (d.kind == Macro.SWIPE && (d.ex != orig.ex || d.ey != orig.ey || d.speed != orig.speed))
        fun closeNow() { dlg?.dismiss() }
        fun guard(after: () -> Unit) {
            if (differs()) confirm("Discard changes?", "You changed this pointer but didn't save.", "Discard", "Keep editing") { closeNow(); after() }
            else { closeNow(); after() }
        }
        lateinit var render: () -> Unit
        render = {
            root.removeAllViews()
            val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(tv("Pointer ${i + 1}", 19f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
            fun small(g: Int, desc: String, on: Boolean, f: () -> Unit) {
                val b = IconButton(act, g, 38, 19, desc)
                b.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { leftMargin = dp(6) }
                if (on) b.setOnClickListener { f() } else b.alpha = 0.3f
                head.addView(b)
            }
            small(GlyphView.LEFT, "Move earlier", i > 0) { guard { movePoint(i, i - 1) } }
            small(GlyphView.RIGHT, "Move later", i < lastIdx) { guard { movePoint(i, i + 1) } }
            small(GlyphView.COPY, "Duplicate", true) { guard { duplicateAt(i) } }
            small(GlyphView.TRASH, "Delete", true) { guard { deleteAt(i) } }
            root.addView(head)

            val left = ArrayList<View>()
            val right = ArrayList<View>()
            left.add(section("Type", segmented(listOf("Tap", "Hold", "Long", "Swipe"), d.kind) { n ->
                val old = d.kind
                d.kind = n
                if (n == Macro.HOLD && old == Macro.TAP) d.dur = 0L
                if (n == Macro.LONG && d.dur < 50L) d.dur = 1000L
                if (n == Macro.HOLD && old == Macro.LONG && d.dur < 50L) d.dur = 1000L
                if (n == Macro.SWIPE && old != Macro.SWIPE) {
                    d.dur = Macro.SWIPE_MS
                    // A swipe that hasn't been given an end yet goes a quarter of the picture up (or down, near the top).
                    if (d.ex == d.fx && d.ey == d.fy) d.ey = if (d.fy > 0.35f) d.fy - 0.25f else d.fy + 0.25f
                }
                if (old == Macro.SWIPE && n == Macro.HOLD) d.dur = 0L
                if (old == Macro.SWIPE && n == Macro.LONG) d.dur = 1000L
                render()
            }))
            if (d.kind == Macro.SWIPE) {
                left.add(section("Swipe", segmented(listOf("Timed", "Forever"), if (d.swing) 1 else 0) { n ->
                    if (n == 1) d.dur = Macro.FOREVER else if (d.dur <= 0) d.dur = Macro.SWIPE_MS
                    render()
                }))
                left.add(tv(
                    if (d.swing) "Stays down and swings back and forth between the pointer and the arrow's end at a steady speed until you Pause or Stop, even between rounds. The next pointer carries on at once."
                    else "Presses at the pointer, drags to the arrow's end and lets go. The next pointer waits for it to finish.",
                    11.5f, dim).apply { setPadding(0, 0, 0, dp(10)) })
                if (d.swing && i == lastIdx) left.add(tv("As the last pointer, it swings until you Pause or Stop.", 11.5f, dim).apply { setPadding(0, 0, 0, dp(10)) })
            }
            if (d.kind == Macro.HOLD) {
                val mode = if (d.dur > 0) 0 else if (d.dur == 0L) 1 else 2
                left.add(section("Hold", segmented(listOf("Timed", "Until the end", "Forever"), mode) { n ->
                    when (n) {
                        0 -> if (d.dur <= 0) d.dur = 1000L
                        1 -> d.dur = 0L
                        else -> d.dur = Macro.FOREVER
                    }
                    render()
                }))
                if (d.dur == Macro.FOREVER) left.add(tv("Stays down until you Pause or Stop, even between rounds.", 11.5f, dim).apply { setPadding(0, 0, 0, dp(10)) })
                if (d.dur == 0L && i == lastIdx) left.add(tv("As the last pointer, it holds until you Pause or Stop.", 11.5f, dim).apply { setPadding(0, 0, 0, dp(10)) })
            }
            if (d.kind == Macro.LONG || (d.kind == Macro.SWIPE && !d.swing) || (d.kind == Macro.HOLD && d.dur > 0)) {
                val label = when (d.kind) { Macro.LONG -> "Press for"; Macro.SWIPE -> "Swipe for"; else -> "Hold for" }
                val top = if (d.kind == Macro.SWIPE) 60_000L else Macro.MAX_MS
                right.add(section(label, stepper({ d.dur }, { d.dur = it.coerceAtLeast(1L).coerceAtMost(top) }, 1L, top, "ms", { v -> msStep(v) }, { v -> pretty(v) })))
            }
            if (d.swing) right.add(section("Swing speed", stepper(
                { d.speed.toLong() }, { d.speed = it.toInt() }, 50L, Macro.SWING_MAX_SPEED.toLong(), "px/s",
                { v -> if (v < 1000L) 50L else if (v < 5000L) 100L else 500L }, { v -> "$v pixels per second" })))
            val isDefault = d.wait < 0
            right.add(section(
                "Wait after",
                stepper(
                    { if (d.wait < 0) cfg.interval else d.wait }, { d.wait = it }, 0L, Macro.MAX_MS, "ms",
                    { v -> msStep(v) }, { v -> if (isDefault) "Default wait" else pretty(v) }, enabled = !isDefault,
                ),
                smallPill("Default", isDefault) { d.wait = if (d.wait < 0) cfg.interval else Macro.NO_WAIT; render() },
            ))
            root.addView(twoCol(left, right), lp(14))
            root.addView(footer(
                textButton("Cancel", false) { guard {} },
                textButton("Save", true) {
                    if (d.kind == Macro.TAP) d.dur = 0L
                    else if (!(d.kind == Macro.HOLD && d.dur <= 0) && !d.swing) d.dur = d.dur.coerceAtLeast(50L)
                    orig.kind = d.kind; orig.dur = d.dur; orig.wait = d.wait; orig.ex = d.ex; orig.ey = d.ey; orig.speed = d.speed
                    closeNow()
                    relayout()
                    restyle()
                    refresh()
                },
            ), lp(4))
        }
        render()
        dlg = showDialog(root, wide = landscape(), onBack = { guard {} })
    }

    // ---- macro settings ----

    private fun settingsCard() {
        if (locked()) { toast("Stop the macro first"); return }
        val root = card()
        var dlg: Dialog? = null
        lateinit var render: () -> Unit
        render = {
            root.removeAllViews()
            root.addView(tv("Macro settings", 19f, ink, true))
            root.addView(tv(cur.name, 12f, dim))
            val autoRow = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = Ui.shape(soft, Ui.dpf(act, 16f))
            }
            val autoText = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            autoText.addView(tv("Save automatically", 14f, ink, true))
            autoText.addView(tv("Every change is saved as you make it.", 11.5f, dim))
            autoRow.addView(autoText, LinearLayout.LayoutParams(0, -2, 1f))
            val autoSwitch = SwitchView(act)
            autoSwitch.set(autoOn(), false)
            autoRow.addView(autoSwitch)
            autoRow.setOnClickListener {
                val on = !autoOn()
                prefs.edit().putBoolean("autosave", on).apply()
                autoSwitch.set(on)
                refresh()
            }
            root.addView(autoRow, lp(12))
            val left = ArrayList<View>()
            val right = ArrayList<View>()
            val mode = when (cfg.loops) { 1 -> 0; 0 -> 1; else -> 2 }
            left.add(section("Repeat", segmented(listOf("Once", "Forever", "Times"), mode) { n ->
                cfg.loops = when (n) { 0 -> 1; 1 -> 0; else -> if (cfg.loops >= 2) cfg.loops else 3 }
                render()
            }))
            if (cfg.loops >= 2) {
                left.add(section("Number of rounds", stepper({ cfg.loops.toLong() }, { cfg.loops = it.toInt().coerceAtLeast(2) }, 2L, 99_999L, "times", { 1L }, { "" })))
            }
            left.add(section("Stop after", stepper(
                { cfg.minutes.toLong() }, { cfg.minutes = it.toInt() }, 0L, 10_080L, "min",
                { v -> if (v < 10) 1L else if (v < 60) 5L else 15L },
                { v -> if (v == 0L) "No time limit" else pretty(v * 60_000L) },
            )))
            right.add(section("Default wait", stepper(
                { cfg.interval }, { cfg.interval = it.coerceAtLeast(20L) }, 20L, Macro.MAX_MS, "ms",
                { v -> msStep(v) }, { v -> pretty(v) },
            )))
            right.add(section("Start countdown", stepper(
                { cfg.countdown.toLong() }, { cfg.countdown = it.toInt() }, 0L, 600L, "s",
                { 1L }, { v -> if (v == 0L) "Starts right away" else "$v s" },
            )))
            root.addView(twoCol(left, right), lp(14))
            root.addView(footer(textButton("Done", true) { dlg?.dismiss() }), lp(4))
        }
        render()
        dlg = showDialog(root, wide = landscape())
    }

    // ---- several macros per app ----

    private fun macrosCard() {
        val s = set ?: run { if (!ensureLoaded()) return; set ?: return }
        val root = card()
        var dlg: Dialog? = null
        fun guarded(action: () -> Unit) {
            if (locked()) { toast("Stop the macro first"); return }
            dlg?.dismiss()
            unsavedPrompt(action)
        }
        lateinit var render: () -> Unit
        render = {
            root.removeAllViews()
            root.addView(tv("Macros", 19f, ink, true))
            root.addView(tv("Each app keeps its own macros.", 12f, dim))
            val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            for ((i, m) in s.list.withIndex()) {
                val r = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(6), dp(8), dp(6))
                    background = Ui.shape(if (i == s.active) accentC else soft, Ui.dpf(act, 14f))
                    setOnClickListener { if (i == s.active) dlg?.dismiss() else guarded { activate(i) } }
                }
                val names = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                names.addView(tv(m.name, 15f, if (i == s.active) onAccentC else ink, true).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END })
                val n = m.cfg.pts.size
                names.addView(tv("$n pointer" + (if (n == 1) "" else "s"), 11.5f, dim))
                r.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
                fun act2(g: Int, desc: String, on: Boolean, f: () -> Unit) {
                    val b = IconButton(act, g, 36, 18, desc)
                    b.layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { leftMargin = dp(4) }
                    if (on) b.setOnClickListener { f() } else b.alpha = 0.3f
                    r.addView(b)
                }
                act2(GlyphView.EDIT, "Rename", true) { renameCard(m) { render() } }
                act2(GlyphView.COPY, "Duplicate", true) { guarded { duplicateMacro(i) } }
                act2(GlyphView.TRASH, "Delete", s.list.size > 1) {
                    guarded { confirm("Delete macro?", "\"${m.name}\" will be deleted.", "Delete", "Cancel") { deleteMacro(i) } }
                }
                list.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
            val sc = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(list) }
            root.addView(sc, LinearLayout.LayoutParams(-1, minOf(dp(60) * s.list.size + dp(6), dp(60) * 4)).apply { topMargin = dp(8) })
            root.addView(footer(
                textButton("New macro", false) { guarded { newMacro() } },
                textButton("Done", true) { dlg?.dismiss() },
            ), lp(14))
        }
        render()
        dlg = showDialog(root, wide = false)
    }

    private fun uniqueName(base: String): String {
        val s = set ?: return base
        var name = base
        var n = 2
        while (s.list.any { it.name == name }) { name = "$base $n"; n++ }
        return name
    }

    private fun activate(i: Int) {
        val s = set ?: return
        val p = loaded ?: return
        if (i !in s.list.indices) return
        s.active = i
        Macro.saveSet(act, p, s)
        cur = s.list[i].copy()
        selected = -1
        rebuildMarkers()
        refresh()
    }

    private fun newMacro() {
        val s = set ?: return
        var n = s.list.size + 1
        while (s.list.any { it.name == "Macro $n" }) n++
        s.list.add(Macro.Mac("Macro $n", Macro.Cfg()))
        activate(s.list.lastIndex)
    }

    private fun duplicateMacro(i: Int) {
        val s = set ?: return
        val c = s.list[i].copy()
        c.name = uniqueName(c.name + " copy")
        s.list.add(i + 1, c)
        activate(i + 1)
    }

    private fun deleteMacro(i: Int) {
        val s = set ?: return
        val p = loaded ?: return
        if (s.list.size <= 1) return
        s.list.removeAt(i)
        s.active = if (i < s.active) s.active - 1 else minOf(s.active, s.list.lastIndex)
        Macro.saveSet(act, p, s)
        cur = s.list[s.active].copy()
        selected = -1
        rebuildMarkers()
        refresh()
    }

    private fun renameCard(m: Macro.Mac, done: () -> Unit) {
        val root = card()
        root.addView(tv("Rename macro", 18f, ink, true))
        val field = EditText(act).apply {
            setText(m.name)
            setTextColor(ink)
            textSize = 16f
            setSingleLine(true)
            setSelectAllOnFocus(true)
            filters = arrayOf(InputFilter.LengthFilter(24))
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = Ui.shape(soft, Ui.dpf(act, 14f))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        root.addView(field, lp(12))
        var d: Dialog? = null
        root.addView(footer(
            textButton("Cancel", false) { d?.dismiss() },
            textButton("Save", true) {
                val name = field.text.toString().trim()
                val s = set
                val p = loaded
                if (name.isNotEmpty() && s != null && p != null) {
                    m.name = name
                    if (s.list.getOrNull(s.active) === m) cur.name = name
                    Macro.saveSet(act, p, s)
                }
                d?.dismiss()
                done()
            },
        ), lp(16))
        d = showDialog(root)
    }

    // ---- playback ----

    private fun syncGeo() {
        val (w, h, r) = geo()
        Macro.geometry(displayId(), w, h, r)
    }

    private fun togglePlay() {
        val id = displayId()
        if (id < 0) return
        if (counting) { cancelCountdown(); return }
        val (w, h, r) = geo()
        when (Macro.state(id)) {
            Macro.PLAYING -> Macro.pause(id)
            Macro.PAUSED -> Macro.resume(id)
            else -> {
                if (cfg.pts.isEmpty()) { toast("Add a pointer first"); return }
                editMode = false
                selected = -1
                if (cfg.countdown > 0) {
                    counting = true
                    countLeft = cfg.countdown
                    countView.text = countLeft.toString()
                    countView.visibility = View.VISIBLE
                    hole(countView)
                    ui.postDelayed(countTick, 1000L)
                } else {
                    Macro.start(id, cfg, w, h, r)
                }
            }
        }
        restyle()
        refresh()
    }

    private fun cancelCountdown() {
        counting = false
        ui.removeCallbacks(countTick)
        countView.visibility = View.GONE
        refresh()
    }

    private fun stopPlay() {
        if (counting) cancelCountdown()
        Macro.stop(displayId())
        restyle()
        refresh()
    }

    private fun refresh() {
        if (!open) return
        syncGeo()
        if (autoOn() && !editing && dirty()) save(quiet = true)
        val st = Macro.state(displayId())
        val busy = counting || st != Macro.STOPPED
        if ((st == Macro.PLAYING || counting) && editMode) { editMode = false; selected = -1; restyle() }
        val dirty = dirty()
        val chipText = cur.name + "  ▾"
        if (macroChip.text.toString() != chipText) macroChip.text = chipText
        paint(bEdit, if (editMode) 1 else 0)
        bEdit.alpha = if (st == Macro.PLAYING || counting) 0.4f else 1f
        bPlay.gv.glyph = when {
            counting -> GlyphView.STOP
            st == Macro.PLAYING -> GlyphView.PAUSE
            else -> GlyphView.PLAY
        }
        paint(bPlay, if (st == Macro.PLAYING) 0 else 2)
        bStop.alpha = if (busy) 1f else 0.4f
        rowB.visibility = if (editMode && !busy) View.VISIBLE else View.GONE
        rowC.visibility = if (editMode && st == Macro.PAUSED) View.VISIBLE else View.GONE
        val auto = autoOn()
        for (b in saves) { paint(b, if (dirty) 2 else 0); b.alpha = if (dirty) 1f else 0.4f; b.visibility = if (auto) View.GONE else View.VISIBLE }
        for (b in reverts) { b.alpha = if (dirty) 1f else 0.4f; b.visibility = if (auto) View.GONE else View.VISIBLE }
        bReset.alpha = if (anyMoved()) 1f else 0.4f
        hint.setTextColor(if (dirty) amber else dim)
        val hintText = when {
            counting -> "Starting in $countLeft. Tap ■ to cancel."
            dirty -> "Unsaved changes. Tap ✓ to save."
            editMode && st == Macro.PAUSED -> "Moved pointers apply on the next fresh start. Shadows show where it presses."
            editMode -> "Drag pointers. Hold one to change it."
            st == Macro.PLAYING -> "Running. Pause to move pointers."
            st == Macro.PAUSED -> "Paused. Edit to move pointers."
            else -> "Tap the pencil to move or change pointers."
        }
        if (hint.text.toString() != hintText) hint.text = hintText
        updateGhosts()
    }
}
