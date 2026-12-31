package com.kurogane.dividend.viewmodel

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Owns the display preference schema and its observable UI state. */
internal class DisplaySettings(
    private val displayPreferences: SharedPreferences,
    private val onSaveFailure: () -> Unit
) {
    private val _watchlistSortSelection = MutableStateFlow(loadWatchlistSortSelection())
    val watchlistSortSelection: StateFlow<WatchlistSortSelection?> = _watchlistSortSelection.asStateFlow()

    private val _isPrivacyActive = MutableStateFlow(displayPreferences.getBoolean("mask_at_startup", false))
    val isPrivacyActive: StateFlow<Boolean> = _isPrivacyActive.asStateFlow()

    private val _themeMode = MutableStateFlow(displayPreferences.getString("theme_mode", "system") ?: "system")
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _isOledBlack = MutableStateFlow(displayPreferences.getBoolean("oled_black", false))
    val isOledBlack: StateFlow<Boolean> = _isOledBlack.asStateFlow()

    private val _selectedAccent = MutableStateFlow(displayPreferences.getString("selected_accent", "emerald") ?: "emerald")
    val selectedAccent: StateFlow<String> = _selectedAccent.asStateFlow()

    private val _taxRateMode = MutableStateFlow(displayPreferences.getString("tax_rate_mode", "gross") ?: "gross")
    val taxRateMode: StateFlow<String> = _taxRateMode.asStateFlow()
    private val _maskAtStartup = MutableStateFlow(displayPreferences.getBoolean("mask_at_startup", false))
    val maskAtStartup: StateFlow<Boolean> = _maskAtStartup.asStateFlow()

    private val _calculationBasis = MutableStateFlow(displayPreferences.getString("calculation_basis", "eval") ?: "eval")
    val calculationBasis = _calculationBasis.asStateFlow()
    private val _roadmapTargetYield = MutableStateFlow(displayPreferences.getFloat("roadmap_target_yield", 4f).toDouble())
    val roadmapTargetYield = _roadmapTargetYield.asStateFlow()
    private val _growthSimulatorMonthlyContribution = MutableStateFlow(
        displayPreferences.getLong("growth_simulator_monthly_contribution", 30_000L).coerceIn(0L, 1_000_000L)
    )
    val growthSimulatorMonthlyContribution = _growthSimulatorMonthlyContribution.asStateFlow()
    private val _growthSimulatorDividendYield = MutableStateFlow(
        displayPreferences.getInt("growth_simulator_dividend_yield_tenths", 40).coerceIn(0, 300) / 10.0
    )
    val growthSimulatorDividendYield = _growthSimulatorDividendYield.asStateFlow()
    private val _compositionThreshold = MutableStateFlow(displayPreferences.getInt("composition_threshold", 5).coerceIn(1, 10))
    val compositionThreshold = _compositionThreshold.asStateFlow()
    private val _compositionOtherEnabled = MutableStateFlow(displayPreferences.getBoolean("composition_other_enabled", true))
    val compositionOtherEnabled = _compositionOtherEnabled.asStateFlow()
    private val _compositionChartMode = MutableStateFlow(
        displayPreferences.getString("composition_chart_mode", "dividend")
            ?.takeIf { it == "holding" || it == "dividend" }
            ?: "dividend"
    )
    val compositionChartMode = _compositionChartMode.asStateFlow()
    private val _roadmapShareTab = MutableStateFlow(displayPreferences.getInt("roadmap_share_tab", 0))
    val roadmapShareTab = _roadmapShareTab.asStateFlow()
    private val _roadmapShareMasked = MutableStateFlow(displayPreferences.getBoolean("roadmap_share_masked", _maskAtStartup.value))
    val roadmapShareMasked = _roadmapShareMasked.asStateFlow()

    private fun saveDisplaySetting(editor: SharedPreferences.Editor, update: () -> Unit) {
        if (editor.commit()) update()
        else onSaveFailure()
    }

    private fun loadWatchlistSortSelection(): WatchlistSortSelection? {
        val criteria = displayPreferences.getString("watchlist_sort_criteria", null)
            ?.takeIf { it in WATCHLIST_SORT_CRITERIA }
            ?: return null
        val direction = displayPreferences.getString("watchlist_sort_direction", null)
            ?.takeIf { it in WATCHLIST_SORT_DIRECTIONS }
            ?: return null
        return WatchlistSortSelection(criteria, direction)
    }

    fun saveWatchlistSortSelection(criteria: String, direction: String): Boolean {
        if (criteria !in WATCHLIST_SORT_CRITERIA || direction !in WATCHLIST_SORT_DIRECTIONS) return false
        val selection = WatchlistSortSelection(criteria, direction)
        if (_watchlistSortSelection.value == selection) return true
        val saved = displayPreferences.edit()
            .putString("watchlist_sort_criteria", criteria)
            .putString("watchlist_sort_direction", direction)
            .commit()
        if (!saved) {
            onSaveFailure()
            return false
        }
        _watchlistSortSelection.value = selection
        return true
    }

    fun setCalculationBasis(basis: String) {
        if (basis !in setOf("eval", "cost")) return
        saveDisplaySetting(displayPreferences.edit().putString("calculation_basis", basis)) { _calculationBasis.value = basis }
    }

    fun setRoadmapTargetYield(value: Double) {
        if (value !in setOf(3.5, 4.0, 4.5)) return
        saveDisplaySetting(displayPreferences.edit().putFloat("roadmap_target_yield", value.toFloat())) { _roadmapTargetYield.value = value }
    }

    fun setGrowthSimulatorMonthlyContribution(value: Long) {
        val bounded = value.coerceIn(0L, 1_000_000L)
        saveDisplaySetting(displayPreferences.edit().putLong("growth_simulator_monthly_contribution", bounded)) {
            _growthSimulatorMonthlyContribution.value = bounded
        }
    }

    fun setGrowthSimulatorDividendYield(value: Double) {
        val tenths = kotlin.math.round(value * 10.0).toInt().coerceIn(0, 300)
        saveDisplaySetting(displayPreferences.edit().putInt("growth_simulator_dividend_yield_tenths", tenths)) {
            _growthSimulatorDividendYield.value = tenths / 10.0
        }
    }

    fun setCompositionThreshold(value: Int) {
        if (value !in 1..10) return
        updateCompositionThreshold(value)
        persistCompositionThreshold()
    }

    fun updateCompositionThreshold(value: Int) {
        if (value in 1..10 && _compositionThreshold.value != value) {
            _compositionThreshold.value = value
        }
    }

    fun persistCompositionThreshold() {
        val value = _compositionThreshold.value
        if (displayPreferences.getInt("composition_threshold", 5) == value) return
        if (!displayPreferences.edit().putInt("composition_threshold", value).commit()) {
            _compositionThreshold.value = displayPreferences.getInt("composition_threshold", 5).coerceIn(1, 10)
            onSaveFailure()
        }
    }

    fun setCompositionOtherEnabled(enabled: Boolean) {
        saveDisplaySetting(displayPreferences.edit().putBoolean("composition_other_enabled", enabled)) { _compositionOtherEnabled.value = enabled }
    }

    fun setCompositionChartMode(mode: String): Boolean {
        if (mode !in setOf("holding", "dividend")) return false
        if (_compositionChartMode.value == mode) return true
        if (!displayPreferences.edit().putString("composition_chart_mode", mode).commit()) {
            onSaveFailure()
            return false
        }
        _compositionChartMode.value = mode
        return true
    }

    fun setRoadmapShareTab(value: Int) {
        if (value !in 0..1) return
        saveDisplaySetting(displayPreferences.edit().putInt("roadmap_share_tab", value)) { _roadmapShareTab.value = value }
    }

    fun setRoadmapShareMasked(value: Boolean) {
        saveDisplaySetting(displayPreferences.edit().putBoolean("roadmap_share_masked", value)) { _roadmapShareMasked.value = value }
    }

    private val _usTaxDeduction = MutableStateFlow(displayPreferences.getBoolean("us_tax_deduction", true))
    val usTaxDeduction = _usTaxDeduction.asStateFlow()
    private val _biometricEnabled = MutableStateFlow(displayPreferences.getBoolean("biometric_enabled", false))
    val biometricEnabled = _biometricEnabled.asStateFlow()
    fun setUsTaxDeduction(enabled: Boolean) {
        _usTaxDeduction.value = enabled
        displayPreferences.edit().putBoolean("us_tax_deduction", enabled).apply()
    }

    fun setBiometricEnabled(enabled: Boolean): Boolean {
        // The activity only calls this after a successful system authentication.
        if (!displayPreferences.edit().putBoolean("biometric_enabled", enabled).commit()) return false
        _biometricEnabled.value = enabled
        return true
    }

    fun setThemeMode(mode: String) {
        _themeMode.value = mode
        displayPreferences.edit().putString("theme_mode", mode).apply()
    }

    fun setIsOledBlack(active: Boolean) {
        _isOledBlack.value = active
        displayPreferences.edit().putBoolean("oled_black", active).apply()
    }

    fun setSelectedAccent(accent: String) {
        _selectedAccent.value = accent
        displayPreferences.edit().putString("selected_accent", accent).apply()
    }

    fun setTaxRateMode(mode: String) {
        if (mode !in setOf("gross", "net")) return
        _taxRateMode.value = mode
        displayPreferences.edit().putString("tax_rate_mode", mode).apply()
    }

    fun setMaskAtStartup(mask: Boolean) {
        _maskAtStartup.value = mask
        displayPreferences.edit().putBoolean("mask_at_startup", mask).apply()
    }

    fun togglePrivacy() {
        _isPrivacyActive.update { !it }
    }

    fun clearPersistedSettingsForReset(): Boolean =
        displayPreferences.edit().clear().putBoolean("popular_r2_holdings_seeded_v1", true).commit()

    fun resetWatchlistSort() {
        _watchlistSortSelection.value = null
    }

    fun restoreDisplayDefaults() {
        _themeMode.value = "system"
        _selectedAccent.value = "emerald"
        _isOledBlack.value = false
        _isPrivacyActive.value = false
        _maskAtStartup.value = false
        _calculationBasis.value = "eval"
        _roadmapTargetYield.value = 4.0
        _growthSimulatorMonthlyContribution.value = 30_000L
        _growthSimulatorDividendYield.value = 4.0
        _compositionThreshold.value = 5
        _compositionOtherEnabled.value = true
        _compositionChartMode.value = "dividend"
        _roadmapShareTab.value = 0
        _roadmapShareMasked.value = false
        _taxRateMode.value = "gross"
        _usTaxDeduction.value = true
        _biometricEnabled.value = false
    }

    private companion object {
        val WATCHLIST_SORT_CRITERIA = setOf("ach", "yield", "price", "code")
        val WATCHLIST_SORT_DIRECTIONS = setOf("asc", "desc")
    }
}
