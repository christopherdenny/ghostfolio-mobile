package org.applebush.portfolio.ui

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

object Fmt {
    private const val MINUS = "−"

    private fun nf(cents: Boolean): NumberFormat = NumberFormat.getCurrencyInstance(Locale.US).apply {
        minimumFractionDigits = if (cents) 2 else 0
        maximumFractionDigits = if (cents) 2 else 0
    }

    /** $1,234,567 or −$1,234 (no + sign). */
    fun money(v: Double?, cents: Boolean = false): String {
        if (v == null) return "--"
        val s = nf(cents).format(abs(v))
        return if (v < 0) MINUS + s else s
    }

    /** +$1,234 / −$1,234 for changes. */
    fun change(v: Double?, cents: Boolean = false): String {
        if (v == null) return "--"
        return (if (v >= 0) "+" else MINUS) + nf(cents).format(abs(v))
    }

    /** +1.23% (input already in percent). */
    fun pct(v: Double?): String {
        if (v == null) return "--"
        return (if (v >= 0) "+" else MINUS) + String.format(Locale.US, "%.2f%%", abs(v))
    }

    /** $1.42M / $812K, the AWTRIX style, for tight spaces. */
    fun compact(v: Double?): String {
        if (v == null) return "--"
        val a = abs(v)
        val s = when {
            a >= 1_000_000 -> String.format(Locale.US, "$%.2fM", a / 1_000_000)
            a >= 10_000 -> String.format(Locale.US, "$%.0fK", a / 1_000)
            else -> nf(false).format(a)
        }
        return if (v < 0) MINUS + s else s
    }

    fun time(epochMillis: Long): String =
        java.text.SimpleDateFormat("h:mm a", Locale.US).format(java.util.Date(epochMillis))
}
