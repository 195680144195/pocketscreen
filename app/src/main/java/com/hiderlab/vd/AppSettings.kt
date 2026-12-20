package com.hiderlab.vd

import android.content.Context

/** User preferences that are plain on/off switches. */
object AppSettings {
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val perApp = listOf("audio_focus", "auto_at", "auto_bat", "auto_min", "auto_temp", "back", "fps", "freeze_off", "fs", "hz", "kb", "macro", "touch", "vd_flags")

    /** Drops the settings saved for one app, for when it has been uninstalled. */
    fun forgetApp(c: Context, pkg: String) {
        val e = p(c).edit()
        for (k in perApp) e.remove("${k}_$pkg")
        e.apply()
    }

    /** When on, the keyboard only appears from the keyboard icon in the viewer. Off by default. */
    fun suppressKeyboard(c: Context): Boolean = p(c).getBoolean("suppress_kb", false)
    fun setSuppressKeyboard(c: Context, on: Boolean) { p(c).edit().putBoolean("suppress_kb", on).apply() }

    /** When on (default), the back gesture in the viewer is sent to the app. Off: it is swallowed. */
    fun backGesture(c: Context): Boolean = p(c).getBoolean("back_gesture", true)
    fun setBackGesture(c: Context, on: Boolean) { p(c).edit().putBoolean("back_gesture", on).apply() }

    /** Per-app overrides for the two viewer options above. -1 = use the Settings value, 0 = off, 1 = on. */
    fun appBackGesture(c: Context, pkg: String): Int = p(c).getInt("back_$pkg", -1)
    fun setAppBackGesture(c: Context, pkg: String, v: Int) { p(c).edit().putInt("back_$pkg", v).apply() }
    fun appSuppressKeyboard(c: Context, pkg: String): Int = p(c).getInt("kb_$pkg", -1)
    fun setAppSuppressKeyboard(c: Context, pkg: String, v: Int) { p(c).edit().putInt("kb_$pkg", v).apply() }
    fun effectiveBackGesture(c: Context, pkg: String): Boolean =
        appBackGesture(c, pkg).let { if (it < 0) backGesture(c) else it == 1 }
    fun effectiveSuppressKeyboard(c: Context, pkg: String): Boolean =
        appSuppressKeyboard(c, pkg).let { if (it < 0) suppressKeyboard(c) else it == 1 }

    /** Launch apps with "exclude from Recents" so they don't show there while on a hidden display. On by default. */
    fun hideFromRecents(c: Context): Boolean = p(c).getBoolean("hide_recents", true)
    fun setHideFromRecents(c: Context, on: Boolean) { p(c).edit().putBoolean("hide_recents", on).apply() }

    /** Stop everything when the battery is at or below this percent and not charging. 0 = off. */
    fun autoStopBattery(c: Context): Int = p(c).getInt("auto_battery", 0)
    fun setAutoStopBattery(c: Context, v: Int) { p(c).edit().putInt("auto_battery", v).apply() }

    /** Stop an app after it has run this many minutes on a hidden display. 0 = off. */
    fun autoStopMinutes(c: Context): Int = p(c).getInt("auto_minutes", 0)
    fun setAutoStopMinutes(c: Context, v: Int) { p(c).edit().putInt("auto_minutes", v).apply() }

    /** Stop everything when the battery temperature reaches this many degrees C. 0 = off. Charging or not. */
    fun autoStopTemp(c: Context): Int = p(c).getInt("auto_temp", 0)
    fun setAutoStopTemp(c: Context, v: Int) { p(c).edit().putInt("auto_temp", v).apply() }

    /**
     * Stop an app at a clock time. The value is minute-of-day + 1 (1 = 00:00, 1440 = 23:59), 0 = off.
     * It means the next time the clock reaches it after the app is launched, once.
     */
    fun autoStopAt(c: Context): Int = p(c).getInt("auto_at", 0)
    fun setAutoStopAt(c: Context, v: Int) { p(c).edit().putInt("auto_at", v).apply() }

    /** Show one app's frames per second in the viewer: a pill at the top, or a floating counter in full screen. Off by default: reading it is a small system call every second. */
    fun showFps(c: Context, pkg: String): Boolean = p(c).getBoolean("fps_$pkg", false)
    fun setShowFps(c: Context, pkg: String, on: Boolean) { p(c).edit().putBoolean("fps_$pkg", on).apply() }


