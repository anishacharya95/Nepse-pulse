import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ---------------------------------------------------------------- technical screener data

data class TaRow(
    val symbol: String,
    val name: String,
    val price: Double?,
    val change: Double?,
    val rsi: Double?,
    val sma20: Double?,
    val sma50: Double?,
    val sma200: Double?,
    val relVolume: Double?,
    val volume: Double?,
    val high52: Double?,
    val low52: Double?,
    val trend: String,
    val adx: Double?,
    val macdHistogram: Double?
)

fun taRowOf(row: dynamic): TaRow = TaRow(
    symbol = text(pick(row, "symbol"))?.uppercase() ?: "—",
    name = text(pick(row, "companyName", "securityName", "name")) ?: "—",
    price = num(pick(row, "lastTradedPrice", "price", "ltp")),
    change = num(pick(row, "percentageChange", "change")),
    rsi = num(pick(row, "rsi")),
    sma20 = num(pick(row, "sma20")),
    sma50 = num(pick(row, "sma50")),
    sma200 = num(pick(row, "sma200")),
    relVolume = num(pick(row, "relativeVolume", "relVolume")),
    volume = num(pick(row, "volume", "totalTradeQuantity")),
    high52 = num(pick(row, "high52")),
    low52 = num(pick(row, "low52")),
    trend = text(pick(row, "trend")) ?: "—",
    adx = num(pick(row, "adx")),
    macdHistogram = num(pick(row, "macdHistogram"))
)

object TaStore {
    var rows: List<TaRow> = emptyList()
    var listed: List<Pair<String, String>> = emptyList()
    var at: Double = 0.0
    var universe: Int = 0
    var source: String = ""
    var updated: String = ""
    var error: String? = null
}

/**
 * The complete NEPSE listed directory (every active security), used as the
 * screener universe so the screen is not capped to the number of symbols that
 * happen to have a live tick in the current snapshot.
 */
fun loadListedUniverse(force: Boolean = false, onDone: (List<Pair<String, String>>) -> Unit = {}) {
    Http.get("/api/screener-feed", ttlMs = 300_000.0, force = force, timeoutMs = 60_000, onData = { payload ->
        val rows = rowsOf(payload?.companies)
        val listed = rows.mapNotNull { row ->
            val symbol = text(pick(row, "symbol", "stockSymbol"))?.uppercase() ?: return@mapNotNull null
            val name = text(pick(row, "securityName", "companyName", "name")) ?: symbol
            symbol to name
        }.distinctBy { it.first }
        if (listed.isNotEmpty()) TaStore.listed = listed
        onDone(TaStore.listed)
    }, onError = {
        onDone(TaStore.listed)
    })
}

/**
 * Loads technical metrics for the whole traded universe with true server-side
 * paging (limit/offset). Every page is merged by symbol so repeated rows can
 * never duplicate a security, and paging continues until the reported universe
 * is covered instead of stopping at a fixed 250-row cap.
 */
fun loadTechnical(force: Boolean = false, done: (Boolean, String?) -> Unit) {
    if (!force && TaStore.rows.isNotEmpty() && nowMs() - TaStore.at < 180_000.0) {
        done(true, null)
        return
    }
    loadListedUniverse(force)
    val pageSize = 100
    val found = LinkedHashMap<String, TaRow>()
    var offset = 0
    var universe = 0
    var pages = 0
    var lastError: String? = null
    var settled = false

    fun finish(ok: Boolean) {
        if (settled) return
        settled = true
        if (ok) {
            TaStore.rows = found.values.toList()
            TaStore.at = nowMs()
        }
        TaStore.universe = maxOf(TaStore.listed.size, maxOf(universe, found.size))
        TaStore.error = if (ok) null else lastError
        done(ok, TaStore.error)
    }

    fun step() {
        Http.get(
            "/api/technical-screener?limit=" + pageSize + "&offset=" + offset + "&technical=true&timeframe=D",
            ttlMs = 300_000.0,
            force = force,
            timeoutMs = 120_000,
            onData = { payload ->
                pages += 1
                if (payload == null || payload == undefined || payload.ok == false) {
                    lastError = text(pick(payload, "error")) ?: "Technical screener returned no data"
                    finish(found.isNotEmpty())
                    return@get
                }
                val reported = num(pick(payload, "universeCount"))?.toInt() ?: 0
                if (reported > 0) universe = reported
                if (pages == 1) {
                    TaStore.source = text(pick(payload, "source")) ?: "NEPSE technical screener"
                    TaStore.updated = text(pick(payload, "updatedAt")) ?: ""
                }
                val batch = rowsOf(payload.data).map { taRowOf(it) }.filter { it.symbol != "—" }
                val before = found.size
                for (row in batch) if (!found.containsKey(row.symbol)) found[row.symbol] = row
                val added = found.size - before
                offset += pageSize
                val target = if (universe > 0) universe else Int.MAX_VALUE
                val hasMore = batch.size >= pageSize && added > 0 && found.size < target && pages < 12
                if (hasMore) step() else finish(found.isNotEmpty())
            },
            onError = { message ->
                lastError = message
                finish(found.isNotEmpty())
            }
        )
    }
    step()
}

// ---------------------------------------------------------------- screener

