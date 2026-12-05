import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import kotlin.math.sqrt

private const val CDSC_IPO_RESULT_URL = "https://iporesult.cdsc.com.np/"

private fun intelligenceField(label: String, input: HTMLElement): HTMLElement {
    val wrap = el("div", "tool-field")
    wrap.appendChild(el("span", "tool-label", label))
    wrap.appendChild(input)
    return wrap
}

private fun intelligenceNote(message: String, tone: String = "neutral"): HTMLElement =
    el("p", "tool-note tone-" + tone, message)

private fun intelligenceCard(title: String, hint: String): HTMLElement {
    val node = card("intelligence-card")
    node.appendChild(cardHead(title, hint))
    return node
}

// ---------------------------------------------------------------- IPO result checker

fun ipoResultCheckerScreen(): HTMLElement {
    val root = el("div", "screen")
    val body = el("div", "screen-body")
    root.appendChild(pageHead(
        "PRIMARY MARKET",
        "IPO result checker",
        "Enter your 16-digit BOID, then continue to CDSC's official allotment-result portal.",
        listOf(actionButton("IPO centre", "secondary", "ipo") { go("ipo") })
    ))
    root.appendChild(body)

    val panel = intelligenceCard("Check allotment securely", "Your BOID stays on this screen and is never sent to NEPSE Pulse servers.")
    val status = el("p", "muted small", "Select the company/issue and enter the 16-digit BOID linked to your Demat account.")
    val input = field("16-digit BOID", "text")
    val companySelect = el("select", "tool-select")
    val chooseCompany = document.createElement("option")
    chooseCompany.setAttribute("value", "")
    chooseCompany.textContent = "Select company / IPO issue"
    companySelect.appendChild(chooseCompany)
    var selectedCompany = ""
    companySelect.addEventListener("change", {
        selectedCompany = companySelect.asDynamic().value?.toString() ?: ""
        status.textContent = if (selectedCompany.isBlank())
            "Select the IPO company, then enter your BOID."
        else
            "Selected: " + selectedCompany + ". Choose the same issue on the official CDSC result page."
    })
    input.maxLength = 16
    input.setAttribute("inputmode", "numeric")
    input.setAttribute("autocomplete", "off")
    input.setAttribute("autocapitalize", "off")
    input.setAttribute("pattern", "[0-9]{16}")
    val actions = el("div", "toolbar")
    val copy = actionButton("Copy BOID", "secondary", "copy") {
        val value = input.value.trim()
        if (!value.matches(Regex("[0-9]{16}"))) {
            toast("Enter all 16 digits of your BOID first.", "warning")
        } else {
            try {
                val promise = window.navigator.asDynamic().clipboard.writeText(value)
                promise.then({ _: dynamic ->
                    toast("BOID copied. Paste it on the official CDSC page.", "success")
                    null
                }, { _: dynamic ->
                    input.focus()
                    input.select()
                    toast("Select and copy your BOID, then paste it on the official CDSC page.", "info")
                    null
                })
            } catch (_: Throwable) {
                input.focus()
                input.select()
                toast("Select and copy your BOID, then paste it on the official CDSC page.", "info")
            }
        }
    }
    val open = actionButton("Continue to official result", "primary", "external-link") {
        val value = input.value.trim()
        if (selectedCompany.isBlank()) {
            toast("Select the IPO company/issue first.", "warning")
        } else if (!value.matches(Regex("[0-9]{16}"))) {
            toast("BOID must contain exactly 16 digits.", "warning")
        } else {
            // Open synchronously to avoid mobile popup blocking. The BOID is
            // copied locally; it is never posted to NEPSE Pulse.
            try {
                window.open(CDSC_IPO_RESULT_URL, "_blank", "noopener,noreferrer")
            } catch (_: Throwable) {
                window.location.href = CDSC_IPO_RESULT_URL
            }
            try {
                window.navigator.asDynamic().clipboard.writeText(value).then({ _: dynamic ->
                    toast("BOID copied. Paste it into the official CDSC result form.", "success")
                    null
                }, { _: dynamic ->
                    toast("The official portal is open. Copy your BOID from this screen and paste it there.", "info")
                    null
                })
            } catch (_: Throwable) {
                toast("The official portal is open. Copy your BOID from this screen and paste it there.", "info")
            }
        }
    }
    actions.appendChild(copy)
    actions.appendChild(open)
    panel.appendChild(intelligenceField("Company / IPO issue", companySelect))
    panel.appendChild(intelligenceField("BOID", input))
    panel.appendChild(status)
    Http.get("/api/ipo", ttlMs = 300_000.0, timeoutMs = 25_000, onData = { payload ->
        val uniqueIssues = rowsOf(payload?.data).distinctBy { issue ->
            listOf(
                text(pick(issue, "company", "title")) ?: "",
                text(pick(issue, "issueType")) ?: "",
                text(pick(issue, "openDate", "date")) ?: "",
                text(pick(issue, "closeDate")) ?: ""
            ).joinToString("|")
        }
        for (issue in uniqueIssues) {
            val company = text(pick(issue, "company", "title")) ?: continue
            val issueType = text(pick(issue, "issueType")) ?: "IPO"
            val label = company + " · " + issueType
            val option = document.createElement("option")
            option.setAttribute("value", company)
            option.textContent = label
            companySelect.appendChild(option)
        }
        if (uniqueIssues.isEmpty()) {
            val unavailable = document.createElement("option")
            unavailable.setAttribute("value", "")
            unavailable.textContent = "No current/upcoming issues in provider feed"
            companySelect.appendChild(unavailable)
        }
    }, onError = { })

    panel.appendChild(actions)
    body.appendChild(panel)

    val guide = intelligenceCard("How the result check works", "CDSC requires its own security verification before showing an allotment.")
    val steps = el("ol", "ipo-check-steps")
    steps.appendChild(el("li", "", "Choose the IPO issue on the official CDSC result page."))
    steps.appendChild(el("li", "", "Paste your BOID into the official form and complete the displayed verification."))
    steps.appendChild(el("li", "", "Submit the form to see the allotment result published by the issue manager."))
    guide.appendChild(steps)
    guide.appendChild(intelligenceNote("NEPSE Pulse does not scrape, proxy or store IPO allotment results. CDSC restricts third-party result checking; use only its official portal. Never enter your MeroShare password, transaction PIN, bank PIN or OTP here.", "neutral"))
    val official = el("a", "official-source-link", "Open CDSC IPO Result website ↗")
    official.setAttribute("href", CDSC_IPO_RESULT_URL)
    official.setAttribute("target", "_blank")
    official.setAttribute("rel", "noopener noreferrer")
    guide.appendChild(official)
    body.appendChild(guide)
    return root
}

