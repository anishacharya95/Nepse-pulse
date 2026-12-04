import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import kotlin.js.Promise

private const val API_BASE = "https://nepse-pulse-1.onrender.com"
private var supabaseClient: dynamic = null
private var currentSearch = ""
private var currentSelectedSymbol = ""
private var currentFilterMode = "all"
private var accountExpanded = false
private var authEmailDraft = ""
private var authPasswordDraft = ""
private var authPhoneDraft = ""
private var authOtpDraft = ""
private var authChecked = false
private var authCheckInFlight = false
private var authenticatedUser: dynamic = null

private fun initializeSupabase() {
    val host = window.asDynamic()
    val config = host.NEPSE_PULSE_AUTH
    val library = host.supabase
    if (config != null && config != undefined && library != null && library != undefined) {
        supabaseClient = library.createClient(config.supabaseUrl, config.supabaseAnonKey)
    }
}

private fun oauthRedirect(): String {
    val capacitor = window.asDynamic().Capacitor
    val native = capacitor != null && capacitor != undefined &&
        capacitor.isNativePlatform != null && capacitor.isNativePlatform() == true
    return if (native) "com.nepsepulse.app://login-callback" else window.location.href
}

private fun registerOAuthDeepLink() {
    val app = window.asDynamic().NP_CAP_APP
    if (app == null || app == undefined || supabaseClient == null) return
    app.addListener("appUrlOpen", { event: dynamic ->
        val url = event.url?.toString() ?: ""
        if (url.startsWith("com.nepsepulse.app://login-callback")) {
            (supabaseClient.auth.exchangeCodeForSession(url) as Promise<dynamic>).then { result: dynamic ->
                if (result.error == null) window.location.reload()
                null
            }.catch { _: Throwable -> null }
        }
    })
}

private fun el(tag: String, className: String = "", text: String = ""): HTMLElement {
    val node = document.createElement(tag) as HTMLElement
    node.className = className
    node.textContent = text
    return node
}

private fun number(value: dynamic): Double? {
    if (value == null || value == undefined) return null
    val parsed = value.toString().replace(",", "").toDoubleOrNull()
    return parsed
}

private fun normKey(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }

private fun pick(obj: dynamic, vararg keys: String): dynamic {
    if (obj == null || obj == undefined) return null
    val wanted = keys.map { normKey(it) }.toSet()
    val names = js("Object.keys(obj)") as Array<String>
    for (name in names) {
        if (normKey(name) in wanted) {
            val value = obj[name]
            if (value != null && value != undefined && value.toString().isNotBlank()) return value
        }
    }
    return null
}

private data class VerifiedMove(val amount: Double?, val percent: Double?)

private fun verifiedMove(row: dynamic): VerifiedMove {
    val ltp = number(pick(row, "ltp", "lastTradedPrice", "lastPrice", "currentPrice", "price", "closePrice", "close"))
    val previous = number(pick(row, "previousClose", "previousDayClosePrice", "previousClosingPrice", "prevClose", "prev", "previousPrice", "previousDayClose", "previousDayClosingPrice"))
    if (ltp != null && previous != null && ltp > 0.0 && previous > 0.0) {
        val delta = ltp - previous
        return VerifiedMove(delta, delta / previous * 100.0)
    }
    return VerifiedMove(
        number(pick(row, "change", "pointChange", "changeValue", "priceChange", "difference")),
        number(pick(row, "percentChange", "percentageChange", "changePercent", "perChange", "pChange"))
    )
}

private fun breadth(rows: List<dynamic>): Triple<Int?, Int?, Int?> {
    val seen = mutableSetOf<String>()
    var advancing = 0
    var declining = 0
    var unchanged = 0
    for (row in rows) {
        val symbol = pick(row, "symbol", "stockSymbol", "securitySymbol", "ticker", "scrip", "code", "security_code")
            ?.toString()?.trim()?.uppercase() ?: continue
        if (symbol.isBlank() || !seen.add(symbol)) continue
        val move = verifiedMove(row).amount ?: continue
        when {
            move > 0.0000001 -> advancing++
            move < -0.0000001 -> declining++
            else -> unchanged++
        }
    }
    return if (advancing + declining + unchanged > 0) Triple(advancing, declining, unchanged)
    else Triple(null, null, null)
}

private fun summaryValue(summary: dynamic, vararg labels: String): Double? {
    val entries = rowsOf(summary).ifEmpty {
        if (summary != null && summary != undefined) listOf(summary) else emptyList()
    }
    val targets = labels.map { normKey(it) }
    for (item in entries) {
        val label = pick(item, "detail", "label", "name", "title", "key", "metric")?.toString() ?: continue
        if (targets.any { normKey(label).contains(it) }) {
            val value = number(pick(item, "value", "amount", "count", "total", "val"))
            if (value != null) return value
        }
    }
    return null
}

private fun fmt(value: Double?): String {
    if (value == null) return "—"
    return js("Number(value).toLocaleString('en-IN', { maximumFractionDigits: 2 })") as String
}

private fun fixed(value: Double): String = js("Number(value).toFixed(2)") as String

