package com.hiderlab.vd

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/** Where typed characters and key presses end up (the hidden display). */
interface InputSink {
    fun text(s: String)
    fun key(action: Int, code: Int, meta: Int)
}

/** Plain text with no suggestions or autocorrect: every key goes straight through (terminals, games, anything that wants raw keys). */
private const val RAW_TYPE = InputType.TYPE_CLASS_TEXT or
    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

/** What the app's own text field asked of the keyboard (its input type and IME options). */
class FieldInfo(val inputType: Int, val imeOptions: Int) {
    private val isText get() = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT

    /** Enter adds a new line in this field (message boxes), instead of doing an action such as Send. */
    val enterIsNewline: Boolean
        get() {
            if ((imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return true
            val action = imeOptions and EditorInfo.IME_MASK_ACTION
            val multi = isText && (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
            return multi && (action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED)
        }

    /** The input type for the phone keyboard. Capital letters are left to the user: the keyboard can't see what was typed. */
    fun keyboardType(): Int {
        // "No input type" (what terminal apps use) means raw keys; some keyboards misbehave with it, so ask for plain raw text instead.
        if ((inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_NULL) return RAW_TYPE
        val caps = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        return if (isText) inputType and caps.inv() else inputType
    }
}

/**
 * The surface that shows the hidden display. It also acts as a text editor for the phone's
 * keyboard, so whatever you type goes straight to the app on the hidden display, and it
 * forwards physical keyboard keys the same way.
 */
class InputSurfaceView(ctx: Context) : SurfaceView(ctx) {

    var sink: InputSink? = null

    /** When false the view tells Android it is not a text field, so no keyboard is requested for it. */
    var editorAllowed = true

    /** The app's own text field, when it could be read: the keyboard then looks and acts like it does in that app. */
    var field: FieldInfo? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = editorAllowed

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        val f = field
        if (f != null) {
            outAttrs.inputType = f.keyboardType()
            outAttrs.imeOptions = (f.imeOptions and (EditorInfo.IME_MASK_ACTION or EditorInfo.IME_FLAG_NO_ENTER_ACTION)) or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        } else {
            // The app's field couldn't be read: don't force anything. Plain keys with no suggestions, Enter is a plain Enter.
            outAttrs.inputType = RAW_TYPE
            outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_ACTION_NONE
        }
        return DirectConn(this, sink, f?.enterIsNewline == true)
    }

    private fun forwardable(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_CAMERA -> false
        else -> true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val s = sink
        if (s != null && forwardable(keyCode)) {
            s.key(KeyEvent.ACTION_DOWN, keyCode, event.metaState)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val s = sink
        if (s != null && forwardable(keyCode)) {
            s.key(KeyEvent.ACTION_UP, keyCode, event.metaState)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

/**
 * Turns the keyboard's editing calls into plain key events. Composing text (swipe typing,
 * autocorrect) is applied as a diff against what was already sent: the changed tail is
 * deleted with Backspace and the new tail typed.
 */
class DirectConn(view: View, private val sink: InputSink?, private val enterIsNewline: Boolean) :
    BaseInputConnection(view, false) {

    private var composing = ""

    private fun tap(code: Int) {
        sink?.key(KeyEvent.ACTION_DOWN, code, 0)
        sink?.key(KeyEvent.ACTION_UP, code, 0)
    }

    /** Enter as a new line: Shift+Enter, which message boxes treat as a new line while plain Enter sends. */
    private fun newLine() {
        val m = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        sink?.key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, m)
        sink?.key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, m)
    }

    private fun typeOut(s: String) {
        val sk = sink ?: return
        if (!enterIsNewline || '\n' !in s) { sk.text(s); return }
        var start = 0
        for (i in s.indices) {
            if (s[i] == '\n') {
                if (i > start) sk.text(s.substring(start, i))
                newLine()
                start = i + 1
            }
        }
        if (start < s.length) sk.text(s.substring(start))
    }

    private fun setComposing(new: String) {
        val max = minOf(composing.length, new.length)
        var common = 0
        while (common < max && composing[common] == new[common]) common++
        repeat(composing.length - common) { tap(KeyEvent.KEYCODE_DEL) }
        if (new.length > common) typeOut(new.substring(common))
        composing = new
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        setComposing(text?.toString() ?: "")
        return true
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        setComposing(text?.toString() ?: "")
        composing = ""
        return true
    }

    override fun finishComposingText(): Boolean {
        composing = ""
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        composing = ""
        repeat(beforeLength) { tap(KeyEvent.KEYCODE_DEL) }
        repeat(afterLength) { tap(KeyEvent.KEYCODE_FORWARD_DEL) }
        return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurroundingText(beforeLength, afterLength)

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP -> {
                if (event.keyCode != KeyEvent.KEYCODE_BACK) {
                    var meta = event.metaState
                    if (enterIsNewline && event.keyCode == KeyEvent.KEYCODE_ENTER) {
                        meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                    }
                    sink?.key(event.action, event.keyCode, meta)
                }
            }
            KeyEvent.ACTION_MULTIPLE -> {
                val chars = event.characters
                if (!chars.isNullOrEmpty()) typeOut(chars)
            }
        }
        return true
    }

    /** The keyboard's action button (Send, Search, Go, ...): a plain Enter, as a real Enter key would do in the app. */
    override fun performEditorAction(editorAction: Int): Boolean {
        tap(KeyEvent.KEYCODE_ENTER)
        return true
    }
}