fun screenerScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "QUANTITATIVE SCREENING",
        "Stock screener",
        "Multi-factor technical scans over the full NEPSE universe using provider OHLCV history."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)
    var preset = "all"
    var trendFilter = "all"
    var minRsi = ""
    var maxRsi = ""
    var sortBy = "change"
    var visible = 40
    var paintRows: () -> Unit = { }

    val presets = listOf(
        "all" to "All stocks",
        "oversold" to "RSI oversold",
        "overbought" to "RSI overbought",
        "momentum" to "Momentum",
        "volume" to "Volume surge",
        "above50" to "Above SMA 50",
        "below20" to "Below SMA 20"
    )

    fun paint() {
        body.innerHTML = ""
        val host = el("div")
        host.appendChild(loadingState("Building technical history — the free provider needs up to a minute…"))
        body.appendChild(host)
        loadTechnical { ok, error ->
            host.innerHTML = ""
            if (!ok) {
                host.appendChild(errorState(error ?: "Technical screener is unavailable.") { paint() })
                return@loadTechnical
            }
            val wrap = el("div", "screener")
            val controlCard = card("toolbar-card")
            val chips = el("div", "toolbar-chips wrap")
            for ((key, label) in presets) {
                chips.appendChild(chipButton(label, preset == key) { preset = key; visible = 40; paintRows() })
            }
            controlCard.appendChild(chips)
            val row = el("div", "toolbar")
            val minInput = field("Min RSI", "number", minRsi)
            minInput.addEventListener("input", { minRsi = minInput.value })
            val maxInput = field("Max RSI", "number", maxRsi)
            maxInput.addEventListener("input", { maxRsi = maxInput.value })
            val trendSelect = selectField(
                listOf("all" to "Any trend", "Uptrend" to "Uptrend", "Mild uptrend" to "Mild uptrend", "Mild downtrend" to "Mild downtrend", "Downtrend" to "Downtrend", "Mixed" to "Mixed"),
                trendFilter
            ) { value -> trendFilter = value; visible = 40; paintRows() }
            val sortSelect = selectField(
                listOf("change" to "Sort: % change", "rsi" to "Sort: RSI", "volume" to "Sort: relative volume", "price" to "Sort: price"),
                sortBy
            ) { value -> sortBy = value; visible = 40; paintRows() }
            row.add(minInput, maxInput, trendSelect, sortSelect, actionButton("Apply", "primary", "filter") {
                visible = 40
                paintRows()
            })
            controlCard.appendChild(row)
            controlCard.appendChild(el(
                "p", "muted small",
                "Universe: " + integer(max(TaStore.listed.size, TaStore.universe).toDouble()) + " listed securities · " +
                    integer(TaStore.rows.size.toDouble()) + " with live technicals · " + TaStore.source +
                    (if (TaStore.updated.isNotBlank()) " · updated " + updatedTime(TaStore.updated) else "")
            ))
            wrap.appendChild(controlCard)

            fun passes(row: TaRow): Boolean {
                if (preset == "oversold" && (row.rsi ?: 100.0) >= 35.0) return false
                if (preset == "overbought" && (row.rsi ?: 0.0) <= 65.0) return false
                if (preset == "momentum" && !((row.change ?: 0.0) > 2.0 && (row.relVolume ?: 0.0) > 1.15)) return false
                if (preset == "volume" && (row.relVolume ?: 0.0) < 1.5) return false
                if (preset == "above50" && (row.price ?: 0.0) <= (row.sma50 ?: Double.MAX_VALUE)) return false
                if (preset == "below20" && (row.price ?: Double.MAX_VALUE) >= (row.sma20 ?: 0.0)) return false
                if (trendFilter != "all" && !row.trend.contains(trendFilter.replace("Mild ", ""), true)) return false
                val low = minRsi.toDoubleOrNull()
                val high = maxRsi.toDoubleOrNull()
                if (low != null && (row.rsi ?: -1.0) < low) return false
                if (high != null && (row.rsi ?: 999.0) > high) return false
                return true
            }

            val techBySymbol = TaStore.rows.associateBy { it.symbol }
            val universeRows: List<TaRow> = if (TaStore.listed.isNotEmpty()) {
                TaStore.listed.map { entry ->
                    techBySymbol[entry.first] ?: TaRow(
                        symbol = entry.first,
                        name = entry.second,
                        price = null,
                        change = null,
                        rsi = null,
                        sma20 = null,
                        sma50 = null,
                        sma200 = null,
                        relVolume = null,
                        volume = null,
                        high52 = null,
                        low52 = null,
                        trend = "No live technicals",
                        adx = null,
                        macdHistogram = null
                    )
                }
            } else {
                TaStore.rows
            }
            val resultHost = el("div")
            wrap.appendChild(resultHost)
            host.appendChild(wrap)

            paintRows = {
                resultHost.innerHTML = ""
                var rows = universeRows.filter { passes(it) }
                rows = when (sortBy) {
                    "rsi" -> rows.sortedBy { it.rsi ?: Double.MAX_VALUE }
                    "volume" -> rows.sortedByDescending { it.relVolume ?: 0.0 }
                    "price" -> rows.sortedByDescending { it.price ?: 0.0 }
                    else -> rows.sortedByDescending { it.change ?: -999.0 }
                }
                val resultCard = card()
                val shown = min(visible, rows.size)
                resultCard.appendChild(cardHead(
                    "Screen results",
                    integer(rows.size.toDouble()) + " of " + integer(universeRows.size.toDouble()) +
                        " listed securities match · showing " + integer(shown.toDouble()),
                    actionButton("Reset", "ghost", "refresh") {
                        preset = "all"; trendFilter = "all"; minRsi = ""; maxRsi = ""; sortBy = "change"; visible = 40; paintRows()
                    }
                ))
                val table = dataTable(listOf("SYMBOL", "LTP", "CHG %", "RSI", "SMA 20", "SMA 50", "REL VOL", "TREND"), setOf(1, 2, 3, 4, 5, 6))
                if (rows.isEmpty()) {
                    table.empty("No securities match these filters. Widen the RSI range or choose another preset.")
                } else {
                    for (row in rows.take(visible)) {
                        val symbolCell = el("div", "symbol-cell")
                        symbolCell.appendChild(el("strong", "", row.symbol))
                        symbolCell.appendChild(el("small", "", row.name.take(34)))
                        val rsiCell = el("div", "mono", row.rsi?.let { fixed(it, 1) } ?: "—")
                        if ((row.rsi ?: 50.0) < 30.0) rsiCell.classList.add("tone-up")
                        if ((row.rsi ?: 50.0) > 70.0) rsiCell.classList.add("tone-down")
                        table.row(listOf(
                            symbolCell,
                            el("div", "mono", price(row.price)),
                            el("div", "mono tone-" + toneOf(row.change), percent(row.change)),
                            rsiCell,
                            el("div", "mono", price(row.sma20)),
                            el("div", "mono", price(row.sma50)),
                            el("div", "mono", row.relVolume?.let { fixed(it, 2) + "×" } ?: "—"),
                            el("div", "small", row.trend)
                        )) { openSymbol(row.symbol) }
                    }
                }
                resultCard.appendChild(table.root.parentElement as HTMLElement)
                if (rows.size > visible) {
                    resultCard.appendChild(actionButton(
                        "Load more stocks (" + integer((rows.size - visible).toDouble()) + " remaining)",
                        "secondary",
                        "plus"
                    ) {
                        visible += 60
                        paintRows()
                    })
                }
                resultHost.appendChild(resultCard)
            }
            paintRows()
        }
    }
    paint()
    registerRefresh { }
    return root
}

fun updatedTime(stamp: String): String {
    if (stamp.length < 16) return "—"
    return stamp.take(16).replace("T", " ")
}

// ---------------------------------------------------------------- quant

