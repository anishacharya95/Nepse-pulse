import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLImageElement
import org.w3c.dom.HTMLAnchorElement
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

var reportRefreshPending: Boolean = true
var reportPendingLoads: Int = 0

fun reportScreen(): HTMLElement {
    reportPendingLoads = 0
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "NEPSE PULSE",
        "Daily market report",
        "A premium multi-page NEPSE session report built from verified backend data."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)

    // Always refresh the backend market snapshot before composing a report.
    // This prevents the report route from rendering an empty/stale Ctx.market.
    if (reportRefreshPending) {
        reportRefreshPending = false
        body.appendChild(loadingState("Loading verified NEPSE market data…"))
        loadMarket(true) { ok, error ->
            if (ok) {
                loadSectors {
                    if (currentRoute == "daily-report" || currentRoute == "report") render()
                }
            } else {
                body.innerHTML = ""
                body.appendChild(emptyState(
                    "Could not load the market report",
                    error ?: "Market data is unavailable. Check your connection and retry."
                ))
                body.appendChild(actionButton("Retry market data", "primary", "refresh") {
                    reportRefreshPending = true
                    render()
                })
            }
        }
        return root
    }

    val actions = el("div", "report-actions")
    val pdfBtn = actionButton("Download PDF", "primary", "download") { printReportPdf() }
    val pngBtn = actionButton("Download PNG", "secondary", "download") { downloadReportPng() }
    val shareBtn = actionButton("Share report", "secondary", "external") { shareReport() }
    val previewBtn = actionButton("Preview report", "ghost", "chart") {
        val target = document.getElementById("report-root") as? HTMLElement
        target?.scrollIntoView()
    }
    actions.add(pdfBtn, pngBtn, shareBtn, previewBtn)
    body.appendChild(actions)

    val report = el("div", "report-root")
    report.id = "report-root"

    // Per-page brand marks are the primary print identity; keep the shared header only as a screen preview.
    // Each logical report page also carries its own logo in reportHeader().
    val printHeader = el("div", "report-print-running-header")
    val printLogo = document.createElement("img") as HTMLImageElement
    printLogo.src = "nepse-pulse-exact-icon.png"
    printLogo.alt = "NEPSE Pulse logo"
    printLogo.width = 30
    printLogo.height = 30
    printLogo.className = "report-print-logo"
    printHeader.appendChild(printLogo)
    printHeader.appendChild(el("div", "report-print-brand", "NEPSE PULSE"))
    printHeader.appendChild(el("div", "report-print-label", "DAILY MARKET REPORT"))
    report.appendChild(printHeader)
    body.appendChild(report)

    val payload = Ctx.market
    val index = indexValues()
    val close = index["close"]
    val change = index["change"]
    val pct = index["pct"]
    val breadth = marketBreadth(payload)
    val turnover = summaryDouble(payload, "turnover", "total traded amount")
    val shares = summaryDouble(payload, "total traded shares", "traded shares")
    val transactions = summaryDouble(payload, "total transactions", "transactions")
    val scrips = summaryDouble(payload, "total scrips traded", "scrips")
    val reportDate = shortDate(text(pick(payload, "businessDate", "date")) ?: text(pick(payload, "updatedAt"))?.take(10) ?: "")

    // ---------------- Page 1: Market overview ----------------
    val page1 = el("div", "report-page")
    page1.appendChild(reportHeader("NEPSE Daily Market Report", "Page 1 of 10 · Market overview", reportDate))
    val coverTitle = el("div", "report-cover-title", "NEPSE Market Overview")
    page1.appendChild(coverTitle)
    page1.appendChild(el("div", "report-cover-sub", "Closing session summary, breadth and index movement"))

    val statGrid = el("div", "report-stat-grid")
    statGrid.appendChild(reportStat("NEPSE close", price(close), toneClass(pct)))
    statGrid.appendChild(reportStat("Point change", changePoints(change), toneClass(pct)))
    statGrid.appendChild(reportStat("Percentage change", percent(pct), toneClass(pct)))
    statGrid.appendChild(reportStat("Total turnover", rupees(turnover), ""))
    statGrid.appendChild(reportStat("Traded shares", integer(shares), ""))
    statGrid.appendChild(reportStat("Transactions", integer(transactions), ""))
    statGrid.appendChild(reportStat("Scrips traded", integer(scrips), ""))
    statGrid.appendChild(reportStat("Advancing", integer((breadth.first ?: 0).toDouble()), "up"))
    statGrid.appendChild(reportStat("Declining", integer((breadth.second ?: 0).toDouble()), "down"))
    statGrid.appendChild(reportStat("Unchanged", integer((breadth.third ?: 0).toDouble()), "flat"))
    page1.appendChild(statGrid)

    val sentiment = when {
        (breadth.first ?: 0) > (breadth.second ?: 0) * 1.2 -> "Bullish"
        (breadth.second ?: 0) > (breadth.first ?: 0) * 1.2 -> "Bearish"
        else -> "Mixed / Neutral"
    }
    page1.appendChild(el("div", "report-sentiment", "Market sentiment: " + sentiment))

    val chartCard = card("report-chart-card")
    chartCard.appendChild(cardHead("NEPSE index movement", "Intraday session series"))
    val chartHost = el("div", "report-chart-host")
    chartHost.appendChild(skeleton(180))
    chartCard.appendChild(chartHost)
    page1.appendChild(chartCard)
    reportPendingLoads += 1
    loadIntraday(onData = { bars ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        chartHost.innerHTML = ""
        chartHost.appendChild(areaChart(bars, 220, intraday = true, trendChange = change ?: pct))
    }, onError = {
        // Some sessions do not publish intraday snapshots. Fall back to the
        // same verified daily NEPSE index history used by the chart screen.
        loadHistory("INDEX:58", countback = 60, onData = { bars ->
            reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
            chartHost.innerHTML = ""
            chartHost.appendChild(areaChart(bars, 220, intraday = false, trendChange = change ?: pct))
            chartCard.querySelector(".card-head p")?.let { it.textContent = "Daily index history · intraday feed unavailable" }
        }, onError = {
            reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
            chartHost.innerHTML = ""
            chartHost.appendChild(emptyState("Index chart unavailable", "Neither intraday nor daily NEPSE index history is currently available."))
        })
    })

    val range = el("div", "report-range")
    range.appendChild(pair("Day high", price(index["high"])))
    range.appendChild(pair("Day low", price(index["low"])))
    range.appendChild(pair("Previous close", price(index["prev"])))
    page1.appendChild(range)
    page1.appendChild(reportFooter(reportDate, 1))
    report.appendChild(page1)

    // ---------------- Page 2: Market movers ----------------
    val page2 = el("div", "report-page")
    page2.appendChild(reportHeader("NEPSE Daily Market Report", "Page 2 of 10 · Gainers and losers", reportDate))

    val apiGainers = quotesOf(payload?.gainers).filter { (it.change ?: it.pct ?: 0.0) > 0.0 }.take(10)
    val apiLosers = quotesOf(payload?.losers).filter { (it.change ?: it.pct ?: 0.0) < 0.0 }.take(10)
    val gainers = if (apiGainers.isNotEmpty()) apiGainers else Ctx.quotes.filter { (it.change ?: it.pct ?: 0.0) > 0 }.sortedByDescending { it.pct ?: it.change ?: 0.0 }.take(10)
    val losers = if (apiLosers.isNotEmpty()) apiLosers else Ctx.quotes.filter { (it.change ?: it.pct ?: 0.0) < 0 }.sortedBy { it.pct ?: it.change ?: 0.0 }.take(10)
    val volumeRows = (quotesOf(payload?.topTraded).ifEmpty { quotesOf(payload?.topVolume) }).take(10).ifEmpty { volumeLeaders().map { it.quote }.take(10) }
    val turnoverRows = (quotesOf(payload?.topTurnover)).take(10).ifEmpty { Ctx.quotes.sortedByDescending { it.turnover ?: 0.0 }.take(10) }

    page2.appendChild(reportTableSection("Top 10 gainers", gainers, true))
    page2.appendChild(reportTableSection("Top 10 losers", losers, false))
    page2.appendChild(reportFooter(reportDate, 2))
    report.appendChild(page2)

    // ---------------- Page 3: Volume and turnover ----------------
    val page3m = el("div", "report-page")
    page3m.appendChild(reportHeader("NEPSE Daily Market Report", "Page 3 of 10 · Volume and turnover leaders", reportDate))
    page3m.appendChild(reportTableSection("Top 10 volume leaders", volumeRows, null, "VOLUME", { integer(it.volume) }))
    page3m.appendChild(reportTableSection("Top 10 turnover leaders", turnoverRows, null, "TURNOVER", { rupees(it.turnover) }))
    page3m.appendChild(reportFooter(reportDate, 3))
    report.appendChild(page3m)

    // ---------------- Page 4: Sector performance ----------------
    val page3 = el("div", "report-page")
    page3.appendChild(reportHeader("NEPSE Daily Market Report", "Page 4 of 10 · Sector performance", reportDate))

    // Use the exact live sector fields consumed by the Sector Heatmap.
    // Never treat point-change as percentage-change or use a fallback key with different units.
    val sectors = dedupSectors(Ctx.sectors).filter {
        text(pick(it, "sector", "name")) != null && num(pick(it, "indexValue")) != null
    }
    val strongest = sectors.filter { num(pick(it, "changePercent")) != null }.maxByOrNull { num(pick(it, "changePercent")) ?: Double.NEGATIVE_INFINITY }
    val weakest = sectors.filter { num(pick(it, "changePercent")) != null }.minByOrNull { num(pick(it, "changePercent")) ?: Double.POSITIVE_INFINITY }
    val sectorUp = sectors.count { (num(pick(it, "changePercent")) ?: 0.0) > 0.0 }
    val sectorDown = sectors.count { (num(pick(it, "changePercent")) ?: 0.0) < 0.0 }
    val sectorFlat = sectors.count { (num(pick(it, "changePercent")) ?: 0.0) == 0.0 }
    val sectorGrid = el("div", "report-stat-grid")
    val strongestName = if (strongest != null) text(pick(strongest, "sector", "name")) ?: "—" else "N/A"
    val weakestName = if (weakest != null) text(pick(weakest, "sector", "name")) ?: "—" else "N/A"
    sectorGrid.appendChild(reportStat("Strongest sector", strongestName, "up"))
    sectorGrid.appendChild(reportStat("Weakest sector", weakestName, "down"))
    sectorGrid.appendChild(reportStat("Sectors tracked", integer(sectors.size.toDouble()), ""))
    sectorGrid.appendChild(reportStat("Sector breadth", "$sectorUp up · $sectorDown down · $sectorFlat flat", ""))
    page3.appendChild(sectorGrid)

    val sectorTable = dataTable(listOf("SECTOR", "INDEX VALUE", "POINT CHANGE", "% CHANGE", "ADV / DEC"), setOf(1, 2, 3, 4))
    for (row in sectors.sortedByDescending { abs(num(pick(it, "changePercent")) ?: 0.0) }) {
        val name = text(pick(row, "sector", "name")) ?: "Sector"
        val pctValue = num(pick(row, "changePercent"))
        val adv = num(pick(row, "advancing"))
        val dec = num(pick(row, "declining"))
        sectorTable.row(listOf(
            el("div", "", name),
            el("div", "mono", price(num(pick(row, "indexValue")))),
            el("div", "mono", changePoints(num(pick(row, "change")))),
            el("div", "mono tone-" + sectorTone(pctValue), percent(pctValue)),
            el("div", "mono", if (adv != null || dec != null) integer(adv) + " / " + integer(dec) else "N/A")
        ))
    }
    if (sectors.isEmpty()) sectorTable.empty("Live sector snapshot unavailable. No sector values are being estimated.")
    page3.appendChild(sectorTable.root.parentElement as HTMLElement)

    val chartCard2 = card("report-chart-card")
    chartCard2.appendChild(cardHead("Sector performance comparison", "Live daily percentage change from /api/sectors"))
    val barsHost = el("div", "report-sector-bars")
    val maxSectorMove = sectors.mapNotNull { num(pick(it, "changePercent"))?.let { v -> abs(v) } }.maxOrNull()?.coerceAtLeast(0.01) ?: 1.0
    for (row in sectors.sortedByDescending { num(pick(it, "changePercent")) ?: Double.NEGATIVE_INFINITY }) {
        val name = text(pick(row, "sector", "name")) ?: continue
        val pctValue = num(pick(row, "changePercent")) ?: continue
        val bar = el("div", "report-bar-row")
        bar.appendChild(el("span", "report-bar-name", name.take(24)))
        val track = el("div", "report-bar-track")
        val fill = el("div", "report-bar-fill " + if (pctValue >= 0) "up" else "down")
        fill.style.width = (abs(pctValue) / maxSectorMove * 100.0).roundToInt().coerceIn(2, 100).toString() + "%"
        track.appendChild(fill)
        bar.appendChild(track)
        bar.appendChild(el("span", "report-bar-value tone-" + sectorTone(pctValue), percent(pctValue)))
        barsHost.appendChild(bar)
    }
    if (sectors.none { num(pick(it, "changePercent")) != null }) barsHost.appendChild(emptyState("Sector comparison unavailable", "The live sector endpoint did not provide daily percentage changes."))
    chartCard2.appendChild(barsHost)
    page3.appendChild(chartCard2)
    page3.appendChild(el("div", "report-note", "Source: live NEPSE Pulse sector snapshot (/api/sectors). Index values and percentage changes are shown only when supplied by the feed; missing turnover or breadth fields remain N/A."))
    page3.appendChild(reportFooter(reportDate, 4))
    report.appendChild(page3)

    // ---------------- Page 4: Market analysis ----------------
    val page4 = el("div", "report-page")
    page4.appendChild(reportHeader("NEPSE Daily Market Report", "Page 5 of 10 · Market analysis", reportDate))

    val analysisGrid = el("div", "report-stat-grid")
    analysisGrid.appendChild(reportStat("Advance/decline", (breadth.first ?: 0).toString() + " / " + (breadth.second ?: 0).toString(), ""))
    val ratio = if ((breadth.second ?: 0) > 0) (breadth.first ?: 0).toDouble() / (breadth.second ?: 1) else null
    analysisGrid.appendChild(reportStat("A/D ratio", if (ratio == null) "—" else fixed(ratio, 2), ""))
    analysisGrid.appendChild(reportStat("Turnover", rupees(turnover), ""))
    analysisGrid.appendChild(reportStat("Transactions", integer(transactions), ""))
    page4.appendChild(analysisGrid)

    val analysisNotes = el("ul", "report-notes")
    analysisNotes.appendChild(el("li", "", "Market breadth: " + (breadth.first ?: 0) + " advancing, " + (breadth.second ?: 0) + " declining, " + (breadth.third ?: 0) + " unchanged."))
    analysisNotes.appendChild(el("li", "", "Turnover analysis: total traded value " + rupees(turnover) + " across " + integer(transactions) + " contracts."))
    analysisNotes.appendChild(el("li", "", "NEPSE trend: " + (if ((pct ?: 0.0) >= 0) "positive session close" else "negative session close") + " (" + percent(pct) + ")."))
    val srHost = el("div", "report-sr")
    srHost.appendChild(el("div", "muted small", "Loading historical support/resistance…"))
    page4.appendChild(analysisNotes)

    // Support/resistance from real history
    // Index id 58 is the NEPSE index history endpoint used elsewhere in the app.
    // "INDEX:NEPSE" was resolving to index=NEPSE and returned no technical data.
    reportPendingLoads += 1
    loadHistory("INDEX:58", countback = 260, onData = { bars ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        srHost.innerHTML = ""
        if (bars.size >= 20) {
            val analysis = analyzeBars(bars)
            val macdData = macdSeries(closesOf(bars))
            val macdValue = macdData.macd.lastOrNull()
            val macdSignal = macdData.signal.lastOrNull()
            val srCard = card("report-sr-card")
            srCard.appendChild(cardHead("NEPSE technical indicators", "Calculated from verified daily index candles"))
            val g = el("div", "report-stat-grid")
            g.appendChild(reportStat("Trend", analysis.trend, ""))
            g.appendChild(reportStat("RSI (14)", analysis.rsi?.let { fixed(it, 1) } ?: "N/A", ""))
            g.appendChild(reportStat("SMA 20", price(analysis.sma20), ""))
            g.appendChild(reportStat("SMA 50", price(analysis.sma50), ""))
            g.appendChild(reportStat("SMA 200", price(analysis.sma200), ""))
            g.appendChild(reportStat("MACD / Signal", if (macdValue != null && macdSignal != null) fixed(macdValue, 2) + " / " + fixed(macdSignal, 2) else "N/A", ""))
            g.appendChild(reportStat("Support (est.)", price(analysis.support), "down"))
            g.appendChild(reportStat("Resistance (est.)", price(analysis.resistance), "up"))
            g.appendChild(reportStat("52-week high", price(analysis.high52), ""))
            g.appendChild(reportStat("52-week low", price(analysis.low52), ""))
            srCard.appendChild(g)
            srHost.appendChild(srCard)
            srHost.appendChild(el("p", "muted small", "Three-month OHLC candlestick views with and without MACD and RSI are provided on the dedicated Technical Trend chart page."))
        } else {
            srHost.appendChild(emptyState("Historical data unavailable", "Technical indicators require at least 20 verified daily index candles."))
        }
    }, onError = {
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        srHost.innerHTML = ""
        srHost.appendChild(emptyState("Historical data unavailable", "The NEPSE history service did not return daily candles."))
    })

    page4.appendChild(srHost)
    page4.appendChild(el("div", "report-note", "Analytical estimates are labelled as estimates and are not predictions or guaranteed outcomes."))
    page4.appendChild(reportFooter(reportDate, 5))
    report.appendChild(page4)

    // ---------------- Page 6: Three-month NEPSE OHLC technical trend ----------------
    // Keep this report page sourced from real daily index candles only.
    val page10 = el("div", "report-page")
    page10.appendChild(reportHeader("NEPSE Daily Market Report", "Page 6 of 10 · Technical Trend · Three-month OHLC", reportDate))
    page10.appendChild(el("div", "report-note", "Daily NEPSE index candles · approximately three months of trading sessions · volume shown beneath price. Charts use the same NEPSE history feed as the app's index charts."))
    val cleanChartCard = card("report-chart-card report-technical-chart-card")
    cleanChartCard.appendChild(cardHead("NEPSE OHLC · Price and volume", "Daily candlesticks · no MACD or RSI panels"))
    val cleanChartHost = el("div", "report-kchart-host")
    cleanChartCard.appendChild(cleanChartHost)
    page10.appendChild(cleanChartCard)
    val indicatorChartCard = card("report-chart-card report-technical-chart-card")
    indicatorChartCard.appendChild(cardHead("NEPSE OHLC · MACD and RSI", "Daily candlesticks with MACD and RSI indicator panels"))
    val indicatorChartHost = el("div", "report-kchart-host")
    indicatorChartCard.appendChild(indicatorChartHost)
    page10.appendChild(indicatorChartCard)
    val technicalSource = el("div", "report-note", "Loading verified three-month NEPSE daily OHLC history…")
    page10.appendChild(technicalSource)
    reportPendingLoads += 1
    loadHistory("INDEX:58", countback = 75, onData = { history ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        val threeMonths = normalizeBars(history).takeLast(65)
        if (threeMonths.size < 20) {
            technicalSource.textContent = "The NEPSE history feed returned fewer than 20 daily candles. Charts are omitted rather than filled with estimated values."
            cleanChartHost.appendChild(emptyState("Insufficient NEPSE history", "At least 20 daily OHLC candles are required."))
            indicatorChartHost.appendChild(emptyState("Insufficient NEPSE history", "At least 20 daily OHLC candles are required."))
        } else {
            technicalSource.textContent = "Source: /api/history?index=58 · " + threeMonths.size + " daily candles · " + chartDay(threeMonths.first().time) + " to " + chartDay(threeMonths.last().time) + "."
            val cleanChart = NpKChart(cleanChartHost, height = 300, intraday = false)
            cleanChart.symbol = "NEPSE"
            cleanChart.rangeLabel = "3M"
            cleanChart.intervalLabel = "1D"
            cleanChart.setIndicators(emptySet())
            cleanChart.setData(threeMonths)
            val indicatorChart = NpKChart(indicatorChartHost, height = 380, intraday = false)
            indicatorChart.symbol = "NEPSE"
            indicatorChart.rangeLabel = "3M"
            indicatorChart.intervalLabel = "1D"
            indicatorChart.setIndicators(linkedSetOf("MACD", "RSI"))
            indicatorChart.setData(threeMonths)
        }
    }, onError = { message ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        technicalSource.textContent = "Three-month NEPSE OHLC history unavailable: " + message
        cleanChartHost.appendChild(emptyState("NEPSE OHLC unavailable", "The index history service did not return daily candles."))
        indicatorChartHost.appendChild(emptyState("NEPSE indicators unavailable", "MACD and RSI require verified daily candles."))
    })
    page10.appendChild(el("div", "report-note", "MACD (12, 26, 9) and RSI (14) are calculated from the displayed daily close series. Indicator panels are analytical tools, not trading instructions."))
    page10.appendChild(reportFooter(reportDate, 6))
    report.appendChild(page10)

    // ---------------- Page 5: News and conclusion ----------------
    val page5 = el("div", "report-page")
    page5.appendChild(reportHeader("NEPSE Daily Market Report", "Page 7 of 10 · Notices, news and daily conclusion", reportDate))

    val newsHost = el("div", "report-news")
    newsHost.appendChild(skeleton(80))
    page5.appendChild(newsHost)
    reportPendingLoads += 1
    loadFeed(listOf(
        "/api/production/announcements" to "Announcements",
        "/api/production/notices" to "Notices",
        "/api/news?limit=12" to "Market news"
    )) { items, errors ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        newsHost.innerHTML = ""
        if (items.isEmpty()) {
            newsHost.appendChild(emptyState("Notices and market news unavailable", if (errors.isEmpty()) "The provider returned no announcements for this session." else errors.first()))
        } else {
            for (item in items.take(8)) {
                val row = el("div", "report-news-item")
                row.appendChild(el("div", "report-news-title", item.title))
                if (item.detail.isNotBlank() && item.detail != item.title) {
                    row.appendChild(el("div", "report-news-detail", item.detail.take(180)))
                }
                row.appendChild(el("div", "report-news-meta", item.source + " · " + shortDate(item.date)))
                newsHost.appendChild(row)
            }
        }
    }

    val conclusion = el("div", "report-conclusion")
    conclusion.appendChild(el("h3", "", "Daily market summary"))
    conclusion.appendChild(el("p", "", "NEPSE closed at " + price(close) + " (" + percent(pct) + "). Market breadth showed " + (breadth.first ?: 0) + " advancing versus " + (breadth.second ?: 0) + " declining securities."))
    val bullFactors = el("ul", "report-notes")
    bullFactors.appendChild(el("li", "", "Bullish factors: " + if ((breadth.first ?: 0) > (breadth.second ?: 0)) "positive breadth and advancing participation." else "limited; breadth was not clearly positive."))
    bullFactors.appendChild(el("li", "", "Bearish factors: " + if ((breadth.second ?: 0) > (breadth.first ?: 0)) "declining participation outweighed advancers." else "limited; decliners did not dominate."))
    bullFactors.appendChild(el("li", "", "Observations for the next session: monitor turnover concentration, sector leadership and the support/resistance estimates above."))
    conclusion.appendChild(bullFactors)
    page5.appendChild(conclusion)
    page5.appendChild(reportFooter(reportDate, 7))
    report.appendChild(page5)


    // ---------------- Page 7: Top buyers ----------------
    val page7 = el("div", "report-page")
    page7.appendChild(reportHeader("NEPSE Daily Market Report", "Page 8 of 10 · Broker analysis · Top buyers", reportDate))
    val buyerHost = el("div", "report-broker-host")
    buyerHost.appendChild(loadingState("Loading today's executed floorsheet for broker analysis…"))
    page7.appendChild(buyerHost)
    reportPendingLoads += 1
    loadFloorsheet { ok, error ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        buyerHost.innerHTML = ""
        if (!ok || FloorsheetStore.rows.isEmpty()) {
            buyerHost.appendChild(emptyState("Broker analysis unavailable", error ?: "Today's executed floorsheet is not available. No broker rankings have been fabricated."))
        } else {
            val flows = brokerFlows(FloorsheetStore.rows)
            val buyers = flows.filter { it.buy > 0.0 }.sortedByDescending { it.buy }.take(10)
            val mostActive = flows.maxByOrNull { it.total }
            val stats = el("div", "report-stat-grid")
            stats.appendChild(reportStat("Floorsheet rows", integer(FloorsheetStore.rows.size.toDouble()), ""))
            stats.appendChild(reportStat("Active brokers", integer(flows.size.toDouble()), ""))
            stats.appendChild(reportStat("Top active broker", mostActive?.let { it.name + " (#" + it.id + ")" } ?: "N/A", ""))
            buyerHost.appendChild(stats)
            buyerHost.appendChild(reportBrokerRanking("Top 10 buyers by executed value", buyers, true))
            buyerHost.appendChild(el("div", "report-note", "Buy-side rankings aggregate recorded executed floorsheet contract value for the selected session. They do not indicate beneficial ownership or future intent."))
        }
    }
    page7.appendChild(reportFooter(reportDate, 8))
    report.appendChild(page7)

    // ---------------- Page 8: Top sellers ----------------
    val page8 = el("div", "report-page")
    page8.appendChild(reportHeader("NEPSE Daily Market Report", "Page 9 of 10 · Broker analysis · Top sellers", reportDate))
    val sellerHost = el("div", "report-broker-host")
    sellerHost.appendChild(loadingState("Loading today's seller-side broker totals…"))
    page8.appendChild(sellerHost)
    reportPendingLoads += 1
    loadFloorsheet { ok, error ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        sellerHost.innerHTML = ""
        if (!ok || FloorsheetStore.rows.isEmpty()) {
            sellerHost.appendChild(emptyState("Seller analysis unavailable", error ?: "Today's executed floorsheet is not available."))
        } else {
            val sellers = brokerFlows(FloorsheetStore.rows).filter { it.sell > 0.0 }.sortedByDescending { it.sell }.take(10)
            sellerHost.appendChild(reportBrokerRanking("Top 10 sellers by executed value", sellers, false))
            sellerHost.appendChild(el("div", "report-note", "Sell-side rankings aggregate recorded executed floorsheet contract value for the selected session. A broker may appear on both buyer and seller rankings."))
        }
    }
    page8.appendChild(reportFooter(reportDate, 9))
    report.appendChild(page8)

    // ---------------- Page 9: Traders Zone Scan Desk ----------------
    val page9 = el("div", "report-page")
    page9.appendChild(reportHeader("NEPSE Daily Market Report", "Page 10 of 10 · Traders Zone · Scan Desk", reportDate))
    val scanHost = el("div", "report-scan-host")
    scanHost.appendChild(loadingState("Running technical scans on the provider-backed NEPSE universe…"))
    page9.appendChild(scanHost)
    reportPendingLoads += 1
    loadTechnical { ok, error ->
        reportPendingLoads = (reportPendingLoads - 1).coerceAtLeast(0)
        scanHost.innerHTML = ""
        if (!ok || TaStore.rows.isEmpty()) {
            scanHost.appendChild(emptyState("Traders Zone Scan Desk unavailable", error ?: TaStore.error ?: "Verified technical scan data is unavailable."))
        } else {
            val scans = traderScans()
            val summary = el("div", "report-stat-grid")
            summary.appendChild(reportStat("Securities scanned", integer(TaStore.rows.size.toDouble()), ""))
            summary.appendChild(reportStat("Scan strategies", integer(scans.size.toDouble()), ""))
            summary.appendChild(reportStat("Updated", TaStore.updated.ifBlank { "Provider snapshot" }, ""))
            scanHost.appendChild(summary)
            for (scan in scans) {
                val matches = TaStore.rows.filter(scan.test).sortedByDescending { it.change ?: 0.0 }.take(8)
                val panel = el("div", "report-scan-panel")
                panel.appendChild(el("div", "report-section-title", scan.name + " · " + TaStore.rows.count(scan.test) + " matches"))
                panel.appendChild(el("div", "report-scan-description", scan.description))
                if (matches.isEmpty()) {
                    panel.appendChild(el("div", "muted small", "No securities currently match this scan."))
                } else {
                    val chips = el("div", "report-scan-chips")
                    for (match in matches) chips.appendChild(el("span", "report-scan-chip", match.symbol + " · " + (match.change?.let { percent(it) } ?: "N/A")))
                    panel.appendChild(chips)
                }
                scanHost.appendChild(panel)
            }
            scanHost.appendChild(el("div", "report-note", "Scan Desk signals are computed from the app's provider-backed daily technical screener. These are screening results, not buy/sell recommendations. Missing indicators are not imputed."))
        }
    }
    page9.appendChild(reportFooter(reportDate, 10))
    report.appendChild(page9)

    
    return root
}

