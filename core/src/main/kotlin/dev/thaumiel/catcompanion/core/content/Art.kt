package dev.thaumiel.catcompanion.core.content

/*
 * ASCII art blocks, ported from src/content/art.rs.
 *
 * Transparency rule: in each row, cells between the first and last non-space
 * character are opaque (so a cat's body hides what is behind it); leading and
 * trailing spaces are transparent. A backtick forces a transparent cell.
 *
 * Every cell holds exactly one single-width character: tabs are expanded to
 * spaces (to the next multiple of TAB_WIDTH columns), and control characters
 * and characters that are not one cell wide (CJK, emoji, combining marks...)
 * become '?'. A row is a String with one Char per cell.
 */

const val TRANSPARENT: Char = '`'
const val TAB_WIDTH: Int = 4
const val REPLACEMENT: Char = '?'

sealed class ArtProblem {
    data object Tab : ArtProblem() {
        override fun toString() = "tab expanded to spaces"
    }

    data class Control(val cp: Int) : ArtProblem() {
        override fun toString() = "control character U+%04X replaced with '$REPLACEMENT'".format(cp)
    }

    data class Width(val cp: Int) : ArtProblem() {
        override fun toString() = "'${String(Character.toChars(cp))}' (U+%04X) is not one cell wide, replaced with '$REPLACEMENT'".format(cp)
    }
}

/** Display width of a code point: 0, 1 or 2 (what the `unicode-width` crate answers, for the ranges that matter). */
internal fun cellWidth(cp: Int): Int {
    val type = Character.getType(cp)
    if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
        type == Character.FORMAT.toInt() || cp in 0x1160..0x11FF || cp == 0x200B
    ) return 0
    val wide = cp in 0x1100..0x115F || cp in 0x2E80..0x303E || cp in 0x3041..0x33FF ||
        cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xA000..0xA4CF || cp in 0xAC00..0xD7A3 ||
        cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE4F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 ||
        cp in 0x1F300..0x1F64F || cp in 0x1F900..0x1F9FF || cp in 0x1F680..0x1F6FF || cp in 0x20000..0x3FFFD ||
        cp in 0x231A..0x231B || cp in 0x23E9..0x23EC || cp == 0x23F0 || cp == 0x23F3 || cp in 0x25FD..0x25FE ||
        cp in 0x2614..0x2615 || cp in 0x2648..0x2653 || cp == 0x267F || cp == 0x2693 || cp == 0x26A1 ||
        cp in 0x26AA..0x26AB || cp in 0x26BD..0x26BE || cp in 0x26C4..0x26C5 || cp == 0x26CE || cp == 0x26D4 ||
        cp == 0x26EA || cp in 0x26F2..0x26F3 || cp == 0x26F5 || cp == 0x26FA || cp == 0x26FD || cp == 0x2705 ||
        cp in 0x270A..0x270B || cp == 0x2728 || cp == 0x274C || cp == 0x274E || cp in 0x2753..0x2755 ||
        cp == 0x2757 || cp in 0x2795..0x2797 || cp == 0x27B0 || cp == 0x27BF || cp in 0x2B1B..0x2B1C ||
        cp == 0x2B50 || cp == 0x2B55
    return if (wide) 2 else 1
}

private fun classify(cp: Int): ArtProblem? = when {
    cp == '\t'.code -> ArtProblem.Tab
    Character.isISOControl(cp) -> ArtProblem.Control(cp)
    // A cell is one Kotlin Char, so anything outside the BMP is replaced too.
    cellWidth(cp) != 1 || Character.isSupplementaryCodePoint(cp) || cp in 0xD800..0xDFFF -> ArtProblem.Width(cp)
    else -> null
}

/** A single character made safe to draw in one cell (a tab becomes a space). */
fun cleanChar(cp: Int): Char = when (classify(cp)) {
    null -> cp.toChar()
    ArtProblem.Tab -> ' '
    else -> REPLACEMENT
}

/** One line of art as cells: tabs expanded, undrawable characters replaced. */
fun cleanLine(line: String): String {
    val out = StringBuilder(line.length)
    var i = 0
    while (i < line.length) {
        val cp = line.codePointAt(i)
        i += Character.charCount(cp)
        when (classify(cp)) {
            null -> out.append(cp.toChar())
            ArtProblem.Tab -> repeat(TAB_WIDTH - out.length % TAB_WIDTH) { out.append(' ') }
            else -> out.append(REPLACEMENT)
        }
    }
    return out.toString()
}

/** Rust's `str::lines`: split on \n, drop one trailing \r per line, no final empty line. */
internal fun rustLines(src: String): List<String> {
    if (src.isEmpty()) return emptyList()
    val parts = src.split('\n').toMutableList()
    if (parts.last().isEmpty()) parts.removeAt(parts.size - 1)
    return parts.map { it.removeSuffix("\r") }
}

/** What [Art.parse] would change in [src], as (1-based line, problem). */
fun artProblems(src: String): List<Pair<Int, ArtProblem>> =
    rustLines(src).flatMapIndexed { i, l ->
        val t = l.trimEnd()
        val out = mutableListOf<Pair<Int, ArtProblem>>()
        var j = 0
        while (j < t.length) {
            val cp = t.codePointAt(j)
            j += Character.charCount(cp)
            classify(cp)?.let { out += (i + 1) to it }
        }
        out
    }

/** A character as it looks in a left-right mirror, for flipping sprites. */
fun mirrorChar(c: Char): Char = when (c) {
    '/' -> '\\'
    '\\' -> '/'
    '(' -> ')'
    ')' -> '('
    '[' -> ']'
    ']' -> '['
    '{' -> '}'
    '}' -> '{'
    '<' -> '>'
    '>' -> '<'
    'b' -> 'd'
    'd' -> 'b'
    'p' -> 'q'
    'q' -> 'p'
    else -> c
}

data class Art(val rows: List<String>) {
    val width: Int = rows.maxOfOrNull { it.length } ?: 0
    val height: Int = rows.size
    val isEmpty: Boolean get() = rows.isEmpty()

    fun substitute(map: Map<Char, Char>): Art =
        Art(rows.map { r -> buildString(r.length) { r.forEach { c -> append(map[c]?.let { cleanChar(it.code) } ?: c) } } })

    /** Replace (or append) a whole row. */
    fun patchRow(row: Int, text: String): Art {
        val chars = cleanLine(text.trimEnd())
        val out = rows.toMutableList()
        if (row < out.size) {
            out[row] = chars
        } else {
            while (out.size < row) out.add("")
            out.add(chars)
        }
        return Art(out)
    }

    companion object {
        val EMPTY = Art(emptyList())

        /**
         * Parse a multi-line string. Trailing whitespace and blank lines at the
         * start/end are dropped; leading spaces are kept (they position the art).
         */
        fun parse(src: String): Art {
            val lines = rustLines(src).map { it.trimEnd() }
            val start = lines.indexOfFirst { it.isNotEmpty() }.let { if (it < 0) lines.size else it }
            val end = lines.indexOfLast { it.isNotEmpty() }.let { if (it < 0) start else it + 1 }
            return Art(lines.subList(start, maxOf(start, end)).map(::cleanLine))
        }

        /** The opaque span [first, last] of a row, if it has any visible cells. */
        fun opaqueSpan(row: String): Pair<Int, Int>? {
            val first = row.indexOfFirst { it != ' ' }
            if (first < 0) return null
            return first to row.indexOfLast { it != ' ' }
        }
    }
}
