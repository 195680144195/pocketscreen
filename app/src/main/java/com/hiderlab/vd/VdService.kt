package com.hiderlab.vd

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceControl
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/**
 * Runs as the shell user (started by Shizuku). Owns any number of virtual displays,
 * which live as long as this process, and injects input into them.
 */
class VdService : IVdService.Stub() {

    private class VD(
        val id: Int,
        val w: Int,
        val h: Int,
        val dpi: Int,
        val fps: Int,
        val reader: ImageReader,
        val thread: HandlerThread,
        val dm: Any,
        val cb: Any
    ) {
        var viewerSurface: Surface? = null
        /** Keeps this display's power group awake; see [keepAwake]. */
        var wakeToken: IBinder? = null
    }

    private val displays = ConcurrentHashMap<Int, VD>()
    private var inputIface: Any? = null
    private var injectMethod: Method? = null
    @Volatile private var touchDownTime = 0L
    /** A finger move older than this when it reaches the service is dropped (see [touchPointersAt]). */
    private val STALE_MOVE_MS = 50L
    @Volatile private var lastError = ""

    companion object {
        private const val PUBLIC = 1 shl 0
        private const val PRESENTATION = 1 shl 1
        private const val OWN_CONTENT_ONLY = 1 shl 3
        private const val SUPPORTS_TOUCH = 1 shl 6
        private const val ROTATES_WITH_CONTENT = 1 shl 7
        private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val TRUSTED = 1 shl 10
        private const val OWN_DISPLAY_GROUP = 1 shl 11
        private const val ALWAYS_UNLOCKED = 1 shl 12
        private const val OWN_FOCUS = 1 shl 14
        private const val DEVICE_DISPLAY_GROUP = 1 shl 15

        private const val BASE = PUBLIC or PRESENTATION or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or
            ROTATES_WITH_CONTENT or DESTROY_CONTENT_ON_REMOVAL
        private const val MID = BASE or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED
        private const val FULL = MID or OWN_FOCUS or DEVICE_DISPLAY_GROUP
    }

    override fun destroy() {
        displays.values.forEach { cleanup(it) }
        displays.clear()
        run("settings delete global force_resizable_activities")
        exitProcess(0)
    }

    override fun createDisplay(w: Int, h: Int, dpi: Int, fps: Int): String {
        lastError = "" // an old message must not outlive the display it was about
        val errors = StringBuilder()
        for (flags in intArrayOf(FULL, MID, BASE)) {
            try {
                val vd = create(w, h, dpi, fps, flags)
                displays[vd.id] = vd
                // Keep apps on this display from raising the keyboard on the phone's main screen.
                hideImeOnDisplay(vd.id)
                val wake = keepAwake(vd)
                // Let non-resizable apps open on a secondary display.
                run("settings put global force_resizable_activities 1")
                return "OK:${vd.id} (flags=$flags, fps=${if (fps > 0) fps.toString() else "auto"}${if (fps > 0 && !rateApplied) " NOT APPLIED" else ""}, wake=$wake)"
            } catch (t: Throwable) {
                errors.append("flags=").append(flags).append(": ")
                    .append(Log.getStackTraceString(unwrap(t)).take(900)).append('\n')
            }
        }
        return "ERR:\n$errors"
    }

    /**
     * A trusted virtual display has no keyboard of its own, so Android falls back to showing the
     * keyboard of any app on it (Termux, a browser...) on the phone's main screen. Setting the
     * display's IME policy to "hide" stops that. The viewer is unaffected: it types through its
     * own window and sends the keys into the display.
     */
    private fun hideImeOnDisplay(id: Int) {
        val r = applyImePolicy(id)
        if (r != "OK") lastError = "ime policy: $r"
    }