// ---------------------------------------------------------------- Fundamental scanner and fair value

private fun fairValuePanel(f: Fundamentals, targetPe: Double): HTMLElement {
    val panel = card("fair-value-panel")
    val eps = f.ttmEps ?: f.annual?.eps
    val book = f.annual?.bookValue ?: f.latest?.bookValue
    val peValue = if (eps != null && eps > 0 && targetPe > 0) eps * targetPe else null
    val graham = if (eps != null && eps > 0 && book != null && book > 0) sqrt(22.5 * eps * book) else null

    val heading = el("div", "fair-value-heading")
    val copy = el("div")
    copy.appendChild(el("div", "eyebrow", "VALUATION ESTIMATES"))
    copy.appendChild(el("h2", "", f.securityName))
    copy.appendChild(el("p", "muted small", f.symbol + " · " + f.sector))
    heading.appendChild(copy)
    heading.appendChild(el("div", "fair-value-ltp", price(f.ltp)))
    panel.appendChild(heading)

    val grid = el("div", "stat-grid")
    grid.appendChild(statTile("EPS used", if (eps == null) "N/A" else price(eps), if (f.ttmEps != null) "TTM" else if (f.annual?.eps != null) "Latest annual report" else "No annual EPS"))
    grid.appendChild(statTile("Book value", if (book == null) "N/A" else price(book), "Per share"))
    grid.appendChild(statTile("P/E fair value", if (peValue == null) "N/A" else price(peValue), "EPS × " + fixed(targetPe, 1) + "×"))
    grid.appendChild(statTile("Graham number", if (graham == null) "N/A" else price(graham), "√(22.5 × EPS × book)"))
    val gap = when {
        f.ltp == null || peValue == null -> null
        f.ltp <= 0 -> null
        else -> (peValue / f.ltp - 1.0) * 100.0
    }
    grid.appendChild(statTile("P/E value gap", if (gap == null) "N/A" else percent(gap), "Versus current price", if (gap == null) "unknown" else if (gap >= 0) "up" else "down"))
    grid.appendChild(statTile("Reported P/E", if (f.pe == null) "N/A" else fixed(f.pe, 2) + "×", "Latest available report"))
    panel.appendChild(grid)

    val notes = el("div", "fair-value-notes")
    notes.appendChild(el("p", "muted small", "The P/E estimate uses reported TTM EPS, or the latest annual EPS when TTM is unavailable, multiplied by your selected target P/E. Graham number is shown only when positive EPS and book value are available."))
    notes.appendChild(el("p", "muted small", "These are valuation formulas, not guaranteed intrinsic values or buy/sell signals. They do not adjust for sector-specific accounting, growth, debt, cyclicality or future earnings. Missing source data remains N/A."))
    panel.appendChild(notes)
    return panel
}