private fun pct(value: Double?): String =
    if (value == null) "—" else (if (value > 0) "+" else "") + fixed(value) + "%"

private fun rowsOf(value: dynamic): List<dynamic> {
    if (value == null || value == undefined) return emptyList()
    val length = number(value.length)?.toInt() ?: return emptyList()
    return (0 until length).map { value[it] }
}

private fun render(root: HTMLElement, payload: dynamic, search: String = "", selectedSymbol: String = "", filterMode: String = "all") {
    currentSearch = search
    currentSelectedSymbol = selectedSymbol
    currentFilterMode = filterMode
    if (supabaseClient != null && !authChecked && !authCheckInFlight) {
        authCheckInFlight = true
        (supabaseClient.auth.getSession() as Promise<dynamic>).then { sessionResult: dynamic ->
            authenticatedUser = sessionResult.data?.session?.user
            authChecked = true
            authCheckInFlight = false
            render(root, payload, search, selectedSymbol, filterMode)
            null
        }.catch { _: Throwable ->
            authenticatedUser = null
            authChecked = true
            authCheckInFlight = false
            render(root, payload, search, selectedSymbol, filterMode)
            null
        }
    }
    val data = if (payload.data != null && payload.data != undefined) payload.data else payload
    val live = rowsOf(data.live)
    val indexRows = rowsOf(data.index)
    val index = if (indexRows.isNotEmpty()) indexRows.first() else data.index
    val indexValue = number(pick(index, "currentValue", "latest", "current", "value", "indexValue", "close"))
    val indexMove = verifiedMove(index)
    val indexChange = indexMove.amount
    val indexPct = indexMove.percent
    val indexDirection = indexChange ?: indexPct ?: 0.0
    val summary = data.summary
    val marketOpen = data.marketOpen
    val marketLabel = when {
        marketOpen == true -> "MARKET OPEN"
        marketOpen == false -> "MARKET CLOSED"
        else -> "MARKET STATUS"
    }

    root.innerHTML = ""
    val shell = el("main", "shell")
    val header = el("header", "topbar")
    val identity = el("div", "identity")
    identity.appendChild(el("div", "brand-mark", "P"))
    val brandText = el("div", "brand-copy")
    brandText.appendChild(el("div", "brand", "NEPSE PULSE"))
    brandText.appendChild(el("div", "tagline", "NEPAL STOCK MARKET INTELLIGENCE"))
    identity.appendChild(brandText)
    header.appendChild(identity)
    val headerActions = el("div", "header-actions")
    val accountButton = el("button", "account-toggle", "Account")
    headerActions.appendChild(accountButton)
    val state = el("div", "live-state")
    state.appendChild(el("span", "pulse-dot"))
    state.appendChild(el("span", "live-label", if (live.isNotEmpty()) "LIVE DATA" else "CONNECTING"))
    header.appendChild(state)
    header.appendChild(headerActions)
    shell.appendChild(header)

    val accountPanel = el("section", "account-panel")
    if (!authChecked || authenticatedUser == null) {
        shell.classList.add("auth-required")
        accountPanel.classList.add("login-screen")
    }
    accountPanel.style.display = if (authenticatedUser == null || !authChecked || accountExpanded) "block" else "none"
    accountButton.style.display = if (authenticatedUser == null) "none" else "inline-flex"
    accountPanel.appendChild(el("div", "eyebrow", "SUPABASE ACCOUNT"))
    accountPanel.appendChild(el("h2", "", "Sign in to NEPSE Pulse"))
    accountPanel.appendChild(el("p", "account-copy", "Use your existing NEPSE Pulse account to access cloud features."))
    val emailInput = document.createElement("input") as HTMLInputElement
    emailInput.type = "email"
    emailInput.placeholder = "Email address"
    emailInput.autocomplete = "email"
    emailInput.value = authEmailDraft
    emailInput.addEventListener("input", { _ -> authEmailDraft = emailInput.value })
    val passwordInput = document.createElement("input") as HTMLInputElement
    passwordInput.type = "password"
    passwordInput.placeholder = "Password"
    passwordInput.autocomplete = "current-password"
    passwordInput.value = authPasswordDraft
    passwordInput.addEventListener("input", { _ -> authPasswordDraft = passwordInput.value })
    val accountFields = el("div", "account-fields")
    accountFields.appendChild(emailInput)
    accountFields.appendChild(passwordInput)
    accountPanel.appendChild(accountFields)
    val accountStatus = el("div", "account-status", if (supabaseClient == null) "Supabase client is unavailable. Check your connection." else "Checking your session…")
    accountPanel.appendChild(accountStatus)
    fun accountAction(label: String, style: String, action: () -> Unit) {
        val button = el("button", style, label)
        button.addEventListener("click", { _ -> action() })
        accountPanel.appendChild(button)
    }
    accountAction("Sign in", "account-action primary") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val credentials = js("({})")
            credentials.email = emailInput.value.trim()
            credentials.password = passwordInput.value
            (supabaseClient.auth.signInWithPassword(credentials) as Promise<dynamic>).then { result: dynamic ->
                if (result.error != null) {
                    accountStatus.textContent = result.error.message.toString()
                } else {
                    (supabaseClient.auth.getSession() as Promise<dynamic>).then { sessionResult: dynamic ->
                        authenticatedUser = sessionResult.data?.session?.user
                        authChecked = true
                        accountExpanded = false
                        render(root, payload, search, selectedSymbol, filterMode)
                        null
                    }
                    accountStatus.textContent = "Signed in successfully."
                }
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Sign-in failed."
                null
            }
        }
    }
    accountAction("Create account", "account-action") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val credentials = js("({})")
            credentials.email = emailInput.value.trim()
            credentials.password = passwordInput.value
            (supabaseClient.auth.signUp(credentials) as Promise<dynamic>).then { result: dynamic ->
                accountStatus.textContent = if (result.error != null) result.error.message.toString() else "Account request sent. Check your email if confirmation is enabled."
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Sign-up failed."
                null
            }
        }
    }
    accountAction("Continue with Google", "account-action oauth") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val options = js("({})")
            options.provider = "google"
            val oauthOptions = js("({})")
            oauthOptions.redirectTo = oauthRedirect()
            options.options = oauthOptions
            (supabaseClient.auth.signInWithOAuth(options) as Promise<dynamic>).then { result: dynamic ->
                if (result.error != null) accountStatus.textContent = result.error.message.toString()
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Google sign-in failed."
                null
            }
        }
    }
    accountAction("Continue with Facebook", "account-action oauth") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val options = js("({})")
            options.provider = "facebook"
            val oauthOptions = js("({})")
            oauthOptions.redirectTo = window.location.href
            options.options = oauthOptions
            (supabaseClient.auth.signInWithOAuth(options) as Promise<dynamic>).then { result: dynamic ->
                if (result.error != null) accountStatus.textContent = result.error.message.toString()
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Facebook sign-in failed."
                null
            }
        }
    }
    accountAction("Reset password", "account-action") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val options = js("({})")
            options.redirectTo = window.location.href
            (supabaseClient.auth.resetPasswordForEmail(emailInput.value.trim(), options) as Promise<dynamic>).then { result: dynamic ->
                accountStatus.textContent = if (result.error != null) result.error.message.toString() else "Password reset email requested."
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Password reset failed."
                null
            }
        }
    }
    val phoneFields = el("div", "account-fields phone-fields")
    val phoneInput = document.createElement("input") as HTMLInputElement
    phoneInput.type = "tel"
    phoneInput.placeholder = "Phone number with country code"
    phoneInput.value = authPhoneDraft
    phoneInput.addEventListener("input", { _ -> authPhoneDraft = phoneInput.value })
    val otpInput = document.createElement("input") as HTMLInputElement
    otpInput.type = "text"
    otpInput.inputMode = "numeric"
    otpInput.placeholder = "SMS verification code"
    otpInput.value = authOtpDraft
    otpInput.addEventListener("input", { _ -> authOtpDraft = otpInput.value })
    phoneFields.appendChild(phoneInput)
    phoneFields.appendChild(otpInput)
    accountPanel.appendChild(phoneFields)
    accountAction("Send phone code", "account-action") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val credentials = js("({})")
            credentials.phone = phoneInput.value.trim()
            (supabaseClient.auth.signInWithOtp(credentials) as Promise<dynamic>).then { result: dynamic ->
                accountStatus.textContent = if (result.error != null) result.error.message.toString() else "Verification code sent if this phone is enabled."
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Could not send phone code."
                null
            }
        }
    }
    accountAction("Verify phone code", "account-action") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else {
            val credentials = js("({})")
            credentials.phone = phoneInput.value.trim()
            credentials.token = otpInput.value.trim()
            credentials.type = "sms"
            (supabaseClient.auth.verifyOtp(credentials) as Promise<dynamic>).then { result: dynamic ->
                if (result.error != null) {
                    accountStatus.textContent = result.error.message.toString()
                } else {
                    (supabaseClient.auth.getSession() as Promise<dynamic>).then { sessionResult: dynamic ->
                        authenticatedUser = sessionResult.data?.session?.user
                        authChecked = true
                        accountExpanded = false
                        render(root, payload, search, selectedSymbol, filterMode)
                        null
                    }
                    accountStatus.textContent = "Phone sign-in successful."
                }
                null
            }.catch { error: Throwable ->
                accountStatus.textContent = error.message ?: "Phone verification failed."
                null
            }
        }
    }
    accountAction("Sign out", "account-action") {
        if (supabaseClient == null) accountStatus.textContent = "Supabase is not configured."
        else (supabaseClient.auth.signOut() as Promise<dynamic>).then { _: dynamic ->
            authenticatedUser = null
            authChecked = true
            accountExpanded = true
            render(root, payload, search, selectedSymbol, filterMode)
            null
        }.catch { error: Throwable ->
            accountStatus.textContent = error.message ?: "Sign-out failed."
            null
        }
    }
    val cloudWatchlist = el("div", "cloud-watchlist")
    cloudWatchlist.appendChild(el("div", "eyebrow", "YOUR CLOUD WATCHLIST"))
    cloudWatchlist.appendChild(el("div", "watchlist-items", "Sign in to load your saved symbols."))
    accountPanel.appendChild(cloudWatchlist)
    accountButton.addEventListener("click", { _ ->
        accountExpanded = !accountExpanded
        accountPanel.style.display = if (accountExpanded) "block" else "none"
    })
    accountStatus.textContent = when {
        supabaseClient == null -> "Supabase is unavailable. Check auth-config.js and network access."
        !authChecked -> "Checking your session…"
        authenticatedUser == null -> "Sign in to continue to NEPSE Pulse."
        else -> "Signed in as " + (authenticatedUser.email?.toString() ?: "your account")
    }
    shell.appendChild(accountPanel)

    // Never render market content until Supabase has confirmed an authenticated session.
    if (!authChecked || authenticatedUser == null) {
        root.appendChild(shell)
        return
    }

    (supabaseClient.from("watchlists").select("symbol").order("symbol") as Promise<dynamic>).then { watchResult: dynamic ->
        val items = cloudWatchlist.querySelector(".watchlist-items") as? HTMLElement
        if (items != null) {
            items.textContent = ""
            val symbols = rowsOf(watchResult.data).mapNotNull { pick(it, "symbol")?.toString() }
            if (symbols.isEmpty()) items.textContent = "No saved symbols yet."
            else symbols.forEach { symbol -> items.appendChild(el("span", "watchlist-symbol", symbol)) }
        }
        null
    }.catch { error: Throwable ->
        val items = cloudWatchlist.querySelector(".watchlist-items") as? HTMLElement
        if (items != null) items.textContent = error.message ?: "Could not load watchlist."
        null
    }

    val hero = el("section", "hero")
    val heroCopy = el("div", "hero-copy")
    heroCopy.appendChild(el("div", "eyebrow", "MARKET OVERVIEW  /  NEPAL"))
    heroCopy.appendChild(el("h1", "", "Your market.\nIn focus."))
    heroCopy.appendChild(el("p", "subhead", "A clearer view of NEPSE — live market activity, stock movements and the signals behind them."))
    hero.appendChild(heroCopy)
    val indexCard = el("div", "index-card")
    indexCard.appendChild(el("div", "card-kicker", "NEPSE INDEX"))
    indexCard.appendChild(el("div", "index-value", fmt(indexValue)))
    val change = el("div", if (indexDirection >= 0.0) "positive index-change" else "negative index-change",
        (if ((indexChange ?: 0.0) > 0) "+" else "") + (indexChange?.let { fixed(it) } ?: "—") + "  ·  " + pct(indexPct))
    indexCard.appendChild(change)
    indexCard.appendChild(el("div", "market-state", marketLabel))
    hero.appendChild(indexCard)
    shell.appendChild(hero)

    val metrics = el("section", "metric-grid")
    fun metric(label: String, value: String, detail: String, tone: String = "") {
        val card = el("article", "metric-card $tone")
        card.appendChild(el("div", "metric-label", label))
        card.appendChild(el("div", "metric-value", value))
        card.appendChild(el("div", "metric-detail", detail))
        metrics.appendChild(card)
    }
    metric("MARKET MOVERS", live.size.toString(), "Live symbols received")
    val breadthCounts = breadth(live)
    val verifiedTotal = (breadthCounts.first ?: 0) + (breadthCounts.second ?: 0) + (breadthCounts.third ?: 0)
    metric("ADVANCING", breadthCounts.first?.toString() ?: "—", if (verifiedTotal > 0) "Verified session securities" else "No verified price pairs", "positive")
    metric("DECLINING", breadthCounts.second?.toString() ?: "—", if (verifiedTotal > 0) "Verified session securities" else "No verified price pairs", "negative")
    metric("UNCHANGED", breadthCounts.third?.toString() ?: "—", if (verifiedTotal > 0) "$verifiedTotal verified securities" else "No verified price pairs")
    val turnover = number(pick(summary, "totalTurnover", "turnover", "totalAmount"))
        ?: summaryValue(summary, "turnover", "total traded amount")
    metric("TURNOVER", turnover?.let { "Rs. " + fmt(it) } ?: "—", "Provider-reported session value")
    shell.appendChild(metrics)

    val movers = el("section", "movers-grid")
    fun moverPanel(title: String, items: List<dynamic>, positive: Boolean) {
        val panel = el("article", "mover-panel")
        panel.appendChild(el("div", "eyebrow", if (positive) "TOP GAINERS" else "TOP LOSERS"))
        panel.appendChild(el("h3", "", title))
        if (items.isEmpty()) {
            panel.appendChild(el("div", "mover-empty", "No verified mover list in this response"))
        } else {
            items.take(5).forEach { item ->
                val symbol = pick(item, "symbol", "stockSymbol", "securitySymbol", "ticker", "code")?.toString() ?: "—"
                val company = pick(item, "company", "companyName", "name", "securityName")?.toString() ?: ""
                val last = number(pick(item, "ltp", "lastTradedPrice", "close", "price", "currentPrice"))
                val rawPercent = verifiedMove(item).percent
                val changePercent = if (positive) rawPercent?.let { kotlin.math.abs(it) } else rawPercent?.let { -kotlin.math.abs(it) }
                val line = el("div", "mover-line")
                val left = el("div", "mover-name")
                left.appendChild(el("strong", "", symbol))
                left.appendChild(el("small", "", company))
                line.appendChild(left)
                val right = el("div", "mover-quote")
                right.appendChild(el("strong", "", last?.let { fmt(it) } ?: "—"))
                right.appendChild(el("small", if (positive) "positive" else "negative", pct(changePercent)))
                line.appendChild(right)
                panel.appendChild(line)
            }
        }
        movers.appendChild(panel)
    }
    moverPanel("Stocks gaining today", rowsOf(data.gainers), true)
    moverPanel("Stocks declining today", rowsOf(data.losers), false)
    shell.appendChild(movers)

    // Rankings stay visible after close and use the last available session snapshot.
    fun rankingRows(vararg keys: String): List<dynamic> {
        for (key in keys) {
            val rows = rowsOf(data[key])
            if (rows.isNotEmpty()) return rows
        }
        return emptyList()
    }
    fun activityPanel(title: String, subtitle: String, rows: List<dynamic>, keys: Array<String>) {
        val panel = el("article", "mover-panel")
        panel.appendChild(el("div", "eyebrow", title.uppercase()))
        panel.appendChild(el("p", "metric-detail", subtitle))
        if (rows.isEmpty()) panel.appendChild(el("div", "mover-empty", "Not reported in the latest provider snapshot."))
        else rows.take(5).forEach { item ->
            val symbol = pick(item, "symbol", "stockSymbol", "securitySymbol", "ticker", "code")?.toString() ?: "—"
            val company = pick(item, "company", "companyName", "name", "securityName")?.toString() ?: ""
            val metricValue = number(pick(item, *keys))
            val line = el("div", "mover-line")
            val left = el("div", "mover-name")
            left.appendChild(el("strong", "", symbol))
            left.appendChild(el("small", "", company))
            line.appendChild(left)
            line.appendChild(el("strong", "mover-quote", fmt(metricValue)))
            panel.appendChild(line)
        }
        shell.appendChild(panel)
    }
    val volumeRows = rankingRows("topVolume", "volumeLeaders", "mostActiveByVolume", "top_volume")
        .ifEmpty { live.filter { number(pick(it, "volume", "tradedShares", "quantity", "totalTradedQuantity")) != null }
            .sortedByDescending { number(pick(it, "volume", "tradedShares", "quantity", "totalTradedQuantity")) ?: 0.0 } }
    val transactionRows = rankingRows("topTransactions", "transactionLeaders", "mostActiveByTransactions", "top_transactions")
        .ifEmpty { live.filter { number(pick(it, "transactions", "totalTrades", "tradeCount", "numberOfTrades", "trades")) != null }
            .sortedByDescending { number(pick(it, "transactions", "totalTrades", "tradeCount", "numberOfTrades", "trades")) ?: 0.0 } }
    activityPanel("Top volume", "Most traded shares · latest available session", volumeRows,
        arrayOf("volume", "tradedShares", "quantity", "totalTradedQuantity"))
    activityPanel("Top transactions", "Most trade executions · latest available session", transactionRows,
        arrayOf("transactions", "totalTrades", "tradeCount", "numberOfTrades", "trades"))

    val sectionHead = el("div", "section-head")
    val sectionTitle = el("div")
    sectionTitle.appendChild(el("div", "eyebrow", "MARKET WATCH"))
    sectionTitle.appendChild(el("h2", "", "Live market"))
    sectionHead.appendChild(sectionTitle)
    val filters = el("div", "market-filters")
    listOf("all" to "All", "gainers" to "Gainers", "losers" to "Losers").forEach { (mode, label) ->
        val chip = el("button", if (filterMode == mode) "filter-chip active" else "filter-chip", label)
        chip.addEventListener("click", { _ -> render(root, payload, search, selectedSymbol, mode) })
        filters.appendChild(chip)
    }
    sectionHead.appendChild(filters)
    val searchWrap = el("label", "search-wrap")
    val searchInput = document.createElement("input") as HTMLInputElement
    searchInput.type = "search"
    searchInput.placeholder = "Search symbol or company"
    searchInput.value = search
    searchWrap.appendChild(searchInput)
    sectionHead.appendChild(searchWrap)
    shell.appendChild(sectionHead)

    val tableCard = el("section", "table-card")
    val table = el("div", "market-table")
    val tableHeader = el("div", "table-row table-header")
    listOf("SYMBOL / COMPANY", "LTP", "CHANGE", "% CHANGE", "VOLUME").forEach {
        tableHeader.appendChild(el("div", "table-cell", it))
    }
    table.appendChild(tableHeader)
    val moverSymbols = when (filterMode) {
        "gainers" -> rowsOf(data.gainers).mapNotNull { pick(it, "symbol", "stockSymbol", "ticker", "code")?.toString()?.uppercase() }.toSet()
        "losers" -> rowsOf(data.losers).mapNotNull { pick(it, "symbol", "stockSymbol", "ticker", "code")?.toString()?.uppercase() }.toSet()
        else -> emptySet()
    }
    val filtered = live.filter { row ->
        val symbol = pick(row, "symbol", "stockSymbol", "ticker", "code")?.toString() ?: ""
        val company = pick(row, "company", "companyName", "name", "securityName")?.toString() ?: ""
        val matchesSearch = (symbol + " " + company).contains(search, ignoreCase = true)
        val matchesFilter = filterMode == "all" || symbol.uppercase() in moverSymbols
        matchesSearch && matchesFilter
    }.take(60)
    filtered.forEach { row ->
        val symbol = pick(row, "symbol", "stockSymbol", "ticker", "code")?.toString() ?: "—"
        val company = pick(row, "company", "companyName", "name", "securityName")?.toString() ?: ""
        val ltp = number(pick(row, "ltp", "lastTradedPrice", "close", "price"))
        val move = verifiedMove(row)
        val delta = move.amount
        val rawChangePct = move.percent
        val changePct = when (filterMode) {
            "gainers" -> rawChangePct?.let { kotlin.math.abs(it) }
            "losers" -> rawChangePct?.let { -kotlin.math.abs(it) }
            else -> rawChangePct
        }
        val volume = number(pick(row, "volume", "tradedShares", "quantity"))
        val rowNode = el("div", "table-row")
        val nameCell = el("div", "table-cell stock-name")
        nameCell.appendChild(el("strong", "", symbol))
        nameCell.appendChild(el("small", "", company))
        rowNode.appendChild(nameCell)
        rowNode.appendChild(el("div", "table-cell numeric", fmt(ltp)))
        rowNode.appendChild(el("div", "table-cell numeric " + if ((delta ?: 0.0) >= 0) "positive" else "negative",
            delta?.let { (if (it > 0) "+" else "") + fixed(it) } ?: "—"))
        rowNode.appendChild(el("div", "table-cell numeric " + if ((changePct ?: 0.0) >= 0) "positive" else "negative", pct(changePct)))
        rowNode.appendChild(el("div", "table-cell numeric", fmt(volume)))
        rowNode.addEventListener("click", { _ -> render(root, payload, search, symbol, filterMode) })
        rowNode.setAttribute("role", "button")
        rowNode.setAttribute("tabindex", "0")
        table.appendChild(rowNode)
    }
    if (filtered.isEmpty()) table.appendChild(el("div", "empty-state", if (live.isEmpty()) "Market data is not available yet. Retrying automatically…" else "No symbols match your search."))
    tableCard.appendChild(table)
    shell.appendChild(tableCard)

    if (selectedSymbol.isNotBlank()) {
        val selected = live.firstOrNull { row ->
            pick(row, "symbol", "stockSymbol", "ticker", "code")?.toString()?.equals(selectedSymbol, true) == true
        }
        if (selected != null) {
            val detail = el("section", "stock-detail")
            val detailHead = el("div", "stock-detail-head")
            val title = el("div")
            title.appendChild(el("div", "eyebrow", "STOCK X-RAY"))
            title.appendChild(el("h2", "", pick(selected, "symbol", "stockSymbol", "ticker", "code")?.toString() ?: selectedSymbol))
            title.appendChild(el("p", "stock-company", pick(selected, "company", "companyName", "name", "securityName")?.toString() ?: "Company details from live feed"))
            detailHead.appendChild(title)
            val watchlistWrap = el("div", "watchlist-action-wrap")
            val watchlistButton = el("button", "watchlist-add", "☆ Add to cloud watchlist")
            val watchlistStatus = el("div", "watchlist-status")
            watchlistButton.addEventListener("click", { _ ->
                if (supabaseClient == null) {
                    watchlistStatus.textContent = "Sign in to sync your watchlist."
                } else {
                    (supabaseClient.auth.getSession() as Promise<dynamic>).then { sessionResult: dynamic ->
                        val user = sessionResult.data?.session?.user
                        if (user == null) {
                            watchlistStatus.textContent = "Sign in to sync your watchlist."
                        } else {
                            val record = js("({})")
                            record.user_id = user.id
                            record.symbol = selectedSymbol
                            val options = js("({ onConflict: 'user_id,symbol' })")
                            (supabaseClient.from("watchlists").upsert(record, options) as Promise<dynamic>).then { result: dynamic ->
                                watchlistStatus.textContent = if (result.error != null) result.error.message.toString() else "Saved to your cloud watchlist."
                                null
                            }.catch { error: Throwable ->
                                watchlistStatus.textContent = error.message ?: "Could not save watchlist item."
                                null
                            }
                        }
                        null
                    }.catch { error: Throwable ->
                        watchlistStatus.textContent = error.message ?: "Could not check your session."
                        null
                    }
                }
            })
            watchlistWrap.appendChild(watchlistButton)
            watchlistWrap.appendChild(watchlistStatus)
            detailHead.appendChild(watchlistWrap)
            val closeButton = el("button", "detail-close", "Close")
            closeButton.addEventListener("click", { _ -> render(root, payload, search, "", filterMode) })
            detailHead.appendChild(closeButton)
            detail.appendChild(detailHead)

            val fields = listOf(
                "LAST TRADED PRICE" to pick(selected, "ltp", "lastTradedPrice", "close", "price"),
                "POINT CHANGE" to pick(selected, "change", "pointChange", "changeValue"),
                "PERCENT CHANGE" to pick(selected, "percentChange", "percentageChange", "changePercent", "perChange"),
                "OPEN" to pick(selected, "open", "openPrice"),
                "HIGH" to pick(selected, "high", "highPrice"),
                "LOW" to pick(selected, "low", "lowPrice"),
                "PREVIOUS CLOSE" to pick(selected, "previousClose", "previousDayClosePrice", "prevClose"),
                "VOLUME" to pick(selected, "volume", "tradedShares", "quantity"),
                "TURNOVER" to pick(selected, "turnover", "totalTradedAmount", "amount"),
                "TRADES" to pick(selected, "trades", "totalTrades", "numberOfTrades")
            )
            val fieldGrid = el("div", "stock-detail-grid")
            fields.forEach { (label, value) ->
                val cell = el("div", "detail-field")
                cell.appendChild(el("div", "metric-label", label))
                val numeric = number(value)
                val display = if (numeric != null) fmt(numeric) else value?.toString() ?: "—"
                cell.appendChild(el("div", "detail-value", display))
                fieldGrid.appendChild(cell)
            }
            detail.appendChild(fieldGrid)

            val chartTitle = el("div", "chart-heading")
            chartTitle.appendChild(el("div", "eyebrow", "TRADINGVIEW CHART"))
            chartTitle.appendChild(el("h3", "", "Price history · Daily"))
            detail.appendChild(chartTitle)
            val chartFrame = document.createElement("iframe")
            chartFrame.setAttribute("title", "TradingView chart for $selectedSymbol")
            chartFrame.setAttribute("loading", "lazy")
            chartFrame.setAttribute("allowtransparency", "true")
            chartFrame.setAttribute("frameborder", "0")
            chartFrame.setAttribute("src", "https://www.tradingview.com/widgetembed/?symbol=NEPSE%3A$selectedSymbol&interval=D&theme=dark&style=1&locale=en&hide_top_toolbar=false&hide_side_toolbar=true&allow_symbol_change=true&save_image=false&calendar=false&support_host=https%3A%2F%2Fwww.tradingview.com")
            chartFrame.className = "tradingview-frame"
            detail.appendChild(chartFrame)
            addHistoricalAnalysis(detail, selectedSymbol)
            shell.appendChild(detail)
        }
    }

    val footer = el("footer", "footer")
    footer.appendChild(el("span", "", "NEPSE PULSE  ·  MARKET DATA PROVIDED BY CONNECTED FEEDS"))
    footer.appendChild(el("span", "", "Auto refresh: 30 seconds"))
    val policyLinks = el("div", "policy-links")
    val privacyLink = document.createElement("a") as HTMLElement
    privacyLink.textContent = "Privacy Policy"
    privacyLink.setAttribute("href", "privacy-policy.html")
    val deletionLink = document.createElement("a") as HTMLElement
    deletionLink.textContent = "Account deletion"
    deletionLink.setAttribute("href", "delete-account.html")
    policyLinks.appendChild(privacyLink)
    policyLinks.appendChild(deletionLink)
    footer.appendChild(policyLinks)
    shell.appendChild(footer)
    root.appendChild(shell)

    searchInput.addEventListener("input", { _ -> render(root, payload, searchInput.value, selectedSymbol, filterMode) })
}

