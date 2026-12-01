package net.steampp.wattkit.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot requests that cross screen boundaries (home shortcuts, deep links, tiles).
 * Each flag stays raised until the target screen consumes it, so a request raised while
 * that screen is not composed is never lost. Nothing here survives process death.
 */
object UiIntents {
    private val _pendingAddRule = MutableStateFlow(false)
    val pendingAddRule = _pendingAddRule.asStateFlow()
    fun requestAddRule() { _pendingAddRule.value = true }
    fun consumeAddRule() { _pendingAddRule.value = false }

    private val _pendingCopyToken = MutableStateFlow(false)
    val pendingCopyToken = _pendingCopyToken.asStateFlow()
    fun requestCopyToken() { _pendingCopyToken.value = true }
    fun consumeCopyToken() { _pendingCopyToken.value = false }

    /** Empty string means "focus the diagnosis input"; a non-empty value pre-fills the host. */
    private val _pendingDiagnosisPrefill = MutableStateFlow<String?>(null)
    val pendingDiagnosisPrefill = _pendingDiagnosisPrefill.asStateFlow()
    fun requestDiagnosis(prefill: String? = null) { _pendingDiagnosisPrefill.value = prefill.orEmpty() }
    fun consumeDiagnosis() { _pendingDiagnosisPrefill.value = null }

    private val _pendingSubscriptionUrl = MutableStateFlow<String?>(null)
    val pendingSubscriptionUrl = _pendingSubscriptionUrl.asStateFlow()
    fun requestSubscriptionReview(url: String) { _pendingSubscriptionUrl.value = url }
    fun consumeSubscriptionReview(url: String) { _pendingSubscriptionUrl.compareAndSet(url, null) }
}