fun fundamentalScannerScreen(): HTMLElement {
    val root = el("div", "screen")
    val body = el("div", "screen-body")
    root.appendChild(pageHead(
        "RESEARCH & VALUATION",
        "Fundamental scanner",
        "Inspect reported company fundamentals and calculate transparent fair-value estimates from actual NEPSE filings.",
        listOf(actionButton("Stock X-Ray", "secondary", "scan") { go("xray") })
    ))
    root.appendChild(body)

    val controls = intelligenceCard("Find a listed company", "Search one symbol at a time to avoid sending hundreds of expensive financial-report requests.")
    val symbol = field("Symbols separated by commas, e.g. NABIL, NICA, SCB", "text")
    symbol.value = currentSymbol
    symbol.setAttribute("autocapitalize", "characters")
    val targetPe = field("Target P/E", "number", "15")
    targetPe.step = "0.5"
    targetPe.min = "1"
    val search = actionButton("Analyse fundamentals", "primary", "search") {}
    val controlsGrid = el("div", "tool-grid")
    controlsGrid.appendChild(intelligenceField("NEPSE symbol", symbol))
    controlsGrid.appendChild(intelligenceField("Assumed fair P/E multiple", targetPe))
    controls.appendChild(el("p", "muted small", "Scan up to 10 symbols per run. Requests are processed one at a time to avoid overloading the market data service."))
    controls.appendChild(controlsGrid)
    controls.appendChild(search)
    body.appendChild(controls)

    val result = el("div", "intelligence-results")
    result.appendChild(emptyState("Choose a stock", "Enter a NEPSE symbol to load its reported financials and valuation metrics."))
    body.appendChild(result)

    fun analyse() {
        val codes = symbol.value.split(",", " ", "\n", "\t")
            .map { it.trim().uppercase() }
            .filter { it.isNotBlank() }
            .distinct()
        val multiple = num(targetPe.value)
        if (codes.isEmpty() || codes.any { !it.matches(Regex("[A-Z0-9]{2,12}")) }) {
            toast("Enter valid NEPSE symbols, separated by commas.", "warning")
            return
        }
        if (codes.size > 10) {
            toast("Scan up to 10 symbols at a time.", "warning")
            return
        }
        if (multiple == null || multiple <= 0 || multiple > 100) {
            toast("Enter a target P/E between 0 and 100.", "warning")
            return
        }
        result.innerHTML = ""
        result.appendChild(loadingState("Scanning " + codes.size + " stock(s) using reported fundamentals…"))
        fun loadNext(index: Int) {
            if (index >= codes.size) {
                val loading = result.querySelector(".state-panel")
                loading?.remove()
                if (result.children.length == 0) result.appendChild(emptyState("No usable fundamentals", "The connected source returned no financial reports for these symbols."))
                return
            }
            val code = codes[index]
            Http.get("/api/fundamentals/" + encode(code), ttlMs = 300_000.0, timeoutMs = 55_000, onData = { payload ->
                val fundamentals = parseFundamentals(code, payload)
                if (fundamentals.latest == null && fundamentals.annual == null && fundamentals.reports.isEmpty()) {
                    result.appendChild(intelligenceNote(code + ": no verified financial report returned; valuation skipped.", "unknown"))
                } else {
                    result.appendChild(fairValuePanel(fundamentals, multiple))
                    if (codes.size == 1) result.appendChild(fundamentalsView(code, payload))
                }
                loadNext(index + 1)
            }, onError = { message ->
                result.appendChild(intelligenceNote(code + ": fundamentals unavailable — " + message, "down"))
                loadNext(index + 1)
            })
        }
        loadNext(0)
    }
    search.onClick { analyse() }
    symbol.addEventListener("keydown", { event -> if (event.asDynamic().key == "Enter") analyse() })
    targetPe.addEventListener("keydown", { event -> if (event.asDynamic().key == "Enter") analyse() })
    if (symbol.value.isNotBlank()) analyse()
    return root
}

// ---------------------------------------------------------------- Daily market report and PNG export

private data class DailyReportData(
    val date: String,
    val updated: String,
    val index: Double?,
    val change: Double?,
    val pct: Double?,
    val turnover: Double?,
    val volume: Double?,
    val trades: Double?,
    val adv: Int,
    val flat: Int,
    val dec: Int,
    val breadthComplete: Boolean,
    val gainers: List<Pair<String, Double>>,
    val losers: List<Pair<String, Double>>,
    val topVolume: List<Pair<String, Double>>,
    val topTurnover: List<Pair<String, Double>>,
    val topTransactions: List<Pair<String, Double>>,
    val technical: Analysis?,
    val positiveSectors: Int,
    val negativeSectors: Int
) {
    val total: Int get() = adv + flat + dec
    val mood: Double? get() = if (total > 0) (adv + flat * 0.5) / total * 100.0 else null
    val moodLabel: String get() = when {
        mood == null -> "DATA UNAVAILABLE"
        mood!! >= 65.0 -> "BULLISH"
        mood!! < 35.0 -> "BEARISH"
        else -> "NEUTRAL"
    }
}