fun quantScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "SCREENER & QUANT",
        "Quant workspace",
        "Market-wide quantitative context, saved quant watchlists and cloud screening."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)

    fun paint() {
        withMarket(body) {
            val wrap = el("div", "quant")
            val payload = Ctx.market
            val quotes = Ctx.quotes
            val changes = quotes.mapNotNull { it.pct }
            val median = changes.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
            val average = if (changes.isEmpty()) null else changes.sum() / changes.size
            val volatility = if (changes.size < 2) null else {
                val mean = changes.sum() / changes.size
                val variance = changes.sumOf { (it - mean) * (it - mean) } / changes.size
                kotlin.math.sqrt(variance)
            }
            val stats = el("div", "stat-grid")
            stats.appendChild(statTile("MEDIAN MOVE", percent(median), "Across " + quotes.size + " live securities"))
            stats.appendChild(statTile("AVERAGE MOVE", percent(average), "Session mean percentage change"))
            stats.appendChild(statTile("DISPERSION", volatility?.let { fixed(it, 2) + "%" } ?: "—", "Standard deviation of changes"))
            stats.appendChild(statTile("TURNOVER", rupees(summaryDouble(payload, "turnover")), "Provider-reported session value"))
            wrap.appendChild(stats)

            val scanCard = card()
            scanCard.appendChild(cardHead("Quant signals", "Computed from provider technical history", actionButton("Run scan", "secondary", "spark") { paint() }))
            val scanHost = el("div")
            scanHost.appendChild(skeleton(100))
            scanCard.appendChild(scanHost)
            wrap.appendChild(scanCard)
            loadTechnical { ok, _ ->
                scanHost.innerHTML = ""
                if (!ok) {
                    scanHost.appendChild(emptyState("Technical scan unavailable", TaStore.error ?: "The provider did not return technical history."))
                    return@loadTechnical
                }
                val rows = TaStore.rows
                val oversold = rows.filter { (it.rsi ?: 100.0) < 35.0 }.sortedBy { it.rsi ?: 100.0 }
                val overbought = rows.filter { (it.rsi ?: 0.0) > 65.0 }.sortedByDescending { it.rsi ?: 0.0 }
                val volume = rows.filter { (it.relVolume ?: 0.0) > 1.5 }.sortedByDescending { it.relVolume ?: 0.0 }
                val grid = el("div", "grid-3")
                grid.appendChild(signalList("Oversold candidates", "RSI below 35", oversold, "rsi"))
                grid.appendChild(signalList("Overbought candidates", "RSI above 65", overbought, "rsi"))
                grid.appendChild(signalList("Unusual volume", "Relative volume above 1.5×", volume, "volume"))
                scanHost.appendChild(grid)
            }

            val watchCard = card()
            watchCard.appendChild(cardHead("Quant watchlist", "Fast access to your priority symbols"))
            val rail = el("div", "symbol-rail")
            rail.appendChild(skeleton(40))
            watchCard.appendChild(rail)
            wrap.appendChild(watchCard)
            val localSymbols = localWatchlist()
            val watchSymbols = if (localSymbols.isNotEmpty()) localSymbols else listOf("NICA", "NABIL", "SCB", "NTC")
            rail.innerHTML = ""
            for (symbol in watchSymbols.take(10)) {
                val quote = quoteFor(symbol)
                val tile = el("button", "symbol-tile")
                tile.appendChild(el("span", "symbol-tile-name", symbol))
                tile.appendChild(el("span", "symbol-tile-price", price(quote?.ltp)))
                tile.appendChild(el("span", "symbol-tile-change " + (quote?.tone ?: "unknown"), percent(quote?.changePercent)))
                tile.onClick { openSymbol(symbol) }
                rail.appendChild(tile)
            }
            val addRow = el("div", "inline-actions")
            addRow.appendChild(actionButton("Add symbol", "ghost", "plus") { promptAddWatchlist { paint() } })
            watchCard.appendChild(addRow)

            val directory = el("div", "grid-2")
            val topMomentum = quotes.filter { (it.pct ?: 0.0) > 0 }.sortedByDescending { (it.pct ?: 0.0) * (it.volume ?: 1.0) }.take(8)
            val topWeakness = quotes.filter { (it.pct ?: 0.0) < 0 }.sortedBy { (it.pct ?: 0.0) * (it.volume ?: 1.0) }.take(8)
            directory.appendChild(moversCard("Risk-on momentum", "Change weighted by session volume", topMomentum, true))
            directory.appendChild(moversCard("Risk-off pressure", "Change weighted by session volume", topWeakness, false))
            wrap.appendChild(directory)
            return@withMarket wrap
        }
    }
    paint()
    registerRefresh { }
    return root
}

fun signalList(title: String, hint: String, rows: List<TaRow>, kind: String): HTMLElement {
    val panel = card("signal-card")
    panel.appendChild(cardHead(title, hint))
    if (rows.isEmpty()) {
        panel.appendChild(el("p", "muted small", "No securities currently qualify."))
        return panel
    }
    for (row in rows.take(6)) {
        val line = el("button", "signal-row")
        line.appendChild(el("span", "signal-symbol", row.symbol))
        val value = when (kind) {
            "rsi" -> row.rsi?.let { "RSI " + fixed(it, 1) } ?: "—"
            else -> row.relVolume?.let { fixed(it, 2) + "×" } ?: "—"
        }
        line.appendChild(el("span", "signal-value", value))
        line.appendChild(el("span", "signal-change " + toneClass(row.change), percent(row.change)))
        line.onClick { openSymbol(row.symbol) }
        panel.appendChild(line)
    }
    return panel
}

// ---------------------------------------------------------------- floorsheet

object FloorsheetStore {
    var rows: List<dynamic> = emptyList()
    var at: Double = 0.0
    var businessDate: String = ""
    var error: String? = null
}

fun loadFloorsheet(force: Boolean = false, done: (Boolean, String?) -> Unit) {
    if (!force && FloorsheetStore.rows.isNotEmpty() && nowMs() - FloorsheetStore.at < 120_000.0) {
        done(true, null)
        return
    }
    Http.get("/api/floorsheet", ttlMs = 120_000.0, force = force, timeoutMs = 120_000, onData = { payload ->
        val rows = rowsOf(payload.data)
        if (rows.isEmpty()) {
            FloorsheetStore.error = "The provider returned no executed contracts for this session."
            done(false, FloorsheetStore.error)
            return@get
        }
        FloorsheetStore.rows = rows
        FloorsheetStore.at = nowMs()
        FloorsheetStore.businessDate = text(pick(payload, "businessDate")) ?: ""
        FloorsheetStore.error = null
        done(true, null)
    }, onError = { message ->
        FloorsheetStore.error = message
        done(false, message)
    })
}

data class BrokerFlow(val id: String, val name: String, val buy: Double, val sell: Double, var trades: Int) {
    val net: Double get() = buy - sell
    val total: Double get() = buy + sell
}

fun brokerFlows(rows: List<dynamic>): List<BrokerFlow> {
    val merged = LinkedHashMap<String, BrokerFlow>()
    for (row in rows) {
        val amount = num(pick(row, "amount", "contractAmount")) ?: 0.0
        val buyerId = text(pick(row, "buyerBrokerId", "buyerMemberId")) ?: "?"
        val sellerId = text(pick(row, "sellerBrokerId", "sellerMemberId")) ?: "?"
        val buyerName = text(pick(row, "buyerBrokerName", "buyerBroker")) ?: "Broker $buyerId"
        val sellerName = text(pick(row, "sellerBrokerName", "sellerBroker")) ?: "Broker $sellerId"
        val buyEntry = merged[buyerId]
        merged[buyerId] = if (buyEntry == null) {
            BrokerFlow(buyerId, buyerName, amount, 0.0, 1)
        } else {
            BrokerFlow(buyEntry.id, buyEntry.name, buyEntry.buy + amount, buyEntry.sell, buyEntry.trades + 1)
        }
        val sellEntry = merged[sellerId]
        merged[sellerId] = if (sellEntry == null) {
            BrokerFlow(sellerId, sellerName, 0.0, amount, 1)
        } else {
            BrokerFlow(sellEntry.id, sellEntry.name, sellEntry.buy, sellEntry.sell + amount, sellEntry.trades + 1)
        }
    }
    return merged.values.sortedByDescending { it.total }
}

// ---------------------------------------------------------------- broker analytics

