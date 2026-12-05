import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for the single market-direction and percentage calculation used by
 * every screen. Run with: gradle jsNodeTest
 */
class MarketMathTest {

    private fun quote(
        symbol: String = "NABIL",
        ltp: Double? = null,
        change: Double? = null,
        pct: Double? = null,
        prev: Double? = null
    ) = Quote(
        symbol = symbol,
        name = "Test security",
        ltp = ltp,
        change = change,
        pct = pct,
        open = null,
        high = null,
        low = null,
        prev = prev,
        volume = null,
        turnover = null
    )

    // ------------------------------------------------------------ direction

    @Test
    fun advancingStockIsGreen() {
        assertEquals(Move.UP, quote(ltp = 525.0, prev = 500.0).move)
        assertEquals("up", quote(ltp = 525.0, prev = 500.0).tone)
        assertEquals("up", toneOfStock(2624.95, 2608.78))
    }

    @Test
    fun decliningStockIsRed() {
        assertEquals(Move.DOWN, quote(ltp = 480.0, prev = 500.0).move)
        assertEquals("down", quote(ltp = 480.0, prev = 500.0).tone)
        assertEquals("down", toneOfStock(2608.78, 2624.95))
    }

    @Test
    fun unchangedStockIsBlue() {
        assertEquals(Move.FLAT, quote(ltp = 500.0, prev = 500.0).move)
        assertEquals("flat", quote(ltp = 500.0, prev = 500.0).tone)
    }

    @Test
    fun indexMoveMatchesItsOwnNumbers() {
        // 2,608.78 against a 2,624.95 previous close: -16.17 points, -0.62%.
        val ltp = 2608.78
        val prev = 2624.95
        assertEquals(-16.17, round2(ltp - prev))
        assertEquals(-0.62, round2((ltp - prev) / prev * 100.0))
        assertEquals(Move.DOWN, moveOf(ltp, prev))
    }

    // ------------------------------------------------------------ percentages

    @Test
    fun percentageUsesCurrentPriceAndPreviousClose() {
        val row = quote(ltp = 525.0, prev = 500.0)
        assertEquals(5.0, row.changePercent)
        assertEquals("+5.00%", percent(row.changePercent))
    }

    @Test
    fun percentageIsDerivedWhenProviderOmitsIt() {
        // Provider sent LTP and point change but no percentage field.
        val row = quote(ltp = 495.0, change = -5.0, prev = 500.0)
        assertEquals(-1.0, row.changePercent)
        assertEquals(Move.DOWN, row.move)
    }

    @Test
    fun previousCloseIsReconstructedFromPointChange() {
        // Provider sent LTP and change only: previous close is recovered, not invented.
        val row = quote(ltp = 510.0, change = 10.0)
        assertEquals(500.0, row.previousClose)
        assertEquals(2.0, row.changePercent)
        assertEquals(Move.UP, row.move)
    }

    @Test
    fun missingPreviousCloseShowsNotAvailable() {
        val row = quote(ltp = 510.0)
        assertNull(row.previousClose)
        assertNull(row.changePercent)
        assertEquals(Move.UNKNOWN, row.move)
        assertEquals("unknown", row.tone)
        assertEquals("N/A", percent(row.changePercent))
    }

    @Test
    fun zeroPreviousCloseDoesNotDivideByZero() {
        val row = quote(ltp = 510.0, prev = 0.0)
        assertNull(row.previousClose)
        assertNull(row.changePercent)
        assertEquals(Move.UNKNOWN, row.move)
        assertEquals("N/A", percent(row.changePercent))
    }

    @Test
    fun invalidMarketValuesAreRejected() {
        assertNull(num(Double.NaN))
        assertNull(num(Double.POSITIVE_INFINITY))
        assertNull(num(""))
        assertEquals(null, num("not a number"))
        assertEquals(Move.UNKNOWN, moveOf(null, 100.0))
        assertEquals(Move.UNKNOWN, moveOf(100.0, null))
    }

    // ------------------------------------------------------------ chart ordering

    private fun bar(time: Double, close: Double) = Bar(time, close, close, close, close, 0.0)

    @Test
    fun barsAreSortedChronologically() {
        val unsorted = listOf(bar(3000.0, 3.0), bar(1000.0, 1.0), bar(2000.0, 2.0))
        val ordered = normalizeBars(unsorted)
        assertEquals(listOf(1000.0, 2000.0, 3000.0), ordered.map { it.time })
        assertEquals(listOf(1.0, 2.0, 3.0), ordered.map { it.close })
    }

    @Test
    fun duplicateTimestampsAreCollapsed() {
        val ordered = normalizeBars(listOf(bar(1000.0, 1.0), bar(1000.0, 2.0), bar(2000.0, 3.0)))
        assertEquals(2, ordered.size)
        assertEquals(2.0, ordered.first().close)
    }

    @Test
    fun unreachableTimestampsAndZeroClosesAreDropped() {
        val ordered = normalizeBars(listOf(bar(0.0, 5.0), bar(1000.0, 0.0), bar(2000.0, 7.0)))
        assertEquals(1, ordered.size)
        assertEquals(2000.0, ordered.single().time)
    }

    @Test
    fun decliningIntradaySeriesDescendsAfterOrdering() {
        // Provider returned the session newest-first while the index fell all day.
        val newestFirst = listOf(
            bar(1400.0, 2608.78),
            bar(1200.0, 2612.0),
            bar(1000.0, 2620.0),
            bar(800.0, 2624.95)
        )
        val ordered = normalizeBars(newestFirst)
        assertTrue(ordered.first().close > ordered.last().close)
        assertEquals(2624.95, ordered.first().close)
        assertEquals(2608.78, ordered.last().close)
        assertEquals(Move.DOWN, moveOf(ordered.last().close, ordered.first().close))
    }

    @Test
    fun advancingIntradaySeriesAscendsAfterOrdering() {
        val newestFirst = listOf(bar(1400.0, 3010.0), bar(1000.0, 3000.0))
        val ordered = normalizeBars(newestFirst)
        assertTrue(ordered.last().close > ordered.first().close)
        assertEquals(Move.UP, moveOf(ordered.last().close, ordered.first().close))
    }

    @Test
    fun indexChartRejectsStaleSeriesThatDoesNotEndAtOfficialIndex() {
        val stale = listOf(bar(1000.0, 2624.0), bar(2000.0, 2627.62))
        assertEquals(false, indexSeriesMatchesClose(stale, 2608.78))
    }

    @Test
    fun indexChartAcceptsSeriesEndingAtOfficialIndex() {
        val aligned = listOf(bar(1000.0, 2624.95), bar(2000.0, 2608.78))
        assertEquals(true, indexSeriesMatchesClose(aligned, 2608.78))
    }

    // ------------------------------------------------------------ consistency

    @Test
    fun stockCardAndWatchlistAgree() {
        val card = quote(ltp = 480.0, change = -20.0, pct = -4.0, prev = 500.0)
        val watchlist = quote(symbol = "NABIL", ltp = 480.0, prev = 500.0)
        assertEquals(card.tone, watchlist.tone)
        assertEquals(card.changePercent, watchlist.changePercent)
    }

    private fun round2(value: Double): Double = kotlin.math.round(value * 100.0) / 100.0
}