private fun reportDeepNumber(value: dynamic, keys: List<String>, depth: Int = 0): Double? {
    if (depth > 5 || value == null || value == undefined) return null
    val direct = num(pick(value, *keys.toTypedArray()))
    if (direct != null) return direct
    val label = (text(pick(value, "key", "name", "label", "title", "metric")) ?: "")
        .lowercase().replace(Regex("[^a-z0-9]"), "")
    if (label in keys.map { it.lowercase().replace(Regex("[^a-z0-9]"), "") }) {
        val labelled = num(pick(value, "value", "count", "total", "amount", "metricValue"))
        if (labelled != null) return labelled
    }
    for (row in rowsOf(value)) {
        val found = reportDeepNumber(row, keys, depth + 1)
        if (found != null) return found
    }
    for (key in listOf("data", "content", "summary", "result", "items", "records", "statistics")) {
        val child = pick(value, key)
        if (child != null && child != value) {
            val found = reportDeepNumber(child, keys, depth + 1)
            if (found != null) return found
        }
    }
    return null
}

private fun reportOrFallback(primary: dynamic, fallback: dynamic): dynamic =
    if (primary == null || primary == undefined) fallback else primary

private fun reportMoverRows(value: dynamic): List<Pair<String, Double>> =
    rowsOf(value).mapNotNull { row ->
        val symbol = text(pick(row, "symbol", "stockSymbol", "ticker", "securitySymbol", "scrip")) ?: return@mapNotNull null
        val pct = num(pick(row, "perChange", "percentageChange", "changePercent", "pChange", "percentChange", "changePercentage", "percentage_change")) ?: return@mapNotNull null
        Pair(symbol, pct)
    }.distinctBy { it.first }.take(5)

private fun reportActivityRows(value: dynamic, kind: String): List<Pair<String, Double>> =
    rowsOf(value).mapNotNull { row ->
        val symbol = text(pick(row, "symbol", "stockSymbol", "ticker", "securitySymbol", "scrip")) ?: return@mapNotNull null
        val metric = when (kind) {
            "turnover" -> num(pick(row, "turnover", "totalTurnover", "totalTradeValue", "totalTradedValue", "turnoverValue", "totalTurnoverValue", "amount", "totalAmount", "contractAmount"))
            "volume" -> num(pick(row, "volume", "totalVolume", "totalTradeQuantity", "quantity", "sharesTraded", "tradedShares", "totalTradedQuantity"))
            else -> num(pick(row, "transactions", "totalTransactions", "totalTrades", "totalTradeCount", "transactionCount", "noOfTransactions", "tradeCount", "numberOfTransactions"))
        } ?: return@mapNotNull null
        symbol to metric
    }.distinctBy { it.first }.take(10)

