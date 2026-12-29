package com.ambient.android.bank

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ambient.android.agent.ActionExecutor
import com.ambient.android.agent.AgentDevice
import com.ambient.android.agent.Planner
import com.ambient.android.agent.ScreenReader
import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.ProbeLog
import com.ambient.android.settings.AiSettingsStore
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** All bank work shares BankSession's serial worker. Only native code sees the saved transaction PIN. */
class AuthorizedTransferRunner(private val context: Context, private val bank: BankSession,
    private val access: DisplayAccessibility, private val worker: Executor, private val grants: TransferGrants,
    private val status: (Map<String, Any?>) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    @Volatile var running = false
        private set
    private var token = ""
    private var request: TransferRequest? = null
    @Volatile private var planner: Planner? = null
    private var enteredAccount = false
    private var enteredAmount = false
    private var reviewed = false
    private var commitAttempted = false
    private var pinAttempted = false
    private var pinSubmitAttempted = false
    private val restrictedOtpTokens = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var enteredOtp: String? = null
    private var submittedOtp: String? = null
    private var submittedRoles = HashSet<String>()
    private var submittedLabels = HashSet<String>()
    private var oldReferences = HashSet<String>()
    private var steps = 0
    private var loginStages = HashSet<String>()
    private var expectedBankVersion = -1
    private var quietFrames = 0
    private val ledger = TransferAttemptLedger(context)

    fun start(authToken: String) {
        check(!running) { "A transfer is already running" }
        val approved = grants.claim(authToken)
        check(BankTargetStore(context).selected() == approved.packageName &&
            InstalledBankApps(context).signer(approved.packageName) == approved.signer) { "Selected bank changed after authorization" }
        TransferExecutionState.begin(authToken)
        token = authToken; request = approved
        enteredAccount = false; enteredAmount = false; reviewed = false; commitAttempted = false; pinAttempted = false; pinSubmitAttempted = false
        enteredOtp = null; submittedOtp = null
        submittedRoles = HashSet()
        submittedLabels = HashSet(); oldReferences = HashSet()
        steps = 0; quietFrames = 0; loginStages = HashSet()
        running = true
        val expected = generation.incrementAndGet()
        worker.execute {
            try {
                if (!active(expected)) return@execute
                ledger.available(approved)
                bank.start()
                if (!active(expected)) { bank.stop(); return@execute }
                expectedBankVersion = bank.sessionVersion
                val cfg = AiSettingsStore(context).load()
                check(cfg.apiKey.isNotBlank()) { "Set an OpenAI test key before running a transfer" }
                planner = Planner(cfg, "Prepare a bank transfer to " + approved.name + " at " + approved.bank +
                    ". The account and amount are held locally. Select the account and amount fields; native code supplies their values. " +
                    "Do not type secrets or authorize a payment. Native code performs the authorized final step after verifying the bank details.", {})
                emit("TRANSFER_RUNNING")
                schedule(expected, 3000)
            } catch (error: Exception) { if (active(expected)) failure(error, expected) }
        }
    }
    private fun active(expected: Int) = running && generation.get() == expected
    private fun allowed(expected: Int): TransferRequest {
        check(active(expected)) { "Transfer stopped" }
        val approved = checkNotNull(request)
        check(grants.valid(token, approved) && BankTargetStore(context).selected() == approved.packageName &&
            bank.sessionVersion == expectedBankVersion) { "Transfer authorization expired or bank session changed" }
        return approved
    }
    private fun schedule(expected: Int, delay: Long = 800) {
        main.postDelayed({ if (active(expected)) worker.execute { frame(expected) } }, delay)
    }
    private fun frame(expected: Int) {
        if (!active(expected)) return
        try {
            val approved = allowed(expected)
            check(++steps <= 100) { "Transfer step limit reached" }
            val inspection = bank.inspect()
            if (steps == 1) emit("TRANSFER_PROBE", mapOf("lines" to inspection["lines"]))
            if (inspection["otpToken"] is String) {
                val challenge = inspection["otpToken"] as String
                restrictedOtpTokens.add(challenge)
                if (enteredOtp == challenge && submittedOtp != challenge) {
                    val buttons = bank.paymentFrame().buttons.entries.filter {
                        it.value.trim().matches(Regex("verify|verify otp|verify code|confirm otp|continue", RegexOption.IGNORE_CASE))
                    }
                    if (buttons.size == 1) {
                        allowed(expected); submittedOtp = challenge
                        check(bank.paymentClick(buttons.single().key)) { "Bank did not accept OTP verification" }
                    }
                }
                emit("OTP_REQUIRED", mapOf("otpToken" to inspection["otpToken"], "otpPayment" to inspection["otpPayment"]))
                schedule(expected, 1500); return
            }
            if (inspection["canFill"] == true) {
                val stage = (inspection["fields"] as? List<*>)?.joinToString("|").orEmpty()
                if (loginStages.add(stage)) bank.fill(inspection["token"] as String, true)
                else check(++quietFrames <= 15) { "Bank login did not advance after input" }
                schedule(expected); return
            }
            quietFrames = 0
            val observed = bank.paymentFrame()
            if (!commitAttempted) {
                val profile = checkNotNull(BankCredentialStore(context).read(approved.packageName))
                if (BankKeypadPolicy.login(observed.text, profile.password, observed.buttons, observed.fields.isNotEmpty())) {
                    check(loginStages.add("KEYPAD")) { "Bank login keypad did not advance; no PIN retry is attempted" }
                    check(bank.keypad(profile.password, { active(expected) && grants.valid(token, approved) }, {
                        BankKeypadPolicy.login(it.text, profile.password, it.buttons, it.fields.isNotEmpty())
                    })) { "Bank rejected login keypad input" }
                    emit("LOGIN_KEYPAD_INPUT_REQUESTED")
                    schedule(expected); return
                }
            }
            val reference = TransferUiPolicy.receiptReference(observed.text)
            if (!commitAttempted && reference != null) oldReferences.add(reference)
            if (commitAttempted && TransferUiPolicy.receiptMatches(approved, observed.text, observed.names)) {
                check(reference != null && reference !in oldReferences && !ledger.seen(approved, reference)) { "Bank has not exposed a new verified receipt reference" }
                allowed(expected); ledger.completed(approved, reference)
                finish("TRANSFER_SUCCESS_VERIFIED", expected = expected); return
            }
            if (commitAttempted && Regex("successful|processing|pending", RegexOption.IGNORE_CASE).containsMatchIn(observed.text)) {
                emit("TRANSFER_AWAITING_RECEIPT"); schedule(expected, 1500); return
            }
            if (pinAttempted && Regex("incorrect pin|invalid pin|wrong pin|pin incorrect", RegexOption.IGNORE_CASE).containsMatchIn(observed.text)) {
                finish("TRANSFER_BANK_REJECTED_PIN", expected = expected); return
            }
            if (TransferUiPolicy.isTransactionPin(observed.text) && !pinAttempted) {
                check(reviewed && commitAttempted) { "Transaction PIN requested without a verified authorized transfer" }
                val fields = observed.fields.filter { it.password || it.label.contains("pin", true) }
                val profile = checkNotNull(BankCredentialStore(context).read(approved.packageName))
                check(profile.transactionPin.isNotEmpty())
                allowed(expected); pinAttempted = true
                val field = fields.singleOrNull()
                val permission = { active(expected) && grants.valid(token, approved) }
                if (field != null) {
                    check(field.value.isBlank()) { "Bank PIN field already contains input; stopping" }
                    check(bank.paymentPin(field, profile.transactionPin, permission)) { "Bank rejected transaction PIN input" }
                } else {
                    check(fields.isEmpty() && BankKeypadPolicy.digits(observed.buttons) != null) { "Bank does not expose a supported transaction PIN input" }
                    check(bank.keypad(profile.transactionPin, permission, { TransferUiPolicy.isTransactionPin(it.text) })) { "Bank rejected transaction PIN keypad input" }
                }
                emit("TRANSACTION_PIN_INPUT_REQUESTED_LOCALLY")
                schedule(expected); return
            }
            val review = TransferUiPolicy.reviewReady(approved, observed.text, observed.names, observed.fields, enteredAccount, enteredAmount)
            val commits = observed.buttons.entries.filter { TransferUiPolicy.isCommit(it.value) }
            val role = if (observed.fields.any { !it.password }) "INPUT" else "REVIEW"
            if (review && commits.size == 1 && role !in submittedRoles && commits.single().value.lowercase() !in submittedLabels && !pinAttempted) {
                allowed(expected)
                if (!commitAttempted) ledger.reserve(approved)
                reviewed = true; commitAttempted = true
                submittedRoles.add(role)
                submittedLabels.add(commits.single().value.lowercase())
                check(bank.paymentClickVerified(commits.single().key) {
                    active(expected) && grants.valid(token, approved) &&
                        TransferUiPolicy.reviewReady(approved, it.text, it.names, it.fields, enteredAccount, enteredAmount) &&
                        TransferUiPolicy.isCommit(it.buttons[commits.single().key].orEmpty())
                }) { "Bank review changed before the authorized transfer control" }
                emit("TRANSFER_SUBMITTED_AWAITING_BANK")
                schedule(expected); return
            }
            if (pinAttempted && reviewed && !pinSubmitAttempted && commits.size == 1) {
                // A PIN submit may itself send money. It is accepted only within this verified request.
                allowed(expected); pinSubmitAttempted = true
                check(bank.paymentClickVerified(commits.single().key) {
                    active(expected) && grants.valid(token, approved) &&
                        TransferUiPolicy.isTransactionPin(it.text) && TransferUiPolicy.isCommit(it.buttons[commits.single().key].orEmpty())
                }) { "Bank did not accept PIN confirmation" }
                emit("TRANSFER_SUBMITTED_AWAITING_BANK")
                schedule(expected, 1500); return
            }
            if (commitAttempted) { schedule(expected, 1500); return }
            val id = checkNotNull(bank.activeDisplayId)
            val reader = ScreenReader { access.readTree(it) }
            val state = reader.read(id)
            val action = checkNotNull(planner).nextAction(state)
            allowed(expected)
            when (action) {
                is AgentAction.TypeInto -> {
                    val field = checkNotNull(observed.fields.singleOrNull { it.viewId == action.viewId }) { "Transfer input is ambiguous" }
                    val value = checkNotNull(TransferUiPolicy.input(approved, field, observed.text)) { "Planner selected an unauthorized input" }
                    check(bank.paymentInput(field, value)) { "Transfer input could not be verified" }
                    if (value == approved.account) enteredAccount = true
                    if (value == approved.amount) enteredAmount = true
                }
                is AgentAction.TapText -> {
                    val target = observed.buttons.entries.singleOrNull { it.value.trim().equals(action.text.trim(), true) }
                    if (target != null && enteredAmount && target.value.trim().matches(Regex("next|continue", RegexOption.IGNORE_CASE))) {
                        check(review && role !in submittedRoles && target.value.lowercase() !in submittedLabels) { "Bank transfer details have not been verified" }
                        allowed(expected)
                        if (!commitAttempted) ledger.reserve(approved)
                        reviewed = true; commitAttempted = true
                        submittedRoles.add(role); submittedLabels.add(target.value.lowercase())
                        check(bank.paymentClickVerified(target.key) { active(expected) && grants.valid(token, approved) &&
                            TransferUiPolicy.reviewReady(approved, it.text, it.names, it.fields, enteredAccount, enteredAmount) }) { "Bank review changed before continuing" }
                        schedule(expected); return
                    }
                    if (target != null && TransferUiPolicy.isCommit(target.value)) {
                        if (TransferUiPolicy.homeNavigation(target.value, observed.text, observed.fields)) {
                            check(bank.paymentClickVerified(target.key) { TransferUiPolicy.homeNavigation(it.buttons[target.key].orEmpty(), it.text, it.fields) }) {
                                "Bank home screen changed before navigation"
                            }
                            schedule(expected); return
                        }
                        check(review) { "Bank recipient, amount and account have not been verified" }
                    }
                    val device = object : AgentDevice {
                        override fun tap(displayId: Int, bounds: ScreenBounds): Boolean = active(expected) &&
                            access.tapNode(displayId, android.graphics.Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
                        override fun type(displayId: Int, viewId: String, text: String) = false
                        override fun fallbackTap(displayId: Int, bounds: ScreenBounds) = false
                    }
                    val outcome = ActionExecutor(reader, device, {}).execute(id, action, approved.packageName)
                    check(outcome !is AgentAction.PauseForUser && outcome !is AgentAction.Fail) { "Bank navigation requires an unsupported or protected control" }
                }
                is AgentAction.PauseForUser -> { finish("TRANSFER_UNSUPPORTED_BANK_STEP", expected = expected); return }
                is AgentAction.Fail -> { finish("TRANSFER_PLANNER_FAILED", expected = expected); return }
                AgentAction.Finish -> { finish("TRANSFER_NOT_SUBMITTED", expected = expected); return }
                AgentAction.Observe -> Unit
            }
            schedule(expected)
        } catch (error: Exception) { if (active(expected)) failure(error, expected) }
    }
    fun restrictedOtp(challenge: String): Boolean = restrictedOtpTokens.contains(challenge)
    fun otpEntered(challenge: String) { enteredOtp = challenge }
    fun authorizationActive(): Boolean = running && request?.let { grants.valid(token, it) } == true
    fun approveOtp(challenge: String): Boolean = running &&
        request?.let { grants.valid(token, it) } == true &&
        bank.verifyOtpChallenge(challenge, reviewed && commitAttempted).isNotBlank()
    fun cancel() {
        if (running) finish(if (commitAttempted) "TRANSFER_RESULT_UNKNOWN_CHECK_BANK_HISTORY" else "TRANSFER_CANCELLED")
        generation.incrementAndGet()
    }
    private fun emit(value: String, extra: Map<String, Any?> = emptyMap()) {
        ProbeLog.info(value)
        status(mapOf("status" to value) + extra)
    }
    private fun failure(error: Exception, expected: Int) {
        val reason = com.ambient.android.contracts.CredentialRedaction.redactAll(error.message.orEmpty()).take(200)
        finish(if (commitAttempted) "TRANSFER_RESULT_UNKNOWN_CHECK_BANK_HISTORY" else "TRANSFER_FAILED", mapOf("reason" to reason), expected)
    }
    @Synchronized private fun finish(value: String, extra: Map<String, Any?> = emptyMap(), expected: Int = generation.get()) {
        if (!active(expected)) return
        running = false; generation.incrementAndGet()
        planner?.close(); planner = null
        request?.let { com.ambient.android.contracts.CredentialRedaction.clearOtp(it.packageName) }
        TransferExecutionState.end(token)
        grants.finish(token); token = ""; request = null
        emit(value, extra)
    }
}
