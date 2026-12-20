package com.hiderlab.vd

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArrayList

/** App-side connection to the Shizuku service. Shared by the UI, viewer and notification. */
object Vd {
    /**
     * Orientation each display was asked for. The shape alone can't tell a square display (a custom
     * 240x240, say) from a portrait one, so what was requested at creation is remembered here.
     */
    private val requestedLandscape = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    data class Disp(val id: Int, val w: Int, val h: Int, val dpi: Int = 0, val fps: Int = 0, val flags: Int = -1) {
        val landscape: Boolean get() = if (w != h) w > h else requestedLandscape[id] == true
        val label: String get() = "#$id ${if (landscape) "横屏" else "竖屏"} ${w}x$h"
    }

    private const val LAUNCH_FLAGS = 0x10000000 // FLAG_ACTIVITY_NEW_TASK only, so the task can appear in Recents

    @Volatile var service: IVdService? = null
    @Volatile var displays: List<Disp> = emptyList()
    @Volatile var inputError = ""
    @Volatile var lastCreateError = ""
    @Volatile var lastCreateNote = ""
    @Volatile private var binding = false
    @Volatile private var bindStarted = 0L

    val listeners = CopyOnWriteArrayList<Runnable>()
    @Volatile var logSink: ((String) -> Unit)? = null

