package com.hiderlab.vd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Hears that an app was uninstalled even while PocketScreen is closed, and forgets what was saved for it
 * (its Quick launch entry, how it ended, its timers and settings). An update doesn't send this, only a real removal.
 */
class PackageReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
        val pkg = i.data?.schemeSpecificPart ?: return
        try { Vd.forgetApp(c.applicationContext, pkg) } catch (_: Throwable) {}
    }
}
