package tz.co.nlolo.lifeplatform.accumulation.infrastructure;

import tz.co.nlolo.lifeplatform.party.api.PhoneNumbers;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tz.co.nlolo.lifeplatform.accumulation.api.AccountNotFoundException;
import tz.co.nlolo.lifeplatform.accumulation.api.AccumulationApi;
import tz.co.nlolo.lifeplatform.accumulation.api.AccumulationStateException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
public class AccumulationController {

    private final AccumulationApi api;

    public AccumulationController(AccumulationApi api) {
        this.api = api;
    }

    @GetMapping("/products/{productId}/rate-declarations")
    @PreAuthorize("@access.can('products.view')")
    public List<RateDeclarationResponse> listRates(@PathVariable UUID productId) {
        return api.listRates(productId).stream().map(RateDeclarationResponse::from).toList();
    }

    @PostMapping("/products/{productId}/rate-declarations")
    @PreAuthorize("@access.can('products.declare')")
    @ResponseStatus(HttpStatus.CREATED)
    public RateDeclarationResponse proposeRate(@PathVariable UUID productId, @Valid @RequestBody RateDeclarationRequest request,
                                               @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                               @AuthenticationPrincipal Jwt jwt) {
        return RateDeclarationResponse.from(api.proposeRate(productId, request.ratePercent(), request.effectiveFrom(),
            jwt.getSubject(), idempotencyKey));
    }

    /**
     * Price a savings product before any policy exists: a deposit's maturity, or an account's rate.
     *
     * <p>Read-only, so an agent or any staff member may quote -- the same reach as the funeral quote, and for the
     * same reason: a quotation is what you show a customer before they decide. NOT the FINANCE gate the rate
     * declarations carry, because that gate protects SETTING a price, while this reads one the customer is about to
     * be offered. 422 for a version that keeps no account, which has no savings rate to describe.
     */
    @PostMapping("/products/{productId}/versions/{versionId}/savings-quote")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public SavingsQuoteResponse quoteSavings(@PathVariable UUID productId, @PathVariable UUID versionId,
                                             @Valid @RequestBody SavingsQuoteResponse.Body body) {
        String currency = body.currency() == null || body.currency().isBlank() ? "TZS" : body.currency();
        if (body.amount() == null && body.targetAmount() == null) {
            throw new AccumulationStateException("A savings quotation needs the amount to be paid in");
        }
        return SavingsQuoteResponse.from(api.quoteProductSavings(productId, versionId, body.amount(),
            body.termMonths(), body.asOf() != null ? body.asOf()
                : java.time.LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")),
            body.ratePercent(), body.frequency(), body.targetAmount()), currency);
    }

    @PostMapping("/rate-declarations/{declarationId}/approve")
    @PreAuthorize("@access.can('products.declare-approve')")
    public RateDeclarationResponse approveRate(@PathVariable UUID declarationId, @AuthenticationPrincipal Jwt jwt) {
        return RateDeclarationResponse.from(api.approveRate(declarationId, jwt.getSubject()));
    }

    @PostMapping("/rate-declarations/{declarationId}/withdraw")
    @PreAuthorize("@access.can('products.declare')")
    public RateDeclarationResponse withdrawRate(@PathVariable UUID declarationId, @AuthenticationPrincipal Jwt jwt) {
        return RateDeclarationResponse.from(api.withdrawRate(declarationId, jwt.getSubject()));
    }

    // ---- The account and the money moving on it (task 6) ----------------------------------------

