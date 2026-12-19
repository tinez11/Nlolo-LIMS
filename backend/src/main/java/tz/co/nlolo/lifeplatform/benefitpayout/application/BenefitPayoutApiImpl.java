package tz.co.nlolo.lifeplatform.benefitpayout.application;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.benefitpayout.api.*;
import tz.co.nlolo.lifeplatform.benefitpayout.domain.*;
import tz.co.nlolo.lifeplatform.benefitpayout.infrastructure.*;
import tz.co.nlolo.lifeplatform.accumulation.api.AccumulationApi;
import tz.co.nlolo.lifeplatform.accumulation.api.DeathValuation;
import tz.co.nlolo.lifeplatform.bonus.api.BonusApi;
import tz.co.nlolo.lifeplatform.bonus.api.ExitType;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyStatus;
import tz.co.nlolo.lifeplatform.policy.api.PolicyView;
import tz.co.nlolo.lifeplatform.product.api.PayoutKind;
import tz.co.nlolo.lifeplatform.product.api.PayoutPlan;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The payout engine. Tasks 3 to 7 add the acting half; this is what makes a policy's schedule
 * exist and keeps it in step with the premiums billing reports.
 */
@Service
public class BenefitPayoutApiImpl implements BenefitPayoutApi {

    /** Passed as the "after" bound to cancel EVERY instalment. Not LocalDate.MIN -- Postgres
     *  cannot bind it, and the failure would surface deep inside a listener. */
    static final LocalDate BEGINNING = LocalDate.of(1900, 1, 1);

    /** Statuses in which a policy can still be owed a payout. PAID_UP keeps reduced cover and so
     *  keeps its benefits; SUSPENDED is owed them but holds until it resumes. */
    private static final Set<String> PAYABLE = Set.of("ACTIVE", "REINSTATED", "PAID_UP", "SUSPENDED");

    /** Written on the rows a lapse withdrew, and matched exactly when reinstatement brings them
     *  back -- so a row cancelled for any OTHER reason is never silently revived. */
    static final String LAPSE_REASON = "Policy lapsed";

    private final PayoutInstalmentRepository instalments;
    private final PayoutStreamRepository streams;
    private final PremiumTallyRepository tallies;
    private final PaymentRunRepository runs;
    private final FreeLookCancellationRepository cancellations;
    private final FreeLookDeductionRepository deductions;
    private final ProductApi productApi;
    private final PolicyApi policyApi;
    private final ApplicationEventPublisher eventPublisher;
    /** Product step 3: an account-value maturity is valued by the account, and so is its death ceiling. */
    private final AccumulationApi accumulationApi;
    /** Product step 4: a with-profits maturity and death ceiling add the bonus. */
    private final BonusApi bonusApi;
    /** Product step 5: tax withheld at approval, by finance-approved rules. */
    private final WithholdingRules withholding;
    /** Approving one's own payout or free-look refund, for a company with one finance person (2026-11-04). */
    private final tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork;

