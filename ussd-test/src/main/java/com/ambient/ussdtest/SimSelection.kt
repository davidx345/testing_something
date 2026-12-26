package com.ambient.ussdtest

/**
 * One active SIM as shown in the UI.
 *
 * [subscriptionId] is what must be passed to
 * `TelephonyManager.createForSubscriptionId` — NOT the slot index. Mixing those
 * up is the classic dual-SIM bug: on many devices slot 0 has subscriptionId 1.
 */
data class SimOption(
    val subscriptionId: Int,
    val slotIndex: Int,
    val carrier: String,
    val displayName: String? = null,
) {
    /** "SIM 1 — MTN-NG — slot 0 — subscriptionId 1" */
    fun label(): String = buildString {
        append("SIM ${slotIndex + 1}")
        if (carrier.isNotBlank()) append(" — $carrier")
        append(" — slot $slotIndex")
        append(" — subscriptionId $subscriptionId")
    }

    /** "MTN-NG" or "SIM 2" when the carrier name is not exposed. */
    fun shortName(): String = carrier.ifBlank { "SIM ${slotIndex + 1}" }
}

/** The outcome of asking the platform for the SIM list. */
sealed interface SimListResult {
    data class Available(val sims: List<SimOption>) : SimListResult

    /** No SIMs, or the platform refused. [reason] is logged verbatim. */
    data class Unavailable(val reason: String) : SimListResult
}

/**
 * Pure decision logic for SIM selection, kept out of the Android classes so the
 * slot/subscriptionId mapping and the fallback path are unit-testable.
 */
object SimSelection {

    /**
     * Builds the options from whatever the platform returned.
     *
     * Returns [SimListResult.Unavailable] with an explicit reason rather than an
     * empty list, because an empty list on screen with no explanation is exactly
     * the dead end this fixes.
     */
    fun from(
        raw: List<Triple<Int, Int, String>>?,
        permissionGranted: Boolean,
    ): SimListResult {
        if (!permissionGranted) {
            return SimListResult.Unavailable("READ_PHONE_STATE not granted")
        }
        if (raw == null) {
            return SimListResult.Unavailable("getActiveSubscriptionInfoList returned null (no telephony or no SIM)")
        }
        if (raw.isEmpty()) {
            return SimListResult.Unavailable("no active subscriptions reported")
        }
        val sims = raw
            .map { (subscriptionId, slotIndex, carrier) ->
                SimOption(subscriptionId, slotIndex, carrier)
            }
            // Slot order is what a human expects to see.
            .sortedBy { it.slotIndex }
        if (sims.none { it.subscriptionId > 0 }) {
            return SimListResult.Unavailable("subscriptions reported with no valid id")
        }
        return SimListResult.Available(sims)
    }

    /**
     * Chooses which SIM to use.
     *
     * Priority: the last selection if it is still present, else SIM 1 (slot 0),
     * else the first available. Returning a SIM here is what makes USSD work on a
     * phone whose "default for calls" is "Ask every time".
     */
    fun choose(sims: List<SimOption>, persistedSubscriptionId: Int?): SimOption? {
        if (sims.isEmpty()) return null
        persistedSubscriptionId?.let { persisted ->
            sims.firstOrNull { it.subscriptionId == persisted }?.let { return it }
        }
        return sims.firstOrNull { it.slotIndex == 0 } ?: sims.first()
    }

    /**
     * True when the OS has no fixed SIM for calls, which is the condition that
     * breaks a plain `sendUssdRequest` and needs the UI note.
     */
    fun needsExplicitChoice(sims: List<SimOption>, defaultVoiceSubscriptionId: Int): Boolean =
        sims.size > 1 && defaultVoiceSubscriptionId <= 0
}
