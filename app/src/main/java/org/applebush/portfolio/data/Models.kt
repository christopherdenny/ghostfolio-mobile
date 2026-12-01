package org.applebush.portfolio.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

@Serializable
data class Holding(
    val symbol: String,
    val name: String? = null,
    val value: Double,
    val allocation: Double? = null,   // fraction of portfolio (0.12 = 12%)
    val dayUsd: Double? = null,
    val dayPct: Double? = null,       // already in percent (1.2 = 1.2%)
    val assetSubClass: String? = null,
) {
    val isFund: Boolean get() = assetSubClass.equals("MUTUALFUND", ignoreCase = true)
    val moved: Boolean get() = dayUsd != null && kotlin.math.abs(dayUsd) >= 0.5
}

@Serializable
data class Snapshot(
    val total: Double? = null,
    val dayUsd: Double? = null,
    val dayPct: Double? = null,
    val holdings: List<Holding> = emptyList(),
    val fetchedAt: Long = 0L,
) {
    /** Today's movers by dollar impact, gains and losses together (same order as the desk screen). */
    val movers: List<Holding> get() = holdings.filter { it.moved }.sortedByDescending { kotlin.math.abs(it.dayUsd!!) }
    val flat: Int get() = holdings.count { !it.moved }
    val fundsWaiting: Int get() = holdings.count { !it.moved && it.isFund }
}

data class ChartPoint(val epochDay: Long, val value: Double)

data class RangePerformance(
    val points: List<ChartPoint>,
    val netPerformance: Double?,
    val netPerformancePct: Double?,   // percent
    val currentValue: Double?,
)

data class Account(val name: String, val platform: String?, val value: Double)

/** Ghostfolio's DateRange values, in display order. */
enum class Range(val api: String, val label: String) {
    D1("1d", "1D"), WTD("wtd", "WTD"), MTD("mtd", "MTD"), YTD("ytd", "YTD"),
    Y1("1y", "1Y"), Y5("5y", "5Y"), MAX("max", "Max"),
}

// ---------------------------------------------------------------- tolerant JSON helpers
// Ghostfolio moves fields between versions (e.g. symbol now sits in a nested asset profile),
// so lookups try several names and one level of nesting, like applebush_portfolio.py does.

internal fun JsonObject.num(vararg keys: String): Double? {
    for (k in keys) {
        val p = this[k] as? JsonPrimitive ?: continue
        if (p.isString) continue
        p.doubleOrNull?.let { return it }
    }
    return null
}

internal fun JsonObject.str(key: String): String? {
    fun JsonElement?.text(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    this[key].text()?.let { return it }
    for (v in values) {
        if (v is JsonObject) v[key].text()?.let { return it }
    }
    return null
}

/** Ghostfolio returns lists either as an array or as an object keyed by symbol. */
internal fun JsonElement?.items(): List<JsonObject> = when (this) {
    is JsonArray -> filterIsInstance<JsonObject>()
    is JsonObject -> values.filterIsInstance<JsonObject>()
    else -> emptyList()
}