    public BenefitPayoutApiImpl(PayoutInstalmentRepository instalments, PayoutStreamRepository streams,
                                PremiumTallyRepository tallies, PaymentRunRepository runs,
                                FreeLookCancellationRepository cancellations, FreeLookDeductionRepository deductions,
                                ProductApi productApi, PolicyApi policyApi,
                                ApplicationEventPublisher eventPublisher, AccumulationApi accumulationApi,
                                BonusApi bonusApi, WithholdingRules withholding,
                                tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork) {
        this.ownWork = ownWork;
        this.withholding = withholding;
        this.accumulationApi = accumulationApi;
        this.bonusApi = bonusApi;
        this.cancellations = cancellations;
        this.deductions = deductions;
        this.instalments = instalments;
        this.streams = streams;
        this.tallies = tallies;
        this.runs = runs;
        this.productApi = productApi;
        this.policyApi = policyApi;
        this.eventPublisher = eventPublisher;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PayoutInstalmentView> listForPolicy(String policyNumber) {
        return instalments.findByPolicyNumberOrderByDueDateAscRowOrderAsc(policyNumber).stream().map(this::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PayoutInstalmentView getInstalment(UUID instalmentId) {
        return view(load(instalmentId));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasScheduledMaturity(String policyNumber) {
        // A fixed-term deposit matures through accumulation's own run, which pays or reinvests it --
        // so a hand-filed maturity claim must be refused for it too.
        return instalments.existsByPolicyNumberAndKindIn(policyNumber,
            List.of(PayoutKind.MATURITY.name(), PayoutKind.RETURN_OF_PREMIUM.name()))
            || accumulationApi.isDeposit(policyNumber);
    }

    @Override
    @Transactional(readOnly = true)
    public List<tz.co.nlolo.lifeplatform.benefitpayout.api.PlannedPayoutView> previewSchedule(
            UUID productVersionId, LocalDate start, LocalDate maturityDate, BigDecimal sumAssured) {
        PayoutPlan plan = productApi.resolvePayoutPlan(productVersionId);
        if (plan.rows().isEmpty()) {
            return List.of();
        }
        // Issuance refuses an end-of-term row with no maturity date; a preview leaves those rows out instead.
        PayoutPlan dated = maturityDate != null ? plan : new PayoutPlan(plan.terms(), plan.rows().stream()
            .filter(r -> r.kind() != PayoutKind.MATURITY && r.kind() != PayoutKind.RETURN_OF_PREMIUM).toList(),
            plan.authored());
        return ScheduleExpander.expand(dated, start, maturityDate, sumAssured).stream()
            .map(p -> new tz.co.nlolo.lifeplatform.benefitpayout.api.PlannedPayoutView(p.kind(), p.dueDate(), p.amount()))
            .toList();
    }

    /**
     * {@code policy.PolicyIssued}: open the premium tally and store every instalment the version's
     * plan implies.
     *
     * <p>Idempotent on the tally's presence, because an event may be redelivered and a doubled
     * schedule would pay a customer twice. The unique index on (policy, row, date) is the second
     * line of that defence.
     *
     * <p>{@code issueDate} is the day premiums run from, as {@code policy.PolicyIssued} states it ({@code premiumsFrom}):
     * the day cover starts, or the issue date for a policy whose cover was already running (2026-12-18). The tally
     * counts premium due dates from it, so it must be the same day billing cycles from.
     */
    @Transactional
    public void expandForIssuedPolicy(String policyNumber, UUID productVersionId, LocalDate issueDate,
                                      LocalDate premiumPayingUntil, String premiumFrequency) {
        UUID tenantId = TenantContext.get();
        if (tallies.existsById(policyNumber)) {
            return;
        }
        PolicyView policy = policyApi.getPolicy(policyNumber);
        tallies.save(new PremiumTally(tenantId, policyNumber, premiumFrequency, issueDate, premiumPayingUntil,
            policy.sumAssuredCurrency()));

        PayoutPlan plan = productApi.resolvePayoutPlan(productVersionId);
        if (plan.rows().isEmpty()) {
            return;
        }
        // A contract that promises money at the end of its term, on a policy that has no end, is a
        // contradiction this module cannot date -- and `due_date` is NOT NULL, so letting it
        // through produced a constraint violation inside an AFTER_COMMIT listener that swallowed
        // it. The policy then had NO schedule at all, survival rows included, because the whole
        // expansion rolled back; the only trace was "null value in column due_date" in a log.
        // Refused by name instead, so the log says which policy and what is wrong with it.
        if (plan.hasEndOfTermRow() && policy.maturityDate() == null) {
            throw new PayoutStateException("Policy " + policyNumber + " has no maturity date, so the "
                + "end-of-term payout its product promises cannot be dated. A product that pays at "
                + "the end of its term may only be issued with a policy term.");
        }

        // Risk commences, not the issue date: a policy issued today may carry risk from next month,
        // and a policy year is counted from when cover actually started.
        LocalDate start = policy.commencementDate() != null ? policy.commencementDate() : issueDate;

        Map<Integer, UUID> streamByRow = new HashMap<>();
        for (int order = 0; order < plan.rows().size(); order++) {
            if (plan.rows().get(order).kind() == PayoutKind.INCOME) {
                PayoutStream stream = streams.save(new PayoutStream(tenantId, policyNumber, order,
                    plan.terms().proofOfLifeIntervalMonths()));
                streamByRow.put(order, stream.getStreamId());
            }
        }
        // AN EDUCATION PLAN MATURES AT ITS FUND (education formula cover, Step 2): the target grown by inflation
        // protection, as the formula priced it and the policy keeps it -- read, never recomputed. Asked of the product
        // first: this runs on every issue, and only an education policy has terms to read. Its version has exactly one
        // MATURITY row at 100% (the publish rule), so the fund is that row's amount.
        //
        // IN INSTALMENTS (Step 4, user 2026-12-17): the fund is paid as the fixed instalments the formula priced -- the
        // first on the maturity date, then every 12/f months, N in all -- each an ordinary MATURITY row, so the ledger,
        // withholding, claims and the death rule treat it as the maturity it is. Dated from the maturity date each time
        // (k x months from one base, never stepped), as billing counts.
        java.util.Optional<tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView> education =
            productApi.resolveEducationBasis(productVersionId).education()
                ? policyApi.educationTerms(policyNumber) : java.util.Optional.empty();
        java.util.Optional<BigDecimal> educationFund =
            education.map(tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView::maturityFund);
        for (ScheduleExpander.Planned p : ScheduleExpander.expand(plan, start, policy.maturityDate(), policy.sumAssuredAmount())) {
            if (p.kind() == PayoutKind.MATURITY && education.filter(t -> "INSTALMENTS".equals(t.payout())).isPresent()) {
                tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView terms = education.get();
                int months = tz.co.nlolo.lifeplatform.product.api.PayoutFrequency.valueOf(terms.instalmentFrequency()).monthsApart();
                for (int k = 0; k < terms.instalmentCount(); k++) {
                    instalments.save(new PayoutInstalment(tenantId, policyNumber, p.kind(), p.rowOrder(), null,
                        p.dueDate().plusMonths((long) k * months), terms.instalmentAmount(), policy.sumAssuredCurrency()));
                }
                continue;
            }
            BigDecimal amount = p.kind() == PayoutKind.MATURITY ? educationFund.orElse(p.amount()) : p.amount();
            instalments.save(new PayoutInstalment(tenantId, policyNumber, p.kind(), p.rowOrder(),
                streamByRow.get(p.rowOrder()), p.dueDate(), amount, policy.sumAssuredCurrency()));
        }
    }

    /**
     * {@code billing.PremiumCollected}: add to the tally, and release anything the payment cured.
     *
     * <p>A policy with no tally is one issued before this module existed, or a group scheme --
     * neither has a schedule, so there is nothing to do and nothing to log.
     */
    @Transactional
    public void recordPremium(String policyNumber, BigDecimal amount, LocalDate paidToDate) {
        tallies.findById(policyNumber).ifPresent(tally -> {
            tally.record(amount, paidToDate);
            tallies.save(tally);
            for (PayoutInstalment held : instalments.findByPolicyNumberAndStatus(policyNumber, InstalmentStatus.ON_HOLD.name())) {
                if (tally.isPaidUpTo(held.getDueDate()) && streamAllowsRelease(held)) {
                    held.release();
                    instalments.save(held);
                }
            }
        });
    }

    /**
     * The drain's per-row work: SCHEDULED -> DUE, ON_HOLD or CANCELLED, and for an end-of-term
     * payout, maturing the policy.
     *
     * <p>Guarded on SCHEDULED, so a second drain instance racing the first does nothing. That plus
     * the aggregate's {@code @Version} is what makes running this in two places safe.
     */
    @Transactional
    public void fallDue(UUID instalmentId) {
        PayoutInstalment i = load(instalmentId);
        if (i.status() != InstalmentStatus.SCHEDULED) {
            return;
        }
        PolicyView policy = policyApi.getPolicy(i.getPolicyNumber());
        String policyStatus = policy.status().name();
        if ("PROPOSED".equals(policyStatus)) {
            // Not in force YET, which is not the same as over. An ADVANCE annuity's first instalment is
            // due the day its premium arrives, and this drain can reach it before the policy's own
            // activation on that premium commits -- cancelling here left the annuitant unpaid. It
            // stays SCHEDULED for the next drain; a policy never taken up turns NOT_TAKEN_UP, and
            // the drain cancels it then.
            return;
        }
        if (!PAYABLE.contains(policyStatus) && !isEducationInstalment(policy, i)) {
            // Lapsed, surrendered, cancelled: nothing is owed and nothing will be.
            i.cancel("Policy is " + policyStatus + " on the due date");
            instalments.save(i);
            return;
        }

        PremiumTally tally = tallies.findById(i.getPolicyNumber()).orElse(null);
        BigDecimal valued = null;
        if (i.kind() == PayoutKind.RETURN_OF_PREMIUM) {
            valued = premiumReturnAmount(policy, i, tally);
            if (valued.signum() == 0) {
                // Nothing was ever collected, so there is nothing to return. The policy still
                // matures: its term ran out either way.
                i.cancel("No premiums were collected, so there is nothing to return");
                instalments.save(i);
                matureIfEndOfTerm(i);
                return;
            }
        }

        boolean accountValue = i.kind() == PayoutKind.MATURITY && i.getOriginalAmount() == null;
        if (accountValue) {
            // An account-value maturity (product step 3): accumulation closes the account on the due
            // date and this instalment pays what the MATURITY entry moved -- one figure, not two.
            valued = accumulationApi.closeForMaturity(i.getPolicyNumber(), i.getInstalmentId(), i.getDueDate());
            if (valued.signum() == 0) {
                i.cancel("The account held nothing on the maturity date");
                instalments.save(i);
                matureIfEndOfTerm(i);
                return;
            }
        }

        if (i.kind() == PayoutKind.MATURITY && !accountValue && bonusApi.isParticipating(i.getPolicyNumber())) {
            // With-profits (product step 4): the maturity pays the row's figure PLUS the bonus --
            // attached, interim and terminal -- valued on the due date and recorded once against
            // this instalment, so a re-run pays the figure first recorded.
            valued = i.getCurrentAmount().add(
                bonusApi.settle(i.getPolicyNumber(), ExitType.MATURITY, i.getInstalmentId().toString(), i.getDueDate()).total());
        }

        // An account policy is never held for missed premiums: a missed contribution does not affect
        // it (the account pays its own fee), and its money has just left the account on this date.
        // A pension's lump sum likewise: the account it came from has already closed for vesting (D2).
        boolean upToDate = accountValue || i.kind() == PayoutKind.COMMUTATION || tally == null
            || tally.isPaidUpTo(i.getDueDate());
        i.fallDue(upToDate, valued);
        if (i.status() == InstalmentStatus.DUE && "SUSPENDED".equals(policyStatus)) {
            i.hold("Policy is suspended");
        } else if (i.status() == InstalmentStatus.DUE && !streamAllowsRelease(i)) {
            i.hold("Proof of life is overdue");
        }
        instalments.save(i);
        matureIfEndOfTerm(i);
    }

    /** The authored percentage applied to what billing actually collected (decision Q5). */
    private BigDecimal premiumReturnAmount(PolicyView policy, PayoutInstalment i, PremiumTally tally) {
        BigDecimal percent = productApi.resolvePayoutPlan(policy.productVersionId()).rows()
            .get(i.getRowOrder()).amountValue();
        BigDecimal collected = tally != null ? tally.getPremiumsCollected() : BigDecimal.ZERO;
        return PayoutArithmetic.percentOf(collected, percent);
    }

    /**
     * An education plan paid in instalments (Step 4) matures on its first instalment and pays the rest on the MATURED
     * policy: those rows are still owed. Asked of the product first, as every education read is.
     */
    private boolean isEducationInstalment(PolicyView policy, PayoutInstalment i) {
        return policy.status() == PolicyStatus.MATURED && i.kind() == PayoutKind.MATURITY
            && productApi.resolveEducationBasis(policy.productVersionId()).education()
            && policyApi.educationTerms(i.getPolicyNumber()).map(t -> "INSTALMENTS".equals(t.payout())).orElse(false);
    }

    /**
     * A maturity or premium return falling due ends the contract, whether or not the money has
     * gone out yet -- cover stops on the date, exactly as step 1's surrender stops it at approval.
     */
    private void matureIfEndOfTerm(PayoutInstalment i) {
        if (i.kind() == PayoutKind.MATURITY || i.kind() == PayoutKind.RETURN_OF_PREMIUM) {
            policyApi.markMatured(i.getPolicyNumber(), "system:benefitpayout");
        }
    }

    /**
     * Whether a review of this instalment must say how the life assured was confirmed alive. One rule,
     * read by review and by every view, so the console asks exactly when the server will insist.
     */
    private boolean proofOfLifeRequired(PayoutInstalment i) {
        if (!i.needsProofOfLife()) {
            return false;
        }
        return i.getStreamId() == null
            || !streams.findById(i.getStreamId()).map(PayoutStream::isProofOfLifeStopped).orElse(false);
    }

    private PayoutInstalmentView view(PayoutInstalment i) {
        return Views.of(i, proofOfLifeRequired(i));
    }

    /**
     * A payout here is paid by mobile money (no other route is offered for it), so its payee is a Tanzanian phone
     * number, stored the one way the rail reads it (2026-11-12, finance finding 36: a pension lump sum was reviewed
     * with payee "nothing" and paid). Everyday forms -- 0712 345 678, 255712345678 -- are accepted and converted.
     */
    static String mobileMoneyPayee(String written) {
        if (written == null || written.isBlank()) {
            throw new PayoutStateException("A payout needs the mobile money number it is paid to");
        }
        try {
            return tz.co.nlolo.lifeplatform.party.api.PhoneNumbers.normalise(written);
        } catch (IllegalArgumentException e) {
            throw new PayoutStateException(e.getMessage());
        }
    }

    @Override
    @Transactional
    public PayoutInstalmentView review(UUID instalmentId, String payeeRef, ProofOfLifeMethod method,
                                       UUID documentId, String reviewer) {
        PayoutInstalment i = load(instalmentId);
        // A redirected annuity's beneficiaries owe no proof of life: the life it proved is over.
        i.review(reviewer, mobileMoneyPayee(payeeRef), method, documentId, proofOfLifeRequired(i));
        return view(instalments.save(i));
    }

    @Override
    @Transactional
    public PayoutInstalmentView approve(UUID instalmentId, String approver) {
        PayoutInstalment i = load(instalmentId);
        if (ownWork.mayActAlone("payouts.approve-own")) i.allowActingAlone();
        i.approve(approver);
        if (i.isActedAlone()) {
            ownWork.record("Payout approved by its reviewer", instalmentId.toString(), i.getPolicyNumber(), approver);
        }
        // Tax withheld now, when the gross is final (product step 5) -- before the rail is asked to pay.
        withholding.apply(i);
        instalments.save(i);
        // The first approved instalment of an income stream starts its proof-of-life clock.
        if (i.getStreamId() != null) {
            streams.findById(i.getStreamId())
                .filter(s -> s.status() == StreamStatus.PENDING_ACTIVATION)
                .ifPresent(s -> {
                    s.activate(LocalDate.now());
                    streams.save(s);
                });
        }
        publishPayoutRequested(i);
        return view(i);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PayoutInstalmentView> search(Collection<InstalmentStatus> statuses, Pageable pageable) {
        Collection<InstalmentStatus> wanted = statuses == null || statuses.isEmpty()
            ? EnumSet.allOf(InstalmentStatus.class) : statuses;
        return instalments.findByStatusIn(wanted.stream().map(Enum::name).toList(), pageable).map(this::view);
    }

    /** The disbursement landed. Publishes {@code PayoutPaid}, which finaccounting books. */
    @Transactional
    public void markPaid(UUID instalmentId, UUID disbursementId) {
        markPaid(instalmentId, disbursementId, null);
    }

    /**
     * As above, with what the rail paid (2026-11-07, decision E7): a maturity less the policy's loans it repaid. Null is
     * the whole payable amount -- every payout with no loan to repay.
     */
    @Transactional
    public void markPaid(UUID instalmentId, UUID disbursementId, BigDecimal railPaid) {
        PayoutInstalment i = load(instalmentId);
        if (i.status() != InstalmentStatus.APPROVED) {
            return; // a redelivered completion, already closed out
        }
        i.markPaid(disbursementId);
        instalments.save(i);
        endRedirectedAnnuityIfPaidOut(i);
        // On the real APPROVED -> PAID transition only, so a redelivery cannot post the same
        // payout to the ledger twice.
        // paidAmount is what left the bank (the net, when tax was withheld). grossAmount and
        // withheldAmount are additive (product step 5): absent on a payout approved before withholding
        // existed, which finaccounting posts exactly as it always did.
        Map<String, Object> paid = new HashMap<>();
        paid.put("instalmentId", instalmentId.toString());
        paid.put("policyNumber", i.getPolicyNumber());
        paid.put("kind", i.kind().name());
        // What left the bank. The ledger's gross is this plus what was withheld, so a maturity's loan repayment, already
        // cleared from the payable (E-03-MATURITY), is not paid out of it a second time.
        BigDecimal paidOut = railPaid != null ? railPaid : i.payableAmount();
        paid.put("paidAmount", Map.of("amount", paidOut.toPlainString(), "currencyCode", i.getCurrency()));
        if (paidOut.compareTo(i.payableAmount()) < 0) {
            paid.put("loanRepaidAmount", Map.of("amount", i.payableAmount().subtract(paidOut).toPlainString(),
                "currencyCode", i.getCurrency()));
        }
        if (i.getGrossAmount() != null) {
            paid.put("grossAmount", Map.of("amount", i.getGrossAmount().toPlainString(), "currencyCode", i.getCurrency()));
            paid.put("withheldAmount", Map.of("amount", i.getWithheldAmount().toPlainString(), "currencyCode", i.getCurrency()));
        }
        // Paid to the beneficiary (Step 3/4): the notice goes to the number it was paid to, not the parent's (user, 5a).
        if (i.isPaysBeneficiary()) {
            paid.put("paysBeneficiary", true);
            if (i.getPayeeRef() != null) paid.put("payeeRef", i.getPayeeRef());
        }
        eventPublisher.publishEvent(DomainEventEnvelope.of("benefitpayout.PayoutPaid", TenantContext.get(), paid));
        countEducationInstalmentsLeft(i);
    }

    /**
     * After an education instalment is paid (Step 4): how many are still to pay, told to the policy, which keeps the
     * plan "in payment" for the reports until the last. Counted from the rows, so a redelivery tells the same number.
     */
    private void countEducationInstalmentsLeft(PayoutInstalment paidRow) {
        if (paidRow.kind() != PayoutKind.MATURITY) return;
        UUID versionId = policyApi.getPolicy(paidRow.getPolicyNumber()).productVersionId();
        if (!productApi.resolveEducationBasis(versionId).education()) return;
        long left = instalments.findByPolicyNumberAndDueDateGreaterThanEqual(paidRow.getPolicyNumber(), BEGINNING).stream()
            .filter(r -> r.kind() == PayoutKind.MATURITY)
            .filter(r -> r.status() != InstalmentStatus.PAID && r.status() != InstalmentStatus.CANCELLED)
            .count();
        policyApi.recordEducationPayoutsRemaining(paidRow.getPolicyNumber(), (int) left,
            LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")));
    }

    /**
     * policy.EducationParentDied (Step 4): the parent died during the instalment years. Every instalment not yet paid
     * goes to the beneficiary named on the policy.
     */
    @Transactional
    public void payBeneficiaryFromNowOn(String policyNumber) {
        for (PayoutInstalment i : instalments.findByPolicyNumberAndDueDateGreaterThanEqual(policyNumber, BEGINNING)) {
            if (i.kind() == PayoutKind.MATURITY && i.status() != InstalmentStatus.PAID
                    && i.status() != InstalmentStatus.CANCELLED && !i.isPaysBeneficiary()) {
                i.payBeneficiary();
                instalments.save(i);
            }
        }
    }

    /**
     * A guarantee paid to the beneficiaries is finished once its last instalment is paid and nothing
     * on the stream is still to go: the stream ends, so nothing rolls forward past it.
     */
    private void endRedirectedAnnuityIfPaidOut(PayoutInstalment paid) {
        if (paid.kind() != PayoutKind.ANNUITY || paid.getStreamId() == null) {
            return;
        }
        streams.findById(paid.getStreamId())
            .filter(s -> s.getRedirectUntil() != null && !s.getExpandedThrough().isBefore(s.getRedirectUntil()))
            .filter(s -> instalments.findByStreamIdOrderByDueDateAsc(s.getStreamId()).stream()
                .noneMatch(i -> OUTSTANDING.contains(i.status())))
            .ifPresent(s -> {
                s.end();
                streams.save(s);
                // The guarantee is paid out: the annuity owes nothing more.
                policyApi.endAnnuity(s.getPolicyNumber());
            });
    }

    private static final Set<InstalmentStatus> OUTSTANDING = EnumSet.of(InstalmentStatus.SCHEDULED, InstalmentStatus.DUE,
        InstalmentStatus.ON_HOLD, InstalmentStatus.REVIEWED, InstalmentStatus.APPROVED, InstalmentStatus.FAILED,
        InstalmentStatus.IN_DOUBT);

    /** The disbursement failed outright -- the money did not move, so it can be tried again. */
    @Transactional
    public void markFailed(UUID instalmentId) {
        PayoutInstalment i = load(instalmentId);
        if (i.status() == InstalmentStatus.APPROVED) {
            i.markFailed();
            instalments.save(i);
        }
    }

    @Override
    @Transactional
    public PayoutInstalmentView retry(UUID instalmentId) {
        PayoutInstalment i = load(instalmentId);
        i.retry();
        instalments.save(i);
        publishPayoutRequested(i);
        return view(i);
    }

    /** Ask payment to disburse. The key carries the attempt, so a retry is a NEW request rather
     *  than a duplicate payment dedupes away. */
    void publishPayoutRequested(PayoutInstalment i) {
        // IFRS 17 I3b: what falls due, for the ledger -- the gross, the tax withheld from it, and the share of it that
        // is an investment component (posting guide C-01, D-01, D-05, H-02). Computed here, never by finaccounting.
        BigDecimal gross = i.getGrossAmount() != null ? i.getGrossAmount() : i.payableAmount();
        BigDecimal withheld = i.getWithheldAmount() != null ? i.getWithheldAmount() : BigDecimal.ZERO;
        // A maturity repays the policy's loans first (2026-11-07, decision E7), out of what is payable after tax; the
        // rail is asked for the rest. Idempotent on the instalment, so a retried payout repays nothing twice.
        BigDecimal toRail = i.payableAmount().subtract(maturityLoanNetting(i)).max(BigDecimal.ZERO);
        eventPublisher.publishEvent(DomainEventEnvelope.of("benefitpayout.PayoutRequested", TenantContext.get(),
            Map.of("instalmentId", i.getInstalmentId().toString(),
                   "idempotencyKey", i.getInstalmentId() + ":" + i.getAttempts(),
                   "policyNumber", i.getPolicyNumber(),
                   "payeeRef", i.getPayeeRef(),
                   "purpose", purposeFor(i.kind()),
                   // The NET when tax was withheld (product step 5), less any loan repaid (E7): what leaves the bank.
                   "amount", Map.of("amount", toRail.toPlainString(),
                        "currencyCode", i.getCurrency()),
                   "kind", i.kind().name(),
                   "grossAmount", gross.toPlainString(),
                   "withheldAmount", withheld.toPlainString(),
                   "investmentComponent", investmentComponent(i, gross).toPlainString())));
        if (toRail.signum() == 0) {
            // The loans took it all (E7): announced above for its ledger, and paid now -- payment asks the rail for
            // nothing.
            markPaid(i.getInstalmentId(), null, BigDecimal.ZERO);
        }
    }

    /**
     * What a maturity repaid of the policy's loans. Only a maturity, and only a policy with a value, asks policyloan --
     * not "has a loan now", since a retried payout must be answered with what was already taken.
     */
    private BigDecimal maturityLoanNetting(PayoutInstalment i) {
        if (i.kind() != PayoutKind.MATURITY || loanNetting == null) return BigDecimal.ZERO;
        tz.co.nlolo.lifeplatform.policy.api.CashValueView value = policyApi.getCashValue(i.getPolicyNumber());
        if (value.cashValueAmount().signum() <= 0 && value.loanEncumbranceAmount().signum() <= 0) return BigDecimal.ZERO;
        return loanNetting.settleFromPayout(i.getPolicyNumber(), i.payableAmount(), i.getCurrency(),
            tz.co.nlolo.lifeplatform.policy.api.LoanNetting.Payout.MATURITY, i.getInstalmentId().toString(), "system")
            .total();
    }

    /**
     * Repays the policy's loans out of a maturity (2026-11-07, decision E7). Implemented by policyloan; optional, so a
     * slice of the application without that module still starts and nets nothing.
     */
    private tz.co.nlolo.lifeplatform.policy.api.LoanNetting loanNetting;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLoanNetting(tz.co.nlolo.lifeplatform.policy.api.LoanNetting loanNetting) {
        this.loanNetting = loanNetting;
    }

    /**
     * The share of a payout that is an investment component -- repaid in all circumstances, so neither revenue nor
     * expense (IFRS 17 para 85). A maturity, a return of premium and a pension's lump sum are all of it (C-01); a life
     * annuity none (H-02); a survival benefit or income instalment the share the actuary set on the version (D-01,
     * D-05; user decision 4), none where it is not set.
     */
    BigDecimal investmentComponent(PayoutInstalment i, BigDecimal gross) {
        return switch (i.kind()) {
            case MATURITY, RETURN_OF_PREMIUM, COMMUTATION -> gross;
            case ANNUITY -> BigDecimal.ZERO;
            case SURVIVAL, INCOME -> {
                BigDecimal percent = productApi.getSnapshotByVersionId(policyApi.getPolicy(i.getPolicyNumber())
                    .productVersionId()).survivalInvestmentComponentPercent();
                yield percent == null ? BigDecimal.ZERO
                    : gross.multiply(percent).divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_EVEN);
            }
        };
    }

    static String purposeFor(PayoutKind kind) {
        return switch (kind) {
            case MATURITY -> "MATURITY_PAYOUT";
            case SURVIVAL -> "SURVIVAL_BENEFIT_PAYOUT";
            case INCOME -> "INCOME_PAYOUT";
            case RETURN_OF_PREMIUM -> "PREMIUM_RETURN_PAYOUT";
            case ANNUITY -> "ANNUITY_PAYOUT";
            case COMMUTATION -> "COMMUTATION_PAYOUT";
        };
    }

    /**
     * Free-look is a right of an individual buyer (guide §21.3). A group or credit-life scheme is
     * cancelled under the terms the employer or lender negotiated, not under this window.
     */
    private static final Set<String> INDIVIDUAL_CATEGORIES =
        Set.of("TERM_LIFE", "ENDOWMENT", "WHOLE_LIFE", "EDUCATION_SAVINGS", "ANNUITY", "FUNERAL", "UNIT_LINKED");

    /** The statuses {@code ux_free_look_live} treats as in flight. */
    private static final Set<String> LIVE_CANCELLATION = Set.of("REQUESTED", "APPROVED");

    @Override
    @Transactional
    public FreeLookCancellationView requestFreeLook(String policyNumber, String payeeRef,
                                                    List<FreeLookDeductionInput> deductionInputs,
                                                    String requestedBy) {
        // A refund named to a number goes to a real one (finding 36); none named keeps what it did before.
        if (payeeRef != null && !payeeRef.isBlank()) payeeRef = mobileMoneyPayee(payeeRef);
        PolicyView policy = policyApi.getPolicy(policyNumber);
        if (!INDIVIDUAL_CATEGORIES.contains(policy.productCategory())) {
            throw new PayoutStateException("Free-look applies to individual policies; a "
                + policy.productCategory() + " scheme is cancelled under its contract");
        }
        // A group funeral scheme (2026-10-07) is category FUNERAL, so the category test above let it
        // through: one click cancelled an association's whole scheme from inception. Every scheme is
        // issued as GRP-, which is the test that holds whatever the category.
        if (policyNumber.startsWith("GRP-")) {
            throw new PayoutStateException("Free-look applies to individual policies; scheme " + policyNumber
                + " is cancelled under the terms its policyholder agreed");
        }
        if (policy.status() != PolicyStatus.ACTIVE) {
            throw new PayoutStateException("Policy " + policyNumber + " is " + policy.status()
                + "; only an ACTIVE policy can be cancelled in free-look");
        }
        // At most one live cancellation per policy. ux_free_look_live enforces it, but a unique
        // index raises DataIntegrityViolationException, which nothing maps -- so without this the
        // second click of a slow button is a 500 rather than an answer. The same pre-check
        // requestSurrender makes, for the same reason and in the same shape.
        cancellations.findFirstByPolicyNumberOrderByRequestedAtDesc(policyNumber)
            .filter(live -> LIVE_CANCELLATION.contains(live.getStatus()))
            .ifPresent(live -> {
                throw new PayoutStateException("A free-look cancellation is already "
                    + live.getStatus().toLowerCase() + " on policy " + policyNumber);
            });

        Integer days = productApi.resolvePayoutPlan(policy.productVersionId()).terms().freeLookDays();
        if (days == null) {
            throw new PayoutStateException("Policy " + policyNumber + "'s product version has no free-look period");
        }
        // Counted from ISSUE, not from commencement: the window runs from when the customer
        // received the contract and could read it.
        LocalDate lastDay = policy.issueDate().plusDays(days);
        if (LocalDate.now().isAfter(lastDay)) {
            throw new PayoutStateException("Policy " + policyNumber + "'s free-look period ended on " + lastDay);
        }

        // A unit-linked refund is the unwinding of the policy's own entries and units (product step 6, spec Q12),
        // not premiums less deductions: none are entered, and the amount is released once the units are sold.
        if ("UNIT_LINKED".equals(policy.productCategory())) {
            if (deductionInputs != null && !deductionInputs.isEmpty()) {
                throw new PayoutStateException("A unit-linked free-look refund is the actual unwinding of the policy's"
                    + " charges and units, not deductions");
            }
            BigDecimal collectedUl = tallies.findById(policyNumber).map(PremiumTally::getPremiumsCollected).orElse(BigDecimal.ZERO);
            return freeLookView(cancellations.save(FreeLookCancellation.requestUnitLinked(TenantContext.get(), policyNumber,
                collectedUl, policy.premiumCurrency(), payeeRef, requestedBy)));
        }
        List<FreeLookDeductionInput> items = new java.util.ArrayList<>(deductionInputs != null ? deductionInputs : List.of());
        for (FreeLookDeductionInput d : items) {
            if (d.description() == null || d.description().isBlank() || d.amount() == null || d.amount().signum() <= 0) {
                throw new PayoutStateException("Every deduction needs a description and an amount greater than zero");
            }
        }
        // An annuity's income already paid (product step 5, spec section 5.3) comes off the refund --
        // added by the server, not entered, so it can neither be forgotten nor typed wrong.
        BigDecimal annuityPaid = annuityPaidGross(policyNumber);
        if (annuityPaid.signum() > 0) {
            items.add(new FreeLookDeductionInput("Annuity income already paid", annuityPaid, null));
        }
        BigDecimal total = items.stream().map(FreeLookDeductionInput::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal collected = tallies.findById(policyNumber)
            .map(PremiumTally::getPremiumsCollected).orElse(BigDecimal.ZERO);

        UUID tenantId = TenantContext.get();
        FreeLookCancellation c = cancellations.save(FreeLookCancellation.request(tenantId, policyNumber, collected,
            total, policy.premiumCurrency(), payeeRef, requestedBy));
        for (FreeLookDeductionInput d : items) {
            deductions.save(new FreeLookDeduction(tenantId, c.getCancellationId(), d.description(), d.amount(),
                d.documentId()));
        }
        return freeLookView(c);
    }

    @Override
    @Transactional
    public FreeLookCancellationView approveFreeLook(UUID cancellationId, String approver) {
        FreeLookCancellation c = cancellations.findById(cancellationId)
            .orElseThrow(() -> new PayoutNotFoundException(cancellationId));
        if (ownWork.mayActAlone("payouts.approve-own")) c.allowActingAlone();
        c.approve(approver);
        if (c.isActedAlone()) {
            ownWork.record("Free-look refund approved by its requester", cancellationId.toString(), c.getPolicyNumber(),
                approver);
        }
        cancellations.save(c);
        // The policy goes first: everything downstream -- billing stopping, commission going back --
        // hangs off PolicyCancelledFreeLook, and a schedule withdrawn against a policy that then
        // failed to cancel would be the worst of both.
        policyApi.cancelForFreeLook(c.getPolicyNumber(), approver);
        cancelFuture(c.getPolicyNumber(), BEGINNING, "Cancelled in free-look");
        // A refund of nothing is not sent to the rail. It happens whenever the deductions used up
        // the premiums exactly, and a zero disbursement would be a payment nobody can reconcile.
        // A unit-linked refund is not known yet: unitlinked releases it once the units are sold (plan R6).
        boolean unitLinked = "UNIT_LINKED".equals(policyApi.productCategoryOf(c.getPolicyNumber()));
        if (!unitLinked && c.getRefundAmount().signum() > 0) {
            publishFreeLookRefund(c);
        }
        return freeLookView(c);
    }

    @Override
    @Transactional
    public FreeLookCancellationView releaseUnitLinkedFreeLookRefund(UUID cancellationId, BigDecimal refund) {
        FreeLookCancellation c = cancellations.findById(cancellationId)
            .orElseThrow(() -> new PayoutNotFoundException(cancellationId));
        c.releaseUnitLinkedRefund(refund);
        cancellations.save(c);
        if (c.getRefundAmount().signum() > 0) {
            publishFreeLookRefund(c);
        }
        return freeLookView(c);
    }

    /** A refund of nothing is not sent to the rail: a zero disbursement is a payment nobody can reconcile. */
    private void publishFreeLookRefund(FreeLookCancellation c) {
        UUID cancellationId = c.getCancellationId();
        eventPublisher.publishEvent(DomainEventEnvelope.of("benefitpayout.PayoutRequested", TenantContext.get(),
            Map.of("cancellationId", cancellationId.toString(),
                   "idempotencyKey", "free-look:" + cancellationId,
                   "policyNumber", c.getPolicyNumber(),
                   "payeeRef", c.getPayeeRef(),
                   "purpose", "FREE_LOOK_REFUND",
                   "amount", Map.of("amount", c.getRefundAmount().toPlainString(),
                        "currencyCode", c.getCurrency()))));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<FreeLookCancellationView> findFreeLook(String policyNumber) {
        return cancellations.findFirstByPolicyNumberOrderByRequestedAtDesc(policyNumber).map(this::freeLookView);
    }

    /** The refund landed. Idempotent on APPROVED, like every other outcome handler here. */
    @Transactional
    public void markFreeLookRefunded(UUID cancellationId, UUID disbursementId) {
        cancellations.findById(cancellationId).ifPresent(c -> {
            boolean wasApproved = "APPROVED".equals(c.getStatus());
            c.markPaid(disbursementId);
            cancellations.save(c);
            // IFRS 17 I3b (guide A-18): the refund left the bank. On the real transition only, so a redelivery posts
            // nothing twice.
            if (wasApproved) {
                eventPublisher.publishEvent(DomainEventEnvelope.of("benefitpayout.FreeLookRefundPaid", TenantContext.get(),
                    Map.of("cancellationId", cancellationId.toString(), "policyNumber", c.getPolicyNumber(),
                           "amount", Map.of("amount", c.getRefundAmount().toPlainString(), "currencyCode", c.getCurrency()))));
            }
        });
    }

    @Transactional
    public void markFreeLookRefundFailed(UUID cancellationId) {
        cancellations.findById(cancellationId).ifPresent(c -> {
            c.markFailed();
            cancellations.save(c);
        });
    }

    private FreeLookCancellationView freeLookView(FreeLookCancellation c) {
        return new FreeLookCancellationView(c.getCancellationId(), c.getPolicyNumber(), c.getStatus(),
            c.getPremiumsCollected(), c.getRefundAmount(), c.getCurrency(), c.getPayeeRef(), c.getRequestedBy(),
            c.getApprovedBy(),
            deductions.findByCancellationId(c.getCancellationId()).stream()
                .map(d -> new FreeLookDeductionInput(d.getDescription(), d.getAmount(), d.getDocumentId())).toList());
    }

    /**
     * Gather today's ready stream instalments into this tenant's run for the date.
     *
     * <p>Idempotent per date: the run is found or created by its date, and a run that has already
     * been approved is left alone -- what it did not carry is picked up by tomorrow's. That is why
     * a drain running hourly cannot double-pay and cannot strand an instalment either.
     */
    @Transactional
    public void prepareRun(LocalDate runDate) {
        UUID tenantId = TenantContext.get();
        List<PayoutInstalment> ready = instalments.findStreamInstalmentsReadyForARun(tenantId);
        if (ready.isEmpty()) {
            return;
        }
        PaymentRun run = runs.findByTenantIdAndRunDate(tenantId, runDate)
            .orElseGet(() -> runs.save(new PaymentRun(tenantId, runDate)));
        if (!run.isPrepared()) {
            return;
        }
        for (PayoutInstalment i : ready) {
            i.assignToRun(run.getPaymentRunId());
            instalments.save(i);
        }
    }

    @Override
    @Transactional
    public PaymentRunView approveRun(UUID paymentRunId, String approver) {
        PaymentRun run = runs.findById(paymentRunId).orElseThrow(() -> new PayoutNotFoundException(paymentRunId));
        run.approve(approver);
        runs.save(run);
        for (PayoutInstalment i : instalments.findByPaymentRunIdOrderByDueDateAsc(paymentRunId)) {
            // The destination was confirmed by a person when the stream's first instalment was
            // reviewed, and it is reused rather than re-entered here. A batch approver typing a
            // payee per row would be the one place in this flow where money could be redirected
            // without a second pair of eyes.
            i.approveInRun(paymentRunId, approver, streamPayee(i.getStreamId()));
            withholding.apply(i);
            instalments.save(i);
            publishPayoutRequested(i);
        }
        return runView(run);
    }

    /**
     * The payee a person already confirmed on this stream, from the earliest instalment that has one.
     *
     * <p>A redirected annuity (product step 5) pays its beneficiaries, never the annuitant's account:
     * the redirect's own payee, or else the earliest payee a reviewer entered on or after the
     * redirect began. Falling back to the annuitant's payee would pay a dead person's account.
     */
    private String streamPayee(UUID streamId) {
        PayoutStream stream = streams.findById(streamId).orElse(null);
        if (stream != null && stream.getRedirectFrom() != null) {
            if (stream.getRedirectPayeeRef() != null) {
                return stream.getRedirectPayeeRef();
            }
            LocalDate from = stream.getRedirectFrom();
            return instalments.findByStreamIdOrderByDueDateAsc(streamId).stream()
                .filter(i -> !i.getDueDate().isBefore(from))
                .map(PayoutInstalment::getPayeeRef)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new PayoutStateException("Stream " + streamId
                    + " pays the beneficiaries now, and no reviewer has confirmed their payee"));
        }
        return instalments.findByStreamIdOrderByDueDateAsc(streamId).stream()
            .map(PayoutInstalment::getPayeeRef)
            .filter(java.util.Objects::nonNull)
            .findFirst()
            .orElseThrow(() -> new PayoutStateException(
                "Stream " + streamId + " has no payee confirmed by a reviewer, so its run cannot be approved"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PaymentRunView> listRuns() {
        return runs.findByTenantIdOrderByRunDateDesc(TenantContext.get()).stream().map(this::runView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentRunView getRun(UUID paymentRunId) {
        return runView(runs.findById(paymentRunId).orElseThrow(() -> new PayoutNotFoundException(paymentRunId)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PayoutInstalmentView> runInstalments(UUID paymentRunId) {
        return instalments.findByPaymentRunIdOrderByDueDateAsc(paymentRunId).stream().map(this::view).toList();
    }

    private PaymentRunView runView(PaymentRun run) {
        List<PayoutInstalment> members = instalments.findByPaymentRunIdOrderByDueDateAsc(run.getPaymentRunId());
        BigDecimal total = members.stream().map(PayoutInstalment::getCurrentAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        String currency = members.isEmpty() ? "TZS" : members.get(0).getCurrency();
        return new PaymentRunView(run.getPaymentRunId(), run.getRunDate(), run.getStatus(), run.getApprovedBy(),
            members.size(), total, currency);
    }

    /**
     * Proof of life is overdue: suspend the stream, and hold everything DUE on it.
     *
     * <p>An instalment already assigned to a run is left where it is. The batch was assembled while
     * the stream was still ACTIVE and will be approved or not as a batch; pulling one row out from
     * under it would make the total somebody is about to approve wrong.
     */
    @Transactional
    public void suspendStream(UUID streamId) {
        PayoutStream stream = streams.findById(streamId).orElseThrow(() -> new PayoutNotFoundException(streamId));
        stream.suspendForProofOfLife();
        streams.save(stream);
        for (PayoutInstalment i : instalments.findByStreamIdAndStatus(streamId, InstalmentStatus.DUE.name())) {
            if (i.getPaymentRunId() == null) {
                i.hold("Proof of life is overdue");
                instalments.save(i);
            }
        }
    }

    @Override
    @Transactional
    public void recordProofOfLife(UUID streamId, ProofOfLifeMethod method, UUID documentId, String recordedBy) {
        if (method == null) {
            throw new PayoutStateException("Proof of life needs a method");
        }
        PayoutStream stream = streams.findById(streamId).orElseThrow(() -> new PayoutNotFoundException(streamId));
        stream.recordProofOfLife(LocalDate.now());
        streams.save(stream);
        // Only what the overdue proof held comes back. An instalment held because the PREMIUMS are
        // behind stays held -- proving someone is alive says nothing about what they have paid.
        PremiumTally tally = tallies.findById(stream.getPolicyNumber()).orElse(null);
        for (PayoutInstalment i : instalments.findByStreamIdAndStatus(streamId, InstalmentStatus.ON_HOLD.name())) {
            if (tally == null || tally.isPaidUpTo(i.getDueDate())) {
                i.release();
                instalments.save(i);
            }
        }
    }

    /**
     * Withdraw everything dated {@code from} onwards, and end the policy's streams.
     *
     * <p>What is already ON_HOLD goes too, whatever its date: a held payout is one that fell due
     * while the customer was behind, and a policy that then lapses never cured those arrears. On a
     * death or surrender the same rows are replaced by the benefit being paid instead.
     *
     * <p>Nothing APPROVED or later is touched -- {@code cancel} is a no-op there, so an event
     * arriving after the money went out cannot fail the lifecycle transition that sent it.
     */
    @Transactional
    public void cancelFuture(String policyNumber, LocalDate from, String reason) {
        // An annuity's stream is the annuity module's to end, reduce or redirect (product step 5): a
        // death may leave a guarantee or a survivor still to pay, so it is never swept away here.
        for (PayoutInstalment i : instalments.findByPolicyNumberAndDueDateGreaterThanEqual(policyNumber, from)) {
            if (i.kind() != PayoutKind.ANNUITY && i.cancel(reason)) {
                instalments.save(i);
            }
        }
        for (PayoutInstalment held : instalments.findByPolicyNumberAndStatus(policyNumber, InstalmentStatus.ON_HOLD.name())) {
            if (held.kind() != PayoutKind.ANNUITY && held.cancel(reason)) {
                instalments.save(held);
            }
        }
        streams.findByPolicyNumber(policyNumber).stream().filter(s -> !s.isOpenEnded()).forEach(s -> {
            s.end();
            streams.save(s);
        });
    }

    /**
     * A death claim was approved (claims.ClaimApproved). On an education plan (Step 3) the education money is still
     * owed: its MATURITY stays and is paid to the beneficiary named on the policy, and only what else lay ahead is
     * cancelled. Every other policy: cancelFuture, as before.
     */
    @Transactional
    public void onDeathClaimApproved(String policyNumber, LocalDate dateOfDeath) {
        UUID versionId = policyApi.getPolicy(policyNumber).productVersionId();
        if (!productApi.resolveEducationBasis(versionId).education()) {
            cancelFuture(policyNumber, dateOfDeath, "Death claim approved");
            return;
        }
        for (PayoutInstalment i : instalments.findByPolicyNumberAndDueDateGreaterThanEqual(policyNumber, dateOfDeath)) {
            if (i.kind() == PayoutKind.MATURITY) {
                i.payBeneficiary();
                instalments.save(i);
            } else if (i.kind() != PayoutKind.ANNUITY && i.cancel("Death claim approved")) {
                instalments.save(i);
            }
        }
    }

    /**
     * policy.PremiumsEnded: no premium counts after {@code after}, and anything held for premiums is released once paid
     * up. {@code arrearsWaived} (an education plan's claim, Step 3): the premiums before it were waived as well.
     */
    @Transactional
    public void endPremiumsAfter(String policyNumber, LocalDate after, boolean arrearsWaived) {
        tallies.findById(policyNumber).ifPresent(tally -> {
            tally.endPremiumsAfter(after, arrearsWaived);
            tallies.save(tally);
            for (PayoutInstalment held : instalments.findByPolicyNumberAndStatus(policyNumber, InstalmentStatus.ON_HOLD.name())) {
                if (tally.isPaidUpTo(held.getDueDate()) && streamAllowsRelease(held)) {
                    held.release();
                    instalments.save(held);
                }
            }
        });
    }

    /**
     * Reinstatement: instalments the lapse cancelled come back, but only those still AHEAD.
     *
     * <p>What fell due during the lapse stays forfeited -- the customer was not covered then, and
     * reviving a benefit for a period nobody paid for would pay for cover that did not exist.
     */
    @Transactional
    public void restoreAfterReinstatement(String policyNumber, LocalDate reinstatedOn) {
        for (PayoutInstalment i : instalments.findByPolicyNumberAndDueDateAfter(policyNumber, reinstatedOn)) {
            if (i.status() == InstalmentStatus.CANCELLED && LAPSE_REASON.equals(i.getStatusReason())) {
                i.restore();
                instalments.save(i);
            }
        }
        streams.findByPolicyNumber(policyNumber).forEach(s -> {
            s.reopen();
            streams.save(s);
        });
    }

    /** Paid-up: every payout still ahead shrinks by the same proportion the sum assured did. */
    @Transactional
    public void restateForPaidUp(String policyNumber, BigDecimal paidUpSa, BigDecimal originalSa) {
        if (paidUpSa.compareTo(originalSa) == 0) {
            // Nothing was reduced -- an account-valued policy made paid-up (product step 3). A
            // restatement at a ratio of one would record a change that never happened.
            return;
        }
        String reason = "Made paid-up: " + paidUpSa.setScale(2, java.math.RoundingMode.HALF_EVEN)
            + " of " + originalSa.setScale(2, java.math.RoundingMode.HALF_EVEN) + " sum assured";
        for (PayoutInstalment i : instalments.findByPolicyNumberOrderByDueDateAscRowOrderAsc(policyNumber)) {
            if (i.getOriginalAmount() != null) {
                i.restate(PayoutArithmetic.restate(i.getOriginalAmount(), paidUpSa, originalSa), reason);
                instalments.save(i);
            }
        }
    }

    /**
     * What a death claim may pay on this policy, given the ceiling policy already computed.
     *
     * <p>Two product rules, both from the guide and both optional:
     * <ul>
     *   <li>§7 -- survival benefits already PAID may come off the death benefit. A product setting,
     *       not a universal rule, which is why the version must state it.</li>
     *   <li>§6 -- the death benefit may be the HIGHER of the sum assured and a percentage of the
     *       premiums paid, so a family is never paid less than what was put in.</li>
     * </ul>
     *
     * <p>Unchanged for a policy whose version authored no terms, which is every policy sold before
     * this module existed.
     */
    @Override
    @Transactional(readOnly = true)
    public BigDecimal deathBenefitCeiling(String policyNumber, BigDecimal sumAssuredCeiling) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        PayoutPlan plan = productApi.resolvePayoutPlan(policy.productVersionId());
        if (!plan.authored()) {
            return sumAssuredCeiling;
        }
        BigDecimal ceiling = sumAssuredCeiling;
        if (Boolean.TRUE.equals(plan.terms().survivalBenefitsDeductedFromDeath())) {
            BigDecimal paid = instalments.findByPolicyNumberAndStatus(policyNumber, InstalmentStatus.PAID.name()).stream()
                .filter(i -> i.kind() == PayoutKind.SURVIVAL)
                .map(PayoutInstalment::getCurrentAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            // Never below zero: a product that paid out more than the sum assured still owes nothing
            // rather than owing a negative amount.
            ceiling = ceiling.subtract(paid).max(BigDecimal.ZERO);
        }
        BigDecimal pct = plan.terms().deathBenefitPremiumPercent();
        if (pct != null) {
            BigDecimal collected = tallies.findById(policyNumber)
                .map(PremiumTally::getPremiumsCollected).orElse(BigDecimal.ZERO);
            ceiling = ceiling.max(PayoutArithmetic.percentOf(collected, pct));
        }
        return ceiling;
    }

    /**
     * The death ceiling as at the date of death (product step 3). For an account-valued version it is
     * the account at the death -- or the premium floor if higher -- plus contributions paid after it,
     * which are owed to the estate (spec §10.5). The sum assured is not part of it (Q5): an account
     * product offers no death cover above its value. Every other version: unchanged.
     */
    @Override
    @Transactional(readOnly = true)
    public BigDecimal deathBenefitCeiling(String policyNumber, BigDecimal sumAssuredCeiling, LocalDate dateOfDeath) {
        if (!accumulationApi.isAccount(policyNumber)) {
            BigDecimal ceiling = deathBenefitCeiling(policyNumber, sumAssuredCeiling);
            // With-profits (product step 4): the bonus as at the death sits on top of the sum assured.
            return bonusApi.isParticipating(policyNumber)
                ? ceiling.add(bonusApi.valueAt(policyNumber, dateOfDeath).total()) : ceiling;
        }
        DeathValuation v = accumulationApi.valueAtDeath(policyNumber, dateOfDeath);
        BigDecimal base = v.accountValue();
        PayoutPlan plan = productApi.resolvePayoutPlan(policyApi.getPolicy(policyNumber).productVersionId());
        BigDecimal pct = plan.authored() ? plan.terms().deathBenefitPremiumPercent() : null;
        if (pct != null) {
            base = base.max(PayoutArithmetic.percentOf(v.premiumsBeforeDeath(), pct));
        }
        return base.add(v.contributionsAfterDeath());
    }

    /** A suspended or ended stream's instalments stay held however current the premiums are. */
    boolean streamAllowsRelease(PayoutInstalment instalment) {
        return instalment.getStreamId() == null
            || streams.findById(instalment.getStreamId())
                .map(s -> s.status() == StreamStatus.ACTIVE || s.status() == StreamStatus.PENDING_ACTIVATION)
                .orElse(true);
    }

    PayoutInstalment load(UUID instalmentId) {
        return instalments.findById(instalmentId).orElseThrow(() -> new PayoutNotFoundException(instalmentId));
    }

    // ---- An annuity's income for life (product step 5) ----

    /** "Today" is the civil date, never UTC's: an expansion horizon drawn at 01:00 must not be yesterday. */
    private static final java.time.ZoneId CIVIL_ZONE = java.time.ZoneId.of("Africa/Dar_es_Salaam");
    /** How far ahead an annuity's instalments exist as rows; the roll-forward keeps it there. */
    static final int ANNUITY_HORIZON_MONTHS = 12;

    @Override
    @Transactional
    public UUID openAnnuityStream(String policyNumber, LocalDate firstDue, String frequency, BigDecimal baseAmount,
                                  String currency, BigDecimal escalationPercent, int proofOfLifeIntervalMonths) {
        java.util.Optional<PayoutStream> existing = streams.findAnnuityStream(policyNumber);
        if (existing.isPresent()) {
            return existing.get().getStreamId();
        }
        PayoutStream stream = streams.saveAndFlush(PayoutStream.annuity(TenantContext.get(), policyNumber,
            proofOfLifeIntervalMonths, frequency, firstDue, baseAmount, currency, escalationPercent));
        expand(stream, LocalDate.now(CIVIL_ZONE).plusMonths(ANNUITY_HORIZON_MONTHS));
        return stream.getStreamId();
    }

    /**
     * A pension's lump sum's row (D2). Not 0: the annuity stream writes row 0, and an ADVANCE annuity's
     * first instalment is due on the vesting date -- the lump sum's date -- so (policy, row, date) would
     * collide. A deferred annuity carries no authored rows (PayoutPlanValidator), so 1 is free.
     */
    private static final int COMMUTATION_ROW = 1;

    @Override
    @Transactional
    public UUID scheduleCommutation(String policyNumber, LocalDate dueDate, BigDecimal amount, String currency) {
        java.util.Optional<PayoutInstalment> existing =
            instalments.findFirstByPolicyNumberAndKind(policyNumber, PayoutKind.COMMUTATION.name());
        if (existing.isPresent()) {
            return existing.get().getInstalmentId();
        }
        // The payee is named at review, as a maturity's is.
        return instalments.save(new PayoutInstalment(TenantContext.get(), policyNumber, PayoutKind.COMMUTATION,
            COMMUTATION_ROW, null, dueDate, amount, currency)).getInstalmentId();
    }

    /** The roll-forward drain's per-stream work: row-locked, so two runs cannot both expand it. */
    @Transactional
    public void rollForward(UUID streamId, LocalDate horizon) {
        streams.lockById(streamId).filter(PayoutStream::isOpenEnded)
            .filter(s -> s.status() != StreamStatus.ENDED)
            .ifPresent(s -> expand(s, horizon));
    }

    /**
     * Rows for every due date after the stream's expansion so far, up to the horizon -- and never
     * past a redirect's end, after which nothing is owed. The (policy, row, date) unique index makes
     * a racing duplicate a failure rather than a second payment.
     */
    private void expand(PayoutStream s, LocalDate horizon) {
        LocalDate limit = s.getRedirectUntil() != null && s.getRedirectUntil().isBefore(horizon) ? s.getRedirectUntil() : horizon;
        for (int n = 0; ; n++) {
            LocalDate due = AnnuitySchedule.dueDate(s.getFirstDueDate(), s.getFrequency(), n);
            if (due.isAfter(limit)) {
                break;
            }
            if (due.isAfter(s.getExpandedThrough())) {
                instalments.save(new PayoutInstalment(s.getTenantId(), s.getPolicyNumber(), PayoutKind.ANNUITY, 0,
                    s.getStreamId(), due, AnnuitySchedule.amount(s.getBaseAmount(), s.getEscalationPercent(),
                        s.getFirstDueDate(), due, s.getAmountMultiplier()), s.getCurrency()));
            }
        }
        s.expandedThrough(limit);
        streams.save(s);
    }

    @Override
    @Transactional
    public void endAnnuityStream(String policyNumber, LocalDate afterDate, String reason) {
        streams.findAnnuityStream(policyNumber).ifPresent(s -> {
            for (PayoutInstalment i : instalments.findByStreamIdOrderByDueDateAsc(s.getStreamId())) {
                if (i.getDueDate().isAfter(afterDate) && i.cancel(reason)) {
                    instalments.save(i);
                }
            }
            s.end();
            streams.save(s);
        });
    }

    @Override
    @Transactional
    public void reduceAnnuityStream(String policyNumber, LocalDate fromDate, BigDecimal percent) {
        PayoutStream s = streams.findAnnuityStream(policyNumber)
            .orElseThrow(() -> new PayoutStateException("Policy " + policyNumber + " has no annuity stream"));
        BigDecimal multiplier = percent.divide(new BigDecimal("100"), 4, java.math.RoundingMode.HALF_EVEN);
        s.reduceTo(multiplier);
        streams.save(s);
        String reason = "The survivor's " + percent.stripTrailingZeros().toPlainString() + "% from " + fromDate;
        for (PayoutInstalment i : instalments.findByStreamIdOrderByDueDateAsc(s.getStreamId())) {
            if (!i.getDueDate().isBefore(fromDate)) {
                i.restate(AnnuitySchedule.amount(s.getBaseAmount(), s.getEscalationPercent(), s.getFirstDueDate(),
                    i.getDueDate(), multiplier), reason);
                instalments.save(i);
            }
        }
    }

    @Override
    @Transactional
    public void redirectAnnuityStream(String policyNumber, LocalDate fromDate, LocalDate untilDate, String payeeRef) {
        PayoutStream s = streams.findAnnuityStream(policyNumber)
            .orElseThrow(() -> new PayoutStateException("Policy " + policyNumber + " has no annuity stream"));
        // No beneficiary number on record is allowed: the stream waits for one at review (PayoutStream.redirect). Only a
        // number given is checked -- refusing here left a dead annuitant's stream paying (2026-11-14).
        s.redirect(fromDate, untilDate, payeeRef == null || payeeRef.isBlank() ? null : mobileMoneyPayee(payeeRef));
        streams.save(s);
        for (PayoutInstalment i : instalments.findByStreamIdOrderByDueDateAsc(s.getStreamId())) {
            if (i.getDueDate().isAfter(untilDate) && i.cancel("Nothing is owed after the guarantee ends on " + untilDate)) {
                instalments.save(i);
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal annuityPaidGross(String policyNumber) {
        return instalments.sumAnnuityPaid(policyNumber).setScale(2);
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal annuityPaidGrossDueAfter(String policyNumber, LocalDate date) {
        return instalments.sumAnnuityPaidDueAfter(policyNumber, date).setScale(2);
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal annuityScheduledGrossBetween(String policyNumber, LocalDate fromExclusive, LocalDate toInclusive) {
        return streams.findAnnuityStream(policyNumber)
            .map(s -> AnnuitySchedule.sumBetween(s.getFirstDueDate(), s.getFrequency(), s.getBaseAmount(),
                s.getEscalationPercent(), s.getAmountMultiplier(), fromExclusive, toInclusive))
            .orElse(BigDecimal.ZERO.setScale(2));
    }
}
