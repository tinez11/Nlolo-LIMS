package tz.co.nlolo.lifeplatform.policyloan.infrastructure;

import tz.co.nlolo.lifeplatform.party.api.PhoneNumbers;
import tz.co.nlolo.lifeplatform.policy.api.AgentBook;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyView;
import tz.co.nlolo.lifeplatform.policyloan.api.LoanView;
import tz.co.nlolo.lifeplatform.policyloan.api.PolicyLoanApi;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** External REST surface of the policyloan module (api/openapi/openapi-policyloan.yaml).
 * Structural precedent: policy.infrastructure.PolicyController -- same object-level
 * authorization idiom, same Jwt-subject-as-audit-field pattern, same accepted-but-unenforced
 * Idempotency-Key header (Global Constraints). markDisbursed/markDisbursementFailed on
 * PolicyLoanApi are driven by policyloan.application.PaymentEventListener consuming payment's
 * confirmation events (M5), not by HTTP -- they deliberately have no endpoint here.
 *
 * <p>Forced lapse now has two paths and only ONE of them is exposed. The automatic one --
 * evaluateForcedLapse, the shortfall test docs/01-domain-map.md:224 specifies -- is a STAFF
 * endpoint below, together with the review queue the interest-accrual sweep fills.
 * PolicyLoanApi.triggerForcedLapse, which forces a lapse with NO shortfall test, stays
 * endpoint-less on purpose: an unconditional policy termination over HTTP is not a capability any
 * document on this platform asks for, and nothing outside this module needs it. */
@RestController
public class PolicyLoanController {

    private final PolicyLoanApi policyLoanApi;
    private final PolicyApi policyApi;
    /** Looked up when read: a test that mocks PolicyLoanApi leaves no netting bean, and nothing else here needs one. */
    private final org.springframework.beans.factory.ObjectProvider<tz.co.nlolo.lifeplatform.policy.api.LoanNetting> loanNetting;

    public PolicyLoanController(PolicyLoanApi policyLoanApi, PolicyApi policyApi,
            org.springframework.beans.factory.ObjectProvider<tz.co.nlolo.lifeplatform.policy.api.LoanNetting> loanNetting) {
        this.policyLoanApi = policyLoanApi;
        this.policyApi = policyApi;
        this.loanNetting = loanNetting;
    }

    @PostMapping("/policies/{policyNumber}/loans")
    // Not a customer act (2026-10-08, the customer portal design, the user's D3): the portal reads and requests;
    // it does not change this. Nor does an agent (2026-10-27, one agent level): staff only.
    @PreAuthorize("@access.can('loans.manage')")
    public ResponseEntity<LoanResponseDto> originateLoan(@PathVariable String policyNumber, @Valid @RequestBody OriginateLoanRequestDto request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        // Idempotency-Key accepted, not enforced (Global Constraints).
        enforceCustomerOwnPolicyOnly(policyNumber, jwt, authentication);
        LoanView loan = policyLoanApi.originateLoan(policyNumber, new BigDecimal(request.requestedAmount().amount()),
            request.requestedAmount().currencyCode(), request.payeeRef(), jwt.getSubject());
        // 202, not 200/201: the loan is reserved and waits for its payout to be approved (money movement step 4);
        // nothing is paid until a second person releases it.
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(LoanResponseDto.from(loan));
    }

    @GetMapping("/policies/{policyNumber}/loans")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('accounts.view')")
    public ResponseEntity<List<LoanResponseDto>> listLoans(@PathVariable String policyNumber, @AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        enforceCustomerOwnPolicyOnly(policyNumber, jwt, authentication);
        AgentBook.require(policyApi, policyNumber, jwt, authentication);
        return ResponseEntity.ok(policyLoanApi.listLoansForPolicy(policyNumber).stream().map(LoanResponseDto::from).toList());
    }

