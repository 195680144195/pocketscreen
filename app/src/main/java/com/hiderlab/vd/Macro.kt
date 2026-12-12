package com.hiderlab.vd

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Plays a list of pointers on a hidden display, in order, on a timer. The touches are injected straight into
 * that display (like the viewer does with your finger), so nothing happens on the real screen and it keeps going
 * while you use the phone. It runs in this app's process, which the foreground service keeps alive.
 *
 * Tap: press and release. Long press: press, release after its time, and the next pointer waits for that.
 * Hold: press and stay down while the next pointers carry on. A hold lasts a set time, until the sequence
 * (one round) ends, or forever (until Pause or Stop, even across rounds).
 * Swipe: press at its start, drag in a straight line to its end over a set time, release. The next pointer
 * waits for it to finish. With a swipe time of Forever it stays down and swings back and forth between its two
 * points at a steady speed until Pause or Stop, like a hold that never ends, and the next pointer carries on at once.
 * Every pointer has a wait after it (its own, or the default one) before the next pointer starts.
 *
 * A run works on a snapshot of the pointers taken when it starts, so moving pointers while it is paused
 * does not change where it presses. Pause lifts everything; Resume carries on from the next pointer.
 */
object Macro {
    const val STOPPED = 0
    const val PLAYING = 1
    const val PAUSED = 2

    const val TAP = 0
    const val HOLD = 1
    const val LONG = 2
    const val SWIPE = 3

    const val NO_WAIT = -1L
    const val FOREVER = -1L
    const val MAX_MS = 604_800_000L   // 7 days
    private const val TAP_MS = 45L
    private const val MIN_GAP = 20L
    const val SWIPE_MS = 300L
    const val SWING_SPEED = 1000        // pixels per second
    const val SWING_MAX_SPEED = 20_000
    private const val SWIPE_STEP = 10L
    private const val SWIPE_MAX_MS = 60_000L

    /**
     * A pointer. Position is a fraction (0..1) of the picture shown in the viewer. [dur] is in ms. For a hold,
     * 0 means until the sequence ends and [FOREVER] means until Pause or Stop. [wait] is the wait after it in ms,
     * or [NO_WAIT] for the default. For a swipe, [dur] is how long the drag takes and ([ex], [ey]) is where it ends;
     * a [dur] of [FOREVER] makes it a swing: it stays down and goes back and forth at [speed] pixels per second.
     */
    class Pt(var fx: Float, var fy: Float, var kind: Int = TAP, var dur: Long = 0L, var wait: Long = NO_WAIT,
             var ex: Float = fx, var ey: Float = fy, var speed: Int = SWING_SPEED) {
        val swing: Boolean get() = kind == SWIPE && dur == FOREVER
        fun letter(): String = when (kind) { HOLD -> "H"; LONG -> "L"; SWIPE -> if (swing) "W" else "S"; else -> "T" }
        fun copy(): Pt = Pt(fx, fy, kind, dur, wait, ex, ey, speed)
    }

    class Cfg {
        var pts: List<Pt> = emptyList()
        var interval = 500L
        var loops = 0          // 0 = forever, 1 = once, N = N times
        var minutes = 0        // 0 = no time limit
        var countdown = 3      // seconds before a fresh start
        fun copy(): Cfg = Cfg().also {
            it.pts = pts.map { p -> p.copy() }
            it.interval = interval
            it.loops = loops
            it.minutes = minutes
            it.countdown = countdown
        }
    }

    class Mac(var name: String, val cfg: Cfg) {
        fun copy(): Mac = Mac(name, cfg.copy())
    }

    class MacSet(val list: MutableList<Mac>, var active: Int)

    /** Called when a run starts, pauses, resumes or ends. */
    @Volatile var onState: (() -> Unit)? = null

    /** Called on the macro thread when a pointer goes down (true) or up (false). The number is its place in the sequence. */
    @Volatile var onPress: ((Int, Boolean) -> Unit)? = null

