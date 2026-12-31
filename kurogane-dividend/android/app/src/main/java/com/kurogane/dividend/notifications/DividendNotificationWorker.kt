package com.kurogane.dividend.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.data.JPXTickSizeMaster
import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import com.kurogane.dividend.model.PortfolioMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class DividendNotificationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        JPXTickSizeMaster.load(applicationContext)
        val kind = inputData.getString("kind")?.let { value -> NotificationKind.entries.firstOrNull { it.name == value } }
            ?: return Result.failure()
        val morning = inputData.getBoolean("morning", true)
        if (kind == NotificationKind.PRICE) return runPriceCheckpoint(morning)
        return runDividendCheckpoint(kind, morning)
    }

    private suspend fun runDividendCheckpoint(kind: NotificationKind, morning: Boolean): Result = withContext(Dispatchers.IO) {
        val store = NotificationStore(applicationContext)
        val start = ZonedDateTime.now(NotificationPolicy.japanZone)
        val notifications = DiviewNotifications(applicationContext)
        val diagnostic = store.beginCheck(kind)
        var outcome = NotificationCheckResult.OUTSIDE_WINDOW
        var retry = false
        try {
            if (store.settings().enabled(kind) && NotificationPolicy.withinWindow(start, morning)) {
                outcome = NotificationDeliveryEngine(applicationContext, canPost = { selectedKind ->
                    NotificationPolicy.withinWindow(ZonedDateTime.now(NotificationPolicy.japanZone), morning) &&
                        notifications.run { createChannels(); canPost(DiviewNotifications.channel(selectedKind)) }
                }).run(kind)
            }
        } catch (cancelled: CancellationException) {
            store.finishCheck(diagnostic, NotificationCheckResult.CANCELLED)
            throw cancelled
        } catch (_: Exception) {
            outcome = NotificationCheckResult.FAILED
            retry = true
        }

        val now = ZonedDateTime.now(NotificationPolicy.japanZone)
        if (retry && store.settings().enabled(kind) && runAttemptCount < 3 &&
            NotificationPolicy.withinWindow(now, morning) && notifications.canPost(DiviewNotifications.channel(kind))) {
            store.finishCheck(diagnostic, NotificationCheckResult.RETRY_PENDING)
            return@withContext Result.retry()
        }
        store.finishCheck(diagnostic, outcome)
        // Even if Doze or a reboot delayed the job beyond its allowed delivery
        // window, schedule the next checkpoint rather than carrying the delay forward.
        if (inputData.getBoolean(NotificationScheduler.ANCHORED_DELIVERY_WORK, false) && store.settings().enabled(kind)) {
            NotificationScheduler.anchorNextDeliveryRun(applicationContext, id, kind, morning, now)
        }
        Result.success()
    }

    private suspend fun runPriceCheckpoint(morning: Boolean): Result = withContext(Dispatchers.IO) {
        val store = NotificationStore(applicationContext)
        val settings = store.settings()
        val start = ZonedDateTime.now(NotificationPolicy.japanZone)
        val notifications = DiviewNotifications(applicationContext)
        fun canContinue(): Boolean = settings.priceEnabled && store.settings() == settings &&
            PriceNotificationTiming.withinWindow(ZonedDateTime.now(NotificationPolicy.japanZone), morning) &&
            notifications.canPost(DiviewNotifications.PRICE_CHANNEL)

        val diagnostic = store.beginCheck(NotificationKind.PRICE, expected = settings)
        var outcome = NotificationCheckResult.OUTSIDE_WINDOW
        var retry = false
        var retryAfterSeconds = 0L
        var priceData = NotificationCheckResult.DATA_CHECKED
        var incomplete = false
        try {
            if (settings.priceEnabled && PriceNotificationTiming.withinWindow(start, morning)) {
                notifications.createChannels()
                outcome = NotificationCheckResult.NOT_AVAILABLE
                if (canContinue()) {
                    val cache = NotificationPriceCache(applicationContext)
                    val portfolio = LocalImportStore(applicationContext)
                    val codes = NotificationPolicy.priceAlertCodes(
                        portfolio.loadWatchlist().orEmpty(), portfolio.loadHoldings().orEmpty())
                    val repository = CloudflareMarketRepository()
                    val refresh = PriceNotificationRefresh(cache::read, { missing, date ->
                        repository.fetchTargetedPriceSnapshot(missing, date, requireExactSession = true)
                    }, { snapshot ->
                        var saved = false
                        store.ifCurrent(settings) {
                            if (canContinue()) saved = cache.mergeOnIoThread(snapshot, start.toInstant().toEpochMilli())
                        }
                        saved
                    })
                    val result = refresh.run(codes, TseTradingCalendar.latestCompletedSessionDate(start),
                        runAttemptCount <= PriceNotificationTiming.MAX_RETRIES &&
                            PriceNotificationTiming.mayFetch(start, morning), ::canContinue)
                    retry = result.retry
                    retryAfterSeconds = result.retryAfterSeconds
                    priceData = result.diagnosticResult
                    incomplete = codes.any { it !in result.quotes }
                    if (canContinue()) {
                        outcome = NotificationDeliveryEngine(applicationContext, loadPrices = { result.quotes },
                            canPost = { canContinue() }).run(NotificationKind.PRICE, deliverPriceHitsNow = true)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            store.finishCheck(diagnostic, NotificationCheckResult.CANCELLED)
            throw cancelled
        } catch (_: Exception) {
            outcome = NotificationCheckResult.FAILED
            retry = true
        }
        val now = ZonedDateTime.now(NotificationPolicy.japanZone)
        if (retry && canContinue() && PriceNotificationTiming.canRetry(now, morning, runAttemptCount, retryAfterSeconds)) {
            store.finishCheck(diagnostic, NotificationDiagnostic.priceCheckpointResult(outcome, priceData, incomplete, retryScheduled = true))
            return@withContext Result.retry()
        }
        store.finishCheck(diagnostic, NotificationDiagnostic.priceCheckpointResult(outcome, priceData, incomplete, retryScheduled = false))
        if (inputData.getBoolean(NotificationScheduler.ANCHORED_PRICE_WORK, false) && store.settings().priceEnabled) {
            NotificationScheduler.anchorNextPriceRun(applicationContext, id, morning, now)
        }
        Result.success()
    }
}

/** Delivery stays local and respects the time window enforced by its caller. */
class NotificationDeliveryEngine(
    context: Context,
    private val loadPrices: suspend () -> Map<String, CachedNotificationPrice> = { NotificationPriceCache(context).read() },
    private val now: () -> ZonedDateTime = { ZonedDateTime.now(NotificationPolicy.japanZone) },
    private val canPost: (NotificationKind) -> Boolean = { kind ->
        DiviewNotifications(context).run { createChannels(); canPost(DiviewNotifications.channel(kind)) }
    },
    private val post: (NotificationKind, String, String) -> Boolean = { kind, title, text ->
        val id = when (kind) {
            NotificationKind.PRICE -> DiviewNotifications.PRICE_ID
            NotificationKind.DIVIDEND -> DiviewNotifications.DIVIDEND_ID
            NotificationKind.DIVIDEND_CHANGE -> DiviewNotifications.DIVIDEND_CHANGE_ID
        }
        DiviewNotifications(context).post(id, DiviewNotifications.channel(kind), title, text,
            if (kind == NotificationKind.PRICE) "watchlist" else "annual")
    }
) {
    private val store = NotificationStore(context)
    private val portfolio = LocalImportStore(context)

    suspend fun run(kind: NotificationKind, deliverPriceHitsNow: Boolean = false) = withContext(Dispatchers.IO) {
        deliveryMutex.withLock {
            val settings = store.settings()
            if (!settings.enabled(kind) || !canPost(kind)) return@withLock NotificationCheckResult.NOT_AVAILABLE
            val currentTime = now()
            val nowMillis = currentTime.toInstant().toEpochMilli()
            when (kind) {
                NotificationKind.PRICE -> {
                    val initialStocks = portfolio.loadWatchlist().orEmpty()
                    if (initialStocks.none { it.alertEnabled }) {
                        store.ifCurrent(settings) {
                            store.savePriceStates(emptyMap())
                            store.removePendingPriceAlerts(store.pendingPriceAlerts())
                        }
                        return@withLock NotificationCheckResult.NO_TARGETS
                    }

                    val prices = loadPrices()
                    val stocks = portfolio.loadWatchlist().orEmpty()
                    val holdings = portfolio.loadHoldings().orEmpty()
                    val previousStates = store.priceStates()
                    val plan = NotificationPolicy.priceAlerts(stocks, holdings, prices, previousStates, currentTime)
                    if (store.settings() != settings || !canPost(kind)) return@withLock NotificationCheckResult.NOT_AVAILABLE
                    store.ifCurrent(settings) {
                        val hitCodes = plan.hits.mapTo(mutableSetOf()) { normalizeJapaneseSecurityCode(it.stock.code) }
                        val statesToPersist = plan.states.toMutableMap()
                        hitCodes.forEach { code ->
                            previousStates[code]?.let { statesToPersist[code] = it } ?: statesToPersist.remove(code)
                        }
                        store.savePriceStates(statesToPersist)
                        val enabledCodes = stocks.filter { it.alertEnabled }
                            .map { normalizeJapaneseSecurityCode(it.code) }.toSet()
                        val cancelled = store.pendingPriceAlerts().filter { pending ->
                            // For a scheduled checkpoint, recreate any alert from this session's quote.
                            // A durable queue left by the prior app may contain an older price.
                            deliverPriceHitsNow || pending.code !in enabledCodes ||
                                pending.code !in plan.eligibleCodes || plan.states[pending.code]?.ready != true
                        }
                        store.removePendingPriceAlerts(cancelled)
                        val deliverAt = if (deliverPriceHitsNow) nowMillis
                            else NotificationPolicy.nextDeliveryAt(now()).toInstant().toEpochMilli()
                        store.queuePendingPriceAlerts(plan.hits.map { hit ->
                            PendingPriceAlert(
                                code = hit.stock.code,
                                name = hit.stock.name,
                                currency = hit.stock.currency,
                                price = hit.price,
                                yield = hit.yield,
                                targetYield = hit.stock.targetYield,
                                held = hit.held,
                                deliverAtMillis = deliverAt,
                                sourceLabel = hit.sourceLabel,
                                processedBy = hit.processedBy
                            )
                        })
                    }
                    if (store.settings() == settings && canPost(kind)) {
                        deliverPendingPriceAlerts(settings, nowMillis, plan.states)
                    } else NotificationCheckResult.NOT_AVAILABLE
                }
                NotificationKind.DIVIDEND -> deliverPendingDividendRights(settings, nowMillis)
                NotificationKind.DIVIDEND_CHANGE -> deliverPendingDividendChanges(settings, nowMillis)
            }
        }
    }

    private fun deliverPendingPriceAlerts(
        settings: NotificationSettings,
        nowMillis: Long,
        currentStates: Map<String, PriceAlertState>
    ): NotificationCheckResult {
        val pending = store.pendingPriceAlerts(nowMillis)
        if (pending.isEmpty()) return NotificationCheckResult.NO_PENDING
        val details = pending.take(5).joinToString("\n") { event ->
            val held = if (event.held) "・保有中" else ""
            val quote = "${event.name.take(70)} (${event.code})$held：取得株価 ${event.currency}${com.kurogane.dividend.model.formatStockPriceDisplay(event.price, event.code)} / 利回り ${String.format(Locale.JAPAN, "%.2f", event.yield)}% / 目標 ${String.format(Locale.JAPAN, "%.2f", event.targetYield)}%"
            val source = event.sourceLabel?.let { label ->
                "出典: $label" + event.processedBy?.let { "（加工: $it）" }.orEmpty()
            }
            if (source.isNullOrBlank()) quote else "$quote\n$source"
        } + if (pending.size > 5) "\nほか${pending.size - 5}銘柄" else ""
        var sent = false
        store.ifCurrent(settings) {
            if (canPost(NotificationKind.PRICE) && post(NotificationKind.PRICE, "${pending.size}銘柄が目標利回りに到達", details)) {
                val notifiedDate = java.time.Instant.ofEpochMilli(nowMillis)
                    .atZone(NotificationPolicy.japanZone)
                    .toLocalDate()
                    .toString()
                val states = store.priceStates().toMutableMap()
                pending.forEach { event ->
                    val code = normalizeJapaneseSecurityCode(event.code)
                    val state = currentStates[code] ?: states[code]
                    if (state != null) states[code] = state.copy(notifiedDate = notifiedDate)
                }
                store.savePriceStates(states)
                store.removePendingPriceAlerts(pending)
                sent = true
            }
        }
        return if (sent) NotificationCheckResult.POSTED else NotificationCheckResult.NOT_AVAILABLE
    }

    private fun deliverPendingDividendRights(settings: NotificationSettings, nowMillis: Long): NotificationCheckResult {
        val pending = store.pendingDividendRightsEvents(nowMillis)
        if (pending.isEmpty()) return NotificationCheckResult.NO_PENDING
        val dateFormat = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.JAPAN)
        val details = pending.take(5).joinToString("\n") { pendingEvent ->
            val event = pendingEvent.event
            "${event.name.take(50)} (${event.code})：取得済み日程の権利確定日 ${event.recordDate.format(dateFormat)} を経過しました。配当額・入金日は会社発表や証券口座で確認してください。"
        } + if (pending.size > 5) "\nほか${pending.size - 5}銘柄" else ""
        var sent = false
        store.ifCurrent(settings) {
            if (canPost(NotificationKind.DIVIDEND) && post(NotificationKind.DIVIDEND,
                    "配当権利確定日を経過：${pending.size}銘柄", details)) {
                store.removePendingDividendRightsEvents(pending)
                sent = true
            }
        }
        return if (sent) NotificationCheckResult.POSTED else NotificationCheckResult.NOT_AVAILABLE
    }

    private fun deliverPendingDividendChanges(settings: NotificationSettings, nowMillis: Long): NotificationCheckResult {
        val pending = store.pendingDividendChanges(nowMillis)
        if (pending.isEmpty()) return NotificationCheckResult.NO_PENDING
        val increased = pending.count { it.isIncrease }
        val decreased = pending.size - increased
        val title = buildList {
            if (increased > 0) add("増配 ${increased}銘柄")
            if (decreased > 0) add("減配 ${decreased}銘柄")
        }.joinToString("・") + "のお知らせ"
        val details = pending.take(8).joinToString("\n") { event ->
            val direction = if (event.isIncrease) "増配" else "減配"
            "${event.name.take(50)} (${event.code})：${event.fiscalYear}年度 $direction / 1株配当 ¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(event.previousDps)} → ¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(event.currentDps)}"
        } + if (pending.size > 8) "\nほか${pending.size - 8}銘柄" else ""
        var sent = false
        store.ifCurrent(settings) {
            if (canPost(NotificationKind.DIVIDEND_CHANGE) && post(NotificationKind.DIVIDEND_CHANGE, title, details)) {
                store.removeDividendChangeEvents(pending)
                sent = true
            }
        }
        return if (sent) NotificationCheckResult.POSTED else NotificationCheckResult.NOT_AVAILABLE
    }

    companion object {
        private val deliveryMutex = Mutex()
    }
}
