package com.hiderlab.vd;

import android.view.Surface;
import android.view.SurfaceControl;

interface IVdService {
    void destroy() = 16777114;
    // "OK:<id> (flags=..)" or "ERR:..."; fps 0 = the phone's own refresh rate
    String createDisplay(int w, int h, int dpi, int fps) = 1;
    String releaseDisplay(int id) = 2;
    String exec(String cmd) = 3;
    // "id,w,h;id,w,h#lastInputError"
    String info() = 5;
    String setSurface(int id, in Surface s) = 6;
    String clearSurface(int id) = 7;
    oneway void touch(int id, int action, float x, float y) = 8;
    oneway void key(int id, int keyCode, int meta) = 9;
    // lines of "taskId|package" for standard tasks on a display
    String tasksOn(int displayId) = 10;
    int rotation(int id) = 11;
    // one raw key event (action = KeyEvent.ACTION_DOWN/UP) into the display
    oneway void keyEvent(int id, int action, int keyCode, int meta) = 12;
    // types text as key events (keeps shift/caps), for the on-screen keyboard
    oneway void typeText(int id, String text) = 13;
    // all fingers at once: action is the MotionEvent action, actionIndex the pointer it applies to
    oneway void touchPointers(int id, int action, int actionIndex, in int[] pointerIds, in float[] xs, in float[] ys) = 14;
    // the same, stamped with the times the finger really did it (uptimeMillis), so speed and flings come out right
    // however late the call arrives; a move that is already far too old is skipped, so lag can't pile up
    oneway void touchPointersAt(int id, int action, int actionIndex, long downTime, long eventTime, in int[] pointerIds, in float[] xs, in float[] ys) = 15;
    // memory and CPU of apps read straight from /proc. spec = "pkg" or "pkg|processName", comma separated.
    // Answer: "T:<total cpu ticks>" then one line per app: "pkg|cpu ticks|rss kB|pss kB or -1"
    String appStats(String spec) = 16;
    // turns a layer of the viewer upright while the display is rotated (rot 1, 2 or 3): "OK" or "ERR:..."
    String turnLayer(in SurfaceControl sc, int dw, int dh, int rot) = 17;
    // takes tasks out of the Recents screen. ids = task ids, comma separated. Answer: "OK <how many>" or "ERR:..."
    String removeTasks(String ids) = 18;
    // flags: -1 = auto fallback (FULL -> MID -> BASE); >= 0 = custom bitmask.
    // fallback: if true and custom flags fail, fall back to FULL -> MID -> BASE.
    String createDisplayWithFlags(int w, int h, int dpi, int fps, int flags, boolean fallback) = 19;
    // Same as createDisplayWithFlags, with explicit choice of DisplayManager (scrcpy/VirtualDisplay style) vs raw IDisplayManager.
    String createDisplayWithOptions(int w, int h, int dpi, int fps, int flags, boolean fallback, boolean useDisplayManager) = 20;
    // Live DisplayManagerGlobal / Display diagnostics for one display (or all non-default displays if id < 0).
    String displayDiag(int id) = 21;
    // Full display creation with configurable name (e.g. "Shizuku_VD_", "VD", "HiderLab").
    String createDisplayFull(String name, int w, int h, int dpi, int fps, int flags, boolean fallback, boolean useDisplayManager) = 22;
}
