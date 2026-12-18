package com.hebi.quickcut.monetization

internal const val PRODUCT = "quickcut_ad_free"
internal const val PERMANENT = "quickcut_ad_free_lifetime"
internal enum class Plan(val id: String, val period: String) {
    MONTHLY("monthly", "P1M"), YEARLY("yearly", "P1Y"), LIFETIME("lifetime", "once")
}

internal sealed interface Access {
    data object Checking : Access
    data object Unknown : Access
    data object Free : Access
    data object Pending : Access
    data class Verified(val plan: Plan, val expiresMs: Long, val renewing: Boolean) : Access
    data class Lifetime(val alsoSubscribed: Boolean) : Access
}

internal data class Evidence(val product: String, val token: String, val pending: Boolean)
internal data class Rate(
    val planId: String, val period: String, val price: String, val micros: Long,
    val currency: String, val token: String, val introductory: Boolean = false,
)

internal fun rates(entries: List<Rate>): Map<Plan, Rate> = buildMap {
    for (plan in Plan.entries) {
        val rate = entries.singleOrNull { it.planId == plan.id && !it.introductory } ?: continue
        val target = when (plan) {
            Plan.MONTHLY -> 1_000_000_000L
            Plan.YEARLY -> 9_900_000_000L
            Plan.LIFETIME -> 20_000_000_000L
        }
        if (rate.period == plan.period && rate.currency == "KRW" && rate.micros == target &&
            rate.price.isNotBlank() && rate.token.isNotBlank()) put(plan, rate)
    }
}

internal suspend fun resolve(
    evidence: List<Evidence>?,
    nowMs: Long,
    incomplete: Boolean = false,
    verify: suspend (Evidence) -> Access,
): Access {
    if (evidence == null) return Access.Unknown
    val ours = evidence.filter { it.product == PRODUCT || it.product == PERMANENT }
    var unresolved = incomplete
    var lifetime = false
    var latest: Access.Verified? = null
    for (receipt in ours.filterNot { it.pending }.distinctBy { it.token }) {
        val result = if (receipt.token.isBlank()) Access.Unknown else verify(receipt)
        when {
            result is Access.Lifetime && receipt.product == PERMANENT -> lifetime = true
            result is Access.Verified && receipt.product == PRODUCT && result.plan != Plan.LIFETIME &&
                result.expiresMs > nowMs -> {
                if (result.expiresMs > (latest?.expiresMs ?: 0L)) latest = result
            }
            result != Access.Free -> unresolved = true
        }
    }
    if (lifetime) return Access.Lifetime(latest != null || unresolved || ours.any { it.product == PRODUCT && it.pending })
    return latest ?: when {
        unresolved -> Access.Unknown
        ours.any { it.pending } -> Access.Pending
        else -> Access.Free
    }
}

internal fun Access.canStart(plan: Plan, catalog: Map<Plan, Rate>, busy: Boolean): Boolean =
    this == Access.Free && plan in catalog && !busy

internal fun Access.canInitializeAds(home: Boolean, consent: Boolean): Boolean =
    this == Access.Free && home && consent

internal fun Access.allowBanner(home: Boolean, consent: Boolean, initialized: Boolean): Boolean =
    canInitializeAds(home, consent) && initialized
