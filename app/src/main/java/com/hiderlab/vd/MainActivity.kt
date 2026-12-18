package com.hiderlab.vd

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.res.ColorStateList
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var chipsRow: LinearLayout
    private lateinit var setupCard: LinearLayout
    private lateinit var helperView: TextView
    private lateinit var btnGrant: View
    private lateinit var btnConnect: View
    private lateinit var btnLaunch: View
    private lateinit var presetsHeader: LinearLayout
    private lateinit var presetsBox: LinearLayout
    private lateinit var moreBtn: IconView
    private lateinit var tasksBox: LinearLayout

    private val versionName: String by lazy {
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Throwable) { "" }
    }

    private val refreshRunnable = Runnable { runOnUiThread { refresh() } }

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        log("Permission: ${if (result == PackageManager.PERMISSION_GRANTED) "granted" else "denied"}")
        runOnUiThread { refresh() }
    }
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Apps.load(applicationContext, force = true)
            // An app that is gone for good (not just being updated) takes what was saved for it along, Quick launch entry included.
            if (i.action == Intent.ACTION_PACKAGE_REMOVED && !i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                val gone = i.data?.schemeSpecificPart ?: return
                Vd.forgetApp(applicationContext, gone)
                refresh()
            }
        }
    }
    private val binderListener = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }
    private val deadListener = Shizuku.OnBinderDeadListener { runOnUiThread { refresh() } }

    private fun dp(v: Int) = Ui.dp(this, v)

    // ---------------------------------------------------------------- layout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        window.setBackgroundDrawable(ColorDrawable(Ui.BG))

        val frame = FrameLayout(this)
        frame.setBackgroundColor(Ui.BG)
        Ui.applyInsets(frame)

        val scroll = ScrollView(this)
        scroll.clipToPadding = false
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(12), dp(20), dp(120)) // bottom room for the floating button
        scroll.addView(root)
        frame.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        Ui.styleSystemBars(this)

        // header: large title, overflow menu, status chips
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val logo = LogoView(this, 48)
        val logoLp = LinearLayout.LayoutParams(-2, -2)
        logoLp.rightMargin = dp(14)
        head.addView(logo, logoLp)
        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.addView(Ui.text(this, "PocketScreen", 28f, Ui.TEXT, bold = true))
        titles.addView(Ui.text(this, "Apps on hidden displays", 14f, Ui.MUTED))
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val gearBtn = IconView(this, IconView.SETTINGS)
        gearBtn.contentDescription = "Settings"
        gearBtn.background = Ui.withRipple(Ui.shape(Ui.SURFACE, Ui.dpf(this, 24f), Ui.hair(), dp(1)), Ui.dpf(this, 24f))
        gearBtn.setOnClickListener { showSettings() }
        val gearLp = LinearLayout.LayoutParams(-2, -2)
        gearLp.rightMargin = dp(8)
        head.addView(gearBtn, gearLp)
        moreBtn = IconView(this, IconView.MORE)
        moreBtn.contentDescription = "More options"
        moreBtn.background = Ui.withRipple(Ui.shape(Ui.SURFACE, Ui.dpf(this, 24f), Ui.hair(), dp(1)), Ui.dpf(this, 24f))
        moreBtn.setOnClickListener { showMainMenu() }
        head.addView(moreBtn, LinearLayout.LayoutParams(-2, -2))
        Ui.add(root, head, top = 8)

        chipsRow = LinearLayout(this)
        chipsRow.orientation = LinearLayout.HORIZONTAL
        Ui.add(root, chipsRow, top = 16)

        // setup card: only shown while something still needs doing
        setupCard = Ui.card(this)
        helperView = Ui.text(this, "", 15f, Ui.TEXT)
        setupCard.addView(helperView)
        btnGrant = Ui.button(this, "Grant Shizuku permission", Ui.Kind.FILLED) { grant() }
        Ui.add(setupCard, btnGrant, top = 14)
        btnConnect = Ui.button(this, "Connect service", Ui.Kind.FILLED) { Vd.connect(applicationContext, force = true) }
        Ui.add(setupCard, btnConnect, top = 14)
        Ui.add(root, setupCard, top = 20)

        // list fades out under the floating button
        val fade = View(this)
        fade.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(Ui.BG, (Ui.BG and 0x00FFFFFF))
        )
        frame.addView(fade, FrameLayout.LayoutParams(-1, dp(120), Gravity.BOTTOM))

        // launch: extended floating action button
        btnLaunch = Ui.fab(this, "Launch app") { pickApp() }
        val fl = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
        fl.setMargins(0, 0, dp(20), dp(20))
        frame.addView(btnLaunch, fl)

        // quick launch
        presetsHeader = LinearLayout(this)
        presetsHeader.orientation = LinearLayout.VERTICAL
        addSection(presetsHeader, "Quick launch", null)
        Ui.add(root, presetsHeader)
        presetsBox = LinearLayout(this)
        presetsBox.orientation = LinearLayout.VERTICAL
        Ui.add(root, presetsBox, top = 8)

        // running apps and the displays they use, in one list
        runningCount = Ui.pill(this, "0", Ui.MUTED, Ui.SURFACE2, 11f)
        addSection(root, "Running now", runningCount)
        tasksBox = LinearLayout(this)
        tasksBox.orientation = LinearLayout.VERTICAL
        Ui.add(root, tasksBox, top = 8)

        // Load the app list and icons in the background now, so the picker opens instantly later.
        Apps.load(applicationContext)
        val pf = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgReceiver, pf, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(pkgReceiver, pf)

        Debug.init(applicationContext)
        Vd.listeners.add(refreshRunnable)
        Shizuku.addBinderReceivedListenerSticky(binderListener)
        Shizuku.addBinderDeadListener(deadListener)
        Shizuku.addRequestPermissionResultListener(permListener)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)

        refresh()
        val intro = ArrayList<View>()
        for (i in 0 until root.childCount) intro.add(root.getChildAt(i))
        Ui.reveal(intro)
    }

    private lateinit var runningCount: TextView

    private fun addSection(parent: LinearLayout, title: String, trailing: View?) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(Ui.sectionLabel(this, title), LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) row.addView(trailing)
        Ui.add(parent, row, top = 30)
    }

    override fun onResume() {
        super.onResume()
        // Light/dark or wallpaper colors changed while we were away: rebuild with the new palette.
        if (Ui.themeChanged(this)) { recreate(); return }
        refresh()
        for (n in watchedPrefs) getSharedPreferences(n, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        tickHandler.removeCallbacks(tick)
        tickHandler.postDelayed(tick, 30_000)
        startStats()
        Updater.autoCheck(applicationContext) { r -> runOnUiThread { if (!isFinishing) showUpdate(r) } }
    }

    private fun showUpdate(r: Updater.Release) {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "Update available", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "PocketScreen ${r.version} is out. You have $versionName.", 14f, Ui.MUTED), top = 4)
            val notes = r.notes.trim().lines().filter { it.isNotBlank() }.take(12).joinToString("\n")
            if (notes.isNotEmpty()) Ui.add(body, Ui.text(this, notes, 13f, Ui.TEXT), top = 12)
            Ui.add(body, Ui.button(this, "Download", Ui.Kind.FILLED) {
                dlg.dismiss()
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(r.page))) }
                catch (_: Throwable) { Ui.toast(this, "No browser found") }
            }, top = 16)
            Ui.add(body, Ui.button(this, "Later", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun checkUpdatesNow() {
        Ui.toast(this, "Checking for updates…")
        bg {
            val r = Updater.check(applicationContext)
            runOnUiThread {
                when (r) {
                    is Updater.Result.Newer -> showUpdate(r.release)
                    is Updater.Result.UpToDate -> Ui.toast(this, "You're up to date")
                    is Updater.Result.Failed -> Ui.toast(this, "Couldn't check: ${r.why}")
                }
            }
        }
    }

    // Keeps running time and time left fresh while the screen is open.
    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshTasks()
            tickHandler.postDelayed(this, 30_000)
        }
    }

    /**
     * Any change to the settings, a quick launch entry or an app's size redraws the main screen after a
     * moment, so the lists never show old values (limits, sizes, refresh rate...).
     */
    private val watchedPrefs = listOf("settings", "presets", "display", "app_size")
    private var lastAutoRefresh = 0L
    private val refreshSoon = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        lastAutoRefresh = System.currentTimeMillis()
        refresh()
        refreshTasks()
    }
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        // Not again right after a refresh, in case a refresh itself saves something.
        if (System.currentTimeMillis() - lastAutoRefresh > 400L) {
            tickHandler.removeCallbacks(refreshSoon)
            tickHandler.postDelayed(refreshSoon, 150)
        }
    }

    override fun onPause() {
        stopStats()
        tickHandler.removeCallbacks(tick)
        tickHandler.removeCallbacks(refreshSoon)
        for (n in watchedPrefs) getSharedPreferences(n, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    override fun onDestroy() {
        try { unregisterReceiver(pkgReceiver) } catch (_: Throwable) {}
        Vd.listeners.remove(refreshRunnable)
        Shizuku.removeBinderReceivedListener(binderListener)
        Shizuku.removeBinderDeadListener(deadListener)
        Shizuku.removeRequestPermissionResultListener(permListener)
        super.onDestroy()
    }

    private fun log(s: String) { Debug.write(s) }

    private fun bg(block: () -> Unit) {
        Thread {
            try { block() } catch (t: Throwable) { log("ERR: $t") }
        }.start()
    }

    // ---------------------------------------------------------------- state

    private fun refresh() {
        val ping = Vd.shizukuRunning()
        val perm = Vd.permitted()
        if (perm && Vd.service == null) Vd.connect(applicationContext)
        val connected = Vd.service != null
        val disp = Vd.displays

        chipsRow.removeAllViews()
        val chips = listOf(
            "Shizuku" to (if (ping) Ui.OK else Ui.BAD),
            "Permission" to (if (perm) Ui.OK else if (ping) Ui.WARN else Ui.BAD),
            "Service" to (if (connected) Ui.OK else if (perm) Ui.WARN else Ui.BAD)
        )
        // Chips are as wide as their text, 8 dp apart, from the start edge.
        for ((label, color) in chips) {
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.rightMargin = dp(8)
            chipsRow.addView(Ui.chip(this, color, label), lp)
        }

        helperView.text = when {
            !ping -> "Shizuku isn't running. Start it from wireless debugging, then come back."
            !perm -> "Allow PocketScreen in Shizuku to continue."
            else -> "Connecting to the service…"
        }
        setupCard.visibility = if (connected) View.GONE else View.VISIBLE
        btnGrant.visibility = if (ping && !perm) View.VISIBLE else View.GONE
        btnConnect.visibility = if (perm && !connected) View.VISIBLE else View.GONE
        btnLaunch.visibility = if (connected) View.VISIBLE else View.GONE
        renderPresets()
        refreshTasks()
    }

    private fun grant() {
        if (!Vd.shizukuRunning()) { log("Shizuku isn't running. Start it first."); return }
        Shizuku.requestPermission(100)
    }

    private fun emptyNote(text: String): View {
        val t = Ui.text(this, text, 14f, Ui.MUTED)
        t.gravity = Gravity.CENTER
        t.setLineSpacing(0f, 1.15f)
        t.setPadding(dp(28), dp(32), dp(28), dp(32))
        t.background = Ui.surface(this)
        return t
    }

    /** A row of small grey pills, for an app's or display's settings. */
    private fun pillRow(vararg labels: String): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (l in labels) {
            val p = Ui.pill(this, l, Ui.MUTED, Ui.SURFACE2, 11f)
            p.isSingleLine = true
            p.setPadding(dp(8), dp(3), dp(8), dp(3))
            val lp = LinearLayout.LayoutParams(-2, -2)
            if (r.childCount > 0) lp.leftMargin = dp(5)
            r.addView(p, lp)
        }
        return r
    }

    /** Small grey package name shown under an app's name. */
    private fun pkgText(pkg: String): TextView {
        val t = Ui.text(this, pkg, 11.5f, Ui.MUTED)
        t.isSingleLine = true
        t.ellipsize = TextUtils.TruncateAt.MIDDLE
        return t
    }

    /** App icon with rounded corners. */
    private fun appIcon(pkg: String): ImageView {
        val icon = ImageView(this)
        icon.tag = pkg
        icon.clipToOutline = true
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.28f)
            }
        }
        val cached = Apps.icon(this, pkg) { b -> if (icon.tag == pkg) icon.setImageBitmap(b) }
        if (cached != null) icon.setImageBitmap(cached)
        return icon
    }

    private fun listRow(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(76)
        row.setPadding(dp(16), dp(14), dp(4), dp(14))
        return row
    }

    private fun openViewer(id: Int) {
        startActivity(Intent(this, ViewerActivity::class.java).putExtra("display", id))
    }

    // ---------------------------------------------------------------- displays

    private fun renderPresets() {
        presetsBox.removeAllViews()
        val list = Vd.presets(this)
        val show = list.isNotEmpty() && Vd.service != null
        presetsHeader.visibility = if (show) View.VISIBLE else View.GONE
        presetsBox.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val rows = ArrayList<View>()
        for ((pkg, landscape) in list) {
            val row = listRow()
            row.setOnClickListener { confirmLaunch(pkg, landscape) { launchApp(pkg, landscape) } } // one tap (or one tap and a confirmation, if turned on)
            row.addView(appIcon(pkg), LinearLayout.LayoutParams(dp(46), dp(46)))

            val cfg = Vd.appCfg(this, pkg)
            val sz = Vd.sizeFor(this, landscape, cfg)
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val name = Ui.text(this, Apps.label(this, pkg), 16f, Ui.TEXT, bold = true)
            name.isSingleLine = true
            name.ellipsize = TextUtils.TruncateAt.END
            col.addView(name)
            col.addView(pkgText(pkg))
            Ui.add(col, pillRow(if (landscape) "Landscape" else "Portrait", "${sz.first}×${sz.second}"), top = 6)
            Ui.add(col, pillRow("${sz.third} DPI", hzText(AppSettings.effectiveRefreshRate(this, pkg))), top = 4)
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)

            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("App Settings") { showAppSettings(pkg, landscape) },
                    Ui.MenuItem("Remove", danger = true) { Vd.removePreset(this, pkg); renderPresets() }
                ))
            }
            row.addView(more)
            rows.add(row)
        }
        Ui.group(presetsBox, rows)
    }

    private data class Row(val display: Vd.Disp, val taskId: Int, val pkg: String)

    private val emptySince = HashMap<Int, Long>()

    // Rows the user just removed stay hidden for a few seconds, until the system catches up.
    private val hidingPkgs = HashMap<String, Long>()
    private val hidingDisplays = HashMap<Int, Long>()
    private val launching: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var statsCache: Map<String, Vd.Stat> = emptyMap()
    private var lastRows: List<Row> = emptyList()
    private var lastDisp: List<Vd.Disp> = emptyList()
    private var lastCrashes: List<Vd.Crash> = emptyList()
    private var lastStops: List<Vd.AutoStop> = emptyList()

    private fun hidePkg(pkg: String) { hidingPkgs[pkg] = System.currentTimeMillis(); rerender() }
    private fun hideDisplay(id: Int) { hidingDisplays[id] = System.currentTimeMillis(); rerender() }
    private fun rerender() = renderTasks(lastRows, lastDisp, statsCache, lastCrashes, lastStops)

    // ---- memory and CPU pills: refreshed once a second while this screen is open, written into the pills in place ----

    private class StatPill(val pkg: String, val mem: TextView?, val cpu: TextView?, val fps: TextView?)
    private val statPills = ArrayList<StatPill>()
    private var statsRunning = false
    @Volatile private var statsBusy = false
    private val statsExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val statsLoop = object : Runnable {
        override fun run() {
            if (!statsRunning) return
            val pkgs = lastRows.map { it.pkg }.distinct()
            if (pkgs.isEmpty() || !AppSettings.statsOn(applicationContext, pkgs)) { statsRunning = false; return }
            if (!statsBusy) {
                statsBusy = true
                statsExec.execute {
                    try {
                        statsCache = Vd.appStats(pkgs, pkgs.filter { AppSettings.showFps(applicationContext, it) })
                        runOnUiThread { applyStats() }
                    } catch (_: Throwable) {
                    } finally { statsBusy = false }
                }
            }
            tickHandler.postDelayed(this, 1000)
        }
    }

    private fun startStats() {
        if (statsRunning || isFinishing || isDestroyed) return
        if (lastRows.isEmpty() || !AppSettings.statsOn(applicationContext, lastRows.map { it.pkg })) return
        statsRunning = true
        tickHandler.post(statsLoop)
    }

    private fun stopStats() {
        statsRunning = false
        tickHandler.removeCallbacks(statsLoop)
    }

    private fun memText(s: Vd.Stat?) = Vd.memText(s)
    private fun cpuText(s: Vd.Stat?) = Vd.cpuText(s)

    private fun applyStats() {
        for (sp in statPills) {
            val s = statsCache[sp.pkg]
            sp.mem?.let { val t = memText(s); if (it.text.toString() != t) it.text = t }
            sp.cpu?.let { val t = cpuText(s); if (it.text.toString() != t) it.text = t }
            sp.fps?.let { val t = Vd.fpsText(s); if (it.text.toString() != t) it.text = t }
        }
    }

    private fun refreshTasks() {
        val disp = Vd.displays
        if (Vd.service == null) {
            lastRows = emptyList(); lastDisp = emptyList(); lastCrashes = Vd.crashes(this); lastStops = Vd.autoStops(this)
            rerender()
            return
        }
        bg {
            val rows = disp.flatMap { d -> Vd.tasks(d.id).map { Row(d, it.first, it.second) } }
            // Note apps that died on their own, and tell the user.
            for (c in Vd.checkCrashes(applicationContext, rows.map { it.pkg }.toSet(), launching.toSet())) {
                HostService.notifyCrash(applicationContext, c)
            }
            // Saved apps that have been uninstalled (while this screen was closed, say) are forgotten, Quick launch entry included.
            val forgot = Vd.forgetMissing(applicationContext)
            val crashes = Vd.crashes(applicationContext)
            val stops = Vd.autoStops(applicationContext)
            // Auto-clean displays that have had nothing on them for a while.
            val now = System.currentTimeMillis()
            var cleaned = forgot
            for (d in disp) {
                if (rows.any { it.display.id == d.id }) { emptySince.remove(d.id); continue }
                val since = emptySince.getOrPut(d.id) { now }
                if (now - since > 30_000L) {
                    emptySince.remove(d.id)
                    log("Auto-removed unused display #${d.id}")
                    Vd.releaseOnly(applicationContext, d.id)
                    cleaned = true
                }
            }
            // Show the rows right away with the last known numbers; the slow memory/CPU readout follows.
            runOnUiThread {
                lastRows = rows; lastDisp = disp; lastCrashes = crashes; lastStops = stops
                rerender()
                if (cleaned) refresh()
            }
            runOnUiThread { startStats() }
        }
    }

    private fun relaunch(c: Vd.Crash) = confirmLaunch(c.pkg, c.landscape) {
        Vd.clearCrash(this, c.pkg) // also removes the notification
        lastCrashes = lastCrashes.filter { it.pkg != c.pkg }
        launchApp(c.pkg, c.landscape)
        rerender()
    }

    private fun relaunchStopped(a: Vd.AutoStop) = confirmLaunch(a.pkg, a.landscape) {
        Vd.clearAutoStop(this, a.pkg)
        lastStops = lastStops.filter { it.pkg != a.pkg }
        launchApp(a.pkg, a.landscape)
        rerender()
    }

    /**
     * Runs [go] right away, or after a "Launch X?" sheet when Settings asks for one. An app that is already
     * running skips the sheet: launching it only says so (or offers a relaunch, which asks for itself).
     * The Choose-an-app sheet already ends in "Confirm and launch", so it doesn't go through here.
     */
    private fun confirmLaunch(pkg: String, landscape: Boolean, go: () -> Unit) {
        if (!AppSettings.confirmLaunch(this)) { go(); return }
        bg {
            val running = Vd.displayOf(pkg) != null
            runOnUiThread { if (running) go() else askLaunch(pkg, landscape, go) }
        }
    }

    private fun askLaunch(pkg: String, landscape: Boolean, go: () -> Unit) {
        val name = Apps.label(this, pkg)
        val sz = Vd.sizeFor(this, landscape, Vd.appCfg(this, pkg))
        val hz = AppSettings.effectiveRefreshRate(this, pkg)
        Ui.sheet(this) { body, dlg ->
            // App icon next to the question, like the app's row in the list.
            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = android.view.Gravity.CENTER_VERTICAL
            head.addView(appIcon(pkg), LinearLayout.LayoutParams(dp(52), dp(52)))
            val title = Ui.text(this, "Launch $name?", 22f, Ui.TEXT, bold = true)
            val tp = LinearLayout.LayoutParams(0, -2, 1f)
            tp.leftMargin = dp(14)
            head.addView(title, tp)
            body.addView(head)
            Ui.add(body, Ui.text(this, "$name opens on a hidden display, so it won't take over your screen. " +
                "You can open it from here whenever you want to see it.", 14f, Ui.MUTED), top = 12)
            // The display it will get, as small tags instead of one run-on line.
            val tags = LinearLayout(this)
            tags.orientation = LinearLayout.HORIZONTAL
            for (label in listOf(if (landscape) "Landscape" else "Portrait", "${sz.first}x${sz.second}", "${sz.third} DPI",
                if (hz > 0) "$hz Hz" else "Auto refresh")) {
                val p = Ui.pill(this, label, Ui.MUTED, Ui.SURFACE2, 11f)
                p.isSingleLine = true
                p.setPadding(dp(8), dp(3), dp(8), dp(3))
                val lp = LinearLayout.LayoutParams(-2, -2)
                if (tags.childCount > 0) lp.leftMargin = dp(5)
                tags.addView(p, lp)
            }
            Ui.add(body, tags, top = 12)
            Ui.add(body, Ui.button(this, "Launch", Ui.Kind.FILLED) { dlg.dismiss(); go() }, top = 16)
            Ui.add(body, Ui.button(this, "Cancel", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun askSensitive(pkg: String, why: String, go: () -> Unit) {
        val name = Apps.label(this, pkg)
        Ui.sheet(this) { body, dlg ->
            Ui.add(body, Ui.text(this, "Launch $name?", 22f, Ui.TEXT, bold = true), top = 0)
            Ui.add(body, Ui.text(this, "This is $why. Opening it on a hidden display can make the phone's screen, buttons or gestures " +
                "act strangely, or close PocketScreen. Only go on if you're sure.", 14f, Ui.MUTED), top = 12)
            Ui.add(body, Ui.button(this, "Launch anyway", Ui.Kind.DANGER) { dlg.dismiss(); go() }, top = 16)
            Ui.add(body, Ui.button(this, "Cancel", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    /** "3:42 AM", or "Nov 11, 3:42 AM" when it wasn't today. */
    private fun stopTime(whenMs: Long): String {
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        val clock = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(whenMs))
        return if (today.format(java.util.Date(whenMs)) == today.format(java.util.Date())) clock
        else java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(whenMs)) + ", " + clock
    }

    /** An app an auto-stop limit closed. It stays until dismissed or relaunched. */
    private fun autoStopRow(a: Vd.AutoStop): View {
        val row = listRow()
        row.setOnClickListener { relaunchStopped(a) }
        row.addView(appIcon(a.pkg), LinearLayout.LayoutParams(dp(46), dp(46)))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val name = Ui.text(this, Apps.label(this, a.pkg), 16f, Ui.TEXT, bold = true)
        name.isSingleLine = true
        name.ellipsize = TextUtils.TruncateAt.END
        col.addView(name)
        col.addView(pkgText(a.pkg))
        col.addView(Ui.text(this, "Auto-stopped · ${a.kind}", 13f, Ui.WARN))
        if (a.detail.isNotBlank()) col.addView(Ui.text(this, a.detail, 12f, Ui.MUTED))
        col.addView(Ui.text(this, "Ran for ${Vd.fmtMinutes(a.ranMin)} · Stopped at ${stopTime(a.whenMs)}", 12f, Ui.MUTED))
        val btn = Ui.text(this, "Relaunch", 13f, Ui.ON_ACCENT_CONT, bold = true)
        btn.setPadding(dp(14), dp(7), dp(14), dp(7))
        btn.background = Ui.shape(Ui.ACCENT_CONT, Ui.dpf(this, 18f))
        btn.setOnClickListener { relaunchStopped(a) }
        Ui.add(col, btn, top = 8, w = ViewGroup.LayoutParams.WRAP_CONTENT)
        val cp = LinearLayout.LayoutParams(0, -2, 1f)
        cp.leftMargin = dp(14)
        row.addView(col, cp)
        val more = IconView(this, IconView.MORE)
        more.tint = Ui.MUTED
        more.setOnClickListener {
            Ui.menu(this, more, listOf(
                Ui.MenuItem("Relaunch") { relaunchStopped(a) },
                Ui.MenuItem("Dismiss") { Vd.clearAutoStop(this, a.pkg); lastStops = Vd.autoStops(this); rerender() }
            ))
        }
        row.addView(more)
        return row
    }

    private fun crashRow(c: Vd.Crash): View {
        val row = listRow()
        row.setOnClickListener { relaunch(c) }
        row.addView(appIcon(c.pkg), LinearLayout.LayoutParams(dp(46), dp(46)))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val name = Ui.text(this, Apps.label(this, c.pkg), 16f, Ui.TEXT, bold = true)
        name.isSingleLine = true
        name.ellipsize = TextUtils.TruncateAt.END
        col.addView(name)
        col.addView(pkgText(c.pkg))
        val mins = ((System.currentTimeMillis() - c.whenMs) / 60000L).coerceAtLeast(0)
        col.addView(Ui.text(this, "Closed unexpectedly · " + (if (mins < 1) "Just now" else "${Vd.fmtMinutes(mins)} ago"), 13f, Ui.BAD))
        if (c.reason.isNotBlank()) col.addView(Ui.text(this, "Reason: ${c.reason}", 12f, Ui.MUTED))
        val btn = Ui.text(this, "Relaunch", 13f, Ui.ON_ACCENT_CONT, bold = true)
        btn.setPadding(dp(14), dp(7), dp(14), dp(7))
        btn.background = Ui.shape(Ui.ACCENT_CONT, Ui.dpf(this, 18f))
        btn.setOnClickListener { relaunch(c) }
        Ui.add(col, btn, top = 8, w = ViewGroup.LayoutParams.WRAP_CONTENT)
        val cp = LinearLayout.LayoutParams(0, -2, 1f)
        cp.leftMargin = dp(14)
        row.addView(col, cp)
        val more = IconView(this, IconView.MORE)
        more.tint = Ui.MUTED
        more.setOnClickListener {
            Ui.menu(this, more, listOf(
                Ui.MenuItem("Relaunch") { relaunch(c) },
                Ui.MenuItem("Dismiss") { Vd.clearCrash(this, c.pkg); lastCrashes = Vd.crashes(this); rerender() }
            ))
        }
        row.addView(more)
        return row
    }

    private fun renderTasks(allRows: List<Row>, allDisp: List<Vd.Disp>, stats: Map<String, Vd.Stat>, crashes: List<Vd.Crash>, stops: List<Vd.AutoStop>) {
        val now = System.currentTimeMillis()
        hidingPkgs.entries.removeAll { now - it.value > 5000L }
        hidingDisplays.entries.removeAll { now - it.value > 5000L }
        val list = allRows.filter { it.pkg !in hidingPkgs && it.display.id !in hidingDisplays }
        val disp = allDisp.filter { it.id !in hidingDisplays }
        tasksBox.removeAllViews()
        statPills.clear()
        val showStats = AppSettings.showStats(this)
        runningCount.text = list.map { it.pkg }.distinct().size.toString()
        val empty = disp.filter { d -> allRows.none { it.display.id == d.id } }
        if (list.isEmpty() && empty.isEmpty() && crashes.isEmpty() && stops.isEmpty()) {
            tasksBox.addView(emptyNote("Nothing is running. A hidden display is created when you launch an app."))
            return
        }
        // The display's settings as grey pills, like the Quick launch rows, plus which display it is.
        fun detailLines(d: Vd.Disp, col: LinearLayout) {
            Ui.add(col, pillRow(if (d.landscape) "Landscape" else "Portrait", "${d.w}×${d.h}"), top = 6)
            Ui.add(col, pillRow(*listOfNotNull(if (d.dpi > 0) "${d.dpi} DPI" else null, hzText(d.fps)).toTypedArray()), top = 4)
            Ui.add(col, pillRow("Display #${d.id}"), top = 4)
        }

        val rows = ArrayList<View>()
        for (c in crashes) if (list.none { it.pkg == c.pkg }) rows.add(crashRow(c))
        for (a in stops) if (list.none { it.pkg == a.pkg }) rows.add(autoStopRow(a))
        for (r in list) {
            val outer = LinearLayout(this)
            outer.orientation = LinearLayout.VERTICAL
            outer.isClickable = true
            outer.setOnClickListener { openViewer(r.display.id) }
            val row = listRow()
            row.addView(appIcon(r.pkg), LinearLayout.LayoutParams(dp(46), dp(46)))

            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val name = Ui.text(this, Apps.label(this, r.pkg), 16f, Ui.TEXT, bold = true)
            name.isSingleLine = true
            name.ellipsize = TextUtils.TruncateAt.END
            val nameRow = LinearLayout(this)
            nameRow.orientation = LinearLayout.HORIZONTAL
            nameRow.gravity = Gravity.CENTER_VERTICAL
            val liveLp = LinearLayout.LayoutParams(dp(8), dp(8))
            liveLp.rightMargin = dp(8)
            nameRow.addView(Ui.dot(this, Ui.OK, 8), liveLp)
            nameRow.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(nameRow)
            col.addView(pkgText(r.pkg))
            detailLines(r.display, col)
            val muted = Vd.isMuted(this, r.pkg)
            val pills = LinearLayout(this)
            pills.orientation = LinearLayout.HORIZONTAL
            fun addPill(label: String, fg: Int, bg: Int): TextView {
                val p = Ui.pill(this, label, fg, bg, 11f)
                p.isSingleLine = true
                p.setPadding(dp(8), dp(3), dp(8), dp(3))
                val lp = LinearLayout.LayoutParams(-2, -2)
                if (pills.childCount > 0) lp.leftMargin = dp(5)
                pills.addView(p, lp)
                return p
            }
            Vd.sessionText(this, r.pkg)?.let { addPill("Running $it", Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) }
            Vd.remainingText(this, r.pkg)?.let { addPill(it, Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) }
            if (AppSettings.freezeWhenOff(this, r.pkg)) addPill("Pauses when screen is off", Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT)
            val showFps = AppSettings.showFps(this, r.pkg)
            if (showStats || showFps) {
                // The pills are there from the start (with a dash) and are filled in place every second.
                val mem = if (showStats) addPill(memText(stats[r.pkg]), Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) else null
                val cpu = if (showStats) addPill(cpuText(stats[r.pkg]), Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) else null
                val fps = if (showFps) addPill(Vd.fpsText(stats[r.pkg]), Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) else null
                statPills.add(StatPill(r.pkg, mem, cpu, fps))
            }
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)

            val shared = list.count { it.display.id == r.display.id } > 1
            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("App Settings") { showAppSettings(r.pkg, r.display.landscape) },
                    Ui.MenuItem("Stop App", danger = true) { if (AppSettings.confirmStop(this@MainActivity)) confirmStopApp(r.pkg) else stopAppNow(r.pkg) }
                ) + (if (shared) listOf(Ui.MenuItem("Move to its own display") { moveToOwnDisplay(r) }) else emptyList()))
            }
            val muteBtn = IconView(this, if (muted) IconView.MUTED else IconView.VOLUME, 40)
            muteBtn.background = Ui.withRipple(Ui.shape(Ui.SURFACE, Ui.dpf(this, 20f), Ui.hair(), dp(1)), Ui.dpf(this, 20f))
            muteBtn.tint = if (muted) Ui.MUTED else Ui.ACCENT
            muteBtn.contentDescription = if (muted) "Unmute sound" else "Mute sound"
            muteBtn.setOnClickListener {
                bg {
                    log("${if (muted) "Unmute" else "Mute"} ${Apps.label(applicationContext, r.pkg)}:\n" +
                        Vd.setMuted(applicationContext, r.pkg, !muted))
                    runOnUiThread { refreshTasks() }
                }
            }
            row.addView(muteBtn, LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = dp(4) })
            row.addView(more)
            outer.addView(row)
            val limits = Vd.limitsText(this, r.pkg)
            if (pills.childCount > 0 || limits != null) {
                row.setPadding(dp(16), dp(14), dp(4), dp(10))
                if (pills.childCount > 0) {
                    pills.setPadding(dp(16), 0, dp(12), if (limits != null) dp(8) else dp(14))
                    outer.addView(pills, LinearLayout.LayoutParams(-1, -2))
                }
                if (limits != null) {
                    val lt = Ui.text(this, limits, 12f, Ui.MUTED)
                    lt.setPadding(dp(16), 0, dp(12), dp(14))
                    outer.addView(lt, LinearLayout.LayoutParams(-1, -2))
                }
            }
            rows.add(outer)
        }

        // Displays with no app on them
        for (d in empty) {
            val row = listRow()
            row.setOnClickListener { openViewer(d.id) }
            row.addView(PhoneIcon(this, d.landscape, Ui.MUTED), LinearLayout.LayoutParams(dp(46), dp(46)))
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.addView(Ui.text(this, "Empty display", 16f, Ui.TEXT, bold = true))
            detailLines(d, col)
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)
            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("Open viewer") { openViewer(d.id) },
                    Ui.MenuItem("Destroy display", danger = true) {
                        hideDisplay(d.id)
                        bg { Vd.destroyDisplay(applicationContext, d.id) }
                    }
                ))
            }
            row.addView(more)
            rows.add(row)
        }
        Ui.group(tasksBox, rows)
    }

    // ---------------------------------------------------------------- launching

    private fun pickApp() {
        Ui.sheet(this, 0.8f) { body, dlg ->
            body.addView(Ui.text(this, "Launch on a hidden display", 22f, Ui.TEXT, bold = true))

            val search = EditText(this)
            search.hint = "Search by name or package"
            search.isSingleLine = true
            Ui.styleInput(this, search)
            Ui.add(body, search, top = 14)

            val shown = ArrayList<Apps.App>()
            val note = Ui.text(this, "Loading apps…", 13f, Ui.MUTED)
            note.setPadding(dp(4), dp(12), dp(4), dp(4))
            Ui.add(body, note, top = 4)

            val adapter = object : BaseAdapter() {
                override fun getCount() = shown.size
                override fun getItem(position: Int): Any = shown[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).also {
                        it.orientation = LinearLayout.HORIZONTAL
                        it.gravity = Gravity.CENTER_VERTICAL
                        it.setPadding(dp(8), dp(10), dp(8), dp(10))
                        it.addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
                        val tv = Ui.text(this@MainActivity, "", 16f, Ui.TEXT)
                        tv.isSingleLine = true
                        tv.ellipsize = TextUtils.TruncateAt.END
                        val names = LinearLayout(this@MainActivity)
                        names.orientation = LinearLayout.VERTICAL
                        names.addView(tv)
                        names.addView(pkgText(""))
                        val lp = LinearLayout.LayoutParams(0, -2, 1f)
                        lp.leftMargin = dp(14)
                        it.addView(names, lp)
                    }
                    val a = shown[position]
                    val iv = row.getChildAt(0) as ImageView
                    iv.tag = a.pkg
                    val cached = Apps.icon(this@MainActivity, a.pkg) { b -> if (iv.tag == a.pkg) iv.setImageBitmap(b) }
                    if (cached != null) iv.setImageBitmap(cached) else iv.setImageDrawable(null)
                    val names = row.getChildAt(1) as LinearLayout
                    (names.getChildAt(0) as TextView).text = a.label
                    (names.getChildAt(1) as TextView).text = a.pkg
                    return row
                }
            }
            val list = ListView(this)
            list.adapter = adapter
            list.divider = null
            list.dividerHeight = 0
            list.selector = ColorDrawable(Color.TRANSPARENT)
            list.setOnItemClickListener { _, _, pos, _ ->
                val a = shown[pos]
                dlg.dismiss()
                askOrientation(a)
            }
            Ui.add(body, list, top = 8, h = 0, weight = 1f)

            fun applyFilter() {
                val q = search.text.toString().trim().lowercase()
                val all = Apps.list
                shown.clear()
                shown.addAll(if (q.isEmpty()) all else all.filter { it.key.contains(q) || it.pkg.lowercase().contains(q) })
                adapter.notifyDataSetChanged()
                note.text = if (!Apps.ready) "Loading apps…" else "No apps found"
                note.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            }
            applyFilter()
            // Already loaded in the background in the normal case; this only waits on a slow first load.
            Apps.load(applicationContext) { if (dlg.isShowing) applyFilter() }

            search.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            })
        }
    }

    private fun askOrientation(a: Apps.App, initial: Boolean? = null) {
        var sel: Boolean = initial ?: Vd.presetOf(this, a.pkg) ?: a.landscape ?: false
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, a.label, 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "Choose the hidden display orientation", 14f, Ui.MUTED), top = 2)

            val tiles = LinearLayout(this)
            tiles.orientation = LinearLayout.HORIZONTAL
            Ui.add(body, tiles, top = 16)

            var onSelChanged: () -> Unit = {}
            fun drawTiles() {
                tiles.removeAllViews()
                fun tile(label: String, landscape: Boolean) {
                    val picked = sel == landscape
                    val t = LinearLayout(this)
                    t.orientation = LinearLayout.VERTICAL
                    t.gravity = Gravity.CENTER_HORIZONTAL
                    t.setPadding(dp(8), dp(16), dp(8), dp(16))
                    t.background = Ui.withRipple(
                        Ui.shape(
                            if (picked) Ui.ACCENT_CONT else Ui.SURFACE2,
                            Ui.dpf(this, 20f),
                            if (picked) Ui.ACCENT else Ui.hair(),
                            if (picked) dp(2) else dp(1)
                        ),
                        Ui.dpf(this, 20f)
                    )
                    t.isClickable = true
                    t.isFocusable = true
                    Ui.pressable(t)
                    t.addView(PhoneIcon(this, landscape, if (picked) Ui.ON_ACCENT_CONT else Ui.MUTED))
                    t.addView(Ui.text(this, label, 15f, if (picked) Ui.ON_ACCENT_CONT else Ui.MUTED, bold = true))
                    t.addView(Ui.text(this, if (a.landscape == landscape) "Suggested" else " ", 11f, Ui.ACCENT))
                    t.setOnClickListener {
                        sel = landscape; drawTiles(); onSelChanged()
                        if (Vd.presetOf(this, a.pkg) != null) { Vd.savePreset(this, a.pkg, sel); renderPresets() }
                    }
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (landscape) lp.leftMargin = dp(12)
                    tiles.addView(t, lp)
                }
                tile("Portrait", false)
                tile("Landscape", true)
            }
            drawTiles()

            // Size for this app only; the default from Settings is used unless one is set here.
            val sizeRow = Ui.button(this, "", Ui.Kind.TONAL) {}
            fun sizeLabel() {
                val c = Vd.appCfg(this, a.pkg)
                val p = Vd.sizeFor(this, sel, c)
                sizeRow.text = (if (c != null) "Custom size" else "Default size") + "  ·  ${p.first}x${p.second}  ·  ${p.third} DPI"
            }
            sizeRow.setOnClickListener {
                val c = Vd.appCfg(this, a.pkg) ?: Vd.sizeCfg(this)
                showSizeEditor(
                    a.label, "Size for this app only. Other apps keep the default from Settings.",
                    c, "Use default size",
                    onSave = { Vd.setAppCfg(this, a.pkg, it); sizeLabel() },
                    onReset = { Vd.setAppCfg(this, a.pkg, null); sizeLabel() }
                )
            }
            sizeLabel()
            onSelChanged = { sizeLabel() }
            Ui.add(body, sizeRow, top = 14)

            val presetBtn = Ui.button(this, "", Ui.Kind.TEXT) {}
            fun presetLabel() {
                presetBtn.text = if (Vd.presetOf(this, a.pkg) != null) "Remove from quick launch" else "Save for one-tap launch"
            }
            presetBtn.setOnClickListener {
                if (Vd.presetOf(this, a.pkg) != null) {
                    Vd.removePreset(this, a.pkg)
                } else {
                    Vd.savePreset(this, a.pkg, sel)
                    Ui.toast(this, "Saved with ${if (sel) "landscape" else "portrait"} and this size")
                }
                presetLabel(); renderPresets()
            }
            presetLabel()
            Ui.add(body, presetBtn, top = 6)

            Ui.add(body, Ui.button(this, "Confirm and launch", Ui.Kind.FILLED) {
                dlg.dismiss(); launchApp(a.pkg, sel)
            }, top = 18)
            Ui.add(body, Ui.button(this, "Cancel", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun moveToOwnDisplay(r: Row) {
        bg {
            val id = Vd.createDisplay(applicationContext, r.display.landscape, Vd.appCfg(applicationContext, r.pkg), Vd.refreshFor(applicationContext, r.pkg))
            if (id >= 0) log("Move ${r.pkg} to #$id:\n" + Vd.exec("am display move-stack ${r.taskId} $id"))
            Thread.sleep(600)
            runOnUiThread { refresh() }
        }
    }

    private fun showUnsupported() {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "Not supported on this phone", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this,
                "Android on this phone says it cannot run apps on extra displays. This is common on low-memory " +
                "\"Go\" phones. Apps would open on the main screen instead of a hidden display, so PocketScreen " +
                "doesn't launch them. No developer setting changes this.", 14f, Ui.MUTED), top = 8)
            Ui.add(body, Ui.button(this, "OK", Ui.Kind.FILLED) { dlg.dismiss() }, top = 20)
        }
    }

    private fun launchApp(pkg: String, landscape: Boolean, checked: Boolean = false) {
        // PocketScreen itself, a home screen or a core system app: ask first, then come back here.
        if (!checked) {
            bg {
                val why = if (Vd.displayOf(pkg) == null) Vd.sensitiveReason(this, pkg) else null
                runOnUiThread {
                    if (why == null) launchApp(pkg, landscape, true)
                    else askSensitive(pkg, why) { launchApp(pkg, landscape, true) }
                }
            }
            return
        }
        // A second tap while the first launch is still starting must not start another copy.
        if (!launching.add(pkg)) {
            Ui.toast(this, "${Apps.label(this, pkg)} is already launching")
            return
        }
        hidingPkgs.remove(pkg)
        bg {
            try {
                // Already running on a hidden display: say so and don't start anything.
                val runningOn = Vd.displayOf(pkg)
                if (runningOn != null) {
                    // Size and refresh rate only apply when a display is created. If those settings have
                    // changed since this one was, offer a relaunch; otherwise there is nothing to apply.
                    val changes = changedSettings(pkg, landscape, Vd.display(runningOn))
                    runOnUiThread {
                        if (changes.isEmpty()) Ui.toast(this, "${Apps.label(this, pkg)} is already running")
                        else confirmRelaunch(pkg, landscape, changes)
                    }
                    return@bg
                }
                if (!Vd.supportsSecondaryDisplays()) {
                    log("Blocked launch of $pkg: this phone reports no support for apps on secondary displays.")
                    runOnUiThread { showUnsupported() }
                    return@bg
                }
                runOnUiThread { Ui.toast(this, "Launching ${Apps.label(this, pkg)}…") }
                val id = Vd.freeDisplay(applicationContext, landscape, Vd.appCfg(applicationContext, pkg), Vd.refreshFor(applicationContext, pkg))
                if (id >= 0) {
                    log("Launch $pkg on #$id:\n" + Vd.launch(applicationContext, pkg, id))
                    // Refresh once so the app shows up as soon as it exists, then wait (up to ~3 s) for it
                    // to be on the display. That is the moment the notification gets its count.
                    Thread.sleep(600)
                    runOnUiThread { refresh() }
                    var up = false
                    for (i in 0 until 9) {
                        Thread.sleep(300)
                        if (Vd.tasks(id).any { it.second == pkg }) { up = true; break }
                    }
                    Vd.startHost(applicationContext, if (up) pkg else null)
                    if (up) Vd.changed()
                    // Some phones accept the launch but open the app on the main screen instead.
                    if (!up) {
                        log(Vd.diagnose(pkg, id))
                        runOnUiThread {
                            Ui.toast(this, "This phone didn't open ${Apps.label(this, pkg)} on the hidden display. " +
                                "It may not support apps on secondary displays. Turn on Debug log and share it.", long = true)
                        }
                    }
                    // Once the process exists, set its sound state again.
                    Vd.syncAudio(applicationContext, pkg)
                    runOnUiThread { refresh() }
                }
            } finally {
                launching.remove(pkg)
            }
        }
    }

    // ---------------------------------------------------------------- display size

    private fun showDisplaySettings() {
        showSizeEditor(
            "Display size",
            "Default for new displays. Existing displays keep their size. An app can use its own size instead.",
            Vd.sizeCfg(this), "Reset to default",
            onSave = { c ->
                Vd.saveSizeCfg(this, c)
                val p = Vd.sizeFor(this, false)
                Ui.toast(this, "New displays: ${p.first}x${p.second}")
            },
            onReset = { Vd.saveSizeCfg(this, Vd.SizeCfg(true, Vd.DEF_WIDTH, 1600, Vd.DEF_DPI)) }
        )
    }

    private fun showSizeEditor(
        title: String, subtitle: String, cfg: Vd.SizeCfg, resetLabel: String,
        onSave: (Vd.SizeCfg) -> Unit, onReset: () -> Unit
    ) {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, subtitle, 14f, Ui.MUTED), top = 2)

            var match = cfg.matchRatio

            fun field(hint: String, value: Int, max: Int): EditText {
                val e = EditText(this)
                // Block typing anything the display can't use: too many digits or above the maximum.
                e.filters = arrayOf(InputFilter { src, st, en, dest, ds, de ->
                    val next = dest.toString().substring(0, ds) + src.subSequence(st, en) + dest.toString().substring(de)
                    if (next.isEmpty()) null
                    else if (next.length > max.toString().length || (next.toIntOrNull() ?: Int.MAX_VALUE) > max) "" else null
                })
                e.hint = hint
                e.inputType = InputType.TYPE_CLASS_NUMBER
                e.isSingleLine = true
                Ui.styleInput(this, e)
                e.setText(value.toString())
                return e
            }
            fun labeled(parent: LinearLayout, label: String, e: EditText, top: Int) {
                Ui.add(parent, Ui.text(this, label, 12f, Ui.MUTED), top = top)
                Ui.add(parent, e, top = 4)
            }

            // mode toggle
            val modeRow = LinearLayout(this)
            modeRow.orientation = LinearLayout.HORIZONTAL
            Ui.add(body, modeRow, top = 14)

            val wField = field("Width", cfg.width, 2160)
            val hField = field("Height", cfg.customH, 3840)
            val dpiField = field("DPI", cfg.dpi, 640)
            val preview = Ui.text(this, "", 13f, Ui.ACCENT)

            val fields = LinearLayout(this)
            fields.orientation = LinearLayout.VERTICAL
            Ui.add(body, fields, top = 4)
            labeled(fields, "Width (px, 240–2160)", wField, 12)
            val wPresets = LinearLayout(this)
            wPresets.orientation = LinearLayout.VERTICAL
            Ui.add(fields, wPresets)
            val hBox = LinearLayout(this)
            hBox.orientation = LinearLayout.VERTICAL
            labeled(hBox, "Height (px, 240–3840)", hField, 12)
            Ui.add(fields, hBox)

            // presets: highlighted when the field matches
            val chipRefs = ArrayList<Triple<TextView, EditText, Int>>()
            fun presetRow(values: IntArray, target: EditText, into: LinearLayout) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                for ((i, pv) in values.withIndex()) {
                    val b = Ui.button(this, "$pv", Ui.Kind.TONAL) { target.setText(pv.toString()) }
                    chipRefs.add(Triple(b, target, pv))
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (i > 0) lp.leftMargin = dp(8)
                    row.addView(b, lp)
                }
                Ui.add(into, row, top = 8)
            }
            presetRow(intArrayOf(540, 720, 1080), wField, wPresets)
            Ui.add(fields, Ui.text(this, "Density (DPI, 120–640). Lower = smaller apps", 12f, Ui.MUTED), top = 12)
            Ui.add(fields, dpiField, top = 4)
            presetRow(intArrayOf(240, 320, 420), dpiField, fields)
            Ui.add(body, preview, top = 12)

            fun current(): Vd.SizeCfg = Vd.SizeCfg(
                match,
                wField.text.toString().toIntOrNull() ?: Vd.DEF_WIDTH,
                hField.text.toString().toIntOrNull() ?: 1600,
                dpiField.text.toString().toIntOrNull() ?: Vd.DEF_DPI
            )
            fun valid(): String? {
                val w = wField.text.toString().toIntOrNull()
                val h = hField.text.toString().toIntOrNull()
                val d = dpiField.text.toString().toIntOrNull()
                if (w == null || w < 240 || w > 2160) return "Width must be 240–2160"
                if (!match && (h == null || h < 240 || h > 3840)) return "Height must be 240–3840"
                if (d == null || d < 120 || d > 640) return "DPI must be 120–640"
                return null
            }
            fun updatePreview() {
                for ((b, f, v) in chipRefs) {
                    val on = f.text.toString() == v.toString()
                    b.setTextColor(if (on) Ui.ON_ACCENT_CONT else Ui.TEXT)
                    b.background = Ui.withRipple(
                        Ui.shape(if (on) Ui.ACCENT_CONT else Ui.SURFACE2, Ui.dpf(this, 26f), if (on) Ui.ACCENT else Ui.hair(), dp(1)),
                        Ui.dpf(this, 26f)
                    )
                }
                val err = valid()
                if (err != null) { preview.setTextColor(Ui.BAD); preview.text = err; return }
                preview.setTextColor(Ui.ACCENT)
                val c = current()
                val p = Vd.sizeFor(this, false, c)
                val l = Vd.sizeFor(this, true, c)
                preview.text = "Portrait ${p.first}x${p.second}   ·   Landscape ${l.first}x${l.second}   ·   ${p.third} DPI"
            }

            fun styleModes() {
                modeRow.removeAllViews()
                fun mode(label: String, isMatch: Boolean, first: Boolean) {
                    val b = Ui.button(this, label, if (match == isMatch) Ui.Kind.FILLED else Ui.Kind.TONAL) {
                        match = isMatch
                        styleModes()
                    }
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (!first) lp.leftMargin = dp(8)
                    modeRow.addView(b, lp)
                }
                mode("Match screen ratio", true, true)
                mode("Custom size", false, false)
                hBox.visibility = if (match) View.GONE else View.VISIBLE
                updatePreview()
            }
            val watcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = updatePreview()
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            }
            wField.addTextChangedListener(watcher)
            hField.addTextChangedListener(watcher)
            dpiField.addTextChangedListener(watcher)
            styleModes()

            Ui.add(body, Ui.button(this, "Save", Ui.Kind.FILLED) {
                val err = valid()
                if (err != null) { Ui.toast(this, err); return@button }
                onSave(current())
                dlg.dismiss()
            }, top = 14)
            Ui.add(body, Ui.button(this, resetLabel, Ui.Kind.TEXT) {
                onReset()
                dlg.dismiss()
            }, top = 0)
        }
    }

    // ---------------------------------------------------------------- menus

    private fun showMainMenu() {
        val items = ArrayList<Ui.MenuItem>()
        items.add(Ui.MenuItem("Refresh") { refresh() })
        if (Vd.service != null && Vd.displays.isNotEmpty()) {
            items.add(Ui.MenuItem("Stop All", danger = true) { confirmStopAll() })
        }
        items.add(Ui.MenuItem("PocketScreen $versionName"))
        Ui.menu(this, moreBtn, items)
    }

    /** Title + subtitle on the left, [trailing] view (switch, value, chevron) on the right. */
    private fun settingRowBase(title: String, sub: String?, trailing: View?): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(70)
        row.setPadding(dp(20), dp(12), dp(16), dp(12))
        row.isClickable = true
        row.isFocusable = true
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.addView(Ui.text(this, title, 16f, Ui.TEXT, bold = true))
        if (sub != null) col.addView(Ui.text(this, sub, 13f, Ui.MUTED))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) {
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.leftMargin = dp(12)
            row.addView(trailing, lp)
        }
        return row
    }

    private fun settingsRow(title: String, sub: String, onClick: () -> Unit): View {
        val chev = IconView(this, IconView.CHEVRON, 24, false)
        chev.tint = Ui.MUTED
        val row = settingRowBase(title, sub, chev)
        row.setOnClickListener { onClick() }
        return row
    }

    private fun settingsToggle(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = SwitchView(this)
        sw.set(checked, animate = false)
        val row = settingRowBase(title, sub, sw)
        row.setOnClickListener {
            val on = !sw.isOn
            sw.set(on)
            onChange(on)
        }
        return row
    }

    private enum class Limit { BATTERY, MINUTES, TEMP, CLOCK }

    private fun limitLabel(kind: Limit, v: Int, defaultValue: Int?): String = when {
        v < 0 -> "Default (${limitLabel(kind, defaultValue ?: 0, null)})"
        v == 0 -> "Off"
        kind == Limit.BATTERY -> "$v%"
        kind == Limit.TEMP -> "$v°C"
        kind == Limit.CLOCK -> Vd.clockText(this, v - 1)
        v < 60 -> "$v min"
        v == 60 -> "1 hour"
        v % 60 == 0 -> "${v / 60} hours"
        else -> "${v / 60}h ${v % 60}m"
    }

    /** One choice in a list: label and a check mark when selected. */
    private fun optionRow(label: String, selected: Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(56)
        row.setPadding(dp(20), dp(8), dp(16), dp(8))
        row.isClickable = true
        row.isFocusable = true
        row.addView(Ui.text(this, label, 16f, if (selected) Ui.ACCENT else Ui.TEXT, bold = selected), LinearLayout.LayoutParams(0, -2, 1f))
        if (selected) {
            val ck = IconView(this, IconView.CHECK, 24, false)
            ck.tint = Ui.ACCENT
            row.addView(ck, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
        row.setOnClickListener { onClick() }
        return row
    }

    /**
     * A row that shows a battery % or minutes limit. Tapping opens a list of choices plus a box for a
     * custom number. [defaultValue] non-null means this is a per-app row that can fall back to a default.
     */
    private fun settingsLimit(
        title: String, kind: Limit,
        current: Int, defaultValue: Int?, onChange: (Int) -> Unit
    ): View {
        var value = current
        val pill = Ui.pill(this, "", Ui.TEXT, Ui.SURFACE2, 13f)
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        fun style() {
            val on = value > 0 || (value < 0 && (defaultValue ?: 0) > 0)
            pill.text = limitLabel(kind, value, defaultValue)
            pill.setTextColor(if (on) Ui.ON_ACCENT_CONT else Ui.MUTED)
            pill.background = Ui.shape(if (on) Ui.ACCENT_CONT else Ui.SURFACE2, Ui.dpf(this, 16f))
        }
        style()
        val row = settingRowBase(title, null, pill)
        row.setOnClickListener {
            Ui.sheet(this, 0.85f) { body, dlg ->
                body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
                val scroll = ScrollView(this)
                scroll.isVerticalScrollBarEnabled = false
                val col = LinearLayout(this)
                col.orientation = LinearLayout.VERTICAL
                scroll.addView(col)
                Ui.add(body, scroll, top = 4, h = 0, weight = 1f)

                fun pick(v: Int) { value = v; style(); onChange(v); dlg.dismiss() }
                val choices = when (kind) {
                    Limit.BATTERY -> listOf(10, 15, 20, 30, 50)
                    Limit.TEMP -> listOf(40, 42, 45, 48, 50)
                    Limit.MINUTES -> listOf(15, 30, 60, 120, 240)
                    Limit.CLOCK -> listOf(6, 7, 8, 9, 10).map { it * 60 + 1 }
                }
                val opts = ArrayList<Pair<String, Int>>()
                if (defaultValue != null) opts.add(limitLabel(kind, -1, defaultValue) to -1)
                // When the default is already Off, a separate "Off" would just repeat it.
                if (defaultValue == null || defaultValue != 0) opts.add("Off" to 0)
                for (c in choices) opts.add(limitLabel(kind, c, null) to c)
                // An explicit Off with a default of Off means the same as "Default (Off)".
                val cur = if (defaultValue == 0 && value == 0) -1 else value
                Ui.group(col, opts.map { (label, v) -> optionRow(label, cur == v) { pick(v) } }, top = 14)

                Ui.add(col, Ui.text(this, when (kind) { Limit.BATTERY -> "Custom battery level (%, 1–99)"; Limit.TEMP -> "Custom temperature (°C, 30–60)"; Limit.MINUTES -> "Custom time (minutes, 1–1440)"; Limit.CLOCK -> "Next time the clock reaches it, once" }, 13f, Ui.MUTED), top = 22)
                if (kind == Limit.CLOCK) {
                    Ui.add(col, Ui.button(this, "Pick a time", Ui.Kind.FILLED) {
                        val base = if (value > 0) value - 1 else 7 * 60
                        android.app.TimePickerDialog(this, { _, h, m -> pick(h * 60 + m + 1) },
                            base / 60, base % 60, android.text.format.DateFormat.is24HourFormat(this)).show()
                    }, top = 12)
                    return@sheet
                }
                val min = if (kind == Limit.TEMP) 30 else 1
                val max = when (kind) { Limit.BATTERY -> 99; Limit.TEMP -> 60; Limit.MINUTES -> 1440; Limit.CLOCK -> 1440 }
                val e = EditText(this)
                e.filters = arrayOf(InputFilter { src, st, en, dest, ds, de ->
                    val next = dest.toString().substring(0, ds) + src.subSequence(st, en) + dest.toString().substring(de)
                    if (next.isEmpty()) null
                    else if (next.length > max.toString().length || (next.toIntOrNull() ?: Int.MAX_VALUE) > max) "" else null
                })
                e.hint = when (kind) { Limit.BATTERY -> "e.g. 25"; Limit.TEMP -> "e.g. 43"; Limit.MINUTES -> "e.g. 90"; Limit.CLOCK -> "" }
                e.inputType = InputType.TYPE_CLASS_NUMBER
                e.isSingleLine = true
                Ui.styleInput(this, e)
                if (value > 0 && value !in choices) e.setText(value.toString())
                Ui.add(col, e, top = 6)
                Ui.add(col, Ui.button(this, "Set custom value", Ui.Kind.FILLED) {
                    val v = e.text.toString().toIntOrNull()
                    if (v == null || v < min || v > max) {
                        Ui.toast(this, "Enter $min–$max")
                    } else pick(v)
                }, top = 12)
            }
        }
        return row
    }

    /** 0 means Auto (the phone's own rate). */
    private fun hzText(hz: Int): String = if (hz > 0) "$hz Hz" else "Auto"

    private fun hzLabel(v: Int, defaultValue: Int?): String = when {
        v < 0 -> "Default (${hzLabel(defaultValue ?: 0, null)})"
        v == 0 -> "Auto"
        else -> "$v Hz"
    }

    /**
     * A row for the display refresh rate: Auto (the phone's own rate), presets, or a custom number up
     * to 144. [defaultValue] non-null means a per-app row that can fall back to the Settings value.
     */
    private fun settingsRefresh(current: Int, defaultValue: Int?, onChange: (Int) -> Unit): View {
        val title = "Refresh rate"
        var value = current
        val pill = Ui.text(this, "", 13f, Ui.TEXT, bold = true)
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        fun style() {
            val shown = if (value < 0) (defaultValue ?: 0) else value
            pill.text = if (value < 0) hzLabel(shown, null) else hzLabel(value, null)
            pill.setTextColor(if (shown > 0) Ui.ON_ACCENT_CONT else Ui.MUTED)
            pill.background = Ui.shape(if (shown > 0) Ui.ACCENT_CONT else Ui.SURFACE2, Ui.dpf(this, 16f))
        }
        style()
        val row = settingRowBase(title, null, pill)
        row.setOnClickListener {
            Ui.sheet(this, 0.85f) { body, dlg ->
                body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
                Ui.add(body, Ui.text(this, "Applies the next time the app is launched. Android rounds it to a rate your screen can show, so it can't go above the phone's own maximum.", 13f, Ui.MUTED), top = 2)
                val scroll = ScrollView(this)
                scroll.isVerticalScrollBarEnabled = false
                val col = LinearLayout(this)
                col.orientation = LinearLayout.VERTICAL
                scroll.addView(col)
                Ui.add(body, scroll, top = 4, h = 0, weight = 1f)

                fun pick(v: Int) { value = v; style(); onChange(v); dlg.dismiss() }
                val presets = listOf(30, 60, 90, 120, 144)
                val opts = ArrayList<Pair<String, Int>>()
                if (defaultValue != null) opts.add(hzLabel(-1, defaultValue) to -1)
                // With a default of Auto, a separate "Auto" would just repeat it.
                if (defaultValue == null || defaultValue != 0) opts.add("Auto" to 0)
                for (c in presets) opts.add("$c Hz" to c)
                val cur = if (defaultValue == 0 && value == 0) -1 else value
                Ui.group(col, opts.map { (label, v) -> optionRow(label, cur == v) { pick(v) } }, top = 14)

                Ui.add(col, Ui.text(this, "Custom rate (Hz, 1–${AppSettings.MAX_HZ})", 13f, Ui.MUTED), top = 22)
                val e = EditText(this)
                e.filters = arrayOf(InputFilter { src, st, en, dest, ds, de ->
                    val next = dest.toString().substring(0, ds) + src.subSequence(st, en) + dest.toString().substring(de)
                    if (next.isEmpty()) null
                    else if (next.length > 3 || (next.toIntOrNull() ?: Int.MAX_VALUE) > AppSettings.MAX_HZ) "" else null
                })
                e.hint = "e.g. 75"
                e.inputType = InputType.TYPE_CLASS_NUMBER
                e.isSingleLine = true
                Ui.styleInput(this, e)
                if (value > 0 && value !in presets) e.setText(value.toString())
                Ui.add(col, e, top = 6)
                Ui.add(col, Ui.button(this, "Set custom value", Ui.Kind.FILLED) {
                    val v = e.text.toString().toIntOrNull()
                    if (v == null || v < 1 || v > AppSettings.MAX_HZ) {
                        Ui.toast(this, "Enter 1–${AppSettings.MAX_HZ}")
                    } else pick(v)
                }, top = 12)
            }
        }
        return row
    }

    private fun opLabel(v: Int) = if (v == 0) "Invisible" else "$v%"

    /**
     * A row that opens a slider sheet. The slider snaps between [stops]; [label] turns a value into text;
     * [preview] optionally builds a picture above the slider and returns it with a function that updates it as
     * the slider moves. The value is saved on every move.
     */
    private fun settingsSlider(
        title: String, note: String, stops: List<Int>, current: Int, label: (Int) -> String,
        preview: (() -> Pair<View, (Int) -> Unit>)? = null, save: (Int) -> Unit
    ): View {
        var value = current
        val pill = Ui.text(this, label(value), 13f, Ui.TEXT, bold = true)
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        pill.setTextColor(Ui.MUTED)
        pill.background = Ui.shape(Ui.SURFACE2, Ui.dpf(this, 16f))
        val row = settingRowBase(title, null, pill)
        row.setOnClickListener {
            Ui.sheet(this, 0f) { body, dlg ->
                body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
                Ui.add(body, Ui.text(this, note, 13f, Ui.MUTED), top = 2)
                var update: ((Int) -> Unit)? = null
                if (preview != null) {
                    val (pv, up) = preview()
                    update = up
                    up(value)
                    Ui.add(body, pv, top = 16, h = dp(84))
                }
                val shown = Ui.text(this, label(value), 15f, Ui.TEXT, bold = true)
                shown.gravity = Gravity.CENTER
                Ui.add(body, shown, top = 12)
                val bar = SeekBar(this)
                bar.max = stops.size - 1
                bar.progress = stops.indices.minByOrNull { Math.abs(stops[it] - value) } ?: 0
                bar.progressTintList = ColorStateList.valueOf(Ui.ACCENT)
                bar.thumbTintList = ColorStateList.valueOf(Ui.ACCENT)
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                        value = stops[p]
                        shown.text = label(value)
                        update?.invoke(value)
                        pill.text = label(value)
                        save(value)
                    }
                    override fun onStartTrackingTouch(b: SeekBar) {}
                    override fun onStopTrackingTouch(b: SeekBar) {}
                })
                Ui.add(body, bar, top = 8)
                Ui.add(body, Ui.button(this, "Done", Ui.Kind.FILLED) { dlg.dismiss() }, top = 16)
            }
        }
        return row
    }

    /** A panel showing a sample floating button, for the slider sheets. */
    private fun floatPreviewPanel(btn: View): FrameLayout {
        val pv = FrameLayout(this)
        pv.background = Ui.shape(Ui.SURFACE2, Ui.dpf(this, 16f))
        pv.addView(btn)
        return pv
    }

    private fun styleExitPreview(b: View, pct: Int) {
        val px = dp(Math.round(44f * pct / 100f))
        b.layoutParams = FrameLayout.LayoutParams(px, px, Gravity.CENTER)
        b.background = Ui.shape(Color.argb(170, 20, 24, 30), px / 2f, Color.argb(90, 255, 255, 255), 1)
    }

    private fun exitPreviewButton(): IconView {
        val b = IconView(this, IconView.EXIT_FULLSCREEN, 44, interactive = false)
        b.tint = Color.WHITE
        styleExitPreview(b, AppSettings.floatScale(this))
        return b
    }

    /** The rows of the "Floating buttons" section. */
    private fun floatingRows(): List<View> {
        val pcts = (0..100 step 5).toList()
        val rows = ArrayList<View>()
        rows.add(settingsSlider(
            "Button size", "Size of the the floating buttons: exit full screen and the macro button. Applies the next time you open the viewer.",
            (70..150 step 10).toList(), AppSettings.floatScale(this), { "$it%" },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> styleExitPreview(b, v) } }
        ) { AppSettings.setFloatScale(this, it) })
        rows.add(settingsSlider(
            "Exit button opacity", "How visible the exit full screen button is. Even when invisible it stays where you left it, and tapping that spot leaves full screen. Applies the next time you open the viewer.",
            pcts, AppSettings.exitOpacity(this), { opLabel(it) },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> b.alpha = v / 100f } }
        ) { AppSettings.setExitOpacity(this, it) })
        rows.add(settingsSlider(
            "Exit button fades when idle", "The exit full screen button fades after it hasn't been touched for this long. Tapping it still leaves full screen.",
            listOf(0, 3, 5, 10, 20), AppSettings.exitFadeSecs(this), { if (it == 0) "Off" else "After $it s" }
        ) { AppSettings.setExitFadeSecs(this, it) })
        rows.add(settingsSlider(
            "Exit button when faded", "How visible the exit full screen button is once it has faded. Used only when it fades when idle.",
            pcts, AppSettings.exitFadedOpacity(this), { opLabel(it) },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> b.alpha = v / 100f } }
        ) { AppSettings.setExitFadedOpacity(this, it) })
        rows.add(settingsSlider(
            "Macro button opacity", "How visible the macro button is. Even when invisible it stays where you left it, and tapping that spot opens the macro panel. Applies the next time you open the viewer.",
            pcts, AppSettings.macroOpacity(this), { opLabel(it) },
            preview = {
                val b = IconButton(this, GlyphView.LIST, 44, 22, "Macro")
                b.layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
                b.background = Ui.shape(Color.argb(190, 20, 24, 30), Ui.dpf(this, 14f), Color.argb(90, 255, 255, 255), 1)
                floatPreviewPanel(b) to { v: Int -> b.alpha = v / 100f }
            }
        ) { AppSettings.setMacroOpacity(this, it) })
        return rows
    }

    /**
     * A per-app switch that normally follows Settings. [current] is -1 (follow Settings), 0 or 1.
     * The list offers only two choices: follow Settings (shown with its value) or the opposite.
     */
    private fun settingsTri(title: String, sub: String, current: Int, defaultOn: Boolean, onChange: (Int) -> Unit): View {
        val opposite = if (defaultOn) 0 else 1
        // An explicit choice equal to the default is the same thing as following it.
        var value = if (current == opposite) opposite else -1
        fun label(v: Int) = if (v < 0) "Same as Settings (${if (defaultOn) "On" else "Off"})" else if (v == 1) "On" else "Off"
        val pill = Ui.text(this, "", 13f, Ui.TEXT, bold = true)
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        fun style() {
            val on = (if (value < 0) defaultOn else value == 1)
            pill.text = if (value < 0) (if (defaultOn) "On" else "Off") else label(value)
            pill.setTextColor(if (on) Ui.ON_ACCENT_CONT else Ui.MUTED)
            pill.background = Ui.shape(if (on) Ui.ACCENT_CONT else Ui.SURFACE2, Ui.dpf(this, 16f))
        }
        style()
        val row = settingRowBase(title, sub, pill)
        row.setOnClickListener {
            Ui.sheet(this) { body, dlg ->
                body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
                Ui.add(body, Ui.text(this, sub, 14f, Ui.MUTED), top = 2)
                fun pick(v: Int) { value = v; style(); onChange(v); dlg.dismiss() }
                Ui.group(body, listOf(-1, opposite).map { v -> optionRow(label(v), value == v) { pick(v) } }, top = 16)
            }
        }
        return row
    }

    /** Everything that is set per app, in one place. Reached from the app's ⋮ menu. */
    private fun showAppSettings(pkg: String, landscape: Boolean) {
        Ui.sheet(this, 0.85f) { body, dlg ->
            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            head.addView(appIcon(pkg), LinearLayout.LayoutParams(dp(52), dp(52)))
            val titles = LinearLayout(this)
            titles.orientation = LinearLayout.VERTICAL
            titles.addView(Ui.text(this, Apps.label(this, pkg), 22f, Ui.TEXT, bold = true).also {
                it.isSingleLine = true
                it.ellipsize = TextUtils.TruncateAt.END
            })
            titles.addView(pkgText(pkg))
            val tlp = LinearLayout.LayoutParams(0, -2, 1f)
            tlp.leftMargin = dp(14)
            head.addView(titles, tlp)
            body.addView(head, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(6) })
            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = false
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            scroll.addView(col)
            Ui.add(body, scroll, top = 4, h = 0, weight = 1f)

            fun section(title: String, rows: List<View>, note: String? = null) {
                Ui.add(col, Ui.sectionLabel(this, title), top = 22)
                val box = LinearLayout(this)
                box.orientation = LinearLayout.VERTICAL
                Ui.add(col, box, top = 8)
                Ui.group(box, rows)
                if (note != null) {
                    val n = Ui.text(this, note, 12f, Ui.MUTED)
                    n.setPadding(dp(8), 0, dp(8), 0)
                    Ui.add(col, n, top = 8)
                }
            }

            val sz = Vd.sizeFor(this, landscape, Vd.appCfg(this, pkg))
            val isPreset = Vd.presetOf(this, pkg) != null
            section("Display", listOf(
                settingsRow(if (isPreset) "Orientation and size" else "Display size",
                    "${if (landscape) "Landscape" else "Portrait"} · ${sz.first}x${sz.second} · ${sz.third} DPI") {
                    dlg.dismiss()
                    if (isPreset) askOrientation(Apps.App(Apps.label(this, pkg), pkg, null), landscape)
                    else showSizeEditor(
                        Apps.label(this, pkg), "Size for this app only. Applies the next time it launches.",
                        Vd.appCfg(this, pkg) ?: Vd.sizeCfg(this), "Use default size",
                        onSave = { Vd.setAppCfg(this, pkg, it) },
                        onReset = { Vd.setAppCfg(this, pkg, null) }
                    )
                },
                settingsRefresh(AppSettings.appRefreshRate(this, pkg), AppSettings.refreshRate(this)) { AppSettings.setAppRefreshRate(this, pkg, it) }
            ), "Applies the next time the app is launched.")

            section("Auto-stop", listOf(
                settingsLimit("Stop at low battery", Limit.BATTERY, AppSettings.appBattery(this, pkg), AppSettings.autoStopBattery(this)) { AppSettings.setAppBattery(this, pkg, it) },
                settingsLimit("Stop when overheating", Limit.TEMP, AppSettings.appTemp(this, pkg), AppSettings.autoStopTemp(this)) { AppSettings.setAppTemp(this, pkg, it) },
                settingsLimit("Stop after running", Limit.MINUTES, AppSettings.appMinutes(this, pkg), AppSettings.autoStopMinutes(this)) { AppSettings.setAppMinutes(this, pkg, it); refreshTasks() },
                settingsLimit("Stop at time", Limit.CLOCK, AppSettings.appAt(this, pkg), AppSettings.autoStopAt(this)) { AppSettings.setAppAt(this, pkg, it); Vd.refreshDeadlines(applicationContext); refreshTasks() }
            ))

            val freezeNote = Freezer.status(this, pkg)
            section("Power", listOf(
                settingsToggle("Pause when the screen is off",
                    "Stops the app like switching away from it while the screen is off, and brings it back when the screen is on." +
                        if (freezeNote.isEmpty()) "" else "\nLast time: $freezeNote",
                    AppSettings.freezeWhenOff(this, pkg)) {
                    AppSettings.setFreezeWhenOff(this, pkg, it)
                    if (!it) { val c = applicationContext; Thread { Freezer.forget(c, pkg) }.start() }
                }
            ))

            section("Sound", listOf(
                settingsToggle("Allow audio focus while muted",
                    "Muted apps are normally refused audio focus. Allow it if the app misbehaves; it stays silent but may pause other apps' audio.",
                    AppSettings.audioFocus(this, pkg)) {
                    AppSettings.setAudioFocus(this, pkg, it)
                    val c = applicationContext
                    // Apply now if the app is muted and running; otherwise it applies at the next launch.
                    Thread { if (Vd.isMuted(c, pkg) && Vd.liveSessionPkgs(c).contains(pkg)) Vd.setMuted(c, pkg, true) }.start()
                }
            ))

            section("Viewer", listOf(
                settingsToggle("Open in full screen", "The display fills the screen; a floating bubble opens the controls.", AppSettings.fullscreen(this, pkg)) { AppSettings.setFullscreen(this, pkg, it) },
                settingsToggle("Touch input", "Off makes the viewer view-only: touches on the display are ignored. The keyboard still works.", AppSettings.touchInput(this, pkg)) { AppSettings.setTouchInput(this, pkg, it) },
                settingsToggle("Show FPS", "Shows how many frames per second this app is drawing, on the app list and at the top of the viewer.", AppSettings.showFps(this, pkg)) {
                    AppSettings.setShowFps(this, pkg, it)
                    rerender()
                    if (it) startStats()
                },
                settingsToggle("Macro", "Shows the macro button in the viewer. Turning it off also stops this app's running macro.", AppSettings.macroEnabled(this, pkg)) { on ->
                    AppSettings.setMacroEnabled(this, pkg, on)
                    if (!on) Thread {
                        try {
                            Vd.refreshInfo()
                            Vd.displays.toList().filter { d -> Vd.tasks(d.id).any { it.second == pkg } }.forEach { Macro.stop(it.id) }
                        } catch (_: Throwable) {}
                    }.start()
                },
                settingsTri("Suppress keyboard requests", "Keyboard only opens from the keyboard icon.",
                    AppSettings.appSuppressKeyboard(this, pkg), AppSettings.suppressKeyboard(this)) { AppSettings.setAppSuppressKeyboard(this, pkg, it) },
                settingsTri("Back gesture controls the app", "Back inside the viewer goes back inside the app.",
                    AppSettings.appBackGesture(this, pkg), AppSettings.backGesture(this)) { AppSettings.setAppBackGesture(this, pkg, it) }
            ), "Take effect the next time you open the viewer.")
        }
    }

    private fun showSettings() {
        Ui.sheet(this, 0.85f) { body, dlg ->
            body.addView(Ui.text(this, "Settings", 22f, Ui.TEXT, bold = true))
            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = false
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            scroll.addView(col)
            Ui.add(body, scroll, top = 4, h = 0, weight = 1f)

            fun section(title: String, rows: List<View>, note: String? = null) {
                Ui.add(col, Ui.sectionLabel(this, title), top = 22)
                val box = LinearLayout(this)
                box.orientation = LinearLayout.VERTICAL
                Ui.add(col, box, top = 8)
                Ui.group(box, rows)
                if (note != null) {
                    val n = Ui.text(this, note, 12f, Ui.MUTED)
                    n.setPadding(dp(8), 0, dp(8), 0)
                    Ui.add(col, n, top = 8)
                }
            }

            val p = Vd.sizeFor(this, false)
            section("General", listOf(
                settingsRow("Display size", "Portrait ${p.first}x${p.second} · ${p.third} DPI") {
                    dlg.dismiss(); showDisplaySettings()
                },
                settingsRefresh(AppSettings.refreshRate(this), null) { AppSettings.setRefreshRate(this, it) },
                settingsRow("Restore sound", "Give sound back to all muted apps") {
                    bg {
                        log(Vd.restoreAllAudio(applicationContext))
                        runOnUiThread { refreshTasks() }
                    }
                    Ui.toast(this, "Sound restored")
                }
            ))
            section("Auto-stop defaults", listOf(
                settingsLimit("Stop at low battery", Limit.BATTERY, AppSettings.autoStopBattery(this), null) { AppSettings.setAutoStopBattery(this, it) },
                settingsLimit("Stop when overheating", Limit.TEMP, AppSettings.autoStopTemp(this), null) { AppSettings.setAutoStopTemp(this, it) },
                settingsLimit("Stop app after running", Limit.MINUTES, AppSettings.autoStopMinutes(this), null) { AppSettings.setAutoStopMinutes(this, it); refreshTasks() },
                settingsLimit("Stop app at time", Limit.CLOCK, AppSettings.autoStopAt(this), null) { AppSettings.setAutoStopAt(this, it); Vd.refreshDeadlines(applicationContext); refreshTasks() }
            ), "Used by apps with no setting of their own. Set one per app from its ⋮ menu. Stopping closes the app and removes its display. Low battery only applies when not charging. Overheating uses the battery temperature and applies even while charging.")
            section("Behavior", listOf(
                settingsToggle("Show memory and CPU", "On each running app. Turn off for faster refreshing.", AppSettings.showStats(this)) {
                    AppSettings.setShowStats(this, it)
                    // Shown or removed right away, not after the next refresh.
                    if (AppSettings.statsOn(this, lastRows.map { r -> r.pkg })) startStats() else { stopStats(); statsCache = emptyMap() }
                    rerender()
                },
                settingsToggle("Show taps", "Shows a small circle where you touch the viewer.", AppSettings.showTaps(this)) {
                    AppSettings.setShowTaps(this, it)
                },
                settingsToggle("Confirm before launching", "Ask first when an app is started from Quick launch or a Relaunch button.", AppSettings.confirmLaunch(this)) {
                    AppSettings.setConfirmLaunch(this, it)
                },
                settingsToggle("Confirm before stopping an app", "Ask first when you choose Stop App from an app's menu.", AppSettings.confirmStop(this)) {
                    AppSettings.setConfirmStop(this, it)
                },
                settingsToggle("Back gesture controls the app", "On: back in the viewer goes back inside the app. Off: back does nothing.", AppSettings.backGesture(this)) {
                    AppSettings.setBackGesture(this, it)
                },
                settingsToggle("Hide apps from Recents", "Apps you launch won't appear in Recents while running here. Applies to the next launch.", AppSettings.hideFromRecents(this)) {
                    AppSettings.setHideFromRecents(this, it)
                },
                settingsToggle("Suppress keyboard requests", "Keyboard only opens from the keyboard icon in the viewer.", AppSettings.suppressKeyboard(this)) {
                    AppSettings.setSuppressKeyboard(this, it)
                },
                settingsToggle("Lock rotation in viewer", "The viewer stays in the display's orientation and never rotates when you turn the phone. Applies the next time you open the viewer.", AppSettings.lockRotation(this)) {
                    AppSettings.setLockRotation(this, it)
                }
            ))
            section("Floating buttons", floatingRows(), "Drag them anywhere in the viewer. Portrait and landscape remember their own spots.")
            section("Updates", listOf(
                settingsRow("Check for updates", "You have $versionName") { checkUpdatesNow() },
                settingsToggle("Check automatically", "Looks for a new release on GitHub at most twice a day.", Updater.autoEnabled(this)) {
                    Updater.setAutoEnabled(this, it)
                }
            ))
            // Debug log: file only, off by default, never shown on screen.
            val dbgBox = LinearLayout(this)
            dbgBox.orientation = LinearLayout.VERTICAL
            fun showDbgRows(on: Boolean) { dbgBox.visibility = if (on) View.VISIBLE else View.GONE }
            section("Debug", listOf(
                settingsToggle("Debug log", "Saves a log file you can share. Off by default.", Debug.enabled(this)) {
                    Debug.setEnabled(this, it)
                    showDbgRows(it)
                }
            ))
            Ui.add(col, dbgBox, top = 8)
            Ui.group(dbgBox, listOf(
                settingsRow("Share log file", "Send the saved log as text") {
                    val t = Debug.text(this)
                    if (t.isEmpty()) {
                        Ui.toast(this, "Log is empty")
                    } else {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "PocketScreen debug log")
                            .putExtra(Intent.EXTRA_TEXT, t.takeLast(200_000))
                        startActivity(Intent.createChooser(i, "Share log"))
                    }
                },
                settingsRow("Clear log file", "Delete everything saved so far") {
                    Debug.clear(this)
                    Ui.toast(this, "Log cleared")
                }
            ))
            showDbgRows(Debug.enabled(this))
            val ver = Ui.text(this, "PocketScreen $versionName", 12f, Ui.MUTED)
            ver.gravity = Gravity.CENTER
            Ui.add(col, ver, top = 24)
        }
    }

    /** What a new launch of [pkg] would get that the running display doesn't have. Empty = nothing differs. */
    private fun changedSettings(pkg: String, landscape: Boolean, d: Vd.Disp?): List<String> {
        if (d == null) return emptyList()
        val out = ArrayList<String>()
        val (w, h, dpi) = Vd.sizeFor(this, d.landscape, Vd.appCfg(this, pkg))
        if (d.w != w || d.h != h || (d.dpi > 0 && d.dpi != dpi)) out.add("size")
        if (d.fps != Vd.refreshFor(this, pkg)) out.add("refresh rate")
        if (d.landscape != landscape) out.add("orientation")
        return out
    }

    private fun confirmRelaunch(pkg: String, landscape: Boolean, changes: List<String>) {
        val name = Apps.label(this, pkg)
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "Relaunch $name?", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "$name is already running, but its ${changes.joinToString(" and ")} " +
                "changed since it started. Relaunching closes the app and starts it again with the new settings.", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "Relaunch", Ui.Kind.DANGER) {
                dlg.dismiss()
                bg {
                    Vd.stopAppAndDisplay(applicationContext, pkg)
                    runOnUiThread { launchApp(pkg, landscape) }
                }
            }, top = 16)
            Ui.add(body, Ui.button(this, "Keep running", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    /** Asks before closing one app. Destroy display and Stop all have their own prompts. */
    private fun stopAppNow(pkg: String) {
        hidePkg(pkg)
        bg {
            log(Vd.stopAppAndDisplay(applicationContext, pkg))
            runOnUiThread { refresh() }
        }
    }

    private fun confirmStopApp(pkg: String) {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "Stop ${Apps.label(this, pkg)}?", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "This closes the app. Anything unsaved in it is lost.", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "Stop", Ui.Kind.DANGER) {
                dlg.dismiss()
                stopAppNow(pkg)
            }, top = 16)
            Ui.add(body, Ui.button(this, "Cancel", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun confirmStopAll() {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "Stop everything?", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "This closes every app on the hidden displays and destroys the displays.", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "Stop all", Ui.Kind.DANGER) {
                dlg.dismiss()
                bg { Vd.stopAll(applicationContext) }
            }, top = 16)
            Ui.add(body, Ui.button(this, "Cancel", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }
}
