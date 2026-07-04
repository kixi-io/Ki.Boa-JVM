package io.kixi.boa.tools

import org.jline.terminal.Terminal
import org.jline.utils.AttributedString
import org.jline.utils.AttributedStyle

/**
 * ANSI styling for the Boa REPL.
 *
 * Colors are 256-palette indices rendered through JLine's [AttributedString],
 * which consults the terminal's capabilities — on terminals with fewer colors
 * the values are rounded to the nearest supported color, and on a dumb
 * terminal (e.g. piped input) the styling is dropped entirely. This keeps the
 * REPL's output byte-identical to plain text under the cross-check harness.
 */
class ReplStyle(private val terminal: Terminal) {

    companion object {
        // 256-color palette indices — adjust to taste.
        private const val DARK_RED = 124   // errors    (#af0000)
        private const val ORANGE = 208     // warnings  (#ff8700)
        private const val DARK_AQUA = 37   // banner    (#00afaf)
    }

    private fun paint(s: String, color: Int): String =
        AttributedString(s, AttributedStyle.DEFAULT.foreground(color)).toAnsi(terminal)

    /** Errors — Python-style exception renderings, launcher failures. */
    fun error(s: String): String = paint(s, DARK_RED)

    /** Warnings — reserved for upcoming diagnostics (e.g. SyntaxWarning). */
    fun warning(s: String): String = paint(s, ORANGE)

    /** The intro banner and startup hints. */
    fun banner(s: String): String = paint(s, DARK_AQUA)
}