private fun addHistoricalAnalysis(detail: HTMLElement, symbol: String) {
    val panel = el("section", "stock-detail")
    panel.appendChild(el("div", "eyebrow", "QUANTIX-STYLE TECHNICAL OUTLOOK"))
    panel.appendChild(el("h3", "", "Historical pattern & probability analysis"))
    panel.appendChild(el("p", "metric-detail", "Uses this security's own published daily candles. Historical frequencies are not guarantees."))
    val status = el("div", "mover-empty", "Loading verified daily history…")
    panel.appendChild(status)
    detail.appendChild(panel)
    val safeSymbol = js("encodeURIComponent(symbol)") as String
    val url = "$API_BASE/api/history/security/$safeSymbol"
    val request = js("window.fetch(url, { cache: 'no-store', headers: { 'Accept': 'application/json' } })") as Promise<dynamic>
    request.then { response: dynamic ->
        if (response.ok != true) throw IllegalStateException("History endpoint HTTP " + response.status.toString())
        response.json() as Promise<dynamic>
    }.then { payload: dynamic ->
        val body = if (payload.data != null && payload.data != undefined) payload.data else payload
        val raw = rowsOf(body.candles).ifEmpty { rowsOf(body.history) }.ifEmpty { rowsOf(body.results) }.ifEmpty { rowsOf(body) }
        val closes = raw.mapNotNull { number(pick(it, "close", "closingPrice", "closePrice", "ltp", "price")) }.filter { it.isFinite() && it > 0.0 }
        if (closes.size < 25) {
            status.textContent = "Not enough verified daily candles for statistical analysis. Need 25; received " + closes.size
        } else {
            val recent = closes.takeLast(20)
            val latest = recent.last()
            val average = recent.average()
            val xMean = (0 until recent.size).average()
            val yMean = recent.average()
            var numerator = 0.0
            var denominator = 0.0
            recent.forEachIndexed { i, value ->
                numerator += (i - xMean) * (value - yMean)
                denominator += (i - xMean) * (i - xMean)
            }
            val slope = if (denominator > 0.0) numerator / denominator else 0.0
            val returns = (1 until closes.size).map { i -> closes[i] / closes[i - 1] - 1.0 }
            val windows = (0 until closes.size - 5).map { i -> closes[i + 5] / closes[i] - 1.0 }
            val bullish = windows.count { it > 0.0 }.toDouble() / windows.size
            val bearish = windows.count { it < 0.0 }.toDouble() / windows.size
            val meanReturn = returns.average()
            val variance = returns.map { (it - meanReturn) * (it - meanReturn) }.average()
            val band = latest * kotlin.math.sqrt(variance.coerceAtLeast(0.0)) * kotlin.math.sqrt(5.0) * 1.96
            val trend = when { latest > average && slope > 0.0 -> "Bullish"; latest < average && slope < 0.0 -> "Bearish"; else -> "Sideways / mixed" }
            status.textContent = ""
            val stats = listOf(
                "Trend (20 sessions)" to trend,
                "Latest close" to fmt(latest),
                "20-session moving average" to fmt(average),
                "Linear trendline slope / session" to fmt(slope),
                "20-session support estimate" to fmt(recent.minOrNull() ?: latest),
                "20-session resistance estimate" to fmt(recent.maxOrNull() ?: latest),
                "Bullish 5-session historical frequency" to pct(bullish * 100.0),
                "Bearish 5-session historical frequency" to pct(bearish * 100.0),
                "Illustrative 95% volatility range" to (fmt((latest - band).coerceAtLeast(0.0)) + " – " + fmt(latest + band)),
                "Historical sample" to (windows.size.toString() + " overlapping 5-session outcomes")
            )
            stats.forEach { (label, value) ->
                val row = el("div", "mover-line")
                row.appendChild(el("small", "mover-name", label))
                row.appendChild(el("strong", "mover-quote", value))
                status.appendChild(row)
            }
            status.appendChild(el("p", "metric-detail", "Probability values are observed historical frequencies, not AI confidence or guaranteed future outcomes. Trendline and levels are descriptive estimates."))
        }
        null
    }.catch { error: Throwable ->
        status.textContent = "Historical analysis unavailable: " + (error.message ?: "provider did not return candle data")
        null
    }
}
private fun showError(root: HTMLElement, message: String) {
    root.innerHTML = ""
    val shell = el("main", "shell")
    shell.appendChild(el("div", "brand", "NEPSE PULSE"))
    val panel = el("section", "error-panel")
    panel.appendChild(el("h1", "", "Connecting to the market"))
    panel.appendChild(el("p", "", "The Render market service did not return data. The app will retry automatically."))
    panel.appendChild(el("small", "", message))
    shell.appendChild(panel)
    root.appendChild(shell)
}