private fun reportData(payload: dynamic, indexBars: List<Bar> = emptyList()): DailyReportData {
    val summary = pick(payload, "summary", "marketSummary")
    val indexNode = pick(payload, "nepse", "index", "nepseIndex")
    val breadth = pick(payload, "breadth", "marketBreadth")
    val rawAdv = reportDeepNumber(breadth, listOf("advancing", "advancers", "advance"))
    val rawFlat = reportDeepNumber(breadth, listOf("unchanged", "unchangedScrips", "flat", "neutral"))
    val rawDec = reportDeepNumber(breadth, listOf("declining", "decliners", "decline"))
    val breadthTotal = (rawAdv ?: 0.0) + (rawFlat ?: 0.0) + (rawDec ?: 0.0)
    val breadthUniverse = reportDeepNumber(payload, listOf("breadthUniverse", "listedSymbols", "totalListed"))
    val breadthComplete = (pick(payload, "breadthComplete") == true || pick(breadth, "complete") == true) &&
        rawAdv != null && rawFlat != null && rawDec != null &&
        rawAdv >= 0.0 && rawFlat >= 0.0 && rawDec >= 0.0 &&
        breadthTotal > 0.0 && (breadthUniverse == null || breadthTotal <= breadthUniverse)
    val adv = if (breadthComplete) rawAdv!!.toInt() else 0
    val flat = if (breadthComplete) rawFlat!!.toInt() else 0
    val dec = if (breadthComplete) rawDec!!.toInt() else 0
    val sectorRows = rowsOf(pick(payload, "sectors", "sectorIndices"))
    var positiveSectors = 0
    var negativeSectors = 0
    for (sector in sectorRows) {
        val pct = num(pick(sector, "changePercent", "perChange", "percentageChange", "change"))
        if (pct != null && pct > 0) positiveSectors++
        if (pct != null && pct < 0) negativeSectors++
    }
    val movers = pick(payload, "movers")
    val updated = text(pick(payload, "updatedAt", "lastUpdated", "generatedTime")) ?: ""
    val latestIndexBar = indexBars.lastOrNull()
    val previousIndexBar = if (indexBars.size >= 2) indexBars[indexBars.size - 2] else null
    val indexValue = reportDeepNumber(indexNode, listOf("currentValue", "indexValue", "value", "close", "index", "lastValue", "currentIndex"))
        ?: latestIndexBar?.close
    val pointChange = reportDeepNumber(indexNode, listOf("pointChange", "change", "difference", "changePoints"))
        ?: if (latestIndexBar != null && previousIndexBar != null) latestIndexBar.close - previousIndexBar.close else null
    val pctChange = reportDeepNumber(indexNode, listOf("perChange", "percentageChange", "changePercent", "percentChange", "percentage"))
        ?: if (latestIndexBar != null && previousIndexBar != null && previousIndexBar.close > 0.0)
            (latestIndexBar.close - previousIndexBar.close) / previousIndexBar.close * 100.0 else null
    val date = text(pick(payload, "tradingDate", "businessDate", "date"))
        ?: text(pick(indexNode, "businessDate", "tradingDate", "date", "generatedTime"))
        ?: latestIndexBar?.let { barIsoDate(it.time) }
        ?: shortDate(updated)
    val activity = pick(payload, "activity", "leaders")
    return DailyReportData(
        date = date,
        updated = updated,
        index = indexValue,
        change = pointChange,
        pct = pctChange,
        turnover = reportDeepNumber(summary, listOf("totalTurnover", "turnover", "totalAmount", "amount", "totalTradeValue"))
            ?: reportDeepNumber(payload, listOf("turnover", "totalTurnover")),
        volume = reportDeepNumber(summary, listOf("totalVolume", "volume", "totalTradedShares", "totalTradeQuantity"))
            ?: reportDeepNumber(payload, listOf("volume", "totalVolume")),
        trades = reportDeepNumber(summary, listOf("totalTrades", "trades", "totalTransactions", "transactionCount"))
            ?: reportDeepNumber(payload, listOf("totalTrades", "transactions")),
        adv = adv,
        flat = flat,
        dec = dec,
        breadthComplete = breadthComplete && adv + flat + dec > 0,
        gainers = reportMoverRows(reportOrFallback(pick(movers, "gainers", "topGainers"), pick(payload, "gainers", "topGainers"))),
        losers = reportMoverRows(reportOrFallback(pick(movers, "losers", "topLosers"), pick(payload, "losers", "topLosers"))),
        topVolume = reportActivityRows(reportOrFallback(pick(activity, "volume", "topVolume"), pick(payload, "topTraded", "topVolume")), "volume"),
        topTurnover = reportActivityRows(reportOrFallback(pick(activity, "turnover", "topTurnover"), pick(payload, "topTurnover")), "turnover"),
        topTransactions = reportActivityRows(reportOrFallback(pick(activity, "transactions", "topTransactions"), pick(payload, "topTransactions")), "transactions"),
        technical = if (indexBars.size >= 15) analyzeBars(indexBars) else null,
        positiveSectors = positiveSectors,
        negativeSectors = negativeSectors
    )
}

// Android System WebView versions differ: CanvasRenderingContext2D.roundRect
// is not available in some embedded Chromium builds. Keep the report renderer
// compatible by drawing the same rounded path with quadratic curves as fallback.
private fun reportRoundRect(ctx: dynamic, x: Double, y: Double, width: Double, height: Double, radius: Double) {
    val nativeRoundRect = ctx.roundRect
    if (nativeRoundRect != null && nativeRoundRect != undefined) {
        ctx.roundRect(x, y, width, height, radius)
        return
    }
    val r = radius.coerceAtMost(kotlin.math.min(width, height) / 2.0)
    ctx.beginPath()
    ctx.moveTo(x + r, y)
    ctx.lineTo(x + width - r, y)
    ctx.quadraticCurveTo(x + width, y, x + width, y + r)
    ctx.lineTo(x + width, y + height - r)
    ctx.quadraticCurveTo(x + width, y + height, x + width - r, y + height)
    ctx.lineTo(x + r, y + height)
    ctx.quadraticCurveTo(x, y + height, x, y + height - r)
    ctx.lineTo(x, y + r)
    ctx.quadraticCurveTo(x, y, x + r, y)
    ctx.closePath()
}

