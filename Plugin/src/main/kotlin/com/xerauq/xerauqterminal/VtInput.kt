package com.xerauq.xerauqterminal

/** Xterm input encoding. */
internal object VtInput {
    private const val ESC = "\u001b"
    fun key(
        frame: VtFrame, key: String, shift: Boolean = false, alt: Boolean = false,
        ctrl: Boolean = false
    ): String? {
        val modifier = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val cursor = when (key) {
            "Up" -> "A"; "Down" -> "B"; "Right" -> "C"; "Left" -> "D"; "Home" -> "H"; "End" -> "F"; else -> null
        }
        if (cursor != null) return if (modifier != 1) "${ESC}[1;$modifier$cursor" else ESC + (if (frame.applicationCursor) "O" else "[") + cursor
        val fn = when (key) {
            "F1" -> "P"; "F2" -> "Q"; "F3" -> "R"; "F4" -> "S"; else -> null
        }
        if (fn != null) return if (modifier == 1) "${ESC}O$fn" else "${ESC}[1;$modifier$fn"
        val number = when (key) {
            "Insert" -> 2; "Delete" -> 3; "Page Up" -> 5; "Page Down" -> 6; "F5" -> 15; "F6" -> 17; "F7" -> 18; "F8" -> 19; "F9" -> 20; "F10" -> 21; "F11" -> 23; "F12" -> 24; else -> null
        }
        if (number != null) return if (modifier == 1) "${ESC}[$number~" else "${ESC}[$number;$modifier~"
        if (key.startsWith("Keypad ")) {
            val k = key.removePrefix("Keypad ")
            val app = when (k) {
                "0" -> "p"; "1" -> "q"; "2" -> "r"; "3" -> "s"; "4" -> "t"; "5" -> "u"; "6" -> "v"; "7" -> "w"; "8" -> "x"; "9" -> "y"; "." -> "n"; "," -> "l"; "+" -> "k"; "-" -> "m"; "*" -> "j"; "/" -> "o"; "=" -> "X"; "Enter" -> "M"; else -> return null
            }
            return if (frame.applicationKeypad) "${ESC}O$app" else if (k == "Enter") "\r" else k
        }
        val basic = when (key) {
            "Enter" -> "\r"; "Tab" -> if (shift) "${ESC}[Z" else "\t"; "Shift+Tab" -> "${ESC}[Z"
            "Backspace" -> if (frame.backspaceSendsBs xor ctrl) "\b" else "\u007f"
            "Esc" -> ESC; else -> null
        }
        if (basic != null) return (if (alt) ESC else "") + basic
        val control = if (key.startsWith("Ctrl+") && key.length == 6) key.last()
            .uppercaseChar() else if (ctrl && key.length == 1) key[0].uppercaseChar() else null
        if (control != null) {
            val code = when (control) {
                in '@'..'_' -> control.code and 31; ' ' -> 0; '?' -> 127; else -> return null
            }
            return (if (alt) ESC else "") + code.toChar()
        }
        return if (key.codePointCount(0, key.length) == 1) (if (alt) ESC else "") + key else null
    }

    fun paste(frame: VtFrame, text: String): String {
        val safe = text.replace("\r\n", "\n").replace('\r', '\n')
            .filter { it == '\n' || it == '\t' || (it >= ' ' && it !in '\u007f'..'\u009f') }
            .replace('\n', '\r')
        return if (frame.bracketedPaste) "${ESC}[200~$safe${ESC}[201~" else safe
    }

    fun mouse(
        frame: VtFrame, button: Int, column: Int, row: Int, release: Boolean = false,
        motion: Boolean = false, modifiers: Int = 0
    ): ByteArray? {
        val mode = frame.mouseMode
        if (mode == 0 || column !in 1..frame.columns || row !in 1..frame.rows) return null
        if (mode == 9 && (release || motion || button !in 0..2)) return null
        if (motion && (mode != 1003 && (mode != 1002 || button !in 0..2))) return null
        if (release && button !in 0..2) return null
        val mod = if (mode == 9) 0 else modifiers and 28
        val code = button or mod or (if (motion) 32 else 0)
        if (frame.sgrMouse) return "${ESC}[<$code;$column;$row${if (release) 'm' else 'M'}".toByteArray(Charsets.US_ASCII)
        if (column > 223 || row > 223) return null
        val legacyCode = if (release) 3 or mod else code
        return byteArrayOf(27, 91, 77, (32 + legacyCode).toByte(), (32 + column).toByte(), (32 + row).toByte())
    }
}