    /** Show memory and CPU on each running app. On by default; turning it off makes refreshing faster. */
    fun showStats(c: Context): Boolean = p(c).getBoolean("show_stats", true)
    fun setShowStats(c: Context, on: Boolean) { p(c).edit().putBoolean("show_stats", on).apply() }

    /** Open this app's viewer in full screen. Per app, off by default. */
    fun fullscreen(c: Context, pkg: String): Boolean = p(c).getBoolean("fs_$pkg", false)
    fun setFullscreen(c: Context, pkg: String, on: Boolean) { p(c).edit().putBoolean("fs_$pkg", on).apply() }

    /** A muted app may still take audio focus. Off by default; when on, the app can pause other apps' audio. */
    fun audioFocus(c: Context, pkg: String): Boolean = p(c).getBoolean("audio_focus_$pkg", false)
    fun setAudioFocus(c: Context, pkg: String, on: Boolean) { p(c).edit().putBoolean("audio_focus_$pkg", on).apply() }

    /**
     * Where the full screen bubble rests: which side, and how far down (0..1). Portrait and landscape each keep their
     * own spot, and moving one never moves the other.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun bubbleKey(c: Context, base: String, land: Boolean) = if (land) base + "_land" else base
    fun bubbleRight(c: Context, land: Boolean = false): Boolean = p(c).getBoolean(bubbleKey(c, "bubble_right", land), true)
    fun bubbleY(c: Context, land: Boolean = false): Float = p(c).getFloat(bubbleKey(c, "bubble_y", land), 0.25f)
    fun setBubble(c: Context, right: Boolean, y: Float, land: Boolean = false) {
        val sfx = if (land) "_land" else ""
        p(c).edit().putBoolean("bubble_right$sfx", right).putFloat("bubble_y$sfx", y).putFloat("bubble_x$sfx", -1f).apply()
    }

    /** Whether the bubble sticks to the left or right edge when let go (the default), or stays wherever it is dropped. */
    fun bubbleSnap(c: Context): Boolean = p(c).getBoolean("bubble_snap", true)
    fun setBubbleSnap(c: Context, on: Boolean) { p(c).edit().putBoolean("bubble_snap", on).apply() }

    /** How far across the screen (0..1) the bubble rests when it isn't snapped to an edge; -1 until it has been placed freely. */
    fun bubbleX(c: Context, land: Boolean = false): Float = p(c).getFloat(bubbleKey(c, "bubble_x", land), -1f)
    fun setBubbleFree(c: Context, x: Float, y: Float, land: Boolean = false) {
        val sfx = if (land) "_land" else ""
        p(c).edit().putFloat("bubble_x$sfx", x).putFloat("bubble_y$sfx", y).putBoolean("bubble_right$sfx", x > 0.5f).apply()
    }

    /** The opened bubbles close by themselves after this many seconds without a touch (0 = never). */
    fun bubbleCollapseSecs(c: Context): Int = p(c).getInt("bubble_collapse", 5).coerceIn(0, 120)
    fun setBubbleCollapseSecs(c: Context, v: Int) { p(c).edit().putInt("bubble_collapse", v.coerceIn(0, 120)).apply() }

    /** Where the floating FPS counter rests (0..1 across and down the viewer). Portrait and landscape each keep their own spot. */
    fun fpsX(c: Context, land: Boolean = false): Float = p(c).getFloat(bubbleKey(c, "fps_pos_x", land), 0.03f)
    fun fpsY(c: Context, land: Boolean = false): Float = p(c).getFloat(bubbleKey(c, "fps_pos_y", land), 0.08f)
    fun setFpsPos(c: Context, x: Float, y: Float, land: Boolean = false) {
        val sfx = if (land) "_land" else ""
        p(c).edit().putFloat("fps_pos_x$sfx", x).putFloat("fps_pos_y$sfx", y).apply()
    }

    /** "Show taps": a small circle where a finger touches the viewer. */
    fun showTaps(c: Context): Boolean = p(c).getBoolean("show_taps", false)
    fun setShowTaps(c: Context, on: Boolean) { p(c).edit().putBoolean("show_taps", on).apply() }

