package com.kmnexus.codexmeter.app

import com.kmnexus.codexmeter.data.currency.ExchangeRateReader
import com.kmnexus.codexmeter.data.local.dao.ProviderAccountDao
import com.kmnexus.codexmeter.data.local.dao.QuotaSnapshotDao
import com.kmnexus.codexmeter.data.local.dao.RefreshAttemptDao
import com.kmnexus.codexmeter.data.repository.toDomain
import com.kmnexus.codexmeter.domain.currency.CurrencyPreferenceReader
import com.kmnexus.codexmeter.domain.currency.CurrencyPreferences
import com.kmnexus.codexmeter.domain.currency.ExchangeRates
import com.kmnexus.codexmeter.domain.currency.withConvertedBalance
import com.kmnexus.codexmeter.domain.model.AccountStatus
import com.kmnexus.codexmeter.domain.model.ProviderAccount
import com.kmnexus.codexmeter.domain.model.ProviderId
import com.kmnexus.codexmeter.domain.model.QuotaWindowId
import com.kmnexus.codexmeter.domain.quota.CurrentQuotaStateFactory
import com.kmnexus.codexmeter.domain.quota.QuotaWindow
import com.kmnexus.codexmeter.domain.settings.NotificationPreferenceReader
import com.kmnexus.codexmeter.domain.settings.NotificationPreferences
import com.kmnexus.codexmeter.providers.ProviderRegistry
import com.kmnexus.codexmeter.domain.refresh.RefreshAttempt
import com.kmnexus.codexmeter.domain.refresh.RefreshAttemptStatus
import com.kmnexus.codexmeter.widget.DualUsageBar
import com.kmnexus.codexmeter.widget.DualUsageErrorReason
import com.kmnexus.codexmeter.widget.DualUsageRow
import com.kmnexus.codexmeter.widget.DualUsageRowStatus
import com.kmnexus.codexmeter.widget.DualUsageWidgetState
import com.kmnexus.codexmeter.widget.DualUsageWidgetStateLoader
import com.kmnexus.codexmeter.widget.WidgetQuotaConfiguration
import com.kmnexus.codexmeter.widget.WidgetQuotaState
import com.kmnexus.codexmeter.widget.WidgetQuotaStateFactory
import com.kmnexus.codexmeter.widget.WidgetQuotaStateLoader
import java.time.Clock

