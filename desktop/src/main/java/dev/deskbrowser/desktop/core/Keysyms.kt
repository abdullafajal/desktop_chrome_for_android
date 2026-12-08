package dev.deskbrowser.desktop.core

/** X11 keysyms for the keys the app sends. */
object Keysyms {
    const val BACKSPACE = 0xff08
    const val TAB = 0xff09
    const val RETURN = 0xff0d
    const val ESCAPE = 0xff1b
    const val DELETE = 0xffff
    const val HOME = 0xff50
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val PAGE_UP = 0xff55
    const val PAGE_DOWN = 0xff56
    const val END = 0xff57
    const val INSERT = 0xff63
    const val MENU = 0xff67
    const val F1 = 0xffbe
    const val SHIFT_L = 0xffe1
    const val CONTROL_L = 0xffe3
    const val CAPS_LOCK = 0xffe5
    const val ALT_L = 0xffe9
    const val SUPER_L = 0xffeb

    /** Keysym for a typed character. */
    fun forChar(codePoint: Int): Int = when {
        codePoint == '\n'.code -> RETURN
        codePoint == '\t'.code -> TAB
        codePoint < 0x100 -> codePoint
        else -> 0x01000000 or codePoint
    }

    /** Keysym for an Android key code (android.view.KeyEvent.KEYCODE_*), or 0. */
    fun forAndroidKey(keyCode: Int): Int = when (keyCode) {
        67 -> BACKSPACE          // DEL
        112 -> DELETE            // FORWARD_DEL
        61 -> TAB
        66, 160 -> RETURN        // ENTER, NUMPAD_ENTER
        111 -> ESCAPE
        19 -> UP
        20 -> DOWN
        21 -> LEFT
        22 -> RIGHT
        122 -> HOME              // MOVE_HOME
        123 -> END               // MOVE_END
        92 -> PAGE_UP
        93 -> PAGE_DOWN
        124 -> INSERT
        82 -> MENU
        59 -> SHIFT_L
        60 -> 0xffe2             // SHIFT_RIGHT
        113 -> CONTROL_L
        114 -> 0xffe4            // CTRL_RIGHT
        57 -> ALT_L
        58 -> 0xffea             // ALT_RIGHT
        117 -> SUPER_L           // META_LEFT
        118 -> 0xffec            // META_RIGHT
        115 -> CAPS_LOCK
        in 131..142 -> F1 + (keyCode - 131) // F1..F12
        else -> 0
    }
}