// ---------------- helpers ----------------

fun reportBrokerRanking(title: String, flows: List<BrokerFlow>, buyers: Boolean): HTMLElement {
    val panel = el("div", "report-broker-card")
    panel.appendChild(el("h3", "report-section-title", title))
    val maxAmount = flows.maxOfOrNull { if (buyers) it.buy else it.sell }?.coerceAtLeast(1.0) ?: 1.0
    val bars = el("div", "report-sector-bars")
    for (flow in flows) {
        val amount = if (buyers) flow.buy else flow.sell
        val row = el("div", "report-bar-row")
        row.appendChild(el("span", "report-bar-name", "Broker " + flow.id + " · " + flow.name.take(16)))
        val track = el("div", "report-bar-track")
        val fill = el("div", "report-bar-fill " + if (buyers) "up" else "down")
        fill.style.width = (amount / maxAmount * 100.0).roundToInt().coerceIn(2, 100).toString() + "%"
        track.appendChild(fill)
        row.appendChild(track)
        row.appendChild(el("span", "report-bar-value", rupees(amount)))
        bars.appendChild(row)
    }
    if (flows.isEmpty()) bars.appendChild(emptyState("No broker records", "No executed broker-side values were present in the floorsheet."))
    panel.appendChild(bars)
    val total = flows.sumOf { if (buyers) it.buy else it.sell }.coerceAtLeast(1.0)
    val table = dataTable(listOf("RANK", "BROKER", "VALUE", "SHARE"), setOf(0, 2, 3))
    for ((i, flow) in flows.withIndex()) {
        val amount = if (buyers) flow.buy else flow.sell
        val broker = el("div", "broker-cell")
        broker.appendChild(el("strong", "", "Broker " + flow.id))
        broker.appendChild(el("small", "", flow.name))
        table.row(listOf(el("div", "mono", (i + 1).toString()), broker, el("div", "mono", rupees(amount)), el("div", "mono", percent(amount / total * 100.0))))
    }
    panel.appendChild(table.root.parentElement as HTMLElement)
    return panel
}