private fun drawDailyReport(data: DailyReportData, logo: dynamic = null): String? {
    return try {
        val canvas = document.createElement("canvas").asDynamic()
        canvas.width = 1080
        canvas.height = 2300
        val ctx = canvas.getContext("2d")
        ctx.fillStyle = "#07111f"
        ctx.fillRect(0, 0, 1080, 2300)
        val bg = ctx.createLinearGradient(0, 0, 1080, 2300)
        bg.addColorStop(0, "#10243a")
        bg.addColorStop(1, "#07111f")
        ctx.fillStyle = bg
        ctx.fillRect(0, 0, 1080, 2300)

        ctx.fillStyle = "#35d6b2"
        ctx.fillRect(64, 64, 9, 68)
        if (logo != null) {
            try { ctx.drawImage(logo, 88, 54, 76, 76) } catch (_: Throwable) { }
        }
        ctx.fillStyle = "#f2f7ff"
        ctx.font = "bold 34px Arial"
        ctx.fillText("NEPSE PULSE", 184, 94)
        ctx.fillStyle = "#8da4bd"
        ctx.font = "20px Arial"
        ctx.fillText("DAILY MARKET REPORT  ·  " + data.date, 96, 128)

        ctx.fillStyle = "#14283e"
        ctx.beginPath()
        reportRoundRect(ctx, 64.0, 180.0, 952.0, 270.0, 28.0)
        ctx.fill()
        ctx.fillStyle = "#9bb0c7"
        ctx.font = "bold 20px Arial"
        ctx.fillText("NEPSE INDEX", 100, 232)
        ctx.fillStyle = "#ffffff"
        ctx.font = "bold 64px Arial"
        ctx.fillText(data.index?.let { price(it) } ?: "N/A", 100, 315)
        val tone = if ((data.pct ?: 0.0) >= 0) "#2ed49d" else "#ff647b"
        ctx.fillStyle = tone
        ctx.font = "bold 30px Arial"
        val moveText = if (data.change != null && data.pct != null) changePoints(data.change) + "  (" + percent(data.pct) + ")" else "Change unavailable"
        ctx.fillText(moveText, 100, 372)
        ctx.fillStyle = if (data.moodLabel == "BULLISH") "#2ed49d" else if (data.moodLabel == "BEARISH") "#ff647b" else "#f5bd57"
        ctx.font = "bold 28px Arial"
        ctx.fillText(data.moodLabel, 730, 252)
        ctx.fillStyle = "#a8bad0"
        ctx.font = "20px Arial"
        ctx.fillText(if (data.mood == null) "Breadth not available" else "Market mood " + fixed(data.mood!!, 1) + " / 100", 730, 292)

        ctx.fillStyle = "#14283e"
        ctx.beginPath()
        reportRoundRect(ctx, 64.0, 485.0, 952.0, 250.0, 24.0)
        ctx.fill()
        ctx.fillStyle = "#f2f7ff"
        ctx.font = "bold 25px Arial"
        ctx.fillText("MARKET BREADTH", 100, 535)
        val totalWidth = 860.0
        val total = data.total.coerceAtLeast(1).toDouble()
        val y = 570.0
        val wUp = totalWidth * data.adv / total
        val wFlat = totalWidth * data.flat / total
        val wDown = totalWidth * data.dec / total
        ctx.fillStyle = "#2ed49d"; ctx.fillRect(100, y, wUp, 28)
        ctx.fillStyle = "#69a9f5"; ctx.fillRect(100 + wUp, y, wFlat, 28)
        ctx.fillStyle = "#ff647b"; ctx.fillRect(100 + wUp + wFlat, y, wDown, 28)
        ctx.font = "bold 23px Arial"
        if (data.breadthComplete) {
            ctx.fillStyle = "#2ed49d"; ctx.fillText("ADVANCING  " + data.adv, 100, 645)
            ctx.fillStyle = "#69a9f5"; ctx.fillText("UNCHANGED  " + data.flat, 390, 645)
            ctx.fillStyle = "#ff647b"; ctx.fillText("DECLINING  " + data.dec, 690, 645)
        } else {
            ctx.fillStyle = "#a8bad0"
            ctx.fillText("FULL-MARKET BREADTH UNAVAILABLE — INCOMPLETE QUOTE COVERAGE", 100, 645)
        }

        ctx.fillStyle = "#14283e"
        ctx.beginPath()
        reportRoundRect(ctx, 64.0, 770.0, 455.0, 355.0, 24.0)
        ctx.fill()
        ctx.beginPath()
        reportRoundRect(ctx, 561.0, 770.0, 455.0, 355.0, 24.0)
        ctx.fill()
        ctx.font = "bold 25px Arial"
        ctx.fillStyle = "#2ed49d"; ctx.fillText("TOP GAINERS", 96, 820)
        ctx.fillStyle = "#ff647b"; ctx.fillText("TOP LOSERS", 593, 820)
        ctx.font = "bold 22px Arial"
        for (i in 0 until 5) {
            val gain = data.gainers.getOrNull(i)
            val loss = data.losers.getOrNull(i)
            ctx.fillStyle = "#edf4fc"
            if (gain != null) ctx.fillText(gain.first.take(14), 96, 875 + i * 48)
            if (loss != null) ctx.fillText(loss.first.take(14), 593, 875 + i * 48)
            ctx.fillStyle = "#2ed49d"
            if (gain != null) ctx.fillText(percent(gain.second), 330, 875 + i * 48)
            ctx.fillStyle = "#ff647b"
            if (loss != null) ctx.fillText(percent(loss.second), 825, 875 + i * 48)
        }

        ctx.fillStyle = "#14283e"
        ctx.beginPath()
        ctx.roundRect(64, 1160, 952, 100, 22)
        ctx.fill()
        ctx.fillStyle = "#f2f7ff"
        ctx.font = "bold 22px Arial"
        ctx.fillText("TURNOVER  " + (data.turnover?.let { rupees(it) } ?: "N/A"), 96, 1202)
        ctx.fillText("VOLUME  " + (data.volume?.let { compact(it) } ?: "N/A"), 430, 1202)
        ctx.fillText("TRANSACTIONS  " + (data.trades?.let { integer(it) } ?: "N/A"), 730, 1202)

        val activityPanels = listOf(
            Triple("TOP VOLUME", data.topVolume, "volume"),
            Triple("TOP TURNOVER", data.topTurnover, "turnover"),
            Triple("TOP TRANSACTIONS", data.topTransactions, "transactions")
        )
        for (i in activityPanels.indices) {
            val x = 64 + i * 322
            val (heading, rows, kind) = activityPanels[i]
            ctx.fillStyle = "#14283e"
            ctx.beginPath(); reportRoundRect(ctx, x.toDouble(), 1280.0, 300.0, 500.0, 20.0); ctx.fill()
            ctx.fillStyle = "#f2f7ff"; ctx.font = "bold 20px Arial"
            ctx.fillText(heading, x + 20, 1320)
            ctx.font = "bold 18px Arial"
            for (j in 0 until 10) {
                val item = rows.getOrNull(j)
                val yRow = 1355 + j * 39
                ctx.fillStyle = "#edf4fc"
                ctx.fillText(item?.first?.take(13) ?: "—", x + 20, yRow)
                ctx.fillStyle = "#9bb0c7"
                val metric = if (item == null) "N/A" else when (kind) {
                    "turnover" -> compact(item.second)
                    "volume" -> compact(item.second)
                    else -> integer(item.second)
                }
                ctx.fillText(metric, x + 175, yRow)
            }
        }

        ctx.fillStyle = "#14283e"
        ctx.beginPath(); reportRoundRect(ctx, 64.0, 1820.0, 952.0, 250.0, 22.0); ctx.fill()
        ctx.fillStyle = "#f2f7ff"; ctx.font = "bold 24px Arial"
        ctx.fillText("NEPSE TECHNICAL SNAPSHOT", 96, 1865)
        val tech = data.technical
        ctx.font = "bold 20px Arial"; ctx.fillStyle = "#9bb0c7"
        if (tech == null) {
            ctx.fillText("Insufficient verified daily index history for technical indicators", 96, 1930)
        } else {
            ctx.fillText("TREND  " + tech.trend, 96, 1930)
            ctx.fillText("RSI(14)  " + (tech.rsi?.let { fixed(it, 1) } ?: "N/A"), 430, 1930)
            ctx.fillText("SMA20  " + (tech.sma20?.let { price(it) } ?: "N/A"), 730, 1930)
            ctx.fillText("SMA50  " + (tech.sma50?.let { price(it) } ?: "N/A"), 96, 1990)
            ctx.fillText("SUPPORT  " + (tech.support?.let { price(it) } ?: "N/A"), 430, 1990)
            ctx.fillText("RESISTANCE  " + (tech.resistance?.let { price(it) } ?: "N/A"), 730, 1990)
        }
        ctx.fillStyle = "#8da4bd"; ctx.font = "16px Arial"
        ctx.fillText("Source: NEPSE Pulse verified market/history feeds · Technical indicators are descriptive, not advice", 96, 2160)
        canvas.toDataURL("image/png") as String
    } catch (error: dynamic) {
        logError("daily report PNG", error)
        null
    }
}

