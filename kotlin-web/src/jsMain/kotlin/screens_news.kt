import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement

private fun newsValue(item: dynamic, vararg keys: String): String =
    text(pick(item, *keys)) ?: ""

private fun openNewsArticle(url: String) {
    if (!url.startsWith("https://")) return
    try {
        window.open(url, "_blank", "noopener,noreferrer")
    } catch (_: Throwable) {
        window.location.href = url
    }
}

private fun newsNotificationCard(): HTMLElement {
    val panel = card("intelligence-card news-notification-card")
    panel.appendChild(cardHead(
        "Get NEPSE news alerts",
        "Choose whether NEPSE Pulse may notify you when fresh market news is available."
    ))
    val status = el("p", "muted small")
    val button = actionButton("Enable news notifications", "primary", "bell") {
        try {
            val nativeApp = window.asDynamic().NP_NATIVE_APP
            if (nativeApp != null && nativeApp != undefined &&
                nativeApp.requestNewsNotificationPermission != null) {
                val result = nativeApp.requestNewsNotificationPermission().toString()
                if (result == "granted") {
                    Store.put("news-notifications", "enabled")
                    status.textContent = "Android notification permission is already granted. News push delivery still needs the server sender to be configured."
                } else {
                    status.textContent = "Android has been asked to show the notification permission prompt. Allow NEPSE Pulse to continue."
                }
            } else {
                val notification = window.asDynamic().Notification
                if (notification == null || notification == undefined) {
                    status.textContent = "Notifications are not supported in this app view. The news feed remains available inside NEPSE Pulse."
                } else {
                    val permission = notification.requestPermission()
                    permission.then({ result: dynamic ->
                        val value = result.toString()
                        if (value == "granted") {
                            Store.put("news-notifications", "enabled")
                            status.textContent = "Notification permission granted. Background push still depends on platform delivery setup."
                        } else {
                            Store.put("news-notifications", "denied")
                            status.textContent = "Notifications were not enabled. You can change this later in your device or browser settings."
                        }
                        null
                    })
                }
            }
        } catch (_: Throwable) {
            status.textContent = "Notification permission is unavailable. News remains available inside NEPSE Pulse."
        }
    }
    if (Store.get("news-notifications") == "enabled") {
        button.textContent = "Notifications enabled"
        button.asDynamic().disabled = true
        status.textContent = "This device has granted notification permission."
    } else if (Store.get("news-notifications") == "denied") {
        status.textContent = "Notifications are currently disabled for this app."
    } else {
        status.textContent = "You will not receive alerts unless you choose Enable. You can continue reading news without enabling them."
    }
    window.addEventListener("np-news-notification-permission", {
        if (Store.get("news-notifications") == "enabled") {
            status.textContent = "Android notification permission granted. News push delivery still needs the server sender to be configured."
        } else {
            status.textContent = "Notifications were not enabled. You can allow them later in Android app settings."
        }
        null
    })
    panel.appendChild(button)
    panel.appendChild(status)
    panel.appendChild(el("p", "muted small", "Background push delivery on Android requires the app's push-notification service to be configured. On Android, this asks for the system notification permission only after the user taps Enable. Background push delivery still requires Firebase/server sender configuration."))
    return panel
}

fun newsScreen(): HTMLElement {
    val root = el("div", "screen")
    root.appendChild(pageHead(
        "NEPAL MARKET NEWS",
        "News & daily brief",
        "Latest market headlines from Nepal's financial publishers, with direct links to original reporting."
    ))
    val body = el("div", "screen-body")
    root.appendChild(body)

    val digest = card("news-digest-card")
    digest.appendChild(cardHead("Daily news brief", "A source-linked roundup; original reporting remains with each publisher."))
    digest.appendChild(loadingState("Collecting latest publisher headlines…"))
    body.appendChild(digest)
    body.appendChild(newsNotificationCard())

    var loadNews: (Boolean) -> Unit = { _ -> }
    val toolbar = card("toolbar-card")
    val toolbarRow = el("div", "toolbar")
    val sourceLabel = el("span", "muted small", "All publishers")
    toolbarRow.appendChild(sourceLabel)
    toolbarRow.appendChild(actionButton("Refresh news", "ghost", "refresh") { loadNews(true) })
    toolbar.appendChild(toolbarRow)
    body.appendChild(toolbar)

    val list = el("div", "news-list")
    body.appendChild(list)

    fun renderNews(payload: dynamic) {
        digest.innerHTML = ""
        val digestData = pick(payload, "digest")
        digest.appendChild(cardHead("Daily news brief", text(pick(digestData, "date")) ?: "Latest available coverage"))
        digest.appendChild(el("div", "news-digest-headline", text(pick(digestData, "headline")) ?: "Latest Nepal market headlines"))
        digest.appendChild(el("p", "muted small", text(pick(digestData, "summary")) ?: "Read publisher articles for complete context."))
        val sources = rowsOf(pick(payload, "sources")).mapNotNull { text(it) }
        digest.appendChild(el("p", "muted small", "Sources: " + if (sources.isEmpty()) "No publisher source confirmed" else sources.joinToString(" · ")))
        val updated = text(pick(payload, "updatedAt")) ?: "—"
        digest.appendChild(el("p", "muted small", "Feed updated " + updated.take(19).replace("T", " ")))

        val items = rowsOf(pick(payload, "items"))
        list.innerHTML = ""
        if (items.isEmpty()) {
            val errors = rowsOf(pick(payload, "errors")).mapNotNull { text(it) }
            val message = if (errors.isNotEmpty()) {
                "The available publisher feeds could not return headlines on this refresh (" + errors.size +
                    " feed errors). Tap Refresh news to try again. No sample headlines are shown."
            } else {
                "No publisher headlines are available right now. Tap Refresh news to check the live feeds again."
            }
            list.appendChild(el("div", "empty-state", message))
            return
        }
        for (item in items) {
            val title = newsValue(item, "title", "headline")
            val url = newsValue(item, "url", "link")
            if (title.isBlank() || url.isBlank()) continue
            val cardNode = card("news-article-card")
            val meta = el("div", "news-article-meta")
            meta.appendChild(el("span", "badge", newsValue(item, "source").ifBlank { "Publisher" }))
            meta.appendChild(el("span", "muted small", newsValue(item, "publishedAt", "date").ifBlank { "Publication date unavailable" }))
            cardNode.appendChild(meta)
            cardNode.appendChild(el("h3", "news-article-title", title))
            val summary = newsValue(item, "summary", "description")
            if (summary.isNotBlank()) cardNode.appendChild(el("p", "muted small", summary.take(260)))
            val open = actionButton("Read original article", "secondary", "external-link") { openNewsArticle(url) }
            cardNode.appendChild(open)
            list.appendChild(cardNode)
        }
    }

    loadNews = { force ->
        if (list.childElementCount == 0) list.appendChild(loadingState("Loading latest Nepal market news…"))
        Http.get("/api/news?limit=60" + if (force) "&refresh=true" else "",
            ttlMs = if (force) 0.0 else 300_000.0,
            force = force,
            timeoutMs = 45_000,
            onData = { payload -> renderNews(payload) },
            onError = { message ->
                digest.innerHTML = ""
                digest.appendChild(cardHead("Daily news brief", "Latest available coverage"))
                digest.appendChild(errorState("News feed unavailable: " + message) { loadNews(true) })
            }
        )
    }

    loadNews(false)
    registerRefresh { loadNews(false) }
    return root
}