fun reportHeader(title: String, subtitle: String, date: String): HTMLElement {
    val h = el("div", "report-header")
    val brand = el("div", "report-brand")
    val logo = document.createElement("img") as HTMLImageElement
    logo.src = "nepse-pulse-exact-icon.png"
    logo.alt = "NEPSE Pulse app logo"
    logo.width = 38
    logo.height = 38
    logo.className = "report-logo"
    brand.appendChild(logo)
    brand.appendChild(el("span", "", "NEPSE PULSE"))
    h.appendChild(brand)
    h.appendChild(el("div", "report-title", title))
    h.appendChild(el("div", "report-subtitle", subtitle))
    h.appendChild(el("div", "report-date", "Report date: " + date))
    return h
}

fun reportFooter(date: String, page: Int): HTMLElement {
    val f = el("div", "report-footer")
    f.appendChild(el("span", "", "NEPSE Pulse · " + date))
    f.appendChild(el("span", "", "Page " + page))
    return f
}

fun reportStat(label: String, value: String, tone: String): HTMLElement {
    val tile = el("div", "report-stat")
    tile.appendChild(el("div", "report-stat-label", label))
    tile.appendChild(el("div", "report-stat-value " + tone, value))
    return tile
}

fun reportTableSection(title: String, rows: List<Quote>, positive: Boolean?, metricHeader: String = "", metricValue: (Quote) -> String = { "" }): HTMLElement {
    val section = el("div", "report-section")
    section.appendChild(el("h3", "report-section-title", title))
    val headers = if (metricHeader.isBlank()) listOf("SYMBOL", "NAME", "LTP", "CHANGE", "% CHANGE") else listOf("SYMBOL", "NAME", metricHeader, "LTP", "CHANGE", "% CHANGE")
    val numeric = if (metricHeader.isBlank()) setOf(2, 3, 4) else setOf(2, 3, 4, 5)
    val table = dataTable(headers, numeric)
    for (quote in rows) {
        val tone = if (positive == true) "up" else if (positive == false) "down" else quote.tone
        val cells = mutableListOf<HTMLElement>()
        val symbolCell = el("div", "report-symbol-cell")
        symbolCell.appendChild(el("div", "mono", quote.symbol))
        attachStockSparkline(symbolCell, quote.symbol)
        cells.add(symbolCell)
        cells.add(el("div", "", quote.name.take(26)))
        if (!metricHeader.isBlank()) cells.add(el("div", "mono", metricValue(quote)))
        cells.add(el("div", "mono", price(quote.ltp)))
        cells.add(el("div", "mono tone-" + tone, changePoints(quote.change)))
        cells.add(el("div", "mono tone-" + tone, percent(quote.changePercent)))
        table.row(cells)
    }
    if (rows.isEmpty()) table.empty("No data available for this section.")
    section.appendChild(table.root.parentElement as HTMLElement)
    return section
}

