package com.kurogane.dividend.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

class CloudflareMarketRepositoryTest {
    @Test fun monthlyPriceUnverifiedMarkerClearsOnlyExplicitlyInvalidatedMonth() = runBlocking {
        val prior = mapOf(
            "2024-12" to CloudflareMonthlyPrice("2024-12", "2024-12-30", 100.0),
            "2025-12" to CloudflareMonthlyPrice("2025-12", "2025-12-30", 124.0)
        )
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"items":[{"code":"7203","prices":[]}]}"""),
            Connection(200, """{"items":[{"code":"7203","prices":[{"month":"2025-12","date":"2025-12-30","close":null,"verification_status":"unverified"}]}]}"""),
            Connection(200, """{"items":[{"code":"7203","prices":[{"month":"2025-12","date":"2025-12-30","close":130,"verification_status":"verified"}]}]}""")
        ), urls)
        val requested = listOf("2024-12", "2025-12")
        val empty = repo.fetchMonthlyPriceHistory(listOf("7203"), requested).single()
        assertEquals(prior, mergeMonthlyPriceCache(prior, empty.prices.associateBy { it.month }, empty.unverifiedMonths))

        val invalid = repo.fetchMonthlyPriceHistory(listOf("7203"), requested).single()
        assertTrue(invalid.prices.isEmpty())
        assertEquals(setOf("2025-12"), invalid.unverifiedMonths)
        val removed = mergeMonthlyPriceCache(prior, invalid.prices.associateBy { it.month }, invalid.unverifiedMonths)
        assertEquals(setOf("2024-12"), removed.keys)

        val corrected = repo.fetchMonthlyPriceHistory(listOf("7203"), requested).single()
        assertTrue(corrected.unverifiedMonths.isEmpty())
        assertEquals(130.0, mergeMonthlyPriceCache(removed, corrected.prices.associateBy { it.month }, corrected.unverifiedMonths)["2025-12"]!!.close, 0.0)
        assertEquals(3, urls.size)
    }

    @Test fun monthlyReferencePricesRequireVerificationAndValidSameMonthDate() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(200, """{"items":[{"code":"7203","prices":[
            {"month":"2026-06","date":"2026-06-30","close":80},
            {"month":"2026-07","date":"2026-07-31","close":100,"verification_status":"verified"},
            {"month":"2026-08","date":"2026-08-31","close":null,"verification_status":"unverified"},
            {"month":"2026-09","date":"2026-09-31","close":140,"verification_status":"verified"},
            {"month":"2026-10","date":"2026-11-30","close":160,"verification_status":"verified"},
            {"month":"2026-12","date":"2026-12-30","close":180}
        ]}]}""")), urls)
        val rows = repo.fetchMonthlyPriceHistory(listOf("7203"),
            listOf("2026-06", "2026-07", "2026-08", "2026-09", "2026-10", "2026-12")).single()
        assertEquals(listOf("2026-07", "2026-12"), rows.prices.map { it.month })
        assertTrue(rows.prices.first().verifiedReferenceMonth)
        assertFalse(rows.prices.last().verifiedReferenceMonth)
        assertEquals(setOf("2026-08"), rows.unverifiedMonths)
    }

    @Test fun searchQuoteCacheExpiresAndPreservesDividendStatus() {
        var now = 0L
        val cache = SearchQuoteCache(nowMillis = { now }, maxEntries = 2)
        val quoted = CloudflareSearchQuote(3000.0, 3.0, 90.0, quoteDate = "2026-11-03")
        val unknown = CloudflareSearchQuote(1200.0, null, null, false, true)
        val noDividend = CloudflareSearchQuote(500.0, 0.0, 0.0, true, true)
        cache.put(mapOf("7203" to quoted, "8306" to unknown))
        assertEquals(quoted, cache.get(listOf(" 7203 "))["7203"])
        cache.put(mapOf("9999" to noDividend))
        assertTrue(cache.get(listOf("8306")).isEmpty())
        assertEquals(noDividend, cache.get(listOf("9999"))["9999"])
        now = 86_399_999
        assertEquals(quoted, cache.get(listOf("7203"))["7203"])
        now = 86_400_000
        assertTrue(cache.get(listOf("7203", "9999")).isEmpty())
    }

    @Test fun cachedSearchQuotesOnlyRequestMissingSymbols() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"items":[{"code":"7203","price":3000,"annual_dividend_per_share":90,"yield_rate":3}]}"""),
            Connection(200, """{"items":[{"code":"8306","price":1200,"annual_dividend_per_share":60,"yield_rate":5}]}""")
        ), urls)
        assertEquals(3000.0, repo.fetchCachedSearchQuotes(listOf("7203"))["7203"]!!.price!!, 0.0)
        val result = repo.fetchCachedSearchQuotes(listOf("7203", "8306"))
        assertEquals(setOf("7203", "8306"), result.keys)
        assertEquals(2, urls.size)
        assertTrue(urls[1].contains("8306"))
        assertFalse(urls[1].contains("7203"))
        assertEquals(result, repo.cachedSearchQuotes(listOf("7203", "8306")))
    }

    @Test fun missingQuotesAreRetriedWithoutDiscardingCachedOnes() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"items":[{"code":"7203","price":3000,"annual_dividend_per_share":90,"yield_rate":3}]}"""),
            Connection(503, ""), Connection(503, ""),
            Connection(200, """{"items":[{"code":"8306","price":1200,"annual_dividend_per_share":60,"yield_rate":5}]}""")
        ), urls)
        repo.fetchCachedSearchQuotes(listOf("7203"))
        assertEquals(setOf("7203"), repo.fetchCachedSearchQuotes(listOf("7203", "8306")).keys)
        assertEquals(setOf("7203", "8306"), repo.fetchCachedSearchQuotes(listOf("7203", "8306")).keys)
        assertEquals(4, urls.size)
    }

    @Test fun searchResultCacheExpiresAndEvictsLeastRecentlyUsedEntries() {
        var now = 0L
        val cache = SearchResultCache(nowMillis = { now }, maxEntries = 2)
        val hit = CloudflareSearchHit("7203", "Toyota")
        cache.put("7203", listOf(hit))
        cache.put("empty", emptyList())
        assertEquals(listOf(hit), cache.get("7203"))
        cache.put("other", listOf(hit))
        assertNull(cache.get("empty"))
        now = 86_399_999
        assertEquals(listOf(hit), cache.get("7203"))
        now = 86_400_000
        assertNull(cache.get("7203"))
    }

    @Test fun cachedSearchDoesNotKeepMarketValuesForTwentyFourHours() {
        val cache = SearchResultCache()
        cache.put("7203", listOf(CloudflareSearchHit("7203", "Toyota", cachedPrice = 3000.0,
            annualDividendPerShare = 100.0, marketYieldRate = 3.3, isNoDividendConfirmed = true,
            yieldSource = "test")))
        val hit = cache.get("7203")!!.single()
        assertNull(hit.cachedPrice)
        assertNull(hit.annualDividendPerShare)
        assertNull(hit.marketYieldRate)
        assertFalse(hit.isNoDividendConfirmed)
        assertNull(hit.yieldSource)
    }

    @Test fun partialMatchesUseOnlyUnexpiredCachedResultsAndRemoveDuplicates() {
        var now = 0L
        val cache = SearchResultCache(nowMillis = { now })
        val toyota = CloudflareSearchHit("7203", "トヨタ自動車")
        cache.put("72", listOf(toyota, CloudflareSearchHit("7205", "日野自動車")))
        cache.put("7203", listOf(toyota))
        assertEquals(listOf("7203", "7205"), cache.matching("７２").map { it.code })
        assertEquals(listOf("7203"), cache.matching("トヨタ").map { it.code })
        assertTrue(cache.matching("銀行").isEmpty())
        now = 86_400_000
        assertTrue(cache.matching("72").isEmpty())
    }

    @Test fun repeatedSearchReusesSuccessAndEmptyResultsButNotFailures() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"items":[{"code":"7203","name":"Toyota"}]}"""),
            Connection(200, """{"items":[]}"""),
            Connection(503, ""),
            Connection(200, """{"items":[{"code":"8306","name":"Bank"}]}""")
        ), urls)
        assertEquals("7203", repo.searchSecurities("7203").single().code)
        assertEquals("7203", repo.searchSecurities(" 7203 ").single().code)
        assertTrue(repo.searchSecurities("nothing").isEmpty())
        assertTrue(repo.searchSecurities("nothing").isEmpty())
        try { repo.searchSecurities("8306"); fail("HTTP failure should propagate") } catch (_: MarketHttpException) { }
        assertEquals("8306", repo.searchSecurities("8306").single().code)
        assertEquals(4, urls.size)
    }

    @Test fun catalogRefreshSeedsFallbackWithoutChangingEitherProjectionOrRefreshFreshness() = runBlocking {
        val urls = mutableListOf<String>()
        val catalog = """{"market_data_date":"2026-10-26","items":[
            {"code":"7203","price":3000,"quote_date":"2026-10-26","annual_dividend_per_share":100,"yield_rate":3},
            {"code":"25935","price":4000,"annual_dividend_per_share":80,"yield_rate":2,"dividend_period":"trailing_12_months"}
        ]}"""
        val detail = """{"code":"7203","name":"Toyota","market_price":null}"""
        val repo = repository(mutableListOf(Connection(200, catalog), Connection(200, detail),
            Connection(200, catalog.replace("3000", "3100"))), urls)
        val first = repo.fetchPriceCatalogSnapshot()
        assertEquals(3000.0, first.quotes.getValue("7203").price, 0.0)
        assertEquals(2.0, first.quotes.getValue("25935").yieldRate!!, 0.0)
        assertEquals(3000.0, repo.getSecurity("7203")!!.marketPrice!!, 0.0)
        assertEquals(1, urls.count { "search-catalog" in it })
        assertEquals(3100.0, repo.fetchPriceCatalogSnapshot().quotes.getValue("7203").price, 0.0)
        assertEquals(2, urls.count { "search-catalog" in it })
    }

    @Test fun historyBoundsCanBeOmittedWithoutChangingTheSecurityParser() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(200,
            """{"code":"7203","name":"Toyota","market_price":3000,"dividend":{"yield_basis":"annual","annual_dps":100}}""")), urls)
        val result = repo.getSecurity("7203", allowCatalogFallback = false, includeHistoryBounds = false)!!
        assertEquals(3000.0, result.marketPrice!!, 0.0)
        assertEquals(100.0, result.annualDividendPerShare!!, 0.0)
        assertTrue(urls.single().endsWith("?include_history_bounds=false"))
    }

    @Test fun targetedRefreshNeverDownloadsTheCatalogForMissingFields() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"items":[{"code":"7203","price":2600}]}"""),
            Connection(200, """{"code":"7203","name":"Toyota","market_price":2600}""")), urls)
        assertEquals(2600.0, repo.fetchSearchQuotes(listOf("7203"), allowCatalogFallback = false)["7203"]!!.price!!, 0.0)
        assertEquals(2600.0, repo.getSecurity("7203", allowCatalogFallback = false)!!.marketPrice!!, 0.0)
        assertEquals(2, urls.size)
        assertFalse(urls.any { "catalog" in it })
    }

    @Test fun targetedPriceRefreshNormalizesPaddedCodesAndPreservesClassShares() = runBlocking {
        val urls = mutableListOf<String>()
        val marketDate = "2026-11-04"
        val repo = repository(mutableListOf(
            Connection(200, """{"run_id":"$marketDate","market_data_date":"$marketDate","complete":true,"items":[{"code":"7203","price":2800,"quote_date":"$marketDate"}]}"""),
            Connection(200, """{"run_id":"$marketDate","market_data_date":"$marketDate","complete":true,"items":[{"code":"25935","price":3000,"quote_date":"$marketDate"}]}""")
        ), urls)

        val padded = repo.fetchTargetedPriceSnapshot(listOf("72030"), java.time.LocalDate.parse(marketDate))
        val classShare = repo.fetchTargetedPriceSnapshot(listOf("25935"), java.time.LocalDate.parse(marketDate))

        assertEquals(2800.0, padded.quotes.getValue("7203").price, 0.0)
        assertEquals(3000.0, classShare.quotes.getValue("25935").price, 0.0)
        assertTrue(urls.all { it.endsWith("/api/v1/notification-prices") })
    }

    @Test fun quoteFetchWithoutCatalogFallbackPropagatesHttpFailure() {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(503, "")), urls)
        assertThrows(MarketHttpException::class.java) {
            runBlocking { repo.fetchSearchQuotes(listOf("7203"), allowCatalogFallback = false) }
        }
        assertEquals(1, urls.size)
        assertFalse(urls.any { "catalog" in it })
    }

    @Test fun productCategoriesUseTheFullUniverseApiAndPreserveUnknownAndFiveDigitCodes() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(200, """{"categories":{"1306":"014","8951":"013","25935":"011","285A":null,"9999":"014"}}""")), urls)
        assertEquals(mapOf("1306" to "014", "8951" to "013", "25935" to "011", "285A" to null),
            repo.fetchSecurityCategories(listOf("13060", "8951.T", "25935", "285a")))
        assertEquals(1, urls.size)
        assertTrue(urls.single().contains("/api/v1/security-categories?codes="))
    }

    @Test fun malformedProductCategoryResponsesFailInsteadOfCachingAnEmptyResult() = runBlocking {
        for (body in listOf("{}", """{"categories":{"1306":"ETF"}}""")) {
            try {
                repository(Connection(200, body)).fetchSecurityCategories(listOf("1306"))
                fail("Malformed category responses must fail")
            } catch (_: java.io.IOException) { }
        }
    }

    private class Connection(private val status: Int, private val body: String,
                             private val failure: Exception? = null,
                             private val retryAfter: String? = null) : HttpURLConnection(URL("https://example.com")) {
        var disconnected = false
        val output = ByteArrayOutputStream()
        override fun getResponseCode(): Int { failure?.let { throw it }; return status }
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Retry-After", ignoreCase = true)) retryAfter else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray())
        override fun getOutputStream(): OutputStream = output
        override fun disconnect() { disconnected = true }
        override fun connect() {}
        override fun usingProxy() = false
    }

    private fun repository(connection: Connection, base: String = "https://example.com") =
        CloudflareMarketRepository(base, Dispatchers.Unconfined) { connection }

    private fun repository(connections: MutableList<Connection>, requestedUrls: MutableList<String>) =
        CloudflareMarketRepository("https://example.com", Dispatchers.Unconfined) { url ->
            requestedUrls += url.toString()
            connections.removeAt(0)
        }

    @Test fun parsesValidSecurityAndClosesTheConnection() = runBlocking {
        val connection = Connection(200, """{"code":"7203","name":"トヨタ","dividend":{"annual_dps_adjusted":100,"yield_basis":"annual_dps"},"market_price":{"close":2000}}""")
        val stock = repository(connection).getSecurity(" 7203 ")!!
        assertEquals("7203", stock.code)
        assertEquals(100.0, stock.annualDividendPerShare!!, 0.0)
        assertEquals(2000.0, stock.marketPrice!!, 0.0)
        assertTrue(connection.disconnected)
        assertFalse(connection.instanceFollowRedirects)
    }

    @Test fun parsesIrbankMasterOnlySecurityWithoutInventingMarketData() = runBlocking {
        val response = """{"code":"1301","name":"IRBANK only security","dividend":{"annual_dps":null,"annual_dps_adjusted":null,"dividend_period":"unknown","field_status":{"annual_dps":"empty"}},"market_price":null,"market_yield_rate":null,"dividend_status":"unknown","data_retrieval":{"processing_status":"master_only","company_info":{"status":"master_only"}}}"""
        val stock = repository(Connection(200, response)).getSecurity("1301", allowCatalogFallback = false)!!

        assertEquals("1301", stock.code)
        assertEquals("IRBANK only security", stock.name)
        assertNull(stock.marketPrice)
        assertNull(stock.annualDividendPerShare)
        assertFalse(stock.isNoDividendConfirmed)
        assertTrue(stock.hasDividendStatus)
        assertEquals("master_only", stock.dataRetrieval?.companyInfo?.status)
    }

    @Test fun listingGenerationAndExplicitRetirementInvalidateOldSearchEntries() {
        val cache = SearchResultCache()
        cache.observeGeneration("generation-one")
        cache.put("old", listOf(CloudflareSearchHit("7203", "Old name", listingStatus = "active")))
        assertNotNull(cache.get("old"))
        cache.observeGeneration("generation-two")
        assertNull(cache.get("old"))
        cache.put("new", listOf(CloudflareSearchHit("7203", "New name", listingStatus = "active")))
        cache.forgetCode("7203")
        assertNull(cache.get("new"))
    }

    @Test fun issuerConflictRejectsEvenUnexpectedPriceAndDividendInResponse() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(200, """{"code":"7203","name":"Conflicting issuer",
            "identity_status":"review_required","listing_status":"active","market_price":{"close":9999},
            "dividend":{"annual_dps":123},"dividend_status":"available"}""")), urls)
        val stock = repo.getSecurity("7203")!!
        assertEquals("review_required", stock.identityStatus)
        assertNull(stock.marketPrice)
        assertNull(stock.annualDividendPerShare)
        assertEquals(1, urls.size)
    }

    @Test fun pendingIdentityAlsoRejectsUnexpectedQuoteAndDividend() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(Connection(200, """{"code":"7203","name":"Pending issuer",
            "identity_status":"pending","listing_status":"active","market_price":{"close":9999},
            "dividend":{"annual_dps":123},"dividend_status":"available"}""")), urls)
        val stock = repo.getSecurity("7203")!!
        assertEquals("pending", stock.identityStatus)
        assertNull(stock.marketPrice)
        assertNull(stock.annualDividendPerShare)
        assertFalse(stock.hasDividendStatus)
        assertTrue(isIdentityQuarantined(stock.identityStatus))
        assertFalse(isIdentityQuarantined("verified"))
        assertEquals(1, urls.size)
    }

    @Test fun explicitInactiveDetailNeverUsesStaleCatalogFallback() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"code":"7203","name":"Retired","listing_status":"inactive",
                "listing_checked_at":"2026-12-29T00:00:00Z","quote_status":"unavailable",
                "dividend_status":"unknown","market_price":null}""")
        ), urls)
        val stock = repo.getSecurity("7203")!!
        assertEquals("inactive", stock.listingStatus)
        assertEquals("2026-12-29T00:00:00Z", stock.listingCheckedAt)
        assertEquals("unavailable", stock.quoteStatus)
        assertNull(stock.marketPrice)
        assertNull(stock.annualDividendPerShare)
        assertFalse(stock.isNoDividendConfirmed)
        assertEquals(1, urls.size)
    }

    @Test fun missingDividendAndNullPriceRemainUnknown() = runBlocking {
        val stock = repository(Connection(200, """{"code":"7203","name":"トヨタ","dividend":null,"market_price":{"close":null}}""")).getSecurity("7203")!!
        assertNull(stock.annualDividendPerShare)
        assertNull(stock.marketPrice)
    }

    @Test fun explicitUnknownDoesNotFallBackToTheCachedCatalogDividend() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"code":"7203","name":"Toyota","dividend_status":"unknown","market_price":{"close":2000}}"""),
            Connection(200, """{"items":[{"code":"7203","price":2000,"dividend_status":"no_dividend","annual_dividend_per_share":0,"yield_rate":0}]}"""),
        ), urls)
        val stock = repo.getSecurity("7203")!!
        assertNull(stock.annualDividendPerShare)
        assertNull(stock.marketYieldRate)
        assertFalse(stock.isNoDividendConfirmed)
        assertTrue(stock.hasDividendStatus)
    }

    @Test fun classShareCodeReachesFinancialPriceAndSplitEndpointsUnchanged() = runBlocking {
        val urls = mutableListOf<String>()
        val repo = repository(mutableListOf(
            Connection(200, """{"security":{"code":"25935"}}"""),
            Connection(200, """{"items":[{"code":"25935","prices":[{"month":"2025-12","date":"2025-12-30","close":3000}]}]}"""),
            Connection(200, """{"code":"25935","history_status":"available","events":[{"date":"2025-04-01","ratio":2}]}"""),
        ), urls)
        assertEquals("25935", repo.financialDocument("25935.T")!!.getJSONObject("security").getString("code"))
        assertEquals(3000.0, repo.fetchMonthlyPriceHistory(listOf("25935.T"), listOf("2025-12")).single().prices.single().close, 0.0)
        assertEquals("25935", repo.fetchShareSplitHistory("25935.T", java.time.LocalDate.parse("2025-01-01"), java.time.LocalDate.parse("2025-12-31")).code)
        assertTrue(urls.all { "25935" in it })
        assertFalse(urls.any { "2593&" in it || it.endsWith("/2593") })
    }

    @Test fun trailingTwelveMonthDistributionsAreNotParsedAsAnnualDps() = runBlocking {
        val quotes = repository(Connection(200, """{"items":[
            {"code":"8214","price":1800,"annual_dividend_per_share":630,
             "trailing_12_month_distribution_per_share":630,"dividend_period":"trailing_12_months",
             "yield_rate":5,"dividend_status":"has_dividend"},
            {"code":"8058","price":2800,"annual_dividend_per_share":125,
             "trailing_12_month_distribution_per_share":819,"dividend_period":"next_fiscal_year_forecast",
             "yield_rate":4.4643,"dividend_status":"has_dividend"},
            {"code":"6721","price":200,"annual_dividend_per_share":0,
             "trailing_12_month_distribution_per_share":0,"dividend_period":"trailing_12_months",
             "yield_rate":0,"dividend_status":"no_dividend"}
        ]}""")).fetchSearchQuotes(listOf("8214", "8058", "6721"))

        assertNull(quotes["8214"]?.annualDividendPerShare)
        assertNull(quotes["8214"]?.yieldRate)
        assertEquals(125.0, quotes["8058"]?.annualDividendPerShare!!, 0.0)
        assertEquals(0.0, quotes["6721"]?.annualDividendPerShare!!, 0.0)
        assertEquals(0.0, quotes["6721"]?.yieldRate!!, 0.0)
    }

    @Test fun unknownDividendAmountIsNotConvertedToZeroButConfirmedNoDividendIs() = runBlocking {
        val result = repository(Connection(200, """{"items":[
            {"code":"1326","name":"金ETF","annual_dividend_per_share":0,"yield_rate":null,"dividend_status":"unknown"},
            {"code":"8306","name":"三菱UFJ","annual_dividend_per_share":0,"yield_rate":0,"dividend_status":"no_dividend"}
        ]}""")).searchSecurities("13")

        val unknown = result.first { it.code == "1326" }
        assertNull(unknown.annualDividendPerShare)
        assertNull(unknown.marketYieldRate)
        assertFalse(unknown.isNoDividendConfirmed)

        val noDividend = result.first { it.code == "8306" }
        assertEquals(0.0, noDividend.annualDividendPerShare!!, 0.0)
        assertEquals(0.0, noDividend.marketYieldRate!!, 0.0)
        assertTrue(noDividend.isNoDividendConfirmed)
    }

    @Test fun unknownDividendCatalogFallbackDoesNotPopulateZeroDps() = runBlocking {
        val connections = mutableListOf(
            Connection(200, """{"code":"1326","name":"金ETF","dividend":{"annual_dps":0,"annual_dps_adjusted":0},
                "dividend_status":"unknown","market_price":{"close":59870,"date":"2026-10-15"}}"""),
            Connection(200, """{"items":[{"code":"1326","name":"金ETF","price":59870,"annual_dividend_per_share":0,
                "yield_rate":null,"dividend_status":"unknown","quote_date":"2026-10-15"}]}""")
        )
        val stock = repository(connections, mutableListOf()).getSecurity("1326")!!

        assertNull(stock.annualDividendPerShare)
        assertNull(stock.marketYieldRate)
        assertFalse(stock.isNoDividendConfirmed)
        assertTrue(stock.hasDividendStatus)
    }

    @Test fun notFoundReturnsNullWhileServerErrorRemainsAnError() {
        assertNull(runBlocking { repository(Connection(404, "private response")).getSecurity("7203") })
        val connection = Connection(503, "sensitive server diagnostics")
        val error = assertThrows(MarketHttpException::class.java) { runBlocking { repository(connection).getSecurity("7203") } }
        assertEquals(503, error.status)
        assertFalse(error.message.orEmpty().contains("sensitive"))
        assertTrue(connection.disconnected)
    }

    @Test fun timeoutAndInvalidJsonAlwaysDisconnect() {
        val timeout = Connection(200, "", SocketTimeoutException("timeout"))
        assertThrows(SocketTimeoutException::class.java) { runBlocking { repository(timeout).searchSecurities("7203") } }
        assertTrue(timeout.disconnected)
        val malformed = Connection(200, "not json")
        assertThrows(org.json.JSONException::class.java) { runBlocking { repository(malformed).searchSecurities("7203") } }
        assertTrue(malformed.disconnected)
    }

    @Test fun redirectsAndCleartextAndEmbeddedCredentialsAreRejected() {
        assertThrows(MarketHttpException::class.java) { runBlocking { repository(Connection(302, "")).searchSecurities("7203") } }
        listOf("http://example.com", "https://user:password@example.com", "https://example.com?q=x").forEach { base ->
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repository(Connection(200, "{}"), base).searchSecurities("7203") } }
        }
    }

    @Test fun cancellationPropagatesAndReleasesTheConnection() {
        val connection = Connection(200, "", CancellationException("cancel"))
        assertThrows(CancellationException::class.java) { runBlocking { repository(connection).getStockAnalysis("7203") } }
        assertTrue(connection.disconnected)
    }

    @Test fun invalidInputAndImpossibleDatesAreRejected() {
        val repository = repository(Connection(200, "{}"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.getSecurity("../7203") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.searchSecurities("a".repeat(257)) } }
        assertThrows(java.time.DateTimeException::class.java) { runBlocking { repository.fetchPopularStocks(0, "2026-02-30") } }
    }

    @Test fun mismatchedSecurityResponseCannotRegisterADifferentStock() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository(Connection(200, """{"code":"9999","name":"別銘柄"}""")).getSecurity("7203") }
        }
    }

    @Test fun searchSkipsNullRowsAndUnsafeCodes() = runBlocking {
        val result = repository(Connection(200, """{"items":[null,{"code":"../x","name":"bad"},{"code":"130A","name":"正常"}]}""")).searchSecurities("13")
        assertEquals(listOf("130A"), result.map { it.code })
    }

    @Test fun catalogFiltersNonfiniteNegativeAndZeroPrices() = runBlocking {
        val result = repository(Connection(200, """{"items":[{"code":"7203","price":2000},{"code":"9999","price":-1},{"code":"130A","price":"NaN"},{"code":"0000","price":0}]}""")).fetchPriceCatalog()
        assertEquals(mapOf("7203" to 2000.0), result)
    }

    @Test fun priceSnapshotReadsPublishedCatalogAndPreservesDividendStates() = runBlocking {
        val urls = mutableListOf<String>()
        val snapshot = repository(mutableListOf(
            Connection(200, """{"market_data_date":"2026-10-09","items":[
                {"code":"7203","price":2000,"annual_dividend_per_share":100,"dividend_status":"has_dividend","quote_date":"2026-10-09"},
                {"code":"9999","price":100,"annual_dividend_per_share":25,"dividend_status":"has_dividend","quote_date":"2026-10-09"},
                {"code":"1326","price":59870,"annual_dividend_per_share":0,"yield_rate":null,"dividend_status":"unknown","quote_date":"2026-10-09"},
                {"code":"8306","price":1000,"annual_dividend_per_share":0,"yield_rate":0,"dividend_status":"no_dividend","quote_date":"2026-10-09"},
                {"code":"130A","price":500,"quote_date":"2026-10-10"}]}""")
        ), urls).fetchPriceCatalogSnapshot()

        assertEquals("2026-10-09", snapshot.marketDataDate)
        assertEquals(setOf("7203", "9999", "1326", "8306"), snapshot.quotes.keys)
        assertEquals(2000.0, snapshot.quotes.getValue("7203").price, 0.0)
        assertEquals("2026-10-09", snapshot.quotes.getValue("7203").quoteDate)
        assertEquals(100.0, snapshot.quotes.getValue("7203").annualDividendPerShare!!, 0.0)
        assertEquals(25.0, snapshot.quotes.getValue("9999").annualDividendPerShare!!, 0.0)
        assertNull(snapshot.quotes.getValue("1326").annualDividendPerShare)
        assertFalse(snapshot.quotes.getValue("1326").isNoDividendConfirmed)
        assertEquals(0.0, snapshot.quotes.getValue("8306").annualDividendPerShare!!, 0.0)
        assertTrue(snapshot.quotes.getValue("8306").isNoDividendConfirmed)
        assertEquals(1, urls.size)
        assertTrue(urls.single().endsWith("/api/v1/search-catalog"))
    }

    @Test fun priceSnapshotKeepsEmptyPublishedCatalogEmpty() = runBlocking {
        val snapshot = repository(Connection(200, """{"market_data_date":null,"items":[],"complete":false}""")).fetchPriceCatalogSnapshot()

        assertNull(snapshot.marketDataDate)
        assertTrue(snapshot.quotes.isEmpty())
    }

    @Test fun legacyPriceServerUsesPinnedLiveQuotesOnlyAfterMethodRejection() = runBlocking {
        val day = "2026-11-04"
        val run = "$day-daa434e899b0493a9fdf346067419041"
        fun payload(code: String) = """{"run_id":"$run","market_data_date":"$day","complete":true,"items":[{"code":"$code","price":1200,"quote_date":"$day"}]}"""
        val urls = mutableListOf<String>()
        val rejectedPost = Connection(405, "")
        val firstFallback = Connection(200, payload("1000"))
        val pinnedFallback = Connection(200, payload("1010"))
        val repo = repository(mutableListOf(rejectedPost, firstFallback, pinnedFallback), urls)
        val snapshot = repo.fetchTargetedPriceSnapshot((1000..1010).map(Int::toString), java.time.LocalDate.parse(day))
        assertEquals(setOf("1000", "1010"), snapshot.quotes.keys)
        assertEquals(run, snapshot.generation)
        assertEquals("POST", rejectedPost.requestMethod)
        assertEquals("application/json; charset=utf-8", rejectedPost.getRequestProperty("Content-Type"))
        for (connection in listOf(firstFallback, pinnedFallback)) {
            assertEquals("GET", connection.requestMethod)
            assertFalse(connection.useCaches)
            assertEquals("no-cache, no-store", connection.getRequestProperty("Cache-Control"))
            assertEquals("no-cache", connection.getRequestProperty("Pragma"))
        }
        for (connection in listOf(rejectedPost, firstFallback, pinnedFallback)) {
            assertEquals(8_000, connection.connectTimeout)
            assertEquals(12_000, connection.readTimeout)
            assertEquals("application/json", connection.getRequestProperty("Accept"))
            assertFalse(connection.instanceFollowRedirects)
            assertTrue(connection.disconnected)
        }
        assertEquals(3, urls.size)
        assertTrue(urls[0].endsWith("/notification-prices"))
        assertTrue(urls[1].contains("/live-quotes?codes=1000"))
        assertTrue(urls[2].endsWith("/live-quotes?codes=1010&run_id=$run"))
    }

    @Test fun targetedPriceSnapshotUsesTenCodeBatchesAndPinsPublishedGeneration() = runBlocking {
        val requestedDate = "2026-11-04"
        val marketDate = "2026-11-03"
        val generation = "$marketDate-daa434e899b0493a9fdf346067419041"
        val codes = (1000..1020).map(Int::toString)
        fun payload(batch: List<String>) = """{"run_id":"$generation","market_data_date":"$marketDate","complete":true,"items":[${batch.joinToString(",") { code ->
            """{"code":"$code","price":1200,"quote_date":"$marketDate","annual_dividend_per_share":60,"dividend_status":"has_dividend","attribution":{"source_label":"Yahoo Finance via yfinance"}}"""
        }}]}"""
        val urls = mutableListOf<String>()
        val connections = mutableListOf<Connection>()
        val pending = mutableListOf(
            Connection(200, payload(codes.take(10))),
            Connection(200, payload(codes.drop(10).take(10))),
            Connection(200, payload(codes.drop(20)))
        )
        val repo = CloudflareMarketRepository("https://example.com", Dispatchers.Unconfined) { url ->
            urls += url.toString()
            pending.removeAt(0).also(connections::add)
        }
        val snapshot = repo.fetchTargetedPriceSnapshot(codes, java.time.LocalDate.parse(requestedDate))

        assertEquals(3, urls.size)
        assertTrue(urls.all { it.endsWith("/api/v1/notification-prices") })
        assertEquals(listOf(10, 10, 1), connections.map { JSONObject(it.output.toString(Charsets.UTF_8)).getJSONArray("codes").length() })
        assertEquals(requestedDate, JSONObject(connections.first().output.toString(Charsets.UTF_8)).getString("market_data_date"))
        assertFalse(JSONObject(connections.first().output.toString(Charsets.UTF_8)).has("run_id"))
        assertEquals(generation, JSONObject(connections[1].output.toString(Charsets.UTF_8)).getString("run_id"))
        assertTrue(connections.all { it.requestMethod == "POST" })
        assertTrue(connections.all { it.getRequestProperty("Content-Type").startsWith("application/json") })
        assertEquals(generation, snapshot.generation)
        assertEquals(marketDate, snapshot.marketDataDate)
        assertEquals(codes.toSet(), snapshot.quotes.keys)
        assertEquals("Yahoo Finance via yfinance", snapshot.quotes.getValue("1000").sourceLabel)
    }

    @Test fun exactSessionPriceRefreshStopsAfterTheFirstBatchWhenPublicationIsLate() = runBlocking {
        val prior = "2026-12-29"
        val requested = java.time.LocalDate.parse("2026-12-30")
        val urls = mutableListOf<String>()
        val conn = Connection(200, """{"run_id":"$prior","market_data_date":"$prior","complete":true,"items":[]}""")
        val result = repository(mutableListOf(conn), urls).fetchTargetedPriceSnapshot(
            (1000..1010).map(Int::toString), requested, requireExactSession = true)
        assertEquals(listOf("https://example.com/api/v1/notification-prices"), urls)
        assertEquals(prior, result.marketDataDate)
        assertTrue(result.quotes.isEmpty())
        assertEquals(requested.toString(), JSONObject(conn.output.toString()).getString("market_data_date"))
    }

    @Test fun targetedPriceSnapshotRejectsDifferentGenerationsAcrossBatches() {
        val marketDate = "2026-11-03"
        val generation = "$marketDate-daa434e899b0493a9fdf346067419041"
        val codes = (1000..1010).map(Int::toString)
        val firstItems = codes.take(10).joinToString(",") {
            """{"code":"$it","price":1200,"quote_date":"$marketDate"}"""
        }
        val connections = mutableListOf(
            Connection(200, """{"run_id":"$generation","market_data_date":"$marketDate","complete":true,"items":[$firstItems]}"""),
            Connection(200, """{"run_id":"$marketDate-ffeeddccbbaa00998877665544332211","market_data_date":"$marketDate","complete":true,"items":[{"code":"1010","price":1200,"quote_date":"$marketDate"}]}""")
        )

        assertThrows(java.io.IOException::class.java) {
            runBlocking { repository(connections, mutableListOf()).fetchTargetedPriceSnapshot(codes, java.time.LocalDate.parse(marketDate)) }
        }
    }

    @Test fun targetedPriceSnapshotKeepsEarlierBatchesAndRetryAfterOnTransientFailure() = runBlocking {
        val marketDate = "2026-11-03"
        val generation = "$marketDate-daa434e899b0493a9fdf346067419041"
        val codes = (1000..1010).map(Int::toString)
        val firstItems = codes.take(10).joinToString(",") {
            """{"code":"$it","price":1200,"quote_date":"$marketDate"}"""
        }
        val connections = mutableListOf(
            Connection(200, """{"run_id":"$generation","market_data_date":"$marketDate","complete":true,"items":[$firstItems]}"""),
            Connection(503, "", retryAfter = "120")
        )

        val snapshot = repository(connections, mutableListOf())
            .fetchTargetedPriceSnapshot(codes, java.time.LocalDate.parse(marketDate))

        assertFalse(snapshot.isComplete)
        assertEquals(120L, snapshot.retryAfterSeconds)
        assertEquals(generation, snapshot.generation)
        assertEquals(marketDate, snapshot.marketDataDate)
        assertEquals(codes.take(10).toSet(), snapshot.quotes.keys)
    }

    @Test fun targetedPriceSnapshotDoesNotTreatGenerationConflictAsRetryablePartialData() {
        val marketDate = "2026-11-03"
        val generation = "$marketDate-daa434e899b0493a9fdf346067419041"
        val codes = (1000..1010).map(Int::toString)
        val firstItems = codes.take(10).joinToString(",") {
            """{"code":"$it","price":1200,"quote_date":"$marketDate"}"""
        }
        val connections = mutableListOf(
            Connection(200, """{"run_id":"$generation","market_data_date":"$marketDate","complete":true,"items":[$firstItems]}"""),
            Connection(409, "", retryAfter = "30")
        )

        val error = assertThrows(MarketHttpException::class.java) {
            runBlocking {
                repository(connections, mutableListOf())
                    .fetchTargetedPriceSnapshot(codes, java.time.LocalDate.parse(marketDate))
            }
        }

        assertEquals(409, error.status)
    }

    @Test fun targetedPriceSnapshotPropagatesHttpFailuresAndLeavesMissingQuotesAbsent() = runBlocking {
        val failed = repository(Connection(503, ""))
        assertThrows(MarketHttpException::class.java) {
            runBlocking { failed.fetchTargetedPriceSnapshot(listOf("7203")) }
        }

        val urls = mutableListOf<String>()
        val connection = Connection(200, """{"run_id":"2026-11-03-daa434e899b0493a9fdf346067419041","market_data_date":"2026-11-03","complete":true,"items":[{"code":"7203","price":3000,"quote_date":"2026-11-03"},{"code":"8306","price":1200}]}""")
        val repo = CloudflareMarketRepository("https://example.com", Dispatchers.Unconfined) { url ->
            urls += url.toString()
            connection
        }
        val partial = repo.fetchTargetedPriceSnapshot(listOf("7203", "8306"), java.time.LocalDate.parse("2026-11-03"))
        assertEquals(setOf("7203"), partial.quotes.keys)
        assertEquals(listOf("https://example.com/api/v1/notification-prices"), urls)
        assertEquals(2, JSONObject(connection.output.toString(Charsets.UTF_8)).getJSONArray("codes").length())
    }

    @Test fun incomeAdviceCatalogFetchesAndParsesThePublishedCandidateApi() = runBlocking {
        val generation = "2026-11-02-daa434e899b0493a9fdf346067419041"
        val response = """{"generation":"$generation","generated_at":"2026-11-03T19:41:21.044036+00:00","items":[
            {"code":" 7203 ","name":"Toyota","currency":"jpy","annual_dividend_per_share":100,"annual_dividend_basis":"next_fiscal_year_forecast","observed_months":[6,6,0,13,3],"monthly_estimate_per_100_shares":2400,"score":87,"source_catalog_generation":"$generation"},
            {"code":"8306","name":"Mitsubishi UFJ","currency":"USD","annual_dividend_per_share":60,"observed_months":[6],"monthly_estimate_per_100_shares":1200,"score":80}
        ]}"""
        val urls = mutableListOf<String>()
        val catalog = repository(mutableListOf(Connection(200, response)), urls).fetchIncomeAdviceCatalog()

        assertEquals(generation, catalog.generation)
        assertEquals("2026-11-03T19:41:21.044036+00:00", catalog.generatedAt)
        assertEquals(
            catalog.candidates,
            repository(Connection(200, "{}")).parseIncomeAdviceCatalog(catalog.rawJson).candidates
        )
        assertEquals(listOf("7203"), catalog.candidates.map { it.code })
        assertEquals(listOf(3, 6), catalog.candidates.single().observedMonths)
        assertEquals("JPY", catalog.candidates.single().currency)
        assertEquals("next_fiscal_year_forecast", catalog.candidates.single().annualDividendBasis)
        assertEquals(2400.0, catalog.candidates.single().monthlyEstimatePer100Shares, 0.0)
        assertEquals(87, catalog.candidates.single().score)
        assertTrue(urls.single().endsWith("/api/v1/income-advice-candidates"))
    }

    @Test fun legacyMissingHistoryStatusIsDistinctFromExplicitUnavailability() = runBlocking {
        val response = """{"as_of":"2026-10-25","items":[
            {"symbol":"7203.T","months":[6,12]},
            {"symbol":"2914.T","history_status":"not_fetched","months":[3,9]},
            {"symbol":"1306.T","history_status":null,"months":[7]}
        ]}"""
        val result = repository(Connection(200, response)).fetchDividendMonths(listOf("7203.T", "2914.T", "1306.T"))
        assertEquals(listOf(6,12), result.monthsBySymbol["7203.T"])
        assertFalse(result.historyStatusBySymbol.containsKey("7203.T"))
        assertEquals("not_fetched", result.historyStatusBySymbol["2914.T"])
        assertTrue(result.historyStatusBySymbol.containsKey("1306.T"))
        assertEquals(emptyMap<String, Set<Int>>(), result.verifiedEventYearsBySymbol)
        assertTrue(result.eventsBySymbol.isEmpty())
    }

    @Test fun parsesCloudflareDividendMonthsAndKeepsOnlyRequestedSymbolsAndValidMonths() = runBlocking {
        val response = """{"as_of":"2026-10-05","lookback_days":365,"items":[
            {"symbol":"7203.T","months":[12,6,6,0,13]},
            {"symbol":"MSFT","months":[]},
            {"symbol":"AAPL","months":[3]}]}"""
        val result = repository(Connection(200, response)).fetchDividendMonths(listOf("7203.T", "msft"))

        assertEquals(java.time.LocalDate.parse("2026-10-05"), result.asOf)
        assertEquals(mapOf("7203.T" to listOf(6, 12), "MSFT" to emptyList<Int>()), result.monthsBySymbol)
    }

    @Test fun dividendMonthRequestRejectsEmptyOversizedAndUnsafeSymbolBatches() {
        val repo = repository(Connection(200, "{}"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.fetchDividendMonths(emptyList()) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.fetchDividendMonths((1..51).map { "T$it" }) }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.fetchDividendMonths(listOf("../private")) } }
    }

    @Test fun oversizedResponseFailsWithConnectionClosed() {
        val connection = Connection(200, " ".repeat(8 * 1024 * 1024 + 1))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository(connection).searchSecurities("7203") } }
        assertTrue(connection.disconnected)
    }
    @Test fun invalidJapaneseQuoteCurrencyOrAmountCannotLeakThroughDetailFallback() = runBlocking {
        suspend fun detail(code: String, quote: String): CloudflareSecurity =
            repository(Connection(200, """{"code":"$code","name":"Fixture","market_price":$quote}"""))
                .getSecurity(code, allowCatalogFallback = false)!!
        val badCurrency = detail("7203", """{"close":3429,"previous_close":3450,"currency":"USD","date":"2026-12-15"}""")
        assertNull(badCurrency.marketPrice)
        assertNull(badCurrency.marketPreviousClose)
        assertNull(badCurrency.marketPriceCurrency)
        assertNull(detail("7203", """{"close":1000000000001,"currency":"JPY"}""").marketPrice)
        assertEquals(3429.0, detail("7203", """{"close":3429,"currency":"JPY"}""").marketPrice!!, 0.0)
        assertEquals(3429.0, detail("7203", """{"close":3429}""").marketPrice!!, 0.0)
        val usd = detail("AAPL", """{"close":200,"currency":"USD"}""")
        assertEquals(200.0, usd.marketPrice!!, 0.0)
        assertEquals("USD", usd.marketPriceCurrency)
    }
    @Test fun invalidDetailCurrencyUsesValidCatalogWithoutMixingPreviousClose() = runBlocking {
        val responses = mutableListOf(
            Connection(200, """{"code":"7203","name":"Fixture","market_price":{"close":50,"previous_close":40,"change":10,"change_percent":25,"currency":"USD","date":"2026-12-16"}}"""),
            Connection(200, """{"items":[{"code":"7203","name":"Fixture","price":3000,"quote_date":"2026-12-15"}]}""")
        )
        val result = repository(responses, mutableListOf()).getSecurity("7203")!!
        assertEquals(3000.0, result.marketPrice!!, 0.0)
        assertEquals("2026-12-15", result.marketPriceDate)
        assertNull(result.marketPreviousClose)
        assertNull(result.marketPriceCurrency)
        assertNull(result.marketPriceChange)
        assertNull(result.marketPriceChangePercent)
    }
}
