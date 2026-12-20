package com.hiderlab.vd

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView

/** A Material-style icon from a vector drawable, tinted at draw time, so it is always sharp. */
class GlyphView(ctx: Context, glyph: Int) : ImageView(ctx) {
    companion object {
        const val PLAY = 0
        const val PAUSE = 1
        const val STOP = 2
        const val CLOSE = 3
        const val ADD = 4
        const val EDIT = 5
        const val TRASH = 6
        const val COPY = 7
        const val GEAR = 8
        const val CHECK = 9
        const val UNDO = 10
        const val TARGET = 11
        const val LIST = 12
        const val LEFT = 13
        const val RIGHT = 14
        const val EYE = 15
        const val EYE_OFF = 16
        private val RES = intArrayOf(
            R.drawable.ic_g_play, R.drawable.ic_g_pause, R.drawable.ic_g_stop, R.drawable.ic_g_close,
            R.drawable.ic_g_add, R.drawable.ic_g_edit, R.drawable.ic_g_trash, R.drawable.ic_g_copy,
            R.drawable.ic_g_gear, R.drawable.ic_g_check, R.drawable.ic_g_undo, R.drawable.ic_g_target,
            R.drawable.ic_g_list, R.drawable.ic_g_left, R.drawable.ic_g_right, R.drawable.ic_g_eye,
            R.drawable.ic_g_eye_off
        )
    }

    var glyph: Int = glyph
        set(v) { field = v; setImageResource(RES[v]) }
    var tint: Int = Color.WHITE
        set(v) { field = v; setColorFilter(v) }

    init {
        scaleType = ScaleType.FIT_CENTER
        setImageResource(RES[glyph])
        setColorFilter(Color.WHITE)
    }
}

/** A square button holding one [GlyphView]. Press and hold shows what it does. */
class IconButton(ctx: Context, glyph: Int, private val sizeDp: Int = 44, iconDp: Int = 22, private val desc: String = "") : FrameLayout(ctx) {
    val gv = GlyphView(ctx, glyph)

    init {
        val d = ctx.resources.displayMetrics.density
        addView(gv, LayoutParams((iconDp * d).toInt(), (iconDp * d).toInt(), Gravity.CENTER))
        contentDescription = desc
        fill(Ui.SURFACE2)
        gv.tint = Ui.TEXT
        setOnLongClickListener {
            if (desc.isNotEmpty()) Ui.toast(ctx, desc)
            true
        }
    }

    fun fill(color: Int) {
        background = Ui.shape(color, Ui.dpf(context, sizeDp * 0.32f))
    }
}

/**
 * A round button of the full screen bubble: a vector icon on a solid circle, so it stays sharp at any size.
 * The circle is never see-through by itself; the bubble opacity setting alone decides how visible it is.
 */
class BubbleView(ctx: Context, private var kind: Int, private var sizeDp: Int) : View(ctx) {
    companion object {
        private fun res(kind: Int): Int = when (kind) {
            IconView.CLOSE -> R.drawable.ic_b_close
            IconView.EXIT_FULLSCREEN -> R.drawable.ic_b_exit_fs
            IconView.FPS -> R.drawable.ic_b_fps
            IconView.TOUCH -> R.drawable.ic_b_touch
            IconView.TAPS -> R.drawable.ic_b_taps
            IconView.LOCK -> R.drawable.ic_b_lock
            IconView.UNLOCK -> R.drawable.ic_b_unlock
            IconView.MACRO -> R.drawable.ic_b_macro
            IconView.KEYBOARD -> R.drawable.ic_b_keyboard
            IconView.VOLUME -> R.drawable.ic_b_volume
            IconView.MUTED -> R.drawable.ic_b_muted
            else -> R.drawable.ic_b_bubble
        }

        /** The circle behind the icon: dark, or the app's green when the thing it controls is on. */
        fun look(ctx: Context, sizePx: Int, active: Boolean): GradientDrawable =
            if (active) Ui.shape(Ui.ACCENT_CONT, sizePx / 2f, Ui.ACCENT, Ui.dp(ctx, 1))
            else Ui.shape(Color.rgb(20, 24, 30), sizePx / 2f, Color.rgb(74, 82, 92), Ui.dp(ctx, 1))
    }

    private var icon: Drawable? = null

    var tint: Int = Color.WHITE
        set(v) { field = v; icon?.setTint(v); invalidate() }

    init { load() }

    private fun load() {
        icon = context.getDrawable(res(kind))?.mutate()
        icon?.setTint(tint)
    }

    fun setKind(k: Int) { if (k != kind) { kind = k; load(); invalidate() } }

    fun setSizeDp(s: Int) { if (s != sizeDp) { sizeDp = s; requestLayout() } }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val s = Ui.dp(context, sizeDp)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(c: Canvas) {
        val d = icon ?: return
        val ic = (minOf(width, height) * 0.58f).toInt()
        val l = (width - ic) / 2
        val t = (height - ic) / 2
        d.setBounds(l, t, l + ic, t + ic)
        d.draw(c)
    }
}