    private fun applyImePolicy(id: Int): String = try {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "window") as IBinder
        val wm = Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val intT = Int::class.javaPrimitiveType
        val m = wm.javaClass.methods.firstOrNull { it.name == "setDisplayImePolicy" && it.parameterCount == 2 }
        if (m != null) {
            m.invoke(wm, id, 2) // DISPLAY_IME_POLICY_HIDE
        } else {
            // Android 10: the same switch is a boolean.
            wm.javaClass.getMethod("setShouldShowIme", intT, Boolean::class.javaPrimitiveType).invoke(wm, id, false)
        }
        "OK"
    } catch (t: Throwable) {
        val why = unwrap(t).toString().take(150)
        Log.w("VdService", "Could not set the keyboard policy on display $id: $why")
        why
    }

    override fun releaseDisplay(id: Int): String {
        displays.remove(id)?.let { cleanup(it) }
        // Spawning a shell takes a moment, so do it in the background and return right away.
        if (displays.isEmpty()) Thread { run("settings delete global force_resizable_activities") }.start()
        return "OK"
    }

    override fun exec(cmd: String): String = run(cmd)

    /** Takes tasks out of the Recents screen (used after their app is stopped). Answer: "OK <how many>" or "ERR: ...". */
    override fun removeTasks(ids: String): String = try {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "activity_task") as IBinder
        val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val rm = atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
        var n = 0
        for (s in ids.split(",")) {
            val id = s.trim().toIntOrNull() ?: continue
            try { if (rm.invoke(atm, id) == true) n++ } catch (_: Throwable) {}
        }
        "OK $n"
    } catch (t: Throwable) {
        "ERR: ${unwrap(t)}"
    }

    // ---- memory and CPU of apps: read straight from /proc, no dumpsys and no shell ----

    private val statPids = HashMap<String, IntArray>()
    private var statScanAt = 0L
    private val pssAt = HashMap<Int, Long>()
    private val pssKb = HashMap<Int, Long>()
    private var smapsFails = 0
    private var smapsDenied = false
    private val pageKb: Long by lazy { (android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) / 1024L).coerceAtLeast(1L) }

    private fun readFile(path: String): String? = try { java.io.File(path).readText() } catch (_: Throwable) { null }

    /** Finds the processes of the wanted apps (the app's own name, or "name:something" for its extra processes). */
    private fun scanPids(want: List<Pair<String, String?>>) {
        statPids.clear()
        val found = HashMap<String, MutableList<Int>>()
        val dirs = java.io.File("/proc").list() ?: return
        for (d in dirs) {
            val pid = d.toIntOrNull() ?: continue
            val cmd = readFile("/proc/$d/cmdline") ?: continue
            val name = cmd.substringBefore('\u0000')
            if (name.isEmpty() || !name[0].isLetter()) continue
            for ((pkg, proc) in want) {
                if (name == pkg || name.startsWith("$pkg:") || (proc != null && (name == proc || name.startsWith("$proc:")))) {
                    found.getOrPut(pkg) { ArrayList() }.add(pid)
                }
            }
        }
        for ((k, v) in found) statPids[k] = v.toIntArray()
        statScanAt = SystemClock.elapsedRealtime()
        val live = found.values.flatten().toSet()
        pssAt.keys.retainAll(live)
        pssKb.keys.retainAll(live)
    }

    @Synchronized
    override fun appStats(spec: String): String = try {
        val want = spec.split(',').filter { it.isNotBlank() }.map { val p = it.split('|'); p[0] to p.getOrNull(1) }
        val now = SystemClock.elapsedRealtime()
        // The process list is looked up now and then (and soon after an app that has none yet); each reading
        // after that only opens the few small files of the processes already known.
        val missing = want.any { (statPids[it.first]?.size ?: 0) == 0 }
        if (now - statScanAt > 10_000L || (missing && now - statScanAt > 2_000L)) scanPids(want)
        val cpuLine = readFile("/proc/stat")?.lineSequence()?.firstOrNull() ?: ""
        val ticks = cpuLine.trim().split(Regex("\\s+")).drop(1).take(8).mapNotNull { it.toLongOrNull() }.sum()
        val sb = StringBuilder("T:").append(ticks)
        var lost = false
        for ((pkg, _) in want) {
            val pids = statPids[pkg] ?: continue
            var jiff = 0L
            var rss = 0L
            var pss = 0L
            var any = false
            for (pid in pids) {
                val st = readFile("/proc/$pid/stat")
                if (st == null) { lost = true; continue }
                val f = st.substring(st.lastIndexOf(')') + 2).split(' ')
                jiff += (f.getOrNull(11)?.toLongOrNull() ?: 0L) + (f.getOrNull(12)?.toLongOrNull() ?: 0L)
                rss += (readFile("/proc/$pid/statm")?.split(' ')?.getOrNull(1)?.toLongOrNull() ?: 0L) * pageKb
                any = true
                // Real memory use (PSS) is slower to read, so it is refreshed less often than the rest.
                if (!smapsDenied && now - (pssAt[pid] ?: 0L) > 5_000L) {
                    try {
                        val roll = java.io.File("/proc/$pid/smaps_rollup").readText()
                        val line = roll.lineSequence().firstOrNull { it.startsWith("Pss:") }
                        pssKb[pid] = line?.substringAfter(':')?.trim()?.removeSuffix("kB")?.trim()?.toLongOrNull() ?: 0L
                        pssAt[pid] = now
                        smapsFails = 0
                    } catch (_: Throwable) {
                        if (++smapsFails >= 3) smapsDenied = true
                    }
                }
                pss += pssKb[pid] ?: 0L
            }
            if (any) sb.append('\n').append(pkg).append('|').append(jiff).append('|').append(rss).append('|').append(if (!smapsDenied && pss > 0) pss else -1L)
        }
        if (lost) statScanAt = 0L // a process went away: look the list up again next time
        sb.toString()
    } catch (t: Throwable) {
        "ERR: $t"
    }

    override fun info(): String =
        displays.values.sortedBy { it.id }.joinToString(";") { "${it.id},${it.w},${it.h},${it.dpi},${it.fps}" } + "#" + lastError

    override fun setSurface(id: Int, s: Surface): String = try {
        swapSurface(id, s); "OK"
    } catch (t: Throwable) {
        "ERR: " + Log.getStackTraceString(unwrap(t)).take(700)
    }

    override fun clearSurface(id: Int): String = try {
        swapSurface(id, null); "OK"
    } catch (t: Throwable) {
        "ERR: " + Log.getStackTraceString(unwrap(t)).take(700)
    }

    /**
     * Turns a layer of the viewer so the picture stands upright. Done here because the call isn't open to apps,
     * and with a matrix because a buffer transform is reset by the layer's buffer queue with every frame.
     */
    override fun turnLayer(sc: SurfaceControl, dw: Int, dh: Int, rot: Int): String = try {
        val tc = Class.forName("android.view.SurfaceControl\$Transaction")
        val f = Float::class.javaPrimitiveType
        val t = tc.getDeclaredConstructor().newInstance()
        val m: FloatArray
        val x: Float
        val y: Float
        when (rot) {
            1 -> { m = floatArrayOf(0f, -1f, 1f, 0f); x = 0f; y = dw.toFloat() }
            3 -> { m = floatArrayOf(0f, 1f, -1f, 0f); x = dh.toFloat(); y = 0f }
            else -> { m = floatArrayOf(-1f, 0f, 0f, -1f); x = dw.toFloat(); y = dh.toFloat() }
        }
        tc.getMethod("setMatrix", SurfaceControl::class.java, f, f, f, f).invoke(t, sc, m[0], m[1], m[2], m[3])
        tc.getMethod("setPosition", SurfaceControl::class.java, f, f).invoke(t, sc, x, y)
        tc.getMethod("apply").invoke(t)
        tc.getMethod("close").invoke(t)
        "OK"
    } catch (t: Throwable) {
        "ERR: " + Log.getStackTraceString(unwrap(t)).take(700)
    }

    private fun unwrap(t: Throwable): Throwable = (t as? InvocationTargetException)?.targetException ?: t

    private fun swapSurface(id: Int, s: Surface?) {
        val vd = displays[id] ?: error("no such display")
        val target = s ?: vd.reader.surface
        val m = Class.forName("android.hardware.display.IDisplayManager").methods
            .firstOrNull { it.name == "setVirtualDisplaySurface" }
            ?: error("setVirtualDisplaySurface not found")
        m.invoke(vd.dm, vd.cb, target)
        val old = vd.viewerSurface
        vd.viewerSurface = s
        if (old != null && old !== s) try { old.release() } catch (_: Throwable) {}
    }

    // ---- input injection (targets one hidden display) ----

    override fun touch(id: Int, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = now
        val ev = MotionEvent.obtain(touchDownTime, now, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(ev, id)
        ev.recycle()
    }

    override fun touchPointers(id: Int, action: Int, actionIndex: Int, pointerIds: IntArray, xs: FloatArray, ys: FloatArray) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = now
        injectTouch(id, action, actionIndex, touchDownTime, now, pointerIds, xs, ys)
    }

    override fun touchPointersAt(id: Int, action: Int, actionIndex: Int, downTime: Long, eventTime: Long,
                                 pointerIds: IntArray, xs: FloatArray, ys: FloatArray) {
        val now = SystemClock.uptimeMillis()
        // Moves arrive in order. If this one is already well out of date, the calls behind it carry newer
        // positions (and the finger-up carries the last one), so skip it instead of replaying old movement.
        if (action == MotionEvent.ACTION_MOVE && now - eventTime > STALE_MOVE_MS) return
        // Times from the viewer are the finger's own; never in the future, and never before the touch began.
        val t = eventTime.coerceIn(downTime, maxOf(now, downTime))
        injectTouch(id, action, actionIndex, downTime, t, pointerIds, xs, ys)
    }

    private fun injectTouch(id: Int, action: Int, actionIndex: Int, downTime: Long, eventTime: Long,
                            pointerIds: IntArray, xs: FloatArray, ys: FloatArray) {
        val n = pointerIds.size
        if (n == 0 || xs.size < n || ys.size < n) return
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().also { it.id = pointerIds[i]; it.toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().also { it.x = xs[i]; it.y = ys[i]; it.pressure = 1f; it.size = 1f }
        }
        val act = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val ev = MotionEvent.obtain(downTime, eventTime, act, n, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
        inject(ev, id)
        ev.recycle()
    }

    override fun key(id: Int, keyCode: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val ev = KeyEvent(now, now, a, keyCode, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            inject(ev, id)
        }
    }

    override fun keyEvent(id: Int, action: Int, keyCode: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        inject(KeyEvent(now, now, action, keyCode, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), id)
    }

    override fun typeText(id: Int, text: String) {
        val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (ch in text) {
            val evs = kcm.getEvents(charArrayOf(ch))
            if (evs != null) {
                for (e in evs) {
                    val now = SystemClock.uptimeMillis()
                    inject(KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), id)
                }
            } else {
                // Not on the virtual keyboard layout (accents, symbols): send it as a raw character.
                @Suppress("DEPRECATION")
                val ev = KeyEvent(SystemClock.uptimeMillis(), ch.toString(), KeyCharacterMap.VIRTUAL_KEYBOARD, 0)
                inject(ev, id)
            }
        }
    }

    private val setDisplayIdMethod: Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private fun inject(ev: InputEvent, displayId: Int) {
        try {
            if (injectMethod == null) {
                val binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String::class.java).invoke(null, "input") as IBinder
                val iface = Class.forName("android.hardware.input.IInputManager")
                inputIface = Class.forName("android.hardware.input.IInputManager\$Stub")
                    .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                injectMethod = iface.methods.firstOrNull { it.name == "injectInputEvent" && it.parameterCount in 2..3 }
                    ?: error("injectInputEvent not found")
            }
            setDisplayIdMethod.invoke(ev, displayId)
            val m = injectMethod!!
            if (m.parameterCount == 2) m.invoke(inputIface, ev, 0) else m.invoke(inputIface, ev, 0, -1)
        } catch (t: Throwable) {
            lastError = unwrap(t).toString().take(200)
        }
    }

    override fun rotation(id: Int): Int {
        val c = try { Class.forName("android.hardware.display.DisplayManagerGlobal") } catch (_: Throwable) { return 0 }
        val g = try { c.getMethod("getInstance").invoke(null) } catch (_: Throwable) { return 0 }
        // getRealDisplay can return null for a hidden display on some phones; the display info always works.
        try {
            val d = c.getMethod("getRealDisplay", Int::class.javaPrimitiveType).invoke(g, id) as? android.view.Display
            if (d != null) return d.rotation
        } catch (_: Throwable) {}
        return try {
            val info = c.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, id)
            info?.javaClass?.getField("rotation")?.getInt(info) ?: 0
        } catch (_: Throwable) { 0 } // a failed rotation lookup is not an input problem: just assume 0
    }

    // ---- task listing ----

    private fun isRunning(pkg: String): Boolean = try {
        val p = ProcessBuilder("sh", "-c", "pidof $pkg").redirectErrorStream(true).start()
        val o = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        o.isNotEmpty() && o.all { it.isDigit() || it == ' ' }
    } catch (_: Throwable) { true }

    /** Names of every running process, read from /proc (the same names pidof matches). Empty if /proc can't be read. */
    private fun processNames(): Set<String> {
        val names = HashSet<String>()
        val dirs = java.io.File("/proc").listFiles() ?: return names
        for (d in dirs) {
            if (d.name.isEmpty() || !d.name[0].isDigit()) continue
            try {
                val bytes = java.io.FileInputStream(java.io.File(d, "cmdline")).use { it.readBytes() }
                var end = 0
                while (end < bytes.size && bytes[end] != 0.toByte()) end++
                if (end > 0) names.add(String(bytes, 0, end))
            } catch (_: Throwable) {}
        }
        return names
    }

    /**
     * The tasks on a display, one per line as "id|package|process". The package is the one the task really opens
     * (its root activity), not the task's affinity, which an app may set to anything. The process name comes from
     * the system's own record of the app, because an app may name its process differently from its package.
     */
    override fun tasksOn(displayId: Int): String = try {
        val out = activityDump()
        val dispRe = Regex("^Display #(\\d+)")
        val stdRe = Regex("^\\s*\\* Task\\{\\w+ #(\\d+) type=standard A=\\d+:([\\w.]+)")
        val anyTaskRe = Regex("^\\s*\\* Task\\{")
        val realRe = Regex("^\\s*realActivity=([\\w.]+)/")
        val cmpRe = Regex("^\\s*intent=\\{.*?cmp=([\\w.]+)/")
        val procRe = Regex("packageName=([\\w.]+) processName=([\\w.:\\-]+)")
        class T(val id: Int, val affinity: String) {
            var real: String? = null
            var cmp: String? = null
            val procs = HashMap<String, String>()
            val pkg: String get() = real ?: cmp ?: affinity
        }
        var cur = -1
        var t: T? = null
        val res = LinkedHashMap<Int, T>()
        for (line in out.lineSequence()) {
            val m = dispRe.find(line)
            if (m != null) { cur = m.groupValues[1].toInt(); t = null }
            else if (line.isNotEmpty() && !line[0].isWhitespace()) { cur = -1; t = null } // a new top-level section (recents etc.)
            if (cur != displayId) continue
            val s = stdRe.find(line)
            if (s != null) {
                val id = s.groupValues[1].toInt()
                t = res.getOrPut(id) { T(id, s.groupValues[2]) }
                continue
            }
            if (anyTaskRe.containsMatchIn(line)) { t = null; continue }
            val tk = t ?: continue
            if (tk.real == null) realRe.find(line)?.let { tk.real = it.groupValues[1] }
            if (tk.cmp == null) cmpRe.find(line)?.let { tk.cmp = it.groupValues[1] }
            procRe.find(line)?.let { tk.procs.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        }
        // Android keeps a task listed for a while after its app is killed; hide those.
        val procs = processNames()
        fun up(n: String) = n in procs || procs.any { it.startsWith("$n:") }
        res.values.filter { tk ->
            val proc = tk.procs[tk.pkg]
            if (procs.size < 20) isRunning(tk.pkg) || isRunning(tk.affinity) // /proc isn't readable here: use pidof
            else up(tk.pkg) || (proc != null && up(proc)) || up(tk.affinity) || isRunning(tk.pkg)
        }.joinToString("\n") { "${it.id}|${it.pkg}|${it.procs[it.pkg] ?: ""}" }
    } catch (t: Throwable) {
        "ERR: $t"
    }

    private val dumpLock = Any()
    private var dumpAt = 0L
    private var dumpOut = ""

    /**
     * The system's activity dump, shared: looking at several displays, or the app list, the notification and the viewer
     * asking at about the same moment, cost one dump instead of one each. A dump younger than a quarter of a second is
     * reused; anything that waits for a change (an app starting or stopping) asks more slowly than that, so it always
     * gets a fresh one.
     */
    private fun activityDump(): String = synchronized(dumpLock) {
        val now = System.nanoTime() / 1_000_000L
        if (dumpOut.isNotEmpty() && now - dumpAt < 250L) return dumpOut
        val p = ProcessBuilder("sh", "-c", "dumpsys activity activities").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        dumpOut = out
        dumpAt = System.nanoTime() / 1_000_000L
        out
    }

    private fun run(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.take(6000)
    } catch (t: Throwable) {
        "ERR: $t"
    }

    // ---- display creation ----

    @Volatile private var rateApplied = false

    private fun create(w: Int, h: Int, dpi: Int, fps: Int, flags: Int): VD {
        val thread = HandlerThread("vd-reader").also { it.start(); try { android.os.Process.setThreadPriority(it.threadId, android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) } catch (_: Throwable) {} }
        val reader = try {
            ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        } catch (e: Throwable) {
            thread.quitSafely()
            throw e
        }
        try {
            reader.setOnImageAvailableListener({ rd ->
                try { rd.acquireLatestImage()?.close() } catch (_: Throwable) {}
            }, Handler(thread.looper))
            val surface: Surface = reader.surface

            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "display") as IBinder
            val dmClass = Class.forName("android.hardware.display.IDisplayManager")
            val dmI = Class.forName("android.hardware.display.IDisplayManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!

            val intT = Int::class.javaPrimitiveType
            val bClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
            val builder = bClass.getConstructor(String::class.java, intT, intT, intT)
                .newInstance("HiderLab", w, h, dpi)
            bClass.getMethod("setFlags", intT).invoke(builder, flags)
            bClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
            // Refresh rate of the display itself (Android 14+). Android rounds it to a divisor of the
            // phone's own rate; 0 leaves it at Android's default, which is 60. Asking for exactly 60 is
            // skipped: it is the default anyway, and explicitly requesting it made games choppy.
            rateApplied = fps == 60 // 60 is the default, nothing to apply
            if (fps > 0 && fps != 60) {
                try {
                    bClass.getMethod("setRequestedRefreshRate", Float::class.javaPrimitiveType)
                        .invoke(builder, fps.toFloat())
                    rateApplied = true
                } catch (t: Throwable) {
                    Log.w("VdService", "setRequestedRefreshRate unavailable: $t")
                }
            }
            val config = bClass.getMethod("build").invoke(builder)

            val cbIface = Class.forName("android.hardware.display.IVirtualDisplayCallback")
            val binderObj = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = true
            }
            val handler = InvocationHandler { _, m, _ ->
                when (m.name) {
                    "asBinder" -> binderObj
                    "hashCode" -> 1
                    "equals" -> false
                    "toString" -> "cb"
                    // The system tells us when it pauses/stops a display. Keep a note, so a blank
                    // display can be traced to the system rather than guessed at.
                    "onPaused", "onResumed", "onStopped" -> {
                        val note = "display callback ${m.name} (${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())})"
                        Log.w("VdService", note)
                        null
                    }
                    else -> null
                }
            }
            val cbProxy = Proxy.newProxyInstance(cbIface.classLoader, arrayOf(cbIface), handler)

            val m = dmClass.methods.firstOrNull { it.name == "createVirtualDisplay" }
                ?: error("IDisplayManager.createVirtualDisplay not found")
            if (m.parameterCount != 4) error("Unexpected signature: $m")
            val id = m.invoke(dmI, config, cbProxy, null, "com.android.shell") as Int
            if (id < 0) error("createVirtualDisplay returned $id")
            return VD(id, w, h, dpi, fps, reader, thread, dmI, cbProxy)
        } catch (e: Throwable) {
            try { reader.close() } catch (_: Throwable) {}
            thread.quitSafely()
            throw e
        }
    }

    /**
     * A display in its own power group goes to sleep on the phone's screen timeout, just like the
     * main screen. Android then switches the display off: it renders black, drops input, and apps
     * on it are stopped. Holding a screen wake lock tied to this display's id keeps only that
     * display's group awake (it is what FLAG_KEEP_SCREEN_ON does for a window), and it is released
     * with the display. Returns "ok", or why it could not be taken.
     */
    private fun keepAwake(vd: VD): String = try {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "power") as IBinder
        val pm = Class.forName("android.os.IPowerManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val m = pm.javaClass.methods.firstOrNull { it.name == "acquireWakeLock" }
            ?: error("acquireWakeLock not found")
        val token = Binder()
        // SCREEN_BRIGHT_WAKE_LOCK (0x0a) | ACQUIRE_CAUSES_WAKEUP (0x10000000), so a group that has
        // already gone to sleep is woken as well.
        val lockFlags = 0x0000000a or 0x10000000
        val types = m.parameterTypes
        val args = arrayOfNulls<Any>(types.size)
        // Android 14+: (lock, flags, tag, packageName, ws, historyTag, displayId, callback)
        // Android 12-13: (lock, flags, tag, packageName, ws, historyTag[, displayId])
        var ints = 0
        for (i in types.indices) {
            args[i] = when {
                types[i] == IBinder::class.java -> token
                types[i] == Int::class.javaPrimitiveType -> if (ints++ == 0) lockFlags else vd.id
                types[i] == String::class.java -> if (i == 2) "PocketScreen display ${vd.id}" else "com.android.shell"
                else -> null // WorkSource, history tag, callback
            }
        }
        m.invoke(pm, *args)
        vd.wakeToken = token
        "ok"
    } catch (t: Throwable) {
        val why = unwrap(t).toString().take(150)
        Log.w("VdService", "Could not keep display ${vd.id} awake: $why")
        "failed: $why"
    }

    private fun releaseAwake(vd: VD) {
        val token = vd.wakeToken ?: return
        vd.wakeToken = null
        try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "power") as IBinder
            val pm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
            pm.javaClass.methods.firstOrNull { it.name == "releaseWakeLock" }?.invoke(pm, token, 0)
        } catch (_: Throwable) {}
    }

    private fun cleanup(vd: VD) {
        releaseAwake(vd)
        try {
            Class.forName("android.hardware.display.IDisplayManager")
                .getMethod("releaseVirtualDisplay", Class.forName("android.hardware.display.IVirtualDisplayCallback"))
                .invoke(vd.dm, vd.cb)
        } catch (_: Throwable) {}
        try { vd.viewerSurface?.release() } catch (_: Throwable) {}
        try { vd.reader.close() } catch (_: Throwable) {}
        try { vd.thread.quitSafely() } catch (_: Throwable) {}
    }
}
