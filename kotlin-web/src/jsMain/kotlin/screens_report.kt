import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLImageElement
import org.w3c.dom.HTMLAnchorElement
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

fun reportScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "NEPSE PULSE",
        "Daily market report",
        "A premium multi-page NEPSE session report built from verified backend data."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)

    val actions = el("div", "report-actions")
    val pdfBtn = actionButton("Download PDF", "primary", "download") { window.asDynamic().print() }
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
    page1.appendChild(reportHeader("NEPSE Daily Market Report", "Page 1 of 5 · Market overview", reportDate))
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
    loadIntraday(onData = { bars ->
        chartHost.innerHTML = ""
        chartHost.appendChild(areaChart(bars, 200, intraday = true, trendChange = change ?: pct))
    }, onError = {
        chartHost.innerHTML = ""
        chartHost.appendChild(emptyState("Intraday chart unavailable", "The index snapshot series has no intraday points yet."))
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
    page2.appendChild(reportHeader("NEPSE Daily Market Report", "Page 2 of 5 · Market movers and trading activity", reportDate))

    val apiGainers = quotesOf(payload?.gainers).filter { (it.change ?: it.pct ?: 0.0) > 0.0 }.take(10)
    val apiLosers = quotesOf(payload?.losers).filter { (it.change ?: it.pct ?: 0.0) < 0.0 }.take(10)
    val gainers = if (apiGainers.isNotEmpty()) apiGainers else Ctx.quotes.filter { (it.change ?: it.pct ?: 0.0) > 0 }.sortedByDescending { it.pct ?: it.change ?: 0.0 }.take(10)
    val losers = if (apiLosers.isNotEmpty()) apiLosers else Ctx.quotes.filter { (it.change ?: it.pct ?: 0.0) < 0 }.sortedBy { it.pct ?: it.change ?: 0.0 }.take(10)
    val volumeRows = (quotesOf(payload?.topTraded).ifEmpty { quotesOf(payload?.topVolume) }).take(10).ifEmpty { volumeLeaders().map { it.quote }.take(10) }
    val turnoverRows = (quotesOf(payload?.topTurnover)).take(10).ifEmpty { Ctx.quotes.sortedByDescending { it.turnover ?: 0.0 }.take(10) }

    page2.appendChild(reportTableSection("Top 10 gainers", gainers, true))
    page2.appendChild(reportTableSection("Top 10 losers", losers, false))
    page2.appendChild(reportTableSection("Top 10 volume leaders", volumeRows, null, "VOLUME", { integer(it.volume) }))
    page2.appendChild(reportTableSection("Top 10 turnover leaders", turnoverRows, null, "TURNOVER", { rupees(it.turnover) }))
    page2.appendChild(reportFooter(reportDate, 2))
    report.appendChild(page2)

    // ---------------- Page 3: Sector performance ----------------
    val page3 = el("div", "report-page")
    page3.appendChild(reportHeader("NEPSE Daily Market Report", "Page 3 of 5 · Sector performance", reportDate))

    val sectors = dedupSectors(Ctx.sectors)
    val strongest = sectors.maxByOrNull { num(pick(it, "changePercent", "change")) ?: Double.NEGATIVE_INFINITY }
    val weakest = sectors.minByOrNull { num(pick(it, "changePercent", "change")) ?: Double.POSITIVE_INFINITY }
    val sectorGrid = el("div", "report-stat-grid")
    if (strongest != null) sectorGrid.appendChild(reportStat("Strongest sector", text(pick(strongest, "sector", "name", "index")) ?: "—", "up"))
    if (weakest != null) sectorGrid.appendChild(reportStat("Weakest sector", text(pick(weakest, "sector", "name", "index")) ?: "—", "down"))
    sectorGrid.appendChild(reportStat("Sectors tracked", integer(sectors.size.toDouble()), ""))
    page3.appendChild(sectorGrid)

    val sectorTable = dataTable(listOf("SECTOR", "CLOSE", "CHANGE", "% CHANGE", "TURNOVER"), setOf(1, 2, 3, 4))
    for (row in sectors.sortedByDescending { abs(num(pick(it, "changePercent", "change")) ?: 0.0) }) {
        val name = (text(pick(row, "sector", "name", "index")) ?: "Sector").let { if (it.endsWith(" Index", true)) it.dropLast(6).trim() else it }
        sectorTable.row(listOf(
            el("div", "", name),
            el("div", "mono", price(num(pick(row, "close", "indexValue", "value")))),
            el("div", "mono", changePoints(num(pick(row, "change", "pointChange")))),
            el("div", "mono tone-" + sectorTone(num(pick(row, "changePercent", "change"))), percent(num(pick(row, "changePercent", "change")))),
            el("div", "mono", rupees(num(pick(row, "turnover"))))
        ))
    }
    page3.appendChild(sectorTable.root.parentElement as HTMLElement)

    // Sector comparison chart (simple bars)
    val chartCard2 = card("report-chart-card")
    chartCard2.appendChild(cardHead("Sector performance comparison", "Daily percentage change"))
    val barsHost = el("div", "report-sector-bars")
    for (row in sectors.sortedByDescending { num(pick(it, "changePercent", "change")) ?: 0.0 }.take(12)) {
        val name = (text(pick(row, "sector", "name", "index")) ?: "Sector").let { if (it.endsWith(" Index", true)) it.dropLast(6).trim() else it }
        val pctValue = num(pick(row, "changePercent", "change"))
        val bar = el("div", "report-bar-row")
        bar.appendChild(el("span", "report-bar-name", name.take(24)))
        val track = el("div", "report-bar-track")
        val fill = el("div", "report-bar-fill " + if ((pctValue ?: 0.0) >= 0) "up" else "down")
        fill.style.width = (abs(pctValue ?: 0.0).coerceAtMost(10.0) * 10.0).roundToInt().toString() + "%"
        track.appendChild(fill)
        bar.appendChild(track)
        bar.appendChild(el("span", "report-bar-value tone-" + sectorTone(pctValue), percent(pctValue)))
        barsHost.appendChild(bar)
    }
    chartCard2.appendChild(barsHost)
    page3.appendChild(chartCard2)

    // Sector breadth
    val breadthNote = el("div", "report-note", "Sector market breadth is derived from advancing versus declining sector indices where the provider publishes them.")
    page3.appendChild(breadthNote)
    page3.appendChild(reportFooter(reportDate, 3))
    report.appendChild(page3)

    // ---------------- Page 4: Market analysis ----------------
    val page4 = el("div", "report-page")
    page4.appendChild(reportHeader("NEPSE Daily Market Report", "Page 4 of 5 · Market analysis", reportDate))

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
    loadHistory("INDEX:NEPSE", countback = 120, onData = { bars ->
        srHost.innerHTML = ""
        if (bars.size >= 20) {
            val recent = bars.takeLast(20)
            val support = recent.minByOrNull { it.low }?.low ?: 0.0
            val resistance = recent.maxByOrNull { it.high }?.high ?: 0.0
            val volatility = stdDev(recent.map { it.close })
            val rsiValue = rsi(bars, 14)
            val srCard = card("report-sr-card")
            srCard.appendChild(cardHead("Support & resistance (estimate)", "Derived from the last 20 daily candles"))
            val g = el("div", "report-stat-grid")
            g.appendChild(reportStat("Support", price(support), "down"))
            g.appendChild(reportStat("Resistance", price(resistance), "up"))
            g.appendChild(reportStat("Volatility (σ)", price(volatility), ""))
            g.appendChild(reportStat("RSI (14)", rsiValue?.let { fixed(it, 1) } ?: "—", ""))
            srCard.appendChild(g)
            srHost.appendChild(srCard)
            val interp = el("p", "muted small", "Bullish interpretation: " + if ((pct ?: 0.0) >= 0 && (ratio ?: 0.0) >= 1.0) "positive breadth supports the session close." else "mixed signals; treat estimates as analytical, not guaranteed.")
            srHost.appendChild(interp)
        } else {
            srHost.appendChild(emptyState("Historical data unavailable", "Support and resistance require at least 20 daily candles."))
        }
    }, onError = {
        srHost.innerHTML = ""
        srHost.appendChild(emptyState("Historical data unavailable", "The NEPSE history service did not return daily candles."))
    })

    page4.appendChild(srHost)
    page4.appendChild(el("div", "report-note", "Analytical estimates are labelled as estimates and are not predictions or guaranteed outcomes."))
    page4.appendChild(reportFooter(reportDate, 4))
    report.appendChild(page4)

    // ---------------- Page 5: News and conclusion ----------------
    val page5 = el("div", "report-page")
    page5.appendChild(reportHeader("NEPSE Daily Market Report", "Page 5 of 5 · News and daily conclusion", reportDate))

    val newsHost = el("div", "report-news")
    newsHost.appendChild(skeleton(80))
    page5.appendChild(newsHost)
    loadFeed(listOf(
        "/api/production/announcements" to "Announcements",
        "/api/production/notices" to "Notices"
    )) { items, errors ->
        newsHost.innerHTML = ""
        if (items.isEmpty()) {
            newsHost.appendChild(emptyState("No provider updates available", if (errors.isEmpty()) "The provider returned no announcements for this session." else errors.first()))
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
    page5.appendChild(reportFooter(reportDate, 5))
    report.appendChild(page5)

    return root
}

// ---------------- helpers ----------------

fun reportHeader(title: String, subtitle: String, date: String): HTMLElement {
    val h = el("div", "report-header")
    h.appendChild(el("div", "report-brand", "NEPSE PULSE"))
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
        cells.add(el("div", "mono", quote.symbol))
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
    val styles = js("""(function(){var css='';try{for(var i=0;i<document.styleSheets.length;i++){var sheet=document.styleSheets[i];try{var rules=sheet.cssRules||sheet.rules;for(var j=0;j<rules.length;j++)css+=rules[j].cssText+'\n';}catch(e){}}}}catch(e){}return css;})()""") as String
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
        val ctx = canvas.getContext("2d") as dynamic
        ctx.scale(2.0, 2.0)
        ctx.drawImage(img, 0.0, 0.0)
        js("URL.revokeObjectURL(url)")
        val dataUrl = canvas.toDataURL("image/png")
        val a = document.createElement("a") as HTMLAnchorElement
        a.href = dataUrl
        a.download = filename
        a.click()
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
EOF
echo done