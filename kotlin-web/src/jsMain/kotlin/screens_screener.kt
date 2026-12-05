import org.w3c.dom.HTMLElement

/**
 * Live quote screener. All filters operate on the same current quote snapshot
 * shown in Market Overview; unavailable fields are excluded from numeric
 * filters rather than silently treated as zero.
 */
fun advancedStockScreenerScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "DISCOVER & FILTER",
        "Advanced stock screener",
        "Find NEPSE securities using verified live quote fields. Filters never manufacture missing prices, changes or volume."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)

    var preset = "all"
    var sortBy = "turnover"
    var selectedSector = "all"
    var minChange = ""
    var maxChange = ""
    var minPrice = ""
    var maxPrice = ""
    var minVolume = ""
    var minTurnover = ""
    var query = ""

    val filters = card("screener-filter-card")
    filters.appendChild(cardHead("Build your scan", "Apply filters to the current live market quote snapshot"))
    val search = field("Search symbol or company", "search")
    val minChangeInput = field("Minimum % change", "number")
    val maxChangeInput = field("Maximum % change", "number")
    val minPriceInput = field("Minimum price", "number")
    val maxPriceInput = field("Maximum price", "number")
    val minVolumeInput = field("Minimum volume", "number")
    val minTurnoverInput = field("Minimum turnover (Rs.)", "number")
    for (input in listOf(minChangeInput, maxChangeInput, minPriceInput, maxPriceInput, minVolumeInput, minTurnoverInput)) {
        input.setAttribute("inputmode", "decimal")
    }
    val sectorOptions = ArrayList<Pair<String, String>>()
    sectorOptions.add("all" to "All sectors")
    val knownSectors = (Ctx.sectorNames.values + Ctx.sectors.mapNotNull { text(pick(it, "sector", "name", "index")) }).distinct().sorted()
    for (name in knownSectors) sectorOptions.add(name to name)
    val sectorInput = selectField(sectorOptions, selectedSector) { value -> selectedSector = value }
    val grid = el("div", "screener-filter-grid")
    fun addFilter(label: String, input: HTMLElement) {
        val wrap = el("label", "screener-filter-field")
        wrap.appendChild(el("span", "tool-label", label))
        wrap.appendChild(input)
        grid.appendChild(wrap)
    }
    addFilter("Symbol / company", search)
    addFilter("Sector", sectorInput)
    addFilter("Change % from", minChangeInput)
    addFilter("Change % to", maxChangeInput)
    addFilter("Minimum price (Rs.)", minPriceInput)
    addFilter("Maximum price (Rs.)", maxPriceInput)
    addFilter("Minimum volume", minVolumeInput)
    addFilter("Minimum turnover (Rs.)", minTurnoverInput)
    filters.appendChild(grid)

    val controls = el("div", "screener-controls")
    val presets = el("div", "toolbar-chips")
    for ((key, label) in listOf("all" to "All stocks", "gainers" to "Gainers", "losers" to "Losers", "active" to "Most active")) {
        presets.appendChild(chipButton(label, preset == key) {
            preset = key
            paint()
        })
    }
    controls.appendChild(presets)
    val sortOptions = listOf(
        "turnover" to "Turnover",
        "change" to "% change",
        "price" to "Price",
        "volume" to "Volume",
        "symbol" to "Symbol A–Z"
    )
    val sortInput = selectField(sortOptions, sortBy) { value -> sortBy = value; paint() }
    controls.appendChild(sortInput)
    controls.appendChild(actionButton("Apply filters", "primary", "filter") {
        query = search.value.trim()
        minChange = minChangeInput.value.trim()
        maxChange = maxChangeInput.value.trim()
        minPrice = minPriceInput.value.trim()
        maxPrice = maxPriceInput.value.trim()
        minVolume = minVolumeInput.value.trim()
        minTurnover = minTurnoverInput.value.trim()
        paint()
    })
    controls.appendChild(actionButton("Reset", "ghost", "refresh") {
        preset = "all"
        selectedSector = "all"
        sortBy = "turnover"
        query = ""
        minChange = ""
        maxChange = ""
        minPrice = ""
        maxPrice = ""
        minVolume = ""
        minTurnover = ""
        search.value = ""
        minChangeInput.value = ""
        maxChangeInput.value = ""
        minPriceInput.value = ""
        maxPriceInput.value = ""
        minVolumeInput.value = ""
        minTurnoverInput.value = ""
        paint()
    })
    filters.appendChild(controls)
    body.appendChild(filters)

    val results = card("screener-results-card")
    val count = el("div", "screener-result-count", "Waiting for live quotes…")
    results.appendChild(count)
    val tableHost = el("div")
    results.appendChild(tableHost)
    body.appendChild(results)

    fun paint() {
        tableHost.innerHTML = ""
        val parsedMinChange = num(minChange)
        val parsedMaxChange = num(maxChange)
        val parsedMinPrice = num(minPrice)
        val parsedMaxPrice = num(maxPrice)
        val parsedMinVolume = num(minVolume)
        val parsedMinTurnover = num(minTurnover)

        var rows = Ctx.quotes.filter { quote ->
            val q = query.trim()
            if (q.isNotEmpty() && !quote.symbol.contains(q, true) && !quote.name.contains(q, true)) return@filter false
            if (preset == "gainers" && quote.move != Move.UP) return@filter false
            if (preset == "losers" && quote.move != Move.DOWN) return@filter false
            val sectorName = Ctx.sectorNames[quote.symbol.uppercase()] ?: quote.sector
            if (selectedSector != "all" && !sectorName.equals(selectedSector, true)) return@filter false
            val pct = quote.changePercent
            val ltp = quote.ltp
            val volume = quote.volume
            val turnover = quote.turnover
            if (parsedMinChange != null && (pct == null || pct < parsedMinChange)) return@filter false
            if (parsedMaxChange != null && (pct == null || pct > parsedMaxChange)) return@filter false
            if (parsedMinPrice != null && (ltp == null || ltp < parsedMinPrice)) return@filter false
            if (parsedMaxPrice != null && (ltp == null || ltp > parsedMaxPrice)) return@filter false
            if (parsedMinVolume != null && (volume == null || volume < parsedMinVolume)) return@filter false
            if (parsedMinTurnover != null && (turnover == null || turnover < parsedMinTurnover)) return@filter false
            true
        }
        when (sortBy) {
            "change" -> rows = rows.sortedByDescending { it.changePercent ?: Double.NEGATIVE_INFINITY }
            "price" -> rows = rows.sortedByDescending { it.ltp ?: Double.NEGATIVE_INFINITY }
            "volume" -> rows = rows.sortedByDescending { it.volume ?: Double.NEGATIVE_INFINITY }
            "symbol" -> rows = rows.sortedBy { it.symbol }
            else -> rows = rows.sortedByDescending { it.turnover ?: Double.NEGATIVE_INFINITY }
        }
        if (preset == "active") rows = rows.sortedByDescending { it.turnover ?: it.volume ?: Double.NEGATIVE_INFINITY }
        count.textContent = rows.size.toString() + " matching securities · " + marketStatusLabel()
        if (rows.isEmpty()) {
            tableHost.appendChild(emptyState(
                if (Ctx.quotes.isEmpty()) "Live quotes unavailable" else "No securities match these filters",
                if (Ctx.quotes.isEmpty()) "The market quote feed has not supplied data yet. Refresh when the feed is available."
                else "Try widening the price, change, volume or turnover limits."
            ))
            return
        }
        val table = dataTable(listOf("SYMBOL / COMPANY", "LTP", "CHANGE", "% CHANGE", "VOLUME", "TURNOVER"), setOf(1, 2, 3, 4, 5), wide = true)
        for (quote in rows.take(150)) {
            val tone = quote.tone
            val symbol = el("div", "symbol-cell")
            symbol.appendChild(el("strong", "tone-" + tone, quote.symbol))
            symbol.appendChild(el("small", "", quote.name))
            table.row(listOf(
                symbol,
                el("div", "mono", price(quote.ltp)),
                el("div", "mono tone-" + tone, changePoints(quote.change)),
                el("div", "mono tone-" + tone, percent(quote.changePercent)),
                el("div", "mono", integer(quote.volume)),
                el("div", "mono", rupees(quote.turnover))
            )) { openSymbol(quote.symbol) }
        }
        tableHost.appendChild(table.root.parentElement as HTMLElement)
        if (rows.size > 150) tableHost.appendChild(el("p", "muted small", "Showing the first 150 matches. Refine your filters to narrow the list."))
    }

    loadMarket { _, _ -> paint() }
    registerRefresh { loadMarket(true) { _, _ -> paint() } }
    return root
}
