package tz.co.nlolo.lifeplatform.accumulation.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.PayoutRoute;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.accumulation.api.*;
import tz.co.nlolo.lifeplatform.accumulation.domain.*;
import tz.co.nlolo.lifeplatform.accumulation.domain.Posting;
import tz.co.nlolo.lifeplatform.accumulation.domain.RateDeclaration;
import tz.co.nlolo.lifeplatform.accumulation.infrastructure.*;
import tz.co.nlolo.lifeplatform.accumulation.infrastructure.LedgerEntryRepository;
import tz.co.nlolo.lifeplatform.accumulation.infrastructure.PostingRepository;
import tz.co.nlolo.lifeplatform.accumulation.infrastructure.RateDeclarationRepository;
import tz.co.nlolo.lifeplatform.document.api.DocumentApi;
import tz.co.nlolo.lifeplatform.document.api.DocumentType;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyStatus;
import tz.co.nlolo.lifeplatform.policy.api.PolicyView;
import tz.co.nlolo.lifeplatform.product.api.AccumulationChargeRow;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.VestingTerms;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class AccumulationApiImpl implements AccumulationApi {

    private static final Logger log = LoggerFactory.getLogger(AccumulationApiImpl.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** A surrender or a term account's maturity repays the policy's loans first (2026-11-07, E7). */
    private AccountLoanNetting loanNetting;

    @org.springframework.beans.factory.annotation.Autowired
    void setLoanNetting(AccountLoanNetting loanNetting) {
        this.loanNetting = loanNetting;
    }

    final AccountRepository accounts;
    final PostingRepository postings;
    final LedgerEntryRepository entries;
    final LedgerService ledger;
    final PolicyApi policyApi;
    final ProductApi productApi;
    final AccountValuer valuer;
    final RateDeclarationRepository rates;
    final WithdrawalRequestRepository withdrawals;
    final TopUpRequestRepository topUps;
    final TransferInRepository transfers;
    final AdjustmentRequestRepository adjustments;
    final ApplicationEventPublisher events;
    final StatementRepository statementRepository;
    final DocumentApi documentApi;
    private final tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation;
    final IdempotentRequests keyed;
    final Deposits deposits;

    public AccumulationApiImpl(AccountRepository accounts, PostingRepository postings, LedgerEntryRepository entries,
                               LedgerService ledger, PolicyApi policyApi, ProductApi productApi,
                               AccountValuer valuer, RateDeclarationRepository rates,
                               WithdrawalRequestRepository withdrawals, TopUpRequestRepository topUps,
                               TransferInRepository transfers, AdjustmentRequestRepository adjustments,
                               ApplicationEventPublisher events, StatementRepository statementRepository,
                               DocumentApi documentApi, IdempotentRequests keyed, Deposits deposits,
                               ChosenCharges chosenCharges, TermAccountRepository termAccounts,
                               tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork,
                               tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation) {
        this.organisation = organisation;
        this.ownWork = ownWork;
        this.chosenCharges = chosenCharges;
        this.termAccounts = termAccounts;
        this.keyed = keyed;
        this.deposits = deposits;
        this.statementRepository = statementRepository;
        this.documentApi = documentApi;
        this.accounts = accounts;
        this.postings = postings;
        this.entries = entries;
        this.ledger = ledger;
        this.policyApi = policyApi;
        this.productApi = productApi;
        this.valuer = valuer;
        this.rates = rates;
        this.withdrawals = withdrawals;
        this.topUps = topUps;
        this.transfers = transfers;
        this.adjustments = adjustments;
        this.events = events;
    }

    // ---- Withdrawals: two people, valued at approval, reversed on a failed payment (task 6) ------

    @Override
    @Transactional
    public WithdrawalView requestWithdrawal(String policyNumber, BigDecimal amount, String payeeRef, String requestedBy) {
        if (payeeRef == null || payeeRef.isBlank()) {
            throw new AccumulationStateException("A withdrawal needs a payee reference");
        }
        return withdraw(policyNumber, amount, PayoutRoute.mobileMoney(payeeRef), requestedBy);
    }

    @Override
    @Transactional
    public WithdrawalView requestWithdrawal(String policyNumber, BigDecimal amount, PayoutRoute route, String requestedBy) {
        return withdraw(policyNumber, amount, route, requestedBy);
    }

    private WithdrawalView withdraw(String policyNumber, BigDecimal amount, PayoutRoute route, String requestedBy) {
        if (amount == null || amount.signum() <= 0) {
            throw new AccumulationStateException("A withdrawal must be for more than zero");
        }
        Account account = loadOpen(policyNumber);
        deposits.refuseMovement(account);
        refuseIfLockedPension(account);
        refuseIfLockedTermAccount(account);
        if (withdrawals.existsByPolicyNumberAndStatusIn(policyNumber, List.of("REQUESTED", "APPROVED"))) {
            throw new AccumulationStateException("A withdrawal is already in flight on policy " + policyNumber);
        }
        refuseBelowMinimum(account, amount);
        WithdrawalRequest request = withdrawals.save(new WithdrawalRequest(TenantContext.get(), policyNumber,
            amount.setScale(2, RoundingMode.UNNECESSARY), account.getCurrency(), route, requestedBy));
        return toView(request);
    }

    /**
     * The money leaves the account HERE, at approval -- not when the payment lands. That is what stops
     * two withdrawals, or a withdrawal and a surrender, from both spending the same balance.
     */
    @Override
    @Transactional
    public WithdrawalView approveWithdrawal(UUID withdrawalId, String approvedBy) {
        WithdrawalRequest request = withdrawals.findById(withdrawalId)
            .orElseThrow(() -> new AccumulationStateException("No withdrawal " + withdrawalId));
        Account account = loadOpen(request.getPolicyNumber());
        if (ownWork.mayActAlone("accounts.approve-own")) request.allowActingAlone();
        request.approve(approvedBy);
        if (request.isActedAlone()) {
            ownWork.record("Withdrawal approved by its requester", withdrawalId.toString(), request.getPolicyNumber(),
                approvedBy);
        }
        // Again at approval: a month-end fee may have landed since the request.
        refuseBelowMinimum(account, request.getAmount());
        List<LedgerService.Line> lines = new java.util.ArrayList<>();
        lines.add(LedgerService.Line.of(EntryType.WITHDRAWAL, request.getAmount().negate(), LocalDate.now(),
            "Partial withdrawal to " + request.route().describe()));
        // A withdrawal fee comes out of what is LEFT, not out of the payout (the user, 2026-10-09).
        lines.addAll(chosenCharges.lines(chargesIn(account, LocalDate.now()), Set.of("WITHDRAWAL"),
            request.getAmount(), room(account, account.getBalance().subtract(request.getAmount())), LocalDate.now()));
        ledger.post(request.getPolicyNumber(), new LedgerService.Source("withdrawal", "withdrawal:" + withdrawalId),
            lines, request.getRequestedBy(), approvedBy);
        withdrawals.save(request);
        Map<String, Object> payout = new java.util.LinkedHashMap<>(request.route().toPayload());
        payout.put("purpose", "WITHDRAWAL_PAYOUT");
        payout.put("sourceRef", withdrawalId.toString());
        payout.put("idempotencyKey", "withdrawal:" + withdrawalId);
        payout.put("policyNumber", request.getPolicyNumber());
        payout.put("amount", Map.of("amount", request.getAmount().toPlainString(), "currencyCode", request.getCurrency()));
        events.publishEvent(DomainEventEnvelope.of("accumulation.PayoutRequested", TenantContext.get(), payout));
        return toView(request);
    }

    @Override
    @Transactional
    public WithdrawalView rejectWithdrawal(UUID withdrawalId, String rejectedBy, String reason) {
        WithdrawalRequest request = withdrawals.findById(withdrawalId)
            .orElseThrow(() -> new AccumulationStateException("No withdrawal " + withdrawalId));
        if (ownWork.mayActAlone("accounts.approve-own")) request.allowActingAlone();
        request.reject(rejectedBy, reason);
        if (request.isActedAlone()) {
            ownWork.record("Withdrawal refused by its requester", withdrawalId.toString(), request.getPolicyNumber(),
                rejectedBy);
        }
        return toView(withdrawals.save(request));
    }

    @Override
    @Transactional(readOnly = true)
    public List<WithdrawalView> listWithdrawals(String policyNumber) {
        return withdrawals.findByPolicyNumberOrderByRequestedAtDesc(policyNumber).stream().map(this::toView).toList();
    }

    /** What may leave is the balance less the loan lien, down to the version's minimum balance. */
    private void refuseBelowMinimum(Account account, BigDecimal amount) {
        BigDecimal lien = policyApi.getCashValue(account.getPolicyNumber()).loanEncumbranceAmount();
        BigDecimal minimum = productApi.resolveAccumulationPlan(account.getProductVersionId()).minimumBalance();
        BigDecimal available = account.getBalance().subtract(lien);
        // The withdrawal fee comes out of what is left (product V32), so where charges may not cross the minimum the fee
        // counts against it too -- and the most that can be withdrawn is what leaves room for its own fee.
        var withdrawalFees = chargesIn(account, LocalDate.now()).stream()
            .filter(c -> "WITHDRAWAL".equals(c.when())).toList();
        var fees = withdrawalFees.isEmpty() || chosenCharges.mayGoBelowMinimum()
            ? List.<tz.co.nlolo.lifeplatform.product.api.AccountChargeView>of() : withdrawalFees;
        BigDecimal fee = fees.stream().map(c -> c.on(amount)).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal left = available.subtract(amount).subtract(fee);
        if (left.compareTo(minimum) < 0) {
            BigDecimal flat = fees.stream().filter(c -> "FLAT".equals(c.amountType())).map(c -> c.on(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal rate = fees.stream().filter(c -> "PERCENT".equals(c.amountType())).map(c -> c.amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add).divide(HUNDRED, 10, RoundingMode.HALF_EVEN);
            BigDecimal most = available.subtract(minimum).subtract(flat).divide(BigDecimal.ONE.add(rate), 2, RoundingMode.DOWN)
                .max(BigDecimal.ZERO);
            throw new AccumulationStateException("A withdrawal of " + amount.setScale(2, RoundingMode.HALF_EVEN)
                + (fee.signum() > 0 ? " and its fee of " + fee.setScale(2, RoundingMode.HALF_EVEN) : "")
                + " would leave " + left.setScale(2, RoundingMode.HALF_EVEN) + ", below this product's minimum balance of "
                + minimum.setScale(2, RoundingMode.HALF_EVEN) + ". The most that can be withdrawn is " + most + ".");
        }
    }

    /**
     * {@code payment.DisbursementCompleted} / {@code DisbursementFailed} with purpose
     * WITHDRAWAL_PAYOUT. A failure puts the money back by REVERSING the withdrawal entry -- the
     * original stays, unedited, and the statement shows both.
     */
    @Transactional
    public void settleWithdrawal(UUID withdrawalId, UUID disbursementId, boolean paid) {
        WithdrawalRequest request = withdrawals.findById(withdrawalId).orElse(null);
        if (request == null) {
            return;
        }
        if (paid) {
            if (request.markPaid(disbursementId)) {
                withdrawals.save(request);
                // IFRS 17 I3b (guide G-04): the withdrawal left the bank; the ledger clears what the WITHDRAWAL entry
                // made payable (2340). On the real transition only.
                events.publishEvent(DomainEventEnvelope.of("accumulation.PayoutPaid", TenantContext.get(), Map.of(
                    "payoutRef", "withdrawal:" + withdrawalId, "paymentRef", withdrawalId.toString(),
                    "policyNumber", request.getPolicyNumber(),
                    "amount", Map.of("amount", request.getAmount().toPlainString(), "currencyCode", request.getCurrency()))));
            }
            return;
        }
        if (!request.markFailed(disbursementId)) {
            return; // already settled: a redelivery
        }
        withdrawals.save(request);
        Posting posting = postings.findByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), "withdrawal",
            "withdrawal:" + withdrawalId).orElseThrow();
        LedgerEntry original = entries.findByPostingIdOrderBySeq(posting.getPostingId()).get(0);
        // Posted even onto a CLOSED account: LedgerService has no requireOpen, deliberately -- the
        // money is real and the ledger must say where it is.
        ledger.post(request.getPolicyNumber(), new LedgerService.Source("reversal", "reversal:" + original.getEntryId()),
            List.of(new LedgerService.Line(EntryType.REVERSAL, original.getAmount().negate(), LocalDate.now(),
                "Withdrawal payment failed", original.getEntryId())),
            "system", null);
        accounts.findById(request.getPolicyNumber()).filter(a -> a.status() == AccountStatus.CLOSED).ifPresent(a ->
            log.error("Withdrawal {} on policy {} failed after its account closed ({}); {} is back on the closed account "
                + "and must be refunded by hand", withdrawalId, a.getPolicyNumber(), a.getClosedReason(), request.getAmount()));
    }

    private WithdrawalView toView(WithdrawalRequest w) {
        return new WithdrawalView(w.getWithdrawalId(), w.getPolicyNumber(), w.getAmount(), w.getCurrency(), w.getPayeeRef(),
            w.getStatus(), w.getRequestedBy(), w.getRequestedAt(), w.getApprovedBy(), w.getApprovedAt(), w.route(),
            w.getRejectedBy(), w.getRejectedAt(), w.getRejectionReason());
    }

    // ---- Top-ups and transfers in (task 6) -----------------------------------------------------

    @Override
    @Transactional
    public TopUpView requestTopUp(String policyNumber, BigDecimal amount, String payerRef, String requestedBy) {
        if (payerRef == null || payerRef.isBlank()) {
            throw new AccumulationStateException("A top-up needs a payer reference");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new AccumulationStateException("A top-up must be for more than zero");
        }
        Account account = loadOpen(policyNumber);
        deposits.refuseMovement(account);
        refuseIfMaturedTermAccount(account);
        TopUpRequest request = topUps.save(new TopUpRequest(TenantContext.get(), policyNumber,
            amount.setScale(2, RoundingMode.UNNECESSARY), account.getCurrency(), payerRef, requestedBy));
        events.publishEvent(DomainEventEnvelope.of("accumulation.TopUpRequested", TenantContext.get(), Map.of(
            "topUpId", request.getTopUpId().toString(),
            "idempotencyKey", "topup:" + request.getTopUpId(),
            "policyNumber", policyNumber,
            "payerRef", payerRef,
            "amount", Map.of("amount", request.getAmount().toPlainString(), "currencyCode", request.getCurrency()))));
        return toView(request);
    }

    private static final java.util.Set<String> RECEIVED_METHODS =
        java.util.Set.of("CASH", "BANK_DEPOSIT", "CHEQUE", "LIPA_NUMBER", "TANQR");

    @Transactional
    public TopUpView recordTopUp(String policyNumber, BigDecimal amount, String method, String reference,
                                 LocalDate receivedOn, String payerRef, String recordedBy) {
        return recordTopUp(policyNumber, amount, method, reference, receivedOn, payerRef, recordedBy, (UUID) null);
    }

    /** {@code fieldReceiptId}: the agent's cash this deposit brings in (2026-11-11), carried to payment's receipt. */
    @Transactional
    public TopUpView recordTopUp(String policyNumber, BigDecimal amount, String method, String reference,
                                 LocalDate receivedOn, String payerRef, String recordedBy, UUID fieldReceiptId) {
        if (method == null || !RECEIVED_METHODS.contains(method)) {
            throw new AccumulationStateException("Say how the money came in: cash, bank deposit, cheque, Lipa number or TANQR");
        }
        String ref = reference == null ? "" : reference.trim();
        if (ref.isEmpty()) {
            throw new AccumulationStateException("A top-up received by hand needs its reference, so the same money cannot be "
                + "credited twice");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new AccumulationStateException("A top-up must be for more than zero");
        }
        if (receivedOn == null || receivedOn.isAfter(LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")))) {
            throw new AccumulationStateException("Say the day the money was received; it cannot be later than today");
        }
        if (topUps.existsByTenantIdAndMethodAndReferenceAndStatusNot(TenantContext.get(), method, ref, "FAILED")) {
            throw new AccumulationStateException("A top-up with this reference (" + ref + ") is already recorded");
        }
        Account account = loadOpen(policyNumber);
        deposits.refuseMovement(account);
        refuseIfMaturedTermAccount(account);
        String payer = payerRef == null || payerRef.isBlank() ? "—" : payerRef.trim();
        TopUpRequest request = topUps.save(TopUpRequest.received(TenantContext.get(), policyNumber,
            amount.setScale(2, RoundingMode.UNNECESSARY), account.getCurrency(), method, ref, receivedOn, payer, recordedBy));
        // Payment receipts it as a deposit a second person confirms (2026-11-07), and its confirmation credits the
        // account by the same road a mobile-money top-up takes; a refusal fails it.
        Map<String, Object> requested = new java.util.HashMap<>(Map.of(
            "topUpId", request.getTopUpId().toString(),
            "idempotencyKey", "topup:" + request.getTopUpId(),
            "policyNumber", policyNumber,
            "payerRef", payer,
            "method", method,
            "reference", ref,
            "receivedOn", receivedOn.toString(),
            "recordedBy", recordedBy,
            "amount", Map.of("amount", request.getAmount().toPlainString(), "currencyCode", request.getCurrency())));
        // Agent cash brought in (2026-11-11): payment links its receipt to it, so confirming closes the agent's cash.
        if (fieldReceiptId != null) requested.put("fieldReceiptId", fieldReceiptId.toString());
        events.publishEvent(DomainEventEnvelope.of("accumulation.TopUpRequested", TenantContext.get(), requested));
        return toView(request);
    }

    /** The money is in. Credited at the CONTRIBUTION rate: a top-up is a contribution the customer chose. */
    @Transactional
    public void creditTopUp(UUID topUpId, BigDecimal amount, LocalDate confirmedOn) {
        TopUpRequest request = topUps.findById(topUpId).orElse(null);
        if (request == null || !request.markCollected()) {
            return;
        }
        topUps.save(request);
        Account account = loadOpen(request.getPolicyNumber());
        LocalDate effective = confirmedOn.isBefore(account.getOpenedOn()) ? account.getOpenedOn() : confirmedOn;
        int year = PolicyYears.of(account.getOpenedOn(), effective);
        var catalogue = chosenCharges.of(request.getPolicyNumber(), account.getProductVersionId());
        if (catalogue.catalogue()) {
            List<LedgerService.Line> lines = new java.util.ArrayList<>();
            lines.add(LedgerService.Line.of(EntryType.TOP_UP, amount, effective, topUpReason(request)));
            lines.addAll(chosenCharges.lines(catalogue.in(year), premiumCharges(account), amount,
                room(account, account.getBalance().add(amount)), effective));
            ledger.post(request.getPolicyNumber(), topUpSource(request), lines,
                request.getRequestedBy(), null);
            return;
        }
        BigDecimal pct = productApi.resolveAccumulationPlan(account.getProductVersionId()).chargesFor(year)
            .contributionAllocationPercent();
        BigDecimal charge = amount.multiply(pct).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
        ledger.post(request.getPolicyNumber(), topUpSource(request), List.of(
            LedgerService.Line.of(EntryType.TOP_UP, amount, effective, topUpReason(request)),
            LedgerService.Line.of(EntryType.ALLOCATION_CHARGE, charge.negate(), effective,
                "Allocation charge " + pct.stripTrailingZeros().toPlainString() + "% (policy year " + year + ")")),
            request.getRequestedBy(), null);
    }

    /**
     * The ledger line's words: "Top-up from +255..." for a mobile-money request; "Top-up by cash, RC-104" for money
     * received by hand, with who paid when the slip names them (2026-10-28) -- it used to read "Top-up from —".
     */
    private static String topUpReason(TopUpRequest request) {
        if ("MOBILE_MONEY".equals(request.getMethod())) return "Top-up from " + request.getPayerRef();
        String how = switch (request.getMethod()) {
            case "CASH" -> "cash";
            case "BANK_DEPOSIT" -> "bank deposit";
            case "CHEQUE" -> "cheque";
            case "LIPA_NUMBER" -> "Lipa number";
            default -> request.getMethod();
        };
        boolean named = request.getPayerRef() != null && !"—".equals(request.getPayerRef());
        return "Top-up by " + how + ", " + request.getReference() + (named ? " from " + request.getPayerRef() : "");
    }

    /** The top-up's ledger source, carrying how the money came in so the GL debits the account it reached. */
    private static LedgerService.Source topUpSource(TopUpRequest request) {
        return new LedgerService.Source("topup", "topup:" + request.getTopUpId(), request.getMethod());
    }

    @Transactional
    public void failTopUp(UUID topUpId) {
        topUps.findById(topUpId).filter(TopUpRequest::markFailed).ifPresent(topUps::save);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TopUpView> listTopUps(String policyNumber) {
        return topUps.findByPolicyNumberOrderByRequestedAtDesc(policyNumber).stream().map(this::toView).toList();
    }

    /**
     * One person, unlike a withdrawal: it records money that has ALREADY arrived, with its document,
     * and moves nothing out. If two-person recording is wanted later, it takes the withdrawal's shape.
     */
    @Override
    @Transactional
    public TransferInView recordTransferIn(String policyNumber, BigDecimal amount, String sourceScheme,
                                           String documentRef, String recordedBy) {
        if (sourceScheme == null || sourceScheme.isBlank()) {
            throw new AccumulationStateException("A transfer in must name the scheme it came from");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new AccumulationStateException("A transfer in must be for more than zero");
        }
        Account account = loadOpen(policyNumber);
        deposits.refuseMovement(account);
        refuseIfMaturedTermAccount(account);
        TransferIn transfer = transfers.save(new TransferIn(TenantContext.get(), policyNumber,
            amount.setScale(2, RoundingMode.UNNECESSARY), account.getCurrency(), sourceScheme, documentRef, recordedBy));
        LocalDate today = LocalDate.now();
        LocalDate effective = today.isBefore(account.getOpenedOn()) ? account.getOpenedOn() : today;
        int year = PolicyYears.of(account.getOpenedOn(), effective);
        var catalogue = chosenCharges.of(policyNumber, account.getProductVersionId());
        if (catalogue.catalogue()) {
            // A transfer in is a deposit: the deposit and transfer-in charges, and the opening one if it is the first.
            Set<String> when = new java.util.HashSet<>(Set.of("DEPOSIT", "TRANSFER_IN"));
            if (account.getLastSeq() == 0) {
                when.add("OPENING");
            }
            List<LedgerService.Line> lines = new java.util.ArrayList<>();
            lines.add(LedgerService.Line.of(EntryType.TRANSFER_IN, transfer.getAmount(), effective,
                "Transfer in from " + sourceScheme));
            lines.addAll(chosenCharges.lines(catalogue.in(year), when, transfer.getAmount(),
                room(account, account.getBalance().add(transfer.getAmount())), effective));
            ledger.post(policyNumber, new LedgerService.Source("transfer", "transfer:" + transfer.getTransferId()), lines,
                recordedBy, null);
            return toView(transfer);
        }
        BigDecimal pct = productApi.resolveAccumulationPlan(account.getProductVersionId()).chargesFor(year)
            .transferAllocationPercent();
        BigDecimal charge = transfer.getAmount().multiply(pct).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
        ledger.post(policyNumber, new LedgerService.Source("transfer", "transfer:" + transfer.getTransferId()), List.of(
            LedgerService.Line.of(EntryType.TRANSFER_IN, transfer.getAmount(), effective, "Transfer in from " + sourceScheme),
            LedgerService.Line.of(EntryType.ALLOCATION_CHARGE, charge.negate(), effective,
                "Transfer allocation charge " + pct.stripTrailingZeros().toPlainString() + "% (policy year " + year + ")")),
            recordedBy, null);
        return toView(transfer);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TransferInView> listTransfersIn(String policyNumber) {
        return transfers.findByPolicyNumberOrderByRecordedAtDesc(policyNumber).stream().map(this::toView).toList();
    }

    private TopUpView toView(TopUpRequest t) {
        return new TopUpView(t.getTopUpId(), t.getPolicyNumber(), t.getAmount(), t.getCurrency(), t.getPayerRef(),
            t.getStatus(), t.getRequestedBy(), t.getRequestedAt(), t.getMethod(), t.getReference(), t.getReceivedOn());
    }

    private TransferInView toView(TransferIn t) {
        return new TransferInView(t.getTransferId(), t.getPolicyNumber(), t.getAmount(), t.getCurrency(),
            t.getSourceScheme(), t.getDocumentRef(), t.getRecordedBy(), t.getRecordedAt());
    }

    // ---- Adjustments: a person's correction, two people (task 6) -------------------------------

    @Override
    @Transactional
    public AdjustmentView proposeAdjustment(String policyNumber, BigDecimal amount, String reason, String proposedBy) {
        if (amount == null || amount.signum() == 0) {
            throw new AccumulationStateException("An adjustment must move the balance by something");
        }
        if (reason == null || reason.isBlank()) {
            throw new AccumulationStateException("An adjustment needs a reason");
        }
        loadOpen(policyNumber);
        return toView(adjustments.save(new AdjustmentRequest(TenantContext.get(), policyNumber,
            amount.setScale(2, RoundingMode.UNNECESSARY), reason, proposedBy)));
    }

    /**
     * Posts the ADJUSTMENT entry with created_by = the proposer and approved_by = the approver -- the
     * exact pair ledger_entry_adjustment_approved compares, so the database refuses a same-person
     * adjustment even if this aggregate somehow did not.
     */
    @Override
    @Transactional
    public AdjustmentView approveAdjustment(UUID adjustmentId, String approvedBy) {
        AdjustmentRequest request = adjustments.findById(adjustmentId)
            .orElseThrow(() -> new AccumulationStateException("No adjustment " + adjustmentId));
        loadOpen(request.getPolicyNumber());
        if (ownWork.mayActAlone("accounts.approve-own")) request.allowActingAlone();
        request.approve(approvedBy);
        if (request.isActedAlone()) {
            ownWork.record("Account adjustment approved by its proposer", adjustmentId.toString(),
                request.getPolicyNumber(), approvedBy);
        }
        ledger.post(request.getPolicyNumber(), new LedgerService.Source("adjustment", "adjustment:" + adjustmentId),
            List.of(LedgerService.Line.of(EntryType.ADJUSTMENT, request.getAmount(), LocalDate.now(), request.getReason())),
            request.getProposedBy(), approvedBy);
        return toView(adjustments.save(request));
    }

    @Override
    @Transactional
    public AdjustmentView rejectAdjustment(UUID adjustmentId, String rejectedBy) {
        AdjustmentRequest request = adjustments.findById(adjustmentId)
            .orElseThrow(() -> new AccumulationStateException("No adjustment " + adjustmentId));
        if (ownWork.mayActAlone("accounts.approve-own")) request.allowActingAlone();
        request.reject(rejectedBy);
        if (request.isActedAlone()) {
            ownWork.record("Account adjustment refused by its proposer", adjustmentId.toString(),
                request.getPolicyNumber(), rejectedBy);
        }
        return toView(adjustments.save(request));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdjustmentView> listAdjustments(String policyNumber) {
        return adjustments.findByPolicyNumberOrderByProposedAtDesc(policyNumber).stream().map(this::toView).toList();
    }

    private AdjustmentView toView(AdjustmentRequest a) {
        return new AdjustmentView(a.getAdjustmentId(), a.getPolicyNumber(), a.getAmount(), a.getReason(), a.getStatus(),
            a.getProposedBy(), a.getProposedAt(), a.getDecidedBy(), a.getDecidedAt());
    }

    // ---- Once per Idempotency-Key: what the REST layer calls ---------------------------------------
    //
    // Not @Transactional: IdempotentRequests opens the one transaction the create and its key share,
    // and the unkeyed call inside it joins that transaction (a self-call, so its own annotation is not
    // what applies -- the template's transaction is).

    @Override
    public WithdrawalView requestWithdrawal(String policyNumber, BigDecimal amount, String payeeRef, String requestedBy,
                                            String idempotencyKey) {
        return keyed.once(idempotencyKey, "WITHDRAWAL", policyNumber, requestedBy,
            () -> requestWithdrawal(policyNumber, amount, payeeRef, requestedBy), WithdrawalView::withdrawalId,
            id -> toView(withdrawals.findById(id).orElseThrow()));
    }

    @Override
    public WithdrawalView requestWithdrawal(String policyNumber, BigDecimal amount, PayoutRoute route, String requestedBy,
                                            String idempotencyKey) {
        return keyed.once(idempotencyKey, "WITHDRAWAL", policyNumber, requestedBy,
            () -> requestWithdrawal(policyNumber, amount, route, requestedBy), WithdrawalView::withdrawalId,
            id -> toView(withdrawals.findById(id).orElseThrow()));
    }

    @Override
    public TopUpView requestTopUp(String policyNumber, BigDecimal amount, String payerRef, String requestedBy,
                                  String idempotencyKey) {
        return keyed.once(idempotencyKey, "TOP_UP", policyNumber, requestedBy,
            () -> requestTopUp(policyNumber, amount, payerRef, requestedBy), TopUpView::topUpId,
            id -> toView(topUps.findById(id).orElseThrow()));
    }

    @Override
    public TopUpView recordTopUp(String policyNumber, BigDecimal amount, String method, String reference,
                                 LocalDate receivedOn, String payerRef, String recordedBy, String idempotencyKey) {
        return recordTopUp(policyNumber, amount, method, reference, receivedOn, payerRef, recordedBy, idempotencyKey, null);
    }

    @Override
    public TopUpView recordTopUp(String policyNumber, BigDecimal amount, String method, String reference,
                                 LocalDate receivedOn, String payerRef, String recordedBy, String idempotencyKey,
                                 UUID fieldReceiptId) {
        return keyed.once(idempotencyKey, "TOP_UP", policyNumber, recordedBy,
            () -> recordTopUp(policyNumber, amount, method, reference, receivedOn, payerRef, recordedBy, fieldReceiptId),
            TopUpView::topUpId, id -> toView(topUps.findById(id).orElseThrow()));
    }

    @Override
    public TransferInView recordTransferIn(String policyNumber, BigDecimal amount, String sourceScheme, String documentRef,
                                           String recordedBy, String idempotencyKey) {
        return keyed.once(idempotencyKey, "TRANSFER_IN", policyNumber, recordedBy,
            () -> recordTransferIn(policyNumber, amount, sourceScheme, documentRef, recordedBy), TransferInView::transferId,
            id -> toView(transfers.findById(id).orElseThrow()));
    }

    @Override
    public AdjustmentView proposeAdjustment(String policyNumber, BigDecimal amount, String reason, String proposedBy,
                                            String idempotencyKey) {
        return keyed.once(idempotencyKey, "ADJUSTMENT", policyNumber, proposedBy,
            () -> proposeAdjustment(policyNumber, amount, reason, proposedBy), AdjustmentView::adjustmentId,
            id -> toView(adjustments.findById(id).orElseThrow()));
    }

    @Override
    public RateDeclarationView proposeRate(UUID productId, BigDecimal ratePercent, LocalDate effectiveFrom, String proposedBy,
                                           String idempotencyKey) {
        return keyed.once(idempotencyKey, "RATE_DECLARATION", productId.toString(), proposedBy,
            () -> proposeRate(productId, ratePercent, effectiveFrom, proposedBy), RateDeclarationView::declarationId,
            id -> toView(rates.findById(id).orElseThrow()));
    }

    // ---- Fixed-term deposits (2026-10-02): the rules live in Deposits --------------------------

    @Override
    @Transactional(readOnly = true)
    public boolean isDeposit(String policyNumber) {
        return accounts.findById(policyNumber).map(a -> deposits.isDepositVersion(a.getProductVersionId())).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DepositView> findDeposit(String policyNumber) {
        return deposits.find(policyNumber);
    }

    @Override
    public MaturityInstructionView recordMaturityInstruction(String policyNumber, MaturityAction action, Integer termMonths,
                                                             String payeeRef, String recordedBy, String idempotencyKey) {
        return keyed.once(idempotencyKey, "MATURITY_INSTRUCTION", policyNumber, recordedBy,
            () -> deposits.instruct(policyNumber, action, termMonths, payeeRef, recordedBy),
            MaturityInstructionView::instructionId, deposits::instructionView);
    }

    @Override
    public MaturityInstructionView recordMaturityInstruction(String policyNumber, MaturityAction action, Integer termMonths,
                                                             tz.co.nlolo.lifeplatform.PayoutRoute route, String recordedBy, String idempotencyKey) {
        return keyed.once(idempotencyKey, "MATURITY_INSTRUCTION", policyNumber, recordedBy,
            () -> deposits.instruct(policyNumber, action, termMonths, route, recordedBy),
            MaturityInstructionView::instructionId, deposits::instructionView);
    }

    @Override
    public DepositPeriodView payOutMaturedDeposit(String policyNumber, String payeeRef, String requestedBy,
                                                  String idempotencyKey) {
        return keyed.once(idempotencyKey, "DEPOSIT_PAYOUT", policyNumber, requestedBy,
            () -> deposits.payOutAwaiting(policyNumber, payeeRef, requestedBy),
            DepositPeriodView::periodId, deposits::periodView);
    }

    @Override
    public DepositPeriodView payOutMaturedDeposit(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy,
                                                  String idempotencyKey) {
        return keyed.once(idempotencyKey, "DEPOSIT_PAYOUT", policyNumber, requestedBy,
            () -> deposits.payOutAwaiting(policyNumber, route, requestedBy),
            DepositPeriodView::periodId, deposits::periodView);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AwaitingPayeeView> listAwaitingPayee() {
        return deposits.awaiting();
    }

    // ---- Term accounts (2026-10-21): a savings account that pays nothing out until it matures -----
    //
    // Everything else is an ordinary account's: contributions, top-ups, charges, month-end, the
    // death value. What differs is the rate (the policy's own, locked at sale -- see AccountValuer),
    // that money out is refused until maturity, and that maturity pays the whole balance out.

    /** Asked of product first, as Deposits does, so an ordinary account's path never reaches V5's table. */
    private Optional<TermAccount> termAccountOf(Account account) {
        if (!productApi.resolveAccumulationPlan(account.getProductVersionId()).isTermAccount()) {
            return Optional.empty();
        }
        return termAccounts.findByPolicyNumber(account.getPolicyNumber());
    }

    /** Money out -- a withdrawal (here) or a surrender (policy) -- waits for maturity. Money in never does. */
    private void refuseIfLockedTermAccount(Account account) {
        termAccountOf(account).ifPresent(t -> {
            if (t.status() == TermAccountStatus.RUNNING) {
                throw new AccumulationStateException("This account is locked until it matures on " + t.getMaturityDate());
            }
            throw new AccumulationStateException("This account matured on " + t.getMaturityDate()
                + "; its balance is paid out to a payee, not withdrawn");
        });
    }

    /** After maturity the account only waits to be paid out: nothing more goes in. */
    private void refuseIfMaturedTermAccount(Account account) {
        termAccountOf(account).filter(t -> t.status() != TermAccountStatus.RUNNING).ifPresent(t -> {
            throw new AccumulationStateException("This account matured on " + t.getMaturityDate()
                + " and is being paid out; nothing more can be added");
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TermAccountView> findTermAccount(String policyNumber) {
        return accounts.findById(policyNumber).flatMap(this::termAccountOf).map(AccumulationApiImpl::view);
    }

    @Override
    public TermAccountView payOutMaturedTermAccount(String policyNumber, String payeeRef, String requestedBy,
                                                    String idempotencyKey) {
        return keyed.once(idempotencyKey, "TERM_ACCOUNT_PAYOUT", policyNumber, requestedBy,
            () -> payOutAwaitingTermAccount(policyNumber, payeeRef, requestedBy), TermAccountView::termAccountId,
            id -> view(termAccounts.findById(id).orElseThrow()));
    }

    @Override
    public TermAccountView payOutMaturedTermAccount(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy,
                                                    String idempotencyKey) {
        return keyed.once(idempotencyKey, "TERM_ACCOUNT_PAYOUT", policyNumber, requestedBy,
            () -> payOutAwaitingTermAccount(policyNumber, route, requestedBy), TermAccountView::termAccountId,
            id -> view(termAccounts.findById(id).orElseThrow()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AwaitingPayeeView> listTermAccountsAwaitingPayee() {
        return termAccounts.findByStatusOrderByMaturedOn(TermAccountStatus.AWAITING_PAYEE.name()).stream()
            .flatMap(t -> accounts.findById(t.getPolicyNumber()).stream()
                .filter(a -> a.status() == AccountStatus.OPEN)
                .map(a -> new AwaitingPayeeView(a.getPolicyNumber(), a.getBalance(), a.getCurrency(), t.getMaturedOn())))
            .toList();
    }

    /**
     * One term account's maturity, in one transaction: the months completed before it, the interest from the last
     * month-end to the maturity day (once, keyed on the policy), then the whole balance to the number contributions
     * came from -- or, with no number, the money waits on the account for finance to name one. Idempotent: an account
     * that no longer RUNS is left alone.
     */
    @Transactional
    public void matureTermAccount(String policyNumber, LocalDate today) {
        Account account = accounts.lockForPosting(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        TermAccount term = termAccounts.findByPolicyNumber(policyNumber).orElse(null);
        if (term == null || term.status() != TermAccountStatus.RUNNING || term.getMaturityDate().isAfter(today)
                || account.status() != AccountStatus.OPEN) {
            return;
        }
        LocalDate on = term.getMaturityDate();
        postMonthEnds(policyNumber, on.plusDays(1)); // every month that ended on or before the maturity day
        if (account.status() != AccountStatus.OPEN) {
            return; // its last fee exhausted it: the policy lapsed, and there is nothing to pay
        }
        BigDecimal interest = valuer.interestBetween(account, interestFrom(account, on), on);
        if (interest.signum() != 0) {
            ledger.post(policyNumber, new LedgerService.Source("term-account-interest", "term-account-interest:" + policyNumber),
                List.of(LedgerService.Line.of(EntryType.INTEREST, interest, on,
                    "Interest to maturity at " + term.getRatePercent().stripTrailingZeros().toPlainString() + "%")),
                "system", null);
        }
        tz.co.nlolo.lifeplatform.PayoutRoute payee = term.getDefaultPayeeRef() == null ? null : tz.co.nlolo.lifeplatform.PayoutRoute.mobileMoney(term.getDefaultPayeeRef());
        if (payee == null) {
            log.warn("Term account {} matured with no number to pay it to; {} waits on the account for a payee",
                policyNumber, account.getBalance());
            term.awaitPayee(on);
            termAccounts.save(term);
            return;
        }
        payOutTermAccount(account, term, payee, on, "system");
    }

    /**
     * The whole balance out, less the maturity charges the policy was issued on (taken once, on the first attempt),
     * closing the account; then the payment, through payment. Each attempt is its own source reference, as a
     * deposit's is, so a retry after a failed payment posts and pays again rather than being taken for a redelivery.
     */
    private void payOutTermAccount(Account account, TermAccount term, tz.co.nlolo.lifeplatform.PayoutRoute payee, LocalDate on, String by) {
        String policyNumber = account.getPolicyNumber();
        int attempt = term.recordPayoutAttempt();
        String ref = policyNumber + ":" + attempt;
        BigDecimal value = account.getBalance();
        List<LedgerService.Line> lines = new java.util.ArrayList<>();
        BigDecimal paid = value;
        var exitCharges = maturityCharges(account, term.getMaturityDate());
        if (attempt == 1 && !exitCharges.isEmpty() && value.signum() > 0) {
            List<LedgerService.Line> charges = chosenCharges.lines(exitCharges, Set.of("MATURITY"), value, value, on);
            lines.addAll(charges);
            paid = value.subtract(ChosenCharges.total(charges));
        }
        // The policy's loans first (E7), while the account still shows its value; keyed on the term, not the attempt,
        // so a retry after a failed payment is answered with what was taken and pays only the rest.
        BigDecimal loanRepaid = loanNetting.repay(policyNumber, paid, account.getCurrency(),
            tz.co.nlolo.lifeplatform.policy.api.LoanNetting.Payout.ACCOUNT, policyNumber + ":term-maturity", by);
        if (paid.signum() > 0) {
            lines.add(LedgerService.Line.of(EntryType.MATURITY, paid.negate(), on, "Matured; paid to " + payee.describe()));
        }
        if (!lines.isEmpty()) {
            ledger.post(policyNumber, new LedgerService.Source("term-account-maturity", "term-account-maturity:" + ref),
                lines, by, null);
        }
        account.close("MATURED", on);
        accounts.save(account);
        term.paidOut(on);
        termAccounts.save(term);
        if (paid.signum() > 0) {
            Map<String, Object> payout = new java.util.LinkedHashMap<>(payee.toPayload());
            payout.putAll(Map.of(
                "purpose", "TERM_ACCOUNT_MATURITY_PAYOUT",
                "sourceRef", ref,
                "idempotencyKey", "term-account-maturity:" + ref,
                "policyNumber", policyNumber,
                // What is left after the loans; payment asks the rail for nothing where they took it all.
                "amount", Map.of("amount", paid.subtract(loanRepaid).toPlainString(), "currencyCode", account.getCurrency())));
            events.publishEvent(DomainEventEnvelope.of("accumulation.PayoutRequested", TenantContext.get(), payout));
        }
        policyApi.markMatured(policyNumber, "system:accumulation");
    }

    /** Finance names the number a waiting term account is paid to. */
    @Transactional
    public TermAccountView payOutAwaitingTermAccount(String policyNumber, String payeeRef, String by) {
        if (payeeRef == null || payeeRef.isBlank()) {
            throw new AccumulationStateException("A payout needs a payee reference");
        }
        return payOutAwaitingTermAccount(policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute.mobileMoney(payeeRef), by);
    }

    /** Finance names the payee and how it is paid (2026-10-28): mobile money, a bank transfer or a cheque. */
    @Transactional
    public TermAccountView payOutAwaitingTermAccount(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route, String by) {
        Account account = accounts.lockForPosting(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        TermAccount term = termAccountOf(account).filter(t -> t.status() == TermAccountStatus.AWAITING_PAYEE)
            .filter(t -> account.status() == AccountStatus.OPEN)
            .orElseThrow(() -> new AccumulationStateException("Policy " + policyNumber
                + " has no matured term account waiting for a payee"));
        term.payTo(route.payee());
        payOutTermAccount(account, term, route, LocalDate.now(), by);
        return view(term);
    }

    /**
     * {@code payment.DisbursementCompleted} / {@code DisbursementFailed} for a term account's maturity. A failure
     * reverses the MATURITY entry -- never edits it -- and the account reopens to wait for a payee. A completed payment
     * needs nothing more: the account closed and the policy matured when it was requested.
     */
    @Transactional
    public void settleTermAccountPayout(String sourceRef, boolean paid) {
        settleTermAccountPayout(sourceRef, paid, null);
    }

    /** As above, with what the rail paid -- the maturity less the loans it repaid (E7); null is the whole maturity. */
    @Transactional
    public void settleTermAccountPayout(String sourceRef, boolean paid, BigDecimal railPaid) {
        Posting posting = postings.findByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), "term-account-maturity",
            "term-account-maturity:" + sourceRef).orElse(null);
        if (posting == null) {
            return;
        }
        LedgerEntry maturity = entries.findByPostingIdOrderBySeq(posting.getPostingId()).stream()
            .filter(e -> e.type() == EntryType.MATURITY).findFirst().orElse(null);
        if (maturity == null) {
            return;
        }
        if (paid) {
            // IFRS 17 I3b, as a deposit's: the maturity left the bank; the ledger clears what the MATURITY entry made payable.
            events.publishEvent(DomainEventEnvelope.of("accumulation.PayoutPaid", TenantContext.get(), Map.of(
                "payoutRef", "term-account-maturity:" + sourceRef, "paymentRef", sourceRef,
                "policyNumber", maturity.getPolicyNumber(),
                "amount", Map.of("amount", (railPaid != null ? railPaid : maturity.getAmount().abs()).toPlainString(),
                    "currencyCode", accounts.findById(maturity.getPolicyNumber()).orElseThrow().getCurrency()))));
            return;
        }
        if (postings.findByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), "reversal",
                "reversal:" + maturity.getEntryId()).isPresent()) {
            return; // a redelivery
        }
        Account account = accounts.lockForPosting(maturity.getPolicyNumber()).orElseThrow();
        ledger.post(account.getPolicyNumber(), new LedgerService.Source("reversal", "reversal:" + maturity.getEntryId()),
            List.of(new LedgerService.Line(EntryType.REVERSAL, maturity.getAmount().negate(), LocalDate.now(),
                "Maturity payment failed; waiting for a payee", maturity.getEntryId())), "system", null);
        account.reopenAwaitingPayee();
        accounts.save(account);
        termAccounts.findByPolicyNumber(account.getPolicyNumber()).ifPresent(t -> {
            t.awaitPayee(LocalDate.now());
            termAccounts.save(t);
        });
        log.warn("The maturity payment of term account {} failed; the money is back on the account and waits for a payee",
            account.getPolicyNumber());
    }

    private static TermAccountView view(TermAccount t) {
        return new TermAccountView(t.getTermAccountId(), t.getPolicyNumber(), t.getRatePercent(), t.getMaturityDate(),
            t.status(), t.getDefaultPayeeRef(), t.getMaturedOn());
    }

    // ---- Statements (task 8) ----------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public StatementView statement(String policyNumber, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw new AccumulationStateException("A statement's period must end on or after it starts");
        }
        Account account = accounts.findById(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        StatementView view = StatementBuilder.build(policyNumber, account.getCurrency(), entries(policyNumber), from, to,
            account.getLastSeq());
        reconcile(view);
        return view;
    }

    /**
     * The statement against an independent sum, not against itself. A statement that does not add up
     * must never reach a customer, so a mismatch refuses to file at all.
     */
    private void reconcile(StatementView view) {
        BigDecimal ledgerTotal = entries.sumThrough(view.policyNumber(), view.periodTo(), view.lastSeq());
        if (view.closingBalance().compareTo(ledgerTotal) != 0) {
            throw new IllegalStateException("Statement for " + view.policyNumber() + " to " + view.periodTo()
                + " closes at " + view.closingBalance() + " but the ledger holds " + ledgerTotal + " -- not filed");
        }
    }

    @Override
    @Transactional
    public StatementRecordView generateStatement(String policyNumber, LocalDate from, LocalDate to, String generatedBy) {
        return toView(fileStatement(policyNumber, from, to, generatedBy, false));
    }

    /**
     * Shared by on-demand and the annual run; only the annual run sets {@code annual}, and only then
     * does communication send the SMS. Filed once per (policy, period, last seq): asked again with
     * nothing new posted it returns the existing record, and a later correction -- a new entry with
     * a higher seq -- makes a NEW statement rather than changing an old one.
     */
    Statement fileStatement(String policyNumber, LocalDate from, LocalDate to, String generatedBy, boolean annual) {
        StatementView view = statement(policyNumber, from, to);
        Optional<Statement> existing = statementRepository.findByPolicyNumberAndPeriodFromAndPeriodToAndLastSeq(
            policyNumber, from, to, view.lastSeq());
        if (existing.isPresent()) {
            return existing.get();
        }
        // The upload is the one side effect a rollback cannot undo; a failed save after it leaves an
        // orphan object. The same trade every DocumentApi caller on this platform makes.
        // In the company's letterhead, signed by its statements signatory on the period's last day (2026-11-09).
        byte[] pdf = StatementPdf.render(view, organisation.letterhead(), organisation.signatory(
            tz.co.nlolo.lifeplatform.organisation.api.DocumentKind.STATEMENT, to).orElse(null));
        String ref = documentApi.upload("policy:" + policyNumber, DocumentType.ACCOUNT_STATEMENT, generatedBy,
            new java.io.ByteArrayInputStream(pdf), pdf.length, "application/pdf",
            "statement-" + policyNumber + "-" + from + "-" + to + ".pdf");
        Statement saved = statementRepository.save(new Statement(TenantContext.get(), policyNumber, from, to,
            view.lastSeq(), ref, generatedBy));
        Account account = accounts.findById(policyNumber).orElseThrow();
        events.publishEvent(DomainEventEnvelope.of("accumulation.StatementIssued", TenantContext.get(), Map.of(
            "statementId", saved.getStatementId().toString(),
            "policyNumber", policyNumber,
            "policyholderPartyId", account.getPolicyholderPartyId(),
            "periodFrom", from.toString(),
            "periodTo", to.toString(),
            "closingBalance", Map.of("amount", view.closingBalance().toPlainString(), "currencyCode", view.currency()),
            "interestCredited", Map.of("amount", view.interestCredited().toPlainString(), "currencyCode", view.currency()),
            "annual", annual)));
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<StatementRecordView> listStatements(String policyNumber) {
        return statementRepository.findByPolicyNumberOrderByPeriodToDescGeneratedAtDesc(policyNumber).stream()
            .map(this::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] statementPdf(UUID statementId) {
        Statement s = statementRepository.findById(statementId)
            .orElseThrow(() -> new AccumulationStateException("No statement " + statementId));
        return documentApi.download(s.getDocumentRef());
    }

    private StatementRecordView toView(Statement s) {
        return new StatementRecordView(s.getStatementId(), s.getPolicyNumber(), s.getPeriodFrom(), s.getPeriodTo(),
            s.getLastSeq(), s.getDocumentRef(), s.getGeneratedBy(), s.getGeneratedAt());
    }

    // ---- Closing: surrender, maturity, death, free-look (task 7) --------------------------------
    //
    // Every closing is ONE posting: interest from the day after the last month-end up to the closing
    // date, then the closing entry for the whole balance, with the account closed in the same
    // transaction. Each caller takes the row lock first, so a contribution landing concurrently is
    // either in the interest or waits behind the close -- never missed by one and refused by the other.

    /** The day after the last month-end on or before {@code date}, or the opening day. */
    private LocalDate interestFrom(Account account, LocalDate date) {
        return entries.findByPolicyNumberOrderBySeq(account.getPolicyNumber()).stream()
            .filter(e -> e.type() == EntryType.INTEREST && "month-end".equals(sourceTypeOf(e)) && !e.getEffectiveDate().isAfter(date))
            .map(LedgerEntry::getEffectiveDate).max(LocalDate::compareTo)
            .map(d -> d.plusDays(1)).orElse(account.getOpenedOn());
    }

    private String sourceTypeOf(LedgerEntry e) {
        return postings.findById(e.getPostingId()).map(Posting::getSourceType).orElse("");
    }

    @Override
    @Transactional(readOnly = true)
    public ClosingQuote quoteClosing(String policyNumber, LocalDate asOf) {
        Account account = loadOpen(policyNumber);
        BigDecimal interest = valuer.interestBetween(account, interestFrom(account, asOf), asOf);
        return new ClosingQuote(policyNumber, asOf, account.getBalance(), interest, account.getBalance().add(interest),
            account.getCurrency());
    }

    /** Interest to the day, then the whole balance out, in one posting; closes the account. */
    private BigDecimal close(Account account, LedgerService.Source source, EntryType type, LocalDate on, String reason,
                             String closedReason, String createdBy, String approvedBy) {
        BigDecimal interest = valuer.interestBetween(account, interestFrom(account, on), on);
        BigDecimal value = account.getBalance().add(interest);
        ledger.post(account.getPolicyNumber(), source, List.of(
            LedgerService.Line.of(EntryType.INTEREST, interest, on, "Interest to " + on),
            LedgerService.Line.of(type, value.negate(), on, reason)), createdBy, approvedBy);
        account.close(closedReason, on);
        deposits.endRunning(account, DepositPeriodStatus.TERMINATED, interest, on);
        accounts.save(account);
        return value;
    }

    /**
     * {@code policy.AccountSurrenderApproved}: close on the approval day and pay the value less the
     * surrender charge, through payment, under SURRENDER_PAYOUT with the surrender request id as the
     * source -- so policy's SurrenderPaymentListener marks the request PAID unchanged. The charge is
     * kept by the insurer and is not a ledger entry: the account is emptied either way. A failed
     * payment leaves the SURRENDER entry standing -- cover has already stopped -- and finance retries
     * on step 1's existing path.
     */
    @Transactional
    public void closeForSurrender(String policyNumber, UUID surrenderRequestId, PayoutRoute route,
                                  BigDecimal chargePercent, String approvedBy, LocalDate on) {
        Account account = accounts.lockForPosting(policyNumber).orElse(null);
        if (account == null || account.status() != AccountStatus.OPEN) {
            return; // redelivered after the close, or not an account policy
        }
        BigDecimal value = close(account, new LedgerService.Source("surrender", "surrender:" + surrenderRequestId),
            EntryType.SURRENDER, on, "Surrendered", "SURRENDERED", "system", approvedBy);
        BigDecimal paid = value.multiply(HUNDRED.subtract(chargePercent)).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
        if (paid.signum() <= 0) {
            log.error("Surrender {} of policy {} values to nothing after a {}% charge; no payment requested",
                surrenderRequestId, policyNumber, chargePercent);
            return;
        }
        // The policy's loans are repaid from what the surrender pays (2026-11-07, E7); only the rest goes to the rail.
        // Once per surrender: a redelivery finds the account closed above.
        BigDecimal loanRepaid = loanNetting.repay(policyNumber, paid, account.getCurrency(),
            tz.co.nlolo.lifeplatform.policy.api.LoanNetting.Payout.SURRENDER, surrenderRequestId.toString(), approvedBy);
        // Paid by the route the surrender was requested with (2026-10-28): mobile money, a bank transfer or a cheque.
        Map<String, Object> payout = new java.util.LinkedHashMap<>(route.toPayload());
        payout.putAll(Map.of(
            "purpose", "SURRENDER_PAYOUT",
            "sourceRef", surrenderRequestId.toString(),
            // The bare request id, as step 1's own surrender payout uses -- payment's key registry
            // pays one request once whichever path published it.
            "idempotencyKey", surrenderRequestId.toString(),
            "policyNumber", policyNumber,
            "amount", Map.of("amount", paid.subtract(loanRepaid).toPlainString(), "currencyCode", account.getCurrency()),
            // IFRS 17 I3b: the value before the surrender charge, so the ledger can earn the charge (7310).
            "grossAmount", Map.of("amount", value.toPlainString(), "currencyCode", account.getCurrency()),
            // What repaid the policy's loans, so the ledger does not take it for charge (E-03-SURRENDER clears it).
            "loanRepaidAmount", Map.of("amount", loanRepaid.toPlainString(), "currencyCode", account.getCurrency())));
        events.publishEvent(DomainEventEnvelope.of("accumulation.PayoutRequested", TenantContext.get(), payout));
    }

    /**
     * {@code policy.PolicyCancelledFreeLook}: the account is emptied. No interest -- a free-look
     * cancels the contract from inception -- and the customer is refunded step 2's premiums less
     * deductions; this entry only records that the account no longer holds anything. Keyed on the
     * policy, because the event carries no cancellation id and a policy is cancelled once.
     */
    @Transactional
    public void closeForFreeLook(String policyNumber, String cancelledBy) {
        Account account = accounts.lockForPosting(policyNumber).orElse(null);
        if (account == null || account.status() != AccountStatus.OPEN) {
            return;
        }
        ledger.post(policyNumber, new LedgerService.Source("freelook", "freelook:" + policyNumber), List.of(
            LedgerService.Line.of(EntryType.FREE_LOOK_REFUND, account.getBalance().negate(), LocalDate.now(),
                "Cancelled in the free-look period; refunded as premiums less deductions")),
            "system", cancelledBy);
        account.close("FREE_LOOK", LocalDate.now());
        deposits.endRunning(account, DepositPeriodStatus.CANCELLED, BigDecimal.ZERO.setScale(2), LocalDate.now());
        accounts.save(account);
    }

    /**
     * Called by benefitpayout as an ACCOUNT_VALUE maturity falls due, inside its transaction -- so the
     * closing entry and the DUE instalment commit together or not at all.
     */
    @Override
    @Transactional
    public BigDecimal closeForMaturity(String policyNumber, UUID instalmentId, LocalDate dueDate) {
        LedgerService.Source source = new LedgerService.Source("instalment", "instalment:" + instalmentId);
        Optional<Posting> done = postings.findByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), source.type(), source.ref());
        if (done.isPresent()) {
            return entries.findByPostingIdOrderBySeq(done.get().getPostingId()).stream()
                .filter(e -> e.type() == EntryType.MATURITY).map(e -> e.getAmount().negate())
                .findFirst().orElse(BigDecimal.ZERO.setScale(2));
        }
        Account account = accounts.lockForPosting(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        if (account.status() != AccountStatus.OPEN) {
            return BigDecimal.ZERO.setScale(2);
        }
        var exitCharges = maturityCharges(account, dueDate);
        if (!exitCharges.isEmpty()) {
            // The maturity charges the policy was issued on (product V32), taken from the payout as the account closes.
            BigDecimal interest = valuer.interestBetween(account, interestFrom(account, dueDate), dueDate);
            BigDecimal value = account.getBalance().add(interest);
            List<LedgerService.Line> charges = chosenCharges.lines(exitCharges, Set.of("MATURITY"), value, value, dueDate);
            BigDecimal paid = value.subtract(ChosenCharges.total(charges));
            List<LedgerService.Line> lines = new java.util.ArrayList<>();
            lines.add(LedgerService.Line.of(EntryType.INTEREST, interest, dueDate, "Interest to " + dueDate));
            lines.addAll(charges);
            lines.add(LedgerService.Line.of(EntryType.MATURITY, paid.negate(), dueDate, "Matured"));
            ledger.post(account.getPolicyNumber(), source, lines, "system", null);
            account.close("MATURED", dueDate);
            deposits.endRunning(account, DepositPeriodStatus.TERMINATED, interest, dueDate);
            accounts.save(account);
            return paid;
        }
        return close(account, source, EntryType.MATURITY, dueDate, "Matured", "MATURED", "system", null);
    }

    /**
     * Called by the annuity module as a pension vests, inside its transaction -- so the closing entry,
     * the lump sum and the annuity it buys commit together or not at all. Keyed on the policy: a
     * pension vests once.
     */
    @Override
    @Transactional
    public BigDecimal closeForVesting(String policyNumber, LocalDate vestingDate) {
        LedgerService.Source source = new LedgerService.Source("vesting", "vesting:" + policyNumber);
        Optional<Posting> done = postings.findByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), source.type(), source.ref());
        if (done.isPresent()) {
            return entries.findByPostingIdOrderBySeq(done.get().getPostingId()).stream()
                .filter(e -> e.type() == EntryType.VESTING).map(e -> e.getAmount().negate())
                .findFirst().orElse(BigDecimal.ZERO.setScale(2));
        }
        Account account = accounts.lockForPosting(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        if (account.status() != AccountStatus.OPEN) {
            return BigDecimal.ZERO.setScale(2);
        }
        return close(account, source, EntryType.VESTING, vestingDate, "Vested", "VESTED", "system", null);
    }

    /** A locked pension (spec Q9): nothing leaves before it vests. Product first, as everywhere. */
    private void refuseIfLockedPension(Account account) {
        VestingTerms vesting = productApi.resolveAnnuityPlan(account.getProductVersionId()).vesting();
        if (vesting != null && !Boolean.TRUE.equals(vesting.surrenderBeforeVesting())) {
            throw new AccumulationStateException("This pension cannot be surrendered or withdrawn from before it vests");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public DeathValuation valueAtDeath(String policyNumber, LocalDate dateOfDeath) {
        Account account = accounts.findById(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        List<LedgerEntry> all = entries.findByPolicyNumberOrderBySeq(policyNumber);
        BigDecimal atDeath = keptAtDeath(all, dateOfDeath).stream()
            .map(LedgerEntry::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal interest = account.status() == AccountStatus.OPEN
            ? valuer.interestBetween(account, interestFrom(account, dateOfDeath), dateOfDeath) : BigDecimal.ZERO;
        BigDecimal premiumsBefore = sumOfPremiums(all, e -> !e.getEffectiveDate().isAfter(dateOfDeath));
        BigDecimal contributionsAfter = sumOfPremiums(all, e -> e.getEffectiveDate().isAfter(dateOfDeath));
        return new DeathValuation(atDeath.add(interest).setScale(2, RoundingMode.HALF_EVEN),
            premiumsBefore.setScale(2, RoundingMode.HALF_EVEN), contributionsAfter.setScale(2, RoundingMode.HALF_EVEN),
            account.getCurrency());
    }

    /** "Premiums" for the percentage floor: what the customer paid in -- a transfer in is not a premium. */
    private static BigDecimal sumOfPremiums(List<LedgerEntry> all, java.util.function.Predicate<LedgerEntry> when) {
        return all.stream().filter(e -> (e.type() == EntryType.CONTRIBUTION || e.type() == EntryType.TOP_UP) && when.test(e))
            .map(LedgerEntry::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * The entries a death leaves standing: everything effective on or before it, plus a REVERSAL
     * dated later whose original was on or before it -- that reversal restores money the life
     * assured owned when they died. Shared by valueAtDeath and closeForDeath, so the figure a claim is
     * approved against and the figure the account pays out are one calculation.
     */
    private static List<LedgerEntry> keptAtDeath(List<LedgerEntry> all, LocalDate dateOfDeath) {
        Map<UUID, LedgerEntry> byId = all.stream().collect(Collectors.toMap(LedgerEntry::getEntryId, e -> e));
        return all.stream().filter(e -> !e.getEffectiveDate().isAfter(dateOfDeath)
            || (e.type() == EntryType.REVERSAL && byId.containsKey(e.getReversesEntryId())
                && !byId.get(e.getReversesEntryId()).getEffectiveDate().isAfter(dateOfDeath))).toList();
    }

    /**
     * {@code claims.ClaimApproved} with claimType DEATH. Every entry effective after the death is
     * reversed -- newest first, so the running balance passes back through states that already existed
     * and never dips below zero -- then interest to the death, then DEATH_CLAIM takes the balance.
     * Contributions reversed this way are owed to the estate; the death ceiling adds them to the
     * claim, so they reach the claimant with the death benefit.
     */
    @Transactional
    public void closeForDeath(String policyNumber, UUID claimId, LocalDate dateOfDeath, String approvedBy) {
        Account account = accounts.lockForPosting(policyNumber).orElse(null);
        if (account == null || account.status() != AccountStatus.OPEN) {
            return;
        }
        List<LedgerEntry> all = entries.findByPolicyNumberOrderBySeq(policyNumber);
        Set<UUID> kept = keptAtDeath(all, dateOfDeath).stream().map(LedgerEntry::getEntryId).collect(Collectors.toSet());
        Set<UUID> alreadyReversed = all.stream().map(LedgerEntry::getReversesEntryId).filter(java.util.Objects::nonNull)
            .collect(Collectors.toSet());
        List<LedgerService.Line> lines = new java.util.ArrayList<>();
        for (LedgerEntry e : all.reversed()) {
            if (!kept.contains(e.getEntryId()) && e.type() != EntryType.REVERSAL && !alreadyReversed.contains(e.getEntryId())) {
                lines.add(new LedgerService.Line(EntryType.REVERSAL, e.getAmount().negate(), dateOfDeath,
                    "Dated after the death on " + dateOfDeath, e.getEntryId()));
            }
        }
        BigDecimal reversedTotal = lines.stream().map(LedgerService.Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal interest = valuer.interestBetween(account, interestFrom(account, dateOfDeath), dateOfDeath);
        BigDecimal value = account.getBalance().add(reversedTotal).add(interest);
        lines.add(LedgerService.Line.of(EntryType.INTEREST, interest, dateOfDeath, "Interest to the date of death"));
        lines.add(LedgerService.Line.of(EntryType.DEATH_CLAIM, value.negate(), dateOfDeath, "Death claim " + claimId));
        ledger.post(policyNumber, new LedgerService.Source("claim", "claim:" + claimId), lines, "system", approvedBy);
        account.close("DEATH", dateOfDeath);
        deposits.endRunning(account, DepositPeriodStatus.TERMINATED, interest, dateOfDeath);
        accounts.save(account);
    }

    // ---- Month-end: interest, the policy fee, exhaustion (task 4) --------------------------------

    /** Policy states that are on cover, and so owe the month's fee. No cover, no fee. */
    private static final Set<PolicyStatus> ON_COVER =
        EnumSet.of(PolicyStatus.ACTIVE, PolicyStatus.REINSTATED, PolicyStatus.PAID_UP, PolicyStatus.SUSPENDED);

    /**
     * Every month that has COMPLETED since the account's last month-end, oldest first, each its own
     * posting -- so a drain that was down for a quarter catches up exactly, and a drain that runs
     * twice posts nothing the second time (the source ref names the policy and the month).
     */
    @Transactional
    public void postMonthEnds(String policyNumber, LocalDate today) {
        Account account = accounts.lockForPosting(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        LocalDate lastCompleted = today.withDayOfMonth(1).minusDays(1);
        LocalDate previous = account.getLastMonthEnd() != null ? account.getLastMonthEnd()
            : account.getOpenedOn().withDayOfMonth(1).minusDays(1);
        for (LocalDate monthEnd = endOfMonthAfter(previous); !monthEnd.isAfter(lastCompleted);
             monthEnd = endOfMonthAfter(monthEnd)) {
            if (account.status() != AccountStatus.OPEN) {
                return;
            }
            postMonthEnd(account, previous.plusDays(1), monthEnd);
            previous = monthEnd;
        }
    }

    /**
     * Month-end on the charges the policy was issued on (product V32): its monthly charges on a month of cover, and its
     * yearly ones in the month a policy anniversary fell -- each a percentage of the balance with the month's interest, or
     * flat. An account they empty is exhausted, as with the version's own fee.
     */
    private void postChosenMonthEnd(Account account, List<tz.co.nlolo.lifeplatform.product.api.AccountChargeView> chosen,
                                    BigDecimal interest, LocalDate from, LocalDate monthEnd, boolean onCover) {
        String policyNumber = account.getPolicyNumber();
        BigDecimal balance = account.getBalance().add(interest);
        Set<String> when = new java.util.HashSet<>();
        if (onCover) {
            when.add("MONTHLY");
            if (anniversaryBetween(account.getOpenedOn(), from, monthEnd)) {
                when.add("YEARLY");
            }
        }
        BigDecimal room = room(account, balance);
        List<LedgerService.Line> lines = new java.util.ArrayList<>();
        lines.add(LedgerService.Line.of(EntryType.INTEREST, interest, monthEnd, "Interest " + YearMonth.from(monthEnd)));
        List<LedgerService.Line> charges = chosenCharges.lines(chosen, when, balance, room, monthEnd);
        lines.addAll(charges);
        boolean exhausted = !charges.isEmpty() && ChosenCharges.total(charges).compareTo(balance) == 0;
        ledger.post(policyNumber,
            new LedgerService.Source("month-end", "month-end:" + policyNumber + ":" + YearMonth.from(monthEnd)),
            lines, "system", null);
        account.monthEndPostedThrough(monthEnd);
        if (exhausted) {
            account.close("EXHAUSTED", monthEnd);
            policyApi.lapseExhaustedAccount(policyNumber, monthEnd);
        }
        accounts.save(account);
    }

    /** Did a policy anniversary -- the opening date one, two, ... years on -- fall in {@code [from, to]}? */
    static boolean anniversaryBetween(LocalDate openedOn, LocalDate from, LocalDate to) {
        for (int years = 1; !openedOn.plusYears(years).isAfter(to); years++) {
            if (!openedOn.plusYears(years).isBefore(from)) {
                return true;
            }
        }
        return false;
    }

    private static LocalDate endOfMonthAfter(LocalDate monthEnd) {
        LocalDate next = monthEnd.plusDays(1);
        return next.withDayOfMonth(next.lengthOfMonth());
    }

    /**
     * One month. {@code account} is the managed entity {@code lockForPosting} returned;
     * {@code LedgerService.post} locks the same row in the same transaction and gets the same
     * instance, so the head it advances is the one this method reads next.
     */
    private void postMonthEnd(Account account, LocalDate from, LocalDate monthEnd) {
        if (deposits.isDepositVersion(account.getProductVersionId())) {
            // A deposit earns for its term, posted once at the end (D4): no monthly interest, no fee.
            account.monthEndPostedThrough(monthEnd);
            accounts.save(account);
            return;
        }
        Optional<TermAccount> term = termAccountOf(account);
        if (term.isPresent() && (term.get().status() != TermAccountStatus.RUNNING
                || monthEnd.isAfter(term.get().getMaturityDate()))) {
            // A term account's last month is its maturity run's: interest to the maturity day, once. After that the
            // money only waits for a payee -- no interest, no fee -- as a matured deposit's does.
            account.monthEndPostedThrough(monthEnd);
            accounts.save(account);
            return;
        }
        String policyNumber = account.getPolicyNumber();
        if (account.getLastSeq() == 0) {
            // Never paid into: nothing to credit, nothing to charge, and nothing to lapse. A policy
            // whose first premium never arrives is not-taken-up's business, not exhaustion's.
            account.monthEndPostedThrough(monthEnd);
            accounts.save(account);
            return;
        }
        BigDecimal interest = valuer.interestBetween(account, from, monthEnd);
        PolicyStatus status = policyApi.getPolicy(policyNumber).status();
        // A part first month is free: the fee is for a month of cover the account had all of.
        boolean wholeMonth = !account.getOpenedOn().isAfter(monthEnd.withDayOfMonth(1));
        var catalogue = chosenCharges.of(policyNumber, account.getProductVersionId());
        if (catalogue.catalogue()) {
            postChosenMonthEnd(account, catalogue.in(PolicyYears.of(account.getOpenedOn(), monthEnd)), interest, from,
                monthEnd, wholeMonth && ON_COVER.contains(status));
            return;
        }
        BigDecimal fee = wholeMonth && ON_COVER.contains(status)
            ? productApi.resolveAccumulationPlan(account.getProductVersionId())
                .chargesFor(PolicyYears.of(account.getOpenedOn(), monthEnd)).monthlyPolicyFee()
            : BigDecimal.ZERO;
        BigDecimal available = account.getBalance().add(interest);
        BigDecimal taken = fee.min(available);
        boolean exhausted = fee.signum() > 0 && taken.compareTo(available) == 0;

        ledger.post(policyNumber,
            // The policy number is in the ref because ux_posting_source is unique per TENANT: without
            // it the second policy's month would be refused as a duplicate of the first's.
            new LedgerService.Source("month-end", "month-end:" + policyNumber + ":" + YearMonth.from(monthEnd)),
            List.of(
                LedgerService.Line.of(EntryType.INTEREST, interest, monthEnd, "Interest " + YearMonth.from(monthEnd)),
                LedgerService.Line.of(EntryType.POLICY_FEE, taken.negate(), monthEnd,
                    exhausted && taken.compareTo(fee) < 0
                        ? "Policy fee " + YearMonth.from(monthEnd) + " (" + taken + " of " + fee + " -- the account is exhausted)"
                        : "Policy fee " + YearMonth.from(monthEnd))),
            "system", null);
        account.monthEndPostedThrough(monthEnd);
        if (exhausted) {
            account.close("EXHAUSTED", monthEnd);
            // False means the policy was already off cover by another route; the account closes
            // either way, because it holds nothing.
            policyApi.lapseExhaustedAccount(policyNumber, monthEnd);
        }
        accounts.save(account);
    }

    /** {@code policy.PolicyReinstated}: an EXHAUSTED or NEVER_FUNDED account comes back, at the zero it closed on. */
    @Transactional
    public void reopenOnReinstatement(String policyNumber) {
        accounts.findById(policyNumber)
            .filter(a -> a.status() == AccountStatus.CLOSED
                && ("EXHAUSTED".equals(a.getClosedReason()) || NEVER_FUNDED.equals(a.getClosedReason())))
            .ifPresent(a -> { a.reopen(); accounts.save(a); });
    }

    // ---- Declared rates, two people (task 4) ------------------------------------------------------

    @Override
    @Transactional
    public RateDeclarationView proposeRate(UUID productId, BigDecimal ratePercent, LocalDate effectiveFrom, String proposedBy) {
        if (ratePercent.signum() < 0 || ratePercent.compareTo(HUNDRED) > 0) {
            throw new AccumulationStateException("A declared rate must be between 0% and 100%");
        }
        refuseIfReachingBack(productId, effectiveFrom);
        return toView(rates.save(new RateDeclaration(TenantContext.get(), productId, ratePercent, effectiveFrom, proposedBy)));
    }

    @Override
    @Transactional
    public RateDeclarationView approveRate(UUID declarationId, String approvedBy) {
        RateDeclaration declaration = rates.findById(declarationId)
            .orElseThrow(() -> new AccumulationStateException("No rate declaration " + declarationId));
        // Again at approval: the month-end run may have passed the date since it was proposed.
        refuseIfReachingBack(declaration.getProductId(), declaration.getEffectiveFrom());
        if (ownWork.mayActAlone("products.declare-approve-own")) declaration.allowActingAlone();
        declaration.approve(approvedBy);
        if (declaration.isActedAlone()) {
            ownWork.record("Credited interest rate approved by its proposer", declarationId.toString(), null,
                approvedBy);
        }
        try {
            // saveAndFlush so ux_rate_declaration_effective fires HERE, inside the catch -- a plain
            // save would flush at commit, outside it, and the caller would meet a 500.
            return toView(rates.saveAndFlush(declaration));
        } catch (DataIntegrityViolationException e) {
            throw new AccumulationStateException("A rate is already approved for this product from "
                + declaration.getEffectiveFrom() + ". Withdrawing an approved rate is not possible; declare a new one "
                + "from a later date.");
        }
    }

    @Override
    @Transactional
    public RateDeclarationView withdrawRate(UUID declarationId, String withdrawnBy) {
        RateDeclaration declaration = rates.findById(declarationId)
            .orElseThrow(() -> new AccumulationStateException("No rate declaration " + declarationId));
        declaration.withdraw();
        return toView(rates.save(declaration));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RateDeclarationView> listRates(UUID productId) {
        return rates.findByProductIdOrderByEffectiveFromDescProposedAtDesc(productId).stream().map(this::toView).toList();
    }

    /**
     * A savings product, priced before any policy exists. See {@link SavingsQuoteView} for why.
     *
     * <p>Reads the version's OWN grid and the product's OWN declarations through the same functions the running
     * policy uses -- {@code DepositPlan.rateFor}, {@code DepositInterest.full}, {@code RateSchedule} -- so the quote
     * cannot drift from what the deposit will actually earn. A term or an amount the grid does not price is not an
     * error: it comes back as a {@code refusal} beside the terms that ARE offered, because the useful answer to
     * "9 months" is "this deposit runs 3, 6 or 12".
     */
    @Override
    @Transactional(readOnly = true)
    public SavingsQuoteView quoteProductSavings(UUID productId, UUID productVersionId, BigDecimal amount,
                                                Integer termMonths, LocalDate asOf) {
        return quoteProductSavings(productId, productVersionId, amount, termMonths, asOf, null, null, null);
    }

    @Override
    @Transactional(readOnly = true)
    public SavingsQuoteView quoteProductSavings(UUID productId, UUID productVersionId, BigDecimal amount,
                                                Integer termMonths, LocalDate asOf, BigDecimal ratePercent,
                                                String frequency, BigDecimal targetAmount) {
        LocalDate on = asOf != null ? asOf : LocalDate.now();
        // The version must belong to the product named. It matters on the ACCOUNT branch, where the rate is read
        // from the PRODUCT's declarations while the guarantee comes from the VERSION: a mismatched pair would quote
        // one product's declared rate over another's floor. Caught here rather than trusted, because the two ids
        // arrive from a URL and nothing else checks that they go together.
        UUID ownerProductId = productApi.getSnapshotByVersionId(productVersionId).productId();
        if (!ownerProductId.equals(productId)) {
            throw new AccumulationStateException("Product version " + productVersionId + " belongs to product "
                + ownerProductId + ", not " + productId);
        }
        tz.co.nlolo.lifeplatform.product.api.DepositPlan deposit = productApi.resolveDepositPlan(productVersionId);

        if (deposit.isDeposit()) {
            List<Integer> terms = deposit.terms();
            BigDecimal smallest = deposit.bandStarts().isEmpty() ? null : deposit.bandStarts().get(0);
            if (termMonths == null || !terms.contains(termMonths)) {
                return new SavingsQuoteView(SavingsQuoteView.Kind.DEPOSIT, amount, null, terms, termMonths,
                    null, null, null, null, smallest,
                    termMonths == null ? "Choose a term to price the deposit."
                        : "This deposit is not offered over " + termMonths + " months.");
            }
            Optional<BigDecimal> rate = amount == null ? Optional.empty() : deposit.rateFor(amount, termMonths);
            if (rate.isEmpty()) {
                return new SavingsQuoteView(SavingsQuoteView.Kind.DEPOSIT, amount, null, terms, termMonths,
                    null, null, on.plusMonths(termMonths), null, smallest,
                    amount == null ? "Enter the deposit to price it."
                        : "A deposit of " + amount.stripTrailingZeros().toPlainString() + " is below the smallest this"
                            + " product takes (" + (smallest == null ? "?" : smallest.stripTrailingZeros().toPlainString()) + ").");
            }
            // The rate is FOR THE TERM, not a year (spec D2), so the term's interest is the whole of it -- the same
            // DepositInterest the period earns by day, asked for the full term.
            BigDecimal interest = DepositInterest.full(amount, rate.get());
            return new SavingsQuoteView(SavingsQuoteView.Kind.DEPOSIT, amount, rate.get(), terms, termMonths,
                interest, amount.add(interest).setScale(2, RoundingMode.HALF_EVEN), on.plusMonths(termMonths),
                null, smallest, null);
        }

        tz.co.nlolo.lifeplatform.product.api.AccumulationPlan plan = productApi.resolveAccumulationPlan(productVersionId);
        if (!plan.isAccount()) {
            throw new AccumulationStateException("This product does not keep an account, so it has no savings rate to"
                + " quote. A premium-rated product is priced from its rate table instead.");
        }
        if (plan.isTermAccount()) {
            return quoteTermAccount(plan, amount, termMonths, on, ratePercent, frequency, targetAmount);
        }
        // The same max(declared, guaranteed) the valuer credits interest on, read on the commencement date.
        BigDecimal rate = new RateSchedule(
            rates.findByProductIdAndStatusOrderByEffectiveFrom(productId, RateDeclarationStatus.APPROVED.name()),
            plan.guaranteedRatePercent()).apply(on);
        return new SavingsQuoteView(SavingsQuoteView.Kind.ACCOUNT, amount, rate, List.of(), null, null, null, null,
            plan.minimumBalance(), null, null);
    }

    /**
     * A term account (2026-10-21), projected to maturity at the rate the case would name -- see
     * {@link TermAccountProjection}. Given a target instead of a contribution, the contribution is solved for it. What
     * the quote cannot be asked yet (a rate outside the band, no term, no frequency) comes back as a refusal beside the
     * band, as a deposit's term does: the useful answer to "9%" is "this product offers 3% to 7%".
     */
    private SavingsQuoteView quoteTermAccount(tz.co.nlolo.lifeplatform.product.api.AccumulationPlan plan, BigDecimal amount,
                                              Integer termMonths, LocalDate on, BigDecimal ratePercent, String frequency,
                                              BigDecimal targetAmount) {
        BigDecimal min = plan.minRatePercent();
        BigDecimal max = plan.maxRatePercent();
        String band = "between " + min.stripTrailingZeros().toPlainString() + "% and "
            + max.stripTrailingZeros().toPlainString() + "%";
        String freq = frequency == null || frequency.isBlank() ? null : frequency;
        String refusal = ratePercent == null ? "Name the rate the customer is offered: this product offers a rate " + band + "."
            : !plan.offers(ratePercent) ? "This product offers a rate " + band + ", not "
                + ratePercent.stripTrailingZeros().toPlainString() + "%."
            : termMonths == null ? "Choose the term: the account pays out when it ends."
            : freq == null ? "Choose how often the contribution is paid."
            : (amount == null || amount.signum() <= 0) && (targetAmount == null || targetAmount.signum() <= 0)
                ? "Enter the contribution, or the amount the customer wants at maturity."
            : null;
        if (refusal != null) {
            return new SavingsQuoteView(SavingsQuoteView.Kind.TERM_ACCOUNT, amount, ratePercent, List.of(), termMonths,
                null, null, termMonths == null ? null : on.plusMonths(termMonths), plan.minimumBalance(), null, refusal,
                new SavingsQuoteView.TermAccountQuote(freq, 0, null, null, targetAmount, min, max, List.of()));
        }
        boolean solving = amount == null || amount.signum() <= 0;
        TermAccountProjection.Projection p = solving
            ? TermAccountProjection.solve(targetAmount, freq, termMonths, ratePercent, on, plan, chosenCharges.ofVersion(plan))
            : TermAccountProjection.project(amount, freq, termMonths, ratePercent, on, plan, chosenCharges.ofVersion(plan));
        return new SavingsQuoteView(SavingsQuoteView.Kind.TERM_ACCOUNT, p.contribution(), ratePercent, List.of(), termMonths,
            p.interest(), p.maturityValue(), p.maturityDate(), plan.minimumBalance(), null, null,
            new SavingsQuoteView.TermAccountQuote(freq, p.contributions(), p.paidIn(), p.charges(),
                solving ? targetAmount : null, min, max,
                p.schedule().stream().map(s -> new SavingsQuoteView.SchedulePoint(s.month(), s.date(), s.paidIn(),
                    s.charges(), s.interest(), s.value())).toList()));
    }

    /** A rate may not rewrite interest a customer has already been credited. */
    private void refuseIfReachingBack(UUID productId, LocalDate effectiveFrom) {
        LocalDate postedThrough = accounts.latestMonthEndForProduct(productId);
        if (postedThrough != null && !effectiveFrom.isAfter(postedThrough)) {
            throw new AccumulationStateException("Interest on this product is already credited up to "
                + postedThrough + ". A rate effective from " + effectiveFrom + " would rewrite it; declare it from "
                + postedThrough.plusDays(1) + " or later.");
        }
    }

    private RateDeclarationView toView(RateDeclaration r) {
        return new RateDeclarationView(r.getDeclarationId(), r.getProductId(), r.getRatePercent(), r.getEffectiveFrom(),
            r.status(), r.getProposedBy(), r.getProposedAt(), r.getApprovedBy(), r.getApprovedAt());
    }

    /**
     * {@code policy.PolicyIssued}: open an account if, and only if, the version is ACCOUNT-basis.
     * Idempotent on the account's presence -- an event may be redelivered.
     */
    @Transactional
    public void openIfAccountVersion(String policyNumber, UUID productVersionId, LocalDate issueDate) {
        tz.co.nlolo.lifeplatform.product.api.AccumulationPlan plan = productApi.resolveAccumulationPlan(productVersionId);
        if (accounts.existsById(policyNumber) || !plan.isAccount()) {
            return;
        }
        PolicyView policy = policyApi.getPolicy(policyNumber);
        // Cover's start, not the issue date: a policy year -- and so the charge row -- counts from
        // when cover began, the arrangement benefitpayout's schedule already uses.
        LocalDate opened = policy.commencementDate() != null ? policy.commencementDate() : issueDate;
        accounts.save(new Account(TenantContext.get(), policyNumber, policy.productId(), productVersionId,
            policy.policyholderPartyId(), policy.premiumCurrency(), opened));
        if (plan.isTermAccount()) {
            // The rate is locked HERE, in the same transaction the account opens in: the case's, which issuance held to
            // the band. Whatever the product declares or republishes afterwards, this row is what the account earns.
            BigDecimal rate = policyApi.termAccountRate(policyNumber).orElseThrow(() -> new AccumulationStateException(
                "Term account " + policyNumber + " was issued with no rate on its case; the account is NOT opened"));
            if (policy.maturityDate() == null) {
                throw new AccumulationStateException("Term account " + policyNumber
                    + " was issued with no maturity date; the account is NOT opened");
            }
            accounts.flush(); // V5's foreign key: the account row first
            termAccounts.save(new TermAccount(TenantContext.get(), policyNumber, rate, policy.maturityDate()));
        }
    }

    @Override
    @Transactional
    public AccountView closeNeverFunded(String policyNumber, String closedBy) {
        Account account = accounts.lockForPosting(policyNumber)
            .orElseThrow(() -> new AccumulationStateException("Policy " + policyNumber + " has no savings account"));
        account.requireOpen();
        // Never paid into: not one ledger entry. A balance of zero alone is not enough -- an account paid in and
        // withdrawn from has a history, and closing it is a surrender, not this.
        if (account.getLastSeq() != 0 || account.getBalance().signum() != 0) {
            throw new AccumulationStateException("This account has had money in it; it closes by surrender, not as never"
                + " paid into");
        }
        if (topUps.findByPolicyNumberOrderByRequestedAtDesc(policyNumber).stream()
                .anyMatch(t -> "REQUESTED".equals(t.getStatus()))) {
            throw new AccumulationStateException("A savings deposit is on its way into this account; it cannot be closed as"
                + " never paid into until that is settled");
        }
        String status = policyApi.getPolicy(policyNumber).status().name();
        if ("PROPOSED".equals(status)) {
            throw new AccumulationStateException("This plan is still an offer; one never paid for ends as not taken up");
        }
        if (!IN_FORCE.contains(status)) {
            throw new AccumulationStateException("Only a plan in force can be closed this way; this one is "
                + status.toLowerCase().replace('_', ' '));
        }
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"));
        account.close(NEVER_FUNDED, today);
        accounts.save(account);
        // Read above without a lock: if the policy moved meanwhile, nothing closes (the transaction rolls back).
        if (!policyApi.lapseExhaustedAccount(policyNumber, today, NEVER_FUNDED)) {
            throw new AccumulationStateException("The policy is no longer in force; nothing was closed");
        }
        log.info("Closed never-funded account {} and lapsed its policy (by {})", policyNumber, closedBy);
        return Views.of(account);
    }

    /** The reason an account closed, and its policy lapsed, when nothing was ever paid into it. */
    static final String NEVER_FUNDED = "NEVER_FUNDED";

    /** A policy in force: what may be closed as never paid into, and what may have its savings brought across. */
    private static final Set<String> IN_FORCE = Set.of("ACTIVE", "REINSTATED", "PAID_UP", "SUSPENDED");

    /** The one posting a migrated balance is, per account: its source reference makes it post at most once. */
    static LedgerService.Source migrationSource(String policyNumber) {
        return new LedgerService.Source("migration", "migration:" + policyNumber);
    }

    @Override
    @Transactional
    public AccountView bringBalanceAcross(String policyNumber, BigDecimal amount, String oldReference,
                                          LocalDate depositStart, BigDecimal depositRatePercent, String broughtBy) {
        if (amount == null || amount.signum() <= 0) {
            throw new AccumulationStateException("The balance brought across must be more than zero");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new AccumulationStateException("The balance brought across has at most two decimal places");
        }
        if (oldReference == null || oldReference.isBlank()) {
            throw new AccumulationStateException("Name the old system's record the balance comes from, such as the old"
                + " policy number");
        }
        Account account = accounts.lockForPosting(policyNumber)
            .orElseThrow(() -> new AccountNotFoundException(policyNumber));
        account.requireOpen();
        PolicyView policy = policyApi.getPolicy(policyNumber);
        if (!"MIGRATION".equals(policy.issuanceBasis())) {
            throw new AccumulationStateException("Only a policy brought in from the old system has savings to bring"
                + " across; this one was not issued as a migration");
        }
        String status = policy.status().name();
        if (!IN_FORCE.contains(status)) {
            throw new AccumulationStateException("Only a policy in force can have its savings brought across; this one is "
                + status.toLowerCase().replace('_', ' '));
        }
        LedgerService.Source source = migrationSource(policyNumber);
        if (postings.existsByTenantIdAndSourceTypeAndSourceRef(TenantContext.get(), source.type(), source.ref())) {
            throw new AccumulationStateException("This account's savings have already been brought across; it is done"
                + " once. A wrong figure is corrected by an adjustment");
        }
        refuseIfMaturedTermAccount(account);
        BigDecimal money = amount.setScale(2, RoundingMode.UNNECESSARY);
        LocalDate today = LocalDate.now(BillingEventListener.CIVIL_ZONE);
        String reason = "Brought across from the old system, " + oldReference.trim();
        if (deposits.isDepositVersion(account.getProductVersionId())) {
            deposits.bringAcross(account, money, depositStart, depositRatePercent, today, reason, broughtBy);
        } else {
            if (depositStart != null || depositRatePercent != null) {
                throw new AccumulationStateException("A start day and a rate are a fixed deposit's; this account takes"
                    + " the balance alone");
            }
            // No charges: the old system took its own, and this money is not a new deposit (the user's answer).
            ledger.post(policyNumber, source,
                List.of(LedgerService.Line.of(EntryType.OPENING_BALANCE, money, today, reason)), broughtBy, null);
        }
        events.publishEvent(DomainEventEnvelope.of("accumulation.BalanceBroughtAcross", TenantContext.get(), Map.of(
            "policyNumber", policyNumber,
            "amount", Map.of("amount", money.toPlainString(), "currencyCode", account.getCurrency()),
            "broughtBy", broughtBy)));
        log.info("Brought {} across from the old system onto account {} (by {})", money, policyNumber, broughtBy);
        return Views.of(accounts.findById(policyNumber).orElseThrow());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AccountView> findAccount(String policyNumber) {
        return accounts.findById(policyNumber).map(Views::of);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAccount(String policyNumber) {
        return accounts.existsById(policyNumber);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LedgerEntryView> entries(String policyNumber) {
        var list = entries.findByPolicyNumberOrderBySeq(policyNumber);
        Map<UUID, Posting> byId = postings.findAllById(list.stream().map(e -> e.getPostingId()).distinct().toList())
            .stream().collect(Collectors.toMap(Posting::getPostingId, Function.identity()));
        return list.stream().map(e -> Views.of(e, byId.get(e.getPostingId()))).toList();
    }

    Account loadOpen(String policyNumber) {
        Account account = accounts.findById(policyNumber).orElseThrow(() -> new AccountNotFoundException(policyNumber));
        account.requireOpen();
        return account;
    }

    /**
     * {@code billing.PremiumCollected}: the gross premium in, then the year's allocation charge out,
     * as ONE posting keyed on the invoice -- so a redelivery, however many, posts nothing more.
     *
     * <p>The policy year is the year the money ARRIVED in, not the year the invoice was due: a
     * premium paid late in year 2 for a year-1 instalment is charged at year 2's rate. That is what
     * the customer is told on the charge schedule ("charges taken from each payment, by policy
     * year"), and it needs no knowledge of which period an invoice covered.
     */
    @Transactional
    public void creditContribution(String policyNumber, UUID invoiceId, BigDecimal amount, LocalDate collectedOn) {
        creditContribution(policyNumber, invoiceId, amount, collectedOn, null);
    }

    /** {@code payerRef}: the number the money came from, when billing knows it -- a deposit's default payee. */
    @Transactional
    public void creditContribution(String policyNumber, UUID invoiceId, BigDecimal amount, LocalDate collectedOn,
                                   String payerRef) {
        creditContribution(policyNumber, invoiceId, amount, collectedOn, payerRef, null);
    }

    /** {@code receiptMethod}: how it was paid (2026-11-11), so the GL books it to the account it reached. */
    @Transactional
    public void creditContribution(String policyNumber, UUID invoiceId, BigDecimal amount, LocalDate collectedOn,
                                   String payerRef, String receiptMethod) {
        Optional<Account> found = accounts.findById(policyNumber);
        if (found.isEmpty()) {
            return; // a scale policy -- not ours
        }
        Account account = found.get();
        if (account.status() != AccountStatus.OPEN) {
            // Never credited to a closed account -- and not thrown either: throwing inside a
            // listener only adds a stack trace. The money is real and somebody must give it back.
            log.error("Premium for invoice {} on policy {} arrived after its account closed ({}); {} must be refunded "
                + "by hand", invoiceId, policyNumber, account.getClosedReason(), amount);
            return;
        }
        // A first premium can arrive BEFORE a future-dated commencement. It is dated to the day
        // cover starts: it cannot earn interest before the account exists, and PolicyYears refuses
        // a date before cover -- which inside this listener would drop the customer's money with
        // nothing but a log line.
        LocalDate effective = collectedOn.isBefore(account.getOpenedOn()) ? account.getOpenedOn() : collectedOn;
        if (deposits.isDepositVersion(account.getProductVersionId())) {
            deposits.credit(account, invoiceId, amount, effective, payerRef, receiptMethod);
            return;
        }
        if (payerRef != null) {
            // A term account's maturity goes back where its contributions came from, as a deposit's does.
            termAccountOf(account).filter(t -> t.getDefaultPayeeRef() == null).ifPresent(t -> {
                t.collectedFrom(payerRef);
                termAccounts.save(t);
            });
        }
        int policyYear = PolicyYears.of(account.getOpenedOn(), effective);
        var catalogue = chosenCharges.of(policyNumber, account.getProductVersionId());
        if (catalogue.catalogue()) {
            // Account charges (V32, V34): each deposit's and premium's, and the opening charge on the first.
            List<LedgerService.Line> lines = new java.util.ArrayList<>();
            lines.add(LedgerService.Line.of(EntryType.CONTRIBUTION, amount, effective, "Premium collected"));
            lines.addAll(chosenCharges.lines(catalogue.in(policyYear), premiumCharges(account), amount,
                room(account, account.getBalance().add(amount)), effective));
            ledger.post(policyNumber, LedgerService.Source.invoice(invoiceId, receiptMethod), lines, "system", null);
            return;
        }
        AccumulationChargeRow charges = productApi.resolveAccumulationPlan(account.getProductVersionId())
            .chargesFor(policyYear);
        BigDecimal charge = amount.multiply(charges.contributionAllocationPercent())
            .divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
        ledger.post(policyNumber, LedgerService.Source.invoice(invoiceId, receiptMethod), List.of(
            LedgerService.Line.of(EntryType.CONTRIBUTION, amount, effective, "Premium collected"),
            LedgerService.Line.of(EntryType.ALLOCATION_CHARGE, charge.negate(), effective,
                "Allocation charge " + charges.contributionAllocationPercent().stripTrailingZeros().toPlainString()
                    + "% (policy year " + policyYear + ")")),
            "system", null);
    }

    private final ChosenCharges chosenCharges;
    /** Approving one's own withdrawal, adjustment or rate, for a company with one finance person (2026-11-04). */
    private final tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork;
    private final TermAccountRepository termAccounts;

    /** The Account charges the policy is charged by in the policy year {@code on} falls in; none on its version's rows. */
    private List<tz.co.nlolo.lifeplatform.product.api.AccountChargeView> chargesIn(Account account, LocalDate on) {
        LocalDate day = on.isBefore(account.getOpenedOn()) ? account.getOpenedOn() : on;
        return chosenCharges.of(account.getPolicyNumber(), account.getProductVersionId())
            .in(PolicyYears.of(account.getOpenedOn(), day));
    }

    /**
     * The maturity charges, of the last policy year the account ran: a five-year term matures on its fifth anniversary,
     * the first day of year six, and a charge "years 1-5" is still the one it pays.
     */
    private List<tz.co.nlolo.lifeplatform.product.api.AccountChargeView> maturityCharges(Account account, LocalDate on) {
        return chargesIn(account, on.minusDays(1)).stream().filter(c -> "MATURITY".equals(c.when())).toList();
    }

    /** What a premium or top-up is charged: deposit and premium charges, and the opening one on the account's first. */
    private static Set<String> premiumCharges(Account account) {
        return account.getLastSeq() == 0 ? Set.of("DEPOSIT", "PREMIUM", "OPENING") : Set.of("DEPOSIT", "PREMIUM");
    }

    /**
     * How much chosen charges may take from {@code balanceAfter}: all of it, or only what is above the product's minimum
     * balance -- the organisation decides which (product V32's account_charge_setting; the user, 2026-10-09).
     */
    private BigDecimal room(Account account, BigDecimal balanceAfter) {
        if (chosenCharges.mayGoBelowMinimum()) {
            return balanceAfter;
        }
        BigDecimal minimum = productApi.resolveAccumulationPlan(account.getProductVersionId()).minimumBalance();
        return balanceAfter.subtract(minimum == null ? BigDecimal.ZERO : minimum);
    }
}