private fun refresh(root: HTMLElement) {
    val url = "$API_BASE/api/market?force=true"
    val request = js("window.fetch(url, { cache: 'no-store', headers: { 'Accept': 'application/json' } })") as Promise<dynamic>
    request.then { response: dynamic ->
        if (response.ok != true) throw IllegalStateException("Market API HTTP " + response.status.toString())
        response.json() as Promise<dynamic>
    }.then { payload: dynamic ->
        if (payload.ok == false) throw IllegalStateException(pick(payload, "error")?.toString() ?: "Market service returned an error")
        val data = if (payload.data != null && payload.data != undefined) payload.data else payload
        val storage = window.asDynamic().localStorage
        val cacheKey = "nepse-pulse-kotlin-last-complete-session-v1"
        val currentRows = rowsOf(data.live)
        if (currentRows.isNotEmpty()) {
            // Persist the last complete market snapshot locally so activity
            // rankings remain available after the exchange closes.
            storage.setItem(cacheKey, js("JSON.stringify(data)") as String)
        } else if (data.marketOpen == false) {
            val cached = storage.getItem(cacheKey)
            if (cached != null && cached != undefined) {
                val previous = js("JSON.parse(cached)")
                if (rowsOf(previous.live).isNotEmpty()) {
                    data.live = previous.live
                    if (rowsOf(data.gainers).isEmpty()) data.gainers = previous.gainers
                    if (rowsOf(data.losers).isEmpty()) data.losers = previous.losers
                    if (rowsOf(data.topVolume).isEmpty()) data.topVolume = previous.topVolume
                    if (rowsOf(data.topTransactions).isEmpty()) data.topTransactions = previous.topTransactions
                    data.sessionSnapshotSource = "device-cache"
                }
            }
        }
        render(root, payload, currentSearch, currentSelectedSymbol, currentFilterMode)
        null
    }.catch { error: Throwable ->
        showError(root, error.message ?: "Network error")
        null
    }
}

fun main() {
    initializeSupabase()
    registerOAuthDeepLink()
    val root = document.getElementById("app") as? HTMLElement ?: return
    refresh(root)
    window.setInterval({ refresh(root) }, 30000)
}
