package org.applebush.portfolio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * One holding's valuation inputs from Yahoo, and the verdict. Same rule as the Ghostfolio Home
 * Assistant integration (alfwro13/ghostfolio_ha_integration):
 *
 *   Lynch PEG = forward P/E ÷ (expected earnings growth % + dividend yield %)
 *   below 1.0 → undervalued (Buy) · above 2.0 → overpriced (Sell) · otherwise fairly valued
 *
 * Funds and most ETFs have no forward P/E or growth forecast, so they come back unrated.
 */
@Serializable
data class Valuation(
    val symbol: String,
    val fetchedAt: Long,
    val forwardPe: Double? = null,
    val growth: Double? = null,          // fraction, 0.12 = 12%
    val growthPeriod: String? = null,    // Yahoo's label: "0y" this year, "+1y" next year, "+5y"
    val dividendYield: Double? = null,   // fraction
    val lynchPeg: Double? = null,
    val standardPeg: Double? = null,
    val price: Double? = null,
    val targetPrice: Double? = null,     // analysts' mean target
    val analysts: String? = null,        // Yahoo's consensus key: strong_buy, buy, hold, underperform, sell
    val high52: Double? = null,          // 52-week high (funds and ETFs too)
    val low52: Double? = null,           // 52-week low
) {
    val verdict: Verdict get() = when {
        lynchPeg == null -> Verdict.UNRATED
        lynchPeg < BUY_BELOW -> Verdict.BUY
        lynchPeg > SELL_ABOVE -> Verdict.SELL
        else -> Verdict.NEUTRAL
    }

    /** Growth % + yield %, the Lynch denominator. */
    val pegDenominator: Double? get() = growth?.let { it * 100 + (dividendYield ?: 0.0) * 100 }

    /**
     * Share price at which the Lynch PEG would equal [peg], holding Yahoo's earnings and growth
     * estimates fixed (forward P/E scales with price, so PEG does too). Null when it can't be worked out.
     */
    fun priceAtPeg(peg: Double): Double? {
        val p = price ?: return null
        val pe = forwardPe?.takeIf { it > 0 } ?: return null
        val d = pegDenominator?.takeIf { it > 0 } ?: return null
        return p * peg / (pe / d)
    }

    companion object {
        const val BUY_BELOW = 1.0
        const val SELL_ABOVE = 2.0
    }
}

enum class Verdict { BUY, SELL, NEUTRAL, UNRATED }

@Serializable
data class ValuationCache(val entries: Map<String, Valuation> = emptyMap())

/**
 * Yahoo Finance's quoteSummary endpoint, reached the way the HA integration does it: visit fc.yahoo.com
 * for a session cookie, ask for a "crumb", then send both with each request. This is Yahoo's unofficial
 * API and it changes without notice; when it breaks, the tab keeps showing the last good results.
 */
object Yahoo {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    private const val MODULES = "defaultKeyStatistics,financialData,summaryDetail,earningsTrend"
    private const val SPACING_MS = 600L
    const val MAX_AGE_MS = 24 * 3600 * 1000L

    @Volatile private var crumb: String? = null

