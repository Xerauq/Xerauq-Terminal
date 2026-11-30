package com.xerauq.xerauqterminal

import android.view.KeyEvent

/** Hardware keys only. */
internal fun vtHardwareKey(event: KeyEvent): String? = when (event.keyCode) {
    KeyEvent.KEYCODE_DPAD_UP -> "Up"; KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
    KeyEvent.KEYCODE_DPAD_LEFT -> "Left"; KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
    KeyEvent.KEYCODE_MOVE_HOME -> "Home"; KeyEvent.KEYCODE_MOVE_END -> "End"
    KeyEvent.KEYCODE_PAGE_UP -> "Page Up"; KeyEvent.KEYCODE_PAGE_DOWN -> "Page Down"
    KeyEvent.KEYCODE_INSERT -> "Insert"; KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
    KeyEvent.KEYCODE_DEL -> "Backspace"; KeyEvent.KEYCODE_ENTER -> "Enter"
    KeyEvent.KEYCODE_TAB -> "Tab"; KeyEvent.KEYCODE_ESCAPE -> "Esc"
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F${event.keyCode - KeyEvent.KEYCODE_F1 + 1}"
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "Keypad ${event.keyCode - KeyEvent.KEYCODE_NUMPAD_0}"
    KeyEvent.KEYCODE_NUMPAD_ENTER -> "Keypad Enter"; KeyEvent.KEYCODE_NUMPAD_DOT -> "Keypad ."
    KeyEvent.KEYCODE_NUMPAD_COMMA -> "Keypad ,"; KeyEvent.KEYCODE_NUMPAD_ADD -> "Keypad +"
    KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> "Keypad -"; KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> "Keypad *"
    KeyEvent.KEYCODE_NUMPAD_DIVIDE -> "Keypad /"; KeyEvent.KEYCODE_NUMPAD_EQUALS -> "Keypad ="
    else -> {
        val cp = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (cp in 32..0x10ffff && cp !in 0xd800..0xdfff) String(Character.toChars(cp)) else null
    }
}
