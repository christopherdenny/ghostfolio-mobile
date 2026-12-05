package org.applebush.portfolio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.math.pow

// ---------------------------------------------------------------- cached data (encrypted in Store)

/** One per-share distribution from Alpha Vantage's DIVIDENDS function. Dates are ISO yyyy-mm-dd. */
@Serializable
data class AvDividend(val exDate: String, val payDate: String? = null, val amount: Double)

@Serializable
data class AvEntry(val fetchedAt: Long, val history: List<AvDividend> = emptyList())

@Serializable
data class AvCache(val entries: Map<String, AvEntry> = emptyMap())

// ---------------------------------------------------------------- estimate (computed, not stored)

data class HoldingEstimate(
    val symbol: String,
    val name: String?,
    /** Expected dividends over the next 12 months on the shares held today. */
    val annual: Double,
    val perShare: Double,
    val paymentsPerYear: Int,
    /** annual / today's value, in percent. */
    val yieldPct: Double?,
    /** Per-share dividend growth over the last five full calendar years, % per year. */
    val growthPct: Double?,
)

/** A dividend the company has declared that hasn't been paid yet. Stocks only; funds don't pre-announce. */
data class UpcomingDividend(
    val symbol: String,
    val exEpochDay: Long,
    val payEpochDay: Long?,
    val perShare: Double,
    val amount: Double,
)

data class DividendEstimate(
    val annual: Double,
    /** Next 12 months, starting next month. epochDay = first of the month. */
    val months: List<ChartPoint>,
    val holdings: List<HoldingEstimate>,
    val upcoming: List<UpcomingDividend>,
    /** Holdings not looked up yet (daily limit). */
    val waiting: List<String>,
    /** Holdings Alpha Vantage has no recent dividends for: non-payers, or symbols it doesn't know. */
    val noDividends: List<String>,
)

class AlphaVantageException(message: String) : IOException(message)
/** [burst] = too many calls in a second (wait and retry); otherwise the daily allowance is gone. */
private class RateLimited(message: String, val burst: Boolean) : IOException(message)

/**
 * Per-share dividend history from Alpha Vantage, used to estimate the next 12 months of income on
 * the shares held today. The free key allows 25 requests a day and about one a second, so each
 * holding is looked up at most once a week, calls are spaced out, and the app stops for the day at
 * [DAILY_CAP] (leaving a few for anything else that uses the same key).
 */
object AlphaVantage {
    const val DAILY_CAP = 20
    private const val STALE_MS = 7L * 24 * 3600 * 1000
    private const val SPACING_MS = 1300L
    private const val KEEP_YEARS = 11L

    private val HTTP: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Real tickers with shares. Cash, crypto, metals and manually priced assets are skipped. */
    fun eligible(h: Holding): Boolean {
        if ((h.quantity ?: 0.0) <= 0.0) return false
        val sub = h.assetSubClass?.uppercase()
        if (sub in setOf("CASH", "CRYPTOCURRENCY", "PRECIOUS_METAL", "COMMODITY")) return false
        if (h.assetClass.equals("LIQUIDITY", ignoreCase = true)) return false
        if (h.dataSource.equals("MANUAL", ignoreCase = true)) return false
        return SYMBOL.matches(h.symbol)
    }

    private val SYMBOL = Regex("[A-Za-z0-9.\\-]{1,12}")

    /** Yahoo writes share classes with a dash (BRK-B); Alpha Vantage uses a dot (BRK.B). */
    private fun avSymbol(s: String) = s.uppercase().replace('-', '.')

    /** Symbols that need a lookup: never fetched first, then the stalest. */
    fun due(holdings: List<Holding>, cache: AvCache, now: Long = System.currentTimeMillis()): List<String> =
        holdings.filter(::eligible).map { it.symbol }.distinct()
            .filter { s -> cache.entries[s]?.let { now - it.fetchedAt > STALE_MS } ?: true }
            .sortedBy { cache.entries[it]?.fetchedAt ?: 0L }

