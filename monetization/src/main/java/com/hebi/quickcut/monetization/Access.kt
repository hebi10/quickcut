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

internal fun rates(entries: List<Rate>): Map<Plan, Rate> = buildMap {
    for (plan in Plan.entries) {
        val rate = entries.singleOrNull { it.planId == plan.id && !it.introductory } ?: continue
        val target = if (plan == Plan.MONTHLY) 1_000_000_000L else 9_900_000_000L
        if (rate.period == plan.period && rate.currency == "KRW" && rate.micros == target &&
            rate.price.isNotBlank() && rate.token.isNotBlank()) put(plan, rate)
    }
}

internal suspend fun resolve(
    evidence: List<Evidence>?,
    nowMs: Long,
    verify: suspend (String) -> Access,
): Access {
    if (evidence == null) return Access.Unknown
    val ours = evidence.filter { it.product == PRODUCT }
    var unresolved = false
    var latest: Access.Verified? = null
    for (receipt in ours.filterNot { it.pending }.distinctBy { it.token }) {
        val result = if (receipt.token.isBlank()) Access.Unknown else verify(receipt.token)
        when {
            result is Access.Verified && result.expiresMs > nowMs -> {
                if (result.expiresMs > (latest?.expiresMs ?: 0L)) latest = result
            }
            result != Access.Free -> unresolved = true
        }
    }
    return latest ?: when {
        unresolved -> Access.Unknown
        ours.any { it.pending } -> Access.Pending
        else -> Access.Free
    }
}

internal fun Access.canStart(plan: Plan, catalog: Map<Plan, Rate>, busy: Boolean): Boolean =
    this == Access.Free && plan in catalog && !busy

internal fun Access.allowBanner(home: Boolean, consent: Boolean, initialized: Boolean): Boolean =
    this == Access.Free && home && consent && initialized
