package com.ambient.ussdtest

/**
 * The single source of truth for TEST MODE.
 *
 * Deliberately a tiny process-wide flag rather than a preference: it must reset
 * to OFF on every launch, so a test override can never be left enabled by
 * accident on the next run.
 *
 * What it can do: allow the automatic "1" reply on a menu that mentions
 * Sign Up / Register, which would otherwise hand off.
 *
 * What it can NEVER do: bypass the credential stop. PIN, OTP, password,
 * authorisation and transaction confirmation still stop the flow dead — see
 * [UssdParser.decide], where the credential check runs before this flag is even
 * consulted.
 */
object UssdTestMode {
    @Volatile
    var allowSignUpReply: Boolean = false
}