    /** How much the policy can borrow now, and how that is reached (2026-11-07): the Loans page's summary. */
    @GetMapping("/policies/{policyNumber}/loan-limit")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('accounts.view')")
    public ResponseEntity<LoanLimitResponseDto> loanLimit(@PathVariable String policyNumber, @AuthenticationPrincipal Jwt jwt,
                                                          Authentication authentication) {
        enforceCustomerOwnPolicyOnly(policyNumber, jwt, authentication);
        AgentBook.require(policyApi, policyNumber, jwt, authentication);
        return ResponseEntity.ok(LoanLimitResponseDto.from(policyLoanApi.loanLimit(policyNumber)));
    }

    /**
     * The forced-lapse review queue the interest-accrual sweep fills. STAFF only, and
     * deliberately not exposed to customers or agents: it is an operational worklist across the
     * tenant's whole loan book, not a view of one policy, so the object-level
     * own-policy-only check every other endpoint here applies has nothing to bind to.
     *
     * <p>The literal path segment does not collide with {@code /loans/{loanId}} below: Spring
     * matches a literal pattern ahead of one containing a variable, so this mapping wins and
     * {@code {loanId}} never sees this URL and never tries to parse it as a UUID.
     */
    @GetMapping("/loans/forced-lapse-review-queue")
    @PreAuthorize("@access.can('accounts.view')")
    public ResponseEntity<List<LoanResponseDto>> listForcedLapseReviewQueue() {
        return ResponseEntity.ok(policyLoanApi.listLoansPendingForcedLapseReview().stream().map(LoanResponseDto::from).toList());
    }

    /**
     * Runs the shortfall test for one loan and lapses the policy if the balance has outgrown its
     * cash value. STAFF only: this can terminate a policy, so it is not something a customer or
     * agent may invoke against their own book. Idempotent -- a healthy loan comes back unchanged.
     *
     * <p>200, not 202: unlike origination and repayment, this completes synchronously. Nothing is
     * requested of an external rail, so there is no async leg to describe.
     */
    @PostMapping("/loans/{loanId}/forced-lapse-evaluation")
    @PreAuthorize("@access.can('loans.manage')")
    public ResponseEntity<LoanResponseDto> evaluateForcedLapse(@PathVariable UUID loanId) {
        return ResponseEntity.ok(LoanResponseDto.from(policyLoanApi.evaluateForcedLapse(loanId)));
    }

    /**
     * What a payout repaid of the policy's loans (2026-11-07, E7) -- the claim, maturity or surrender screen's "Loan
     * repaid from this payout" line. Zero when it repaid nothing. Staff who can see the payout's area may read it.
     */
    @GetMapping("/payouts/{payout}/{payoutRef}/loan-repaid")
    @PreAuthorize("@access.canAny('accounts.view', 'claims.view', 'payouts.view', 'policies.view')")
    public ResponseEntity<java.util.Map<String, Object>> loanRepaidFromPayout(@PathVariable String payout,
                                                                             @PathVariable String payoutRef) {
        tz.co.nlolo.lifeplatform.policy.api.LoanNetting.Payout kind;
        try {
            kind = tz.co.nlolo.lifeplatform.policy.api.LoanNetting.Payout.valueOf(payout);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("A payout is CLAIM, MATURITY, SURRENDER or ACCOUNT, not " + payout);
        }
        var netting = loanNetting.getIfAvailable();
        BigDecimal repaid = netting == null ? BigDecimal.ZERO : netting.nettedFor(kind, payoutRef);
        return ResponseEntity.ok(java.util.Map.of("repaid",
            new MoneyDto(repaid.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString(), "TZS")));
    }

    /** A loan's history, oldest first (2026-11-07): paid out, interest added, repaid, repaid out of a payout. */
    @GetMapping("/loans/{loanId}/history")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('accounts.view')")
    public ResponseEntity<List<LoanHistoryLineDto>> history(@PathVariable UUID loanId, @AuthenticationPrincipal Jwt jwt,
                                                            Authentication authentication) {
        LoanView loan = policyLoanApi.getLoan(loanId);
        enforceCustomerOwnPolicyOnly(loan.policyNumber(), jwt, authentication);
        AgentBook.require(policyApi, loan.policyNumber(), jwt, authentication);
        return ResponseEntity.ok(policyLoanApi.history(loanId).stream().map(LoanHistoryLineDto::from).toList());
    }

