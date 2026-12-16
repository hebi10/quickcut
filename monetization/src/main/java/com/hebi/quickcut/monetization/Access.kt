package com.hebi.quickcut.monetization

internal const val PRODUCT = "quickcut_ad_free"
internal enum class Plan(val id: String, val period: String) {
    MONTHLY("monthly", "P1M"), YEARLY("yearly", "P1Y")
}

internal sealed interface Access {
    data object Checking : Access
    data object Unknown : Access
    data object Free : Access
    data object Pending : Access
    data class Verified(val plan: Plan, val expiresMs: Long, val renewing: Boolean) : Access
}

internal data class Evidence(val product: String, val token: String, val pending: Boolean)
internal data class Rate(
    val planId: String, val period: String, val price: String, val micros: Long,
    val currency: String, val token: String, val introductory: Boolean = false,
)

internal fun rates(entries: List<Rate>): Map<Plan, Rate> = emptyMap()

internal suspend fun resolve(
    evidence: List<Evidence>?,
    nowMs: Long,
    verify: suspend (String) -> Access,
): Access = Access.Unknown

internal fun Access.canStart(plan: Plan, catalog: Map<Plan, Rate>, busy: Boolean): Boolean = false

internal fun Access.allowBanner(home: Boolean, consent: Boolean, initialized: Boolean): Boolean = false
