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
    // Detail fields (added in 0.2.0; defaults keep older cached snapshots readable)
    val dataSource: String? = null,
    val quantity: Double? = null,
    val marketPrice: Double? = null,
    val investment: Double? = null,     // cost basis of the current position
    val dividend: Double? = null,
    val assetClass: String? = null,
    val sector: String? = null,
    val currency: String? = null,
) {
    val isFund: Boolean get() = assetSubClass.equals("MUTUALFUND", ignoreCase = true)
    val isDiversified: Boolean get() =
        assetSubClass.equals("ETF", ignoreCase = true) || isFund
    /** Unrealized gain = market value - cost basis (excludes dividends and fees). */
    val unrealized: Double? get() = investment?.takeIf { it > 0 }?.let { value - it }
    val unrealizedPct: Double? get() = investment?.takeIf { it > 0 }?.let { (value - it) / it * 100 }
    val avgCost: Double? get() {
        val q = quantity ?: return null
        val i = investment ?: return null
        return if (q > 0) i / q else null
    }
    val moved: Boolean get() = dayUsd != null && kotlin.math.abs(dayUsd) >= 0.5
}

@Serializable
data class Snapshot(
    val total: Double? = null,
    val dayUsd: Double? = null,
    val dayPct: Double? = null,
    val holdings: List<Holding> = emptyList(),
    val fetchedAt: Long = 0L,
    /** Price sources Ghostfolio reported as failing at fetch time (e.g. "YAHOO"). */
    val downProviders: List<String> = emptyList(),
) {
    /**
     * Why today's prices may be old, or null if they look fine. Either Ghostfolio says a price source is
     * failing, or the market has been open 45+ minutes and not one stock or ETF has moved, which in
     * practice means prices stopped updating rather than a perfectly flat market.
     */
    val pricesDelayed: String? get() {
        if (downProviders.isNotEmpty()) {
            val names = downProviders.joinToString(" and ") { it.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase) }
            return "Prices delayed: $names isn't answering Ghostfolio, so today's changes may be wrong."
        }
        val traded = holdings.filter { !it.isFund && !it.assetClass.equals("LIQUIDITY", ignoreCase = true) }
        // Judged at fetch time, so a cached snapshot from before the open isn't flagged.
        val into = Market.minutesIntoSession(
            java.time.Instant.ofEpochMilli(fetchedAt).atZone(java.time.ZoneId.of("America/New_York"))
        )
        if (traded.size >= 3 && traded.none { it.moved } && (into ?: 0) >= 45) {
            return "Prices look delayed: nothing has moved since the open."
        }
        return null
    }

    /** True if this holding's price source is the one failing. */
    fun isDelayed(h: Holding): Boolean = h.dataSource?.uppercase()?.let { it in downProviders } == true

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
    /** What's been put in (cost of current holdings). Basis for "simple gain on cost". */
    val totalInvestment: Double? = null,
) {
    /** Gain ÷ amount invested, in percent. Distorted by withdrawals; see the Performance tab note. */
    val simplePct: Double? get() {
        val g = netPerformance ?: return null
        val c = totalInvestment?.takeIf { it > 0 } ?: return null
        return g / c * 100
    }
}

data class Account(val id: String?, val name: String, val platform: String?, val value: Double)

/** Extra detail for one holding from its own endpoint. Every field is optional: best effort. */
data class HoldingExtra(
    val prices: List<ChartPoint> = emptyList(),
    val firstBuyDate: String? = null,
    val activityCount: Int? = null,
)

/** Ranges offered on the Dividends tab. Short ranges are shown by month, long ones by year. */
enum class DivRange(val api: String, val label: String, val byYear: Boolean) {
    YTD("ytd", "YTD", false), Y1("1y", "12 mo", false), Y5("5y", "5Y", true), MAX("max", "All", true),
}

/** One DIVIDEND activity from Ghostfolio's activity list. Amount is in the base currency. */
data class DividendPayment(
    val epochDay: Long,
    val symbol: String,
    val name: String?,
    val dataSource: String?,
    val account: String?,
    val amount: Double,
    val accountId: String? = null,
)

data class AccountDividends(val last12: Double, val thisYear: Double, val allTime: Double)

/** Dividends received from one holding over the selected range. */
data class DividendSource(
    val symbol: String,
    val name: String?,
    val total: Double,
    val payments: Int,
    val lastEpochDay: Long,
)

data class DividendSummary(
    val range: DivRange,
    /** Total for the range, from Ghostfolio's dividend report (the same numbers as its web Dividends chart). */
    val total: Double,
    /** One bar per month (YTD, 12 mo) or per year (5Y, All), oldest first. epochDay = first day of the bucket. */
    val buckets: List<ChartPoint>,
    /** Dividends over the last 12 months. The basis for the run-rate and yield. */
    val trailing12: Double?,
    /** Individual payments, newest first. Null when this Ghostfolio's activity list couldn't be read. */
    val payments: List<DividendPayment>?,
    /** Why [payments] is null, shown on the tab so a failure can be diagnosed. */
    val paymentsError: String? = null,
) {
    val bySource: List<DividendSource> get() = payments.orEmpty()
        .groupBy { it.symbol }
        .map { (sym, ps) ->
            DividendSource(sym, ps.firstNotNullOfOrNull { it.name }, ps.sumOf { it.amount }, ps.size, ps.maxOf { it.epochDay })
        }
        .sortedByDescending { it.total }
}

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

/** First sector name, from the holding itself or its nested asset profile. */
internal fun JsonObject.firstSector(): String? {
    fun JsonElement?.sectorName(): String? =
        ((this as? JsonArray)?.firstOrNull() as? JsonObject)?.str("name")
    this["sectors"].sectorName()?.let { return it }
    for (v in values) if (v is JsonObject) v["sectors"].sectorName()?.let { return it }
    return null
}

/** Ghostfolio returns lists either as an array or as an object keyed by symbol. */
internal fun JsonElement?.items(): List<JsonObject> = when (this) {
    is JsonArray -> filterIsInstance<JsonObject>()
    is JsonObject -> values.filterIsInstance<JsonObject>()
    else -> emptyList()
}
