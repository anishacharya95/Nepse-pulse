import kotlinx.browser.document
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLElement

data class ChartRange(val key: String, val label: String, val resolution: String, val countback: Int)
val CHART_RANGES = listOf(
    ChartRange("1D", "1D", "5", 400), ChartRange("5D", "5D", "15", 600),
    ChartRange("1M", "1M", "D", 30), ChartRange("3M", "3M", "D", 90),
    ChartRange("6M", "6M", "D", 180), ChartRange("YTD", "YTD", "D", 320),
    ChartRange("1Y", "1Y", "D", 365), ChartRange("5Y", "5Y", "W", 300),
    ChartRange("MAX", "MAX", "M", 360)
)
val CHART_INDICATORS = listOf("EMA20", "EMA50", "SMA200", "BB", "VWAP", "SR", "RSI", "MACD")
var sectorChartSeed: String = ""
private val dateFromMs: dynamic = js("(function(t){return new Date(t)})")
fun barIsoDate(ms: Double): String {
    val date = dateFromMs(ms)
    val year = date.getFullYear().toString().toInt()
    val month = date.getMonth().toString().toInt() + 1
    val day = date.getDate().toString().toInt()
    return year.toString() + "-" + month.toString().padStart(2, '0') + "-" + day.toString().padStart(2, '0')
}
fun startOfYearMs(): Double = js("(function(){var d=new Date();return new Date(d.getFullYear(),0,1).getTime()})()") as Double
fun todayIso(): String {
    val d = js("new Date()")
    val year = d.getFullYear().toString().toInt()
    val month = d.getMonth().toString().toInt() + 1
    val day = d.getDate().toString().toInt()
    return year.toString() + "-" + month.toString().padStart(2, '0') + "-" + day.toString().padStart(2, '0')
}
fun fetchBars(symbol: String, resolution: String, countback: Int, done: (List<Bar>, String?) -> Unit) {
    val clean = symbol.trim().uppercase()
    if (clean.isEmpty()) { done(emptyList(), "Enter a NEPSE symbol first."); return }
    val isIndex = clean.startsWith("INDEX:")
    val path = if (isIndex) "/api/history?index=" + encode(clean.removePrefix("INDEX:"))
        else "/api/tv/history?symbol=" + encode(clean) + "&resolution=" + encode(resolution) + "&countback=" + countback
    Http.get(path, ttlMs = 60_000.0, timeoutMs = 45_000, onData = { payload ->
        val bars = parseBars(payload)
        val status = text(pick(payload, "s"))
        if (bars.isEmpty()) done(emptyList(), if (status == "no_data")
            "The history service returns no candles for $clean at interval $resolution. Intraday intervals (1m–1h) are frequently unavailable; no data has been invented."
            else "No price history was returned for $clean.")
        else done(bars, null)
    }, onError = { done(emptyList(), it) })
}
private data class SectorChartPoint(val time: Double, val value: Double, val dateKey: String)
private fun sectorPoints(payload: dynamic): List<SectorChartPoint> {
    val out = ArrayList<SectorChartPoint>()
    for (row in rowsOf(payload?.data)) {
        val stamp = text(pick(row, "time", "date", "timestamp")) ?: continue
        val time = js("Date.parse")(stamp) as Double
        val value = num(pick(row, "value", "indexValue", "close")) ?: continue
        if (time.isFinite() && value > 0.0) out.add(SectorChartPoint(time, value, stamp.take(10)))
    }
    return out.distinctBy { it.dateKey }.sortedBy { it.time }
}
private fun sectorRangePoints(points: List<SectorChartPoint>, range: String): List<SectorChartPoint> {
    if (points.isEmpty() || range == "ALL") return points
    // Sector and NEPSE historical feeds are daily observations. 1D therefore
    // means the latest completed session, shown against its previous close;
    // it does not pretend to be a minute-by-minute intraday feed.
    if (range == "1D") return points.takeLast(2)
    val days = when (range) { "1W" -> 7; "1M" -> 31; "3M" -> 93; "6M" -> 186; "1Y" -> 366; "5Y" -> 1826; else -> 3660 }
    val filtered = points.filter { it.time >= nowMs() - days * 86_400_000.0 }
    return if (filtered.size >= 2) filtered else points.takeLast(if (range == "1W") 5 else 2)
}
private fun indexForecastCard(bars: List<Bar>, label: String): HTMLElement {
    val panel = card("intelligence-card")
    panel.appendChild(cardHead("Historical index outlook", label + " · completed daily candles only"))
    if (bars.size < 80) {
        panel.appendChild(emptyState("Not enough index history for a forecast",
            "At least 80 verified daily candles are required. No future prices are invented."))
        return panel
    }
    val latest = bars.last().close
    val grid = el("div", "stat-grid")
    for (horizon in listOf(1, 5, 20)) {
        val odds = historicalAnalogueOdds(bars, horizon, 40)
        val probability = odds.bullishProbability
        val median = odds.medianReturn?.let { latest * (1.0 + it) }
        val lower = odds.q10?.let { latest * (1.0 + it) }
        val upper = odds.q90?.let { latest * (1.0 + it) }
        val tile = el("div", "tool-card")
        tile.appendChild(cardHead(horizon.toString() + "-session outlook", odds.samples.toString() + " historical analogues"))
        if (probability == null) {
            tile.appendChild(el("p", "muted small", "Insufficient comparable history to estimate a reliable frequency."))
        } else {
            tile.appendChild(statTile("HISTORICAL UP FREQUENCY", percent(probability * 100.0), "Observed analogue outcomes"))
            tile.appendChild(statTile("MEDIAN INDEX LEVEL", price(median), "Historical median return applied to latest close"))
            tile.appendChild(el("p", "muted small", "Historical 10–90% range: " + price(lower) + " to " + price(upper)))
        }
        grid.appendChild(tile)
    }
    panel.appendChild(grid)
    panel.appendChild(el("p", "muted tiny",
        "This is a historical analogue study, not a guaranteed prediction or investment recommendation. It uses only completed index candles."))
    return panel
}

