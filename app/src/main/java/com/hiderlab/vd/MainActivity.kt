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
        titles.addView(Ui.text(this, "后台虚拟屏幕", 14f, Ui.MUTED))
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val gearBtn = IconView(this, IconView.SETTINGS)
        gearBtn.contentDescription = "设置"
        gearBtn.background = Ui.withRipple(Ui.shape(Ui.SURFACE, Ui.dpf(this, 24f), Ui.hair(), dp(1)), Ui.dpf(this, 24f))
        gearBtn.setOnClickListener { showSettings() }
        val gearLp = LinearLayout.LayoutParams(-2, -2)
        gearLp.rightMargin = dp(8)
        head.addView(gearBtn, gearLp)
        moreBtn = IconView(this, IconView.MORE)
        moreBtn.contentDescription = "更多选项"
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
        btnGrant = Ui.button(this, "授予 Shizuku 权限", Ui.Kind.FILLED) { grant() }
        Ui.add(setupCard, btnGrant, top = 14)
        btnConnect = Ui.button(this, "连接后台服务", Ui.Kind.FILLED) { Vd.connect(applicationContext, force = true) }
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
        btnLaunch = Ui.fab(this, "启动应用") { pickApp() }
        val fl = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
        fl.setMargins(0, 0, dp(20), dp(20))
        frame.addView(btnLaunch, fl)

        // quick launch
        presetsHeader = LinearLayout(this)
        presetsHeader.orientation = LinearLayout.VERTICAL
        addSection(presetsHeader, "快捷启动", null)
        Ui.add(root, presetsHeader)
        presetsBox = LinearLayout(this)
        presetsBox.orientation = LinearLayout.VERTICAL
        Ui.add(root, presetsBox, top = 8)

        // running apps and the displays they use, in one list
        runningCount = Ui.pill(this, "0", Ui.MUTED, Ui.SURFACE2, 11f)
        addSection(root, "正在运行", runningCount)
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
            body.addView(Ui.text(this, "发现新版本", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "PocketScreen ${r.version} 已发布，当前版本为 $versionName。", 14f, Ui.MUTED), top = 4)
            val notes = r.notes.trim().lines().filter { it.isNotBlank() }.take(12).joinToString("\n")
            if (notes.isNotEmpty()) Ui.add(body, Ui.text(this, notes, 13f, Ui.TEXT), top = 12)
            Ui.add(body, Ui.button(this, "前往下载", Ui.Kind.FILLED) {
                dlg.dismiss()
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(r.page))) }
                catch (_: Throwable) { Ui.toast(this, "未找到可用浏览器") }
            }, top = 16)
            Ui.add(body, Ui.button(this, "稍后", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun checkUpdatesNow() {
        Ui.toast(this, "正在检查更新…")
        bg {
            val r = Updater.check(applicationContext)
            runOnUiThread {
                when (r) {
                    is Updater.Result.Newer -> showUpdate(r.release)
                    is Updater.Result.UpToDate -> Ui.toast(this, "已是最新版本")
                    is Updater.Result.Failed -> Ui.toast(this, "检查失败：${r.why}")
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
            "授权" to (if (perm) Ui.OK else if (ping) Ui.WARN else Ui.BAD),
            "服务" to (if (connected) Ui.OK else if (perm) Ui.WARN else Ui.BAD)
        )
        // Chips are as wide as their text, 8 dp apart, from the start edge.
        for ((label, color) in chips) {
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.rightMargin = dp(8)
            chipsRow.addView(Ui.chip(this, color, label), lp)
        }

        helperView.text = when {
            !ping -> "Shizuku 未运行，请先通过无线调试或 Root 启动 Shizuku 后返回。"
            !perm -> "请在 Shizuku 中允许 PocketScreen 的授权请求以继续。"
            else -> "正在连接后台虚拟屏服务…"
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
            Ui.add(col, pillRow(if (landscape) "横屏" else "竖屏", "${sz.first}×${sz.second}"), top = 6)
            val effFlags = AppSettings.effectiveVdFlags(this, pkg)
            val extraPills = ArrayList<String>()
            extraPills.add("${sz.third} DPI")
            extraPills.add(hzText(AppSettings.effectiveRefreshRate(this, pkg)))
            if (effFlags != VdFlags.MODE_AUTO) extraPills.add(VdFlags.shortLabel(effFlags))
            Ui.add(col, pillRow(*extraPills.toTypedArray()), top = 4)
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)

            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("应用设置") { showAppSettings(pkg, landscape) },
                    Ui.MenuItem("移除", danger = true) { Vd.removePreset(this, pkg); renderPresets() }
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

    private class StatPill(val pkg: String, val mem: TextView?, val cpu: TextView?)
    private val statPills = ArrayList<StatPill>()
    private var statsRunning = false
    @Volatile private var statsBusy = false
    private val statsExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val statsLoop = object : Runnable {
        override fun run() {
            if (!statsRunning) return
            val pkgs = lastRows.map { it.pkg }.distinct()
            if (pkgs.isEmpty() || !AppSettings.showStats(applicationContext)) { statsRunning = false; return }
            if (!statsBusy) {
                statsBusy = true
                statsExec.execute {
                    try {
                        statsCache = Vd.appStats(pkgs, emptyList())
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
        if (lastRows.isEmpty() || !AppSettings.showStats(applicationContext)) return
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
        val fl = AppSettings.effectiveVdFlags(this, pkg)
        Ui.sheet(this) { body, dlg ->
            // App icon next to the question, like the app's row in the list.
            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = android.view.Gravity.CENTER_VERTICAL
            head.addView(appIcon(pkg), LinearLayout.LayoutParams(dp(52), dp(52)))
            val title = Ui.text(this, "启动 $name？", 22f, Ui.TEXT, bold = true)
            val tp = LinearLayout.LayoutParams(0, -2, 1f)
            tp.leftMargin = dp(14)
            head.addView(title, tp)
            body.addView(head)
            Ui.add(body, Ui.text(this, "$name 将在后台虚拟屏中运行，不会占用主屏幕。你可以随时在此处点击查看画面。", 14f, Ui.MUTED), top = 12)
            // The display it will get, as small tags instead of one run-on line.
            val tags = LinearLayout(this)
            tags.orientation = LinearLayout.HORIZONTAL
            for (label in listOf(if (landscape) "横屏" else "竖屏", "${sz.first}×${sz.second}", "${sz.third} DPI",
                if (hz > 0) "$hz Hz" else "自动刷新率")) {
                val p = Ui.pill(this, label, Ui.MUTED, Ui.SURFACE2, 11f)
                p.isSingleLine = true
                p.setPadding(dp(8), dp(3), dp(8), dp(3))
                val lp = LinearLayout.LayoutParams(-2, -2)
                if (tags.childCount > 0) lp.leftMargin = dp(5)
                tags.addView(p, lp)
            }
            Ui.add(body, tags, top = 12)
            Ui.add(body, pillRow("标志：${VdFlags.shortLabel(fl)}"), top = 6)
            Ui.add(body, Ui.button(this, "启动", Ui.Kind.FILLED) { dlg.dismiss(); go() }, top = 16)
            Ui.add(body, Ui.button(this, "取消", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun askSensitive(pkg: String, why: String, go: () -> Unit) {
        val name = Apps.label(this, pkg)
        Ui.sheet(this) { body, dlg ->
            Ui.add(body, Ui.text(this, "确定启动 $name？", 22f, Ui.TEXT, bold = true), top = 0)
            Ui.add(body, Ui.text(this, "这是$why。在虚拟屏中打开它可能导致主屏显示、按键或手势异常，甚至导致 PocketScreen 闪退。仅在确认风险后继续。", 14f, Ui.MUTED), top = 12)
            Ui.add(body, Ui.button(this, "仍然启动", Ui.Kind.DANGER) { dlg.dismiss(); go() }, top = 16)
            Ui.add(body, Ui.button(this, "取消", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    /** "3:42 AM", or "Nov 11, 3:42 AM" when it wasn't today. */
    private fun stopTime(whenMs: Long): String {
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        val clock = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(whenMs))
        return if (today.format(java.util.Date(whenMs)) == today.format(java.util.Date())) clock
        else java.text.SimpleDateFormat("M月d日", java.util.Locale.CHINA).format(java.util.Date(whenMs)) + " " + clock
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
        col.addView(Ui.text(this, "已自动停止 · ${a.kind}", 13f, Ui.WARN))
        if (a.detail.isNotBlank()) col.addView(Ui.text(this, a.detail, 12f, Ui.MUTED))
        col.addView(Ui.text(this, "已运行 ${Vd.fmtMinutes(a.ranMin)} · 停止于 ${stopTime(a.whenMs)}", 12f, Ui.MUTED))
        val btn = Ui.text(this, "重新启动", 13f, Ui.ON_ACCENT_CONT, bold = true)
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
                Ui.MenuItem("重新启动") { relaunchStopped(a) },
                Ui.MenuItem("忽略") { Vd.clearAutoStop(this, a.pkg); lastStops = Vd.autoStops(this); rerender() }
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
        col.addView(Ui.text(this, "意外退出 · " + (if (mins < 1) "刚刚" else "${Vd.fmtMinutes(mins)}前"), 13f, Ui.BAD))
        if (c.reason.isNotBlank()) col.addView(Ui.text(this, "原因：${c.reason}", 12f, Ui.MUTED))
        val btn = Ui.text(this, "重新启动", 13f, Ui.ON_ACCENT_CONT, bold = true)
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
                Ui.MenuItem("重新启动") { relaunch(c) },
                Ui.MenuItem("忽略") { Vd.clearCrash(this, c.pkg); lastCrashes = Vd.crashes(this); rerender() }
            ))
        }
        row.addView(more)
        return row
    }

    private fun showDisplayInfoSheet(d: Vd.Disp) {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "虚拟屏 #${d.id} 详情", 22f, Ui.TEXT, bold = true))
            val info = buildString {
                appendLine("方向与分辨率：${if (d.landscape) "横屏" else "竖屏"} ${d.w}×${d.h}")
                if (d.dpi > 0) appendLine("像素密度：${d.dpi} DPI")
                appendLine("刷新率：${hzText(d.fps)}")
                if (d.flags >= 0) {
                    appendLine("生效标志：${VdFlags.hex(d.flags)}（十进制 ${d.flags}）")
                    appendLine()
                    appendLine("包含的 Flag：")
                    val active = VdFlags.ALL_FLAGS.filter { (d.flags and it.bit) != 0 }
                    if (active.isEmpty()) appendLine("（无）")
                    else active.forEach { appendLine("• ${it.name} — ${it.title}") }
                }
            }
            Ui.add(body, Ui.text(this, info.trim(), 13f, Ui.MUTED), top = 12)
            Ui.add(body, Ui.button(this, "查看系统底层诊断 (DisplayInfo)", Ui.Kind.TONAL) {
                dlg.dismiss()
                showDisplayDiagSheet(d.id)
            }, top = 14)
            Ui.add(body, Ui.button(this, "关闭", Ui.Kind.FILLED) { dlg.dismiss() }, top = 8)
        }
    }

    private fun showDisplayDiagSheet(displayId: Int) {
        Ui.sheet(this, 0.85f) { body, dlg ->
            body.addView(Ui.text(this, if (displayId >= 0) "虚拟屏 #$displayId 系统诊断" else "全部副屏系统诊断", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "显示系统层的 Display 状态、Flags、显示组与 SurfaceFlinger 信息。", 13f, Ui.MUTED), top = 4)
            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = true
            val tv = Ui.text(this, "正在读取系统信息…", 11.5f, Ui.TEXT)
            tv.setTextIsSelectable(true)
            scroll.addView(tv)
            Ui.add(body, scroll, top = 10, h = 0, weight = 1f)
            bg {
                val diag = Vd.displayDiag(displayId)
                runOnUiThread { if (dlg.isShowing) tv.text = diag }
            }
            Ui.add(body, Ui.button(this, "复制诊断信息", Ui.Kind.FILLED) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("PocketScreen Diag", tv.text))
                Ui.toast(this, "已复制到剪贴板")
            }, top = 12)
            Ui.add(body, Ui.button(this, "关闭", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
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
            tasksBox.addView(emptyNote("当前没有正在运行的应用。点击右下角「启动应用」后将自动创建虚拟屏。"))
            return
        }
        // The display's settings as grey pills, like the Quick launch rows, plus which display it is.
        fun detailLines(d: Vd.Disp, col: LinearLayout) {
            Ui.add(col, pillRow(if (d.landscape) "横屏" else "竖屏", "${d.w}×${d.h}"), top = 6)
            Ui.add(col, pillRow(*listOfNotNull(if (d.dpi > 0) "${d.dpi} DPI" else null, hzText(d.fps)).toTypedArray()), top = 4)
            val idPills = ArrayList<String>()
            idPills.add("虚拟屏 #${d.id}")
            if (d.flags >= 0) idPills.add("Flags ${VdFlags.hex(d.flags)}")
            Ui.add(col, pillRow(*idPills.toTypedArray()), top = 4)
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
            Vd.sessionText(this, r.pkg)?.let { addPill("已运行 $it", Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) }
            Vd.remainingText(this, r.pkg)?.let { addPill(it, Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT) }
            if (AppSettings.freezeWhenOff(this, r.pkg)) addPill("息屏自动暂停", Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT)
            if (showStats) {
                // Both pills are there from the start (with a dash) and are filled in place every second.
                val mem = addPill(memText(stats[r.pkg]), Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT)
                val cpu = addPill(cpuText(stats[r.pkg]), Ui.ON_ACCENT_CONT, Ui.ACCENT_CONT)
                statPills.add(StatPill(r.pkg, mem, cpu))
            }
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)

            val shared = list.count { it.display.id == r.display.id } > 1
            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("应用设置") { showAppSettings(r.pkg, r.display.landscape) },
                    Ui.MenuItem("查看虚拟屏参数") { showDisplayInfoSheet(r.display) },
                    Ui.MenuItem("停止应用", danger = true) { if (AppSettings.confirmStop(this@MainActivity)) confirmStopApp(r.pkg) else stopAppNow(r.pkg) }
                ) + (if (shared) listOf(Ui.MenuItem("移至独立虚拟屏") { moveToOwnDisplay(r) }) else emptyList()))
            }
            val muteBtn = IconView(this, if (muted) IconView.MUTED else IconView.VOLUME, 40)
            muteBtn.background = Ui.withRipple(Ui.shape(Ui.SURFACE, Ui.dpf(this, 20f), Ui.hair(), dp(1)), Ui.dpf(this, 20f))
            muteBtn.tint = if (muted) Ui.MUTED else Ui.ACCENT
            muteBtn.contentDescription = if (muted) "取消静音" else "静音"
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
            col.addView(Ui.text(this, "空闲虚拟屏", 16f, Ui.TEXT, bold = true))
            detailLines(d, col)
            val cp = LinearLayout.LayoutParams(0, -2, 1f)
            cp.leftMargin = dp(14)
            row.addView(col, cp)
            val more = IconView(this, IconView.MORE)
            more.tint = Ui.MUTED
            more.setOnClickListener {
                Ui.menu(this, more, listOf(
                    Ui.MenuItem("打开画面") { openViewer(d.id) },
                    Ui.MenuItem("查看虚拟屏参数") { showDisplayInfoSheet(d) },
                    Ui.MenuItem("销毁虚拟屏", danger = true) {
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
            body.addView(Ui.text(this, "在虚拟屏中启动应用", 22f, Ui.TEXT, bold = true))

            val search = EditText(this)
            search.hint = "按应用名称或包名搜索"
            search.isSingleLine = true
            Ui.styleInput(this, search)
            Ui.add(body, search, top = 14)

            val shown = ArrayList<Apps.App>()
            val note = Ui.text(this, "正在加载应用列表…", 13f, Ui.MUTED)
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
                note.text = if (!Apps.ready) "正在加载应用列表…" else "未找到匹配的应用"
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
            Ui.add(body, Ui.text(this, "选择虚拟屏幕方向与参数", 14f, Ui.MUTED), top = 2)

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
                    t.addView(Ui.text(this, if (a.landscape == landscape) "推荐" else " ", 11f, Ui.ACCENT))
                    t.setOnClickListener {
                        sel = landscape; drawTiles(); onSelChanged()
                        if (Vd.presetOf(this, a.pkg) != null) { Vd.savePreset(this, a.pkg, sel); renderPresets() }
                    }
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (landscape) lp.leftMargin = dp(12)
                    tiles.addView(t, lp)
                }
                tile("竖屏", false)
                tile("横屏", true)
            }
            drawTiles()

            // Size for this app only; the default from Settings is used unless one is set here.
            val sizeRow = Ui.button(this, "", Ui.Kind.TONAL) {}
            fun sizeLabel() {
                val c = Vd.appCfg(this, a.pkg)
                val p = Vd.sizeFor(this, sel, c)
                sizeRow.text = (if (c != null) "自定义分辨率" else "默认分辨率") + "  ·  ${p.first}×${p.second}  ·  ${p.third} DPI"
            }
            sizeRow.setOnClickListener {
                val c = Vd.appCfg(this, a.pkg) ?: Vd.sizeCfg(this)
                showSizeEditor(
                    a.label, "仅针对此应用的分辨率设置，不影响其他应用的默认设置。",
                    c, "使用默认分辨率",
                    onSave = { Vd.setAppCfg(this, a.pkg, it); sizeLabel() },
                    onReset = { Vd.setAppCfg(this, a.pkg, null); sizeLabel() }
                )
            }
            sizeLabel()
            onSelChanged = { sizeLabel() }
            Ui.add(body, sizeRow, top = 14)

            // Virtual display flags for this app only
            val flagsRow = Ui.button(this, "", Ui.Kind.TONAL) {}
            fun flagsLabel() {
                val af = AppSettings.appVdFlags(this, a.pkg)
                val gf = AppSettings.vdFlags(this)
                flagsRow.text = if (af == VdFlags.FOLLOW_GLOBAL) "虚拟屏标志  ·  跟随全局（${VdFlags.shortLabel(gf)}）"
                else "虚拟屏标志  ·  ${VdFlags.shortLabel(af)}"
            }
            flagsRow.setOnClickListener {
                showFlagsEditor(
                    "${a.label} · 虚拟屏标志",
                    "仅针对此应用生效，创建虚拟屏时传入对应 Flag。",
                    AppSettings.appVdFlags(this, a.pkg),
                    AppSettings.vdFlags(this)
                ) { AppSettings.setAppVdFlags(this, a.pkg, it); flagsLabel() }
            }
            flagsLabel()
            Ui.add(body, flagsRow, top = 10)

            val presetBtn = Ui.button(this, "", Ui.Kind.TEXT) {}
            fun presetLabel() {
                presetBtn.text = if (Vd.presetOf(this, a.pkg) != null) "从快捷启动移除" else "保存到快捷启动"
            }
            presetBtn.setOnClickListener {
                if (Vd.presetOf(this, a.pkg) != null) {
                    Vd.removePreset(this, a.pkg)
                } else {
                    Vd.savePreset(this, a.pkg, sel)
                    Ui.toast(this, "已保存为${if (sel) "横屏" else "竖屏"}快捷启动")
                }
                presetLabel(); renderPresets()
            }
            presetLabel()
            Ui.add(body, presetBtn, top = 6)

            Ui.add(body, Ui.button(this, "确认并启动", Ui.Kind.FILLED) {
                dlg.dismiss(); launchApp(a.pkg, sel)
            }, top = 14)
            Ui.add(body, Ui.button(this, "取消", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun moveToOwnDisplay(r: Row) {
        bg {
            val id = Vd.createDisplay(
                applicationContext, r.display.landscape, Vd.appCfg(applicationContext, r.pkg),
                Vd.refreshFor(applicationContext, r.pkg), Vd.flagsFor(applicationContext, r.pkg)
            )
            if (id >= 0) log("Move ${r.pkg} to #$id:\n" + Vd.exec("am display move-stack ${r.taskId} $id"))
            Thread.sleep(600)
            runOnUiThread { refresh() }
        }
    }

    private fun showUnsupported() {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "此设备不支持副屏运行应用", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this,
                "当前设备的 Android 系统声明不支持在额外显示屏上运行应用（常见于低内存 Go 版本系统）。" +
                "应用只会打开在主屏幕上而无法进入虚拟屏，因此已阻止启动。", 14f, Ui.MUTED), top = 8)
            Ui.add(body, Ui.button(this, "知道了", Ui.Kind.FILLED) { dlg.dismiss() }, top = 20)
        }
    }

    private fun showCreateFailed(pkg: String, err: String) {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "创建虚拟屏失败", 22f, Ui.TEXT, bold = true))
            val want = Vd.flagsFor(this, pkg)
            Ui.add(body, Ui.text(this, "当前标志设置：${VdFlags.summary(want)}。系统拒绝了本次创建请求：", 13f, Ui.MUTED), top = 6)
            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = true
            val tv = Ui.text(this, err.ifBlank { "未知错误" }, 12f, Ui.BAD)
            tv.setTextIsSelectable(true)
            scroll.addView(tv)
            Ui.add(body, scroll, top = 10, h = dp(200))
            Ui.add(body, Ui.button(this, "知道了", Ui.Kind.FILLED) { dlg.dismiss() }, top = 16)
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
            Ui.toast(this, "${Apps.label(this, pkg)} 正在启动中")
            return
        }
        hidingPkgs.remove(pkg)
        bg {
            try {
                // Already running on a hidden display: say so and don't start anything.
                val runningOn = Vd.displayOf(pkg)
                if (runningOn != null) {
                    // Size, refresh rate, and flags only apply when a display is created.
                    val changes = changedSettings(pkg, landscape, Vd.display(runningOn))
                    runOnUiThread {
                        if (changes.isEmpty()) Ui.toast(this, "${Apps.label(this, pkg)} 已在运行中")
                        else confirmRelaunch(pkg, landscape, changes)
                    }
                    return@bg
                }
                if (!Vd.supportsSecondaryDisplays()) {
                    log("Blocked launch of $pkg: this phone reports no support for apps on secondary displays.")
                    runOnUiThread { showUnsupported() }
                    return@bg
                }
                runOnUiThread { Ui.toast(this, "正在启动 ${Apps.label(this, pkg)}…") }
                val id = Vd.freeDisplay(
                    applicationContext, landscape, Vd.appCfg(applicationContext, pkg),
                    Vd.refreshFor(applicationContext, pkg), Vd.flagsFor(applicationContext, pkg)
                )
                if (id < 0) {
                    val err = Vd.lastCreateError
                    runOnUiThread { showCreateFailed(pkg, err) }
                    return@bg
                }
                val note = Vd.lastCreateNote
                if (note.isNotEmpty()) runOnUiThread { Ui.toast(this, note, long = true) }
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
                            Ui.toast(this, "系统未在虚拟屏中打开 ${Apps.label(this, pkg)}，可尝试调整虚拟屏标志或在设置中开启调试日志排查。", long = true)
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
            "默认分辨率与 DPI",
            "应用于新建的虚拟屏，已有虚拟屏保持原尺寸。也可以在单个应用设置中单独覆写。",
            Vd.sizeCfg(this), "恢复默认",
            onSave = { c ->
                Vd.saveSizeCfg(this, c)
                val p = Vd.sizeFor(this, false)
                Ui.toast(this, "新建虚拟屏默认尺寸：${p.first}×${p.second}")
            },
            onReset = { Vd.saveSizeCfg(this, Vd.SizeCfg(true, Vd.DEF_WIDTH, 1600, Vd.DEF_DPI)) }
        )
    }

    private fun showSizeEditor(
        title: String, subtitle: String, cfg: Vd.SizeCfg, resetLabel: String,
        onSave: (Vd.SizeCfg) -> Unit, onReset: () -> Unit
    ) {
        Ui.sheet(this, 0.85f) { body, dlg ->
            body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, subtitle, 14f, Ui.MUTED), top = 2)

            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = false
            val form = LinearLayout(this)
            form.orientation = LinearLayout.VERTICAL
            scroll.addView(form)
            Ui.add(body, scroll, top = 8, h = 0, weight = 1f)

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

            val wField = field("宽度", cfg.width, 2160)
            val hField = field("高度", cfg.customH, 3840)
            val dpiField = field("DPI", cfg.dpi, 640)
            val preview = Ui.text(this, "", 13f, Ui.ACCENT)
            lateinit var styleModes: () -> Unit

            // 常用分辨率置顶预设（一键切换固定 16:9 脚本分辨率）
            Ui.add(form, Ui.sectionLabel(this, "常用分辨率预设（一键套用）"), top = 6)
            val quickSizeRow = LinearLayout(this)
            quickSizeRow.orientation = LinearLayout.HORIZONTAL
            val quickSizeRefs = ArrayList<Triple<TextView, Int, Int>>()
            val quickSizes = listOf(
                Triple("720×1280", 720, 1280) to 320,
                Triple("1080×1920", 1080, 1920) to 420,
                Triple("540×960", 540, 960) to 240,
            )
            for ((i, entry) in quickSizes.withIndex()) {
                val (info, qDpi) = entry
                val (label, qw, qh) = info
                val b = Ui.button(this, label, Ui.Kind.TONAL) {
                    match = false
                    wField.setText(qw.toString())
                    hField.setText(qh.toString())
                    dpiField.setText(qDpi.toString())
                    styleModes()
                }
                b.textSize = 13f
                b.isSingleLine = true
                b.setPadding(dp(6), 0, dp(6), 0)
                quickSizeRefs.add(Triple(b, qw, qh))
                val lp = LinearLayout.LayoutParams(0, -2, 1f)
                if (i > 0) lp.leftMargin = dp(8)
                quickSizeRow.addView(b, lp)
            }
            Ui.add(form, quickSizeRow, top = 8)

            // mode toggle
            val modeRow = LinearLayout(this)
            modeRow.orientation = LinearLayout.HORIZONTAL
            Ui.add(form, modeRow, top = 14)

            val fields = LinearLayout(this)
            fields.orientation = LinearLayout.VERTICAL
            Ui.add(form, fields, top = 4)
            labeled(fields, "短边宽度 (px，240–2160)", wField, 12)
            val wPresets = LinearLayout(this)
            wPresets.orientation = LinearLayout.VERTICAL
            Ui.add(fields, wPresets)
            val hBox = LinearLayout(this)
            hBox.orientation = LinearLayout.VERTICAL
            labeled(hBox, "长边高度 (px，240–3840)", hField, 12)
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
            Ui.add(fields, Ui.text(this, "像素密度 (DPI，120–640)，数值越小界面元素越小", 12f, Ui.MUTED), top = 12)
            Ui.add(fields, dpiField, top = 4)
            presetRow(intArrayOf(240, 320, 420), dpiField, fields)
            Ui.add(body, preview, top = 10)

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
                if (w == null || w < 240 || w > 2160) return "宽度必须在 240–2160 之间"
                if (!match && (h == null || h < 240 || h > 3840)) return "高度必须在 240–3840 之间"
                if (d == null || d < 120 || d > 640) return "DPI 必须在 120–640 之间"
                return null
            }
            fun updatePreview() {
                for ((b, qw, qh) in quickSizeRefs) {
                    val on = !match && wField.text.toString() == qw.toString() && hField.text.toString() == qh.toString()
                    b.setTextColor(if (on) Ui.ON_ACCENT_CONT else Ui.TEXT)
                    b.background = Ui.withRipple(
                        Ui.shape(if (on) Ui.ACCENT_CONT else Ui.SURFACE2, Ui.dpf(this, 26f), if (on) Ui.ACCENT else Ui.hair(), dp(1)),
                        Ui.dpf(this, 26f)
                    )
                }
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
                preview.text = "竖屏 ${p.first}×${p.second}   ·   横屏 ${l.first}×${l.second}   ·   ${p.third} DPI"
            }

            styleModes = {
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
                mode("跟随屏幕比例", true, true)
                mode("自定义尺寸", false, false)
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

            Ui.add(body, Ui.button(this, "保存", Ui.Kind.FILLED) {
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

    /**
     * 虚拟屏标志 (VirtualDisplay Flags) 配置面板。
     * - [defaultGlobal] 为 null 表示全局设置；
     * - [defaultGlobal] 非 null 表示单个应用的独立设置（允许选择「跟随全局」）。
     */
    private fun showFlagsEditor(
        title: String,
        subtitle: String,
        current: Int,
        defaultGlobal: Int?,
        onSave: (Int) -> Unit,
    ) {
        Ui.sheet(this, 0.9f) { body, dlg ->
            body.addView(Ui.text(this, title, 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, subtitle, 13f, Ui.MUTED), top = 2)

            var selected = current
            var mask: Int = when {
                selected >= 0 -> selected
                defaultGlobal != null && defaultGlobal >= 0 -> defaultGlobal
                else -> VdFlags.FULL
            }

            val summaryView = Ui.text(this, "", 13f, Ui.ACCENT, bold = true)
            Ui.add(body, summaryView, top = 10)

            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = false
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            scroll.addView(col)
            Ui.add(body, scroll, top = 6, h = 0, weight = 1f)

            // 1. 常用置顶预设
            Ui.add(col, Ui.sectionLabel(this, "常用置顶预设"), top = 10)
            val pinnedBox = LinearLayout(this)
            pinnedBox.orientation = LinearLayout.VERTICAL
            Ui.add(col, pinnedBox, top = 8)

            // 1b. 其他兼容预设
            Ui.add(col, Ui.sectionLabel(this, "其他预设"), top = 18)
            val otherBox = LinearLayout(this)
            otherBox.orientation = LinearLayout.VERTICAL
            Ui.add(col, otherBox, top = 8)

            // 2. 自定义掩码输入
            Ui.add(col, Ui.sectionLabel(this, "自定义掩码（支持 0x 十六进制或十进制）"), top = 20)
            val hexRow = LinearLayout(this)
            hexRow.orientation = LinearLayout.HORIZONTAL
            hexRow.gravity = Gravity.CENTER_VERTICAL
            val maskField = EditText(this)
            maskField.hint = "例如 0x1DCB 或 7627"
            maskField.isSingleLine = true
            Ui.styleInput(this, maskField)
            val applyMaskBtn = Ui.button(this, "应用", Ui.Kind.TONAL) {}
            hexRow.addView(maskField, LinearLayout.LayoutParams(0, -2, 1f))
            hexRow.addView(applyMaskBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            Ui.add(col, hexRow, top = 8)

            // 3. 逐项开关
            Ui.add(col, Ui.sectionLabel(this, "细项 Flag 开关（切换后自动转为自定义）"), top = 20)
            val flagBox = LinearLayout(this)
            flagBox.orientation = LinearLayout.VERTICAL
            Ui.add(col, flagBox, top = 8)

            val switchRefs = ArrayList<Pair<Int, SwitchView>>()
            val flagRows = ArrayList<View>()
            lateinit var syncAll: () -> Unit

            for (item in VdFlags.ALL_FLAGS) {
                val sw = SwitchView(this)
                sw.set((mask and item.bit) != 0, animate = false)
                switchRefs.add(item.bit to sw)
                val row = settingRowBase(item.title, item.desc, sw)
                row.setOnClickListener {
                    val nextOn = !sw.isOn
                    mask = if (nextOn) (mask or item.bit) else (mask and item.bit.inv())
                    selected = mask
                    syncAll()
                }
                flagRows.add(row)
            }
            Ui.group(flagBox, flagRows)

            // 4. 创建引擎与容错策略（全局配置内提供）
            if (defaultGlobal == null) {
                Ui.add(col, Ui.sectionLabel(this, "创建引擎与容错策略"), top = 20)
                val fbBox = LinearLayout(this)
                fbBox.orientation = LinearLayout.VERTICAL
                Ui.add(col, fbBox, top = 8)
                Ui.group(fbBox, listOf(
                    settingsToggle(
                        "使用 DisplayManager 标准引擎",
                        "开启（推荐）：走 DisplayManager 标准接口并调用 requestDisplayPower 主动点亮虚拟屏（同 Ynkcc/VirtualDisplay 与 scrcpy）；关闭：走原版裸调 IDisplayManager 链路。",
                        AppSettings.vdUseDisplayManager(this)
                    ) { AppSettings.setVdUseDisplayManager(this, it) },
                    settingsToggle(
                        "创建失败时自动降级",
                        "开启：自定义标志被系统拒绝时，自动去禁抢焦点后依次回退到 0x7DCB → FULL → MID → BASE（均不启用系统装饰）；关闭：直接展示系统完整报错，方便排查。",
                        AppSettings.vdFlagsFallback(this)
                    ) { AppSettings.setVdFlagsFallback(this, it) }
                ))
            }

            syncAll = {
                val effective = if (selected == VdFlags.FOLLOW_GLOBAL) (defaultGlobal ?: VdFlags.MODE_AUTO) else selected
                summaryView.text = when {
                    selected == VdFlags.FOLLOW_GLOBAL -> "当前：跟随全局（${VdFlags.summary(effective)}）"
                    selected == VdFlags.MODE_AUTO -> "当前：自动降级（原版默认 FULL → MID → BASE）"
                    else -> "当前：${VdFlags.summary(selected)}  ·  十进制 $selected"
                }

                pinnedBox.removeAllViews()
                otherBox.removeAllViews()
                val pinnedViews = ArrayList<View>()
                if (defaultGlobal != null) {
                    val ck = if (selected == VdFlags.FOLLOW_GLOBAL) IconView(this, IconView.CHECK, 24, false).also { it.tint = Ui.ACCENT } else null
                    val r = settingRowBase("跟随全局（${VdFlags.shortLabel(defaultGlobal)}）", VdFlags.summary(defaultGlobal), ck)
                    r.setOnClickListener {
                        selected = VdFlags.FOLLOW_GLOBAL
                        mask = if (defaultGlobal >= 0) defaultGlobal else VdFlags.HYPEROS_SAFE
                        syncAll()
                    }
                    pinnedViews.add(r)
                }
                fun presetRow(pr: VdFlags.Preset): View {
                    val isSel = selected == pr.flags
                    val ck = if (isSel) IconView(this, IconView.CHECK, 24, false).also { it.tint = Ui.ACCENT } else null
                    val r = settingRowBase(pr.name, pr.desc, ck)
                    r.setOnClickListener {
                        selected = pr.flags
                        mask = if (pr.flags >= 0) pr.flags else VdFlags.FULL
                        syncAll()
                    }
                    return r
                }
                for (pr in VdFlags.PINNED_PRESETS) pinnedViews.add(presetRow(pr))
                Ui.group(pinnedBox, pinnedViews)
                Ui.group(otherBox, VdFlags.OTHER_PRESETS.map { presetRow(it) })

                val showMask = if (selected >= 0) selected else mask
                for ((bit, sw) in switchRefs) {
                    sw.set((showMask and bit) != 0, animate = false)
                }

                val wantText = if (selected >= 0) VdFlags.hex(selected) else ""
                if (maskField.text.toString() != wantText) {
                    maskField.setText(wantText)
                    maskField.setSelection(wantText.length)
                }
            }

            applyMaskBtn.setOnClickListener {
                val parsed = VdFlags.parseInput(maskField.text.toString())
                if (parsed == null) {
                    Ui.toast(this, "请输入有效的十六进制（如 0x1DCB）或十进制整数")
                } else {
                    mask = parsed
                    selected = parsed
                    syncAll()
                    Ui.toast(this, "已应用 ${VdFlags.hex(parsed)}")
                }
            }

            syncAll()

            Ui.add(body, Ui.button(this, "保存", Ui.Kind.FILLED) {
                val raw = maskField.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val parsed = VdFlags.parseInput(raw)
                    if (parsed == null) {
                        Ui.toast(this, "自定义掩码无效，请输入如 0x1DCB 或 7627")
                        return@button
                    }
                    if (selected < 0 || parsed != selected) selected = parsed
                }
                onSave(selected)
                dlg.dismiss()
            }, top = 12)
            Ui.add(body, Ui.button(this, if (defaultGlobal != null) "恢复跟随全局" else "恢复默认（澎湃OS 防手势冲突）", Ui.Kind.TEXT) {
                onSave(if (defaultGlobal != null) VdFlags.FOLLOW_GLOBAL else VdFlags.HYPEROS_SAFE)
                dlg.dismiss()
            }, top = 0)
        }
    }

    // ---------------------------------------------------------------- menus

    private fun showMainMenu() {
        val items = ArrayList<Ui.MenuItem>()
        items.add(Ui.MenuItem("刷新") { refresh() })
        if (Vd.service != null && Vd.displays.isNotEmpty()) {
            items.add(Ui.MenuItem("全部停止", danger = true) { confirmStopAll() })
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
        v < 0 -> "跟随默认（${limitLabel(kind, defaultValue ?: 0, null)}）"
        v == 0 -> "关闭"
        kind == Limit.BATTERY -> "$v%"
        kind == Limit.TEMP -> "$v°C"
        kind == Limit.CLOCK -> Vd.clockText(this, v - 1)
        v < 60 -> "$v 分钟"
        v == 60 -> "1 小时"
        v % 60 == 0 -> "${v / 60} 小时"
        else -> "${v / 60} 小时 ${v % 60} 分"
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
                if (defaultValue == null || defaultValue != 0) opts.add("关闭" to 0)
                for (c in choices) opts.add(limitLabel(kind, c, null) to c)
                // An explicit Off with a default of Off means the same as "Default (Off)".
                val cur = if (defaultValue == 0 && value == 0) -1 else value
                Ui.group(col, opts.map { (label, v) -> optionRow(label, cur == v) { pick(v) } }, top = 14)

                Ui.add(col, Ui.text(this, when (kind) { Limit.BATTERY -> "自定义电量下限（%，1–99）"; Limit.TEMP -> "自定义温度上限（°C，30–60）"; Limit.MINUTES -> "自定义运行时长（分钟，1–1440）"; Limit.CLOCK -> "下一次到达该时间点时自动停止（单次生效）" }, 13f, Ui.MUTED), top = 22)
                if (kind == Limit.CLOCK) {
                    Ui.add(col, Ui.button(this, "选择时间", Ui.Kind.FILLED) {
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
                e.hint = when (kind) { Limit.BATTERY -> "例如 25"; Limit.TEMP -> "例如 43"; Limit.MINUTES -> "例如 90"; Limit.CLOCK -> "" }
                e.inputType = InputType.TYPE_CLASS_NUMBER
                e.isSingleLine = true
                Ui.styleInput(this, e)
                if (value > 0 && value !in choices) e.setText(value.toString())
                Ui.add(col, e, top = 6)
                Ui.add(col, Ui.button(this, "设置自定义值", Ui.Kind.FILLED) {
                    val v = e.text.toString().toIntOrNull()
                    if (v == null || v < min || v > max) {
                        Ui.toast(this, "请输入 $min–$max 之间的数值")
                    } else pick(v)
                }, top = 12)
            }
        }
        return row
    }

    /** 0 means Auto (the phone's own rate). */
    private fun hzText(hz: Int): String = if (hz > 0) "$hz Hz" else "自动"

    private fun hzLabel(v: Int, defaultValue: Int?): String = when {
        v < 0 -> "跟随默认（${hzLabel(defaultValue ?: 0, null)}）"
        v == 0 -> "自动"
        else -> "$v Hz"
    }

    /**
     * A row for the display refresh rate: Auto (the phone's own rate), presets, or a custom number up
     * to 144. [defaultValue] non-null means a per-app row that can fall back to the Settings value.
     */
    private fun settingsRefresh(current: Int, defaultValue: Int?, onChange: (Int) -> Unit): View {
        val title = "刷新率"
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
                Ui.add(body, Ui.text(this, "下次启动应用时生效。系统会将其对齐到手机屏幕支持的分频档位，且不会高于屏幕最高刷新率。", 13f, Ui.MUTED), top = 2)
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
                if (defaultValue == null || defaultValue != 0) opts.add("自动" to 0)
                for (c in presets) opts.add("$c Hz" to c)
                val cur = if (defaultValue == 0 && value == 0) -1 else value
                Ui.group(col, opts.map { (label, v) -> optionRow(label, cur == v) { pick(v) } }, top = 14)

                Ui.add(col, Ui.text(this, "自定义刷新率（Hz，1–${AppSettings.MAX_HZ}）", 13f, Ui.MUTED), top = 22)
                val e = EditText(this)
                e.filters = arrayOf(InputFilter { src, st, en, dest, ds, de ->
                    val next = dest.toString().substring(0, ds) + src.subSequence(st, en) + dest.toString().substring(de)
                    if (next.isEmpty()) null
                    else if (next.length > 3 || (next.toIntOrNull() ?: Int.MAX_VALUE) > AppSettings.MAX_HZ) "" else null
                })
                e.hint = "例如 75"
                e.inputType = InputType.TYPE_CLASS_NUMBER
                e.isSingleLine = true
                Ui.styleInput(this, e)
                if (value > 0 && value !in presets) e.setText(value.toString())
                Ui.add(col, e, top = 6)
                Ui.add(col, Ui.button(this, "设置自定义值", Ui.Kind.FILLED) {
                    val v = e.text.toString().toIntOrNull()
                    if (v == null || v < 1 || v > AppSettings.MAX_HZ) {
                        Ui.toast(this, "请输入 1–${AppSettings.MAX_HZ} 之间的数值")
                    } else pick(v)
                }, top = 12)
            }
        }
        return row
    }

    private fun opLabel(v: Int) = if (v == 0) "完全透明" else "$v%"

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
                Ui.add(body, Ui.button(this, "完成", Ui.Kind.FILLED) { dlg.dismiss() }, top = 16)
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

    private fun styleExitPreview(b: BubbleView, pct: Int) {
        val d = Math.round(44f * pct / 100f)
        b.setSizeDp(d)
        b.layoutParams = FrameLayout.LayoutParams(dp(d), dp(d), Gravity.CENTER)
        b.background = BubbleView.look(this, dp(d), false)
    }

    private fun exitPreviewButton(): BubbleView {
        val b = BubbleView(this, IconView.BUBBLE, 44)
        b.tint = Color.WHITE
        styleExitPreview(b, AppSettings.floatScale(this))
        return b
    }

    /** The rows of the "Full screen bubble" section. */
    private fun floatingRows(): List<View> {
        val pcts = (0..100 step 5).toList()
        val rows = ArrayList<View>()
        rows.add(settingsSlider(
            "悬浮球大小", "全屏悬浮球及其展开按钮的尺寸，下次打开画面时生效。",
            (70..150 step 10).toList(), AppSettings.floatScale(this), { "$it%" },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> styleExitPreview(b, v) } }
        ) { AppSettings.setFloatScale(this, it) })
        rows.add(settingsSlider(
            "悬浮球不透明度", "悬浮球及展开按钮的可见度。即使设为完全透明，仍可点击原位置展开控制菜单。下次打开画面时生效。",
            pcts, AppSettings.exitOpacity(this), { opLabel(it) },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> b.alpha = v / 100f } }
        ) { AppSettings.setExitOpacity(this, it) })
        rows.add(settingsSlider(
            "空闲自动淡出", "长时间未触摸后悬浮球自动淡出；展开期间不会淡出，点击原位置仍可展开。",
            listOf(0, 3, 5, 10, 20), AppSettings.exitFadeSecs(this), { if (it == 0) "关闭" else "$it 秒后" }
        ) { AppSettings.setExitFadeSecs(this, it) })
        rows.add(settingsSlider(
            "淡出后不透明度", "悬浮球淡出后的可见度（仅在开启空闲自动淡出时生效）。",
            pcts, AppSettings.exitFadedOpacity(this), { opLabel(it) },
            preview = { val b = exitPreviewButton(); floatPreviewPanel(b) to { v: Int -> b.alpha = v / 100f } }
        ) { AppSettings.setExitFadedOpacity(this, it) })
        rows.add(settingsSlider(
            "自动收起菜单", "展开的按钮组在无操作多久后自动收起。",
            listOf(0, 3, 5, 10, 20, 30), AppSettings.bubbleCollapseSecs(this), { if (it == 0) "从不" else "$it 秒后" }
        ) { AppSettings.setBubbleCollapseSecs(this, it) })
        rows.add(settingsToggle("自动吸附边缘", "开启：松手后自动贴靠左右边缘；关闭：停留在松手的位置。", AppSettings.bubbleSnap(this)) { AppSettings.setBubbleSnap(this, it) })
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
        fun label(v: Int) = if (v < 0) "跟随全局设置（${if (defaultOn) "开" else "关"}）" else if (v == 1) "开" else "关"
        val pill = Ui.text(this, "", 13f, Ui.TEXT, bold = true)
        pill.setPadding(dp(14), dp(7), dp(14), dp(7))
        fun style() {
            val on = (if (value < 0) defaultOn else value == 1)
            pill.text = if (value < 0) (if (defaultOn) "开" else "关") else label(value)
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
            val appFlags = AppSettings.appVdFlags(this, pkg)
            val globalFlags = AppSettings.vdFlags(this)
            val flagsSub = if (appFlags == VdFlags.FOLLOW_GLOBAL) "跟随全局（${VdFlags.shortLabel(globalFlags)}）" else VdFlags.summary(appFlags)
            section("显示", listOf(
                settingsRow(if (isPreset) "方向与分辨率" else "虚拟屏分辨率",
                    "${if (landscape) "横屏" else "竖屏"} · ${sz.first}×${sz.second} · ${sz.third} DPI") {
                    dlg.dismiss()
                    if (isPreset) askOrientation(Apps.App(Apps.label(this, pkg), pkg, null), landscape)
                    else showSizeEditor(
                        Apps.label(this, pkg), "仅针对此应用的分辨率设置，下次启动时生效。",
                        Vd.appCfg(this, pkg) ?: Vd.sizeCfg(this), "使用默认分辨率",
                        onSave = { Vd.setAppCfg(this, pkg, it) },
                        onReset = { Vd.setAppCfg(this, pkg, null) }
                    )
                },
                settingsRow("虚拟屏标志 (Flags)", flagsSub) {
                    dlg.dismiss()
                    showFlagsEditor(
                        "${Apps.label(this, pkg)} · 虚拟屏标志",
                        "仅对此应用生效，下次新建虚拟屏时生效。",
                        AppSettings.appVdFlags(this, pkg),
                        AppSettings.vdFlags(this)
                    ) { AppSettings.setAppVdFlags(this, pkg, it) }
                },
                settingsRefresh(AppSettings.appRefreshRate(this, pkg), AppSettings.refreshRate(this)) { AppSettings.setAppRefreshRate(this, pkg, it) }
            ), "下次启动应用创建虚拟屏时生效。")

            section("自动停止", listOf(
                settingsLimit("低电量停止", Limit.BATTERY, AppSettings.appBattery(this, pkg), AppSettings.autoStopBattery(this)) { AppSettings.setAppBattery(this, pkg, it) },
                settingsLimit("高温停止", Limit.TEMP, AppSettings.appTemp(this, pkg), AppSettings.autoStopTemp(this)) { AppSettings.setAppTemp(this, pkg, it) },
                settingsLimit("定时长停止", Limit.MINUTES, AppSettings.appMinutes(this, pkg), AppSettings.autoStopMinutes(this)) { AppSettings.setAppMinutes(this, pkg, it); refreshTasks() },
                settingsLimit("定点时间停止", Limit.CLOCK, AppSettings.appAt(this, pkg), AppSettings.autoStopAt(this)) { AppSettings.setAppAt(this, pkg, it); Vd.refreshDeadlines(applicationContext); refreshTasks() }
            ))

            val freezeNote = Freezer.status(this, pkg)
            section("省电", listOf(
                settingsToggle("息屏自动暂停",
                    "手机息屏时在虚拟屏顶层覆写黑屏使应用进入后台暂停，亮屏时自动恢复。" +
                        if (freezeNote.isEmpty()) "" else "\n上次记录：$freezeNote",
                    AppSettings.freezeWhenOff(this, pkg)) {
                    AppSettings.setFreezeWhenOff(this, pkg, it)
                    if (!it) { val c = applicationContext; Thread { Freezer.forget(c, pkg) }.start() }
                }
            ))

            section("音频", listOf(
                settingsToggle("静音时允许获取音频焦点",
                    "静音应用默认会被拒绝音频焦点。若该应用因此异常，可开启此项（应用仍静音，但可能会暂停其他应用的声音）。",
                    AppSettings.audioFocus(this, pkg)) {
                    AppSettings.setAudioFocus(this, pkg, it)
                    val c = applicationContext
                    // Apply now if the app is muted and running; otherwise it applies at the next launch.
                    Thread { if (Vd.isMuted(c, pkg) && Vd.liveSessionPkgs(c).contains(pkg)) Vd.setMuted(c, pkg, true) }.start()
                }
            ))

            section("预览界面", listOf(
                settingsToggle("全屏打开预览", "画面铺满整个屏幕，通过悬浮球展开控制项。", AppSettings.fullscreen(this, pkg)) { AppSettings.setFullscreen(this, pkg, it) },
                settingsToggle("允许触控输入", "关闭后预览界面变为只读观察模式（忽略点击），键盘仍可使用。", AppSettings.touchInput(this, pkg)) { AppSettings.setTouchInput(this, pkg, it) },
                settingsToggle("显示实时帧率 (FPS)", "在顶部栏显示帧率标签；全屏模式下显示为可拖动的悬浮计数器（开启内存与 CPU 显示时会一并展示）。", AppSettings.showFps(this, pkg)) { AppSettings.setShowFps(this, pkg, it) },
                settingsTri("屏蔽自动弹出键盘", "仅在点击预览界面的键盘按钮时才弹出输入法。",
                    AppSettings.appSuppressKeyboard(this, pkg), AppSettings.suppressKeyboard(this)) { AppSettings.setAppSuppressKeyboard(this, pkg, it) },
                settingsTri("返回手势控制虚拟屏应用", "在预览界面侧滑返回时将返回键发送给虚拟屏内的应用。",
                    AppSettings.appBackGesture(this, pkg), AppSettings.backGesture(this)) { AppSettings.setAppBackGesture(this, pkg, it) }
            ), "下次打开预览界面时生效。")
        }
    }

    private fun showVdNameEditor() {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "虚拟屏名称", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "部分脚本会按名称白名单识别虚拟屏（如 Shizuku_VD_ 或 VD）。以 _ 结尾的名称会自动追加时间戳，避免重名。", 13f, Ui.MUTED), top = 4)

            var cur = AppSettings.vdName(this)
            val input = EditText(this)
            input.hint = "例如 Shizuku_VD_ 或 VD"
            input.isSingleLine = true
            Ui.styleInput(this, input)
            input.setText(cur)

            val presets = listOf(
                Triple("Shizuku_VD_", "VirtualDisplay / 姬塔兼容（默认）", "自动生成 Shizuku_VD_<时间戳>"),
                Triple("VD", "屏幕分身兼容", "固定名称为 VD"),
                Triple("HiderLab", "PocketScreen 原版名称", "原版默认名称 HiderLab"),
            )
            val presetBox = LinearLayout(this)
            presetBox.orientation = LinearLayout.VERTICAL
            Ui.add(body, presetBox, top = 12)

            lateinit var renderNamePresets: () -> Unit
            renderNamePresets = {
                presetBox.removeAllViews()
                Ui.group(presetBox, presets.map { (v, title, desc) ->
                    val ck = if (cur == v) IconView(this, IconView.CHECK, 24, false).also { it.tint = Ui.ACCENT } else null
                    settingRowBase("$title ($v)", desc, ck).apply {
                        setOnClickListener {
                            cur = v
                            input.setText(v)
                            input.setSelection(v.length)
                            renderNamePresets()
                        }
                    }
                })
            }
            renderNamePresets()

            Ui.add(body, Ui.text(this, "自定义名称或前缀", 12f, Ui.MUTED), top = 14)
            Ui.add(body, input, top = 6)

            Ui.add(body, Ui.button(this, "保存", Ui.Kind.FILLED) {
                val v = input.text.toString().trim()
                if (v.isEmpty()) {
                    Ui.toast(this, "名称不能为空")
                    return@button
                }
                AppSettings.setVdName(this, v)
                Ui.toast(this, "新建虚拟屏名称已设为：$v")
                dlg.dismiss()
            }, top = 14)
            Ui.add(body, Ui.button(this, "恢复默认 (Shizuku_VD_)", Ui.Kind.TEXT) {
                AppSettings.setVdName(this, AppSettings.DEFAULT_VD_NAME)
                dlg.dismiss()
            }, top = 0)
        }
    }

    private fun showSettings() {
        Ui.sheet(this, 0.85f) { body, dlg ->
            body.addView(Ui.text(this, "设置", 22f, Ui.TEXT, bold = true))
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
            section("常规", listOf(
                settingsRow("默认分辨率与 DPI", "竖屏 ${p.first}×${p.second} · ${p.third} DPI") {
                    dlg.dismiss(); showDisplaySettings()
                },
                settingsRow("虚拟屏标志 (Flags)", VdFlags.summary(AppSettings.vdFlags(this))) {
                    dlg.dismiss()
                    showFlagsEditor(
                        "虚拟屏标志 (Flags)",
                        "控制创建虚拟屏时传给系统的 VirtualDisplay 标志位。可切换预设或自由勾选细项以适配脚本与游戏。",
                        AppSettings.vdFlags(this),
                        null
                    ) { AppSettings.setVdFlags(this, it) }
                },
                settingsRow("虚拟屏名称", "当前：${AppSettings.vdName(this)}（以 _ 结尾自动追加时间戳）") {
                    dlg.dismiss()
                    showVdNameEditor()
                },
                settingsRefresh(AppSettings.refreshRate(this), null) { AppSettings.setRefreshRate(this, it) },
                settingsRow("恢复所有应用声音", "取消全部已静音应用的静音状态") {
                    bg {
                        log(Vd.restoreAllAudio(applicationContext))
                        runOnUiThread { refreshTasks() }
                    }
                    Ui.toast(this, "已恢复所有应用声音")
                }
            ))
            section("默认自动停止规则", listOf(
                settingsLimit("低电量停止", Limit.BATTERY, AppSettings.autoStopBattery(this), null) { AppSettings.setAutoStopBattery(this, it) },
                settingsLimit("高温停止", Limit.TEMP, AppSettings.autoStopTemp(this), null) { AppSettings.setAutoStopTemp(this, it) },
                settingsLimit("定时长停止", Limit.MINUTES, AppSettings.autoStopMinutes(this), null) { AppSettings.setAutoStopMinutes(this, it); refreshTasks() },
                settingsLimit("定点时间停止", Limit.CLOCK, AppSettings.autoStopAt(this), null) { AppSettings.setAutoStopAt(this, it); Vd.refreshDeadlines(applicationContext); refreshTasks() }
            ), "未单独配置的应用将套用这里的默认规则，也可在单个应用的 ⋮ 菜单里独立设定。触发后将关闭应用并销毁其虚拟屏。低电量规则仅在未充电时生效；高温规则按电池温度判断，充电时同样生效。")
            section("行为", listOf(
                settingsToggle("显示内存与 CPU 占用", "在正在运行的应用卡片上实时显示资源占用，关闭可略微加快刷新。", AppSettings.showStats(this)) {
                    AppSettings.setShowStats(this, it)
                    // Shown or removed right away, not after the next refresh.
                    if (it) startStats() else { stopStats(); statsCache = emptyMap() }
                    rerender()
                },
                settingsToggle("显示触摸点", "在预览界面触摸的位置显示圆点反馈。", AppSettings.showTaps(this)) {
                    AppSettings.setShowTaps(this, it)
                },
                settingsToggle("启动前弹窗确认", "点击快捷启动或重新启动按钮前先弹窗确认。", AppSettings.confirmLaunch(this)) {
                    AppSettings.setConfirmLaunch(this, it)
                },
                settingsToggle("停止应用前弹窗确认", "在菜单中点击停止应用时先弹窗确认。", AppSettings.confirmStop(this)) {
                    AppSettings.setConfirmStop(this, it)
                },
                settingsToggle("返回手势控制应用", "开启：预览界面的返回手势发送给虚拟屏应用；关闭：忽略返回手势。", AppSettings.backGesture(this)) {
                    AppSettings.setBackGesture(this, it)
                },
                settingsToggle("在最近任务中隐藏", "从虚拟屏启动的应用不显示在系统最近任务列表中，下次启动生效。", AppSettings.hideFromRecents(this)) {
                    AppSettings.setHideFromRecents(this, it)
                },
                settingsToggle("屏蔽自动弹出键盘", "仅在点击预览界面的键盘按钮时弹出系统输入法。", AppSettings.suppressKeyboard(this)) {
                    AppSettings.setSuppressKeyboard(this, it)
                },
                settingsToggle("预览界面锁定方向", "保持预览方向与虚拟屏一致，翻转手机时不自动旋转，下次打开预览生效。", AppSettings.lockRotation(this)) {
                    AppSettings.setLockRotation(this, it)
                }
            ))
            section("全屏悬浮球", floatingRows(), "可在预览界面任意拖动悬浮球，横屏与竖屏会分别记住各自位置。")
            section("更新", listOf(
                settingsRow("检查更新", "当前版本 $versionName") { checkUpdatesNow() },
                settingsToggle("自动检查更新", "每天最多检查两次 GitHub 新版本。", Updater.autoEnabled(this)) {
                    Updater.setAutoEnabled(this, it)
                }
            ))
            // Debug log: file only, off by default, never shown on screen.
            val dbgBox = LinearLayout(this)
            dbgBox.orientation = LinearLayout.VERTICAL
            fun showDbgRows(on: Boolean) { dbgBox.visibility = if (on) View.VISIBLE else View.GONE }
            section("调试", listOf(
                settingsRow("查看全部副屏系统诊断", "读取系统所有副屏的 state、flags、DisplayInfo 与 SurfaceFlinger 信息") {
                    dlg.dismiss()
                    showDisplayDiagSheet(-1)
                },
                settingsToggle("调试日志", "将运行与虚拟屏创建日志写入本地文件，默认关闭。", Debug.enabled(this)) {
                    Debug.setEnabled(this, it)
                    showDbgRows(it)
                }
            ))
            Ui.add(col, dbgBox, top = 8)
            Ui.group(dbgBox, listOf(
                settingsRow("分享日志文件", "以文本形式导出已保存的日志") {
                    val t = Debug.text(this)
                    if (t.isEmpty()) {
                        Ui.toast(this, "当前日志为空")
                    } else {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "PocketScreen 调试日志")
                            .putExtra(Intent.EXTRA_TEXT, t.takeLast(200_000))
                        startActivity(Intent.createChooser(i, "分享日志"))
                    }
                },
                settingsRow("清空日志文件", "删除已保存的所有调试日志") {
                    Debug.clear(this)
                    Ui.toast(this, "日志已清空")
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
        if (d.w != w || d.h != h || (d.dpi > 0 && d.dpi != dpi)) out.add("分辨率")
        if (d.fps != Vd.refreshFor(this, pkg)) out.add("刷新率")
        if (d.landscape != landscape) out.add("方向")
        val wantFlags = Vd.flagsFor(this, pkg)
        if (wantFlags >= 0 && d.flags >= 0 && d.flags != wantFlags) out.add("虚拟屏标志")
        return out
    }

    private fun confirmRelaunch(pkg: String, landscape: Boolean, changes: List<String>) {
        val name = Apps.label(this, pkg)
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "重新启动 $name？", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "$name 已在运行，但${changes.joinToString("、")}设置已更改。重新启动将先关闭应用并按新设置重新创建虚拟屏。", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "重新启动", Ui.Kind.DANGER) {
                dlg.dismiss()
                bg {
                    Vd.stopAppAndDisplay(applicationContext, pkg)
                    runOnUiThread { launchApp(pkg, landscape) }
                }
            }, top = 16)
            Ui.add(body, Ui.button(this, "保持运行", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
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
            body.addView(Ui.text(this, "停止 ${Apps.label(this, pkg)}？", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "这将强制关闭该应用，未保存的数据可能会丢失。", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "停止", Ui.Kind.DANGER) {
                dlg.dismiss()
                stopAppNow(pkg)
            }, top = 16)
            Ui.add(body, Ui.button(this, "取消", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }

    private fun confirmStopAll() {
        Ui.sheet(this) { body, dlg ->
            body.addView(Ui.text(this, "停止全部应用？", 22f, Ui.TEXT, bold = true))
            Ui.add(body, Ui.text(this, "这将关闭虚拟屏中的所有应用并销毁所有虚拟屏。", 14f, Ui.MUTED), top = 4)
            Ui.add(body, Ui.button(this, "全部停止", Ui.Kind.DANGER) {
                dlg.dismiss()
                bg { Vd.stopAll(applicationContext) }
            }, top = 16)
            Ui.add(body, Ui.button(this, "取消", Ui.Kind.TEXT) { dlg.dismiss() }, top = 4)
        }
    }
}