    /**
     * Looks up as many due holdings as today's allowance permits, saving after each one so nothing is
     * lost if the screen is closed part way. [onProgress] gets (done, of, cache) after each lookup.
     * Returns a message to show if it stopped early, else null.
     */
    suspend fun refresh(
        store: Store,
        holdings: List<Holding>,
        onProgress: (Int, Int, AvCache) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        val key = store.alphaVantageKey ?: return@withContext null
        var cache = store.avCache()
        val due = due(holdings, cache)
        if (due.isEmpty()) return@withContext null
        val batch = due.take(store.avRequestsLeft(DAILY_CAP))
        if (batch.isEmpty()) return@withContext null
        for ((i, sym) in batch.withIndex()) {
            if (i > 0) delay(SPACING_MS)
            try {
                val history = try {
                    fetch(key, sym)
                } catch (e: RateLimited) {
                    if (!e.burst) throw e
                    delay(3000)            // one retry after a per-second limit
                    fetch(key, sym)
                }
                store.avSpend()
                cache = cache.copy(entries = cache.entries + (sym to AvEntry(System.currentTimeMillis(), history)))
                store.saveAvCache(cache)
                onProgress(i + 1, batch.size, cache)
            } catch (e: RateLimited) {
                if (e.burst) return@withContext "Alpha Vantage asked to slow down. The rest will load next time you open this tab."
                store.avSpendAll(DAILY_CAP)
                return@withContext "Alpha Vantage's daily limit is used up. The rest will load tomorrow."
            } catch (e: Exception) {
                return@withContext e.message ?: e.javaClass.simpleName
            }
        }
        null
    }

