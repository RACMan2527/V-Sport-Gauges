package com.aatorque.stats

import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** Text Views only: recognize a final literal ROUND precision without altering the expression. */
internal object ViewFormulaPrecision {
    private val outerRound = Regex(
        """(?i)^ROUND\s*\((.*),\s*(\d+)\s*\)$""",
        RegexOption.DOT_MATCHES_ALL
    )

    fun digits(script: String): Int? {
        val match = outerRound.matchEntire(script.trim()) ?: return null
        var depth = 0
        for (ch in match.groupValues[1]) {
            if (ch == '(') depth++
            if (ch == ')') depth--
            if (depth < 0) return null
        }
        if (depth != 0) return null
        // The existing default is two decimals. Narrower explicit precision
        // is honored; other formula types retain their existing behavior.
        return match.groupValues[2].toIntOrNull()?.takeIf { it in 0..2 }
    }

    fun formatter(digits: Int, locale: Locale = Locale.getDefault()): NumberFormat =
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = digits
            minimumFractionDigits = 0
            isGroupingUsed = true
            roundingMode = RoundingMode.HALF_UP
        }
}
