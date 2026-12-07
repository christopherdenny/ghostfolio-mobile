package org.applebush.portfolio.data

import android.content.Context
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * The endpoints below are the ones the HA-Ghostfolio-Card and applebush_portfolio.py already use
 * successfully against .51, plus GET /api/v1/account for the account list.
 */
class Repository(private val client: GhostfolioClient) {

    /** Total value, today's change and every holding's move today. Two calls, same as the desk screen. */
    suspend fun snapshot(): Snapshot {
        val perfRoot = client.get("/api/v2/portfolio/performance?range=1d") as? JsonObject
            ?: throw GhostfolioException("Unexpected performance response")
        val perf = perfRoot["performance"] as? JsonObject ?: perfRoot
        val holdRoot = client.get("/api/v1/portfolio/holdings?range=1d")
        val holdJson = (holdRoot as? JsonObject)?.get("holdings") ?: holdRoot

        val holdings = parseHoldings(holdJson)
        val down = downProviders(holdings)

        val dayPct = perf.num("netPerformancePercentageWithCurrencyEffect", "netPerformancePercentage")
        return Snapshot(
            total = perf.num("currentNetWorth", "currentValueInBaseCurrency", "currentValue"),
            dayUsd = perf.num("netPerformanceWithCurrencyEffect", "netPerformance"),
            dayPct = dayPct?.times(100),
            holdings = holdings,
            fetchedAt = System.currentTimeMillis(),
            downProviders = down,
        )
    }