fun dedupSectors(rows: List<dynamic>): List<dynamic> {
    val names = rows.map { text(pick(it, "sector", "name", "index")) ?: "" }
    return rows.filter { row ->
        val name = text(pick(row, "sector", "name", "index")) ?: ""
        if (!name.endsWith(" Index", true)) return@filter true
        val base = name.dropLast(6).trim()
        names.none { it.equals(base, true) }
    }
}

fun stdDev(values: List<Double>): Double {
    if (values.size < 2) return 0.0
    val mean = values.average()
    val variance = values.map { (it - mean) * (it - mean) }.average()
    return kotlin.math.sqrt(variance)
}

fun printReportPdf() {
    // Android WebView can start printing before the local logo or sparkline
    // requests finish. Wait briefly for report assets so every printed page
    // has its brand mark and available real-history mini charts.
    var attempts = 0
    fun printWhenReady() {
        val images = document.querySelectorAll(".report-logo, .report-print-logo")
        var logosReady = true
        for (i in 0 until images.length) {
            val image = images.item(i) as? HTMLImageElement ?: continue
            if (!image.complete || image.naturalWidth <= 0) logosReady = false
        }
        if ((!logosReady || SparklineCache.loading.isNotEmpty() || reportPendingLoads > 0) && attempts < 120) {
            attempts += 1
            window.asDynamic().setTimeout({ printWhenReady() }, 250)
            return
        }
        val native = window.asDynamic().NP_NATIVE_APP
        try {
            if (native != null && native != undefined && native.printReportPdf != null) {
                native.printReportPdf()
            } else {
                window.asDynamic().print()
            }
        } catch (_: Throwable) {
            window.asDynamic().print()
        }
    }
    printWhenReady()
}