    /** Per-app auto-stop. -1 means "use the default from Settings", 0 means off. */
    fun appBattery(c: Context, pkg: String): Int = p(c).getInt("auto_bat_$pkg", -1)
    fun setAppBattery(c: Context, pkg: String, v: Int) { p(c).edit().putInt("auto_bat_$pkg", v).apply() }
    fun appTemp(c: Context, pkg: String): Int = p(c).getInt("auto_temp_$pkg", -1)
    fun setAppTemp(c: Context, pkg: String, v: Int) { p(c).edit().putInt("auto_temp_$pkg", v).apply() }
    fun appMinutes(c: Context, pkg: String): Int = p(c).getInt("auto_min_$pkg", -1)
    fun setAppMinutes(c: Context, pkg: String, v: Int) { p(c).edit().putInt("auto_min_$pkg", v).apply() }

    fun appAt(c: Context, pkg: String): Int = p(c).getInt("auto_at_$pkg", -1)
    fun setAppAt(c: Context, pkg: String, v: Int) { p(c).edit().putInt("auto_at_$pkg", v).apply() }
    fun effectiveAt(c: Context, pkg: String): Int = appAt(c, pkg).let { if (it < 0) autoStopAt(c) else it }

    fun effectiveBattery(c: Context, pkg: String): Int = appBattery(c, pkg).let { if (it < 0) autoStopBattery(c) else it }
    fun effectiveTemp(c: Context, pkg: String): Int = appTemp(c, pkg).let { if (it < 0) autoStopTemp(c) else it }
    fun effectiveMinutes(c: Context, pkg: String): Int = appMinutes(c, pkg).let { if (it < 0) autoStopMinutes(c) else it }

    /** Refresh rate of new hidden displays, in Hz. 0 = the phone's own rate. */
    const val MAX_HZ = 144
    fun refreshRate(c: Context): Int = p(c).getInt("refresh_hz", 0)
    fun setRefreshRate(c: Context, v: Int) { p(c).edit().putInt("refresh_hz", v).apply() }
    /** Per-app rate. -1 = use the Settings value, 0 = the phone's own rate. */
    fun appRefreshRate(c: Context, pkg: String): Int = p(c).getInt("hz_$pkg", -1)
    fun setAppRefreshRate(c: Context, pkg: String, v: Int) { p(c).edit().putInt("hz_$pkg", v).apply() }
    fun effectiveRefreshRate(c: Context, pkg: String): Int =
        appRefreshRate(c, pkg).let { if (it < 0) refreshRate(c) else it }.coerceIn(0, MAX_HZ)

    /** Per app: pause the app while the screen is off and resume it when the screen comes on. Off by default. */
    fun freezeWhenOff(c: Context, pkg: String): Boolean = p(c).getBoolean("freeze_off_$pkg", false)
    fun setFreezeWhenOff(c: Context, pkg: String, on: Boolean) { p(c).edit().putBoolean("freeze_off_$pkg", on).apply() }

    /** Ask "Launch X?" before Quick launch or a Relaunch button starts an app. Off by default: quick launch is meant to be one tap. */
    fun confirmStop(c: Context): Boolean = p(c).getBoolean("confirm_stop", true)
    fun setConfirmStop(c: Context, on: Boolean) { p(c).edit().putBoolean("confirm_stop", on).apply() }
    fun confirmLaunch(c: Context): Boolean = p(c).getBoolean("confirm_launch", false)
    fun setConfirmLaunch(c: Context, on: Boolean) { p(c).edit().putBoolean("confirm_launch", on).apply() }

    /** How visible the "exit full screen" bubble is, 0 (invisible) to 100. */
    fun exitOpacity(c: Context): Int = p(c).getInt("exit_opacity", 75).coerceIn(0, 100)
    fun setExitOpacity(c: Context, v: Int) { p(c).edit().putInt("exit_opacity", v.coerceIn(0, 100)).apply() }

    /** Keeps the viewer in the display's orientation, so turning the phone never rotates it. */
    fun lockRotation(c: Context): Boolean = p(c).getBoolean("lock_rotation", true)
    fun setLockRotation(c: Context, v: Boolean) { p(c).edit().putBoolean("lock_rotation", v).apply() }