fun brokerAnalyticsScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "BROKER INTELLIGENCE",
        "Broker analytics",
        "Net flow, turnover concentration and the counterparties driving today's contracts."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)
    var view = "flow"

    fun paint() {
        body.innerHTML = ""
        val host = el("div")
        host.appendChild(loadingState("Aggregating broker flow from the floorsheet…"))
        body.appendChild(host)
        loadFloorsheet { ok, error ->
            host.innerHTML = ""
            if (!ok) {
                host.appendChild(errorState(error ?: "Broker flow is unavailable.") { paint() })
                return@loadFloorsheet
            }
            val wrap = el("div", "brokers-screen")
            val flows = brokerFlows(FloorsheetStore.rows)
            val total = flows.sumOf { it.total }
            val buys = flows.sumOf { it.buy }
            val sells = flows.sumOf { it.sell }
            val stats = el("div", "stat-grid")
            stats.appendChild(statTile("BROKERS ACTIVE", integer(flows.size.toDouble()), "Distinct members in the sample"))
            stats.appendChild(statTile("TOTAL BUY VALUE", rupees(buys), "Sum of buyer-side contract value"))
            stats.appendChild(statTile("TOTAL SELL VALUE", rupees(sells), "Sum of seller-side contract value"))
            stats.appendChild(statTile(
                "NET FLOW",
                rupees(buys - sells),
                "Positive means net buying pressure",
                if (buys - sells >= 0) "up" else "down"
            ))
            wrap.appendChild(stats)

            val tabs = el("div", "tabs")
            for ((key, label) in listOf("flow" to "Net flow", "turnover" to "Turnover", "pairs" to "Counterparties")) {
                tabs.appendChild(chipButton(label, view == key) { view = key; paint() })
            }
            wrap.appendChild(tabs)

            if (view == "pairs") {
                val pairMap = LinkedHashMap<String, Double>()
                for (row in FloorsheetStore.rows) {
                    val buyer = text(pick(row, "buyerBrokerId")) ?: "?"
                    val seller = text(pick(row, "sellerBrokerId")) ?: "?"
                    val key = "$buyer→$seller"
                    pairMap[key] = (pairMap[key] ?: 0.0) + (num(pick(row, "amount")) ?: 0.0)
                }
                val names = HashMap<String, String>()
                for (row in FloorsheetStore.rows) {
                    text(pick(row, "buyerBrokerId"))?.let { names[it] = text(pick(row, "buyerBrokerName")) ?: "Broker $it" }
                    text(pick(row, "sellerBrokerId"))?.let { names[it] = text(pick(row, "sellerBrokerName")) ?: "Broker $it" }
                }
                val cardNode = card()
                cardNode.appendChild(cardHead("Most active counterparties", "Broker-to-broker contract value in this sample"))
                val table = dataTable(listOf("BUYER", "SELLER", "VALUE", "SHARE"), setOf(2, 3))
                val pairTotal = pairMap.values.sum().coerceAtLeast(1.0)
                for ((key, value) in pairMap.entries.sortedByDescending { it.value }.take(30)) {
                    val parts = key.split("→")
                    table.row(listOf(
                        el("div", "small", names[parts.getOrNull(0)] ?: key),
                        el("div", "small", names[parts.getOrNull(1)] ?: "—"),
                        el("div", "mono", rupees(value)),
                        el("div", "mono", fixed(value / pairTotal * 100.0, 1) + "%")
                    ))
                }
                cardNode.appendChild(table.root.parentElement as HTMLElement)
                wrap.appendChild(cardNode)
            } else {
                val sorted = if (view == "turnover") flows.sortedByDescending { it.total } else flows.sortedByDescending { it.net }
                val cardNode = card()
                cardNode.appendChild(cardHead(
                    if (view == "turnover") "Broker turnover ranking" else "Net flow ranking",
                    if (view == "turnover") "Total reported buy and sell value" else "Net buying (positive) versus net selling (negative)"
                ))
                val table = dataTable(listOf("BROKER", "BUY", "SELL", "NET", "SHARE"), setOf(1, 2, 3, 4))
                for (flow in sorted.take(30)) {
                    val name = el("div", "broker-cell")
                    name.appendChild(el("strong", "", "Broker " + flow.id))
                    name.appendChild(el("small", "", flow.name.take(36)))
                    table.row(listOf(
                        name,
                        el("div", "mono", rupees(flow.buy)),
                        el("div", "mono", rupees(flow.sell)),
                        el("div", "mono tone-" + toneOf(flow.net), rupees(flow.net)),
                        el("div", "mono", if (total > 0) fixed(flow.total / total * 100.0, 1) + "%" else "—")
                    ))
                }
                cardNode.appendChild(table.root.parentElement as HTMLElement)
                wrap.appendChild(cardNode)
            }
            host.appendChild(wrap)
        }
    }
    paint()
    registerRefresh { }
    return root
}

// ---------------------------------------------------------------- traders zone

data class ScanDef(val id: String, val name: String, val description: String, val icon: String, val test: (TaRow) -> Boolean)

fun traderScans(): List<ScanDef> = listOf(
    ScanDef("breakout", "52-week breakout", "Price within 3% of the 52-week high", "arrowUp") {
        val price = it.price ?: 0.0
        val high = it.high52 ?: 0.0
        high > 0.0 && price >= high * 0.97
    },
    ScanDef("nearlow", "Near 52-week low", "Price within 3% of the 52-week low", "arrowDown") {
        val price = it.price ?: 0.0
        val low = it.low52 ?: 0.0
        low > 0.0 && price <= low * 1.03
    },
    ScanDef("oversold", "Oversold reversal watch", "RSI below 35 with price above the 20-day average", "spark") {
        (it.rsi ?: 100.0) < 35.0 && (it.price ?: 0.0) > (it.sma20 ?: Double.MAX_VALUE)
    },
    ScanDef("overbought", "Overbought exhaustion", "RSI above 70 and price below the 20-day average", "spark") {
        (it.rsi ?: 0.0) > 70.0 && (it.price ?: Double.MAX_VALUE) < (it.sma20 ?: 0.0)
    },
    ScanDef("volumesurge", "Volume surge", "Relative volume above 2× the 20-day average", "chart") {
        (it.relVolume ?: 0.0) > 2.0
    },
    ScanDef("strongtrend", "Strong trend", "ADX above 25 with price above SMA 50", "arrowUp") {
        (it.adx ?: 0.0) > 25.0 && (it.price ?: 0.0) > (it.sma50 ?: Double.MAX_VALUE)
    },
    ScanDef("macd", "MACD momentum", "Positive MACD histogram with price above SMA 20", "chart") {
        (it.macdHistogram ?: 0.0) > 0.0 && (it.price ?: 0.0) > (it.sma20 ?: Double.MAX_VALUE)
    },
    ScanDef("compression", "Average compression", "20-day average within 1% of the 50-day average", "layers") {
        val a = it.sma20 ?: 0.0
        val b = it.sma50 ?: 0.0
        b > 0.0 && abs(a - b) / b < 0.01
    },
    ScanDef("uptrend", "Uptrend continuation", "Price above the 20, 50 and 200-day averages", "arrowUp") {
        val price = it.price ?: 0.0
        price > 0.0 && price > (it.sma20 ?: Double.MAX_VALUE) && price > (it.sma50 ?: Double.MAX_VALUE) && price > (it.sma200 ?: Double.MAX_VALUE)
    },
    ScanDef("downtrend", "Downtrend pressure", "Price below the 20, 50 and 200-day averages", "arrowDown") {
        val price = it.price ?: 0.0
        price > 0.0 && price < (it.sma20 ?: 0.0) && price < (it.sma50 ?: 0.0) && price < (it.sma200 ?: 0.0)
    },
    ScanDef("strength", "Session strength", "Up more than 4% today", "traders") { (it.change ?: 0.0) > 4.0 },
    ScanDef("weakness", "Session weakness", "Down more than 3% today", "traders") { (it.change ?: 0.0) < -3.0 }
)