fun downloadReportPng() {
    val pages = document.querySelectorAll(".report-page")
    for (i in 0 until pages.length) {
        val node = pages.item(i) as? HTMLElement ?: continue
        captureNodePng(node, "nepse-report-page-" + (i + 1) + ".png")
    }
}

fun captureNodePng(node: HTMLElement, filename: String) {
    val width = max(1, node.scrollWidth)
    val height = max(1, node.scrollHeight)
    val styleText = StringBuilder()
    val sheets = document.asDynamic().styleSheets
    val sheetCount = num(sheets.length)?.toInt() ?: 0
    for (sheetIndex in 0 until sheetCount) {
        try {
            val rules = sheets[sheetIndex].cssRules
            val ruleCount = num(rules.length)?.toInt() ?: 0
            for (ruleIndex in 0 until ruleCount) {
                styleText.append(rules[ruleIndex].cssText.toString()).append("\n")
            }
        } catch (_: Throwable) {
            // Cross-origin stylesheets are skipped; the local app stylesheet is embedded.
        }
    }
    val styles = styleText.toString()
    val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='" + width + "' height='" + height + "'>" +
        "<foreignObject width='100%' height='100%'>" +
        "<div xmlns='http://www.w3.org/1999/xhtml'><style>" + styles + "</style>" + node.outerHTML + "</div>" +
        "</foreignObject></svg>"
    val blob = js("new Blob([svg], {type:'image/svg+xml;charset=utf-8'})")
    val url = js("URL.createObjectURL(blob)") as String
    val img = document.createElement("img") as HTMLImageElement
    img.onload = {
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        canvas.width = width * 2
        canvas.height = height * 2
        val ctx: dynamic = canvas.getContext("2d")
        ctx.scale(2.0, 2.0)
        ctx.drawImage(img, 0.0, 0.0)
        js("URL.revokeObjectURL(url)")
        val dataUrl = canvas.toDataURL("image/png")
        val native = window.asDynamic().NP_NATIVE_APP
        if (native != null && native != undefined && native.saveBase64File != null) {
            native.saveBase64File(filename, "image/png", dataUrl.substringAfter(","))
            toast("Saving " + filename + " to Downloads…", "info")
        } else {
            val a = document.createElement("a") as HTMLAnchorElement
            a.href = dataUrl
            a.download = filename
            a.click()
        }
    }
    img.src = url
}

fun shareReport() {
    val nav = window.asDynamic().navigator
    try {
        if (nav.share != undefined) {
            nav.share(js("{title:'NEPSE Daily Market Report', text:'NEPSE Pulse daily market report', url: window.location.href}"))
        } else {
            toast("Sharing is not supported in this browser.", "info")
        }
    } catch (t: Throwable) {
        toast("Sharing failed.", "error")
    }
}