internal class WidgetQuotaStateRepository(
    private val providerAccountDao: ProviderAccountDao,
    private val quotaSnapshotDao: QuotaSnapshotDao,
    private val refreshAttemptDao: RefreshAttemptDao,
    private val currentQuotaStateFactory: CurrentQuotaStateFactory = CurrentQuotaStateFactory(),
    private val widgetQuotaStateFactory: WidgetQuotaStateFactory = WidgetQuotaStateFactory(),
    private val notificationPreferenceReader: NotificationPreferenceReader = DefaultWidgetNotificationPreferenceReader,
    private val currencyPreferenceReader: CurrencyPreferenceReader = DefaultWidgetCurrencyPreferenceReader,
    private val exchangeRateReader: ExchangeRateReader = DefaultWidgetExchangeRateReader,
    private val clock: Clock,
) : WidgetQuotaStateLoader, DualUsageWidgetStateLoader {
    override suspend fun loadWidgetQuotaState(configuration: WidgetQuotaConfiguration): WidgetQuotaState {
        val providerId = configuration.providerId?.takeIf { it.isNotBlank() }
        val localAccountId = configuration.localAccountId?.takeIf { it.isNotBlank() }
        if (providerId == null || localAccountId == null) {
            return widgetQuotaStateFactory.unconfigured(hasAccounts = hasSelectableAccount())
        }
        val account = providerAccountDao.getById(localAccountId)
            ?.toDomain()
            ?.takeIf { it.providerId.value == providerId }
            ?: return widgetQuotaStateFactory.unconfigured(hasAccounts = hasSelectableAccount())

        val latestSnapshot = quotaSnapshotDao.getLatestForAccount(
            providerId = account.providerId.value,
            localAccountId = account.localAccountId.value,
        )?.toDomain()
        val latestAttempt = refreshAttemptDao.getLatestForAccount(
            providerId = account.providerId.value,
            localAccountId = account.localAccountId.value,
        )?.toDomain()
        val primaryWindowId = configuration.selectedWindowIds.firstOrNull()
            ?.let(::QuotaWindowId)
            ?: DEFAULT_WIDGET_PRIMARY_WINDOW_ID
        val currentQuotaState = currentQuotaStateFactory.create(
            account = account,
            latestSnapshot = latestSnapshot,
            latestAttempt = latestAttempt,
            now = clock.instant(),
            primaryWindowId = primaryWindowId,
        )
        val currency = currencyPreferenceReader.currencyPreferences()
        val rates = exchangeRateReader.currentRates()
        val convertedState = currentQuotaState.let { state ->
            state.copy(
                snapshot = state.snapshot?.copy(
                    windows = state.snapshot.windows.map { it.withConvertedBalance(currency.targetCurrency, rates) },
                ),
                primaryWindow = state.primaryWindow?.withConvertedBalance(currency.targetCurrency, rates),
                secondaryWindows = state.secondaryWindows.map { it.withConvertedBalance(currency.targetCurrency, rates) },
            )
        }
        return widgetQuotaStateFactory.create(
            state = convertedState,
            notificationPreferences = notificationPreferenceReader.notificationPreferences(),
            selectedWindowIds = configuration.selectedWindowIds,
        )
    }

    override suspend fun loadDualUsageWidgetState(): DualUsageWidgetState {
        val accounts = providerAccountDao.listAll()
            .map { it.toDomain() }
            .filter { it.status == AccountStatus.Active || it.status == AccountStatus.NeedsReauth }
        return DualUsageWidgetState(
            codex = dualUsageRow(accounts, ProviderRegistry.CODEX, CODEX_FIVE_HOUR_ID, CODEX_WEEKLY_ID),
            claude = dualUsageRow(accounts, ProviderRegistry.CLAUDE, CLAUDE_FIVE_HOUR_ID, CLAUDE_WEEKLY_ID),
        )
    }

    private suspend fun dualUsageRow(
        accounts: List<ProviderAccount>,
        providerId: ProviderId,
        fiveHourWindowId: String,
        weeklyWindowId: String,
    ): DualUsageRow {
        val account = accounts
            .filter { it.providerId == providerId }
            .minByOrNull { if (it.status == AccountStatus.Active) 0 else 1 }
            ?: return DualUsageRow(DualUsageRowStatus.NotConnected)
        val snapshot = quotaSnapshotDao.getLatestForAccount(
            providerId = account.providerId.value,
            localAccountId = account.localAccountId.value,
        )?.toDomain()
        val latestAttempt = refreshAttemptDao.getLatestForAccount(
            providerId = account.providerId.value,
            localAccountId = account.localAccountId.value,
        )?.toDomain()
        // Never show an old snapshot as if it were current: if the newest refresh failed, or the
        // account needs signing in again, show why instead of the last numbers.
        val failedAttempt = latestAttempt?.takeIf { it.status == RefreshAttemptStatus.Failed }
        val failedSinceLastSuccess = failedAttempt != null &&
            (snapshot == null || !failedAttempt.startedAt.isBefore(snapshot.fetchedAt))
        if (account.status == AccountStatus.NeedsReauth || failedSinceLastSuccess) {
            val reason = if (account.status == AccountStatus.NeedsReauth) {
                DualUsageErrorReason.SignInAgain
            } else {
                failedAttempt?.dualUsageErrorReason() ?: DualUsageErrorReason.Unknown
            }
            return DualUsageRow(
                status = DualUsageRowStatus.Error,
                fetchedAtEpochSeconds = (latestAttempt?.finishedAt ?: latestAttempt?.startedAt)?.epochSecond,
                errorReason = reason,
                errorDetail = latestAttempt?.dualUsageErrorDetail(),
            )
        }
        val windows = snapshot?.windows.orEmpty()
        val fiveHour = windows.firstOrNull { it.windowId.value == fiveHourWindowId }?.toDualUsageBar(FIVE_HOUR_SECONDS)
        val weekly = windows.firstOrNull { it.windowId.value == weeklyWindowId }?.toDualUsageBar(WEEK_SECONDS)
        val status = if (fiveHour == null && weekly == null) DualUsageRowStatus.NoData else DualUsageRowStatus.Ok
        return DualUsageRow(
            status = status,
            fiveHour = fiveHour,
            weekly = weekly,
            fetchedAtEpochSeconds = snapshot?.fetchedAt?.epochSecond,
        )
    }

    private fun RefreshAttempt.dualUsageErrorReason(): DualUsageErrorReason {
        val code = errorCode?.lowercase().orEmpty()
        return when {
            userActionRequired == true || httpStatus == 401 || httpStatus == 403 ||
                code in DUAL_AUTH_ERROR_CODES || "auth" in code || "token" in code -> DualUsageErrorReason.SignInAgain
            httpStatus == 429 || "rate" in code -> DualUsageErrorReason.RateLimited
            httpStatus != null && httpStatus in 500..599 -> DualUsageErrorReason.ServerError
            httpStatus == null && (code.isEmpty() || "network" in code || "timeout" in code ||
                "offline" in code || "dns" in code || "connect" in code) -> DualUsageErrorReason.Offline
            else -> DualUsageErrorReason.Unknown
        }
    }

    private fun RefreshAttempt.dualUsageErrorDetail(): String? =
        httpStatus?.let { "HTTP $it" } ?: errorCode?.takeIf { it.isNotBlank() }

    private fun QuotaWindow.toDualUsageBar(defaultWindowSeconds: Long): DualUsageBar? {
        val used = usedPercent ?: return null
        return DualUsageBar(
            usedPercent = used,
            resetAtEpochSeconds = resetAt?.epochSecond,
            windowSeconds = limitWindowSeconds?.toLong()?.takeIf { it > 0 } ?: defaultWindowSeconds,
        )
    }

    private suspend fun hasSelectableAccount(): Boolean =
        providerAccountDao.listAll().any { it.toDomain().status != AccountStatus.Deleted }
}