    /** In-memory cookies for yahoo.com only. Nothing is written to disk. */
    private object Jar : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            this.cookies.removeAll { old -> cookies.any { it.name == old.name && it.domain == old.domain } }
            this.cookies.addAll(cookies)
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return cookies.filter { it.expiresAt > now && it.matches(url) }
        }
        @Synchronized fun clear() = cookies.clear()
    }

    private val HTTP: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(Jar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Individual stocks only; funds and ETFs have no earnings forecast to rate. */
    fun eligible(h: Holding): Boolean =
        AlphaVantage.eligible(h) && !h.isDiversified && !h.assetSubClass.equals("ETF", ignoreCase = true)

    fun due(holdings: List<Holding>, cache: ValuationCache, maxAge: Long, now: Long = System.currentTimeMillis()): List<String> =
        holdings.filter(::eligible).map { it.symbol }.distinct()
            .filter { s -> cache.entries[s]?.let { now - it.fetchedAt > maxAge } ?: true }

    /**
     * Fetches every due holding, saving after each. Returns null if all went well, else a message.
     * [onProgress] gets (done, of, cache).
     */
    suspend fun refresh(
        store: Store,
        holdings: List<Holding>,
        maxAge: Long,
        onProgress: (Int, Int, ValuationCache) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        var cache = store.valuationCache()
        val due = due(holdings, cache, maxAge)
        if (due.isEmpty()) return@withContext null
        var failures = 0
        var lastError: String? = null
        for ((i, sym) in due.withIndex()) {
            if (i > 0) delay(SPACING_MS)
            try {
                val v = fetch(sym)
                cache = cache.copy(entries = cache.entries + (sym to v))
                store.saveValuationCache(cache)
            } catch (e: Exception) {
                failures++
                lastError = e.message ?: e.javaClass.simpleName
                // Two failures in a row at the start almost always means Yahoo changed something: stop.
                if (failures >= 2 && i == failures - 1) break
            }
            onProgress(i + 1, due.size, cache)
        }
        if (failures == 0) null
        else "Yahoo didn't answer for $failures of ${due.size} (${lastError}). It changes its API now and then; " +
            "older results are shown where there are any."
    }

    /**
     * One holding, for its detail page: the cached result if it's under [maxAge], otherwise a fresh
     * lookup that is also saved to the shared cache (so the Buy/Sell tab benefits too).
     */
    suspend fun one(store: Store, symbol: String, maxAge: Long = MAX_AGE_MS): Valuation = withContext(Dispatchers.IO) {
        store.valuationCache().entries[symbol]
            // Entries saved before 52-week figures were collected are refreshed once.
            ?.takeIf { System.currentTimeMillis() - it.fetchedAt <= maxAge && it.high52 != null }
            ?.let { return@withContext it }
        val v = fetch(symbol)
        val latest = store.valuationCache()   // re-read: the tab may have saved others meanwhile
        store.saveValuationCache(latest.copy(entries = latest.entries + (symbol to v)))
        v
    }

    private fun get(url: HttpUrl): Pair<Int, String> =
        HTTP.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            r.code to (r.body?.string() ?: "")
        }

    private fun ensureCrumb(): String {
        crumb?.let { return it }
        runCatching { get("https://fc.yahoo.com".toHttpUrl()) }   // sets the session cookie; status doesn't matter
        val (code, body) = get("https://query1.finance.yahoo.com/v1/test/getcrumb".toHttpUrl())
        val c = body.trim()
        if (code != 200 || c.isEmpty() || '<' in c || c.length > 64) {
            throw IOException("Yahoo sign-in step failed (HTTP $code)")
        }
        crumb = c
        return c
    }

    private fun fetch(symbol: String): Valuation {
        repeat(2) { attempt ->
            val url = "https://query2.finance.yahoo.com/v10/finance/quoteSummary/".toHttpUrl().newBuilder()
                .addPathSegment(symbol.uppercase())
                .addQueryParameter("modules", MODULES)
                .addQueryParameter("crumb", ensureCrumb())
                .build()
            val (code, body) = get(url)
            if (code == 401 || code == 403) {
                // Crumb expired: start a fresh session once.
                crumb = null
                Jar.clear()
                if (attempt == 0) return@repeat
            }
            if (code == 404) return Valuation(symbol, System.currentTimeMillis())   // unknown to Yahoo: unrated
            if (code !in 200..299) throw IOException("HTTP $code")
            val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
                ?: throw IOException("unreadable response")
            val result = ((root["quoteSummary"] as? JsonObject)?.get("result") as? JsonArray)?.firstOrNull() as? JsonObject
                ?: return Valuation(symbol, System.currentTimeMillis())
            return parse(symbol, result)
        }
        throw IOException("Yahoo refused the session")
    }

    private fun JsonObject.obj(k: String) = this[k] as? JsonObject

    /** Yahoo wraps numbers as {"raw": 1.23, "fmt": "1.23"}. */
    private fun JsonObject?.raw(k: String): Double? =
        ((this?.get(k) as? JsonObject)?.get("raw") as? JsonPrimitive)?.doubleOrNull

    private fun parse(symbol: String, r: JsonObject): Valuation {
        val summary = r.obj("summaryDetail")
        val stats = r.obj("defaultKeyStatistics")
        val fin = r.obj("financialData")
        val fwdPe = summary.raw("forwardPE") ?: stats.raw("forwardPE")
        val yld = summary.raw("dividendYield") ?: 0.0

        // Same as the HA integration: the first trend row whose period is one of these, in Yahoo's order.
        // Yahoo lists 0q, +1q, 0y, +1y, +5y…, so in practice this is the current-year estimate.
        var growth: Double? = null
        var period: String? = null
        val trends = (r.obj("earningsTrend")?.get("trend") as? JsonArray).orEmpty()
        for (t in trends) {
            val o = t as? JsonObject ?: continue
            val p = (o["period"] as? JsonPrimitive)?.content
            if (p == null || p !in setOf("+1y", "1y", "0y", "+5y")) continue
            val g = o.raw("growth") ?: continue
            growth = g
            period = p
            break
        }

        val lynch = if (fwdPe != null && growth != null) {
            val denom = growth * 100 + yld * 100
            if (denom > 0) Math.round(fwdPe / denom * 100) / 100.0 else null
        } else null

        return Valuation(
            symbol = symbol,
            fetchedAt = System.currentTimeMillis(),
            forwardPe = fwdPe,
            growth = growth,
            growthPeriod = period,
            dividendYield = yld.takeIf { it > 0 },
            lynchPeg = lynch,
            standardPeg = stats.raw("pegRatio"),
            price = fin.raw("currentPrice"),
            targetPrice = fin.raw("targetMeanPrice"),
            analysts = (fin?.get("recommendationKey") as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it != "none" },
            high52 = summary.raw("fiftyTwoWeekHigh"),
            low52 = summary.raw("fiftyTwoWeekLow"),
        )
    }
}