    /**
     * Price sources in use that Ghostfolio reports as failing (GET /api/v1/health/data-provider/X,
     * the same check the Home Assistant integration makes). Only a 5xx counts as down: an older
     * Ghostfolio without this endpoint answers 404, which says nothing about prices.
     */
    private suspend fun downProviders(holdings: List<Holding>): List<String> {
        // Only matters while prices should be moving, and the check may make Ghostfolio do a live test
        // lookup, so skip it otherwise and never let it hold up a refresh for more than 5 seconds.
        if (!Market.session().live) return emptyList()
        return kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            coroutineScope {
                holdings.mapNotNull { it.dataSource?.uppercase() }.distinct()
                    .filter { it != "MANUAL" }
                    .map { code -> async { code to runCatching { client.status("/api/v1/health/data-provider/$code") }.getOrNull() } }
                    .mapNotNull { d -> d.await().let { (code, st) -> if (st != null && st >= 500) code else null } }
                    .sorted()
            }
        } ?: emptyList()
    }

    /** Holdings inside one account (same filter the HA card uses), with today's moves. */
    suspend fun accountHoldings(accountId: String): List<Holding> {
        val id = android.net.Uri.encode(accountId)
        val root = client.get("/api/v1/portfolio/holdings?accounts=$id&range=1d")
        return parseHoldings((root as? JsonObject)?.get("holdings") ?: root)
    }

    /**
     * Price history and a couple of facts for one holding. Ghostfolio has renamed this endpoint
     * across versions (position -> holding), so both are tried; failure just means no chart.
     */
    suspend fun holdingExtra(h: Holding): HoldingExtra? {
        val ds = h.dataSource ?: return null
        val path = android.net.Uri.encode(ds) + "/" + android.net.Uri.encode(h.symbol)
        val root = listOf("/api/v1/portfolio/holding/$path", "/api/v1/portfolio/position/$path")
            .firstNotNullOfOrNull { runCatching { client.get(it) as? JsonObject }.getOrNull() }
            ?: return null
        val prices = root["historicalData"].items().mapNotNull { p ->
            val day = parseDay(p.str("date")) ?: return@mapNotNull null
            val v = p.num("marketPrice") ?: return@mapNotNull null
            ChartPoint(day, v)
        }.sortedBy { it.epochDay }
        return HoldingExtra(
            prices = prices,
            firstBuyDate = root.str("firstBuyDate")?.take(10),
            activityCount = (root.num("activitiesCount", "transactionCount", "orders"))?.toInt(),
        )
    }

    private fun parseHoldings(el: kotlinx.serialization.json.JsonElement): List<Holding> =
        el.items().mapNotNull { h ->
            val value = h.num("valueInBaseCurrency") ?: return@mapNotNull null
            if (value <= 0.0) return@mapNotNull null
            val pct = h.num("netPerformancePercentWithCurrencyEffect", "netPerformancePercent")
            Holding(
                symbol = h.str("symbol") ?: h.str("name") ?: "?",
                name = h.str("name"),
                value = value,
                allocation = h.num("allocationInPercentage"),
                dayUsd = h.num("netPerformanceWithCurrencyEffect", "netPerformance"),
                dayPct = pct?.times(100),                       // Ghostfolio sends a fraction
                assetSubClass = h.str("assetSubClass"),
                dataSource = h.str("dataSource"),
                quantity = h.num("quantity"),
                marketPrice = h.num("marketPrice"),
                investment = h.num("investment"),
                dividend = h.num("dividendInBaseCurrency", "dividend"),
                assetClass = h.str("assetClass"),
                sector = h.firstSector(),
                currency = h.str("currency"),
            )
        }.sortedByDescending { it.value }

    /** Chart and headline numbers for one range (1D … Max), for everything or for one account. */
    suspend fun performance(range: Range, accountId: String? = null): RangePerformance {
        val filter = accountId?.let { "&accounts=" + android.net.Uri.encode(it) } ?: ""
        val root = client.get("/api/v2/portfolio/performance?range=${range.api}$filter") as? JsonObject
            ?: throw GhostfolioException("Unexpected performance response")
        val perf = root["performance"] as? JsonObject ?: root
        val points = root["chart"].items().mapNotNull { p ->
            val day = parseDay(p.str("date")) ?: return@mapNotNull null
            val v = p.num("netWorth", "valueWithCurrencyEffect", "value") ?: return@mapNotNull null
            ChartPoint(day, v)
        }.sortedBy { it.epochDay }
        val pct = perf.num("netPerformancePercentageWithCurrencyEffect", "netPerformancePercentage")
        return RangePerformance(
            points = points,
            netPerformance = perf.num("netPerformanceWithCurrencyEffect", "netPerformance"),
            netPerformancePct = pct?.times(100),
            currentValue = perf.num("currentNetWorth", "currentValueInBaseCurrency", "currentValue"),
            totalInvestment = perf.num("totalInvestmentValueWithCurrencyEffect", "totalInvestment"),
        )
    }

    /**
     * Dividends for one range. The totals and bars come from GET /api/v1/portfolio/dividends (what
     * Ghostfolio's own Analysis → Dividends chart uses). The per-holding breakdown and payment list
     * come from the activity list; if that call fails the tab still shows totals and bars.
     */
    suspend fun dividends(range: DivRange): DividendSummary = coroutineScope {
        val group = if (range.byYear) "year" else "month"
        val main = async { dividendBuckets(group, range.api) }
        val last12 = if (range == DivRange.Y1) null else async { runCatching { dividendBuckets("month", "1y") }.getOrNull() }
        val acts = async { runCatching { dividendPayments(range) } }

        val raw = main.await()
        val buckets = fillBuckets(raw, range)
        val trailing = if (range == DivRange.Y1) raw.sumOf { it.value } else last12?.await()?.sumOf { it.value }
        DividendSummary(
            range = range,
            total = raw.sumOf { it.value },
            buckets = buckets,
            trailing12 = trailing,
            payments = acts.await().getOrNull(),
            paymentsError = acts.await().exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
        )
    }

    private suspend fun dividendBuckets(groupBy: String, range: String): List<ChartPoint> {
        val root = client.get("/api/v1/portfolio/dividends?groupBy=$groupBy&range=$range")
        val list = (root as? JsonObject)?.get("dividends") ?: root
        return list.items().mapNotNull { d ->
            val day = parseDay(d.str("date")) ?: return@mapNotNull null
            ChartPoint(day, d.num("investment", "value") ?: 0.0)
        }.sortedBy { it.epochDay }
    }

    @Volatile private var activityCache: Pair<Long, List<DividendPayment>>? = null

    /** Forget cached activities, so the next look picks up new dividends. Called by the top-bar ↻. */
    fun invalidate() { activityCache = null }

    private suspend fun dividendPayments(range: DivRange): List<DividendPayment> {
        val from = rangeStart(range)
        return allDividendPayments().filter { from == null || it.epochDay >= from }
    }

    /**
     * Every DIVIDEND activity, newest first, kept for 10 minutes so the Dividends and Accounts tabs
     * share one download. Ghostfolio has moved the activity list between versions: /api/v1/activities
     * is current (what the Home Assistant integration uses), /api/v1/order is older, and /api/v1/export
     * is the documented export (no account names inline, so they're looked up from its account list).
     */
    suspend fun allDividendPayments(): List<DividendPayment> {
        activityCache?.let { (at, list) -> if (System.currentTimeMillis() - at < 10 * 60_000L) return list }
        val tries = listOf("/api/v1/activities", "/api/v1/order", "/api/v1/export")
        var root: JsonObject? = null
        var firstError: Exception? = null
        for (path in tries) {
            try {
                val r = client.get(path) as? JsonObject ?: continue
                if (r["activities"] != null) { root = r; break }
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
        }
        if (root == null) {
            throw GhostfolioException("Activity list unavailable: " + (firstError?.message ?: "no endpoint returned activities"))
        }
        val accountNames = root["accounts"].items().mapNotNull { acc ->
            val id = acc.str("id") ?: return@mapNotNull null
            id to (acc.str("name") ?: return@mapNotNull null)
        }.toMap()
        val list = root["activities"].items().mapNotNull { a ->
            if (!a.str("type").equals("DIVIDEND", ignoreCase = true)) return@mapNotNull null
            val day = parseDay(a.str("date")) ?: return@mapNotNull null
            val profile = (a["SymbolProfile"] ?: a["symbolProfile"]) as? JsonObject
            val amount = a.num("valueInBaseCurrency", "value")
                ?: run {
                    val q = a.num("quantity") ?: return@run null
                    val p = a.num("unitPrice") ?: return@run null
                    q * p
                }
                ?: return@mapNotNull null
            if (amount <= 0.0) return@mapNotNull null
            val accountObj = a["account"] as? JsonObject
            val accountId = (a["accountId"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                ?: accountObj?.str("id")
            DividendPayment(
                epochDay = day,
                symbol = profile?.str("symbol") ?: a.str("symbol") ?: "?",
                name = profile?.str("name"),
                dataSource = profile?.str("dataSource") ?: a.str("dataSource"),
                account = accountObj?.str("name") ?: accountId?.let { accountNames[it] },
                amount = amount,
                accountId = accountId,
            )
        }.sortedByDescending { it.epochDay }
        activityCache = System.currentTimeMillis() to list
        return list
    }

    /** Dividends received per account id: last 12 months, this year, all time. */
    suspend fun dividendsByAccount(): Map<String, AccountDividends> {
        val today = LocalDate.now()
        val y1 = today.minusYears(1).toEpochDay()
        val ytd = today.withDayOfYear(1).toEpochDay()
        return allDividendPayments().filter { it.accountId != null }.groupBy { it.accountId!! }.mapValues { (_, l) ->
            AccountDividends(
                last12 = l.filter { it.epochDay > y1 }.sumOf { it.amount },
                thisYear = l.filter { it.epochDay >= ytd }.sumOf { it.amount },
                allTime = l.sumOf { it.amount },
            )
        }
    }

    private fun rangeStart(range: DivRange): Long? {
        val today = LocalDate.now()
        return when (range) {
            DivRange.YTD -> today.withDayOfYear(1)
            DivRange.Y1 -> today.minusYears(1)
            DivRange.Y5 -> today.minusYears(5)
            DivRange.MAX -> null
        }?.toEpochDay()
    }

    /** Ghostfolio skips months/years with no dividends. Add them as zero so the bars line up with the calendar. */
    private fun fillBuckets(raw: List<ChartPoint>, range: DivRange): List<ChartPoint> {
        val today = LocalDate.now()
        val have = HashMap<Long, Double>()
        if (range.byYear) {
            raw.forEach { p ->
                val k = LocalDate.ofEpochDay(p.epochDay).withDayOfYear(1).toEpochDay()
                have[k] = (have[k] ?: 0.0) + p.value
            }
            val firstYear = when (range) {
                DivRange.Y5 -> today.year - 5
                else -> raw.firstOrNull()?.let { LocalDate.ofEpochDay(it.epochDay).year } ?: today.year
            }
            return (firstYear..today.year).map { y ->
                val k = LocalDate.of(y, 1, 1).toEpochDay()
                ChartPoint(k, have[k] ?: 0.0)
            }
        }
        raw.forEach { p ->
            val k = LocalDate.ofEpochDay(p.epochDay).withDayOfMonth(1).toEpochDay()
            have[k] = (have[k] ?: 0.0) + p.value
        }
        val thisMonth = today.withDayOfMonth(1)
        // "1y" starts on this date last year, so its first month is partial: 13 bars, nothing dropped.
        val first = if (range == DivRange.YTD) today.withDayOfYear(1) else thisMonth.minusMonths(12)
        return generateSequence(first) { it.plusMonths(1) }
            .takeWhile { !it.isAfter(thisMonth) }
            .map { m -> ChartPoint(m.toEpochDay(), have[m.toEpochDay()] ?: 0.0) }
            .toList()
    }

    suspend fun accounts(): List<Account> {
        val root = client.get("/api/v1/account")
        val list = (root as? JsonObject)?.get("accounts") ?: root
        return list.items().mapNotNull { a ->
            val value = a.num("valueInBaseCurrency", "value") ?: return@mapNotNull null
            if (value <= 0.0) return@mapNotNull null
            val platform = (a["platform"] as? JsonObject)?.str("name")
            Account(a.str("id"), a.str("name") ?: "Account", platform, value)
        }.sortedByDescending { it.value }
    }

    private fun parseDay(s: String?): Long? {
        if (s == null) return null
        return runCatching { LocalDate.parse(s.take(10)).toEpochDay() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toLocalDate().toEpochDay() }.getOrNull()
    }

    companion object {
        @Volatile private var cached: Pair<Config, Repository>? = null

        /** One client per saved config, so the JWT is reused across screens, widget and display mode. */
        fun get(context: Context): Repository? {
            val cfg = Store(context).config() ?: return null
            cached?.let { (c, r) -> if (c == cfg) return r }
            val r = Repository(GhostfolioClient(cfg))
            cached = cfg to r
            return r
        }

        fun reset() { cached = null }
    }
}