fun tradersScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "TRADERS ZONE",
        "Scan desk",
        "Twelve price, volume and trend scans computed from provider OHLCV history."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)
    var active = "breakout"

    fun paint() {
        body.innerHTML = ""
        val host = el("div")
        host.appendChild(loadingState("Preparing the scan universe — provider history can take up to a minute…"))
        body.appendChild(host)
        loadTechnical { ok, error ->
            host.innerHTML = ""
            if (!ok) {
                host.appendChild(errorState(error ?: "Scans need technical history that is currently unavailable.") { paint() })
                return@loadTechnical
            }
            val wrap = el("div", "traders")
            val grid = el("div", "scan-grid")
            val scans = traderScans()
            for (scan in scans) {
                val results = TaStore.rows.filter(scan.test)
                val tile = el("button", "scan-tile" + if (scan.id == active) " scan-active" else "")
                val top = el("div", "scan-top")
                top.appendChild(icon(scan.icon, 16))
                top.appendChild(el("span", "scan-count", results.size.toString()))
                tile.appendChild(top)
                tile.appendChild(el("span", "scan-name", scan.name))
                tile.appendChild(el("span", "scan-desc", scan.description))
                tile.onClick { active = scan.id; paint() }
                grid.appendChild(tile)
            }
            wrap.appendChild(grid)

            val scan = scans.firstOrNull { it.id == active } ?: scans.first()
            val results = TaStore.rows.filter(scan.test).sortedByDescending { it.change ?: 0.0 }
            val panel = card()
            panel.appendChild(cardHead(scan.name, scan.description + " · " + results.size + " matches"))
            val table = dataTable(listOf("SYMBOL", "LTP", "CHG %", "RSI", "REL VOL", "TREND"), setOf(1, 2, 3, 4))
            if (results.isEmpty()) {
                table.empty("No securities currently qualify for this scan.")
            } else {
                for (row in results.take(80)) {
                    val cell = el("div", "symbol-cell")
                    cell.appendChild(el("strong", "", row.symbol))
                    cell.appendChild(el("small", "", row.name.take(34)))
                    table.row(listOf(
                        cell,
                        el("div", "mono", price(row.price)),
                        el("div", "mono tone-" + toneOf(row.change), percent(row.change)),
                        el("div", "mono", row.rsi?.let { fixed(it, 1) } ?: "—"),
                        el("div", "mono", row.relVolume?.let { fixed(it, 2) + "×" } ?: "—"),
                        el("div", "small", row.trend)
                    )) { openSymbol(row.symbol) }
                }
            }
            panel.appendChild(table.root.parentElement as HTMLElement)
            wrap.appendChild(panel)
            host.appendChild(wrap)
        }
    }
    paint()
    registerRefresh { }
    return root
}

// ---------------------------------------------------------------- AI tools

// ---------------------------------------------------------------- Quantix-style chart patterns and historical odds

data class HistoricalOdds(
    val samples: Int, val candidates: Int, val bullishProbability: Double?,
    val medianReturn: Double?, val q10: Double?, val q90: Double?,
    val windowBars: Int, val horizonBars: Int
)

data class ChartPatternSignal(
    val name: String, val direction: String, val status: String,
    val geometryScore: Int, val explanation: String,
    val trigger: Double?, val invalidation: Double?, val measuredTarget: Double?
)

private data class PatternPivot(val index: Int, val price: Double, val high: Boolean)

private fun historicalQuantile(sorted: List<Double>, q: Double): Double? {
    if (sorted.isEmpty()) return null
    if (sorted.size == 1) return sorted[0]
    val position = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
    val lower = kotlin.math.floor(position).toInt()
    val upper = kotlin.math.ceil(position).toInt()
    return if (lower == upper) sorted[lower] else
        sorted[lower] * (upper - position) + sorted[upper] * (position - lower)
}

/** Quantix-style nearest-window model; no directional probability below 24 analogues. */
fun historicalAnalogueOdds(bars: List<Bar>, horizonBars: Int = 5, neighbours: Int = 40): HistoricalOdds {
    val closes = bars.map { it.close }.filter { it.isFinite() && it > 0.0 }
    val horizon = horizonBars.coerceAtLeast(1)
    val window = min(20, max(5, closes.size / 4))
    if (closes.size < window + horizon + 10) return HistoricalOdds(0, 0, null, null, null, null, window, horizon)
    val base = closes[closes.size - window]
    if (base <= 0.0) return HistoricalOdds(0, 0, null, null, null, null, window, horizon)
    val current = (closes.size - window until closes.size).map { closes[it] / base }
    val pairs = ArrayList<Pair<Double, Double>>()
    val step = max(1, horizon / 2)
    var end = window - 1
    while (end + horizon < closes.size) {
        val start = end - window + 1
        val candidateBase = closes[start]
        if (candidateBase > 0.0) {
            var distance = 0.0
            for (k in 0 until window) {
                val delta = closes[start + k] / candidateBase - current[k]
                distance += delta * delta
            }
            val forward = closes[end + horizon] / closes[end] - 1.0
            if (forward.isFinite() && abs(forward) <= 3.0) pairs.add(kotlin.math.sqrt(distance / window) to forward)
        }
        end += step
    }
    val returns = pairs.sortedBy { it.first }.take(neighbours.coerceAtLeast(12)).map { it.second }.sorted()
    if (returns.size < 24) return HistoricalOdds(0, pairs.size, null, null, null, null, window, horizon)
    val up = returns.count { it > 0.0 }
    return HistoricalOdds(returns.size, pairs.size, (up + 1.0) / (returns.size + 2.0),
        historicalQuantile(returns, 0.50), historicalQuantile(returns, 0.10),
        historicalQuantile(returns, 0.90), window, horizon)
}

private fun regressionOf(points: List<Pair<Int, Double>>): Pair<Double, Double>? {
    if (points.size < 2) return null
    val mx = points.map { it.first.toDouble() }.average()
    val my = points.map { it.second }.average()
    var numerator = 0.0
    var denominator = 0.0
    for ((x, y) in points) {
        numerator += (x - mx) * (y - my)
        denominator += (x - mx) * (x - mx)
    }
    if (denominator <= 0.0) return null
    val slope = numerator / denominator
    return slope to (my - slope * mx)
}