    /** Any staff member may read an account: it is the customer's own money and its history. */
    @GetMapping("/policies/{policyNumber}/account")
    @PreAuthorize("@access.can('accounts.view')")
    public AccountResponse account(@PathVariable String policyNumber) {
        return AccountResponse.from(api.findAccount(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber)),
            api.entries(policyNumber));
    }

    /**
     * Closes a plan never paid into, lapsing its policy (2026-12-19 savings review). A change of the policy's status, so
     * policies.status, as suspend and reinstate are; it moves no money, so no second person.
     */
    @PostMapping("/policies/{policyNumber}/account/close-never-funded")
    @PreAuthorize("@access.can('policies.status')")
    public AccountResponse closeNeverFunded(@PathVariable String policyNumber, @AuthenticationPrincipal Jwt jwt) {
        api.closeNeverFunded(policyNumber, jwt.getSubject());
        return AccountResponse.from(api.findAccount(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber)),
            api.entries(policyNumber));
    }

    /**
     * Savings brought across from the old system onto a migrated policy's account, once, with no fees (2026-12-21).
     * policies.issue, as issuing the migrated policy is: it completes the migration, and finance reconciles what it
     * booked to the migration suspense (9190) against the old system's closing balances.
     */
    @PostMapping("/policies/{policyNumber}/account/bring-across")
    @PreAuthorize("@access.can('policies.issue')")
    public AccountResponse bringAcross(@PathVariable String policyNumber,
                                       @Valid @RequestBody AccountRequestBodies.BringAcross body,
                                       @AuthenticationPrincipal Jwt jwt) {
        api.bringBalanceAcross(policyNumber, new BigDecimal(body.amount()), body.oldReference(), body.depositStartDate(),
            body.depositRatePercent() == null || body.depositRatePercent().isBlank() ? null
                : new BigDecimal(body.depositRatePercent()), jwt.getSubject());
        return AccountResponse.from(api.findAccount(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber)),
            api.entries(policyNumber));
    }

    /**
     * What a closing today would pay, before any surrender charge: the balance plus interest not yet
     * posted. The surrender approval shows this beside the request's own estimate (spec §5.4).
     */
    @GetMapping("/policies/{policyNumber}/account/quote")
    @PreAuthorize("@access.can('accounts.view')")
    public ClosingQuoteResponse quote(@PathVariable String policyNumber) {
        return ClosingQuoteResponse.from(api.quoteClosing(policyNumber, java.time.LocalDate.now()));
    }

    /** A period computed and reconciled, not filed -- the Statement tab. */
    @GetMapping("/policies/{policyNumber}/account/statement")
    @PreAuthorize("@access.can('accounts.view')")
    public StatementResponse statement(@PathVariable String policyNumber,
                                       @RequestParam java.time.LocalDate from, @RequestParam java.time.LocalDate to) {
        return StatementResponse.from(api.statement(policyNumber, from, to));
    }

    /** Filed as a PDF -- or the existing one returned, when nothing new has been posted since. */
    @PostMapping("/policies/{policyNumber}/account/statements")
    @PreAuthorize("@access.can('accounts.transact')")
    @ResponseStatus(HttpStatus.CREATED)
    public StatementRecordResponse generateStatement(@PathVariable String policyNumber,
                                                     @Valid @RequestBody StatementPeriodBody body,
                                                     @AuthenticationPrincipal Jwt jwt) {
        return StatementRecordResponse.from(api.generateStatement(policyNumber, body.from(), body.to(), jwt.getSubject()));
    }

    @GetMapping("/policies/{policyNumber}/account/statements")
    @PreAuthorize("@access.can('accounts.view')")
    public List<StatementRecordResponse> statements(@PathVariable String policyNumber) {
        return api.listStatements(policyNumber).stream().map(StatementRecordResponse::from).toList();
    }

    /** Loaded by id under RLS, so another tenant's statement is simply not found. */
    @GetMapping(value = "/account-statements/{statementId}/pdf", produces = "application/pdf")
    @PreAuthorize("@access.can('accounts.view')")
    public ResponseEntity<byte[]> statementPdf(@PathVariable UUID statementId) {
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"statement-" + statementId + ".pdf\"")
            .body(api.statementPdf(statementId));
    }

    /** Any staff member may REQUEST, as a surrender is requested; approving moves money and is finance's. */
    @PostMapping("/policies/{policyNumber}/account/withdrawals")
    @PreAuthorize("@access.can('accounts.transact')")
    @ResponseStatus(HttpStatus.CREATED)
    public WithdrawalResponse requestWithdrawal(@PathVariable String policyNumber,
                                                @Valid @RequestBody AccountRequestBodies.Withdrawal body,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                @AuthenticationPrincipal Jwt jwt) {
        tz.co.nlolo.lifeplatform.PayoutRoute route;
        try {
            route = tz.co.nlolo.lifeplatform.PayoutRoute.of(body.method(), body.payeeRef(), body.payeeBank(),
                body.payeeBranch(), body.payeeAccountName(), body.payeeAccountNumber());
        } catch (IllegalArgumentException e) {
            throw new AccumulationStateException(e.getMessage());
        }
        return WithdrawalResponse.from(api.requestWithdrawal(policyNumber, new BigDecimal(body.amount()), route,
            jwt.getSubject(), idempotencyKey));
    }

    /** 202: approved and REQUESTED from the rail, not yet paid -- as a payout approval. */
    @PostMapping("/account-withdrawals/{withdrawalId}/approve")
    @PreAuthorize("@access.can('accounts.approve')")
    public ResponseEntity<WithdrawalResponse> approveWithdrawal(@PathVariable UUID withdrawalId, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.accepted().body(WithdrawalResponse.from(api.approveWithdrawal(withdrawalId, jwt.getSubject())));
    }

    /** Finance refuses a withdrawal, saying why (2026-10-29). Nothing is posted: the money never left the account. */
    @PostMapping("/account-withdrawals/{withdrawalId}/reject")
    @PreAuthorize("@access.can('accounts.approve')")
    public WithdrawalResponse rejectWithdrawal(@PathVariable UUID withdrawalId,
                                               @Valid @RequestBody AccountRequestBodies.Rejection body,
                                               @AuthenticationPrincipal Jwt jwt) {
        return WithdrawalResponse.from(api.rejectWithdrawal(withdrawalId, jwt.getSubject(), body.reason()));
    }

    @GetMapping("/policies/{policyNumber}/account/withdrawals")
    @PreAuthorize("@access.can('accounts.view')")
    public List<WithdrawalResponse> listWithdrawals(@PathVariable String policyNumber) {
        return api.listWithdrawals(policyNumber).stream().map(WithdrawalResponse::from).toList();
    }

    /**
     * 202: a mobile-money collection is REQUESTED from the payer's phone; it is credited only once finance confirms the
     * money came. Money already received is not recorded here -- see {@link #recordReceivedTopUp}.
     */
    @PostMapping("/policies/{policyNumber}/account/top-ups")
    // Finance too (2026-11-07): the one Deposit page offers mobile money to whoever may take a deposit.
    @PreAuthorize("@access.canAny('accounts.transact', 'collections.manage')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public TopUpResponse requestTopUp(@PathVariable String policyNumber, @Valid @RequestBody AccountRequestBodies.TopUp body,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                      @AuthenticationPrincipal Jwt jwt) {
        if (body.method() != null && !body.method().isBlank() && !"MOBILE_MONEY".equals(body.method())) {
            throw new AccumulationStateException("Money already received is recorded by finance, who are answerable for it");
        }
        // Asked of a phone, it must be one (2026-12-19 savings review: "200" was accepted and sat waiting).
        String payer = PhoneNumbers.normalise(body.payerRef());
        return TopUpResponse.from(api.requestTopUp(policyNumber, new BigDecimal(body.amount()), payer, jwt.getSubject(),
            idempotencyKey));
    }

    /**
     * 201: money already received -- cash, a bank deposit, a cheque, a Lipa number, TANQR -- recorded by finance
     * (2026-10-29, the user: only the finance officer is answerable for money) and credited once a second person confirms
     * it (2026-11-07), or the same person holding collections.approve-own. Customer service, who may
     * request a mobile-money top-up, cannot say money was received: whoever holds the cash is not who credits it.
     */
    @PostMapping("/policies/{policyNumber}/account/top-ups/received")
    @PreAuthorize("@access.can('collections.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    public TopUpResponse recordReceivedTopUp(@PathVariable String policyNumber, @Valid @RequestBody AccountRequestBodies.TopUp body,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                             @AuthenticationPrincipal Jwt jwt) {
        return TopUpResponse.from(api.recordTopUp(policyNumber, new BigDecimal(body.amount()), body.method(),
            body.reference(), body.receivedOn(), body.payerRef(), jwt.getSubject(), idempotencyKey, body.fieldReceiptId()));
    }

    @GetMapping("/policies/{policyNumber}/account/top-ups")
    @PreAuthorize("@access.can('accounts.view')")
    public List<TopUpResponse> listTopUps(@PathVariable String policyNumber) {
        return api.listTopUps(policyNumber).stream().map(TopUpResponse::from).toList();
    }

    /** Finance's: it puts money on an account. */
    @PostMapping("/policies/{policyNumber}/account/transfers-in")
    @PreAuthorize("@access.can('accounts.approve')")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferInResponse recordTransferIn(@PathVariable String policyNumber,
                                               @Valid @RequestBody AccountRequestBodies.TransferIn body,
                                               @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                               @AuthenticationPrincipal Jwt jwt) {
        return TransferInResponse.from(api.recordTransferIn(policyNumber, new BigDecimal(body.amount()), body.sourceScheme(),
            body.documentRef(), jwt.getSubject(), idempotencyKey));
    }

    @GetMapping("/policies/{policyNumber}/account/transfers-in")
    @PreAuthorize("@access.can('accounts.view')")
    public List<TransferInResponse> listTransfersIn(@PathVariable String policyNumber) {
        return api.listTransfersIn(policyNumber).stream().map(TransferInResponse::from).toList();
    }

    /** Finance proposes a correction; a DIFFERENT finance user or admin decides it. */
    @PostMapping("/policies/{policyNumber}/account/adjustments")
    @PreAuthorize("@access.can('accounts.approve')")
    @ResponseStatus(HttpStatus.CREATED)
    public AdjustmentResponse proposeAdjustment(@PathVariable String policyNumber,
                                                @Valid @RequestBody AccountRequestBodies.Adjustment body,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                @AuthenticationPrincipal Jwt jwt) {
        return AdjustmentResponse.from(api.proposeAdjustment(policyNumber, new BigDecimal(body.amount()), body.reason(),
            jwt.getSubject(), idempotencyKey));
    }

    @PostMapping("/account-adjustments/{adjustmentId}/approve")
    @PreAuthorize("@access.can('accounts.approve')")
    public AdjustmentResponse approveAdjustment(@PathVariable UUID adjustmentId, @AuthenticationPrincipal Jwt jwt) {
        return AdjustmentResponse.from(api.approveAdjustment(adjustmentId, jwt.getSubject()));
    }

    @PostMapping("/account-adjustments/{adjustmentId}/reject")
    @PreAuthorize("@access.can('accounts.approve')")
    public AdjustmentResponse rejectAdjustment(@PathVariable UUID adjustmentId, @AuthenticationPrincipal Jwt jwt) {
        return AdjustmentResponse.from(api.rejectAdjustment(adjustmentId, jwt.getSubject()));
    }

    @GetMapping("/policies/{policyNumber}/account/adjustments")
    @PreAuthorize("@access.can('accounts.view')")
    public List<AdjustmentResponse> listAdjustments(@PathVariable String policyNumber) {
        return api.listAdjustments(policyNumber).stream().map(AdjustmentResponse::from).toList();
    }

    // ---- Fixed-term deposits (2026-10-02) ------------------------------------------------------

    /** Any staff member, as the account is. 404 for a policy that is not a deposit. */
    @GetMapping("/policies/{policyNumber}/account/deposit")
    @PreAuthorize("@access.can('accounts.view')")
    public DepositResponse deposit(@PathVariable String policyNumber) {
        return DepositResponse.from(api.findDeposit(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber)));
    }

    /** The client's choice, taken by any staff member as a withdrawal request is. Changeable until maturity. */
    @PostMapping("/policies/{policyNumber}/account/deposit/maturity-instruction")
    @PreAuthorize("@access.can('accounts.transact')")
    @ResponseStatus(HttpStatus.CREATED)
    public DepositResponse.Instruction instruct(@PathVariable String policyNumber, @Valid @RequestBody DepositBodies.Instruction body,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                @AuthenticationPrincipal Jwt jwt) {
        return DepositResponse.Instruction.from(api.recordMaturityInstruction(policyNumber, body.action(), body.termMonths(),
            body.route(), jwt.getSubject(), idempotencyKey));
    }

    @GetMapping("/deposits/awaiting-payee")
    @PreAuthorize("@access.can('payouts.view')")
    public List<DepositResponse.Awaiting> awaitingPayee() {
        return api.listAwaitingPayee().stream().map(DepositResponse.Awaiting::from).toList();
    }

    /** 202: REQUESTED from the rail, not paid. Money out, so finance's. */
    @PostMapping("/policies/{policyNumber}/account/deposit/payout")
    @PreAuthorize("@access.can('payouts.manage')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DepositResponse.Period payOut(@PathVariable String policyNumber, @Valid @RequestBody DepositBodies.Payout body,
                                         @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                         @AuthenticationPrincipal Jwt jwt) {
        var paid = api.payOutMaturedDeposit(policyNumber, body.route(), jwt.getSubject(), idempotencyKey);
        return DepositResponse.Period.from(paid, api.findAccount(policyNumber).orElseThrow().currency());
    }

    // ---- Term accounts (2026-10-21) ------------------------------------------------------------

    /** Any staff member, as the account is. 404 for a policy that is not a term account. */
    @GetMapping("/policies/{policyNumber}/account/term-account")
    @PreAuthorize("@access.can('accounts.view')")
    public TermAccountResponse termAccount(@PathVariable String policyNumber) {
        return TermAccountResponse.from(api.findTermAccount(policyNumber)
            .orElseThrow(() -> new AccountNotFoundException(policyNumber)));
    }

    @GetMapping("/term-accounts/awaiting-payee")
    @PreAuthorize("@access.can('payouts.view')")
    public List<DepositResponse.Awaiting> termAccountsAwaitingPayee() {
        return api.listTermAccountsAwaitingPayee().stream().map(DepositResponse.Awaiting::from).toList();
    }

    /** 202: REQUESTED from the rail, not paid. Money out, so finance's -- as a deposit's payout is. */
    @PostMapping("/policies/{policyNumber}/account/term-account/payout")
    @PreAuthorize("@access.can('payouts.manage')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public TermAccountResponse payOutTermAccount(@PathVariable String policyNumber, @Valid @RequestBody DepositBodies.Payout body,
                                                 @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                 @AuthenticationPrincipal Jwt jwt) {
        return TermAccountResponse.from(api.payOutMaturedTermAccount(policyNumber, body.route(), jwt.getSubject(),
            idempotencyKey));
    }
}