    // Above normal priority: a heavy app on the hidden display must not starve the timing of the taps and swipes.
    private val thread = HandlerThread("macro", android.os.Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
    /** How long a run waits for the display service to come back before it gives up. */
    private const val LOST_MS = 90_000L
    private val handler = Handler(thread.looper)
    private val runners = ConcurrentHashMap<Int, Runner>()

    private fun changed() { try { onState?.invoke() } catch (_: Throwable) {} }

    /** All of a run's work happens on the macro thread, one piece at a time. */
    private class Runner(
        val id: Int, val pts: List<Pt>, val interval: Long, val loops: Int, minutes: Int,
        @Volatile var dw: Int, @Volatile var dh: Int, @Volatile var rot: Int,
    ) {
        @Volatile var state = PLAYING
        @Volatile var gen = 0
        private var idx = 0                              // the next pointer to start
        private var cycles = 0
        private val active = ArrayList<Int>()            // pointer ids currently down, in the order they went down
        @Volatile var pressedNow: Set<Int> = emptySet()  // a copy of [active] the screen can read from any thread
        private val pos = HashMap<Int, FloatArray>()
        private val held = HashMap<Int, Long>()          // holds that are down -> when they let go (0 = end of round, FOREVER = never)
        private var downTime = 0L
        private var next: (() -> Unit)? = null           // what happens next, and when
        private var dueAt = 0L
        private var longIdx = -1                         // a long press that is in progress
        private var pendingNext: (() -> Unit)? = null    // what to do on resume
        private var pendingIn = 0L
        private val resumeHolds = ArrayList<Pair<Int, Long>>()
        private var limitLeft = if (minutes > 0) minutes * 60_000L else -1L
        private var limitStart = 0L

        /** Runs [block] after [ms], unless the run was paused or stopped meanwhile. */
        fun later(ms: Long, block: () -> Unit) {
            val g = gen
            handler.postDelayed({ if (gen == g && state == PLAYING) block() }, ms)
        }

        private fun go(ms: Long, a: () -> Unit) {
            next = a
            dueAt = SystemClock.uptimeMillis() + ms
            later(ms) { next = null; a() }
        }

        private fun armLimit() {
            if (limitLeft < 0) return
            limitStart = SystemClock.uptimeMillis()
            later(limitLeft) { end() }
        }

        private fun gapOf(p: Pt): Long = (if (p.wait >= 0) p.wait else interval).coerceAtLeast(MIN_GAP)

        fun begin() {
            armLimit()
            startCycle()
        }

        private fun startCycle() {
            if (pts.isEmpty()) { end(); return }
            if (Vd.service == null) {
                // Ride out a short loss of the service (it gets reconnected in the background) instead of stopping.
                lost("not connected to the hidden display service")
                if (!failed) later(1000) { startCycle() }
                return
            }
            lostAt = 0L
            idx = 0
            step()
        }

        private fun step() {
            if (idx >= pts.size) { finish(); return }
            val i = idx
            val p = pts[i]
            val pid = i % 30
            val xy = map(dw, dh, rot, p)
            val wasDown = active.contains(pid) // a hold or swing that is still down from an earlier round
            press(pid, xy[0], xy[1])
            val last = i == pts.size - 1
            val d = p.dur.coerceAtLeast(50L)
            var ends = 0L
            when (p.kind) {
                LONG -> {
                    longIdx = i
                    later(d) { release(pid); if (longIdx == i) longIdx = -1 }
                    ends = d
                }
                HOLD -> {
                    if (p.dur > 0) {
                        held[pid] = SystemClock.uptimeMillis() + d
                        later(d) { release(pid) }
                        if (last) ends = d
                    } else if (p.dur == FOREVER) {
                        held[pid] = FOREVER
                    } else {
                        held[pid] = 0L
                    }
                }
                SWIPE -> if (p.swing) {
                    // Stays down and swings back and forth until Pause or Stop. The next pointer carries on at once.
                    held[pid] = FOREVER
                    if (!wasDown) swingAlong(pid, p, SystemClock.uptimeMillis(), swingLeg(p))
                } else {
                    // Drag from the start to the end over the set time. A pause during it starts it again from the beginning.
                    val total = d.coerceAtMost(SWIPE_MAX_MS)
                    longIdx = i
                    swipeAlong(pid, p, SystemClock.uptimeMillis(), total)
                    later(total) {
                        if (active.contains(pid)) {
                            pos[pid] = mapXY(dw, dh, rot, p.ex, p.ey)
                            send(MotionEvent.ACTION_MOVE, 0)
                        }
                        release(pid)
                        if (longIdx == i) longIdx = -1
                    }
                    ends = total
                }
                else -> {
                    later(TAP_MS) { release(pid) }
                    ends = TAP_MS
                }
            }
            idx++
            if (last) {
                // A last pointer that holds with no end keeps the run going until Pause or Stop.
                if ((p.kind == HOLD && p.dur <= 0) || (p.kind == SWIPE && p.swing)) return
                go(ends) { finish() }
            } else {
                go(ends + gapOf(p)) { step() }
            }
        }

        /** Moves a swipe's finger a little further along its line, again and again until the time is up. */
        private fun swipeAlong(pid: Int, p: Pt, t0: Long, total: Long) {
            later(SWIPE_STEP) {
                if (!active.contains(pid)) return@later
                val f = ((SystemClock.uptimeMillis() - t0).toFloat() / total).coerceIn(0f, 1f)
                pos[pid] = mapXY(dw, dh, rot, p.fx + (p.ex - p.fx) * f, p.fy + (p.ey - p.fy) * f)
                send(MotionEvent.ACTION_MOVE, 0)
                if (f < 1f) swipeAlong(pid, p, t0, total)
            }
        }

        /** How long one way of a swing takes at its steady speed. */
        private fun swingLeg(p: Pt): Long {
            val a = mapXY(dw, dh, rot, p.fx, p.fy)
            val b = mapXY(dw, dh, rot, p.ex, p.ey)
            val dist = Math.hypot((b[0] - a[0]).toDouble(), (b[1] - a[1]).toDouble())
            return (dist / p.speed.coerceAtLeast(1) * 1000.0).toLong().coerceAtLeast(50L)
        }

        /** Swings a held finger back and forth between a swipe's two points, one way per [oneWay] ms, until it is lifted. */
        private fun swingAlong(pid: Int, p: Pt, t0: Long, oneWay: Long) {
            later(SWIPE_STEP) {
                if (!active.contains(pid)) return@later
                val ph = ((SystemClock.uptimeMillis() - t0) % (2 * oneWay)).toFloat() / oneWay
                val f = if (ph <= 1f) ph else 2f - ph
                pos[pid] = mapXY(dw, dh, rot, p.fx + (p.ex - p.fx) * f, p.fy + (p.ey - p.fy) * f)
                send(MotionEvent.ACTION_MOVE, 0)
                swingAlong(pid, p, t0, oneWay)
            }
        }

        /** The end of a round: lets go of everything except holds that are meant to last forever. */
        private fun finish() {
            for (pid in ArrayList(active)) if (held[pid] != FOREVER) release(pid)
            cycles++
            if (loops != 0 && cycles >= loops) end() else go(gapOf(pts.last())) { startCycle() }
        }

        private fun end() {
            state = STOPPED
            runners.remove(id, this)
            releaseAll()
            changed()
        }

        fun doPause() {
            val now = SystemClock.uptimeMillis()
            if (limitLeft >= 0) limitLeft = (limitLeft - (now - limitStart)).coerceAtLeast(0L)
            resumeHolds.clear()
            for ((pid, rel) in held) {
                if (rel <= 0L) resumeHolds.add(pid to rel)
                else if (rel - now > 30) resumeHolds.add(pid to (rel - now))
            }
            if (longIdx >= 0) {
                // A long press that was cut short starts again from the beginning.
                idx = longIdx
                longIdx = -1
                pendingNext = { step() }
                pendingIn = 0L
            } else {
                pendingNext = next
                pendingIn = (dueAt - now).coerceAtLeast(0L)
            }
            next = null
            releaseAll()
        }

        fun doResume() {
            val now = SystemClock.uptimeMillis()
            armLimit()
            for ((pid, rem) in resumeHolds) {
                val p = pts.getOrNull(pid) ?: continue
                val xy = map(dw, dh, rot, p)
                press(pid, xy[0], xy[1])
                if (rem > 0) {
                    held[pid] = now + rem
                    later(rem) { release(pid) }
                } else {
                    held[pid] = rem
                }
                if (p.swing) swingAlong(pid, p, now, swingLeg(p))
            }
            resumeHolds.clear()
            val a = pendingNext
            pendingNext = null
            if (a != null) go(pendingIn, a)
        }

        private var failed = false

        /** The hidden display can't be reached any more: say so in the debug log and stop, instead of "playing" on. */
        private fun fail(why: String) {
            if (failed) return
            failed = true
            Debug.write("macro: stopped, $why")
            handler.post { if (state != STOPPED) end() }
        }

        private var lostAt = 0L

        /** The service can't be reached right now. Waits for it, and only gives up after [LOST_MS]. */
        private fun lost(why: String) {
            val now = SystemClock.uptimeMillis()
            if (lostAt == 0L) { lostAt = now; Debug.write("macro: lost the display service ($why), waiting for it to come back") }
            else if (now - lostAt > LOST_MS) fail(why)
        }

        private fun send(action: Int, actionIndex: Int) {
            val svc = Vd.service
            if (svc == null) { lost("not connected to the hidden display service"); return }
            val n = active.size
            val ids = IntArray(n) { active[it] }
            val xs = FloatArray(n) { pos[active[it]]!![0] }
            val ys = FloatArray(n) { pos[active[it]]!![1] }
            try {
                svc.touchPointersAt(id, action, actionIndex, downTime, SystemClock.uptimeMillis(), ids, xs, ys)
                if (lostAt != 0L) { lostAt = 0L; Debug.write("macro: the display service is back") }
            }
            catch (t: android.os.RemoteException) { lost("the display service stopped answering: $t") }
            catch (_: Throwable) {}
        }

        private fun press(pid: Int, x: Float, y: Float) {
            if (active.contains(pid)) return
            if (active.isEmpty()) downTime = SystemClock.uptimeMillis()
            active.add(pid)
            pos[pid] = floatArrayOf(x, y)
            pressedNow = HashSet(active)
            if (active.size == 1) send(MotionEvent.ACTION_DOWN, 0) else send(MotionEvent.ACTION_POINTER_DOWN, active.size - 1)
            val cb = onPress
            cb?.invoke(pid, true)
        }

        private fun release(pid: Int) {
            val i = active.indexOf(pid)
            if (i < 0) return
            if (active.size == 1) send(MotionEvent.ACTION_UP, 0) else send(MotionEvent.ACTION_POINTER_UP, i)
            active.removeAt(i)
            pressedNow = HashSet(active)
            pos.remove(pid)
            held.remove(pid)
            val cb = onPress
            cb?.invoke(pid, false)
        }

        fun releaseAll() { while (active.isNotEmpty()) release(active.last()) }
    }

    /** Picture position -> the display's own (rotated) coordinates, the same mapping the viewer uses for a finger. */
    private fun map(dw: Int, dh: Int, rot: Int, p: Pt): FloatArray = mapXY(dw, dh, rot, p.fx, p.fy)

    private fun mapXY(dw: Int, dh: Int, rot: Int, fx: Float, fy: Float): FloatArray {
        val bx = (fx * dw).coerceIn(0f, (dw - 1).toFloat())
        val by = (fy * dh).coerceIn(0f, (dh - 1).toFloat())
        return when (rot) {
            1 -> floatArrayOf(by, (dw - 1).toFloat() - bx)
            3 -> floatArrayOf((dh - 1).toFloat() - by, bx)
            2 -> floatArrayOf((dw - 1).toFloat() - bx, (dh - 1).toFloat() - by)
            else -> floatArrayOf(bx, by)
        }
    }

    // ---- control ----

    fun state(id: Int): Int = runners[id]?.state ?: STOPPED

    /** The pointers as they were when the run started (null when nothing is running or paused). */
    fun snapshot(id: Int): List<Pt>? = runners[id]?.pts

    /** The pointers that are down right now (a hold keeps one down for a long time). */
    fun pressed(id: Int): Set<Int> = runners[id]?.pressedNow ?: emptySet()

    fun start(id: Int, c: Cfg, dw: Int, dh: Int, rot: Int) {
        stop(id)
        val r = Runner(id, c.pts.map { it.copy() }, c.interval, c.loops, c.minutes, dw, dh, rot)
        runners[id] = r
        handler.post { r.begin() }
        changed()
    }

    /** Keeps a run's picture size and rotation up to date. */
    fun geometry(id: Int, dw: Int, dh: Int, rot: Int) {
        val r = runners[id] ?: return
        r.dw = dw; r.dh = dh; r.rot = rot
    }

    /** Lifts everything that is held. Resume carries on from the next pointer. */
    fun pause(id: Int) {
        val r = runners[id] ?: return
        if (r.state != PLAYING) return
        r.state = PAUSED
        r.gen++
        handler.post { r.doPause() }
        changed()
    }

    fun resume(id: Int) {
        val r = runners[id] ?: return
        if (r.state != PAUSED) return
        r.state = PLAYING
        r.gen++
        handler.post { r.doResume() }
        changed()
    }

    fun stop(id: Int) {
        val r = runners.remove(id) ?: return
        r.state = STOPPED
        r.gen++
        handler.post { r.releaseAll() }
        changed()
    }

    fun anyActive(): Boolean = runners.values.any { it.state != STOPPED }
    fun anyPlaying(): Boolean = runners.values.any { it.state == PLAYING }


    // ---- saved per app ----

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("macro", Context.MODE_PRIVATE)

    private fun cfgJson(c: Cfg): JSONObject = JSONObject().apply {
        put("interval", c.interval)
        put("loops", c.loops)
        put("minutes", c.minutes)
        put("countdown", c.countdown)
        put("pts", JSONArray().also { a ->
            for (p in c.pts) a.put(JSONArray().put(p.fx.toDouble()).put(p.fy.toDouble()).put(p.kind).put(p.dur).put(p.wait).put(p.ex.toDouble()).put(p.ey.toDouble()).put(p.speed))
        })
    }

    /** What a macro looks like, ignoring its name. Two macros with the same signature are the same. */
    fun macSig(m: Mac): String = cfgJson(m.cfg).toString()

    private fun parseCfg(o: JSONObject): Cfg {
        val c = Cfg()
        c.interval = o.optLong("interval", 500L)
        c.loops = o.optInt("loops", 0)
        c.minutes = o.optInt("minutes", 0)
        c.countdown = o.optInt("countdown", 3)
        val a = o.optJSONArray("pts") ?: JSONArray()
        c.pts = (0 until a.length()).map { i ->
            val x = a.getJSONArray(i)
            val fx = x.getDouble(0).toFloat()
            val fy = x.getDouble(1).toFloat()
            val hasEnd = x.length() > 6 // older saves have no end point
            Pt(fx, fy, x.getInt(2), x.getLong(3), x.getLong(4), if (hasEnd) x.getDouble(5).toFloat() else fx, if (hasEnd) x.getDouble(6).toFloat() else fy,
               (if (x.length() > 7) x.getInt(7) else SWING_SPEED).let { if (it < 50) SWING_SPEED else it })
        }
        return c
    }

    fun saveSet(ctx: Context, pkg: String, s: MacSet) {
        val o = JSONObject()
        o.put("active", s.active)
        o.put("list", JSONArray().also { a ->
            for (m in s.list) a.put(JSONObject().put("name", m.name).put("cfg", cfgJson(m.cfg)))
        })
        prefs(ctx).edit().putString("set_$pkg", o.toString()).apply()
    }

    fun loadSet(ctx: Context, pkg: String): MacSet {
        val p = prefs(ctx)
        try {
            val raw = p.getString("set_$pkg", null)
            if (raw != null) {
                val o = JSONObject(raw)
                val a = o.getJSONArray("list")
                val list = (0 until a.length()).map { i ->
                    val m = a.getJSONObject(i)
                    Mac(m.optString("name", "Macro ${i + 1}"), parseCfg(m.getJSONObject("cfg")))
                }.toMutableList()
                if (list.isNotEmpty()) return MacSet(list, o.optInt("active", 0).coerceIn(0, list.lastIndex))
            }
        } catch (_: Throwable) {}
        // The older single-macro format: "interval;loop;fx,fy,kind,dur,wait|...".
        val c = Cfg()
        try {
            val old = p.getString(pkg, null)
            if (old != null) {
                val parts = old.split(";", limit = 3)
                c.interval = parts[0].toLong()
                c.loops = if (parts[1] == "1") 0 else 1
                c.pts = parts[2].split("|").filter { it.isNotEmpty() }.map {
                    val f = it.split(",")
                    var dur = f.getOrNull(3)?.toLong() ?: 0L
                    Pt(f[0].toFloat(), f[1].toFloat(), f.getOrNull(2)?.toInt() ?: TAP, dur, f.getOrNull(4)?.toLong() ?: NO_WAIT)
                }
            }
        } catch (_: Throwable) {}
        return MacSet(mutableListOf(Mac("Macro 1", c)), 0)
    }
}