fun detectedChartPatterns(bars: List<Bar>): List<ChartPatternSignal> {
    val c = bars.filter {
        it.open.isFinite() && it.high.isFinite() && it.low.isFinite() && it.close.isFinite() &&
            it.high >= it.low && it.high >= max(it.open, it.close) && it.low <= min(it.open, it.close)
    }
    if (c.size < 30) return emptyList()
    val last = c.last()
    val ranges = c.mapIndexed { i, bar ->
        if (i == 0) bar.high - bar.low else max(bar.high - bar.low,
            max(abs(bar.high - c[i - 1].close), abs(bar.low - c[i - 1].close)))
    }
    val atr = ranges.takeLast(14).average().coerceAtLeast(last.close * 0.0001)
    val tolerance = max(atr * 0.65, last.close * 0.003)
    val pivots = ArrayList<PatternPivot>()
    for (i in 3 until c.size - 3) {
        val w = c.subList(i - 3, i + 4)
        if (w.maxOf { it.high } - w.minOf { it.low } < atr * 0.7) continue
        if (w.all { it === c[i] || c[i].high >= it.high }) pivots.add(PatternPivot(i, c[i].high, true))
        if (w.all { it === c[i] || c[i].low <= it.low }) pivots.add(PatternPivot(i, c[i].low, false))
    }
    val highs = pivots.filter { it.high }.takeLast(6)
    val lows = pivots.filter { !it.high }.takeLast(6)
    val out = ArrayList<ChartPatternSignal>()
    fun add(name: String, direction: String, status: String, score: Int, detail: String,
            trigger: Double? = null, invalidation: Double? = null, target: Double? = null) {
        out.add(ChartPatternSignal(name, direction, status, score.coerceIn(35, 96), detail, trigger, invalidation, target))
    }

    if (highs.size >= 2) {
        val a = highs[highs.lastIndex - 1]; val b = highs.last()
        val neck = pivots.filter { !it.high && it.index in a.index..b.index }.minByOrNull { it.price }
        if (b.index - a.index >= 6 && abs(a.price - b.price) <= max(tolerance * 1.8, last.close * 0.012) && neck != null) {
            val top = max(a.price, b.price)
            val confirmed = last.close < neck.price
            add("Double Top", "Bearish", if (confirmed) "Confirmed breakdown" else "Developing",
                if (confirmed) 88 else 76,
                "Repeated swing highs cluster near " + price(a.price) + "; neckline " + price(neck.price) + ".",
                neck.price, top, neck.price - (top - neck.price))
        }
    }
    if (lows.size >= 2) {
        val a = lows[lows.lastIndex - 1]; val b = lows.last()
        val neck = pivots.filter { it.high && it.index in a.index..b.index }.maxByOrNull { it.price }
        if (b.index - a.index >= 6 && abs(a.price - b.price) <= max(tolerance * 1.8, last.close * 0.012) && neck != null) {
            val bottom = min(a.price, b.price)
            val confirmed = last.close > neck.price
            add("Double Bottom", "Bullish", if (confirmed) "Confirmed breakout" else "Developing",
                if (confirmed) 88 else 76,
                "Repeated swing lows cluster near " + price(a.price) + "; neckline " + price(neck.price) + ".",
                neck.price, bottom, neck.price + (neck.price - bottom))
        }
    }
    if (highs.size >= 3) {
        val p = highs.takeLast(3); val left = p[0]; val head = p[1]; val right = p[2]
        val neck = pivots.filter { !it.high && it.index in left.index..right.index }.takeLast(2)
        if (head.price > max(left.price, right.price) + tolerance &&
            abs(left.price - right.price) <= max(tolerance * 2.5, head.price * 0.025) &&
            right.index - left.index >= 10 && neck.size == 2) {
            val level = neck.map { it.price }.average()
            val confirmed = last.close < level
            add("Head and Shoulders", "Bearish", if (confirmed) "Confirmed breakdown" else "Developing",
                if (confirmed) 91 else 80, "Three-peak structure; neckline near " + price(level) + ".",
                level, head.price, level - (head.price - level))
        }
    }
    if (lows.size >= 3) {
        val p = lows.takeLast(3); val left = p[0]; val head = p[1]; val right = p[2]
        val neck = pivots.filter { it.high && it.index in left.index..right.index }.takeLast(2)
        if (head.price < min(left.price, right.price) - tolerance &&
            abs(left.price - right.price) <= max(tolerance * 2.5, left.price * 0.025) &&
            right.index - left.index >= 10 && neck.size == 2) {
            val level = neck.map { it.price }.average()
            val confirmed = last.close > level
            add("Inverse Head and Shoulders", "Bullish", if (confirmed) "Confirmed breakout" else "Developing",
                if (confirmed) 91 else 80, "Three-trough structure with a deeper central low; neckline " + price(level) + ".",
                level, head.price, level + (level - head.price))
        }
    }
    if (highs.size >= 3 && lows.size >= 3) {
        val hf = regressionOf(highs.takeLast(4).map { it.index to it.price })
        val lf = regressionOf(lows.takeLast(4).map { it.index to it.price })
        if (hf != null && lf != null) {
            val hNow = hf.second + hf.first * (c.size - 1)
            val lNow = lf.second + lf.first * (c.size - 1)
            val hStart = hf.second + hf.first * max(0, c.size - 30)
            val lStart = lf.second + lf.first * max(0, c.size - 30)
            val narrowing = (hNow - lNow) < (hStart - lStart) * 0.88
            val flatHigh = abs(hf.first) < atr / 30.0
            val flatLow = abs(lf.first) < atr / 30.0
            when {
                narrowing && hf.first < 0.0 && lf.first > 0.0 ->
                    add("Symmetrical Triangle", "Neutral", "Developing", 84, "Lower highs and higher lows converge.", (hNow + lNow) / 2.0, lNow)
                narrowing && hf.first < 0.0 && lf.first < 0.0 ->
                    add("Falling Wedge", "Bullish", "Developing", 80, "Both boundaries slope down and converge.", hNow, lNow)
                narrowing && hf.first > 0.0 && lf.first > 0.0 ->
                    add("Rising Wedge", "Bearish", "Developing", 80, "Both boundaries slope up and converge.", lNow, hNow)
                flatHigh && lf.first > atr / 35.0 ->
                    add("Ascending Triangle", "Bullish", "Developing", 80, "Flat resistance with rising swing lows.", hNow, lNow, hNow + (hNow - lNow))
                hf.first < -atr / 35.0 && flatLow ->
                    add("Descending Triangle", "Bearish", "Developing", 80, "Falling resistance with flat support.", lNow, hNow, lNow - (hNow - lNow))
            }
        }
    }

    val previous = c[c.lastIndex - 1]
    val body = abs(last.close - last.open).coerceAtLeast(1e-9)
    val span = (last.high - last.low).coerceAtLeast(1e-9)
    val upper = last.high - max(last.open, last.close)
    val lower = min(last.open, last.close) - last.low
    if (body / span <= 0.10) add("Doji", "Neutral", "Completed candle signal", 68, "Open and close are nearly equal relative to the candle range.")
    val prior = c.dropLast(1).takeLast(10).map { it.close }
    val priorTrend = if (prior.size >= 6 && prior.last() > prior.first() * 1.015) "Uptrend"
        else if (prior.size >= 6 && prior.last() < prior.first() * 0.985) "Downtrend" else "Sideways"
    if (lower >= body * 2.2 && upper <= body * 0.65) {
        if (priorTrend == "Downtrend") add("Hammer", "Bullish", "Completed candle signal", 76, "Long lower shadow after a measurable decline.")
        if (priorTrend == "Uptrend") add("Hanging Man", "Bearish", "Completed candle signal", 74, "Long lower shadow after a measurable advance.")
    }
    if (upper >= body * 2.2 && lower <= body * 0.65) {
        if (priorTrend == "Downtrend") add("Inverted Hammer", "Bullish", "Completed candle signal", 74, "Long upper shadow after a measurable decline.")
        if (priorTrend == "Uptrend") add("Shooting Star", "Bearish", "Completed candle signal", 76, "Long upper shadow after a measurable advance.")
    }
    if (previous.close < previous.open && last.close > last.open &&
        last.open <= previous.close && last.close >= previous.open)
        add("Bullish Engulfing", "Bullish", "Completed candle signal", 82, "Bullish body engulfs the prior bearish body.")
    if (previous.close > previous.open && last.close < last.open &&
        last.open >= previous.close && last.close <= previous.open)
        add("Bearish Engulfing", "Bearish", "Completed candle signal", 82, "Bearish body engulfs the prior bullish body.")
    return out.distinctBy { it.name }.sortedByDescending { it.geometryScore }
}

fun historicalPatternOdds(bars: List<Bar>, patternName: String, horizonBars: Int = 5): HistoricalOdds {
    val horizon = horizonBars.coerceAtLeast(1)
    if (bars.size < 60 + horizon + 10) return HistoricalOdds(0, 0, null, null, null, null, 60, horizon)
    val returns = ArrayList<Double>()
    val step = max(1, horizon / 2)
    var end = 59
    while (end + horizon < bars.size) {
        if (detectedChartPatterns(bars.subList(end - 59, end + 1)).any { it.name == patternName }) {
            val entry = bars[end].close
            val exit = bars[end + horizon].close
            if (entry > 0.0) returns.add(exit / entry - 1.0)
        }
        end += step
    }
    val sorted = returns.sorted()
    if (sorted.size < 5) return HistoricalOdds(0, returns.size, null, null, null, null, 60, horizon)
    val up = sorted.count { it > 0.0 }
    return HistoricalOdds(sorted.size, returns.size, (up + 1.0) / (sorted.size + 2.0),
        historicalQuantile(sorted, 0.50), historicalQuantile(sorted, 0.10),
        historicalQuantile(sorted, 0.90), 60, horizon)
}