    @GetMapping("/loans/{loanId}")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('accounts.view')")
    public ResponseEntity<LoanResponseDto> getLoan(@PathVariable UUID loanId, @AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        LoanView loan = policyLoanApi.getLoan(loanId);
        enforceCustomerOwnPolicyOnly(loan.policyNumber(), jwt, authentication);
        AgentBook.require(policyApi, loan.policyNumber(), jwt, authentication);
        return ResponseEntity.ok(LoanResponseDto.from(loan));
    }

    /** Money movement step 4: the second person releases a loan's payout -- payment is then asked to pay it. */
    @PostMapping("/loans/{loanId}/payout-approval")
    @PreAuthorize("@access.can('payouts.approve')")
    public ResponseEntity<LoanResponseDto> approvePayout(@PathVariable UUID loanId, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.accepted().body(LoanResponseDto.from(policyLoanApi.approvePayout(loanId, jwt.getSubject())));
    }

    public record PayoutRefusal(@jakarta.validation.constraints.NotBlank
                                @jakarta.validation.constraints.Size(max = 500) String reason) {}

    /** The second person refuses a loan's payout, saying why; the reserved loan value is freed. */
    @PostMapping("/loans/{loanId}/payout-refusal")
    @PreAuthorize("@access.can('payouts.approve')")
    public LoanResponseDto refusePayout(@PathVariable UUID loanId, @Valid @RequestBody PayoutRefusal body,
                                        @AuthenticationPrincipal Jwt jwt) {
        return LoanResponseDto.from(policyLoanApi.refusePayout(loanId, jwt.getSubject(), body.reason()));
    }

    @PostMapping("/loans/{loanId}/payment-request")
    // Money movement step 1 (2026-11-04): a repayment is money in like a premium -- asked of the payer's phone here,
    // recorded by hand as a deposit For: Loan (POST /receipts). Neither counts until the money is confirmed, and there
    // is no longer any way to book one by typing it in. Same callers as an invoice's payment request.
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.canAny('policies.service', 'collections.manage')")
    public ResponseEntity<Void> requestRepayment(@PathVariable UUID loanId, @Valid @RequestBody LoanPaymentRequestDto request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        LoanView existing = policyLoanApi.getLoan(loanId);
        enforceCustomerOwnPolicyOnly(existing.policyNumber(), jwt, authentication);
        AgentBook.require(policyApi, existing.policyNumber(), jwt, authentication);
        // Asked of a phone, it must be one (2026-12-19 savings review).
        policyLoanApi.requestRepayment(loanId, PhoneNumbers.normalise(request.payerRef()), new BigDecimal(request.amount().amount()),
            request.amount().currencyCode(), idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).build();
    }

    /** Mirrors PolicyController.enforceCustomerOwnPolicyOnly exactly (Global Constraints) --
     * reuses PolicyApi.getPolicy rather than duplicating policyholderPartyId into policyloan's
     * own schema. PolicyNotFoundException (404) propagates as-is if the policy doesn't exist or
     * isn't in this caller's tenant (anti-enumeration: policy's own service layer disguises
     * both "doesn't exist" and "exists but not yours" identically at that boundary). */
    private void enforceCustomerOwnPolicyOnly(String policyNumber, Jwt jwt, Authentication authentication) {
        boolean isCustomer = authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .anyMatch("ROLE_REALM_CUSTOMERS"::equals);
        if (isCustomer) {
            PolicyView policy = policyApi.getPolicy(policyNumber);
            String ownPartyId = jwt.getClaimAsString("party_id");
            if (ownPartyId == null || !ownPartyId.equals(policy.policyholderPartyId().toString())) {
                throw new AccessDeniedException("Access denied: customer may only access loans against their own policy");
            }
        }
    }
}