    /** Size of the floating buttons as a percentage of the default 44 dp. */
    fun floatScale(c: Context): Int = p(c).getInt("float_scale", 100).coerceIn(70, 150)
    fun setFloatScale(c: Context, v: Int) { p(c).edit().putInt("float_scale", v.coerceIn(70, 150)).apply() }
    fun floatDp(c: Context): Int = Math.round(44f * floatScale(c) / 100f)

    /** Seconds without a touch before the exit bubble fades; 0 = it never fades. */
    fun exitFadeSecs(c: Context): Int = p(c).getInt("exit_fade_secs", 0).coerceIn(0, 60)
    fun setExitFadeSecs(c: Context, v: Int) { p(c).edit().putInt("exit_fade_secs", v.coerceIn(0, 60)).apply() }

    /** How visible the exit bubble is once it has faded, 0 (invisible) to 100. */
    fun exitFadedOpacity(c: Context): Int = p(c).getInt("exit_faded_opacity", 0).coerceIn(0, 100)
    fun setExitFadedOpacity(c: Context, v: Int) { p(c).edit().putInt("exit_faded_opacity", v.coerceIn(0, 100)).apply() }



    /** True while the floating buttons (macro and exit full screen) are locked in place. */
    fun uiLocked(c: Context): Boolean = p(c).getBoolean("ui_locked", false)
    fun setUiLocked(c: Context, on: Boolean) { p(c).edit().putBoolean("ui_locked", on).apply() }

    /** Per app: whether touches on the display reach the app. Off makes the viewer view-only. On by default. */
    fun touchInput(c: Context, pkg: String): Boolean = p(c).getBoolean("touch_$pkg", true)
    fun setTouchInput(c: Context, pkg: String, on: Boolean) { p(c).edit().putBoolean("touch_$pkg", on).apply() }

    /** Global virtual display flags: defaults to HYPEROS_SAFE (no system decorations + no steal top focus). */
    fun vdFlags(c: Context): Int = p(c).getInt("vd_flags", VdFlags.HYPEROS_SAFE)
    fun setVdFlags(c: Context, flags: Int) { p(c).edit().putInt("vd_flags", flags).apply() }

    /** Per-app virtual display flags: VdFlags.FOLLOW_GLOBAL (-2) = follow global; -1 = auto; >= 0 = explicit bitmask. */
    fun appVdFlags(c: Context, pkg: String): Int = p(c).getInt("vd_flags_$pkg", VdFlags.FOLLOW_GLOBAL)
    fun setAppVdFlags(c: Context, pkg: String, flags: Int) {
        val e = p(c).edit()
        if (flags == VdFlags.FOLLOW_GLOBAL) e.remove("vd_flags_$pkg") else e.putInt("vd_flags_$pkg", flags)
        e.apply()
    }
    fun effectiveVdFlags(c: Context, pkg: String): Int =
        appVdFlags(c, pkg).let { if (it == VdFlags.FOLLOW_GLOBAL) vdFlags(c) else it }

    /** When custom virtual display flags fail to create a display, fall back to FULL -> MID -> BASE automatically. */
    fun vdFlagsFallback(c: Context): Boolean = p(c).getBoolean("vd_flags_fallback", true)
    fun setVdFlagsFallback(c: Context, on: Boolean) { p(c).edit().putBoolean("vd_flags_fallback", on).apply() }

    /** Use scrcpy / Ynkcc VirtualDisplay style DisplayManager.createVirtualDisplay + requestDisplayPower. On by default. */
    fun vdUseDisplayManager(c: Context): Boolean = p(c).getBoolean("vd_use_dm", true)
    fun setVdUseDisplayManager(c: Context, on: Boolean) { p(c).edit().putBoolean("vd_use_dm", on).apply() }

    /** Virtual display name or prefix (trailing '_' gets a timestamp suffix, e.g. "Shizuku_VD_"). */
    const val DEFAULT_VD_NAME = "Shizuku_VD_"
    fun vdName(c: Context): String = p(c).getString("vd_name", DEFAULT_VD_NAME)?.trim().orEmpty().ifEmpty { DEFAULT_VD_NAME }
    fun setVdName(c: Context, name: String) {
        val clean = name.trim().ifEmpty { DEFAULT_VD_NAME }
        p(c).edit().putString("vd_name", clean).apply()
    }
}