    private fun fetch(key: String, symbol: String): List<AvDividend> {
        val url = HttpUrl.Builder().scheme("https").host("www.alphavantage.co").addPathSegment("query")
            .addQueryParameter("function", "DIVIDENDS")
            .addQueryParameter("symbol", avSymbol(symbol))
            .addQueryParameter("datatype", "json")
            .addQueryParameter("apikey", key)
            .build()
        HTTP.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
            val body = r.body?.string() ?: ""
            if (!r.isSuccessful) throw AlphaVantageException("Alpha Vantage: HTTP ${r.code}")
            val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
                ?: throw AlphaVantageException("Alpha Vantage: unreadable response")
            // Problems come back as 200 with a single message field.
            val msg = listOf("Information", "Note", "Error Message")
                .firstNotNullOfOrNull { (root[it] as? JsonPrimitive)?.content }
            if (msg != null) {
                val m = msg.lowercase()
                when {
                    "per second" in m || "sparingly" in m -> throw RateLimited(msg, burst = true)
                    "rate limit" in m || "per day" in m || "requests" in m -> throw RateLimited(msg, burst = false)
                    "apikey" in m || "api key" in m -> throw AlphaVantageException("Alpha Vantage rejected the API key.")
                    else -> return emptyList()   // e.g. unknown symbol: remember it as "no dividends"
                }
            }
            val cutoff = LocalDate.now().minusYears(KEEP_YEARS).toString()
            return (root["data"] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val ex = o.date("ex_dividend_date") ?: return@mapNotNull null
                val amt = (o["amount"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return@mapNotNull null
                if (amt <= 0.0 || ex < cutoff) return@mapNotNull null
                AvDividend(ex, o.date("payment_date"), amt)
            }.sortedBy { it.exDate }
        }
    }

    private fun JsonObject.date(k: String): String? =
        (this[k] as? JsonPrimitive)?.content?.takeIf { it.length == 10 && it[4] == '-' }

    // ---------------------------------------------------------------- the estimate

    fun estimate(holdings: List<Holding>, cache: AvCache, today: LocalDate = LocalDate.now()): DividendEstimate {
        val firstMonth = today.withDayOfMonth(1).plusMonths(1)
        val monthTotals = DoubleArray(12)
        val perHolding = mutableListOf<HoldingEstimate>()
        val upcoming = mutableListOf<UpcomingDividend>()
        val waiting = mutableListOf<String>()
        val none = mutableListOf<String>()

        // One row per symbol, even if Ghostfolio lists it twice (it shouldn't).
        val held = holdings.filter(::eligible).groupBy { it.symbol }
        for ((sym, hs) in held) {
            val qty = hs.sumOf { it.quantity ?: 0.0 }
            val value = hs.sumOf { it.value }
            val entry = cache.entries[sym]
            if (entry == null) { waiting += sym; continue }
            val all = entry.history.mapNotNull { d -> parse(d.exDate)?.let { ex -> Triple(ex, d.payDate?.let(::parse), d.amount) } }
            val paid = all.filter { !it.first.isAfter(today) }

            // Declared but not yet paid.
            all.filter { (ex, pay, _) -> ex.isAfter(today) || (pay != null && pay.isAfter(today) && ex.isAfter(today.minusDays(60))) }
                .forEach { (ex, pay, amt) -> upcoming += UpcomingDividend(sym, ex.toEpochDay(), pay?.toEpochDay(), amt, amt * qty) }

            val last = paid.lastOrNull()
            if (last == null || last.first.isBefore(today.minusDays(400))) { none += sym; continue }

            // Payments per year from the typical gap between recent payments, so a quarterly payer whose
            // dates drift a few days isn't counted five times in a 365-day window.
            val recent = paid.takeLast(9)
            val gaps = recent.zipWithNext { a, b -> (b.first.toEpochDay() - a.first.toEpochDay()).toInt() }.filter { it > 0 }
            val freq = if (gaps.isEmpty()) 1 else snapFrequency(365.0 / gaps.sorted()[gaps.size / 2])
            val lastYear = paid.takeLast(freq)
            val perShare = lastYear.sumOf { it.third }
            val annual = perShare * qty

            // Lay those payments onto the next 12 months by calendar month.
            lastYear.forEach { (ex, pay, amt) ->
                val m = (pay ?: ex).withDayOfMonth(1)
                val idx = Math.floorMod((m.year - firstMonth.year) * 12 + (m.monthValue - firstMonth.monthValue), 12)
                monthTotals[idx] += amt * qty
            }

            perHolding += HoldingEstimate(
                symbol = sym,
                name = hs.firstNotNullOfOrNull { it.name },
                annual = annual,
                perShare = perShare,
                paymentsPerYear = freq,
                yieldPct = if (value > 0) annual / value * 100 else null,
                growthPct = growth(paid, today),
            )
        }

        return DividendEstimate(
            annual = perHolding.sumOf { it.annual },
            months = (0 until 12).map { i -> ChartPoint(firstMonth.plusMonths(i.toLong()).toEpochDay(), monthTotals[i]) },
            holdings = perHolding.sortedByDescending { it.annual },
            upcoming = upcoming.sortedBy { it.payEpochDay ?: it.exEpochDay },
            waiting = waiting.sorted(),
            noDividends = none.sorted(),
        )
    }

    private fun snapFrequency(raw: Double): Int = listOf(1, 2, 4, 12).minBy { kotlin.math.abs(it - raw) }

    /** Compound annual growth of per-share dividends between the last full year and five years before it. */
    private fun growth(paid: List<Triple<LocalDate, LocalDate?, Double>>, today: LocalDate): Double? {
        val end = today.year - 1
        val start = end - 5
        val byYear = paid.groupBy { it.first.year }.mapValues { (_, v) -> v.sumOf { it.third } }
        val a = byYear[start] ?: return null
        val b = byYear[end] ?: return null
        if (a <= 0 || b <= 0) return null
        return ((b / a).pow(1.0 / 5) - 1) * 100
    }

    private fun parse(s: String): LocalDate? = runCatching { LocalDate.parse(s) }.getOrNull()

    /** For display: "4×/yr", "monthly". */
    fun frequencyWords(n: Int): String = when (n) {
        12 -> "monthly"
        4 -> "quarterly"
        2 -> "twice a year"
        1 -> "once a year"
        else -> "${n}×/yr"
    }
}
