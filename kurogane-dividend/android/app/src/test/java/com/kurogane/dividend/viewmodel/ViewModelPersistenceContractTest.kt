package com.kurogane.dividend.viewmodel

import android.content.SharedPreferences
import com.kurogane.dividend.model.PublishedJapaneseQuote
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewModelPersistenceContractTest {
    @Test
    fun legacyDisplayValuesRetainTheirDefaultsAndTypes() {
        val prefs = MemoryPreferences(
            "mask_at_startup" to true,
            "calculation_basis" to "cost",
            "roadmap_target_yield" to 3.5f,
            "growth_simulator_monthly_contribution" to 1_001_000L,
            "growth_simulator_dividend_yield_tenths" to 47,
            "composition_threshold" to -1,
            "composition_chart_mode" to "obsolete",
            "watchlist_sort_criteria" to "yield",
            "watchlist_sort_direction" to "desc"
        )
        val settings = DisplaySettings(prefs.api) { error("Unexpected commit failure") }
        assertTrue(settings.isPrivacyActive.value)
        assertTrue(settings.roadmapShareMasked.value)
        assertEquals("cost", settings.calculationBasis.value)
        assertEquals(3.5, settings.roadmapTargetYield.value, 0.0)
        assertEquals(1_000_000L, settings.growthSimulatorMonthlyContribution.value)
        assertEquals(4.7, settings.growthSimulatorDividendYield.value, 0.0)
        assertEquals(1, settings.compositionThreshold.value)
        assertEquals("dividend", settings.compositionChartMode.value)
        assertEquals(WatchlistSortSelection("yield", "desc"), settings.watchlistSortSelection.value)
        assertTrue(prefs.savedEdits.isEmpty())
    }

    @Test
    fun displayCommitFailureAndDragCommitKeepPreviousValues() {
        val prefs = MemoryPreferences("composition_threshold" to 5)
        var errors = 0
        val settings = DisplaySettings(prefs.api) { errors++ }
        settings.updateCompositionThreshold(9)
        assertEquals(9, settings.compositionThreshold.value)
        assertTrue(prefs.savedEdits.isEmpty())
        prefs.failCommit = true
        settings.persistCompositionThreshold()
        assertEquals(5, settings.compositionThreshold.value)
        assertFalse(settings.setCompositionChartMode("holding"))
        assertFalse(settings.saveWatchlistSortSelection("price", "asc"))
        settings.setCalculationBasis("cost")
        assertEquals("eval", settings.calculationBasis.value)
        assertEquals("dividend", settings.compositionChartMode.value)
        assertNull(settings.watchlistSortSelection.value)
        assertEquals(4, errors)
        assertFalse(settings.setBiometricEnabled(true))
        assertFalse(settings.biometricEnabled.value)
        assertEquals(4, errors) // The caller handles biometric commit failure.
    }

    @Test
    fun displayResetSeparatesStorageAndObservableState() {
        val prefs = MemoryPreferences()
        val settings = DisplaySettings(prefs.api) { error("Unexpected commit failure") }
        settings.setMaskAtStartup(true)
        settings.setGrowthSimulatorDividendYield(4.24)
        assertTrue(settings.saveWatchlistSortSelection("code", "asc"))
        assertTrue(settings.saveWatchlistSortSelection("code", "asc")) // no duplicate edit
        assertFalse(settings.isPrivacyActive.value)
        assertEquals(42, prefs.api.getInt("growth_simulator_dividend_yield_tenths", 0))
        assertEquals(3, prefs.savedEdits.size)
        assertTrue(settings.clearPersistedSettingsForReset())
        assertEquals(mapOf("popular_r2_holdings_seeded_v1" to true), prefs.api.all)
        assertTrue(settings.maskAtStartup.value)
        assertEquals(WatchlistSortSelection("code", "asc"), settings.watchlistSortSelection.value)
        settings.resetWatchlistSort()
        settings.restoreDisplayDefaults()
        assertFalse(settings.maskAtStartup.value)
        assertEquals(4.0, settings.growthSimulatorDividendYield.value, 0.0)
        assertNull(settings.watchlistSortSelection.value)
        assertEquals(4, prefs.savedEdits.size)
    }

    @Test
    fun priceAttemptReadsLegacyValuesAndUsesJstAtRollover() {
        val prefs = MemoryPreferences(
            "last_price_fetch_at" to rollover - 1,
            "last_price_fetch_jst_date" to "2026-12-31",
            "applied_price_run_id" to "older"
        )
        val journal = MarketPriceRefreshJournal(prefs.api)
        assertEquals(MarketPriceRefreshJournal.Attempt(rollover - 1, "2026-12-31", null), journal.lastAttempt())
        assertEquals("older", journal.lastCheckedRun())
        journal.markRunning(rollover)
        assertEquals(MarketPriceRefreshJournal.Attempt(rollover, "2027-01-01", "running"), journal.lastAttempt())
        journal.markSuperseded()
        assertEquals("superseded", journal.lastAttempt().status)
        assertEquals(rollover - 1, prefs.api.getLong("last_price_fetch_at", 0))
    }

    @Test
    fun responseStagesPriceDataAndGenerationAsOnePreferenceEdit() {
        val prefs = MemoryPreferences("last_price_fetch_error" to "old-error", "applied_price_run_id" to "older")
        val journal = MarketPriceRefreshJournal(prefs.api)
        val cached = MarketQuoteCache(prefs.api)
        val editor = cached.stagePrices(prefs.api.edit(), mapOf("7203" to 3630.0))
        journal.recordResponse(editor, rollover, 999L, null, "new", appliedAllTargets = false)
        assertEquals("new", journal.lastCheckedRun())
        assertEquals("older", journal.lastAppliedRun())
        assertEquals(3630.0, cached.readCachedPrices()["7203"]!!, 0.0)
        assertTrue(prefs.savedEdits[0].keys.containsAll(listOf("prices", "checked_price_run_id", "last_price_fetch_status")))
        assertFalse(prefs.api.contains("last_price_fetch_error"))
        assertFalse(prefs.api.contains("last_price_fetch_retry_after_at"))
        journal.recordResponse(prefs.api.edit(), rollover, 0L, null, "new", appliedAllTargets = true)
        assertEquals("new", journal.lastAppliedRun())
    }

    @Test
    fun partialAndFailedResponsesRetainPriorAppliedRunAndRetryDeadline() {
        val prefs = MemoryPreferences("applied_price_run_id" to "previous")
        val journal = MarketPriceRefreshJournal(prefs.api)
        val retry = rollover + 60_000L
        journal.recordResponse(prefs.api.edit(), rollover, retry, IOException("partial"), null, appliedAllTargets = false)
        assertEquals("failed", journal.lastAttempt().status)
        assertEquals(retry, journal.retryAfterAt())
        assertEquals("IOException", prefs.api.getString("last_price_fetch_error", null))
        assertEquals("previous", journal.lastAppliedRun())
        journal.recordFailure(rollover + 10_000L, retry, IllegalStateException("network"))
        assertEquals(rollover + 10_000L, journal.lastAttempt().at)
        assertEquals(rollover, prefs.api.getLong("last_price_fetch_at", 0))
        assertEquals("IllegalStateException", prefs.api.getString("last_price_fetch_error", null))
    }

    @Test
    fun retryAfterKeepsPreviousBoundsAndDoesNotReadClockWithoutDeadline() {
        assertEquals(0L, MarketPriceRefreshJournal.retryDeadline(null) { error("No clock call expected") })
        assertEquals(rollover + 1_000L, MarketPriceRefreshJournal.retryDeadline(0L) { rollover })
        assertEquals(rollover + 604_800_000L, MarketPriceRefreshJournal.retryDeadline(Long.MAX_VALUE) { rollover })
    }

    @Test
    fun quoteCacheRoundTripKeepsKeysAndSortsCodeArrays() {
        val prefs = MemoryPreferences()
        val cached = MarketQuoteCache(prefs.api)
        val quote = PublishedJapaneseQuote.from("7203", "2026-12-30", 3630.0, 3600.0, "JPY")!!
        val noMovement = PublishedJapaneseQuote.from("2914", "2026-12-30", 4400.0, null, null)!!
        val editor = cached.stagePrices(prefs.api.edit(), mapOf("7203" to 3630.0))
        cached.stagePublishedJapaneseQuotes(editor, mapOf("7203" to quote, "2914" to noMovement))
        cached.stageDividendValues(
            editor, mapOf("7203" to 31.0, "2914" to 0.0), setOf("9999", "2914"),
            setOf("7203", "2914", "9999"), mapOf("7203" to 2.0), mapOf("2914" to 1.4)
        )
        assertTrue(prefs.savedEdits.isEmpty())
        editor.apply()
        assertEquals(mapOf("7203" to quote, "2914" to noMovement), cached.readPublishedJapaneseQuotes())
        assertEquals(mapOf("7203" to 31.0, "2914" to 0.0), cached.readCachedDividendsPerShare())
        assertEquals(mapOf("7203" to 2.0), cached.readCachedYieldRates())
        assertEquals(mapOf("2914" to 1.4), cached.readCachedYfinanceYieldRates())
        assertEquals("[\"2914\",\"9999\"]", prefs.api.getString("confirmed_no_dividend_codes", null))
        assertEquals("[\"2914\",\"7203\",\"9999\"]", prefs.api.getString("known_dividend_status_codes", null))
        val published = JSONObject(prefs.api.getString("published_jp_quotes_v1", "{}")!!)
        assertTrue(published.getJSONObject("2914").isNull("previous_close"))
        assertTrue(published.getJSONObject("2914").isNull("currency"))
        assertEquals("JPY", published.getJSONObject("7203").getString("currency"))
        assertEquals(1, prefs.savedEdits.size)
    }

    private val rollover = Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()

    /** Models only the preference operations used by the three local persistence helpers. */
    private class MemoryPreferences(vararg initial: Pair<String, Any>) {
        private val values = linkedMapOf(*initial)
        val savedEdits = mutableListOf<Map<String, Any?>>()
        var failCommit = false

        val api: SharedPreferences = proxy(SharedPreferences::class.java) { _, name, args ->
            when (name) {
                "getString", "getBoolean", "getLong", "getFloat", "getInt" -> values[args[0] as String] ?: args[1]
                "getAll" -> values.toMap()
                "contains" -> values.containsKey(args[0] as String)
                "edit" -> editor()
                else -> error("Unexpected preference call: $name")
            }
        }

        private fun editor(): SharedPreferences.Editor {
            var clear = false
            val edits = linkedMapOf<String, Any?>()
            return proxy(SharedPreferences.Editor::class.java) { self, name, args ->
                when (name) {
                    "putString", "putBoolean", "putLong", "putFloat", "putInt" -> self.also {
                        edits[args[0] as String] = args[1]
                    }
                    "remove" -> self.also { edits[args[0] as String] = null }
                    "clear" -> self.also { clear = true }
                    "commit", "apply" -> {
                        if (name == "commit" && failCommit) false else {
                            if (clear) values.clear()
                            edits.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
                            savedEdits += edits.toMap()
                            if (name == "commit") true else null
                        }
                    }
                    else -> error("Unexpected editor call: $name")
                }
            }
        }

        private fun <T> proxy(type: Class<T>, call: (Any, String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                call(self, method.name, args.orEmpty())
            })!!
    }
}