fun openSectorChart(name: String) { sectorChartSeed = name; currentSymbol = ""; go("charts") }

fun advancedChartScreen(): HTMLElement {
    val root = el("div", "screen")
    val body = el("div", "screen-body")
    root.appendChild(pageHead("VISUAL ANALYSIS", "Advanced charts",
        "Explore verified stock candles or historical NEPSE sector-index performance.",
        listOf(actionButton("Chart replay", "secondary", "clock") { go("replay") })))
    root.appendChild(body)
    var mode = if (sectorChartSeed.isNotBlank()) "sectors" else "stocks"
    var symbol = currentSymbol.ifBlank { "NABIL" }
    var rangeKey = "1Y"; var intervalKey = ""; var sectorRange = "1Y"
    var sectors: List<dynamic> = emptyList()
    var selectedSector = sectorChartSeed
    val comparedSectors = linkedSetOf<String>()
    val indicatorSet = linkedSetOf("EMA20", "EMA50", "SR")
    val statusLine = el("p", "muted small", "Loading price history…")
    val chartHost = el("div", "kchart-host")
    var stockChart = NpKChart(chartHost, 420, intraday = false)
    val chartCard = card("chart-card")
    val chartHead = el("div", "chart-head")
    val chartTitle = el("div", "chart-title", "NABIL")
    val chartMeta = el("div", "chart-meta", "1Y · D")
    chartHead.add(chartTitle, chartMeta)
    chartCard.appendChild(chartHead); chartCard.appendChild(chartHost); chartCard.appendChild(statusLine)
    val modeHost = el("div", "chart-ranges")
    val rangeHost = el("div", "chart-ranges")
    val indicatorHost = el("div", "chart-toggles")
    val candleStyleHost = el("div", "chart-ranges")
    val forecastHost = el("div")
    var candleStyle = "STANDARD"
    val chartControls = card("toolbar-card")
    var loadStock: () -> Unit = {}
    var loadSector: () -> Unit = {}
    fun activeResolution(): String = if (intervalKey.isNotBlank()) intervalKey else CHART_RANGES.firstOrNull { it.key == rangeKey }?.resolution ?: "D"
    fun activeCountback(): Int = if (intervalKey.isNotBlank()) when (intervalKey) {
        "1m", "5m", "15m", "30m", "1h" -> 600; "D" -> 400; "W" -> 320; else -> 300
    } else CHART_RANGES.firstOrNull { it.key == rangeKey }?.countback ?: 365
    fun paintStockRanges() {
        rangeHost.innerHTML = ""
        for (option in CHART_RANGES) rangeHost.appendChild(chipButton(option.label, option.key == rangeKey) {
            rangeKey = option.key; intervalKey = ""; paintStockRanges(); loadStock()
        })
    }
    fun paintCandleStyle() {
        candleStyleHost.innerHTML = ""
        candleStyleHost.appendChild(el("span", "muted small", "Candle type"))
        candleStyleHost.appendChild(chipButton("Standard", candleStyle == "STANDARD") {
            candleStyle = "STANDARD"; stockChart.setCandleStyle(candleStyle); paintCandleStyle()
        })
        candleStyleHost.appendChild(chipButton("Heikin-Ashi", candleStyle == "HEIKIN_ASHI") {
            candleStyle = "HEIKIN_ASHI"; stockChart.setCandleStyle(candleStyle); paintCandleStyle()
        })
    }
    fun paintIndicators() {
        indicatorHost.innerHTML = ""
        for (name in CHART_INDICATORS) indicatorHost.appendChild(chipButton(name, name in indicatorSet) {
            if (name in indicatorSet) indicatorSet.remove(name) else indicatorSet.add(name)
            stockChart.setIndicators(indicatorSet); paintIndicators()
        })
    }
    val stockInput = field("NEPSE symbol, e.g. NABIL", "search", symbol)
    stockInput.addEventListener("keydown", { event -> if (eventKey(event) == "Enter") {
        symbol = stockInput.value.trim().uppercase(); loadStock()
    } })
    val intervalSelect = selectField(listOf("" to "Auto (per range)") + listOf(
        "1m" to "1 minute", "5m" to "5 minutes", "15m" to "15 minutes",
        "30m" to "30 minutes", "1h" to "1 hour", "D" to "Daily", "W" to "Weekly", "M" to "Monthly"
    ), intervalKey, { value -> intervalKey = value; loadStock() })

    fun paintMode() {
        modeHost.innerHTML = ""
        modeHost.appendChild(chipButton("Stock charts", mode == "stocks") {
            mode = "stocks"; sectorChartSeed = ""; paintMode(); loadStock()
        })
        modeHost.appendChild(chipButton("Sector charts", mode == "sectors") {
            mode = "sectors"; paintMode(); loadSector()
        })
        chartControls.innerHTML = ""
        if (mode == "stocks") {
            val row = el("div", "toolbar")
            row.appendChild(stockInput)
            row.appendChild(actionButton("Load", "primary", "chart") { symbol = stockInput.value.trim().uppercase().ifBlank { symbol }; loadStock() })
            row.appendChild(intervalSelect)
            row.appendChild(iconButton("refresh", "Reload candles") { loadStock() })
            chartControls.appendChild(row); chartControls.appendChild(rangeHost); chartControls.appendChild(candleStyleHost); chartControls.appendChild(indicatorHost)
            val zoom = el("div", "chart-controls-row")
            zoom.appendChild(actionButton("Zoom in", "ghost", "plus") { stockChart.zoom(1.35) })
            zoom.appendChild(actionButton("Zoom out", "ghost", null) { stockChart.zoom(0.74) })
            zoom.appendChild(actionButton("Reset view", "ghost", "refresh") { stockChart.resetView() })
            zoom.appendChild(actionButton("Replay this symbol", "ghost", "clock") { replaySymbolSeed = symbol; go("replay") })
            chartControls.appendChild(zoom)
        } else {
            val options = (listOf("NEPSE Index" to "NEPSE Index", "Sensitive Index" to "Sensitive Index") + sectors.mapNotNull { row ->
                val name = text(pick(row, "sector", "name")) ?: return@mapNotNull null
                name to name
            }).distinct().sortedBy { if (it.first == "NEPSE Index") "" else if (it.first == "Sensitive Index") " " else it.second }
            val row = el("div", "toolbar")
            if (options.isNotEmpty()) row.appendChild(selectField(options, selectedSector) { value ->
                selectedSector = value; comparedSectors.clear(); loadSector()
            })
            row.appendChild(actionButton("Refresh", "secondary", "refresh") { loadSector() })
            val replayId = when (selectedSector) { "NEPSE Index" -> 58; "Sensitive Index" -> 57; else -> num(pick(sectors.firstOrNull { text(pick(it, "sector", "name")) == selectedSector }, "indexId"))?.toInt() ?: 58 }
            row.appendChild(actionButton("Replay index", "ghost", "clock") { replaySymbolSeed = "INDEX:" + replayId; go("replay") })
            chartControls.appendChild(row)
            chartControls.appendChild(actionButton("View sector constituents", "secondary", "list") { if (selectedSector.isNotBlank()) openSectorConstituents(selectedSector) })
            val periods = el("div", "chart-ranges")
            for ((key, label) in listOf("1D" to "1D", "1W" to "1W", "1M" to "1M", "3M" to "3M", "6M" to "6M", "1Y" to "1Y", "5Y" to "5Y", "ALL" to "All")) {
                periods.appendChild(chipButton(label, sectorRange == key) { sectorRange = key; paintMode(); loadSector() })
            }
            chartControls.appendChild(periods)
            chartControls.appendChild(el("p", "muted small", "Compare NEPSE Index with any sector index, or compare multiple sectors · select two or more to rebase each series to 100"))
            val compare = el("div", "chart-toggles")
            for (item in sectors) {
                val name = text(pick(item, "sector", "name")) ?: continue
                compare.appendChild(chipButton(name, name in comparedSectors) {
                    if (name in comparedSectors) comparedSectors.remove(name) else comparedSectors.add(name)
                    paintMode(); loadSector()
                })
            }
            chartControls.appendChild(compare)
            chartControls.appendChild(el("p", "muted small", "Index and sector charts use daily OHLC candles where the historical archive supplies open, high, low and close. Intraday sector candles are not available, so no intraday series is fabricated."))
        }
    }

    loadStock = {
        val clean = symbol.trim().uppercase().ifBlank { "NABIL" }; symbol = clean
        stockChart.destroy()
        chartHost.innerHTML = ""
        stockChart = NpKChart(chartHost, 420, intraday = false)
        stockChart.symbol = clean; stockChart.rangeLabel = rangeKey; stockChart.intervalLabel = activeResolution()
        stockChart.setIndicators(indicatorSet)
        chartTitle.textContent = clean; chartMeta.textContent = rangeKey + " · " + activeResolution()
        statusLine.textContent = "Loading " + clean + " candles…"
        fetchBars(clean, activeResolution(), activeCountback()) { bars, error ->
            if (mode != "stocks") return@fetchBars
            if (bars.isEmpty()) { stockChart.setData(emptyList()); statusLine.textContent = error ?: "No candles returned."; return@fetchBars }
            val filtered = if (rangeKey == "YTD" && intervalKey.isBlank()) bars.filter { it.time >= startOfYearMs() } else bars
            val data = if (filtered.size >= 5) filtered else bars
            stockChart.setData(data)
            val first = data.first(); val last = data.last()
            val change = if (first.close != 0.0) (last.close - first.close) / first.close * 100.0 else null
            statusLine.textContent = integer(data.size.toDouble()) + " candles · " + barIsoDate(first.time) + " → " + barIsoDate(last.time) + " · " + percent(change) + " over the window"
        }
    }

    loadSector = sectorLoad@{
        val names = if (comparedSectors.size >= 2) comparedSectors.toList() else listOf(selectedSector)
        if (names.firstOrNull().isNullOrBlank()) {
            statusLine.textContent = "Choose a sector to load its index history."; return@sectorLoad
        }
        chartTitle.textContent = if (names.size > 1) "Sector comparison" else selectedSector
        chartMeta.textContent = sectorRange + " · Daily OHLC"
        statusLine.textContent = "Loading long-range verified index history…"
        stockChart.destroy()
        chartHost.innerHTML = ""
        forecastHost.innerHTML = ""
        stockChart = NpKChart(chartHost, 420, intraday = false)
        fun loadOne(name: String, done: (List<SectorChartPoint>) -> Unit) {
            val coreIndexId = when (name) {
                "NEPSE Index" -> 58
                "Sensitive Index" -> 57
                else -> null
            }
            if (coreIndexId != null) {
                Http.get("/api/history?index=" + coreIndexId, ttlMs = 300_000.0, timeoutMs = 35_000, onData = { payload ->
                    done(sectorRangePoints(sectorPoints(payload), sectorRange))
                }, onError = { done(emptyList()) })
                return
            }
            val row = sectors.firstOrNull { text(pick(it, "sector", "name")) == name }
            val id = num(pick(row, "indexId"))?.toInt()
            if (id == null) { done(emptyList()); return }
            Http.get("/api/sector-history?index_id=" + id, ttlMs = 300_000.0, timeoutMs = 35_000, onData = { payload ->
                done(sectorRangePoints(sectorPoints(payload), sectorRange))
            }, onError = { done(emptyList()) })
        }
        if (names.size == 1) {
            val name = names.first()
            val coreId = when (name) {
                "NEPSE Index" -> 58
                "Sensitive Index" -> 57
                else -> num(pick(sectors.firstOrNull { text(pick(it, "sector", "name")) == name }, "indexId"))?.toInt()
            }
            if (coreId == null) {
                statusLine.textContent = "No verified index ID is available for this sector."
            } else {
                chartTitle.textContent = name
                chartMeta.textContent = sectorRange + " · Daily OHLC candles"
                fetchBars("INDEX:" + coreId, "D", 6000) { bars, error ->
                    if (mode != "sectors") return@fetchBars
                    if (bars.size < 2) {
                        statusLine.textContent = error ?: "No verified daily OHLC history is available for " + name + "."
                        stockChart.setData(emptyList())
                    } else {
                        val days = when (sectorRange) {
                            "1D" -> 2; "1W" -> 7; "1M" -> 31; "3M" -> 93
                            "6M" -> 186; "1Y" -> 366; "5Y" -> 1826; else -> Int.MAX_VALUE
                        }
                        val cutoff = if (days == Int.MAX_VALUE) 0.0 else nowMs() - days * 86_400_000.0
                        val filtered = bars.filter { it.time >= cutoff }
                        val data = if (filtered.size >= 2) filtered else bars.takeLast(2)
                        stockChart.symbol = "INDEX:" + coreId
                        stockChart.rangeLabel = sectorRange
                        stockChart.intervalLabel = "D"
                        stockChart.setData(data)
                        val first = data.first(); val last = data.last()
                        statusLine.textContent = data.size.toString() + " daily OHLC candles · " + barIsoDate(first.time) + " → " + barIsoDate(last.time) +
                            " · " + percent((last.close - first.close) / first.close * 100.0) + " over the selected period"
                        forecastHost.appendChild(indexForecastCard(bars, name))
                    }
                }
            }
        } else {
            val result = LinkedHashMap<String, List<SectorChartPoint>>()
            var remaining = names.size
            for (name in names) loadOne(name) { points ->
                result[name] = points; remaining -= 1
                if (remaining == 0 && mode == "sectors") {
                    val common = result.values.map { it.map { p -> p.dateKey }.toSet() }.reduce { a, b -> a intersect b }.toList().sorted()
                    if (common.size < 2) statusLine.textContent = "The selected sectors have insufficient overlapping verified history."
                    else {
                        val series = names.mapNotNull { name ->
                            val byDate = result[name]?.associateBy { it.dateKey } ?: return@mapNotNull null
                            val values = common.mapNotNull { byDate[it]?.value }
                            if (values.size == common.size) name to normalizedSeries(values) else null
                        }
                        if (series.size < 2) statusLine.textContent = "Not enough overlapping sector history to compare."
                        else {
                            chartHost.appendChild(multiLineChart(series, 340, 100.0))
                            statusLine.textContent = common.size.toString() + " matching daily observations · each sector rebased to 100"
                        }
                    }
                }
            }
        }
    }

    paintStockRanges(); paintIndicators(); paintCandleStyle(); paintMode()
    body.appendChild(modeHost); body.appendChild(chartControls); body.appendChild(chartCard); body.appendChild(forecastHost)
    loadSectors { rows ->
        sectors = rows
        if (selectedSector.isBlank() && rows.isNotEmpty()) selectedSector = text(pick(rows[0], "sector", "name")) ?: ""
        if (mode == "sectors") { paintMode(); loadSector() }
    }
    if (mode == "stocks") loadStock() else loadSector()
    return root
}
