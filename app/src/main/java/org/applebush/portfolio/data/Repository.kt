package org.applebush.portfolio.data

import android.content.Context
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

        val dayPct = perf.num("netPerformancePercentageWithCurrencyEffect", "netPerformancePercentage")
        return Snapshot(
            total = perf.num("currentNetWorth", "currentValueInBaseCurrency", "currentValue"),
            dayUsd = perf.num("netPerformanceWithCurrencyEffect", "netPerformance"),
            dayPct = dayPct?.times(100),
            holdings = holdings,
            fetchedAt = System.currentTimeMillis(),
        )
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

    /** Chart and headline numbers for one range (1D … Max). */
    suspend fun performance(range: Range): RangePerformance {
        val root = client.get("/api/v2/portfolio/performance?range=${range.api}") as? JsonObject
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
        )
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