fun aiToolsScreen(initialSymbol: String = ""): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "AI RESEARCH",
        "AI tools",
        "Trendline detection and an evidence-backed stock detective built on real price and volume history."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)
    var symbol = initialSymbol.uppercase()
    var tool = "detective"
    var buildTrendTool: (List<Bar>, Analysis) -> Unit = { _, _ -> }
    var buildDetective: (List<Bar>, Analysis) -> Unit = { _, _ -> }
    var buildPrediction: (List<Bar>, Analysis) -> Unit = { _, _ -> }
    var buildPatterns: (List<Bar>, Analysis) -> Unit = { _, _ -> }

    fun paint() {
        body.innerHTML = ""
        val controls = card("toolbar-card")
        val row = el("div", "toolbar")
        val input = field("Symbol, for example NABIL", "search", symbol)
        row.appendChild(input)
        row.appendChild(actionButton("Run analysis", "primary", "ai") {
            val next = input.value.trim().uppercase()
            if (next.isBlank()) {
                toast("Enter a NEPSE symbol first.", "error")
            } else {
                symbol = next
                paint()
            }
        })
        row.appendChild(segmented(listOf(
            "detective" to "Stock detective",
            "trend" to "Trendlines",
            "prediction" to "Predictions",
            "patterns" to "Chart patterns"
        ), tool) {
            tool = it
            paint()
        })
        controls.appendChild(row)
        body.appendChild(controls)

        if (symbol.isBlank()) {
            body.appendChild(emptyState(
                "Pick a symbol to investigate",
                "The detective studies daily candles, moving averages, RSI, volume and swing structure, then explains what it sees without promising outcomes."
            ))
            return
        }

        val loading = card()
        loading.appendChild(skeleton(180))
        body.appendChild(loading)
        loadHistory(symbol, countback = 500, onData = { bars ->
            loading.remove()
            if (bars.size < 30) {
                body.appendChild(emptyState("Not enough history", "At least 30 daily candles are required for this analysis."))
                return@loadHistory
            }
            val analysis = analyzeBars(bars)
            when (tool) {
                "trend" -> buildTrendTool(bars, analysis)
                "prediction" -> buildPrediction(bars, analysis)
                "patterns" -> buildPatterns(bars, analysis)
                else -> buildDetective(bars, analysis)
            }
        }, onError = { message ->
            loading.remove()
            body.appendChild(errorState(message) { paint() })
        })
    }

    buildTrendTool = { bars, analysis ->
        val panel = card()
        panel.appendChild(cardHead("Trendline detection", symbol + " · " + bars.size + " daily candles"))
        val sample = bars.takeLast(60)
        val closeValues = sample.map { it.close }
        val fit = regressionOf(closeValues.mapIndexed { index, value -> index to value })
        val trendValues = if (fit == null) emptyList() else closeValues.indices.map { fit.second + fit.first * it }
        val chartSeries = ArrayList<Pair<String, List<Double>>>()
        chartSeries.add("Daily close" to closeValues)
        if (trendValues.isNotEmpty()) chartSeries.add("Regression trendline" to trendValues)
        if (analysis.support != null) chartSeries.add("Projected support" to List(closeValues.size) { analysis.support })
        if (analysis.resistance != null) chartSeries.add("Projected resistance" to List(closeValues.size) { analysis.resistance })
        if (chartSeries.size > 1) panel.appendChild(multiLineChart(chartSeries, 260, analysis.last ?: closeValues.last()))
        else panel.appendChild(candleChart(bars, 340))
        val grid = el("div", "kv-grid")
        grid.appendChild(pair("Projected resistance", price(analysis.resistance)))
        grid.appendChild(pair("Projected support", price(analysis.support)))
        grid.appendChild(pair("Last close", price(analysis.last)))
        grid.appendChild(pair("Structure", analysis.pattern))
        grid.appendChild(pair("Trend", analysis.trend))
        grid.appendChild(pair("Regression slope / session", fit?.first?.let { price(it) } ?: "Unavailable"))
        grid.appendChild(pair("Volume confirmation", analysis.volumeRatio?.let { fixed(it, 2) + "× 20-day average" } ?: "Unavailable"))
        panel.appendChild(grid)
        val note = el("p", "muted small", "Trendlines are fitted to the most recent confirmed swing highs and lows. A projection is a reference level, not a breakout signal on its own.")
        panel.appendChild(note)
        body.appendChild(panel)
    }

    buildDetective = { bars, analysis ->
        val panel = card("detective")
        panel.appendChild(cardHead("AI stock detective", symbol + " · evidence-backed read"))
        val head = el("div", "detective-head")
        val score = el("div", "score-ring big")
        score.style.setProperty("--score", analysis.score.toString() + "%")
        score.appendChild(el("strong", "", analysis.score.toString()))
        score.appendChild(el("span", "", "of 100"))
        head.appendChild(score)
        val copy = el("div")
        copy.appendChild(el("div", "eyebrow", "VERDICT"))
        copy.appendChild(el("h2", "score-verdict", verdictFor(analysis)))
        copy.appendChild(el("p", "muted", "Evidence is drawn from the provider's daily OHLCV series. This is a research aid, not investment advice."))
        head.appendChild(copy)
        panel.appendChild(head)

        val evidence = el("div", "evidence-grid")
        evidence.appendChild(evidenceCard("Trend", analysis.trend, analysis.notes.take(2)))
        evidence.appendChild(evidenceCard(
            "Momentum",
            analysis.rsi?.let { "RSI " + fixed(it, 1) } ?: "Unavailable",
            listOfNotNull(
                if ((analysis.rsi ?: 50.0) < 30.0) "Oversold territory" else null,
                if ((analysis.rsi ?: 50.0) > 70.0) "Overbought territory" else null,
                analysis.changePct?.let { "Latest session " + percent(it) }
            )
        ))
        evidence.appendChild(evidenceCard(
            "Volume",
            analysis.volumeRatio?.let { fixed(it, 2) + "×" } ?: "Unavailable",
            listOfNotNull(
                if ((analysis.volumeRatio ?: 0.0) > 1.5) "Above-normal participation" else null,
                if ((analysis.volumeRatio ?: 1.0) < 0.6) "Quiet participation" else null,
                "Compared with the 20-day average"
            )
        ))
        evidence.appendChild(evidenceCard(
            "Range position",
            if (analysis.high52 != null && analysis.low52 != null && analysis.last != null) {
                val span = (analysis.high52 - analysis.low52).coerceAtLeast(0.0001)
                fixed((analysis.last - analysis.low52) / span * 100.0, 0) + "% of 52w range"
            } else "Unavailable",
            listOfNotNull("52w high " + price(analysis.high52), "52w low " + price(analysis.low52))
        ))
        evidence.appendChild(evidenceCard("Support", price(analysis.support), listOf("Projected from recent swing lows")))
        evidence.appendChild(evidenceCard("Resistance", price(analysis.resistance), listOf("Projected from recent swing highs")))
        panel.appendChild(evidence)

        val notes = el("ul", "note-list")
        for (note in analysis.notes) notes.appendChild(el("li", "", note))
        panel.appendChild(notes)

        val risk = el("div", "risk-note")
        risk.appendChild(icon("info", 16))
        risk.appendChild(el("p", "", "Risk check: verify liquidity, corporate actions and broader market context before acting. The model does not know your position size, horizon or risk tolerance."))
        panel.appendChild(risk)

        val actions = el("div", "inline-actions")
        actions.appendChild(actionButton("Open X-Ray", "secondary", "xray") { openSymbol(symbol) })
        actions.appendChild(actionButton("Add alert", "ghost", "alerts") { openAlertDialog(symbol) })
        panel.appendChild(actions)
        body.appendChild(panel)
    }

    buildPrediction = { bars, analysis ->
        val panel = card("detective")
        val odds1 = historicalAnalogueOdds(bars, 1, 40)
        val odds5 = historicalAnalogueOdds(bars, 5, 40)
        val odds20 = historicalAnalogueOdds(bars, 20, 40)
        panel.appendChild(cardHead("Quantix-style historical prediction", symbol + " · 1, 5 and 20 daily-session horizons"))
        val sample = bars.takeLast(60)
        val closes = sample.map { it.close }
        val fit = regressionOf(closes.mapIndexed { index, value -> index to value })
        val trendValues = if (fit == null) emptyList() else closes.indices.map { fit.second + fit.first * it }
        val chartSeries = ArrayList<Pair<String, List<Double>>>()
        chartSeries.add("Daily close" to closes)
        if (trendValues.isNotEmpty()) chartSeries.add("Regression trendline" to trendValues)
        if (analysis.support != null) chartSeries.add("Support" to List(closes.size) { analysis.support })
        if (analysis.resistance != null) chartSeries.add("Resistance" to List(closes.size) { analysis.resistance })
        if (chartSeries.size > 1) panel.appendChild(multiLineChart(chartSeries, 250, analysis.last ?: closes.last()))
        val evidence = el("div", "evidence-grid")
        evidence.appendChild(evidenceCard("Trend", analysis.trend, listOf(analysis.pattern)))
        evidence.appendChild(evidenceCard("Latest close", price(analysis.last), listOf("Verified daily OHLC candles")))
        evidence.appendChild(evidenceCard("Trendline slope", fit?.first?.let { price(it) + " per session" } ?: "Unavailable", listOf("Linear regression over latest " + closes.size + " sessions")))
        evidence.appendChild(evidenceCard("Support / resistance", price(analysis.support) + " / " + price(analysis.resistance), listOf("Projected from confirmed swing lows and highs")))
        panel.appendChild(evidence)
        fun horizonCard(label: String, odds: HistoricalOdds): HTMLElement {
            val probability = card("tool-card")
            probability.appendChild(cardHead(label + " outlook", "Historical nearest-window analogues"))
            if (odds.bullishProbability == null) {
                probability.appendChild(emptyState("Insufficient historical analogues",
                    odds.candidates.toString() + " candidate windows; at least 24 nearest outcomes are required before showing a probability."))
            } else {
                val lastPrice = analysis.last ?: bars.last().close
                val medianPrice = odds.medianReturn?.let { lastPrice * (1.0 + it) }
                val lowerPrice = odds.q10?.let { lastPrice * (1.0 + it) }
                val upperPrice = odds.q90?.let { lastPrice * (1.0 + it) }
                val grid = el("div", "stat-grid")
                grid.appendChild(statTile("BULLISH FREQUENCY", percent(odds.bullishProbability * 100.0), odds.samples.toString() + " nearest analogues", "up"))
                grid.appendChild(statTile("BEARISH FREQUENCY", percent((1.0 - odds.bullishProbability) * 100.0), "Complement of bullish frequency", "down"))
                grid.appendChild(statTile("MEDIAN MOVE", percent((odds.medianReturn ?: 0.0) * 100.0), "Observed historical return"))
                grid.appendChild(statTile("MEDIAN PRICE LEVEL", price(medianPrice), "Based on current close"))
                probability.appendChild(grid)
                probability.appendChild(el("p", "muted small",
                    "Historical 10–90% price range: " + price(lowerPrice) + " to " + price(upperPrice) +
                        ". Sample: " + odds.samples + ". These are observed frequencies, not model confidence or guaranteed future odds."))
            }
            return probability
        }
        panel.appendChild(horizonCard("1-session", odds1))
        panel.appendChild(horizonCard("5-session", odds5))
        panel.appendChild(horizonCard("20-session", odds20))
        panel.appendChild(el("p", "muted small", "The model uses completed daily candles only. It does not fabricate future prices and withholds probabilities when fewer than 24 comparable outcomes are available."))
        body.appendChild(panel)
    }

    buildPatterns = { bars, analysis ->
        val panel = card("detective")
        val patterns = detectedChartPatterns(bars)
        panel.appendChild(cardHead("Automatic chart-pattern detection", symbol + " · " + bars.size + " verified daily candles"))
        panel.appendChild(candleChart(bars, 320))
        val sample = bars.takeLast(60)
        val closes = sample.map { it.close }
        val fit = regressionOf(closes.mapIndexed { index, value -> index to value })
        val trendValues = if (fit == null) emptyList() else closes.indices.map { fit.second + fit.first * it }
        val chartSeries = ArrayList<Pair<String, List<Double>>>()
        chartSeries.add("Daily close" to closes)
        if (trendValues.isNotEmpty()) chartSeries.add("Regression trendline" to trendValues)
        if (analysis.support != null) chartSeries.add("Support" to List(closes.size) { analysis.support })
        if (analysis.resistance != null) chartSeries.add("Resistance" to List(closes.size) { analysis.resistance })
        if (chartSeries.size > 1) panel.appendChild(multiLineChart(chartSeries, 250, analysis.last ?: closes.last()))
        if (patterns.isEmpty()) {
            panel.appendChild(emptyState("No recognised pattern at this time", "The latest confirmed pivots and candle shapes did not match the supported rules. This is a valid result."))
        } else {
            for (pattern in patterns.take(8)) {
                val history = historicalPatternOdds(bars, pattern.name, 5)
                val item = card("evidence")
                item.appendChild(el("h3", "", pattern.name))
                item.appendChild(badge(pattern.direction.uppercase(), if (pattern.direction == "Bullish") "up" else if (pattern.direction == "Bearish") "down" else "neutral"))
                item.appendChild(badge(pattern.status, "neutral"))
                item.appendChild(el("p", "muted", pattern.explanation))
                val values = el("div", "kv-grid")
                values.appendChild(pair("Geometry score", pattern.geometryScore.toString() + " / 100"))
                values.appendChild(pair("Trigger", price(pattern.trigger)))
                values.appendChild(pair("Invalidation", price(pattern.invalidation)))
                values.appendChild(pair("Measured target", price(pattern.measuredTarget)))
                values.appendChild(pair("Historical bullish frequency",
                    history.bullishProbability?.let { percent(it * 100.0) } ?: "Insufficient matches"))
                values.appendChild(pair("Historical pattern samples",
                    if (history.bullishProbability == null) history.candidates.toString() + " candidates; need 5 matches" else history.samples.toString()))
                values.appendChild(pair("Median forward move",
                    history.medianReturn?.let { percent(it * 100.0) } ?: "—"))
                item.appendChild(values)
                panel.appendChild(item)
            }
        }
        panel.appendChild(el("p", "muted small", "Geometry scores are not probabilities. Historical frequencies are shown separately only when at least five prior examples exist. Triggers, invalidation levels and measured targets are conditional reference levels, not guarantees."))
        body.appendChild(panel)
    }

    paint()
    registerRefresh { }
    return root
}

fun evidenceCard(title: String, value: String, bullets: List<String>): HTMLElement {
    val cardNode = el("div", "evidence")
    cardNode.appendChild(el("div", "eyebrow", title.uppercase()))
    cardNode.appendChild(el("div", "evidence-value", value))
    for (bullet in bullets) cardNode.appendChild(el("div", "evidence-line", bullet))
    return cardNode
}