    fun log(s: String) { Debug.write(s); logSink?.invoke(s) }
    fun changed() { listeners.forEach { try { it.run() } catch (_: Throwable) {} } }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = IVdService.Stub.asInterface(binder)
            binding = false
            log("Service connected")
            Thread { refreshInfo(); changed() }.start()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            binding = false
            displays = emptyList()
            log("Service disconnected")
            changed()
        }
    }

    fun shizukuRunning(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
    fun permitted(): Boolean = shizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun connect(ctx: Context, force: Boolean = false) {
        if (force) binding = false
        // A bind that Shizuku never answered must not block every later attempt for good.
        if (binding && System.currentTimeMillis() - bindStarted > 15_000L) binding = false
        if (service != null || binding || !permitted()) return
        binding = true
        bindStarted = System.currentTimeMillis()
        val code = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
        val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, VdService::class.java.name))
            .daemon(true)
            .processNameSuffix("vd")
            .version(code)
        Shizuku.bindUserService(args, conn)
        log("Connecting...")
    }

    /** Connects if needed and waits up to [ms] for the service. False when Shizuku isn't usable or didn't answer. */
    fun awaitService(ctx: Context, ms: Long): Boolean {
        if (service != null) return true
        if (!permitted()) return false
        val end = System.currentTimeMillis() + ms
        while (service == null && System.currentTimeMillis() < end) {
            connect(ctx)
            try { Thread.sleep(250) } catch (_: InterruptedException) { break }
        }
        return service != null
    }

    private fun onDozeAllowlist(pkg: String): Boolean =
        exec("cmd deviceidle whitelist").lines().any { it.trim().split(",").getOrNull(1) == pkg }

    /**
     * Keeps Android from putting PocketScreen to sleep. The limit checks have to keep running all night, but
     * in Doze (screen off, phone still) Android ignores wake locks and holds alarms back, so a check could
     * start and then stall until the phone was picked up. An app on the Doze allowlist is not held back.
     * Needs only Shizuku, so there is nothing to set up by hand. True once the allowlist shows the app.
     */
    fun exemptFromDoze(ctx: Context): Boolean {
        val me = ctx.packageName
        if (!Regex("[A-Za-z0-9_.]+").matches(me)) return false
        if (!onDozeAllowlist(me)) exec("cmd deviceidle whitelist +$me")
        exec("cmd appops set $me RUN_ANY_IN_BACKGROUND allow")
        exec("cmd appops set $me RUN_IN_BACKGROUND allow")
        exec("am set-standby-bucket $me active")
        val ok = onDozeAllowlist(me)
        log("Doze allowlist: ${if (ok) "on" else "not on"}")
        return ok
    }

    /** Apps PocketScreen started that are still running, whether or not a scan of the displays shows them. */
    fun liveSessionPkgs(ctx: Context): List<String> =
        if (service == null) emptyList() else sessionPrefs(ctx).all.filter { it.value is Long }.keys.filter { alive(it) }

    fun display(id: Int): Disp? = displays.firstOrNull { it.id == id }

    /** Reads the display list from the service (it may already have displays from an earlier session). */
    fun refreshInfo() {
        val s = service ?: return
        try {
            val parts = s.info().split("#", limit = 2)
            displays = parts[0].split(";").mapNotNull {
                val p = it.split(",")
                if (p.size >= 3) {
                    val id = p[0].toIntOrNull(); val w = p[1].toIntOrNull(); val h = p[2].toIntOrNull()
                    val dpi = p.getOrNull(3)?.toIntOrNull() ?: 0
                    val fps = p.getOrNull(4)?.toIntOrNull() ?: 0
                    val flags = p.getOrNull(5)?.toIntOrNull() ?: -1
                    if (id != null && w != null && h != null) Disp(id, w, h, dpi, fps, flags) else null
                } else null
            }
            inputError = parts.getOrElse(1) { "" }
        } catch (t: Throwable) { log("info failed: $t") }
    }

    fun exec(cmd: String): String = try { service?.exec(cmd) ?: "ERR: not connected" } catch (t: Throwable) { "ERR: $t" }

    fun displayDiag(id: Int = -1): String = try { service?.displayDiag(id) ?: "ERR: 服务未连接" } catch (t: Throwable) { "ERR: $t" }

    fun tasks(display: Int): List<Pair<Int, String>> {
        val raw = try { service?.tasksOn(display) ?: "" } catch (t: Throwable) { "" }
        if (raw.startsWith("ERR")) { log(raw); return emptyList() }
        return raw.lines().mapNotNull {
            val p = it.split("|")
            if (p.size >= 2) p[0].toIntOrNull()?.let { id ->
                if (p.size >= 3 && p[2].isNotBlank()) procNames[p[1]] = p[2]
                id to p[1]
            } else null
        }
    }

    /** The process name each app was last seen running under, when it differs from its package name. */
    private val procNames = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Whether any process of [pkg] is running: the main one, a ":something" one, or one the app gave a
     * different name. Counts as running when that can't be told.
     */
    fun alive(pkg: String): Boolean {
        fun up(name: String): Boolean? {
            val o = exec("pidof $name").trim()
            return if (o.startsWith("ERR")) null else o.firstOrNull()?.isDigit() == true
        }
        val main = up(pkg)
        if (main != false) return true
        val proc = procNames[pkg]
        if (proc != null && proc != pkg && up(proc) == true) return true
        val ps = exec("ps -A -o NAME | grep -E '^${pkg.replace(".", "\\.")}(:|\$)'").trim()
        return ps.isNotEmpty() && !ps.startsWith("ERR")
    }

    // ---- per-app mute ----

    private fun mutePrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("mute", Context.MODE_PRIVATE)

    /** Apps the user wants muted whenever they run on a hidden display. Saved on the phone. */
    fun mutedApps(ctx: Context): Set<String> = mutePrefs(ctx).getStringSet("pkgs", emptySet()) ?: emptySet()

    fun isMuted(ctx: Context, pkg: String): Boolean = pkg in mutedApps(ctx)

    /** Remembers the choice only. It is applied to the app the next time it is launched. */
    fun setMutedPref(ctx: Context, pkg: String, muted: Boolean) {
        val s = HashSet(mutedApps(ctx))
        if (muted) s.add(pkg) else s.remove(pkg)
        mutePrefs(ctx).edit().putStringSet("pkgs", s).apply()
    }

    /**
     * Turns the app's sound off or on right now, using the PLAY_AUDIO app-op (the same switch
     * that "mute this app" tools use) and the TAKE_AUDIO_FOCUS one, so it can't pause other apps' audio. Returns the shell output for the log.
     */
    private fun applyAudio(pkg: String, muted: Boolean, allowFocus: Boolean = false): String {
        val set = exec("cmd appops set $pkg PLAY_AUDIO ${if (muted) "deny" else "allow"}")
        // A muted app must also not take audio focus: otherwise it still pauses the music or video that is
        // playing in another app, even though it makes no sound itself. "ignore" makes the request come back as
        // plainly refused. "deny" makes Android throw an error into the app on every request, and some apps
        // that retry on errors then stutter badly. Per-app "Allow audio focus while muted" (allowFocus) grants it instead, for apps that misbehave when refused; that app can then pause other apps' audio. Unmuted apps get both set to \"allow\", not \"default\": on newer Android the default can leave a background app silent, and that stuck even outside PocketScreen.
        exec("cmd appops set $pkg TAKE_AUDIO_FOCUS ${if (muted) (if (allowFocus) "allow" else "ignore") else "allow"}")
        val now = exec("cmd appops get $pkg PLAY_AUDIO").trim()
        val focus = exec("cmd appops get $pkg TAKE_AUDIO_FOCUS").trim()
        return (set.trim() + "\n" + now + "\n" + focus).trim()
    }

    /** Saves the choice and applies it to the running app. */
    fun setMuted(ctx: Context, pkg: String, muted: Boolean): String {
        setMutedPref(ctx, pkg, muted)
        return applyAudio(pkg, muted, AppSettings.audioFocus(ctx, pkg))
    }

    /**
     * The mute is a system-wide setting for the app, so when the app stops running here we hand its
     * sound back; otherwise it would stay silent on the main screen too. The choice itself is kept
     * and is applied again on the next launch.
     */
    private fun restoreAudio(ctx: Context, pkg: String) {
        if (isMuted(ctx, pkg)) applyAudio(pkg, false)
    }

    /** Gives sound back to every muted app and clears the saved choice, so the mute icons show it too. */
    fun restoreAllAudio(ctx: Context): String =
        mutedApps(ctx).toList().joinToString("\n") { "$it: " + setMuted(ctx, it, false).lines().lastOrNull().orEmpty() }
            .ifEmpty { "没有已静音的应用。" }

    /** Re-applies the saved sound state; used shortly after launch, once the app's process exists. */
    fun syncAudio(ctx: Context, pkg: String): String = if (isMuted(ctx, pkg)) applyAudio(pkg, true, AppSettings.audioFocus(ctx, pkg)) else ""

    /** The tasks [pkg] has on the hidden displays right now, so they can be taken out of Recents once it is stopped. */
    private fun taskIdsOf(pkgs: Collection<String>): List<Int> = try {
        displays.flatMap { d -> tasks(d.id).filter { it.second in pkgs }.map { it.first } }.distinct()
    } catch (_: Throwable) { emptyList() }

    /**
     * Takes the stopped apps' tasks out of Recents. Apps opened from inside an app on the display start tasks of their own
     * that Android doesn't hide, so they would stay in Recents after the app is gone. Only done while "Hide apps from Recents" is on.
     */
    private fun forgetTasks(ctx: Context, ids: Collection<Int>) {
        if (ids.isEmpty() || !AppSettings.hideFromRecents(ctx)) return
        val r = try { service?.removeTasks(ids.joinToString(",")) ?: "" } catch (t: Throwable) { "ERR: $t" }
        if (r.startsWith("ERR")) log("Recents cleanup: $r")
    }

    /** Force-stops an app and returns its sound to normal. */
    fun stopApp(ctx: Context, pkg: String): String {
        val r = exec("am force-stop $pkg")
        try { Freezer.forget(ctx, pkg) } catch (_: Throwable) {} // drop its "frozen" record
        restoreAudio(ctx, pkg)
        clearSession(ctx, pkg)
        return r
    }

    /**
     * Force-stops an app, then removes its display. The display is removed even if the app's task
     * lingers for a moment; it is only kept when a different app is still running on it.
     */
    fun stopAppAndDisplay(ctx: Context, pkg: String): String {
        val id = displayOf(pkg)
        val leftovers = taskIdsOf(listOf(pkg))
        // Killing an app while its window is still on the hidden display leaves the phone's navigation gestures
        // frozen for about 5 s afterwards. So when nothing else runs on the display, remove it first, which
        // closes the app's windows cleanly, and only then force-stop the app.
        if (id != null && tasks(id).none { it.second != pkg && it.second != ctx.packageName }) {
            ParkActivity.finishAll()
            try { service?.releaseDisplay(id) } catch (_: Throwable) {}
            val first = stopApp(ctx, pkg)
            forgetTasks(ctx, leftovers)
            refreshInfo()
            stopHostIfIdle(ctx)
            changed()
            return first
        }
        var r = stopApp(ctx, pkg)
        if (id != null) {
            var tries = 0
            while (tries < 30 && tasks(id).any { it.second == pkg }) {
                Thread.sleep(100); tries++
                if (tries == 15) r = exec("am force-stop $pkg") // still there after 1.5 s: ask again
            }
            // Our own black screen (see ParkActivity) is not another app: without this, an app stopped while
            // paused would leave its display behind.
            if (tasks(id).none { it.second != pkg && it.second != ctx.packageName }) { ParkActivity.finishAll(); releaseOnly(ctx, id) }
        }
        forgetTasks(ctx, leftovers)
        return r
    }

    // ---- memory and CPU ----

    data class Stat(val memMb: Int?, val cpu: Double?, val fps: Int? = null)

    fun memText(s: Stat?) = s?.memMb?.let { "$it MB 内存" } ?: "– MB 内存"
    fun cpuText(s: Stat?) = s?.cpu?.let { "${if (it < 10) String.format("%.1f", it) else it.toInt().toString()}% CPU" } ?: "–% CPU"

    fun fpsText(s: Stat?) = s?.fps?.let { "$it FPS" } ?: "– FPS"

    /**
     * Memory and CPU as above, plus the frames per second of the apps in [fpsPkgs]. The frame rates are read in parallel
     * with memory and CPU and never hold them up for more than half a second (the last reading is used then).
     */
    fun appStats(pkgs: List<String>, fpsPkgs: Collection<String>): Map<String, Stat> {
        val jobs = fpsPkgs.associateWith { p -> fpsPool.submit(java.util.concurrent.Callable<Int?> { fpsOf(p) }) }
        val res = HashMap<String, Stat>(appStats(pkgs))
        if (jobs.isNotEmpty()) {
            val deadline = System.nanoTime() + 500_000_000L
            for ((p, job) in jobs) {
                val f: Int? = try {
                    job.get(maxOf(0L, deadline - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS)
                } catch (_: java.util.concurrent.TimeoutException) { fpsStates[p]?.fps } catch (_: Throwable) { null }
                res[p] = (res[p] ?: Stat(null, null)).copy(fps = f)
            }
        }
        return res
    }

    // ---- frames per second ----

    private class FpsState { @Volatile var fps: Int? = null; var layer: String? = null; var checked = 0L; var at = 0L }
    private val fpsStates = java.util.concurrent.ConcurrentHashMap<String, FpsState>()
    private val fpsPool: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newCachedThreadPool(
        java.util.concurrent.ThreadFactory { r -> Thread(r, "vd-fps").also { it.isDaemon = true } })
    private val wsRe = Regex("\\s+")

    /**
     * Frames per second from a layer's frame times (`dumpsys SurfaceFlinger --latency`, oldest first, [t0] = the time just
     * before it was read): the frames of the last second. Null when there are no times to read at all.
     */
    private fun fpsFromLatency(out: String, t0: Long): Int? {
        // Per frame: when the app wanted it shown and when it was shown (nanoseconds). The first line is the screen's refresh period.
        val wanted = ArrayList<Long>()
        val shown = ArrayList<Long>()
        for (line in out.lineSequence()) {
            val f = line.trim().split(wsRe)
            if (f.size < 2) continue
            f[0].toLongOrNull()?.let { if (it > 0L && it < Long.MAX_VALUE / 2) wanted.add(it) }
            f[1].toLongOrNull()?.let { if (it > 0L && it < Long.MAX_VALUE / 2) shown.add(it) } // a frame not shown yet carries a huge placeholder
        }
        // "Shown" is the exact one; if the system doesn't fill it in, "wanted" does.
        val times = if (shown.size >= 2) shown else wanted
        if (times.size < 2) return null
        var newest = 0L
        for (t in times) if (t > newest) newest = t
        // Frames still coming in: the second ends at the newest frame, so a steady 60 Hz app reads 60 and not 59 or 61.
        // Frames stopped: the second ends now, so the number falls away as the frames age out.
        val anchor = if (t0 - newest < 250_000_000L) newest else t0
        val from = anchor - 1_000_000_000L
        var n = 0
        var first = Long.MAX_VALUE
        for (t in times) if (t > from && t <= anchor) { n++; if (t < first) first = t }
        if (anchor == newest && n >= 4) {
            val span = newest - first
            if (span > 0L) return Math.round((n - 1) * 1e9 / span).toInt()
        }
        return n
    }

    // Newer Android prints each layer as "RequestedLayerState{<name>#<id> parentId=.. z=.. layerStack=..}"; older just the name.
    // Only the name works as an argument of the frame-time command.
    private val layerLineRe = Regex("^RequestedLayerState\\{(.*?#\\d+)(?= parentId=| relativeParentId=| mirrorId=| !handle| z=| layerStack=|\\}$)")
    private fun layerNameOf(line: String): String {
        val t = line.trim()
        return layerLineRe.find(t)?.groupValues?.get(1) ?: t
    }

    /** The layers that carry [pkg]'s picture, best guesses first: a game's SurfaceView, then its other buffer layers. */
    private fun layerNamesFor(pkg: String): List<String> {
        val out = exec("dumpsys SurfaceFlinger --list | grep -F \"$pkg\"")
        if (out.startsWith("ERR")) return emptyList()
        val names = out.lines().map { layerNameOf(it) }.filter { it.isNotEmpty() && pkg in it }
        if (names.isEmpty()) log("fps: $pkg: no layer in list: " + out.take(300).replace('\n', ' '))
        return (names.filter { "SurfaceView" in it } +
            names.filter { "SurfaceView" !in it && "(BLAST)" in it } +
            names.filter { "SurfaceView" !in it && "(BLAST)" !in it && '/' in it }).distinct().take(6)
    }

    /** All the frame times the system keeps for one layer (the newest ~127), two columns only so they fit the helper's output limit. */
    private fun latencyOf(layer: String): String =
        exec("dumpsys SurfaceFlinger --latency '" + layer.replace("'", "'\\''") + "' | cut -f1,2")

    /**
     * How many frames per second [pkg] is putting on screen, or null when that can't be read. Sampled at most every
     * 0.7 s per app. The right layer is looked for at the start, again every 10 s (an app can start drawing somewhere
     * else) and right away when the one in use disappears (the app was restarted).
     */
    fun fpsOf(pkg: String): Int? {
        val st = fpsStates.getOrPut(pkg) { FpsState() }
        synchronized(st) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - st.at < 700L) return st.fps
            st.at = now
            try {
                val layer = st.layer
                var f: Int? = null
                var resolve = layer == null && now - st.checked > 2500L
                if (layer != null) {
                    if (now - st.checked > 10_000L) resolve = true
                    else {
                        val t0 = System.nanoTime()
                        f = fpsFromLatency(latencyOf(layer), t0)
                        if (f == null && now - st.checked > 1000L) resolve = true
                    }
                }
                if (resolve) {
                    st.checked = now
                    val names = layerNamesFor(pkg)
                    val t0 = System.nanoTime()
                    val jobs = names.map { n -> fpsPool.submit(java.util.concurrent.Callable<Int?> { fpsFromLatency(latencyOf(n), t0) }) }
                    var best = -1
                    var bestLayer: String? = null
                    for ((i, job) in jobs.withIndex()) {
                        val v = (try { job.get(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Throwable) { null }) ?: continue
                        if (v > best) { best = v; bestLayer = names[i] }
                    }
                    st.layer = bestLayer
                    f = if (bestLayer != null) best else null
                    log("fps: $pkg: " + (if (bestLayer != null) "$best from $bestLayer" else "no frame times in ${names.size} layers"))
                }
                st.fps = f
            } catch (_: Throwable) { st.fps = null }
            return st.fps
        }
    }

    private val statPrev = HashMap<String, Long>()
    private var statPrevTotal = 0L

    /**
     * Memory and current CPU use of each package, read by the helper straight from /proc (a few tiny files, no
     * dumpsys). CPU is the app's share of the whole CPU since the previous call, so the first call has none.
     * Memory is PSS when the phone allows reading it, otherwise resident memory (a little higher). Missing values are null.
     */
    @Synchronized
    fun appStats(pkgs: List<String>): Map<String, Stat> {
        if (pkgs.isEmpty()) return emptyMap()
        val spec = pkgs.joinToString(",") { p -> procNames[p]?.takeIf { it != p }?.let { "$p|$it" } ?: p }
        val raw = try { service?.appStats(spec) } catch (_: Throwable) { null } ?: return emptyMap()
        if (raw.startsWith("ERR")) return emptyMap()
        val lines = raw.lines()
        val total = lines.firstOrNull()?.removePrefix("T:")?.trim()?.toLongOrNull() ?: return emptyMap()
        val dTotal = total - statPrevTotal
        val res = HashMap<String, Stat>()
        for (l in lines.drop(1)) {
            val f = l.split("|")
            if (f.size < 4) continue
            val pkg = f[0]
            val jiff = f[1].toLongOrNull() ?: continue
            val rss = f[2].toLongOrNull() ?: -1L
            val pss = f[3].toLongOrNull() ?: -1L
            val kb = if (pss > 0) pss else rss
            val prev = statPrev[pkg]
            val cpu = if (prev != null && statPrevTotal > 0 && dTotal > 0) ((jiff - prev).coerceAtLeast(0L) * 100.0 / dTotal).coerceIn(0.0, 100.0) else null
            statPrev[pkg] = jiff
            res[pkg] = Stat(if (kb > 0) (kb / 1024).toInt() else null, cpu)
        }
        statPrevTotal = total
        statPrev.keys.retainAll(res.keys)
        return res
    }

    // ---- quick launch presets ----

    private fun presetPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("presets", Context.MODE_PRIVATE)

    /** Saved apps for one-tap launch: package and orientation, in the order they were saved. */
    fun presets(ctx: Context): List<Pair<String, Boolean>> =
        (presetPrefs(ctx).getString("list", "") ?: "").lines().mapNotNull {
            val p = it.split("|")
            if (p.size == 2 && p[0].isNotEmpty()) p[0] to (p[1] == "1") else null
        }

    fun presetOf(ctx: Context, pkg: String): Boolean? = presets(ctx).firstOrNull { it.first == pkg }?.second

    private fun writePresets(ctx: Context, l: List<Pair<String, Boolean>>) {
        presetPrefs(ctx).edit().putString("list", l.joinToString("\n") { "${it.first}|${if (it.second) 1 else 0}" }).apply()
    }

    fun savePreset(ctx: Context, pkg: String, landscape: Boolean) {
        val l = presets(ctx).toMutableList()
        val i = l.indexOfFirst { it.first == pkg }
        if (i >= 0) l[i] = pkg to landscape else l.add(pkg to landscape)
        writePresets(ctx, l)
    }

    fun removePreset(ctx: Context, pkg: String) { writePresets(ctx, presets(ctx).filter { it.first != pkg }) }

    /** Why launching [pkg] on a hidden display is risky, or null for an ordinary app. */
    fun sensitiveReason(ctx: Context, pkg: String): String? {
        if (pkg == ctx.packageName) return "PocketScreen 自身"
        if (pkg.startsWith("io.github.alreadynoob.pocketscreen") || pkg.startsWith("com.hiderlab.vd") ||
            Apps.label(ctx, pkg).startsWith("PocketScreen", ignoreCase = true)) return "另一个 PocketScreen 副本或版本"
        when (pkg) {
            "com.android.systemui" -> return "Android 系统界面组件（状态栏与导航栏）"
            "com.android.settings" -> return "手机系统设置应用"
            "android" -> return "Android 系统核心组件"
        }
        try {
            val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            if (ctx.packageManager.queryIntentActivities(home, 0).any { it.activityInfo.packageName == pkg }) return "手机桌面（启动器）"
        } catch (_: Throwable) {}
        return null
    }

    // ---- uninstalled apps ----

    /**
     * Whether [pkg] is installed. The shell is asked too, because our own view of the apps is limited. When that can't
     * be told (not connected, an odd answer) it counts as installed, so nothing is removed by mistake.
     */
    fun installed(ctx: Context, pkg: String): Boolean {
        try {
            ctx.packageManager.getApplicationInfo(pkg, 0)
            return true
        } catch (_: PackageManager.NameNotFoundException) {
        } catch (_: Throwable) { return true }
        if (service == null) return true
        return exec("pm path $pkg").trim().isNotEmpty() // an app that isn't installed prints nothing
    }

    private val missingSince = HashMap<String, Long>()

    /** How long [pkg] has been seen uninstalled, in ms (0 the first time it is seen), or -1 while it is installed. */
    @Synchronized fun missingFor(ctx: Context, pkg: String): Long {
        if (installed(ctx, pkg)) { missingSince.remove(pkg); return -1L }
        val now = System.currentTimeMillis()
        return now - missingSince.getOrPut(pkg) { now }
    }

    /** Removes everything saved for an app that is gone: its Quick launch entry, how it ended, its timers and its own settings. Saved macros stay. */
    fun forgetApp(ctx: Context, pkg: String) {
        removePreset(ctx, pkg)
        clearCrash(ctx, pkg)
        clearAutoStop(ctx, pkg)
        clearSession(ctx, pkg)
        orientPrefs(ctx).edit().remove(pkg).apply()
        setAppCfg(ctx, pkg, null)
        if (pkg in mutedApps(ctx)) setMutedPref(ctx, pkg, false)
        AppSettings.forgetApp(ctx, pkg)
        log("Removed what was saved for the uninstalled app $pkg")
    }

    /**
     * Forgets every saved app that is no longer installed. Asks twice, a few seconds apart, so an app that is only
     * being updated (it is briefly missing then) is left alone. Slow: not for the main thread. True if anything was removed.
     */
    fun forgetMissing(ctx: Context): Boolean {
        fun saved(): Set<String> {
            val s = LinkedHashSet<String>()
            presets(ctx).forEach { s.add(it.first) }
            crashes(ctx).forEach { s.add(it.pkg) }
            autoStops(ctx).forEach { s.add(it.pkg) }
            sessionPrefs(ctx).all.keys.forEach { s.add(it) }
            return s
        }
        var gone = saved().filter { !installed(ctx, it) }
        if (gone.isEmpty()) return false
        try { Thread.sleep(5_000L) } catch (_: InterruptedException) {}
        gone = gone.filter { !installed(ctx, it) }
        for (p in gone) forgetApp(ctx, p)
        return gone.isNotEmpty()
    }

    // ---- session time ----

    private fun sessionPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("sessions", Context.MODE_PRIVATE)

    fun markSession(ctx: Context, pkg: String) {
        sessionPrefs(ctx).edit().putLong(pkg, System.currentTimeMillis()).apply()
        setDeadline(ctx, pkg)
    }
    fun clearSession(ctx: Context, pkg: String) {
        sessionPrefs(ctx).edit().remove(pkg).apply()
        deadlinePrefs(ctx).edit().remove(pkg).apply()
    }

    // ---- "stop at a clock time" ----

    private fun deadlinePrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("deadlines", Context.MODE_PRIVATE)

    /** The next moment after [from] when the clock reads [minuteOfDay] (0..1439). */
    fun nextOccurrence(minuteOfDay: Int, from: Long): Long {
        val c = java.util.Calendar.getInstance()
        c.timeInMillis = from
        c.set(java.util.Calendar.HOUR_OF_DAY, minuteOfDay / 60)
        c.set(java.util.Calendar.MINUTE, minuteOfDay % 60)
        c.set(java.util.Calendar.SECOND, 0)
        c.set(java.util.Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= from) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    /** Fixes the stop moment for [pkg] from now: the next time its clock limit comes round. Removed if there is none. */
    fun setDeadline(ctx: Context, pkg: String) {
        val at = AppSettings.effectiveAt(ctx, pkg)
        val e = deadlinePrefs(ctx).edit()
        if (at > 0) e.putLong(pkg, nextOccurrence(at - 1, System.currentTimeMillis())) else e.remove(pkg)
        e.apply()
    }

    /** After a clock limit was changed in Settings: running apps get their next stop moment from now. */
    fun refreshDeadlines(ctx: Context) {
        for (pkg in sessionPrefs(ctx).all.keys) setDeadline(ctx, pkg)
    }

    /** When [pkg] will be stopped by its clock limit (ms since epoch), or null if none applies. */
    fun deadline(ctx: Context, pkg: String): Long? {
        if (AppSettings.effectiveAt(ctx, pkg) <= 0) return null
        return deadlinePrefs(ctx).getLong(pkg, 0L).takeIf { it > 0L }
    }

    fun clockText(ctx: Context, minuteOfDay: Int): String {
        val c = java.util.Calendar.getInstance()
        c.set(java.util.Calendar.HOUR_OF_DAY, minuteOfDay / 60)
        c.set(java.util.Calendar.MINUTE, minuteOfDay % 60)
        return android.text.format.DateFormat.getTimeFormat(ctx).format(c.time)
    }

    /** Battery, temperature and clock limits that apply to [pkg]. Null if none. */
    fun limitsText(ctx: Context, pkg: String): String? {
        val parts = ArrayList<String>()
        AppSettings.effectiveBattery(ctx, pkg).takeIf { it > 0 }?.let { parts.add("电量 $it%") }
        AppSettings.effectiveTemp(ctx, pkg).takeIf { it > 0 }?.let { parts.add("$it°C") }
        deadline(ctx, pkg)?.let { parts.add(deadlineText(ctx, it)) }
        return if (parts.isEmpty()) null else "自动停止：" + parts.joinToString(" · ")
    }

    /** "7:00", or "明天 7:00" when it isn't today. */
    fun deadlineText(ctx: Context, at: Long): String {
        val clock = android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(at))
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        return if (day.format(java.util.Date(at)) == day.format(java.util.Date())) clock else "明天 $clock"
    }

    /** When [pkg]'s current session started (ms since epoch), or null if unknown. */
    fun sessionStart(ctx: Context, pkg: String): Long? = sessionPrefs(ctx).getLong(pkg, 0L).takeIf { it > 0L }

    /** Whole minutes [pkg] has been running here, or null if unknown. */
    fun sessionMinutes(ctx: Context, pkg: String): Long? {
        val t = sessionPrefs(ctx).getLong(pkg, 0L)
        return if (t <= 0L) null else ((System.currentTimeMillis() - t) / 60000L).coerceAtLeast(0)
    }

    /** Minutes as "5分" / "2时10分". */
    fun fmtMinutes(mins: Long): String = when {
        mins < 1 -> "<1分钟"
        mins < 60 -> "${mins}分钟"
        mins % 60 == 0L -> "${mins / 60}小时"
        else -> "${mins / 60}小时${mins % 60}分"
    }

    /** How long [pkg] has been running here, or null if unknown. */
    fun sessionText(ctx: Context, pkg: String): String? {
        val t = sessionPrefs(ctx).getLong(pkg, 0L)
        if (t <= 0L) return null
        return fmtMinutes(((System.currentTimeMillis() - t) / 60000L).coerceAtLeast(0))
    }

    /**
     * Time left before auto-stop, or null when no time limit applies
     * to [pkg] (neither its own nor the default) or the start time is unknown.
     */
    fun remainingText(ctx: Context, pkg: String): String? {
        val limit = AppSettings.effectiveMinutes(ctx, pkg)
        if (limit <= 0) return null
        val t = sessionPrefs(ctx).getLong(pkg, 0L)
        if (t <= 0L) return null
        val leftMs = limit * 60000L - (System.currentTimeMillis() - t)
        if (leftMs <= 0L) return "即将停止"
        val mins = (leftMs + 59999L) / 60000L
        return "剩余 ${fmtMinutes(mins)}"
    }

    // ---- display size settings ----

    /** How big new hidden displays are. Saved on the phone, applies to displays created from now on. */
    data class SizeCfg(val matchRatio: Boolean, val width: Int, val customH: Int, val dpi: Int)

    const val DEF_WIDTH = 720
    const val DEF_DPI = 320

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("display", Context.MODE_PRIVATE)

    fun sizeCfg(ctx: Context): SizeCfg {
        val p = prefs(ctx)
        return SizeCfg(
            p.getBoolean("match", true),
            p.getInt("w", DEF_WIDTH),
            p.getInt("h", 1600),
            p.getInt("dpi", DEF_DPI)
        )
    }

    fun saveSizeCfg(ctx: Context, c: SizeCfg) {
        prefs(ctx).edit().putBoolean("match", c.matchRatio).putInt("w", c.width)
            .putInt("h", c.customH).putInt("dpi", c.dpi).apply()
    }

    // ---- per-app size (overrides the default only for that app) ----

    private fun appSizePrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("app_size", Context.MODE_PRIVATE)

    fun appCfg(ctx: Context, pkg: String): SizeCfg? {
        val v = appSizePrefs(ctx).getString(pkg, null) ?: return null
        val p = v.split(",")
        if (p.size != 4) return null
        return SizeCfg(p[0] == "1", p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3].toIntOrNull() ?: return null)
    }

    /** Pass null to go back to the default size. */
    fun setAppCfg(ctx: Context, pkg: String, c: SizeCfg?) {
        val e = appSizePrefs(ctx).edit()
        if (c == null) e.remove(pkg) else e.putString(pkg, "${if (c.matchRatio) 1 else 0},${c.width},${c.customH},${c.dpi}")
        e.apply()
    }

    private fun even(v: Int) = v and 1.inv()

    /** The (width, height, dpi) a new display would get. Width/height are already swapped for landscape. */
    fun sizeFor(ctx: Context, landscape: Boolean, cfg: SizeCfg? = null): Triple<Int, Int, Int> {
        val c = cfg ?: sizeCfg(ctx)
        val dm = ctx.resources.displayMetrics
        val ratio = maxOf(dm.heightPixels, dm.widthPixels).toFloat() / minOf(dm.heightPixels, dm.widthPixels)
        // Portrait shape first: w is the short side, h the long side.
        var w = even(c.width.coerceIn(240, 2160))
        var h = if (c.matchRatio) (w * ratio).toInt() else c.customH
        h = even(h.coerceIn(240, 3840))
        val dpi = c.dpi.coerceIn(120, 640)
        return if (landscape) Triple(h, w, dpi) else Triple(w, h, dpi)
    }

    /**
     * The rate a new display should really get for a wanted [hz]. The display is paced by the phone's
     * screen, so a rate that isn't a divisor of one of the screen's modes judders (75 Hz on a
     * 60/90/120 screen, or anything above the maximum). Those are moved to the nearest mode that
     * works; 0 (Auto) stays 0.
     */
    fun snapRate(ctx: Context, hz: Int): Int {
        if (hz <= 0) return 0
        return try {
            val dm = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
            val d = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val cur = d.mode
            val rates = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .map { Math.round(it.refreshRate) }.distinct().sorted()
            val out = when {
                rates.isEmpty() -> hz
                rates.any { it % hz == 0 } -> hz
                else -> rates.firstOrNull { it >= hz } ?: rates.last()
            }
            if (out != hz) log("Refresh rate $hz Hz -> $out Hz (screen modes: ${rates.joinToString()} Hz)")
            out
        } catch (_: Throwable) { hz }
    }

    /** The rate [pkg] gets on its next display, already adjusted for the screen. */
    fun refreshFor(ctx: Context, pkg: String): Int = snapRate(ctx, AppSettings.effectiveRefreshRate(ctx, pkg))

    /** The virtual display flags [pkg] gets on its next display (-1 = auto fallback). */
    fun flagsFor(ctx: Context, pkg: String): Int = AppSettings.effectiveVdFlags(ctx, pkg)

    /** Creates a display and returns its id, or -1 on failure. */
    fun createDisplay(ctx: Context, landscape: Boolean, cfg: SizeCfg? = null, fps: Int = 0, flags: Int = VdFlags.MODE_AUTO): Int {
        val s = service ?: run { lastCreateError = "Shizuku 服务未连接"; log("Not connected"); return -1 }
        lastCreateError = ""
        lastCreateNote = ""
        val (w, h, dpi) = sizeFor(ctx, landscape, cfg)
        val fallback = AppSettings.vdFlagsFallback(ctx)
        val useDm = AppSettings.vdUseDisplayManager(ctx)
        val name = AppSettings.vdName(ctx)
        val r = try { s.createDisplayFull(name, w, h, dpi, fps, flags, fallback, useDm) } catch (t: Throwable) { "ERR: $t" }
        log("createDisplay (name=$name, useDm=$useDm, want=${VdFlags.describe(flags)}, fallback=$fallback): $r")
        var id = -1
        if (r.startsWith("OK:")) {
            id = r.removePrefix("OK:").substringBefore(' ').toIntOrNull() ?: -1
            if (id >= 0) requestedLandscape[id] = landscape
            if ("fallback=1" in r) {
                val actual = Regex("flags=(0x[0-9A-Fa-f]+)").find(r)?.groupValues?.get(1) ?: ""
                lastCreateNote = "自定义标志 ${VdFlags.hex(flags)} 创建失败，已自动降级为 $actual"
            }
            refreshInfo()
            if (fps > 0) log("display #$id refresh as Android reports it:\n" +
                exec("dumpsys display | grep -E -i 'hiderlab|Shizuku_VD_|\"VD\"' | cut -c1-400"))
            // The notification service starts once the app is up (see startHost), so its first count is right.
        } else {
            lastCreateError = r.removePrefix("ERR:").trim()
        }
        changed()
        return id
    }

    /**
     * Starts the notification service (or lets a running one know). Called when an app has been
     * confirmed on its display, so the first notification already counts it. [pkg] is that app.
     */
    fun startHost(ctx: Context, pkg: String? = null) {
        try {
            val i = Intent(ctx.applicationContext, HostService::class.java)
            if (pkg != null) i.putExtra(HostService.EXTRA_PKG, pkg)
            ctx.applicationContext.startForegroundService(i)
        } catch (t: Throwable) { log("Notification service not started: $t") }
    }

    /** The hidden display [pkg] is already running on, or null. */
    fun displayOf(pkg: String): Int? = displays.firstOrNull { d -> tasks(d.id).any { it.second == pkg } }?.id

    /**
     * Every app gets its own display. Android only keeps the top app on a display resumed, so a
     * second app on the same display would freeze the first. An empty display of the right
     * size is reused; otherwise a new one is created. Returns its id, or -1.
     */
    fun freeDisplay(ctx: Context, landscape: Boolean, cfg: SizeCfg? = null, fps: Int = 0, flags: Int = VdFlags.MODE_AUTO): Int {
        // Only reuse a display that already has exactly the size, refresh rate, and flags a new one would get now.
        val (w, h, dpi) = sizeFor(ctx, landscape, cfg)
        return displays.firstOrNull {
            it.w == w && it.h == h && it.landscape == landscape &&
                (it.dpi == 0 || it.dpi == dpi) && it.fps == fps &&
                (flags == VdFlags.MODE_AUTO || it.flags == flags) &&
                tasks(it.id).isEmpty()
        }?.id ?: createDisplay(ctx, landscape, cfg, fps, flags)
    }

    fun launch(ctx: Context, pkg: String, display: Int): String {
        val comp = ctx.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()
            ?: return "No launcher activity for $pkg"
        // Apps always start with sound on. Mute again from the app's menu if wanted.
        setMutedPref(ctx, pkg, false)
        applyAudio(pkg, false)
        markSession(ctx, pkg)
        clearCrash(ctx, pkg)
        clearAutoStop(ctx, pkg) // it is running again
        displays.firstOrNull { it.id == display }?.let { orientPrefs(ctx).edit().putBoolean(pkg, it.landscape).apply() }
        // If it is already open on the main screen, try to move that task instead of starting a copy.
        val onMain = tasks(0).firstOrNull { it.second == pkg }
        if (onMain != null) {
            val r = exec("am display move-stack ${onMain.first} $display")
            if (!Regex("(?i)error|exception|unknown|usage").containsMatchIn(r)) return "Moved $pkg to display $display. $r"
            log("move-stack failed, starting fresh: $r")
        }
        // -f = NEW_TASK, plus EXCLUDE_FROM_RECENTS unless turned off in Settings. Android only reads
        // EXCLUDE_FROM_RECENTS when it creates or resets a task. If the app already has a leftover task
        // (still listed in Recents from an earlier run), the flag is ignored and the entry stays.
        // CLEAR_TASK resets that task so the flag takes effect on it too.
        val flags = if (AppSettings.hideFromRecents(ctx)) LAUNCH_FLAGS or 0x00800000 or 0x00008000 else LAUNCH_FLAGS // EXCLUDE_FROM_RECENTS | CLEAR_TASK
        val started = exec("am start --display $display -f $flags -n $comp")
        return started
    }

    /**
     * False only when Android says outright that this phone cannot run apps on secondary displays
     * (low-RAM / Go builds, for example). Then launches always end up on the main screen.
     */
    fun supportsSecondaryDisplays(): Boolean =
        exec("cmd package has-feature android.software.activities_on_secondary_displays").trim() != "false"

    // ---- unexpected exits ----

    /** An app PocketScreen launched whose process died without us stopping it. */
    data class Crash(val pkg: String, val whenMs: Long, val reason: String, val landscape: Boolean)

    private fun crashPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("crashes", Context.MODE_PRIVATE)
    private fun orientPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("orient", Context.MODE_PRIVATE)

    fun crashes(ctx: Context): List<Crash> = crashPrefs(ctx).all.mapNotNull { (pkg, v) ->
        val p = (v as? String)?.split("|", limit = 3) ?: return@mapNotNull null
        val t = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        Crash(pkg, t, p.getOrNull(2).orEmpty(), p.getOrNull(1) == "1")
    }.sortedByDescending { it.whenMs }

    // ---- apps stopped by an auto-stop limit ----

    /** [kind] is "Temperature", "Battery" or "Timer"; [ranMin] is how long the app had been running. */
    data class AutoStop(val pkg: String, val whenMs: Long, val ranMin: Long, val kind: String, val detail: String, val landscape: Boolean)

    private fun stopPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("autostops", Context.MODE_PRIVATE)

    fun recordAutoStop(ctx: Context, pkg: String, kind: String, detail: String) {
        val ran = sessionMinutes(ctx, pkg) ?: 0L
        val land = orientPrefs(ctx).getBoolean(pkg, false)
        stopPrefs(ctx).edit().putString(pkg, listOf(System.currentTimeMillis(), ran, if (land) 1 else 0, kind, detail).joinToString("|")).apply()
    }

    /** Kept until the user dismisses or relaunches the app. */
    fun autoStops(ctx: Context): List<AutoStop> = stopPrefs(ctx).all.mapNotNull { (pkg, v) ->
        val p = (v as? String)?.split("|", limit = 5) ?: return@mapNotNull null
        val t = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        AutoStop(pkg, t, p.getOrNull(1)?.toLongOrNull() ?: 0L, p.getOrNull(3).orEmpty(), p.getOrNull(4).orEmpty(), p.getOrNull(2) == "1")
    }.sortedByDescending { it.whenMs }

    fun clearAutoStop(ctx: Context, pkg: String) { stopPrefs(ctx).edit().remove(pkg).apply() }

    fun clearCrash(ctx: Context, pkg: String) {
        crashPrefs(ctx).edit().remove(pkg).apply()
        HostService.cancelCrash(ctx, pkg) // the notification goes away with the entry
    }

    /** Why the system says [pkg]'s last process ended, e.g. "CRASH" or "EXIT_SELF". Null if it can't be read. */
    private fun lastExitReason(pkg: String): String? {
        val out = exec("dumpsys activity exit-info $pkg")
        return Regex("reason=\\d+ \\(([A-Z_ ]+)\\)").find(out)?.groupValues?.get(1)?.trim()
    }

    private val EXPECTED_EXITS = setOf("EXIT_SELF", "USER_REQUESTED", "USER_STOPPED", "PACKAGE_UPDATED", "PACKAGE_STATE_CHANGE", "PERMISSION_CHANGE")

    /**
     * Looks for apps we launched that are no longer on any hidden display, whose process is gone, and
     * that we did not stop ourselves. Those are recorded as unexpected exits. Returns the new ones.
     * [onDisplays] are the packages currently on a hidden display, [busy] are being launched right now.
     */
    fun checkCrashes(ctx: Context, onDisplays: Set<String>, busy: Set<String>): List<Crash> {
        if (service == null) return emptyList()
        val found = ArrayList<Crash>()
        val now = System.currentTimeMillis()
        // An app that is running again (for example opened from the app drawer) is no longer "closed".
        for (c in crashes(ctx)) {
            if (alive(c.pkg)) clearCrash(ctx, c.pkg)
        }
        // Only listed when an app we started is missing from the hidden displays.
        val onMain by lazy { tasks(0).map { it.second }.toSet() }
        for ((pkg, v) in sessionPrefs(ctx).all) {
            val started = v as? Long ?: continue
            if (pkg in onDisplays || pkg in busy || now - started < 10_000L) continue
            // An uninstalled app is gone for a reason we know, so it is not an unexpected exit. What was saved for it goes
            // after a minute, in case it is only being updated.
            val missing = missingFor(ctx, pkg)
            if (missing >= 0) { if (missing >= 60_000L) forgetApp(ctx, pkg); continue }
            if (pkg in onMain) { // the user moved it to the main screen: a hand-off, not a crash
                clearSession(ctx, pkg)
                restoreAudio(ctx, pkg)
                clearCrash(ctx, pkg)
                continue
            }
            if (alive(pkg)) continue // still alive, just not on a display
            val reason = lastExitReason(pkg)
            clearSession(ctx, pkg)
            restoreAudio(ctx, pkg)
            if (reason != null && reason in EXPECTED_EXITS) continue
            val prettyReason = when (reason) {
                "CRASH" -> "应用崩溃"
                "CRASH_NATIVE" -> "底层崩溃 (Native)"
                "ANR" -> "应用无响应 (ANR)"
                "LOW_MEMORY" -> "内存不足被回收"
                "EXCESSIVE_RESOURCE_USAGE" -> "资源占用过高被终止"
                "SIGNALED" -> "进程被系统终止"
                "OTHER" -> "其他原因"
                null -> "未知原因"
                else -> reason.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
            val c = Crash(pkg, now, prettyReason, orientPrefs(ctx).getBoolean(pkg, false))
            crashPrefs(ctx).edit().putString(pkg, "${c.whenMs}|${if (c.landscape) 1 else 0}|${c.reason}").apply()
            log("Unexpected exit: $pkg (${c.reason})")
            found.add(c)
        }
        return found
    }

    /** Which display a package's task is on, according to the system, or null if no task is found. */
    fun displayOfTask(pkg: String): Int? {
        val out = exec("dumpsys activity activities | grep -E 'Display #|mDisplayId=|Task\\{|ActivityRecord\\{' | grep -E 'Display #|$pkg'")
        var current: Int? = null
        for (line in out.lines()) {
            Regex("Display #(\\d+)").find(line)?.let { current = it.groupValues[1].toInt() }
            if (line.contains(pkg) && current != null) return current
        }
        return null
    }

    /** Facts about this phone that decide whether apps can run on a hidden display. For the debug log. */
    fun diagnose(pkg: String, display: Int): String {
        fun sh(c: String) = exec(c).trim().lines().take(12).joinToString("\n")
        return buildString {
            appendLine("--- Why did $pkg not start on display $display? ---")
            appendLine("model: " + sh("getprop ro.product.model") + ", android " + sh("getprop ro.build.version.release") + " (sdk " + sh("getprop ro.build.version.sdk") + ")")
            appendLine("low_ram: " + sh("getprop ro.config.low_ram"))
            appendLine("secondary-display feature: " + sh("cmd package has-feature android.software.activities_on_secondary_displays"))
            appendLine("freeform feature: " + sh("cmd package has-feature android.software.freeform_window_management"))
            appendLine("picture-in-picture feature: " + sh("cmd package has-feature android.software.picture_in_picture"))
            appendLine("force_resizable: " + sh("settings get global force_resizable_activities"))
            appendLine("freeform setting: " + sh("settings get global enable_freeform_support"))
            appendLine("non-resizable multi-window: " + sh("settings get global enable_non_resizable_multi_window"))
            appendLine("task display: " + displayOfTask(pkg))
            appendLine("parsed tasks on #$display: " + tasks(display))
            appendLine("system task lines:\n" + exec("dumpsys activity activities | grep -E 'Display #|\\* Task\\{|realActivity=|affinity=|processName=' | head -60").trim())
            appendLine("processes named like it: " + sh("ps -A -o PID,NAME | grep -F $pkg"))
            val uid = Regex("uid:(\\d+)").find(exec("cmd package list packages -U $pkg"))?.groupValues?.get(1)
            appendLine("package uid: $uid")
            if (uid != null) appendLine("processes of that uid: " + sh("ps -A -o PID,UID,NAME | grep -E ' $uid '"))
        }
    }

    private fun stopHostIfIdle(ctx: Context) {
        if (displays.isEmpty()) {
            try { ctx.applicationContext.stopService(Intent(ctx.applicationContext, HostService::class.java)) } catch (_: Throwable) {}
        }
    }

    /** Removes a display without touching the apps on it. */
    fun releaseOnly(ctx: Context, id: Int) {
        try { service?.releaseDisplay(id) } catch (_: Throwable) {}
        refreshInfo()
        stopHostIfIdle(ctx)
        changed()
    }

    /** Force-stops the apps on one display, then removes it. */
    fun destroyDisplay(ctx: Context, id: Int) {
        // Same order as stopAppAndDisplay: apps killed while still on the display freeze the navigation gestures for
        // about 5 s, so the display goes first (closing the windows cleanly) and the apps are force-stopped after.
        val onDisplay = tasks(id)
        val pkgs = onDisplay.map { it.second }.filter { it != ctx.packageName }.distinct()
        val leftovers = onDisplay.filter { it.second != ctx.packageName }.map { it.first }
        ParkActivity.finishAll()
        try { service?.releaseDisplay(id) } catch (_: Throwable) {}
        pkgs.forEach { stopApp(ctx, it) }
        forgetTasks(ctx, leftovers)
        refreshInfo()
        stopHostIfIdle(ctx)
        changed()
    }

    fun stopAll(ctx: Context) {
        displays.map { it.id }.forEach { destroyDisplay(ctx, it) }
        displays = emptyList()
        stopHostIfIdle(ctx)
        changed()
    }
}