private object DefaultWidgetNotificationPreferenceReader : NotificationPreferenceReader {
    override suspend fun notificationPreferences(): NotificationPreferences = NotificationPreferences()
}

private object DefaultWidgetCurrencyPreferenceReader : CurrencyPreferenceReader {
    override suspend fun currencyPreferences(): CurrencyPreferences = CurrencyPreferences()
}

private object DefaultWidgetExchangeRateReader : ExchangeRateReader {
    override suspend fun currentRates(): ExchangeRates? = null
}

private val DEFAULT_WIDGET_PRIMARY_WINDOW_ID = QuotaWindowId("five_hour")

private val DUAL_AUTH_ERROR_CODES = setOf(
    "auth_required",
    "reauth_required",
    "invalid_grant",
    "refresh_token_expired",
    "refresh_token_invalid",
    "refresh_token_invalidated",
    "refresh_token_reused",
    "refresh_token_revoked",
)
private const val CODEX_FIVE_HOUR_ID = "five_hour"
private const val CODEX_WEEKLY_ID = "weekly"
private const val CLAUDE_FIVE_HOUR_ID = "claude_5h_window"
private const val CLAUDE_WEEKLY_ID = "claude_7d_window"
private const val FIVE_HOUR_SECONDS = 5L * 60 * 60
private const val WEEK_SECONDS = 7L * 24 * 60 * 60