fun dailyMarketReportScreen(): HTMLElement {
    val root = el("div", "screen")
    val body = el("div", "screen-body")
    root.appendChild(pageHead(
        "MARKET INTELLIGENCE",
        "Daily market report",
        "Market-close intelligence with NEPSE technical indicators, breadth, top gainers/losers, volume, turnover and transaction leaders.",
        listOf(actionButton("Market overview", "secondary", "market") { go("market") })
    ))
    root.appendChild(body)

    val previewCard = intelligenceCard("Today's market snapshot", "Generated from the latest available market-feed response.")
    val state = el("div", "report-state")
    state.appendChild(loadingState("Building today's market report…"))
    previewCard.appendChild(state)
    // Load the exact packaged brand asset and stamp it into the exported PNG.
    val reportLogo = document.createElement("img").asDynamic()
    reportLogo.crossOrigin = "anonymous"
    reportLogo.src = window.location.href.substringBefore("#").trimEnd('/') + "/nepse-pulse-exact-icon.png"
    val image = el("img", "daily-report-image")
    image.setAttribute("alt", "Generated NEPSE Pulse daily market report")
    image.style.display = "none"
    previewCard.appendChild(image)
    val actions = el("div", "toolbar")
    val download = actionButton("Download PNG", "primary", "download") {}
    download.asDynamic().disabled = true
    actions.appendChild(download)
    var reportFallbackMessage: String? = null
    fun renderReportImage(data: DailyReportData, includeLogo: Boolean) {
        val png = drawDailyReport(data, if (includeLogo) reportLogo else null)
        state.innerHTML = ""
        if (png == null) {
            state.appendChild(intelligenceNote("The report image could not be generated on this device.", "down"))
        } else {
            image.asDynamic().src = png
            image.style.display = "block"
            download.asDynamic().disabled = false
            download.onClick {
                val anchor = document.createElement("a").asDynamic()
                anchor.href = png
                anchor.download = "nepse-pulse-daily-report.png"
                anchor.click()
            }
            state.appendChild(intelligenceNote("PNG ready · " + data.date + " · " + data.moodLabel, "neutral"))
        }
        if (!reportFallbackMessage.isNullOrBlank()) {
            state.appendChild(intelligenceNote(reportFallbackMessage!!, "neutral"))
        }
    }

    fun renderReportData(data: DailyReportData, fallbackMessage: String? = null) {
        reportFallbackMessage = fallbackMessage
        if (reportLogo.complete == true && reportLogo.naturalWidth > 0) {
            renderReportImage(data, true)
        } else {
            reportLogo.onload = { renderReportImage(data, true); null }
            reportLogo.onerror = { renderReportImage(data, false); null }
        }
    }

    fun renderReportPayload(payload: dynamic, fallbackMessage: String? = null) {
        // Technical indicators are calculated from the same NEPSE index history
        // endpoint used by charts; if history is unavailable, market report still renders.
        Http.get("/api/history?index=58", ttlMs = 300_000.0, timeoutMs = 35_000, onData = { history ->
            renderReportData(reportData(payload, parseBars(history)), fallbackMessage)
        }, onError = {
            renderReportData(reportData(payload), fallbackMessage)
        })
    }

    fun loadReportFeed(force: Boolean) {
        Http.get("/api/command-center", ttlMs = if (force) 0.0 else 30_000.0, force = force, timeoutMs = 60_000, onData = { payload ->
            renderReportPayload(payload)
        }, onError = { commandCenterError ->
            // The main market feed is also a verified source and powers the
            // Home/Market screens. Use it as a graceful fallback so a failure
            // isolated to the aggregate Command Center endpoint does not hide
            // an otherwise available daily market report.
            Http.get("/api/market", ttlMs = 0.0, force = true, timeoutMs = 45_000, onData = { marketPayload ->
                renderReportPayload(
                    marketPayload,
                    "Using the live market feed because the full report feed is temporarily unavailable. Sector and broker extras may be omitted."
                )
            }, onError = { marketError ->
                state.innerHTML = ""
                state.appendChild(intelligenceNote(
                    "Market report unavailable. Command Center: " + commandCenterError + " · Market feed: " + marketError,
                    "down"
                ))
            })
        })
    }

    val refresh = actionButton("Refresh report", "secondary", "refresh") {
        loadReportFeed(true)
    }
    actions.appendChild(refresh)
    previewCard.appendChild(actions)
    body.appendChild(previewCard)

    val note = intelligenceCard("Market mood calculation", "A breadth-based indicator, not a forecast.")
    note.appendChild(el("p", "muted small", "Mood score = (advancing + half of unchanged) ÷ all classified traded stocks × 100. Scores of 65–100 are labelled bullish, 35–64 neutral and below 35 bearish. The index can rise even when most stocks decline, so both index movement and breadth are shown."))
    note.appendChild(el("p", "muted small", "Advancing/unchanged/declining and the mood score are shown only when the backend confirms a complete market-breadth triplet. Partial live quote coverage is labelled unavailable instead of being presented as the whole market. The report refreshes from the latest market feed when opened or when you tap Refresh."))
    body.appendChild(note)

    loadReportFeed(false)
    return root
}
