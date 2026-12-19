package tz.co.nlolo.lifeplatform.policy.application;

import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.TenantContext;

import tz.co.nlolo.lifeplatform.distribution.api.DistributionApi;
import tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingApi;
import tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingCaseView;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import tz.co.nlolo.lifeplatform.party.api.IndividualRegistration;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.policy.api.*;
import tz.co.nlolo.lifeplatform.policy.domain.*;
import tz.co.nlolo.lifeplatform.policy.infrastructure.*;
import tz.co.nlolo.lifeplatform.product.api.AnnuityPlan;
import tz.co.nlolo.lifeplatform.product.api.VestingTerms;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.FuneralPlan;
import tz.co.nlolo.lifeplatform.product.api.BonusPlan;
import tz.co.nlolo.lifeplatform.product.api.BonusSurrenderBasis;
import tz.co.nlolo.lifeplatform.product.api.DepositPlan;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.BenefitDefinition;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.ProductSnapshotView;
import tz.co.nlolo.lifeplatform.refdata.api.ReferenceCodeView;
import tz.co.nlolo.lifeplatform.refdata.api.ReferenceDataApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class PolicyApiImpl implements PolicyApi {

    private static final Logger log = LoggerFactory.getLogger(PolicyApiImpl.class);
    /** "Today" is the civil date, never UTC's (the UTC-vs-civil day bug). */
    private static final java.time.ZoneId CIVIL_ZONE = java.time.ZoneId.of("Africa/Dar_es_Salaam");

    private final PolicyRepository policyRepository;
    private final PolicyAccountRepository policyAccountRepository;
    /** Product step 4. Read and written only for with-profits policies -- see V32. */
    private final PolicyBonusRepository policyBonusRepository;
    /** Product step 5 D2. Read only after product says the version is a deferred annuity -- see V34. */
    private final AnnuityVestingRepository annuityVestingRepository;
    private final EndorsementRepository endorsementRepository;
    private final BeneficiaryRepository beneficiaryRepository;
    private final CoverageRepository coverageRepository;
    private final LoanValueReservationRepository loanValueReservationRepository;
    private final GroupSchemeRepository groupSchemeRepository;
    private final GroupSchemeGradeRepository groupSchemeGradeRepository;
    private final PolicyMemberRepository policyMemberRepository;
    private final PolicyMemberBenefitRepository policyMemberBenefitRepository;

    /**
     * Only for the refund detail on an exit: what a departing borrower was actually charged,
     * and which file charged them. Read-only here -- EnrolmentApiImpl owns writing these rows.
     */
    private final EnrolmentSubmissionRowRepository enrolmentSubmissionRowRepository;
    private final PolicyValueRepository policyValueRepository;
    private final SurrenderRequestRepository surrenderRequestRepository;
    private final PartyApi partyApi;
    /** Approving a surrender one requested, for a company with one person (2026-11-04). */
    private final tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork;

    /**
     * Repays the policy's loans out of a surrender (2026-11-07, decision E7). Implemented by policyloan, which itself
     * depends on this class -- so it is looked up when first needed, never at construction, or the two would wait on
     * each other at startup. Absent (a slice without policyloan), nothing is netted.
     */
    private org.springframework.beans.factory.ObjectProvider<LoanNetting> loanNettingProvider;

    @org.springframework.beans.factory.annotation.Autowired
    void setLoanNettingProvider(org.springframework.beans.factory.ObjectProvider<LoanNetting> provider) {
        this.loanNettingProvider = provider;
    }

    private LoanNetting loanNetting() {
        return loanNettingProvider == null ? null : loanNettingProvider.getIfAvailable();
    }
    private final ProductApi productApi;
    private final ReferenceDataApi referenceDataApi;
    /** The company's own head office (2026-11-09, organisation settings); absent in a module test. */
    private tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOrganisation(tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation) {
        this.organisation = organisation;
    }
    private final DistributionApi distributionApi;
    private final UnderwritingApi underwritingApi;
    /** A funeral policy's lives (family funeral cover); touched only once the product says FUNERAL. */
    private final CoveredLives coveredLives;
    private final GroupFuneralFamilies groupFuneralFamilies;
    /** Credit life's yearly agreements: whether a borrower's claim pays the lender's interest too (2026-10-30). */
    private final CreditLifeAgreements creditLifeAgreements;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    /** An education-formula policy's terms (education formula cover, Step 2). */
    private final EducationTerms educationTerms;

    public PolicyApiImpl(PolicyRepository policyRepository, PolicyAccountRepository policyAccountRepository,
                          EndorsementRepository endorsementRepository, BeneficiaryRepository beneficiaryRepository,
                          CoverageRepository coverageRepository, LoanValueReservationRepository loanValueReservationRepository,
                          GroupSchemeRepository groupSchemeRepository, GroupSchemeGradeRepository groupSchemeGradeRepository,
                          PolicyMemberRepository policyMemberRepository, PolicyMemberBenefitRepository policyMemberBenefitRepository,
                          EnrolmentSubmissionRowRepository enrolmentSubmissionRowRepository,
                          PolicyValueRepository policyValueRepository,
                          SurrenderRequestRepository surrenderRequestRepository,
                          PolicyBonusRepository policyBonusRepository,
                          AnnuityVestingRepository annuityVestingRepository,
                          CoveredLives coveredLives,
                          GroupFuneralFamilies groupFuneralFamilies,
                          CreditLifeAgreements creditLifeAgreements,
                          EducationTerms educationTerms,
                          PartyApi partyApi, ProductApi productApi, ReferenceDataApi referenceDataApi,
                          DistributionApi distributionApi, UnderwritingApi underwritingApi,
                          ApplicationEventPublisher eventPublisher, ObjectMapper objectMapper,
                          tz.co.nlolo.lifeplatform.approvals.api.OwnWork ownWork) {
        this.ownWork = ownWork;
        this.policyRepository = policyRepository;
        this.coveredLives = coveredLives;
        this.groupFuneralFamilies = groupFuneralFamilies;
        this.creditLifeAgreements = creditLifeAgreements;
        this.educationTerms = educationTerms;
        this.annuityVestingRepository = annuityVestingRepository;
        this.policyBonusRepository = policyBonusRepository;
        this.policyAccountRepository = policyAccountRepository;
        this.endorsementRepository = endorsementRepository;
        this.beneficiaryRepository = beneficiaryRepository;
        this.coverageRepository = coverageRepository;
        this.loanValueReservationRepository = loanValueReservationRepository;
        this.groupSchemeRepository = groupSchemeRepository;
        this.groupSchemeGradeRepository = groupSchemeGradeRepository;
        this.policyMemberRepository = policyMemberRepository;
        this.policyMemberBenefitRepository = policyMemberBenefitRepository;
        this.enrolmentSubmissionRowRepository = enrolmentSubmissionRowRepository;
        this.policyValueRepository = policyValueRepository;
        this.surrenderRequestRepository = surrenderRequestRepository;
        this.partyApi = partyApi;
        this.productApi = productApi;
        this.referenceDataApi = referenceDataApi;
        this.distributionApi = distributionApi;
        this.underwritingApi = underwritingApi;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    /**
     * WHO EARNS THE COMMISSION ON THIS POLICY.
     *
     * <p><b>The agent who registered the client, always.</b> That is a business rule, not a
     * default: the registering agent's attribution BINDS, and a value supplied on the request
     * does not override it. An overridable attribution is a negotiable commission, and the
     * negotiation would happen on a form months after the agent did the work.
     *
     * <p>What this closes: commission accrues in distribution off
     * {@code PolicyActivated.agentOfRecordId}, which until now was only ever whatever the form
     * that opened the case happened to carry — null for a direct sale. "Who registered this
     * client" was recorded separately, as a Keycloak subject in {@code party.created_by}, which
     * nothing could resolve to an agent. So an agent could sign a customer up and earn nothing on
     * their policies unless somebody separately named them on every case.
     *
     * <p>This is THE ONLY MODULE that can close it. Party may not depend on distribution and so
     * cannot name an agent; underwriting may not either, so a case cannot resolve one when it is
     * opened. Policy may depend on both — and it is also what emits the event commission listens
     * to, so binding here covers automatic issuance, manual issue and group schemes at once
     * without three request DTOs having to agree.
     *
     * <p>Falls back to the supplied value when the client has no registering agent: staff
     * registered them, they registered themselves, or they predate the column. Attributing a sale
     * by hand is still a real thing staff do, and null still means direct.
     *
     * @param suppliedAgentOfRecordId what the caller asked for, honoured only as a fallback.
     */
    private UUID agentOfRecordFor(UUID policyholderPartyId, UUID suppliedAgentOfRecordId) {
        UUID registeredBy = partyApi.getPartyDetail(policyholderPartyId).registeredByPartyId();
        if (registeredBy == null) {
            return requireRealAgent(suppliedAgentOfRecordId);
        }
        return distributionApi.agentIdForParty(registeredBy)
            // Registered by somebody who is not an agent in this tenant -- a staff member whose
            // token happened to carry a party_id, most likely. Not an error, and not a reason to
            // drop an attribution the caller did make.
            .orElseGet(() -> requireRealAgent(suppliedAgentOfRecordId));
    }

    /**
     * A hand-typed agent of record must name a real agent, or the issuance is refused.
     *
     * <p>Until this check existed the id was stored opaquely and never verified, so a mistyped or
     * stale uuid produced a policy attributed to nobody: the accrual listener resolved no agent,
     * logged it server-side, and accrued nothing. The operator saw a successfully issued policy
     * and had, without being told, made the sale direct. Six such policies exist in this
     * platform's own dev data, all pointing at one phantom id.
     *
     * <p>Null is untouched and still means a direct sale -- the honest, deliberate way to issue a
     * policy nobody earns on.
     *
     * <p>A BACKSTOP, not the only check. {@code UnderwritingApiImpl.openCase} refuses an unknown
     * agent when the case is opened, which is where whoever supplied it can still fix it — a
     * case's agent of record cannot be corrected afterwards. This catches the manual-issue path,
     * where the value arrives on the issue request itself and there is no earlier boundary.
     */
    private UUID requireRealAgent(UUID suppliedAgentOfRecordId) {
        if (suppliedAgentOfRecordId == null) {
            return null;
        }
        // Tenant-scoped, so an agent belonging to another tenant is correctly "not an agent".
        if (distributionApi.getAgentIfPresent(suppliedAgentOfRecordId).isEmpty()) {
            throw new UnknownAgentOfRecordException(suppliedAgentOfRecordId);
        }
        return suppliedAgentOfRecordId;
    }

    /**
     * ON CREDIT LIFE, ONLY THE LENDER EARNS (spec 2.8). The commission on a lender's files is the
     * lender's, at the rate it agreed; an individual agent named on the scheme would take it. That
     * is not hypothetical -- five dev schemes carried the agent who had merely registered the
     * lender, and earned nothing only because he had no credit-life plan yet. Null stays legal: a
     * lender that takes no commission leaves the scheme direct.
     */
    private UUID requireLenderAsEarner(UUID agentOfRecordId, UUID lenderPartyId) {
        UUID agent = requireRealAgent(agentOfRecordId);
        if (agent == null) {
            return null;
        }
        UUID agentParty = distributionApi.getAgentIfPresent(agent).map(a -> a.partyId()).orElse(null);
        if (!lenderPartyId.equals(agentParty)) {
            throw new InvalidPolicyStateException("On a credit-life scheme only the lender itself earns"
                + " commission; agent " + agent + " is not this scheme's lender. Register the lender as an"
                + " agent at its agreed rate, or leave the scheme direct.");
        }
        return agent;
    }

    @Override
    @Transactional
    public PolicyView issuePolicy(UUID underwritingCaseId, IssueRequest request, String issuedBy) {
        return issuePolicy(underwritingCaseId, request, issuedBy, null);
    }

    @Override
    @Transactional
    public PolicyView issuePolicy(UUID underwritingCaseId, IssueRequest request, String issuedBy, String issuedByName) {
        UUID tenantId = TenantContext.get();

        // Before anything is written, and before the party and product lookups, so a retry of
        // an issuance that already succeeded is answered by the fact rather than by whichever
        // validation happens to fail first.
        //
        // ux_policy_underwriting_case is the real guarantee -- a constraint cannot be raced --
        // but it surfaces as a 500 carrying a Postgres string, and the operator who trips this
        // needs the number of the policy that already exists so they can go and look at it.
        if (underwritingCaseId != null) {
            policyRepository.findByTenantIdAndUnderwritingCaseId(tenantId, underwritingCaseId)
                .ifPresent(existing -> {
                    throw new PolicyAlreadyIssuedForCaseException(underwritingCaseId, existing.getPolicyNumber());
                });
        }

        partyApi.getParty(request.policyholderPartyId()); // existence check -- PartyNotFoundException propagates as-is
        ProductSnapshotView snapshot = productApi.getActiveSnapshot(request.productId(), LocalDate.now());
        refuseUnlessAValidDeposit(request);
        refuseUnlessAValidTermAccount(underwritingCaseId, request);
        refuseUnlessAValidAnnuity(request);
        refuseAFirstDepositBelowTheMinimum(request);

        // Placeholder generation scheme (flagged): policy.policy's own column comment describes
        // a "tenant/product/year/sequence, human-meaningful for USSD/call-center lookup"
        // business key -- no sequence generator or product-code lookup is wired here. This is
        // pattern-valid (^[A-Z0-9-]{6,20}$) and unique enough for M3; a later milestone can
        // replace the generation strategy without changing this method's signature.
        String policyNumber = "POL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        List<Beneficiary> beneficiaries = validateAndBuildBeneficiaries(tenantId, policyNumber, request.beneficiaries());

        Policy policy = new Policy(policyNumber, tenantId, request.policyholderPartyId(), request.productId(), request.productVersionId(),
            snapshot.category().name(), agentOfRecordFor(request.policyholderPartyId(), request.agentOfRecordId()),
            request.sumAssuredAmount(), request.sumAssuredCurrency(),
            request.premiumAmount(), request.premiumCurrency(), request.premiumFrequency(), underwritingCaseId, issuedBy);
        // Before activate, so an invalid term is refused before the policy is put in
        // force rather than after. The term may be null: a product that does not term
        // is not the same as a term nobody recorded.
        //
        // COMMENCEMENT IS NEVER NULL (audit 2026-10-07). A case that stated no start date issued a
        // policy with none, and Policy.wasOnRiskOn read a missing commencement as "on risk on any
        // earlier day" -- so a death claim dated years before the policy existed passed the on-risk
        // check. 773 policies were affected. Cover starts when the policy is issued unless the case
        // says otherwise.
        policy.applyTerm(request.commencementDate() != null ? request.commencementDate() : LocalDate.now(),
            request.policyTermMonths(), request.premiumPayingTermMonths());
        // Self-insured resolves to the policyholder here, so the column always answers
        // "whose life is this" rather than leaving every reader to infer it from a null.
        policy.recordLifeAssured(request.resolveLifeAssured());
        // Always, and before the conditional activation below: an offer has an issue date too.
        // See Policy.recordIssuedOn for the readers that would otherwise get a null.
        policy.recordIssuedOn(LocalDate.now());
        recordIssuance(policy, request.issuanceBasis(), request.reasonForManualIssue(), underwritingCaseId, issuedByName);
        // IFRS 17 I2: classified at sale, from the product, the version, the case and the agent.
        policy.classifyAtSale(saleClassification(productApi.getSnapshotByVersionId(request.productVersionId()),
            underwritingCaseId, policy.getAgentOfRecordId(), policy.getIssueDate()));

        // An accepted decision produces an OFFER, not cover. The policy exists so the customer
        // has something to pay against -- billing raises its first invoice off PolicyIssued --
        // and the first cleared premium activates it.
        //
        // A manual issuance whose basis already carries cover skips the wait. See IssuanceBasis:
        // the three that do are the three where the contract is in force somewhere else already.
        boolean startsCoverNow = request.issuanceBasis() != null
            && request.issuanceBasis().startsCoverImmediately();
        if (startsCoverNow) {
            policy.activate();
        }
        policyRepository.save(policy);

        policyAccountRepository.save(new PolicyAccount(policyNumber, tenantId, BigDecimal.ZERO, request.sumAssuredCurrency()));

        // One Coverage per authored benefit, at the amount that benefit pays. This was a single
        // hardcoded DEATH row whatever the product declared -- the comment here used to explain
        // that a per-benefit row was not buildable because ProductApi exposed no getter for the
        // schedule. resolveBenefitSchedule is that getter.
        List<BenefitDefinition> benefits = productApi.resolveBenefitSchedule(request.productVersionId());
        if (benefits.isEmpty()) {
            // GRANDFATHERING, and it expires on its own. 143 versions predate the rule that a
            // version must cover at least one benefit; publishVersion now refuses an empty
            // schedule, so this population can only SHRINK -- which is what makes this a
            // migration path rather than a permanent default.
            //
            // Nothing is invented here: these policies keep exactly the cover they have today,
            // the policy's own sum assured, which is the number claimableCover already returned
            // for them before it knew about benefit types at all.
            coverageRepository.save(new Coverage(tenantId, policyNumber, BenefitType.DEATH.name(),
                request.sumAssuredAmount(), request.sumAssuredCurrency()));
        } else {
            for (BenefitDefinition benefit : benefits) {
                coverageRepository.save(new Coverage(tenantId, policyNumber, benefit.benefitType().name(),
                    benefit.amountFor(request.sumAssuredAmount()), request.sumAssuredCurrency()));
            }
        }

        beneficiaryRepository.saveAll(beneficiaries);

        // The account charges chosen on the case go with the policy for life (2026-10-09, product V32).
        if (underwritingCaseId != null && policyAccountCharges != null
                && productApi.resolveAccumulationPlan(request.productVersionId()).isAccount()) {
            for (UUID chargeId : underwritingApi.accountCharges(underwritingCaseId)) {
                policyAccountCharges.save(new tz.co.nlolo.lifeplatform.policy.domain.PolicyAccountCharge(policyNumber,
                    chargeId, tenantId));
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("policyholderPartyId", request.policyholderPartyId());
        payload.put("productId", request.productId());
        payload.put("productVersionId", request.productVersionId());
        payload.put("sumAssured", Map.of("amount", request.sumAssuredAmount().toPlainString(), "currencyCode", request.sumAssuredCurrency()));
        payload.put("issueDate", policy.getIssueDate().toString());
        payload.put("premium", Map.of("amount", request.premiumAmount().toPlainString(), "currencyCode", request.premiumCurrency()));
        payload.put("premiumFrequency", request.premiumFrequency());
        // THE RESOLVED AGENT, off the policy -- not the raw request value.
        //
        // These two had drifted apart: the policy row stored the agent bound by
        // agentOfRecordFor (the client's registering agent, where there is one) while this event
        // still announced whatever the caller typed. PolicyActivated already carried the resolved
        // one, and commission accrues off PolicyActivated, so nothing was mispaid -- but the
        // platform was publishing two different answers to "who sold this policy" and the wrong
        // one was the earlier, more obvious event to consume. Neither current subscriber reads
        // this key; the next one should not have to know which event to trust.
        //
        // Still nullable: null means a direct sale. See Global Constraints.
        payload.put("agentOfRecordId", policy.getAgentOfRecordId());
        // PROPOSED for ordinary new business, ACTIVE for an issuance basis that already carries
        // cover. Carried because a consumer cannot ask: communication must tell an offer's
        // customer to pay by a date, and must NOT tell that to somebody whose migrated policy is
        // already in force -- and it may not depend on policy to find out which it is looking at.
        payload.put("status", policy.getStatus());
        // Whether this contract's premium arrives per accepted enrolment file instead of from
        // the policy, which is the only thing billing needs to decide whether it may charge.
        //
        // Carried because a consumer cannot ask and must not guess. Billing used to key that
        // decision on the FREQUENCY alone -- SINGLE meant "raise nothing" -- which was right
        // while the only single-premium contract was a credit-life master policy, billed file
        // by file. A retail single premium is also SINGLE and must be charged once, here, to
        // the customer. Frequency cannot tell those apart; this can.
        //
        // An individual policy is never enrolment-billed: there is nobody to enrol.
        payload.put("premiumPerEnrolment", false);
        // The last date a premium can fall due, so billing stops raising invoices at the end of
        // the contract instead of a fixed twelve months in. Null where the policy does not term
        // (whole life, an annually renewable scheme) -- billing reads that as "no end". Computed
        // by the aggregate after applyTerm, because billing may not read policy's tables.
        putPremiumPayingUntil(payload, policy);
        putIssuanceRecord(payload, policy, issuedBy);
        putSaleClassification(payload, policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyIssued", tenantId, payload));
        // IFRS 17 I2: the case's channel and branch are the policy's now; the case may no longer change them.
        if (policy.getUnderwritingCaseId() != null) {
            underwritingApi.lockSale(policy.getUnderwritingCaseId());
        }

        // Both events together for an immediate-cover issuance, so every downstream consumer
        // behaves exactly as it did before this change.
        if (startsCoverNow) {
            publishPolicyActivated(policyNumber, tenantId, policy, false);
        }

        return toView(policy);
    }

    @Override
    @Transactional
    public void activateOnFirstPremium(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Silent, not an exception. Billing re-delivering a PremiumCollected, an ordinary second
        // month, and a MIGRATION policy that was never an offer all land here legitimately, and
        // none of them is a fault worth failing the caller's transaction over.
        if (!PolicyStatus.PROPOSED.name().equals(policy.getStatus())) {
            return;
        }
        policy.activate();
        policyRepository.save(policy);
        publishPolicyActivated(policyNumber, tenantId, policy, true);
    }

    @Override
    @Transactional
    public void expireOffer(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Silent on anything that is not an outstanding offer. A policy that was paid for
        // between the sweep selecting it and this call reaching it lands here legitimately, and
        // racing the customer's own payment is not a fault to fail a caller over -- it is the
        // customer winning, which is the outcome everybody wanted.
        if (!PolicyStatus.PROPOSED.name().equals(policy.getStatus())) {
            return;
        }
        policy.markNotTakenUp();
        policyRepository.save(policy);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        // Carried because the consumer that needs it most cannot look it up: communication may
        // not depend on policy, so an event that named only the policy would leave it with
        // nobody to tell.
        payload.put("policyholderPartyId", policy.getPolicyholderPartyId());
        payload.put("productId", policy.getProductId());
        payload.put("expiredAt", LocalDate.now().toString());
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyNotTakenUp", tenantId, payload));
    }

    /**
     * "On risk, premium received." The event commission, cession and the regulatory return key
     * off — as distinct from {@code PolicyIssued}, which now only means the contract record
     * exists.
     *
     * <p>The keys are not a fresh design. They are the union of what distribution's, reinsurance's
     * and regreporting's {@code handlePolicyIssued} actually read, checked against each handler
     * rather than assumed from the producer: {@code policyNumber}, {@code productId}, {@code
     * issueDate}, {@code premium}, {@code sumAssured} and {@code agentOfRecordId}. {@code
     * issueDate} in particular is read by all three — it dates the treaty selection, the
     * surrender-charge band and the clawback window — and is the issue date of the contract, not
     * the activation date, which is why both appear here as separate keys.
     */
    private void publishPolicyActivated(String policyNumber, UUID tenantId, Policy policy, boolean byFirstPremium) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("policyholderPartyId", policy.getPolicyholderPartyId());
        payload.put("productId", policy.getProductId());
        payload.put("productVersionId", policy.getProductVersionId());
        payload.put("sumAssured", Map.of("amount", policy.getSumAssuredAmount().toPlainString(),
                                          "currencyCode", policy.getSumAssuredCurrency()));
        payload.put("premium", Map.of("amount", policy.getPremiumAmount().toPlainString(),
                                       "currencyCode", policy.getPremiumCurrency()));
        payload.put("premiumFrequency", policy.getPremiumFrequency());
        payload.put("issueDate", policy.getIssueDate().toString());
        payload.put("agentOfRecordId", policy.getAgentOfRecordId()); // nullable -- a direct sale
        payload.put("activatedAt", LocalDate.now().toString());
        // An offer the customer paid for (2026-11-08), as opposed to cover that started at issue -- a migrated or
        // converted book. The customer portal invites the first kind automatically, never the second.
        payload.put("byFirstPremium", byFirstPremium);
        // What KIND of contract this is, so a consumer can tell one life from many without
        // reading policy back. GROUP_LIFE and CREDIT_LIFE are the two that insure a schedule of
        // members, and for those the sumAssured above is the TOTAL of that schedule rather than
        // one person's cover -- a difference reinsurance in particular must not miss.
        payload.put("productCategory", policy.getProductCategory());
        // The IFRS 17 portfolio (2026-10-09): a deposit and an endowment are both ENDOWMENT, and only the portfolio tells
        // reinsurance which contracts are investment ones it must not cede. Null on a policy issued before I2.
        payload.put("portfolioCode", policy.getPortfolioCode());
        // A group funeral scheme is category FUNERAL, yet its sum assured is an association's families added together
        // (2026-10-07): the category alone no longer tells one life from many.
        boolean groupScheme = isSchemeCategory(policy.getProductCategory()) || coveredLives.isScheme(policy);
        payload.put("groupScheme", groupScheme);
        // Every life the contract covers now -- what the expense allocation's in-force driver counts.
        payload.put("livesCovered", livesCovered(policy, groupScheme));
        // An education-formula plan's commission (2026-12-18): what the formula priced on each payment, in the first 12
        // months from commencement and after, so distribution pays the agent exactly that and reads no commission plan.
        // Absent for every other policy, and for a plan issued before policy V49.
        payload.put("commencementDate", policy.getCommencementDate() == null ? null
            : policy.getCommencementDate().toString());
        boolean formulaPlan = "EDUCATION_SAVINGS".equals(policy.getProductCategory())
            && productApi.resolveEducationBasis(policy.getProductVersionId()).education();
        (formulaPlan ? educationTerms.read(policyNumber) : java.util.Optional.<tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView>empty())
            .filter(t -> t.commissionFirstYear() != null)
            .ifPresent(t -> payload.put("educationCommission", Map.of(
                "firstYear", t.commissionFirstYear().toPlainString(),
                "renewal", t.commissionRenewal().toPlainString())));
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyActivated", tenantId, payload));
    }

    @Override
    @Transactional
    public PolicyView applyEndorsement(String policyNumber, EndorsementInput request, String appliedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (!policy.isInForce()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " must be in force to apply an endorsement (current: " + policy.getStatus() + ")");
        }
        Endorsement endorsement = new Endorsement(tenantId, policyNumber, request.endorsementType(), request.effectiveDate(), request.changes(), appliedBy);
        endorsementRepository.save(endorsement);

        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyEndorsed", tenantId,
            Map.of("policyNumber", policyNumber, "endorsementType", request.endorsementType(), "effectiveDate", request.effectiveDate().toString())));
        return toView(policy);
    }

    @Override
    @Transactional
    public void recordCoveredLives(String policyNumber, tz.co.nlolo.lifeplatform.underwriting.api.FuneralApplication application,
                                   String recordedBy) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        if (!coveredLives.isFuneral(policy)) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is not a funeral plan, so it covers no family");
        }
        coveredLives.recordAtIssue(policy, application, recordedBy);
    }

    @Override
    @Transactional
    public void recordEducationTerms(String policyNumber, tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView terms,
                                     String recordedBy) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        if (!productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is not an education-formula plan");
        }
        if (!policyNumber.equals(terms.policyNumber())) {
            throw new IllegalArgumentException("Education terms for " + terms.policyNumber() + " sent to " + policyNumber);
        }
        educationTerms.recordAtIssue(TenantContext.get(), terms, recordedBy);
    }

    @Override
    @Transactional
    public void recordEducationPayoutsRemaining(String policyNumber, int remaining, LocalDate asOf) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (!productApi.resolveEducationBasis(policy.getProductVersionId()).education()) return;
        educationTerms.row(policyNumber).filter(PolicyEducationTerms::paysInstalments).ifPresent(row -> {
            if (!row.recordPayoutsRemaining(remaining, asOf)) return;   // a redelivered payment: already counted
            educationTerms.save(row);
            eventPublisher.publishEvent(DomainEventEnvelope.of("policy.EducationInstalmentPaid", tenantId,
                Map.of("policyNumber", policyNumber, "remaining", remaining, "paidAt", asOf.toString(),
                       "instalmentAmount", Map.of("amount", row.getInstalmentAmount().toPlainString(),
                           "currencyCode", policy.getSumAssuredCurrency()))));
            if (remaining == 0) {
                // The plan is finished now, not at its maturity: the reports stop counting it as owed from here.
                eventPublisher.publishEvent(DomainEventEnvelope.of("policy.EducationPayoutsEnded", tenantId,
                    Map.of("policyNumber", policyNumber, "endedAt", Instant.now().toString())));
            }
        });
    }

    @Override
    @Transactional
    public tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView recordEducationParentDeath(String policyNumber,
            LocalDate dateOfDeath, String recordedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (dateOfDeath == null || dateOfDeath.isAfter(LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")))) {
            throw new InvalidPolicyStateException("Give the date the parent died: today or earlier");
        }
        PolicyEducationTerms row = productApi.resolveEducationBasis(policy.getProductVersionId()).education()
            ? educationTerms.row(policyNumber).filter(PolicyEducationTerms::paysInstalments).orElse(null) : null;
        if (row == null) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " is not an education plan paid in instalments, so there is no parent's death to record here");
        }
        if (!PolicyStatus.MATURED.name().equals(policy.getStatus())) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " has not matured: a death before maturity"
                + " is a death claim, which pays 75% of the target and keeps the education money");
        }
        if (row.getPayoutsRemaining() != null && row.getPayoutsRemaining() == 0) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " has paid all its instalments already");
        }
        if (row.recordParentDeath(dateOfDeath)) {
            educationTerms.save(row);
            eventPublisher.publishEvent(DomainEventEnvelope.of("policy.EducationParentDied", tenantId,
                Map.of("policyNumber", policyNumber, "dateOfDeath", dateOfDeath.toString(), "recordedBy", recordedBy)));
        }
        return row.toView();
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView> educationTerms(String policyNumber) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        // Asked of the product first, so every other policy is answered without touching the education table.
        return productApi.resolveEducationBasis(policy.getProductVersionId()).education()
            ? educationTerms.read(policyNumber) : java.util.Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public List<CoveredLifeView> coveredLives(String policyNumber) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        return coveredLives.isFuneral(policy) ? coveredLives.list(policy) : List.of();
    }

    @Override
    @Transactional
    public CoveredLifeView addCoveredLife(String policyNumber, tz.co.nlolo.lifeplatform.underwriting.api.FuneralApplication.Life life,
                                          String addedBy) {
        return coveredLives.add(individualFuneralPolicyOrThrow(policyNumber), life, addedBy);
    }

    @Override
    @Transactional
    public CoveredLifeView removeCoveredLife(String policyNumber, UUID coveredLifeId, String reason, String removedBy) {
        return coveredLives.remove(individualFuneralPolicyOrThrow(policyNumber), coveredLifeId, reason, removedBy);
    }

    // ---- Group funeral schemes (2026-10-07): families joining, growing, shrinking and leaving ----

    @Override
    @Transactional
    public PolicyMemberView addGroupFuneralFamily(String policyNumber, List<GroupFuneralLifeInput> lives, LocalDate joinedOn,
                                                  String addedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = groupFuneralSchemeOrThrow(policyNumber);
        requireListMayChange(policy);
        LocalDate joining = requireFamiliesMayJoin(policy, joinedOn);
        List<GroupFuneralFamilies.Family> families = GroupFuneralFamilies.families(lives != null ? lives : List.of());
        if (families.size() != 1) {
            throw new InvalidPolicyStateException("Add one family at a time -- one member reference, not " + families.size());
        }
        String planCode = groupFuneralFamilies.planCode(policy);
        groupFuneralFamilies.requireAdmissible(policy.getProductVersionId(), planCode, joining, families);
        FuneralPlan plan = productApi.resolveFuneralPlan(policy.getProductVersionId());
        UUID memberId = groupFuneralFamilies.record(policy, plan, planCode, families.get(0), joining, true, addedBy);
        BigDecimal total = familiesJoined(policy);
        BigDecimal cover = GroupFuneralFamilies.familyCover(plan, planCode, families.get(0));
        PolicyMember member = publishFamilyJoined(policy, memberId, cover, joining, total);
        return toMemberView(member, new GroupBenefitCalculator.Valuation(cover, cover, MemberUnderwritingStatus.WITHIN_FCL),
            null, policy.getSumAssuredCurrency(), joining);
    }

    @Override
    @Transactional
    public GroupFuneralJoiningReport joinGroupFuneralFamilies(String policyNumber, byte[] csv, LocalDate joinedOn,
                                                             String addedBy) {
        Policy policy = groupFuneralSchemeOrThrow(policyNumber);
        requireListMayChange(policy);
        LocalDate joining = requireFamiliesMayJoin(policy, joinedOn);
        var parsed = tz.co.nlolo.lifeplatform.underwriting.api.FuneralScheduleFile.parse(csv);
        // Every problem by the family it names; a row naming no member refuses nothing else.
        Map<String, List<String>> problems = new LinkedHashMap<>();
        List<String> fileProblems = new ArrayList<>();
        for (var p : parsed.problems()) {
            if (p.reference() == null || p.reference().isBlank()) {
                fileProblems.add(p.text());
            } else {
                problems.computeIfAbsent(p.reference().trim(), k -> new ArrayList<>()).add(p.text());
            }
        }
        List<GroupFuneralLifeInput> lives = parsed.lives().stream().map(l -> new GroupFuneralLifeInput(l.memberReference(),
            l.role(), l.fullName(), l.dateOfBirth(), l.sex(), l.idNumber(), l.student(), l.beneficiaryName(),
            l.beneficiaryRelationship(), l.beneficiaryPhone())).toList();
        String planCode = groupFuneralFamilies.planCode(policy);
        FuneralPlan plan = productApi.resolveFuneralPlan(policy.getProductVersionId());
        List<GroupFuneralFamilies.Family> admissible = new ArrayList<>();
        for (GroupFuneralFamilies.Family family : GroupFuneralFamilies.families(lives)) {
            if (problems.containsKey(family.reference())) {
                continue; // a row of it was unreadable: never join a family short of a life
            }
            List<String> found = groupFuneralFamilies.problems(policy, planCode, joining, family);
            if (found.isEmpty()) {
                admissible.add(family);
            } else {
                problems.put(family.reference(), found);
            }
        }
        if (!fileProblems.isEmpty() && parsed.lives().isEmpty()) {
            return new GroupFuneralJoiningReport(List.of(), List.of(), fileProblems); // the header, or no CSV at all
        }
        List<GroupFuneralJoiningReport.Joined> joined = new ArrayList<>();
        Map<UUID, BigDecimal> covers = new LinkedHashMap<>();
        for (GroupFuneralFamilies.Family family : admissible) {
            UUID memberId = groupFuneralFamilies.record(policy, plan, planCode, family, joining, true, addedBy);
            covers.put(memberId, GroupFuneralFamilies.familyCover(plan, planCode, family));
            joined.add(new GroupFuneralJoiningReport.Joined(family.reference(), family.mainMember().fullName(),
                family.lives().size()));
        }
        if (!admissible.isEmpty()) {
            // One restatement for the whole file: the bill moves once, by every family that joined.
            BigDecimal total = familiesJoined(policy);
            covers.forEach((memberId, cover) -> publishFamilyJoined(policy, memberId, cover, joining, total));
        }
        return new GroupFuneralJoiningReport(joined, problems.entrySet().stream()
            .map(e -> new GroupFuneralJoiningReport.Refused(e.getKey(), e.getValue())).toList(), fileProblems);
    }

    /**
     * A scheme on a YEARLY plan (2026-10-08) keeps its members and their families fixed while it is in force: the
     * association pays once for the year and alone is liable for it, so nobody joins, leaves, or is added to or
     * removed from a family mid-year. A death claim still ends that life.
     */
    private void requireListMayChange(Policy policy) {
        if (!policy.isInForce()) {
            return; // the in-force checks that follow say why in their own words
        }
        FuneralPlan plan = productApi.resolveFuneralPlan(policy.getProductVersionId());
        if (plan.groupRatePeriod(groupFuneralFamilies.planCode(policy)) == tz.co.nlolo.lifeplatform.product.api.GroupRatePeriod.YEARLY) {
            throw new InvalidPolicyStateException("Scheme " + policy.getPolicyNumber() + " is on a yearly plan: its "
                + "members and their families are fixed while it is in force, and the association is billed once for "
                + "the year");
        }
    }

    /** The scheme in force, and the joining day: today when null, never in the future or before commencement. */
    private static LocalDate requireFamiliesMayJoin(Policy policy, LocalDate joinedOn) {
        if (!policy.isInForce()) {
            throw new InvalidPolicyStateException("Scheme " + policy.getPolicyNumber()
                + " must be in force to add a member (current: " + policy.getStatus() + ")");
        }
        LocalDate today = LocalDate.now();
        LocalDate joining = joinedOn != null ? joinedOn : today;
        if (joining.isAfter(today)) {
            throw new InvalidPolicyStateException(
                "A member cannot be added with a future join date; record them on the day cover starts");
        }
        if (policy.getCommencementDate() != null && joining.isBefore(policy.getCommencementDate())) {
            throw new InvalidPolicyStateException("A member cannot join before the scheme commenced on "
                + policy.getCommencementDate());
        }
        return joining;
    }

    /** After families joined: the scheme's total restated, and the bill from the next billing date. Returns the total. */
    private BigDecimal familiesJoined(Policy policy) {
        LocalDate today = LocalDate.now();
        policyMemberBenefitRepository.flush();
        BigDecimal total = restateSchemeTotal(policy, TenantContext.get(), today);
        groupFuneralFamilies.restateBill(policy, InstalmentDates.nextAfter(policy.getIssueDate(), policy.getPremiumFrequency(), today));
        policyRepository.save(policy);
        return total;
    }

    /** policy.GroupMemberAdded for a family that joined -- the payload every scheme's joiner carries. */
    private PolicyMember publishFamilyJoined(Policy policy, UUID memberId, BigDecimal cover, LocalDate joining,
                                             BigDecimal total) {
        UUID tenantId = TenantContext.get();
        PolicyMember member = policyMemberRepository.findByPolicyMemberIdAndTenantId(memberId, tenantId).orElseThrow();
        Map<String, Object> memberAdded = new LinkedHashMap<>();
        memberAdded.put("policyNumber", policy.getPolicyNumber());
        memberAdded.put("memberPartyId", null);
        memberAdded.put("memberType", MemberType.FREEFORM.name());
        memberAdded.put("memberName", member.getMemberName());
        memberAdded.put("joinedOn", joining.toString());
        memberAdded.put("coveredAmount", Map.of("amount", cover.toPlainString(), "currencyCode", policy.getSumAssuredCurrency()));
        memberAdded.put("underwritingStatus", MemberUnderwritingStatus.WITHIN_FCL.name());
        memberAdded.put("schemeTotalCovered", Map.of("amount", total.toPlainString(),
            "currencyCode", policy.getSumAssuredCurrency()));
        memberAdded.put("livesCovered", livesCovered(policy, true));
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.GroupMemberAdded", tenantId, memberAdded));
        return member;
    }

    @Override
    @Transactional
    public CoveredLifeView addGroupFuneralLife(String policyNumber, UUID policyMemberId, GroupFuneralLifeInput life,
                                              String addedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = groupFuneralSchemeOrThrow(policyNumber);
        requireListMayChange(policy);
        if (!policy.isInForce()) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber
                + " must be in force to add a life (current: " + policy.getStatus() + ")");
        }
        CoveredLifeView added = groupFuneralFamilies.addLife(policy, policyMemberId, life, LocalDate.now(), addedBy);
        policyMemberBenefitRepository.flush();
        restateSchemeTotal(policy, tenantId, LocalDate.now());
        policyRepository.save(policy);
        return added;
    }

    @Override
    @Transactional
    public CoveredLifeView removeGroupFuneralLife(String policyNumber, UUID coveredLifeId, String reason, String removedBy) {
        Policy policy = groupFuneralSchemeOrThrow(policyNumber);
        requireListMayChange(policy);
        if (!policy.isInForce()) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber
                + " must be in force to remove a life (current: " + policy.getStatus() + ")");
        }
        return groupFuneralFamilies.removeLife(policy, coveredLifeId, LocalDate.now(), removedBy);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GroupFuneralFamilyView> groupFuneralFamilies(String policyNumber) {
        return groupFuneralFamilies.list(groupFuneralSchemeOrThrow(policyNumber));
    }

    private Policy groupFuneralSchemeOrThrow(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = findSchemeOrThrow(policyNumber, tenantId);
        if (scheme.getBenefitBasis() != BenefitBasis.FUNERAL_PLAN) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber + " is not a group funeral scheme, so it has no families");
        }
        return policy;
    }

    /** A family funeral policy sold to one family -- not a group funeral scheme, whose families have their own operations. */
    private Policy individualFuneralPolicyOrThrow(String policyNumber) {
        Policy policy = funeralPolicyOrThrow(policyNumber);
        if (coveredLives.isScheme(policy)) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " is a group funeral scheme; add or remove a life on its member's family instead");
        }
        return policy;
    }

    /**
     * The nightly covered-life sweep's work on one funeral policy (CoveredLifeSweep), inside the sweep's own
     * transaction. Only a policy in force is swept; when its last life has ended it closes as a scheme does
     * when its last member leaves. Runs in the caller's transaction (the sweep's REQUIRES_NEW).
     */
    @Override
    @Transactional
    public void sweepFuneralPolicy(String policyNumber, LocalDate today) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (!"ACTIVE".equals(policy.getStatus()) && !"REINSTATED".equals(policy.getStatus())) {
            return;
        }
        boolean anyLeft = coveredLives.sweep(policy, today);
        if (anyLeft && coveredLives.isScheme(policy)) {
            // A life that ended or aged out took its benefit off its family's cover, and the scheme's total with it.
            if (groupFuneralFamilies.restateCovers(policy, today, "system:covered-life-sweep")) {
                policyMemberBenefitRepository.flush();
                restateSchemeTotal(policy, tenantId, today);
            }
        } else if (!anyLeft) {
            closeAsSurrendered(policy, null, tenantId);
        }
        policyRepository.save(policy);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<FuneralClaimFacts> funeralClaimFacts(String policyNumber, UUID coveredLifeId) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        if (!coveredLives.isFuneral(policy) || coveredLifeId == null) {
            return java.util.Optional.empty();
        }
        if (coveredLives.isScheme(policy)) {
            return java.util.Optional.of(groupFuneralFamilies.claimFacts(policy, coveredLifeId));
        }
        List<UUID> beneficiaries = beneficiaryRepository.findByPolicyNumberAndActiveTrue(policyNumber).stream()
            .map(Beneficiary::getPartyId).filter(java.util.Objects::nonNull).toList();
        return java.util.Optional.of(coveredLives.claimFacts(policy, coveredLifeId, beneficiaries));
    }

    @Override
    @Transactional
    public CoveredLifeView promoteCoveredLife(String policyNumber, UUID coveredLifeId, PromoteMemberRequest identity,
                                              String promotedBy) {
        return coveredLives.promote(funeralPolicyOrThrow(policyNumber), coveredLifeId, identity, promotedBy);
    }

    @Override
    @Transactional
    public UUID takeOverFuneralPolicy(String policyNumber, PromoteMemberRequest identity, String by) {
        Policy policy = individualFuneralPolicyOrThrow(policyNumber);
        UUID partyId = coveredLives.takeOver(policy, identity, by);
        policyRepository.save(policy);
        return partyId;
    }

    private Policy funeralPolicyOrThrow(String policyNumber) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        if (!coveredLives.isFuneral(policy)) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is not a funeral plan, so it covers no family");
        }
        return policy;
    }

    @Override
    public List<BeneficiaryOfView> beneficiaryOf(UUID partyId) {
        return beneficiaryRepository.findActiveBeneficiaryOf(TenantContext.get(), partyId);
    }

    @Override
    @Transactional
    public void replaceBeneficiaries(String policyNumber, List<BeneficiaryInput> beneficiaries, String changedBy) {
        UUID tenantId = TenantContext.get();
        findPolicyOrThrow(policyNumber, tenantId);
        List<Beneficiary> newBeneficiaries = validateAndBuildBeneficiaries(tenantId, policyNumber, beneficiaries);

        List<Beneficiary> existing = beneficiaryRepository.findByPolicyNumberAndActiveTrue(policyNumber);
        existing.forEach(Beneficiary::deactivate);
        beneficiaryRepository.saveAll(existing);
        beneficiaryRepository.saveAll(newBeneficiaries);

        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.BeneficiaryChanged", tenantId,
            Map.of("policyNumber", policyNumber, "changedAt", Instant.now().toString())));
    }

    /**
     * Deliberately NOT @Transactional-write and deliberately event-free: this is the read
     * policyloan's forced-lapse sweep-follow-up calls, and a health check that emitted an event
     * per loan per day would drown every consumer of policy's event stream.
     *
     * <p>findById, not lockByPolicyNumber: the caller compares this against a loan balance and
     * may then lapse the policy, but taking a row lock on policy_account here would hold it
     * across policyloan's own writes for no benefit -- the decision is advisory either way, since
     * cash value can move a millisecond later. lapsePolicy re-reads and guards its own state.
     */
    @Override
    public CashValueView getCashValue(String policyNumber) {
        UUID tenantId = TenantContext.get();
        // findPolicyOrThrow first, so a policy in another tenant answers 404 identically to one
        // that does not exist (the anti-enumeration property every read on this API preserves)
        // rather than leaking existence through a different error on the account lookup.
        findPolicyOrThrow(policyNumber, tenantId);
        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
        return new CashValueView(policyNumber, account.getCashValueAmount(), account.getCashValueCurrency(),
            account.getLoanEncumbranceAmount());
    }

    @Override
    @Transactional(readOnly = true)
    public LoanValueView getLoanValue(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
        BigDecimal percent = productApi.getSnapshotByVersionId(policy.getProductVersionId()).maxLoanToValuePercent();
        BigDecimal reserved = loanValueReservationRepository.sumReservedAmountForPolicy(policyNumber, tenantId);
        // The same sum reserveLoanValue checks against, so what is shown is what a loan is refused or granted on.
        BigDecimal available = account.availableLoanValue(reserved, percent).max(BigDecimal.ZERO);
        BigDecimal limit = account.loanLimit(percent);
        return new LoanValueView(policyNumber, account.getCashValueCurrency(), account.getCashValueAmount(), percent,
            limit, account.getLoanEncumbranceAmount(), reserved, available);
    }

    @Override
    public SurrenderQuoteView quoteSurrenderValue(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Unit-linked (product step 6, plan R11): the units are sold forward at the first price after approval, so
        // there is no figure to quote -- the account here holds nothing, and a zero would read as the value.
        if ("UNIT_LINKED".equals(policy.getProductCategory())) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is unit-linked: its surrender is valued at"
                + " the first fund price after approval, so no value can be quoted now");
        }
        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
        // The version THIS POLICY was sold under, not the one on sale today. A surrender charge is a
        // contractual term: republishing the product with a harsher schedule must not reach back
        // into contracts already written, and reading the active version did exactly that.
        ProductSnapshotView snapshot = productApi.getSnapshotByVersionId(policy.getProductVersionId());

        BigDecimal chargePercent = resolveSurrenderChargePercent(snapshot.surrenderChargeScheduleJson(), policy.getIssueDate());
        BigDecimal charge = account.getCashValueAmount().multiply(chargePercent).divide(new BigDecimal("100"));
        BigDecimal bonusValue = bonusSurrenderValue(policy);
        BigDecimal quotedValue = account.getCashValueAmount().subtract(charge).add(bonusValue);
        Instant quotedAt = Instant.now();

        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.SurrenderValueCalculated", tenantId,
            Map.of("policyNumber", policyNumber,
                   "quotedValue", Map.of("amount", quotedValue.toPlainString(), "currencyCode", account.getCashValueCurrency()),
                   "quotedAt", quotedAt.toString())));

        return new SurrenderQuoteView(policyNumber, quotedValue, account.getCashValueCurrency(), quotedAt, bonusValue);
    }

    /**
     * What attached bonuses add to a surrender (product step 4, Q6): exactly the version's stated
     * basis, never assumed. The surrender CHARGE is not applied to it (plan revision R3): the bonus
     * scale is already the product's statement of what bonuses are worth on surrender. Product is
     * asked first, so a policy on an ordinary version never reads policy_bonus.
     */
    private BigDecimal bonusSurrenderValue(Policy policy) {
        BonusPlan plan = productApi.resolveBonusPlan(policy.getProductVersionId());
        if (!plan.participating() || plan.surrenderBasis() == BonusSurrenderBasis.NONE) {
            return BigDecimal.ZERO;
        }
        BigDecimal attached = policyBonusRepository.findById(policy.getPolicyNumber())
            .map(PolicyBonus::getAttachedBonusAmount).orElse(BigDecimal.ZERO);
        if (attached.signum() == 0) {
            return BigDecimal.ZERO;
        }
        LocalDate start = policy.getCommencementDate() != null ? policy.getCommencementDate() : policy.getIssueDate();
        LocalDate paidToDate = policyValueRepository.findById(policy.getPolicyNumber()).map(PolicyValue::getPaidToDate).orElse(null);
        int completedYears = (paidToDate == null || start == null || paidToDate.isBefore(start))
            ? 0 : Period.between(start, paidToDate).getYears();
        BigDecimal perMille = switch (plan.surrenderBasis()) {
            case OWN_SCALE -> plan.ownScalePerMille(completedYears);
            case SUM_ASSURED_SCALE -> {
                var config = productApi.getCashValueConfig(policy.getProductVersionId());
                yield config.isPresent() && completedYears >= config.get().minYearsForValue()
                    ? productApi.resolveCashValuePerMille(policy.getProductVersionId(), completedYears,
                        ageAtEntryFor(policy, start)).orElse(BigDecimal.ZERO)
                    : BigDecimal.ZERO;
            }
            case NONE -> BigDecimal.ZERO;
        };
        return attached.multiply(perMille).divide(BigDecimal.valueOf(1000), 2, java.math.RoundingMode.HALF_EVEN);
    }

    /**
     * Duration-band -> charge% shape (Global Constraints -- a plan-level decision pending
     * Actuarial confirmation, not a confirmed contractual schedule): a JSON array of
     * {"minMonths": int, "maxMonths": int-or-absent, "chargePercent": number} objects,
     * minMonths inclusive, maxMonths exclusive (absent/null = unbounded). A missing, blank, or
     * unparseable schedule means ZERO charge -- this must never throw out to the caller.
     *
     * <p>Package-private (not private) solely so PolicyApiImplSurrenderChargeTest can exercise
     * this money-affecting band-parsing/percentage logic directly, without a Spring context --
     * mirroring underwriting.SimpleRulesEngineTest's approach to unit-testing pure decision logic.
     */
    BigDecimal resolveSurrenderChargePercent(String scheduleJson, LocalDate issueDate) {
        if (scheduleJson == null || scheduleJson.isBlank() || issueDate == null) {
            return BigDecimal.ZERO;
        }
        try {
            long monthsInForce = Period.between(issueDate, LocalDate.now()).toTotalMonths();
            JsonNode bands = objectMapper.readTree(scheduleJson);
            for (JsonNode band : bands) {
                long minMonths = band.path("minMonths").asLong(0);
                long maxMonths = band.hasNonNull("maxMonths") ? band.path("maxMonths").asLong() : Long.MAX_VALUE;
                if (monthsInForce >= minMonths && monthsInForce < maxMonths) {
                    return new BigDecimal(band.path("chargePercent").asText("0"));
                }
            }
            return BigDecimal.ZERO;
        } catch (Exception e) {
            log.warn("Unparseable surrender_charge_schedule for a policy issued {} -- treating as zero charge", issueDate, e);
            return BigDecimal.ZERO;
        }
    }

    @Override
    public PolicyView getPolicy(String policyNumber) {
        return toView(findPolicyOrThrow(policyNumber, TenantContext.get()));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean inAgentBook(String policyNumber, UUID agentPartyId) {
        UUID agentOfRecord = findPolicyOrThrow(policyNumber, TenantContext.get()).getAgentOfRecordId();
        return agentOfRecord != null && distributionApi.resolveAgentTeam(agentPartyId).contains(agentOfRecord);
    }

    @Override
    public java.util.Optional<UUID> agentIdOf(UUID agentPartyId) {
        return distributionApi.agentIdForParty(agentPartyId);
    }

    @Override
    public Page<PolicyView> searchPolicies(UUID policyholderPartyId, UUID relatedPartyId, PolicyStatus status,
                                            Set<UUID> agentOfRecordIds, String q, Pageable pageable) {
        return searchPolicies(policyholderPartyId, relatedPartyId, status, agentOfRecordIds, q, null, null, pageable);
    }

    @Override
    public Page<PolicyView> searchPolicies(UUID policyholderPartyId, UUID relatedPartyId, PolicyStatus status,
                                            Set<UUID> agentOfRecordIds, String q, UUID productId,
                                            String productCategory, Pageable pageable) {
        UUID tenantId = TenantContext.get();
        String category = productCategory != null && !productCategory.isBlank() ? productCategory.trim() : null;
        Page<Policy> page;
        boolean hasQ = q != null && !q.isBlank();
        // The three no-agent-filter branches stay on the original derived-query methods (unchanged
        // shape, unchanged behaviour) rather than routing everything through the new three-way
        // `search` query for the common (non-agent) case. Critically, the guard here is `!= null`,
        // NOT `!= null && !isEmpty()`: an EMPTY (but non-null) set is a real, security-relevant
        // case -- an agents-realm caller whose resolved team came back empty (its party is not
        // actually an agent in this tenant, an edge case DistributionApi.resolveAgentTeam allows
        // for) must see ZERO policies, not silently fall through to the unfiltered "no agent
        // filter" branches and see the whole tenant. `PolicyRepository.search`'s JPQL handles an
        // empty `IN (...)` collection correctly (matches nothing), so routing there is sufficient.
        //
        // A present q ALSO routes through the wider `search` query, same reasoning: only the
        // truly-unfiltered common case stays on the fast derived-query methods.
        // relatedPartyId joins agentOfRecordIds and q as a reason to route through the wider
        // `search` query: the four derived-query branches below cannot express its three-way
        // OR at all, so a request carrying it MUST NOT fall through to them -- doing so would
        // silently ignore the filter and return the whole tenant's policies to a claims desk
        // asking about one person.
        // A product or category filter routes there too, for the same reason.
        if (agentOfRecordIds != null || hasQ || relatedPartyId != null || productId != null || category != null) {
            page = policyRepository.search(tenantId, policyholderPartyId, relatedPartyId,
                status != null ? status.name() : null,
                agentOfRecordIds, productId, category, hasQ ? q.trim() : null, pageable);
        } else if (policyholderPartyId != null && status != null) {
            page = policyRepository.findByTenantIdAndPolicyholderPartyIdAndStatus(tenantId, policyholderPartyId, status.name(), pageable);
        } else if (policyholderPartyId != null) {
            page = policyRepository.findByTenantIdAndPolicyholderPartyId(tenantId, policyholderPartyId, pageable);
        } else if (status != null) {
            page = policyRepository.findByTenantIdAndStatus(tenantId, status.name(), pageable);
        } else {
            page = policyRepository.findByTenantId(tenantId, pageable);
        }
        return page.map(this::toView);
    }

    @Override
    public Set<String> policyNumbersForProduct(UUID productId, String productCategory) {
        String category = productCategory != null && !productCategory.isBlank() ? productCategory.trim() : null;
        return new java.util.HashSet<>(policyRepository.findPolicyNumbersByProduct(TenantContext.get(), productId, category));
    }

    @Override
    public Set<String> offersAmong(java.util.Collection<String> policyNumbers) {
        if (policyNumbers == null || policyNumbers.isEmpty()) return Set.of();
        return Set.copyOf(policyRepository.findOffersAmong(TenantContext.get(), policyNumbers));
    }

    @Override
    public List<tz.co.nlolo.lifeplatform.policy.api.HeldPolicy> policiesHeldBy(UUID policyholderPartyId) {
        return policyRepository.findHeldBy(TenantContext.get(), policyholderPartyId);
    }

    @Override
    public Set<String> policyNumbersForAgentTeam(UUID callerPartyId) {
        List<UUID> team = distributionApi.resolveAgentTeam(callerPartyId);
        if (team.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(policyRepository.findPolicyNumbersByTenantIdAndAgentOfRecordIdIn(TenantContext.get(), team));
    }

    @Override
    public CoverageStatusView getCoverageStatus(String policyNumber, LocalDate asOf) {
        UUID tenantId = TenantContext.get();
        findPolicyOrThrow(policyNumber, tenantId);
        LocalDate effectiveAsOf = asOf != null ? asOf : LocalDate.now();
        List<CoverageStatusView.ActiveCoverageView> coverages = coverageRepository.findByPolicyNumberAndActiveTrue(policyNumber).stream()
            .filter(c -> !"SURRENDER".equals(c.getBenefitType())) // openapi-policy.yaml's CoverageStatusView enum excludes SURRENDER
            .map(c -> new CoverageStatusView.ActiveCoverageView(BenefitType.valueOf(c.getBenefitType()), c.getSumAssuredAmount(), c.getSumAssuredCurrency()))
            .toList();
        return new CoverageStatusView(policyNumber, effectiveAsOf, coverages);
    }

    @Override
    @Transactional
    public PolicyView reduceUnitLinkedSumAssured(String policyNumber, BigDecimal by, String reason, String appliedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        BigDecimal from = policy.getSumAssuredAmount();
        BigDecimal to = from.subtract(by);
        policy.reduceSumAssuredForWithdrawal(to);
        policyRepository.save(policy);
        // The DEATH coverage moves with it (plan D7): claims value a death from the coverage row.
        for (Coverage coverage : coverageRepository.findByPolicyNumberAndActiveTrue(policyNumber)) {
            if ("DEATH".equals(coverage.getBenefitType())) {
                coverage.restateSumAssured(to);
                coverageRepository.save(coverage);
            }
        }
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"));
        endorsementRepository.save(new Endorsement(tenantId, policyNumber, "UNIT_LINKED_WITHDRAWAL", today,
            Map.of("sumAssuredFrom", from.toPlainString(), "sumAssuredTo", to.toPlainString(), "reason", reason), appliedBy));
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyEndorsed", tenantId,
            Map.of("policyNumber", policyNumber, "endorsementType", "UNIT_LINKED_WITHDRAWAL", "effectiveDate", today.toString())));
        return toView(policy);
    }

    @Override
    public String productCategoryOf(String policyNumber) {
        return findPolicyOrThrow(policyNumber, TenantContext.get()).getProductCategory();
    }

    @Override
    public boolean isPolicyInForce(String policyNumber, LocalDate asOf) {
        // Now genuinely date-bounded: "was this policy on risk on asOf", answered by
        // Policy.wasOnRiskOn. It used to ignore asOf and read today's status, which claims
        // registration relied on and which its own KNOWN GAP comment described -- a death before a
        // lapse, reported after it, was refused, and a death after a term ended was accepted.
        //
        // policyloan passes today and asks "can this policy take a loan"; for a live policy the
        // answer is unchanged, and for a termed policy past its maturity date it is now correctly
        // false -- there is no cover left to lend against.
        // asOf is optional on the in-force endpoint (a bare "is it on risk now"); an absent one
        // means today. wasOnRiskOn(null) is false by contract, so the default is applied here.
        LocalDate day = asOf != null ? asOf : LocalDate.now();
        return findPolicyOrThrow(policyNumber, TenantContext.get()).wasOnRiskOn(day);
    }

    @Override
    @Transactional
    public UUID reserveLoanValue(String policyNumber, BigDecimal amount, String currency, Duration ttl) {
        return reserve(policyNumber, amount, currency, ttl, BigDecimal.ZERO);
    }

    @Override
    @Transactional
    public UUID reserveLoanValue(String policyNumber, BigDecimal amount, String currency, Duration ttl, BigDecimal interestOwed) {
        return reserve(policyNumber, amount, currency, ttl, interestOwed == null ? BigDecimal.ZERO : interestOwed);
    }

    private UUID reserve(String policyNumber, BigDecimal amount, String currency, Duration ttl, BigDecimal interestOwed) {
        // M3 final review, I3. Task 7's Critical (a negative requestedAmount reaching
        // PolicyAccount.increaseEncumbrance, DECREASING loan_encumbrance_amount and thereby
        // RAISING the customer's own available loan value) was closed only at the HTTP
        // boundary, by policyloan.infrastructure.MoneyDto's @DecimalMin("0.01"). This guard
        // closes it at the module boundary instead. PolicyApi is a published @NamedInterface
        // that policyloan already calls and that M5's payment integration is documented to
        // call next; the check below at :~263 is an UPPER bound only
        // (amount.compareTo(available) > 0), which a negative amount passes trivially, so
        // without this line the next non-HTTP caller reintroduces the exploit with no
        // annotation anywhere to protect it. IllegalArgumentException maps to 400
        // VALIDATION_ERROR via GlobalExceptionHandler.handleValidation.
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Reservation amount must be a positive value, was: " + amount);
        }
        UUID tenantId = TenantContext.get();
        // Opportunistic TTL sweep (Module-Architecture-B1; Global Constraints -- a true cross-
        // tenant @Scheduled sweep is architecturally incompatible with this platform's fail-closed
        // RLS design, since a background thread with no TenantContext sees zero rows on every
        // RLS-protected table and there is no tenant-directory table to iterate). Runs inside the
        // CALLER's own TenantContext, so it is RLS-safe and expires only this tenant's stale
        // RESERVED rows for this policy -- self-healing the crash case (reserved, then crashed
        // before confirm/release) on the next real access instead of on a fixed wall-clock timer.
        loanValueReservationRepository.expireStaleReservations(policyNumber, tenantId, Instant.now());
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        PolicyAccount account = policyAccountRepository.lockByPolicyNumber(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));

        // Uses the shared native aggregate query (added at the end of Task 1) rather than
        // pulling every RESERVED row into memory and reducing client-side -- same result,
        // one fewer place computing "sum of currently-RESERVED amounts" for this policy.
        BigDecimal currentlyReserved = loanValueReservationRepository.sumReservedAmountForPolicy(policyNumber, tenantId);
        // Cap the borrowable amount at the product's loan-to-value percent, read from the policy's
        // OWN version (step 1 -- the M3 simplification that ignored it is closed). A null percent
        // means the whole cash value is borrowable.
        BigDecimal ltvPercent = productApi.getSnapshotByVersionId(policy.getProductVersionId()).maxLoanToValuePercent();
        // 0 lends nothing (2026-11-07, the user: each product says how much may be lent).
        if (ltvPercent != null && ltvPercent.signum() == 0) {
            throw new InsufficientLoanValueException("This product does not lend against its value: its maximum loan is 0%");
        }
        // The interest owed on the policy's loans counts too (2026-11-07): the limit is on what the policy owes, and
        // only policyloan knows the interest, so it is handed in and taken off here, under the same lock.
        BigDecimal available = account.availableLoanValue(currentlyReserved, ltvPercent).subtract(interestOwed)
            .max(BigDecimal.ZERO);
        if (amount.compareTo(available) > 0) {
            throw new InsufficientLoanValueException("This policy can borrow at most " + available.toPlainString() + " "
                + currency + " now: " + (ltvPercent == null ? "its whole value"
                : ltvPercent.stripTrailingZeros().toPlainString() + "% of its value") + ", less what it already owes");
        }

        LoanValueReservation reservation = new LoanValueReservation(tenantId, policyNumber, amount, currency, Instant.now().plus(ttl));
        loanValueReservationRepository.save(reservation);
        return reservation.getReservationId();
    }

    @Override
    @Transactional
    public void confirmReservation(UUID reservationId) {
        UUID tenantId = TenantContext.get();
        // Task 3 review fix (Critical finding #1): PESSIMISTIC_WRITE on the reservation row
        // itself, taken BEFORE the status check and BEFORE the policy_account lock below --
        // closes the race where a concurrent opportunistic TTL sweep (reserveLoanValue)
        // flips this same row RESERVED -> EXPIRED between an unlocked read and this method's
        // write. Whichever transaction (this one, or the sweep's status-conditioned UPDATE)
        // gets here first wins and commits; the loser re-evaluates against the now-committed
        // state (the sweep's WHERE status='RESERVED' no longer matches a row this method just
        // confirmed; this method's status check below sees EXPIRED if the sweep won) instead of
        // blindly overwriting it. Lock ordering (reservation row, then policy_account) is
        // unchanged from before this fix and matches reserveLoanValue's sweep-then-account-lock
        // order, so this does not introduce a new deadlock class.
        LoanValueReservation reservation = loanValueReservationRepository.lockByReservationIdAndTenantId(reservationId, tenantId)
            .orElseThrow(() -> new ReservationNotFoundException(reservationId));
        if (!"RESERVED".equals(reservation.getStatus())) {
            // Explicitly rejected, not silently resurrected or made idempotent: a reservation
            // already CONFIRMED, RELEASED, or EXPIRED is a terminal state (see LoanValueReservation's
            // class Javadoc) and a second confirm attempt (e.g. a duplicate policyloan callback)
            // must surface as a clear domain error rather than double-applying the encumbrance
            // increase below.
            throw new InvalidPolicyStateException("Reservation " + reservationId + " is " + reservation.getStatus() + ", not RESERVED -- cannot confirm");
        }
        // Encumbrance updated synchronously here, not via async LoanOriginated consumption --
        // see Global Constraints.
        PolicyAccount account = policyAccountRepository.lockByPolicyNumber(reservation.getPolicyNumber())
            .orElseThrow(() -> new PolicyNotFoundException(reservation.getPolicyNumber()));
        account.increaseEncumbrance(reservation.getAmount());
        policyAccountRepository.save(account);

        reservation.confirm();
        loanValueReservationRepository.save(reservation);
    }

    @Override
    @Transactional
    public void releaseEncumbrance(String policyNumber, BigDecimal amount, String currency) {
        // Called when a disbursement never paid out (M5), and since 2026-11-07 for the principal each
        // repayment pays off: a repaid loan no longer keeps the policy's value pledged.
        UUID tenantId = TenantContext.get();
        // Same lockByPolicyNumber PESSIMISTIC_WRITE discipline confirmReservation uses -- the
        // caller (policyloan.PolicyLoanApiImpl.markDisbursementFailed) already announces its own
        // state change, so nothing is published from here.
        PolicyAccount account = policyAccountRepository.lockByPolicyNumber(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
        account.decreaseEncumbrance(amount);
        policyAccountRepository.save(account);
    }

    @Override
    @Transactional
    public void releaseReservation(UUID reservationId) {
        UUID tenantId = TenantContext.get();
        // Same PESSIMISTIC_WRITE fix as confirmReservation above, for the identical race against
        // the TTL sweep.
        LoanValueReservation reservation = loanValueReservationRepository.lockByReservationIdAndTenantId(reservationId, tenantId)
            .orElseThrow(() -> new ReservationNotFoundException(reservationId));
        if ("CONFIRMED".equals(reservation.getStatus())) {
            throw new InvalidPolicyStateException("Reservation " + reservationId + " is already CONFIRMED -- cannot release a confirmed reservation");
        }
        if ("RESERVED".equals(reservation.getStatus())) {
            reservation.release();
            loanValueReservationRepository.save(reservation);
        }
        // Already RELEASED or EXPIRED -- idempotent no-op (unlike confirmReservation's explicit
        // rejection above), so a caller retrying after a network timeout on a first,
        // actually-successful release -- or racing the TTL sweep to the same terminal outcome --
        // doesn't get a spurious error.
    }

    @Override
    @Transactional
    public void suspendPolicy(String policyNumber, String reason, String suspendedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Deliverable 3 Rev 2 §3's flagged, unresolved "which product categories support
        // SUSPENDED" item, resolved here as a configurable refdata code set (Task 6's
        // db-migrations/refdata/V2) rather than a hardcoded category list.
        List<ReferenceCodeView> eligibleCategories = referenceDataApi.getCodes("POLICY_SUSPENSION_ELIGIBLE_CATEGORIES");
        boolean eligible = eligibleCategories.stream().anyMatch(c -> c.code().equals(policy.getProductCategory()));
        if (!eligible) {
            throw new InvalidPolicyStateException("Product category " + policy.getProductCategory() + " is not eligible for SUSPENDED status");
        }
        policy.suspend(reason);
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicySuspended", tenantId,
            Map.of("policyNumber", policyNumber, "suspendedAt", policy.getSuspendedAt().toString(), "reason", reason)));
    }

    @Override
    @Transactional
    public void resumeSuspendedPolicy(String policyNumber, String resumedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        policy.resume();
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyResumed", tenantId,
            Map.of("policyNumber", policyNumber, "resumedAt", Instant.now().toString())));
    }

    @Override
    @Transactional
    public void lapsePolicy(String policyNumber, String lapsedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        policy.lapse();
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyLapsed", tenantId,
            Map.of("policyNumber", policyNumber, "lapsedAt", policy.getLapsedAt().toString())));
    }

    @Override
    @Transactional
    public boolean lapseExhaustedAccount(String policyNumber, LocalDate exhaustedOn) {
        return lapseExhaustedAccount(policyNumber, exhaustedOn, "ACCOUNT_EXHAUSTED");
    }

    @Override
    @Transactional
    public boolean lapseExhaustedAccount(String policyNumber, LocalDate exhaustedOn, String reason) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (!policy.canLapseOnExhaustion()) {
            return false;
        }
        policy.lapseOnExhaustion();
        policyRepository.save(policy);
        // The same event as an arrears lapse, so billing, benefitpayout and audit react exactly as they
        // already do. The two extra keys are additive and say why.
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyLapsed", tenantId,
            Map.of("policyNumber", policyNumber, "lapsedAt", policy.getLapsedAt().toString(),
                "reason", reason, "exhaustedOn", exhaustedOn.toString())));
        return true;
    }

    @Override
    public boolean isLapsable(String policyNumber) {
        return findPolicyOrThrow(policyNumber, TenantContext.get()).canLapse();
    }

    @Override
    @Transactional
    public void reinstatePolicy(String policyNumber, String reinstatedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Real bug, found by PolicyContractTest's own negative control: getLapsedAt() is null on
        // any non-LAPSED policy, so the window check below must never run before this guard --
        // it used to, and reinstating a never-lapsed (e.g. ACTIVE) policy NPE'd into a bare 500
        // instead of the 409 INVALID_POLICY_STATE Policy.reinstate()'s own guard would have given.
        if (!"LAPSED".equals(policy.getStatus())) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " must be LAPSED to be REINSTATED (current: " + policy.getStatus() + ")");
        }
        int windowMonths = Integer.parseInt(referenceDataApi.getValue("TZ_REINSTATEMENT_WINDOW_MONTHS", "TZ"));
        long monthsSinceLapse = Period.between(policy.getLapsedAt().atZone(CIVIL_ZONE).toLocalDate(), LocalDate.now(CIVIL_ZONE)).toTotalMonths();
        if (monthsSinceLapse > windowMonths) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " lapsed " + monthsSinceLapse
                + " months ago, exceeding the " + windowMonths + "-month reinstatement window (TZ_REINSTATEMENT_WINDOW_MONTHS, a PLACEHOLDER pending B1 sign-off)");
        }
        // A term that has already ended has nothing to revive. Reinstatement brings a lapsed
        // policy back onto risk, and there is no risk to resume once the maturity date has passed
        // -- the policy should be EXPIRED, not reinstated into a window that is over.
        if (policy.getMaturityDate() != null && !LocalDate.now().isBefore(policy.getMaturityDate())) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " reached its maturity date "
                + policy.getMaturityDate() + " and cannot be reinstated into a term that has ended");
        }
        policy.reinstate();
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyReinstated", tenantId,
            Map.of("policyNumber", policyNumber, "reinstatedAt", Instant.now().toString())));
    }

    @Override
    @Transactional
    public PolicyView makePaidUp(String policyNumber, String madePaidUpBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);

        if (vestedPension(policy)) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is a pension in payment; it has no contributions to stop");
        }
        // Product step 6 (plan R9): a unit-linked policy's value is its units, and its cover is paid for from them
        // monthly -- there is no paid-up value to make it into in U1.
        if ("UNIT_LINKED".equals(policy.getProductCategory())) {
            throw new InvalidPolicyStateException("A unit-linked policy has no paid-up or loan value in U1; its value is its units");
        }
        if (productApi.resolveDepositPlan(policy.getProductVersionId()).isDeposit()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " is a fixed-term deposit: it was paid once and has no premiums to stop");
        }

        if (productApi.resolveAccumulationPlan(policy.getProductVersionId()).isAccount()) {
            return makeAccountPaidUp(policy, madePaidUpBy, tenantId);
        }
        var config = productApi.getCashValueConfig(policy.getProductVersionId());
        if (config.isEmpty()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " is not a savings product, so it has no value to make paid-up");
        }
        if (!policy.canMakePaidUp()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " must be ACTIVE, REINSTATED or LAPSED to be made paid-up (current status)");
        }

        LocalDate start = policy.getCommencementDate() != null ? policy.getCommencementDate() : policy.getIssueDate();
        LocalDate paidToDate = policyValueRepository.findById(policyNumber)
            .map(PolicyValue::getPaidToDate).orElse(null);
        int completedYears = (paidToDate == null || start == null || paidToDate.isBefore(start))
            ? 0 : Period.between(start, paidToDate).getYears();
        if (completedYears < config.get().minYearsForValue()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " has only " + completedYears
                + " full years paid; it has no value until " + config.get().minYearsForValue()
                + ", so it cannot be made paid-up");
        }

        BigDecimal originalSumAssured = policy.getSumAssuredAmount();
        BigDecimal paidUpSumAssured = "TABLE".equals(config.get().paidUpBasis())
            ? paidUpFromTable(policy, completedYears, start, originalSumAssured)
            : paidUpProportionate(policy, start, paidToDate, originalSumAssured);

        // The claim pays against the coverage rows, so they carry the reduced figure. An endorsement
        // records the change for audit -- the sanctioned way an individual sum assured moves.
        coverageRepository.findByPolicyNumberAndActiveTrue(policyNumber)
            .forEach(c -> { c.restateSumAssured(paidUpSumAssured); coverageRepository.save(c); });
        endorsementRepository.save(new Endorsement(tenantId, policyNumber, "PAID_UP", LocalDate.now(),
            Map.of("originalSumAssured", originalSumAssured.toPlainString(),
                   "paidUpSumAssured", paidUpSumAssured.toPlainString(),
                   "basis", config.get().paidUpBasis()),
            madePaidUpBy));

        policy.makePaidUp(paidUpSumAssured);
        policyRepository.save(policy);

        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyMadePaidUp", tenantId,
            Map.of("policyNumber", policyNumber,
                   "paidUpSumAssured", Map.of("amount", paidUpSumAssured.toPlainString(),
                        "currencyCode", policy.getSumAssuredCurrency()),
                   // BOTH figures, because the reduction is a PROPORTION and a consumer that has
                   // only the new one cannot work it out -- the aggregate has already overwritten
                   // the old. benefitpayout restates every future payout by exactly this ratio.
                   "originalSumAssured", Map.of("amount", originalSumAssured.toPlainString(),
                        "currencyCode", policy.getSumAssuredCurrency()),
                   "madePaidUpAt", Instant.now().toString())));
        return toView(policy);
    }

    /**
     * Paid-up on an account-valued version (product step 3): premiums stop and the account keeps
     * paying its own fee. There is NO sum-assured reduction -- the account is the value, and it is
     * not reduced by stopping contributions to it.
     *
     * <p>Only from ACTIVE or REINSTATED, though step 1 also admits LAPSED: an account policy lapses
     * only on exhaustion, when its account has closed at zero, so making it paid-up would put cover
     * back on with nothing to pay its fee. The way back for an exhausted account is reinstatement.
     *
     * <p>{@code PolicyMadePaidUp} carries both figures EQUAL, which every consumer already reads
     * correctly: billing stops raising invoices, and benefitpayout's restatement is a ratio of one,
     * which it skips.
     */
    private PolicyView makeAccountPaidUp(Policy policy, String madePaidUpBy, UUID tenantId) {
        String policyNumber = policy.getPolicyNumber();
        if (!"ACTIVE".equals(policy.getStatus()) && !"REINSTATED".equals(policy.getStatus())) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is valued by its account; it can be "
                + "made paid-up only while ACTIVE or REINSTATED. An exhausted account comes back by reinstatement.");
        }
        BigDecimal sumAssured = policy.getSumAssuredAmount();
        endorsementRepository.save(new Endorsement(tenantId, policyNumber, "PAID_UP", LocalDate.now(),
            Map.of("originalSumAssured", sumAssured.toPlainString(),
                   "paidUpSumAssured", sumAssured.toPlainString(),
                   "basis", "ACCOUNT"),
            madePaidUpBy));
        policy.makePaidUp(sumAssured);
        policyRepository.save(policy);
        Map<String, Object> money = Map.of("amount", sumAssured.toPlainString(), "currencyCode", policy.getSumAssuredCurrency());
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyMadePaidUp", tenantId,
            Map.of("policyNumber", policyNumber,
                   "paidUpSumAssured", money,
                   "originalSumAssured", money,
                   "madePaidUpAt", Instant.now().toString())));
        return toView(policy);
    }

    /** Paid-up sum assured on the PROPORTIONATE basis: original x months paid / months payable. */
    private BigDecimal paidUpProportionate(Policy policy, LocalDate start, LocalDate paidToDate, BigDecimal original) {
        Integer payable = policy.getPremiumPayingTermMonths() != null
            ? policy.getPremiumPayingTermMonths() : policy.getPolicyTermMonths();
        if (payable == null || payable <= 0) {
            throw new InvalidPolicyStateException("Policy " + policy.getPolicyNumber()
                + " has no premium-paying term, so a proportionate paid-up value cannot be computed;"
                + " this product needs a paid-up table (TABLE basis)");
        }
        long monthsPaid = start != null && paidToDate != null
            ? Math.max(0, java.time.temporal.ChronoUnit.MONTHS.between(start, paidToDate)) : 0;
        // Cap at the payable term: a policy paid ahead does not become MORE than fully paid-up.
        long capped = Math.min(monthsPaid, payable);
        return original.multiply(BigDecimal.valueOf(capped))
            .divide(BigDecimal.valueOf(payable), 2, java.math.RoundingMode.HALF_UP);
    }

    /** Paid-up sum assured on the TABLE basis: original x paid-up per-mille / 1000 for the year. */
    private BigDecimal paidUpFromTable(Policy policy, int completedYears, LocalDate start, BigDecimal original) {
        Integer ageAtEntry = ageAtEntryFor(policy, start);
        BigDecimal perMille = productApi
            .resolvePaidUpPerMille(policy.getProductVersionId(), completedYears, ageAtEntry)
            .orElseThrow(() -> new InvalidPolicyStateException("Policy " + policy.getPolicyNumber()
                + " uses the TABLE paid-up basis but its version has no paid-up figure for policy year "
                + completedYears));
        return original.multiply(perMille).divide(BigDecimal.valueOf(1000), 2, java.math.RoundingMode.HALF_UP);
    }

    @Override
    @Transactional
    public SurrenderRequestView requestSurrender(String policyNumber, String payeeRef, String requestedBy) {
        if (payeeRef == null || payeeRef.isBlank()) {
            throw new IllegalArgumentException("A surrender needs a payee reference");
        }
        return requestSurrender(policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute.mobileMoney(payeeRef), requestedBy);
    }

    @Override
    @Transactional
    public SurrenderRequestView requestSurrender(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route,
                                                 String requestedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        String payeeRef = route.payee();
        if (!policy.canSurrender()) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " cannot be surrendered from its current status");
        }
        // A deferred annuity (D2): after vesting it is an annuity in payment; before, the version's
        // lock decides (spec Q9) -- in accumulation's words, since it is the same rule.
        if (vestedPension(policy)) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " is a pension in payment; it cannot be surrendered");
        }
        VestingTerms vesting = productApi.resolveAnnuityPlan(policy.getProductVersionId()).vesting();
        if (vesting != null && !Boolean.TRUE.equals(vesting.surrenderBeforeVesting())) {
            throw new InvalidPolicyStateException("This pension cannot be surrendered or withdrawn from before it vests");
        }
        // A term account (2026-10-21): nothing leaves before it matures, in accumulation's words -- the same lock a
        // withdrawal meets there. At maturity the whole balance is paid out and the policy closes, so there is no after.
        if (productApi.resolveAccumulationPlan(policy.getProductVersionId()).isTermAccount()) {
            throw new InvalidPolicyStateException("This account is locked until it matures on " + policy.getMaturityDate());
        }
        if (surrenderRequestRepository.findLive(policyNumber, tenantId).isPresent()) {
            throw new InvalidPolicyStateException("A surrender is already in flight for policy " + policyNumber);
        }

        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));

        // A loan no longer stops a surrender (2026-11-07, decision E7, replacing Q1's "repay it first"): the surrender
        // repays it, and only the rest is paid -- here at approval, or by accumulation for an account. Checked against
        // the quote below.
        if (loanValueReservationRepository.sumReservedAmountForPolicy(policyNumber, tenantId).signum() > 0) {
            throw new InvalidPolicyStateException("A loan reservation is in flight on policy " + policyNumber
                + "; it must resolve before the policy can be surrendered");
        }

        // Unit-linked (product step 6, plan R5/R11): the value is the units, sold FORWARD at the first price after
        // approval, so nothing is quoted -- any figure here would be a price already known. The version's own
        // minimum years apply; the loan checks above already have.
        if ("UNIT_LINKED".equals(policy.getProductCategory())) {
            tz.co.nlolo.lifeplatform.product.api.UnitLinkedPlan unitLinked =
                productApi.resolveUnitLinkedPlan(policy.getProductVersionId());
            LocalDate start = policy.getCommencementDate() != null ? policy.getCommencementDate() : policy.getIssueDate();
            int completedYears = Period.between(start, LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"))).getYears();
            if (completedYears < unitLinked.minimumSurrenderYears()) {
                throw new InvalidPolicyStateException("Policy " + policyNumber + " has no surrender value until "
                    + unitLinked.minimumSurrenderYears() + " years");
            }
            SurrenderRequest unitLinkedRequest = SurrenderRequest.forUnitLinked(tenantId, policyNumber,
                policy.getPremiumCurrency(), payeeRef, requestedBy);
            unitLinkedRequest.payBy(route);
            surrenderRequestRepository.save(unitLinkedRequest);
            return toSurrenderView(unitLinkedRequest);
        }

        // Past the minimum term, and with a value. minYears comes from the policy's own version.
        var config = productApi.getCashValueConfig(policy.getProductVersionId());
        if (config.isPresent()) {
            LocalDate start = policy.getCommencementDate() != null ? policy.getCommencementDate() : policy.getIssueDate();
            LocalDate paidToDate = policyValueRepository.findById(policyNumber).map(PolicyValue::getPaidToDate).orElse(null);
            int completedYears = (paidToDate == null || start == null || paidToDate.isBefore(start))
                ? 0 : Period.between(start, paidToDate).getYears();
            if (completedYears < config.get().minYearsForValue()) {
                throw new InvalidPolicyStateException("Policy " + policyNumber + " has no value until "
                    + config.get().minYearsForValue() + " years, so it cannot be surrendered");
            }
        }
        // A policy whose only surrender value is its bonuses still has one (product step 4).
        BigDecimal bonusValue = bonusSurrenderValue(policy);
        if (account.getCashValueAmount().signum() <= 0 && bonusValue.signum() <= 0) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " has no cash value to surrender");
        }

        // Quote off the policy's OWN version (step 0 D3): cash value less the surrender charge, plus
        // what the version says attached bonuses are worth.
        ProductSnapshotView snapshot = productApi.getSnapshotByVersionId(policy.getProductVersionId());
        BigDecimal chargePercent = resolveSurrenderChargePercent(snapshot.surrenderChargeScheduleJson(), policy.getIssueDate());
        BigDecimal charge = account.getCashValueAmount().multiply(chargePercent).divide(new BigDecimal("100"));
        BigDecimal quoted = account.getCashValueAmount().subtract(charge).add(bonusValue);
        if (quoted.signum() <= 0) {
            throw new InvalidPolicyStateException("Policy " + policyNumber + " has no positive surrender value after charges");
        }
        // The loans are repaid from the value first (E7). Where they take it all, nothing would be paid: said here,
        // rather than approving a surrender that asks the rail for nothing.
        LoanNetting netting = loanNetting();
        BigDecimal owed = netting != null && account.getLoanEncumbranceAmount().signum() > 0
            ? netting.owedOn(policyNumber) : BigDecimal.ZERO;
        if (owed.compareTo(quoted) >= 0) {
            throw new InvalidPolicyStateException("The loans on policy " + policyNumber + " owe " + owed.toPlainString()
                + " " + account.getCashValueCurrency() + ", as much as its surrender value of " + quoted.toPlainString()
                + ": a surrender would pay nothing. Repay part of the loan first");
        }

        SurrenderRequest request = new SurrenderRequest(tenantId, policyNumber, quoted,
            account.getCashValueCurrency(), payeeRef, requestedBy);
        request.payBy(route);
        surrenderRequestRepository.save(request);
        return toSurrenderView(request);
    }

    @Override
    @Transactional
    public SurrenderRequestView approveSurrender(UUID surrenderRequestId, String approvedBy) {
        UUID tenantId = TenantContext.get();
        SurrenderRequest request = surrenderRequestRepository.findBySurrenderRequestIdAndTenantId(surrenderRequestId, tenantId)
            .orElseThrow(() -> new SurrenderRequestNotFoundException(surrenderRequestId));
        Policy policy = findPolicyOrThrow(request.getPolicyNumber(), tenantId);

        // Two-person rule enforced in approve() -- unless the approver holds policies.surrender-approve-own
        // (2026-11-04), a company with one person, recorded; cover stops as of today (Q2).
        if (ownWork.mayActAlone("policies.surrender-approve-own")) request.allowActingAlone();
        request.approve(approvedBy);
        if (request.isActedAlone()) {
            ownWork.record("Surrender approved by its requester", surrenderRequestId.toString(), request.getPolicyNumber(),
                approvedBy);
        }
        policy.surrender(LocalDate.now());
        surrenderRequestRepository.save(request);
        policyRepository.save(policy);

        // Billing stops and regreporting projects the surrender.
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicySurrendered", tenantId,
            Map.of("policyNumber", request.getPolicyNumber(), "surrenderedAt", Instant.now().toString())));
        if ("UNIT_LINKED".equals(policy.getProductCategory())) {
            // Product step 6 (plan R5): unitlinked sells the units at the first price after THIS approval and pays
            // the proceeds under SURRENDER_PAYOUT with the request as the source, so step 1's SurrenderPaymentListener
            // marks it paid unchanged. Policy cannot call unitlinked (a cycle), so it says what it approved, and when.
            eventPublisher.publishEvent(DomainEventEnvelope.of("policy.UnitLinkedSurrenderApproved", tenantId,
                routed(request, Map.of("surrenderRequestId", surrenderRequestId.toString(),
                       "policyNumber", request.getPolicyNumber(),
                       "approvedBy", approvedBy,
                       "approvedAt", Instant.now().toString()))));
        } else if (productApi.resolveAccumulationPlan(policy.getProductVersionId()).isAccount()) {
            // Product step 3 (spec §5.4): an account is valued at approval, with interest to the
            // day, and the payment is accumulation's. Policy cannot call accumulation -- that would be
            // a cycle -- so it says what it approved, with the charge it already resolves.
            ProductSnapshotView snapshot = productApi.getSnapshotByVersionId(policy.getProductVersionId());
            eventPublisher.publishEvent(DomainEventEnvelope.of("policy.AccountSurrenderApproved", tenantId,
                routed(request, Map.of("surrenderRequestId", surrenderRequestId.toString(),
                       "policyNumber", request.getPolicyNumber(),
                       "surrenderChargePercent", resolveSurrenderChargePercent(snapshot.surrenderChargeScheduleJson(),
                           policy.getIssueDate()).toPlainString(),
                       "approvedBy", approvedBy,
                       "approvedAt", Instant.now().toString()))));
        } else {
            // The surrender repays the policy's loans first (2026-11-07, decision E7): the payable is the whole value
            // (grossAmount, C-05), the loans' part clears it (E-03-SURRENDER), and only the rest goes to the rail.
            // Asked only when something is pledged: a surrender is approved once, so there is no retry to answer.
            LoanNetting netting = loanNetting();
            boolean pledged = policyAccountRepository.findById(request.getPolicyNumber())
                .map(a -> a.getLoanEncumbranceAmount().signum() > 0).orElse(false);
            BigDecimal netted = netting == null || !pledged ? BigDecimal.ZERO
                : netting.settleFromPayout(request.getPolicyNumber(), request.getQuotedValueAmount(),
                    request.getQuotedValueCurrency(), LoanNetting.Payout.SURRENDER, surrenderRequestId.toString(),
                    approvedBy).total();
            // The payout, through the disbursement rail. The surrender request id is both the source
            // reference and the idempotency key -- one payout per approval. Every scale-valued
            // surrender, which is every one before product step 3.
            eventPublisher.publishEvent(DomainEventEnvelope.of("policy.SurrenderPayoutRequested", tenantId,
                routed(request, Map.of("surrenderRequestId", surrenderRequestId.toString(),
                       "idempotencyKey", surrenderRequestId.toString(),
                       "policyNumber", request.getPolicyNumber(),
                       "amount", Map.of("amount", request.getQuotedValueAmount().subtract(netted).toPlainString(),
                            "currencyCode", request.getQuotedValueCurrency()),
                       "grossAmount", Map.of("amount", request.getQuotedValueAmount().toPlainString(),
                            "currencyCode", request.getQuotedValueCurrency())))));
        }
        return toSurrenderView(request);
    }

    /** An approval event's facts with the payee and how it is paid (2026-10-28) -- payeeRef, method, bank fields. */
    private static Map<String, Object> routed(SurrenderRequest request, Map<String, Object> facts) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>(request.route().toPayload());
        payload.putAll(facts);
        return payload;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PolicyView> searchMaturing(LocalDate from, LocalDate to, Pageable pageable) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new IllegalArgumentException("A maturities window needs a from date on or before its to date");
        }
        // In force only. A lapsed or surrendered policy has a maturity date on it still, and
        // listing those would overstate the cash finance has to find by every contract that ended
        // early -- which, over a twenty-year endowment book, is a great many of them.
        return policyRepository.findByTenantIdAndMaturityDateBetweenAndStatusIn(TenantContext.get(), from, to,
            List.of("ACTIVE", "REINSTATED", "PAID_UP", "SUSPENDED"), pageable).map(this::toView);
    }

    @Override
    @Transactional
    public void cancelForFreeLook(String policyNumber, String cancelledBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        policy.cancelForFreeLook();
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyCancelledFreeLook", tenantId,
            Map.of("policyNumber", policyNumber,
                   "cancelledAt", Instant.now().toString(),
                   "cancelledBy", cancelledBy)));
    }

    /** The payout succeeded. Marks the request PAID. Idempotent: only an APPROVED request advances. */
    @Override
    @Transactional
    public void markSurrenderPaid(UUID surrenderRequestId, UUID disbursementId, BigDecimal paidAmount) {
        UUID tenantId = TenantContext.get();
        surrenderRequestRepository.findBySurrenderRequestIdAndTenantId(surrenderRequestId, tenantId)
            .filter(r -> "APPROVED".equals(r.getStatus()))
            .ifPresent(r -> {
                r.markPaid(disbursementId);
                surrenderRequestRepository.save(r);
                // A unit-linked surrender has no quoted value (product step 6): unitlinked priced it and books its
                // own payout on unitlinked.PayoutPaid, so posting it here as well would pay it twice in the ledger.
                if (r.getQuotedValueAmount() == null) {
                    return;
                }
                // Published only on the real APPROVED -> PAID transition, so a redelivered payment
                // event cannot post the payout to the ledger twice. finaccounting books it.
                // What left the bank, as the rail reported it: the value less any loan it repaid (E7).
                BigDecimal paid = paidAmount != null ? paidAmount : r.getQuotedValueAmount();
                eventPublisher.publishEvent(DomainEventEnvelope.of("policy.SurrenderPaid", tenantId,
                    Map.of("surrenderRequestId", surrenderRequestId.toString(),
                           "policyNumber", r.getPolicyNumber(),
                           "paidAmount", Map.of("amount", paid.toPlainString(),
                                "currencyCode", r.getQuotedValueCurrency()))));
            });
    }

    /** The payout failed. Marks the request FAILED. Cover stays stopped (Q2): a failed payout does
     *  not restore cover; the surrender can be re-paid with a new idempotency key. */
    @Override
    @Transactional
    public void markSurrenderFailed(UUID surrenderRequestId) {
        UUID tenantId = TenantContext.get();
        surrenderRequestRepository.findBySurrenderRequestIdAndTenantId(surrenderRequestId, tenantId)
            .filter(r -> "APPROVED".equals(r.getStatus()))
            .ifPresent(r -> { r.markFailed(); surrenderRequestRepository.save(r); });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SurrenderRequestView> findLatestSurrenderRequest(String policyNumber) {
        return surrenderRequestRepository
            .findFirstByPolicyNumberAndTenantIdOrderByRequestedAtDesc(policyNumber, TenantContext.get())
            .map(this::toSurrenderView);
    }

    private SurrenderRequestView toSurrenderView(SurrenderRequest r) {
        return new SurrenderRequestView(r.getSurrenderRequestId(), r.getPolicyNumber(), r.getStatus(),
            r.getQuotedValueAmount(), r.getQuotedValueCurrency(), r.getPayeeRef(), r.getRequestedBy(),
            r.getApprovedBy(), r.route());
    }

    @Override
    @Transactional
    public void expirePolicy(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Already EXPIRED (a second drain instance racing the first) returns silently and
        // publishes nothing -- Policy.expire() no-ops, and announcing an expiry that did not
        // happen would terminate a billing schedule twice. The @Version on the aggregate is what
        // makes the winning write exclusive; this suppresses the loser's event.
        if (policy.isClosed()) {
            return;
        }
        // A version that pays at the end of the term MATURES through benefitpayout's drain, which
        // pays the benefit and then closes the policy. Expiring it here would close cover on a
        // contract that is owed money, and EXPIRED is terminal -- the maturity benefit would have
        // nowhere to go. Skipped rather than thrown: the hourly selector offers it again until
        // benefitpayout gets to it, and one unpayable policy must not stop the queue.
        if (productApi.resolvePayoutPlan(policy.getProductVersionId()).hasEndOfTermRow()
                || productApi.resolveDepositPlan(policy.getProductVersionId()).isDeposit()
                // ...and a unit-linked policy's units mature through unitlinked's own run (plan R4): expiring it
                // here would end cover on a contract whose units are still owed to the customer.
                || "UNIT_LINKED".equals(policy.getProductCategory())
                // ...and a term account (2026-10-21) pays its whole balance out through accumulation's maturity run.
                || productApi.resolveAccumulationPlan(policy.getProductVersionId()).isTermAccount()) {
            // ...and a fixed-term deposit matures through accumulation's own run (pay out or
            // reinvest), never by expiry: its money is still on the account.
            return;
        }
        policy.expire(LocalDate.now());
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyExpired", tenantId,
            Map.of("policyNumber", policyNumber,
                   "maturityDate", policy.getMaturityDate().toString(),
                   "expiredAt", Instant.now().toString())));
    }

    @Override
    @Transactional
    public void endAnnuity(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        if (policy.isClosed()) {
            return; // idempotent -- no second event
        }
        policy.endAnnuity();
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.AnnuityEnded", tenantId,
            Map.of("policyNumber", policyNumber, "endedAt", Instant.now().toString())));
    }

    @Override
    @Transactional
    public void recordVesting(String policyNumber, LocalDate vestedOn) {
        UUID tenantId = TenantContext.get();
        findPolicyOrThrow(policyNumber, tenantId);
        if (annuityVestingRepository.existsById(policyNumber)) {
            return; // idempotent -- no second event
        }
        annuityVestingRepository.save(new AnnuityVestingEntity(tenantId, policyNumber, vestedOn));
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.AnnuityVested", tenantId,
            Map.of("policyNumber", policyNumber, "vestedOn", vestedOn.toString())));
    }

    @Override
    @Transactional
    public LocalDate extendPremiumPayingTerm(String policyNumber, LocalDate until) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        LocalDate payingUntil = policy.extendPremiumPayingTerm(until, LocalDate.now(CIVIL_ZONE));
        policyRepository.save(policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PremiumPayingTermRestated", tenantId,
            Map.of("policyNumber", policyNumber, "premiumPayingUntil", payingUntil.toString())));
        return payingUntil;
    }

    /** A deferred annuity that has vested (D2): an annuity in payment, not an account. Product first. */
    private boolean vestedPension(Policy policy) {
        return productApi.resolveAnnuityPlan(policy.getProductVersionId()).deferred()
            && annuityVestingRepository.existsById(policy.getPolicyNumber());
    }

    @Override
    @Transactional
    public void restateAttachedBonus(String policyNumber, BigDecimal total) {
        UUID tenantId = TenantContext.get();
        findPolicyOrThrow(policyNumber, tenantId);
        PolicyBonus projection = policyBonusRepository.findById(policyNumber)
            .orElseGet(() -> new PolicyBonus(policyNumber, tenantId));
        projection.restate(total);
        policyBonusRepository.save(projection);
    }

    @Override
    @Transactional
    public void restateAccountValue(String policyNumber, BigDecimal value) {
        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
        account.restateCashValue(value);
        policyAccountRepository.save(account);
    }

    @Override
    @Transactional
    public void recalculateCashValue(String policyNumber, LocalDate paidToDate) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);

        // Not a savings product: no config, no cash value, nothing to do. This is how a pure-
        // protection policy (every product before this step) stays untouched.
        var config = productApi.getCashValueConfig(policy.getProductVersionId());
        if (config.isEmpty()) {
            return;
        }

        // Record how far premiums are paid, for a savings policy only. paid_to_date is what paid-up
        // reads to compute the proportion of the premium term completed, and it also lets a later
        // read reproduce this cash value without another billing round-trip.
        PolicyValue policyValue = policyValueRepository.findById(policyNumber)
            .orElseGet(() -> new PolicyValue(policyNumber, tenantId, paidToDate));
        policyValue.restatePaidToDate(paidToDate);
        policyValueRepository.save(policyValue);

        PolicyAccount account = policyAccountRepository.findById(policyNumber)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));

        LocalDate start = policy.getCommencementDate() != null ? policy.getCommencementDate() : policy.getIssueDate();
        int completedYears = (paidToDate == null || start == null || paidToDate.isBefore(start))
            ? 0
            : Period.between(start, paidToDate).getYears();

        BigDecimal newCashValue;
        if (completedYears < config.get().minYearsForValue()) {
            // Before the minimum term a savings policy has no value -- the early premiums cover the
            // cost of setting the contract up. Zero, not a table lookup.
            newCashValue = BigDecimal.ZERO;
        } else {
            // Age at entry, for an age-banded scale. Null where the scale is not age-banded, which
            // avoids the party read entirely for the common single-scale table.
            Integer ageAtEntry = ageAtEntryFor(policy, start);
            BigDecimal perMille = productApi
                .resolveCashValuePerMille(policy.getProductVersionId(), completedYears, ageAtEntry)
                .orElse(null);
            if (perMille == null) {
                // A savings version with no row for a year past its minimum is a table gap -- a
                // configuration fault, not a reason to wipe a value already earned. Leave it and say so.
                log.warn("Policy {} reached cash-value year {} but version {} has no cash-value row for it;"
                        + " cash value left unchanged", policyNumber, completedYears, policy.getProductVersionId());
                return;
            }
            newCashValue = policy.getSumAssuredAmount()
                .multiply(perMille)
                .divide(BigDecimal.valueOf(1000), 2, java.math.RoundingMode.HALF_UP);
        }

        account.restateCashValue(newCashValue);
        policyAccountRepository.save(account);
    }

    /** The life assured's age when cover started, or null when it cannot be derived -- an unbanded
     * cash-value scale ignores it, so a missing date of birth does not block valuation. */
    private Integer ageAtEntryFor(Policy policy, LocalDate start) {
        if (start == null) {
            return null;
        }
        UUID lifeId = policy.getLifeAssuredPartyId() != null
            ? policy.getLifeAssuredPartyId() : policy.getPolicyholderPartyId();
        LocalDate dob = partyApi.getPartyDetail(lifeId).dateOfBirth();
        return dob != null ? Period.between(dob, start).getYears() : null;
    }

    @Override
    @Transactional
    public LocalDate restateDepositTerm(String policyNumber, LocalDate commencement, int policyTermMonths) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        LocalDate maturity = policy.restateTerm(commencement, policyTermMonths);
        policyRepository.save(policy);
        return maturity;
    }

    /**
     * An annuity is bought with one payment of its purchase price and pays for life (product step 5):
     * so SINGLE, premium equal to the sum assured (the price), and no term. Product is asked first.
     */
    private void refuseUnlessAValidAnnuity(IssueRequest request) {
        AnnuityPlan plan = productApi.resolveAnnuityPlan(request.productVersionId());
        if (!plan.annuity()) {
            return;
        }
        if (plan.deferred()) {
            refuseUnlessAValidDeferredAnnuity(request);
            return;
        }
        if (!"SINGLE".equals(request.premiumFrequency()) || request.premiumAmount() == null
                || request.sumAssuredAmount() == null || request.premiumAmount().compareTo(request.sumAssuredAmount()) != 0) {
            throw new IllegalArgumentException("An annuity is bought with a single premium equal to its purchase price");
        }
        if (request.policyTermMonths() != null || request.premiumPayingTermMonths() != null) {
            throw new IllegalArgumentException("An annuity has no term; it pays for life");
        }
    }

    /**
     * A deferred annuity (D2) saves to its vesting date and then pays for life, so it has a
     * premium-paying term but no policy term (plan R2), and its sum assured is its contribution (R3).
     */
    private static void refuseUnlessAValidDeferredAnnuity(IssueRequest request) {
        if (request.premiumAmount() == null || request.sumAssuredAmount() == null
                || request.premiumAmount().compareTo(request.sumAssuredAmount()) != 0) {
            throw new IllegalArgumentException("A deferred annuity's sum assured is its contribution: the two must be equal");
        }
        if (request.policyTermMonths() != null) {
            throw new IllegalArgumentException("A deferred annuity has no policy term: it saves to its vesting date and then pays for life");
        }
        if (!"SINGLE".equals(request.premiumFrequency()) && request.premiumPayingTermMonths() == null) {
            throw new IllegalArgumentException("A deferred annuity pays contributions to its vesting date: state the premium-paying term");
        }
    }

    /** A fixed-term deposit is one payment, of the deposit itself, for a term its grid offers (plan §R9). */
    private tz.co.nlolo.lifeplatform.policy.infrastructure.PolicyAccountChargeRepository policyAccountCharges;

    /** Setter-injected so tests that build this class by hand need not supply it (2026-10-09). */
    @org.springframework.beans.factory.annotation.Autowired
    void setPolicyAccountCharges(tz.co.nlolo.lifeplatform.policy.infrastructure.PolicyAccountChargeRepository repository) {
        this.policyAccountCharges = repository;
    }

    /**
     * An account's minimum balance is a floor no withdrawal may cross -- so the first deposit must reach it (2026-10-09,
     * the user's Mkakati test: "starting amount 20,000 ... never drop below 20,000"). A fixed-term deposit has its own
     * band rule and is left to it.
     */
    private void refuseAFirstDepositBelowTheMinimum(IssueRequest request) {
        if (productApi.resolveDepositPlan(request.productVersionId()).isDeposit()) {
            return;
        }
        tz.co.nlolo.lifeplatform.product.api.AccumulationPlan account =
            productApi.resolveAccumulationPlan(request.productVersionId());
        if (!account.isAccount() || account.minimumBalance() == null || account.minimumBalance().signum() <= 0) {
            return;
        }
        if (request.premiumAmount() == null || request.premiumAmount().compareTo(account.minimumBalance()) < 0) {
            throw new IllegalArgumentException("The first deposit must be at least this product's minimum balance of "
                + account.minimumBalance().stripTrailingZeros().toPlainString() + " "
                + (request.premiumCurrency() == null ? "" : request.premiumCurrency()));
        }
    }

    /**
     * A term account (2026-10-21) is issued at the rate its case named, inside the version's band, and over a term --
     * the account locks that rate when it opens and matures when the term ends, so neither may be missing. Read off the
     * case rather than the request: the case is where the rate was agreed, and the account reads it from there too.
     */
    private void refuseUnlessAValidTermAccount(UUID underwritingCaseId, IssueRequest request) {
        tz.co.nlolo.lifeplatform.product.api.AccumulationPlan plan =
            productApi.resolveAccumulationPlan(request.productVersionId());
        if (!plan.isTermAccount()) {
            return;
        }
        if (request.policyTermMonths() == null) {
            throw new IllegalArgumentException("A term account needs a term: it pays out when the term ends");
        }
        BigDecimal rate = underwritingCaseId == null ? null : caseRate(underwritingCaseId).orElse(null);
        if (!plan.offers(rate)) {
            throw new IllegalArgumentException("A term account is issued at the rate its case names, between "
                + plan.minRatePercent().stripTrailingZeros().toPlainString() + "% and "
                + plan.maxRatePercent().stripTrailingZeros().toPlainString() + "%; "
                + (rate == null ? "this case names none" : "this case names " + rate.stripTrailingZeros().toPlainString() + "%"));
        }
    }

    /** The case's rate; empty for a reference that is not an underwriting case (a migrated policy's). */
    private Optional<BigDecimal> caseRate(UUID underwritingCaseId) {
        try {
            return Optional.ofNullable(underwritingApi.getCase(underwritingCaseId).proposedRatePercent());
        } catch (tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingCaseNotFoundException e) {
            return Optional.empty();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BigDecimal> termAccountRate(String policyNumber) {
        Policy policy = findPolicyOrThrow(policyNumber, TenantContext.get());
        if (policy.getUnderwritingCaseId() == null
                || !productApi.resolveAccumulationPlan(policy.getProductVersionId()).isTermAccount()) {
            return Optional.empty();
        }
        return caseRate(policy.getUnderwritingCaseId());
    }

    private void refuseUnlessAValidDeposit(IssueRequest request) {
        DepositPlan deposit = productApi.resolveDepositPlan(request.productVersionId());
        if (!deposit.isDeposit()) {
            return;
        }
        if (!"SINGLE".equals(request.premiumFrequency())) {
            throw new IllegalArgumentException("A fixed-term deposit is paid once: its premium frequency must be SINGLE, not "
                + request.premiumFrequency());
        }
        if (request.premiumAmount() == null || request.sumAssuredAmount() == null
                || request.premiumAmount().compareTo(request.sumAssuredAmount()) != 0) {
            throw new IllegalArgumentException("A fixed-term deposit's premium is the deposit itself, so it must equal the sum assured");
        }
        if (request.policyTermMonths() == null || !deposit.terms().contains(request.policyTermMonths())) {
            throw new IllegalArgumentException("This deposit offers terms of " + deposit.terms() + " months, not "
                + request.policyTermMonths());
        }
        if (deposit.rateFor(request.sumAssuredAmount(), request.policyTermMonths()).isEmpty()) {
            throw new IllegalArgumentException("A deposit of " + request.sumAssuredAmount().stripTrailingZeros().toPlainString()
                + " is below the smallest band this product offers ("
                + deposit.bandStarts().get(0).stripTrailingZeros().toPlainString() + ")");
        }
    }

    @Override
    @Transactional
    public void markMatured(String policyNumber, String maturedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // Either terminal status, not just MATURED (M6 final-review C1, part 2): Policy.mature()
        // now treats an already-SURRENDERED policy as a satisfied post-condition and leaves the
        // status alone, so publishing PolicyMatured for it would announce a transition that did not
        // happen. "Already closed" is the condition that suppresses the event, exactly as "already
        // in MY target status" did before the guards were widened.
        boolean alreadyClosed = policy.isClosed();
        policy.mature();
        policyRepository.save(policy);
        if (alreadyClosed) {
            return; // idempotent on repeat -- no second event
        }
        Map<String, Object> matured = new java.util.HashMap<>(Map.of("policyNumber", policyNumber,
            "maturedAt", Instant.now().toString()));
        // An education plan paid in instalments (Step 4) matures on its first instalment but is not finished: the
        // instalments are still owed. Said on the event, so the IFRS 17 extract and the regulator's returns keep it as
        // in payment until policy.EducationPayoutsEnded, instead of reading "matured" as "ended".
        if (productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
            educationTerms.row(policyNumber).filter(PolicyEducationTerms::paysInstalments).ifPresent(row -> {
                matured.put("inPayment", true);
                matured.put("payoutsRemaining", row.getPayoutsRemaining() != null ? row.getPayoutsRemaining()
                    : row.getInstalmentCount());
                matured.put("instalmentFrequency", row.getInstalmentFrequency());
                matured.put("instalmentAmount", Map.of("amount", row.getInstalmentAmount().toPlainString(),
                    "currencyCode", policy.getSumAssuredCurrency()));
            });
        }
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyMatured", tenantId, Map.copyOf(matured)));
    }

    @Override
    @Transactional(readOnly = true)
    public ClaimableCoverView claimableCover(String policyNumber, UUID policyMemberId, LocalDate asOf,
                                              String benefitType) {
        return claimableCover(policyNumber, policyMemberId, null, asOf, benefitType);
    }

    @Override
    @Transactional(readOnly = true)
    public ClaimableCoverView claimableCover(String policyNumber, UUID policyMemberId, UUID coveredLifeId, LocalDate asOf,
                                              String benefitType) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);

        // A FAMILY: the claim names the covered life, and pays that life's own stored benefit.
        if (coveredLives.isFuneral(policy)) {
            if (policyMemberId != null) {
                throw new InvalidPolicyStateException("Policy " + policyNumber
                    + " is a funeral plan, so a claim on it names a covered life, not a member");
            }
            // A scheme's lapse is claims' date check (was it on risk on the date of death), as an individual policy's is.
            return coveredLives.claimable(policy, coveredLifeId, asOf, benefitType);
        }
        if (coveredLifeId != null) {
            throw new InvalidPolicyStateException("Policy " + policyNumber
                + " is not a funeral plan, so a claim on it cannot name a covered life");
        }

        // Keyed on the scheme ROW, behind a category pre-filter -- see isSchemeCategory
        // for why the pre-filter cannot simply be dropped.
        //
        // The pre-filter used to name GROUP_LIFE alone, which silently excluded
        // CREDIT_LIFE: a credit-life claim fell through to the individual branch, where
        // naming the borrower was REFUSED outright and naming nobody valued the claim
        // from the policy's own coverage row -- which on a scheme is the total of every
        // loan on it. One borrower dying would have paid out the whole book.
        Optional<GroupScheme> scheme = isSchemeCategory(policy.getProductCategory())
            ? groupSchemeRepository.findByPolicyNumberAndTenantId(policyNumber, tenantId)
            : Optional.empty();

        if (scheme.isEmpty()) {
            if (policyMemberId != null) {
                throw new InvalidPolicyStateException("Policy " + policyNumber
                    + " is not a group scheme, so a claim on it cannot name a member");
            }
            // An education plan pays one event (Step 3): once paid, its own claim still reads the cover it was paid on,
            // and any other is refused by name.
            if (productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
                Optional<Coverage> paid = educationTerms.coverAfterEvent(policyNumber, asOf, benefitType);
                if (paid.isPresent()) {
                    return new ClaimableCoverView(paid.get().getSumAssuredAmount(), paid.get().getSumAssuredCurrency(), null);
                }
            }
            // The coverage for THIS benefit, not the policy's single sum assured. Returning the
            // latter is how a critical-illness claim came to be valued at the full death benefit.
            return coverageRepository.findByPolicyNumberAndActiveTrue(policyNumber).stream()
                .filter(c -> c.getBenefitType().equals(benefitType))
                .findFirst()
                .map(c -> new ClaimableCoverView(c.getSumAssuredAmount(), c.getSumAssuredCurrency(), null))
                .orElseThrow(() -> new InvalidPolicyStateException("Policy " + policyNumber
                    + " has no active " + benefitType + " cover to claim against. The product this"
                    + " policy was issued on does not cover it, so there is no amount to pay --"
                    + " paying one anyway is how a product pays for cover it never priced."));
        }
        // The scheme branch below values from the MEMBER SCHEDULE, not from coverage rows, so a
        // non-DEATH claim on a scheme is valued at the member's cover. That is a known limitation
        // carried from before this change rather than a considered design -- group products on
        // this platform author only DEATH.
        if (policyMemberId == null) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber
                + " insures many lives, so a claim on it names a member");
        }

        PolicyMember member = policyMemberRepository
            .findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
            .filter(m -> m.getPolicyNumber().equals(policyNumber))
            .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                + " is not a member of scheme " + policyNumber));

        // Covered ON THE DATE OF EVENT, not covered today. An exited member is a legitimate
        // claimant for an event that happened while they were still on the schedule -- which is
        // exactly why V9 keeps exited rows rather than deleting them.
        if (asOf.isBefore(member.getJoinedOn())
                || (member.getLeftOn() != null && asOf.isAfter(member.getLeftOn()))) {
            throw new InvalidPolicyStateException("Member " + policyMemberId
                + " was not covered on " + asOf + " (covered from " + member.getJoinedOn()
                + (member.getLeftOn() != null ? " to " + member.getLeftOn() : "") + ")");
        }

        // covered_amount, NOT benefit_amount, and NOT re-capped at the free cover limit. The
        // stored covered amount already IS the capped figure where the limit bit --
        // EVIDENCE_REQUIRED and DECLINED both sit at the limit, WITHIN_FCL and ACCEPTED sit at
        // the full benefit. Applying the limit again here would halve an excess an underwriter
        // had granted.
        //
        // findInForce is (memberId, tenantId, asOf, Pageable), newest-effective first; the
        // Pageable is how it takes only the row in force. This is its first caller: the bulk
        // sibling findInForceForMembers backs the member list, while findInForce itself was
        // written for exactly this and has never been invoked.
        BigDecimal covered = policyMemberBenefitRepository
            .findInForce(policyMemberId, tenantId, asOf, PageRequest.of(0, 1))
            .stream().findFirst()
            .map(PolicyMemberBenefit::getCoveredAmount)
            .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                + " has no benefit in force on " + asOf));

        // Credit life, and credit life only: what the lender has LOST is what the borrower
        // still owed on the day, not what they borrowed. Confirmed by the client on
        // 2026-09-22 -- cover falls in a straight line, their example being 1,000,000 over
        // 12 months reducing by 83,333.33 a month.
        //
        // Recomputed here rather than stored: materialising one row per repayment date
        // would be tens of thousands of rows per enrolment file, on a table built for
        // occasional restatement.
        //
        // min, not replace. The stored covered amount is the ceiling -- it already carries
        // the free cover limit where that bit -- and the schedule is the other ceiling.
        // Cover is whichever binds. The lender's own declared balance is a third ceiling
        // and is applied at claim registration, not here.
        if (scheme.get().getBenefitBasis() == BenefitBasis.AMORTISING_LOAN) {
            LoanTerms terms = member.getLoanTerms();
            if (terms == null || scheme.get().getInterestMethod() == null) {
                throw new IllegalStateException("Member " + policyMemberId + " is on an "
                    + "AMORTISING_LOAN scheme with no loan terms; "
                    + "chk_policy_member_loan_complete should have made this impossible");
            }
            BigDecimal loanCover = covered;
            // Whether the year's agreement in force when this loan started covers interest (2026-10-30): a claim then
            // pays the interest on the lender's statement as well as the principal. No agreement, no interest.
            boolean interest = creditLifeAgreements.entityInForce(policyNumber, terms.disbursementDate())
                .map(CreditLifeAgreement::isCoverIncludesInterest).orElse(false);
            covered = AmortisationCalculator
                .outstandingPrincipalAt(terms, scheme.get().getInterestMethod(), asOf)
                .min(covered);
            return new ClaimableCoverView(covered, scheme.get().getCurrency(), policyMemberId, loanCover, interest,
                terms.principalAmount());
        }

        return new ClaimableCoverView(covered, scheme.get().getCurrency(), policyMemberId);
    }

    @Override
    @Transactional
    public void dischargeForSettledClaim(String policyNumber, UUID policyMemberId, LocalDate dateOfEvent,
                                          UUID claimId, String dischargedBy) {
        dischargeForSettledClaim(policyNumber, policyMemberId, null, dateOfEvent, claimId, dischargedBy);
    }

    @Override
    @Transactional
    public void dischargeForSettledClaim(String policyNumber, UUID policyMemberId, UUID coveredLifeId, LocalDate dateOfEvent,
                                          UUID claimId, String dischargedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        // A GROUP FUNERAL SCHEME (2026-10-07): the life ends; a main member's death takes their family off at the end
        // of that month -- the scheme and every other family carry on -- unless the spouse takes the family over.
        if (coveredLives.isScheme(policy)) {
            if (coveredLifeId == null) {
                throw new InvalidPolicyStateException("Claim " + claimId + " on group funeral scheme " + policyNumber
                    + " names no covered life, so there is no life to discharge");
            }
            GroupFuneralFamilies.Discharge discharge =
                groupFuneralFamilies.dischargeDeath(policy, coveredLifeId, dateOfEvent, dischargedBy);
            if (discharge.outcome() == GroupFuneralFamilies.DeathOutcome.MEMBER_LEAVES) {
                LocalDate monthEnd = dateOfEvent.with(java.time.temporal.TemporalAdjusters.lastDayOfMonth());
                exitOneMember(policy, findSchemeOrThrow(policyNumber, tenantId), discharge.policyMemberId(), monthEnd,
                    ExitReason.CLAIM_SETTLED, null, claimId, tenantId);
                if (policy.isInForce()) {
                    groupFuneralFamilies.restateBill(policy, InstalmentDates.nextAfter(policy.getIssueDate(), policy.getPremiumFrequency(), monthEnd));
                }
            } else if (discharge.outcome() != GroupFuneralFamilies.DeathOutcome.ALREADY_DISCHARGED) {
                policyMemberBenefitRepository.flush();
                restateSchemeTotal(policy, tenantId, LocalDate.now());
            }
            policyRepository.save(policy);
            return;
        }
        // A FAMILY IS NOT DISCHARGED BY ONE DEATH either: the named life ends, and only the main member's
        // death can end the policy -- by the version's rule, not by this method's default below.
        if (coveredLives.isFuneral(policy)) {
            if (coveredLifeId == null) {
                throw new InvalidPolicyStateException("Claim " + claimId + " on funeral plan " + policyNumber
                    + " names no covered life, so there is no life to discharge");
            }
            switch (coveredLives.dischargeDeath(policy, coveredLifeId, dateOfEvent)) {
                case POLICY_ENDS -> closeAsSurrendered(policy, claimId, tenantId);
                case FREE_COVER -> eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PremiumsEnded", tenantId,
                    Map.of("policyNumber", policyNumber, "after", dateOfEvent.toString(),
                           "reason", "The main member died on " + dateOfEvent + "; the family is covered free to the next premium date")));
                default -> { /* a dependant ended, a takeover waits, or a redelivery */ }
            }
            policyRepository.save(policy);
            return;
        }
        // AN EDUCATION PLAN IS NOT DISCHARGED BY ITS CLAIM (education formula cover, Step 3). The claim paid 75% of the
        // target; premiums stop -- with any still unpaid from before the event waived (user, 2026-12-17) -- the other
        // covers end (one event is ever paid), and the policy runs on so the education money is still paid at maturity.
        // Closing it here would cancel that maturity.
        if (productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
            if (educationTerms.dischargeForEvent(policyNumber, claimId, dateOfEvent)) {
                eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PremiumsEnded", tenantId,
                    Map.of("policyNumber", policyNumber, "after", dateOfEvent.toString(), "waiveArrears", true,
                           "reason", "The education plan's claim was paid for an event on " + dateOfEvent
                               + "; premiums stop and the education money is still paid at the end of the term")));
            }
            policyRepository.save(policy);
            return;
        }
        // A SCHEME IS NOT DISCHARGED BY ONE MEMBER'S DEATH.
        //
        // Closing a policy here is right because a settled claim has discharged its coverage,
        // and billing must then stop invoicing a contract that no longer covers anybody. Both
        // halves are true of individual life and false of a group scheme: the claim discharged
        // ONE member, the other lives are alive and insured, and the employer still owes premium
        // for them -- so billing continuing is the CORRECT outcome here, not the problem this
        // closure was written to prevent.
        //
        // Without the branch below, one member's settled death claim set the master policy to
        // SURRENDERED and uninsured the entire workforce. Silently, from an AFTER_COMMIT
        // listener, with the claim money already paid. No test covered a claim on a scheme,
        // which is how it survived.
        //
        // BOTH CONDITIONS, and each is here for its own reason.
        //
        // The SCHEME ROW is the real test, and an existing case proves category alone is wrong:
        // terminateForSettledClaimClosesASuspendedPolicy issues a GROUP_LIFE policy through the
        // ordinary issuePolicy path -- GROUP_LIFE being the only category refdata/V2 seeds into
        // POLICY_SUSPENSION_ELIGIBLE_CATEGORIES, so it is that test's only route to a genuinely
        // SUSPENDED policy. It has no group_scheme row and no members. A contract with no member
        // schedule has no member to discharge instead, so it closes like any other.
        //
        // The CATEGORY is the cheap pre-filter, and it is load-bearing rather than an
        // optimisation: it keeps an individual policy from touching policy.group_scheme at all.
        // Almost every policy on the platform is individual, and several test classes that settle
        // claims never apply policy/V9 -- for them the table does not exist, and an unconditional
        // query throws inside an AFTER_COMMIT listener whose only response is to raise
        // POLICY_CLOSURE_FAILED and leave a settled claim's policy open. Found exactly that way.
        Optional<GroupScheme> scheme = isSchemeCategory(policy.getProductCategory())
            ? groupSchemeRepository.findByPolicyNumberAndTenantId(policyNumber, tenantId)
            : Optional.empty();
        if (scheme.isPresent()) {
            dischargeMember(policy, scheme.get(), policyMemberId, dateOfEvent, claimId, tenantId);
            return;
        }
        closeAsSurrendered(policy, claimId, tenantId);
    }

    /**
     * No insured life remains: the contract is discharged and billing must stop invoicing it.
     *
     * <p>Reached from both branches, because it is the same fact either way — an individual
     * policy whose one life died, or a scheme whose LAST life did. Note the difference from the
     * bug this whole change exists to fix: that closed a scheme when ONE OF MANY members died.
     * Closing when the last one does is the mirror of it, not a repeat.
     *
     * @param claimId the claim that discharged the last life, or <b>null</b> when the last loan
     *     simply ended — settled, refinanced, cancelled or written off. Null became possible the
     *     moment {@code exitMember} existed, and the event payload has to be built accordingly:
     *     {@code Map.of} rejects a null value outright.
     */
    private void closeAsSurrendered(Policy policy, UUID claimId, UUID tenantId) {
        // An annuity is NOT closed by a settled death claim (product step 5): a guarantee may still
        // pay the beneficiaries for years, and a joint annuity pays the survivor -- closing it here
        // would make every one of those instalments unpayable. The annuity module ends the policy
        // (endAnnuity) when nothing further is owed. A deferred annuity that has not vested is an
        // account policy, and a death closes it like one (D2 spec Q6).
        AnnuityPlan annuityPlan = productApi.resolveAnnuityPlan(policy.getProductVersionId());
        if (annuityPlan.annuity() && (!annuityPlan.deferred() || vestedPension(policy))) {
            return;
        }
        // Either terminal status, not just SURRENDERED -- same M6 final-review C1 part 2 reasoning
        // as markMatured above (a policy already MATURED stays MATURED, so no PolicySurrendered).
        boolean alreadyClosed = policy.isClosed();
        policy.terminateForSettledClaim();
        policyRepository.save(policy);
        if (alreadyClosed) {
            return; // idempotent on repeat -- no second event
        }
        // claimId is OMITTED rather than sent as null when the last loan merely ended. A
        // consumer reading a null claimId would have to guess whether a claim was paid; an
        // absent key says plainly that none was.
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("policyNumber", policy.getPolicyNumber());
        payload.put("surrenderedAt", Instant.now().toString());
        if (claimId != null) {
            payload.put("claimId", claimId);
        }
        eventPublisher.publishEvent(
            DomainEventEnvelope.of("policy.PolicySurrendered", tenantId, Map.copyOf(payload)));
    }

    /**
     * The group half of {@link #dischargeForSettledClaim}: one life leaves, the contract stays.
     *
     * <p>Dated to the EVENT, not to the payment run. A death in March settled in September means
     * the member stopped being covered in March, and {@code totalCovered} counts only ACTIVE
     * members — so dating the exit to September would have left them in the scheme's sum assured
     * for six months they were not alive.
     */
    @Override
    @Transactional
    public void recordOpenDeathClaim(String policyNumber, UUID policyMemberId, UUID claimId) {
        PolicyMember member = memberOnSchemeOrThrow(policyNumber, policyMemberId);
        // A claim for somebody who has ALREADY left is legitimate -- they died while covered and
        // the claim arrived late, which is why exited rows are kept. There is nothing to mark:
        // no exits file can take them off cover twice, and their exit is already recorded.
        if (MemberStatus.EXITED.name().equals(member.getStatus())) {
            return;
        }
        try {
            member.recordOpenDeathClaim(claimId);
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new InvalidPolicyStateException(e.getMessage());
        }
        policyMemberRepository.save(member);
    }

    @Override
    @Transactional
    public PolicyView changeSchemeAgentOfRecord(String policyNumber, UUID agentOfRecordId, String reason,
                                                String changedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        findSchemeOrThrow(policyNumber, tenantId);
        if (reason == null || reason.isBlank()) {
            throw new InvalidPolicyStateException("Changing who earns commission on a scheme needs a reason");
        }
        UUID previous = policy.getAgentOfRecordId();
        policy.changeAgentOfRecord(ProductCategory.CREDIT_LIFE.name().equals(policy.getProductCategory())
            ? requireLenderAsEarner(agentOfRecordId, policy.getPolicyholderPartyId())
            : requireRealAgent(agentOfRecordId));
        policyRepository.save(policy);

        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("previousAgentOfRecordId", previous);
        payload.put("agentOfRecordId", agentOfRecordId);
        payload.put("reason", reason.strip());
        payload.put("changedBy", changedBy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.AgentOfRecordChanged", tenantId, payload));
        return toView(policy);
    }

    @Override
    @Transactional
    public void clearOpenDeathClaim(String policyNumber, UUID policyMemberId, UUID claimId) {
        PolicyMember member = memberOnSchemeOrThrow(policyNumber, policyMemberId);
        member.clearOpenDeathClaim(claimId);
        policyMemberRepository.save(member);
    }

    private PolicyMember memberOnSchemeOrThrow(String policyNumber, UUID policyMemberId) {
        UUID tenantId = TenantContext.get();
        return policyMemberRepository.findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
            .filter(m -> m.getPolicyNumber().equals(policyNumber))
            .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                + " is not a member of scheme " + policyNumber));
    }

    private void dischargeMember(Policy policy, GroupScheme scheme, UUID policyMemberId,
                                  LocalDate dateOfEvent, UUID claimId, UUID tenantId) {
        exitOneMember(policy, scheme, policyMemberId, dateOfEvent, ExitReason.CLAIM_SETTLED,
            null, claimId, tenantId);
    }

    /**
     * One life leaves, the contract stays -- for any reason, not only a settled claim.
     *
     * <p>The single implementation behind both {@link #dischargeForSettledClaim} and
     * {@link #exitMember}. They differ in who calls them and in the reason recorded; everything
     * that actually happens to the scheme is identical, and two copies of it would be two
     * chances for a scheme's total to disagree with its members.
     *
     * @param claimId null for every reason but CLAIM_SETTLED
     * @return the exited member, or empty when they had already left
     */
    private Optional<PolicyMember> exitOneMember(Policy policy, GroupScheme scheme, UUID policyMemberId,
                                                  LocalDate dateOfEvent, ExitReason reason,
                                                  BigDecimal outstandingBalanceAtExit, UUID claimId,
                                                  UUID tenantId) {
        if (policyMemberId == null) {
            // Cannot happen through the claims path -- registration refuses a memberless claim on
            // a scheme -- but this is a published API and a silent no-op would leave a paid claim
            // with nobody discharged and no trace of why.
            throw new InvalidPolicyStateException("Scheme " + policy.getPolicyNumber()
                + " insures many lives, so taking a life off it names a member");
        }
        if (reason == null) {
            throw new InvalidPolicyStateException(
                "An exit must say why the member stopped being covered");
        }
        PolicyMember member = policyMemberRepository
            .findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
            .filter(m -> m.getPolicyNumber().equals(policy.getPolicyNumber()))
            .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                + " is not a member of scheme " + policy.getPolicyNumber()));

        if (MemberStatus.EXITED.name().equals(member.getStatus())) {
            // Idempotent on redelivery, and equally on a lender resending a corrected exits
            // file. The FIRST exit stands: a repeat must not overwrite when or why they left,
            // and must not subtract their cover from the scheme a second time.
            return Optional.empty();
        }

        try {
            member.exit(dateOfEvent, reason, outstandingBalanceAtExit);
        } catch (IllegalArgumentException e) {
            // A domain guard reported as a domain error, not as a 500.
            throw new InvalidPolicyStateException(e.getMessage());
        }
        policyMemberRepository.save(member);
        // Flush before restating so the total sees the exit. Both inside this transaction: a
        // scheme must never be readable with the member gone and the total still counting them.
        policyMemberBenefitRepository.flush();

        // WAS THAT THE LAST LIFE? If so the scheme covers nobody, and restating its total is not
        // merely wrong but impossible: totalCovered sums only ACTIVE members and returns NULL
        // with none, which restateSumAssured refuses ("an empty scheme is a scheme to close, not
        // one to carry at nil").
        //
        // So it closes, exactly the way an individual policy does when its one life dies --
        // SURRENDERED, and billing stops. That is the same fact stated about a different
        // contract shape, and it is the MIRROR of the bug this method exists to fix rather than
        // a return to it: that one closed a scheme when ONE OF MANY died.
        //
        // The stored sum assured deliberately keeps its last positive value rather than going to
        // zero -- policy_sum_assured_positive forbids zero, and a closed contract keeping the
        // figure it was last insured for is how every other closed policy on this platform reads.
        boolean noLivesRemain = policyMemberRepository.countByTenantIdAndPolicyNumberAndStatus(
            tenantId, policy.getPolicyNumber(), MemberStatus.ACTIVE.name()) == 0;
        BigDecimal total = noLivesRemain
            ? BigDecimal.ZERO
            : restateSchemeTotal(policy, tenantId, LocalDate.now());

        // regreporting consumes this and policy.GroupMemberAdded as of plan 5 (spec 2.14).
        //
        // KEEP schemeTotalCovered IN THIS PAYLOAD. It is not decoration and not a convenience:
        // it is the entire input to that projection, which records the DELTA between this figure
        // and the total it last held. Dropping it, or sending the member's own cover instead,
        // silently stops a regulatory in-force figure from moving.
        //
        // A total of ZERO here means the last member has left, and the projection deliberately
        // ignores it -- closeAsSurrendered below publishes policy.PolicySurrendered, and THAT is
        // what takes the remaining cover out of force. Both acting would remove it twice.
        //
        // The payload carries what a refund needs to be computed WITHOUT reading policy back:
        // the reason (a settled claim earns its premium in full; a repaid loan does not) and
        // the unearned premium itself, which only this module can work out because only this
        // module knows the loan's term and what it was charged.
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("policyNumber", policy.getPolicyNumber());
        payload.put("policyMemberId", policyMemberId);
        payload.put("leftOn", dateOfEvent.toString());
        payload.put("reason", reason.name());
        payload.put("schemeTotalCovered", Map.of("amount", total.toPlainString(),
            "currencyCode", scheme.getCurrency()));
        if (outstandingBalanceAtExit != null) {
            payload.put("outstandingBalanceAtExit", Map.of(
                "amount", outstandingBalanceAtExit.toPlainString(),
                "currencyCode", scheme.getCurrency()));
        }
        addRefundDetail(payload, member, scheme, reason, dateOfEvent, tenantId);
        payload.put("livesCovered", livesCovered(policy, true));

        eventPublisher.publishEvent(
            DomainEventEnvelope.of("policy.GroupMemberExited", tenantId, Map.copyOf(payload)));

        // Published AFTER the exit, and in addition to it, because two things happened: this
        // member left, and the contract then had nobody left to insure. A consumer tracking
        // membership needs the first; billing needs the second.
        if (noLivesRemain) {
            log.info("Scheme {} has no covered lives left after member {} left ({}) -- closing it",
                policy.getPolicyNumber(), policyMemberId, reason);
            closeAsSurrendered(policy, claimId, tenantId);
        }
        return Optional.of(member);
    }

    /**
     * What this borrower is owed back, and which file charged them, on the exit event itself.
     *
     * <p>Computed HERE rather than by billing, because only this module can. The unearned share
     * is a function of the loan's term and the premium that loan was actually charged, and both
     * live on the enrolment row that created the member. Billing would have to reach across a
     * module boundary for two values it has no other use for.
     *
     * <p>Absent — not zero — in three cases, each of which means something different and none
     * of which is an error:
     * <ul>
     *   <li><b>A settled claim.</b> The premium was fully earned the moment the insurer paid.
     *       Refunding would pay the claim and give back the money that funded it.</li>
     *   <li><b>No enrolment row.</b> An opening-schedule member joined at issuance, before any
     *       file existed, so nothing ever charged them. Assuming the lookup succeeds is how a
     *       refund path throws inside an AFTER_COMMIT listener.</li>
     *   <li><b>Nothing unexpired.</b> A loan that ran its full term owes nothing back, and a
     *       zero credit would fail {@code chk} on amount anyway.</li>
     * </ul>
     */
    private void addRefundDetail(Map<String, Object> payload, PolicyMember member,
                                  GroupScheme scheme, ExitReason reason, LocalDate exitDate,
                                  UUID tenantId) {
        if (reason == ExitReason.CLAIM_SETTLED) {
            return;
        }
        LoanTerms terms = member.getLoanTerms();
        if (terms == null) {
            return; // not a credit-life member; nothing was charged per loan
        }
        var enrolmentRow = enrolmentSubmissionRowRepository
            .findByTenantIdAndPolicyMemberId(tenantId, member.getPolicyMemberId());
        if (enrolmentRow.isEmpty() || enrolmentRow.get().getPremiumAmount() == null) {
            return;
        }

        BigDecimal unearned = CreditLifePremium.unearnedAt(
            enrolmentRow.get().getPremiumAmount(), terms.termMonths(),
            terms.disbursementDate(), exitDate);
        if (unearned.signum() <= 0) {
            return;
        }

        payload.put("premiumUnearned", Map.of("amount", unearned.toPlainString(),
            "currencyCode", scheme.getCurrency()));
        // Which FILE charged them, so billing can find the one invoice of eleven that this
        // credit belongs against without guessing by date.
        payload.put("enrolmentSubmissionId", enrolmentRow.get().getSubmissionId());
        // Who the money goes back to when the lender had already paid the file (2026-10-30): billing pays it by bank
        // transfer and may not look a party up, so the lender is named here, as a claim names it.
        policyRepository.findByPolicyNumberAndTenantId(scheme.getPolicyNumber(), tenantId)
            .map(Policy::getPolicyholderPartyId)
            .ifPresent(lender -> payload.put("lenderName", partyApi.getParty(lender).displayName()));
    }

    @Override
    @Transactional
    public PolicyMemberView exitMember(String policyNumber, UUID policyMemberId, LocalDate exitDate,
                                        ExitReason reason, BigDecimal outstandingBalanceAtExit,
                                        String exitedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = groupSchemeRepository
            .findByPolicyNumberAndTenantId(policyNumber, tenantId)
            .orElseThrow(() -> new InvalidPolicyStateException("Policy " + policyNumber
                + " is not a scheme, so it has no members to take off it"));

        // CLAIM_SETTLED is written by dischargeForSettledClaim alone. Allowing it here would
        // let an exits file assert that the insurer paid out -- which suppresses the refund
        // (task 5) and the clawback (task 6) on a loan that was merely repaid.
        if (reason == ExitReason.CLAIM_SETTLED) {
            throw new InvalidPolicyStateException(
                "A member leaves as CLAIM_SETTLED only when a claim is actually settled; use "
                    + "the claim path, or state the reason the loan really ended");
        }

        // A DEATH CLAIM IS IN PROGRESS: the claim decides how this life leaves. An exits file
        // cannot say CLAIM_SETTLED, so a lender reporting the death picks another reason; taking
        // that would exit them wrongly, refund premium a death never earns, and leave the claim's
        // own discharge to find them gone and do nothing -- the wrong record would stand.
        policyMemberRepository.findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
            .filter(m -> m.getOpenDeathClaimId() != null)
            .ifPresent(m -> {
                throw new InvalidPolicyStateException("Member " + policyMemberId + " has a death claim"
                    + " in progress (claim " + m.getOpenDeathClaimId() + "); they leave cover when it"
                    + " settles, dated to the death, not by an exit");
            });

        boolean funeralScheme = scheme.getBenefitBasis() == BenefitBasis.FUNERAL_PLAN;
        if (funeralScheme) {
            requireListMayChange(policy);
            if (exitDate == null) {
                throw new InvalidPolicyStateException("A member leaving a group funeral scheme needs the date they leave");
            }
            // Whole months (group funeral Q6 a): a member who leaves is covered, with their family, to the end of
            // the month they leave in -- the month the association has already paid for.
            exitDate = exitDate.with(java.time.temporal.TemporalAdjusters.lastDayOfMonth());
            groupFuneralFamilies.endFamily(policy, policyMemberId, exitDate.plusDays(1));
        }

        Optional<PolicyMember> exited = exitOneMember(policy, scheme, policyMemberId, exitDate,
            reason, outstandingBalanceAtExit, null, tenantId);
        if (funeralScheme && exited.isPresent() && policy.isInForce()) {
            groupFuneralFamilies.restateBill(policy, InstalmentDates.nextAfter(policy.getIssueDate(), policy.getPremiumFrequency(), exitDate));
            policyRepository.save(policy);
        }

        // Already gone: return them as they are rather than as they would have been. The
        // caller asked for this member to be off the scheme, and they are.
        PolicyMember member = exited.orElseGet(() -> policyMemberRepository
            .findByPolicyMemberIdAndTenantId(policyMemberId, tenantId).orElseThrow());

        log.info("Member {} left scheme {} on {} ({}), recorded by {}",
            policyMemberId, policyNumber, exitDate, reason, exitedBy);
        // Valued as at the exit date, not as at today: an exited member's cover is what it was
        // when they left, and a caller reading this view back is asking what ended, not what
        // the schedule would say now.
        return toMemberView(member, null, scheme.getCurrency(), null);
    }

    @Override
    @Transactional
    public PolicyMemberView promoteMember(String policyNumber, UUID policyMemberId,
                                           PromoteMemberRequest identity, String promotedBy) {
        UUID tenantId = TenantContext.get();
        GroupScheme scheme = groupSchemeRepository
            .findByPolicyNumberAndTenantId(policyNumber, tenantId)
            .orElseThrow(() -> new InvalidPolicyStateException("Policy " + policyNumber
                + " is not a scheme, so it has no members to promote"));

        PolicyMember member = policyMemberRepository
            .findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
            .filter(m -> m.getPolicyNumber().equals(policyNumber))
            .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                + " is not a member of scheme " + policyNumber));

        // Already promoted: return them unchanged. A claim is registered, assessed, possibly
        // reopened and settled, and each of those may reach for a real party -- minting a
        // second person every time somebody touches the claim is the failure this prevents.
        if (member.getMemberType() == MemberType.PARTY) {
            if (member.getPromotedToPartyAt() != null) {
                return toMemberView(member, null, scheme.getCurrency(), null);
            }
            throw new InvalidPolicyStateException("Member " + policyMemberId + " is already a"
                + " registered party and was never a freeform name, so there is nothing to promote");
        }

        if (identity == null || identity.identityDocument() == null
                || !identity.identityDocument().recorded()) {
            // Promoting without a document registers a SECOND unidentified person rather than
            // resolving the one we have -- worse than leaving them freeform, because it looks
            // resolved and is not.
            throw new InvalidPolicyStateException("Promoting member " + policyMemberId
                + " needs an identity document; that is what makes them identifiable, and"
                + " promoting without one just creates a second nameless person");
        }

        // REUSE before register. The borrower may already bank with this lender, and two party
        // rows for one national ID is precisely what ux_party_individual_identity exists to
        // prevent -- registering blind would throw DuplicateIdentityDocumentException and leave
        // the claim stuck with no way to find who it collided with.
        UUID partyId = partyApi.findByIdentityDocument(identity.identityDocument())
            .map(PartyView::partyId)
            .orElseGet(() -> partyApi.registerIndividual(new IndividualRegistration(
                member.getMemberName(), member.getMemberDateOfBirth(), identity.phoneNumber(),
                null, identity.sex(), null, identity.identityDocument(),
                // No client reference: this party is minted from a claim on a freeform scheme
                // member, and the lender's own number for them -- if they have one -- is not on
                // the enrolment file. Inventing one here would reconcile nothing.
                null, null, null, null, null, null), promotedBy).partyId());

        try {
            member.promoteAtClaim(partyId, promotedBy);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new InvalidPolicyStateException(e.getMessage());
        }
        policyMemberRepository.save(member);

        log.info("Member {} on scheme {} promoted to party {} by {}",
            policyMemberId, policyNumber, partyId, promotedBy);
        return toMemberView(member, null, scheme.getCurrency(), null);
    }

    @Override
    @Transactional(readOnly = true)
    public ExclusionPeriodsView exclusionPeriodsFor(String policyNumber, UUID policyMemberId) {
        return exclusionPeriodsFor(policyNumber, policyMemberId, null);
    }

    @Override
    @Transactional(readOnly = true)
    public ExclusionPeriodsView exclusionPeriodsFor(String policyNumber, UUID policyMemberId, UUID coveredLifeId) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        ProductSnapshotView snapshot = productApi.getSnapshotByVersionId(policy.getProductVersionId());
        // A covered life waits from its OWN cover start: a baby added later has a clock of its own.
        if (coveredLifeId != null && coveredLives.isFuneral(policy)) {
            return coveredLives.exclusionPeriods(policy, coveredLifeId,
                snapshot.suicideExclusionMonths(), snapshot.preExistingExclusionMonths());
        }

        // A scheme member went on risk on their OWN join date, which on credit life is the loan
        // disbursement date. That is weeks before the enrolment file reached us, and measuring
        // a window from the file date would shorten every one of them in the lender's favour.
        LocalDate coverStart = null;
        if (policyMemberId != null) {
            coverStart = policyMemberRepository
                .findByPolicyMemberIdAndTenantId(policyMemberId, tenantId)
                .filter(m -> m.getPolicyNumber().equals(policyNumber))
                .map(PolicyMember::getJoinedOn)
                .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                    + " is not a member of " + policyNumber));
        }
        if (coverStart == null) {
            // Individual business: the contract itself is when cover started.
            coverStart = policy.getCommencementDate() != null
                ? policy.getCommencementDate() : policy.getIssueDate();
        }
        return new ExclusionPeriodsView(coverStart,
            snapshot.suicideExclusionMonths(), snapshot.preExistingExclusionMonths());
    }

    private List<Beneficiary> validateAndBuildBeneficiaries(UUID tenantId, String policyNumber, List<BeneficiaryInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        BigDecimal totalShare = BigDecimal.ZERO;
        List<Beneficiary> built = new ArrayList<>();
        for (BeneficiaryInput input : inputs) {
            boolean hasParty = input.partyId() != null;
            boolean hasFreeform = input.freeformDesignee() != null && !input.freeformDesignee().isBlank();
            if (hasParty == hasFreeform) { // both true or both false -- neither is valid
                throw new BeneficiaryValidationException("Each beneficiary must have exactly one of partyId or freeformDesignee, not both or neither");
            }
            if (input.type() == BeneficiaryType.PARTY && !hasParty) {
                throw new BeneficiaryValidationException("Beneficiary type PARTY requires partyId");
            }
            if (input.type() == BeneficiaryType.FREEFORM && !hasFreeform) {
                throw new BeneficiaryValidationException("Beneficiary type FREEFORM requires freeformDesignee");
            }
            totalShare = totalShare.add(input.sharePercent());
            built.add(new Beneficiary(tenantId, policyNumber, input.type().name(), input.partyId(), input.freeformDesignee(),
                input.sharePercent(), input.revocable()));
        }
        if (totalShare.compareTo(new BigDecimal("100")) != 0) {
            throw new BeneficiaryValidationException("Beneficiary shares must sum to 100, got " + totalShare);
        }
        return built;
    }

    // =================================================================================
    // Group business
    // =================================================================================

    @Override
    @Transactional
    public GroupSchemeView issueGroupScheme(IssueGroupSchemeRequest request, String issuedBy) {
        return issueGroupScheme(request, issuedBy, null, null);
    }

    /**
     * What an issuance says about itself (policy V24): the basis and reason when it went round
     * the ordinary path -- a basis was given, or no underwriting case stands behind it -- and the
     * issuer's name. An ordinary decision records neither: its case is its record.
     */
    private static void recordIssuance(Policy policy, IssuanceBasis basis, String reason,
                                       UUID underwritingCaseId, String issuedByName) {
        boolean exceptionRoute = basis != null || underwritingCaseId == null;
        policy.recordIssuance(basis != null ? basis.name() : null, exceptionRoute ? reason : null, issuedByName);
    }

    /**
     * The IFRS 17 sale facts (I2, spec §6): portfolio, bucket and override from the version the policy pins; cohort
     * from the issue year; channel and branch from the case, else the agent, else the platform's defaults --
     * BANCASSURANCE for a lender's credit life or DIRECT, and the head-office branch (refdata HEAD_OFFICE_BRANCH).
     */
    private tz.co.nlolo.lifeplatform.policy.domain.SaleClassification saleClassification(ProductSnapshotView version,
            UUID underwritingCaseId, UUID agentOfRecordId, LocalDate issuedOn) {
        String channel = null;
        String branch = null;
        if (underwritingCaseId != null) {
            try {
                var underwritten = underwritingApi.getCase(underwritingCaseId);
                channel = underwritten.salesChannel();
                branch = underwritten.branchCode();
            } catch (tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingCaseNotFoundException e) {
                // a case id with no case is refused elsewhere; here it only means no sale was recorded
            }
        }
        // The channel says who is paid for the sale (the user, 2026-12-18), so the agent this policy pays decides it: a
        // case recorded before a different agent was named at issue, or a manual issue naming one, keeps its branch but
        // not a channel that disagrees. With no agent paid, an intermediary's channel is not kept -- except BANCASSURANCE
        // on a lender's credit life, which is the lender's sale whether or not it earns.
        if (agentOfRecordId != null) {
            var agent = distributionApi.getAgent(agentOfRecordId);
            channel = agent.salesChannel() != null ? agent.salesChannel().name() : "AGENT";
            if (branch == null) {
                branch = agent.homeBranch();
            }
        } else if ("AGENT".equals(channel) || "BROKER".equals(channel)
                || ("BANCASSURANCE".equals(channel) && version.category() != ProductCategory.CREDIT_LIFE)) {
            channel = null;
        }
        if (channel == null) {
            channel = version.category() == ProductCategory.CREDIT_LIFE ? "BANCASSURANCE" : "DIRECT";
        }
        if (branch == null) {
            branch = headOfficeBranch();
        }
        return new tz.co.nlolo.lifeplatform.policy.domain.SaleClassification(
            version.portfolioCode() != null ? version.portfolioCode().name() : null,
            issuedOn.getYear(),
            version.profitabilityBucket() != null ? version.profitabilityBucket().name() : "REMAINING",
            version.modelOverride() != null ? version.modelOverride().name() : null,
            channel, branch);
    }

    /** The company's head office (organisation settings), else the shared one; null where neither is configured. */
    private String headOfficeBranch() {
        if (organisation != null) {
            String own = organisation.headOfficeBranch();
            if (own != null) return own;
        }
        try {
            return referenceDataApi.getValue("HEAD_OFFICE_BRANCH", "TZ");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** IFRS 17 I2: what finaccounting classifies the contract from (its PolicyClassificationEventListener). */
    private static void putSaleClassification(Map<String, Object> payload, Policy policy) {
        payload.put("portfolioCode", policy.getPortfolioCode());
        payload.put("cohortYear", policy.getCohortYear());
        payload.put("profitabilityBucket", policy.getProfitabilityBucket());
        payload.put("measurementModelOverride", policy.getMeasurementModelOverride());
        payload.put("salesChannel", policy.getSalesChannel());
        payload.put("branchCode", policy.getBranchCode());
    }

    /** The same record, on PolicyIssued -- so the audit log carries it, which it never did. */
    private static void putIssuanceRecord(Map<String, Object> payload, Policy policy, String issuedBy) {
        payload.put("underwritingCaseId", policy.getUnderwritingCaseId());
        payload.put("issuanceBasis", policy.getIssuanceBasis());
        payload.put("issuanceReason", policy.getIssuanceReason());
        payload.put("issuedBy", issuedBy);
        payload.put("issuedByName", policy.getIssuedByName());
    }

    /**
     * Put the paying-end date on a PolicyIssued payload, as an ISO string or null. A HashMap
     * carries the null (unlike {@code Map.of}), so billing reads an absent or null value as "this
     * contract does not end" -- the correct reading for whole life and annually renewable schemes.
     */
    private static void putPremiumPayingUntil(Map<String, Object> payload, Policy policy) {
        LocalDate payingUntil = policy.premiumPayingUntil();
        payload.put("premiumPayingUntil", payingUntil != null ? payingUntil.toString() : null);
        // When the cover ends, so a single premium's invoice can say what it pays for (IFRS 17 I3a: the ledger earns a
        // PAA premium over it). Null where the contract does not term.
        payload.put("maturityDate", policy.getMaturityDate() != null ? policy.getMaturityDate().toString() : null);
        // The day premiums run from: the day cover starts, save for a policy whose cover was already running (see
        // Policy.premiumsFrom). Billing and benefitpayout count premium due dates from it, not from the issue date.
        LocalDate premiumsFrom = policy.premiumsFrom();
        payload.put("premiumsFrom", premiumsFrom != null ? premiumsFrom.toString() : null);
    }

    /**
     * What a credit-life scheme's set-up no longer asks (2026-11-01), filled in. A claim pays the balance on the
     * lender's statement, so how the loans repay values nothing: they are recorded flat and monthly, the shape every
     * real lender file has had. The contract carries no premium of its own -- each accepted file is invoiced -- so it
     * records nil rather than a figure nobody agreed.
     */
    private static IssueGroupSchemeRequest withCreditLifeDefaults(IssueGroupSchemeRequest r) {
        if (r.benefitBasis() != BenefitBasis.AMORTISING_LOAN) return r;
        return new IssueGroupSchemeRequest(r.policyholderPartyId(), r.productId(), r.productVersionId(),
            r.agentOfRecordId(), r.benefitBasis(), r.flatBenefitAmount(), r.salaryMultiple(), r.fclAmount(),
            r.currency(), r.grades(), r.openingSchedule(),
            r.premiumAmount() == null ? BigDecimal.ZERO : r.premiumAmount(),
            r.premiumCurrency() == null ? r.currency() : r.premiumCurrency(),
            r.premiumFrequency() == null ? "SINGLE" : r.premiumFrequency(),
            r.commencementDate(), r.policyTermMonths(), r.reasonForManualIssue(), r.issuanceBasis(),
            r.interestMethod() == null ? InterestMethod.FLAT_RATE : r.interestMethod(),
            r.repaymentFrequency() == null ? RepaymentFrequency.MONTHLY : r.repaymentFrequency(),
            r.premiumRatePercent(), r.premiumBasis());
    }

    @Override
    @Transactional
    public GroupSchemeView issueGroupScheme(IssueGroupSchemeRequest request, String issuedBy,
                                            UUID underwritingCaseId, String issuedByName) {
        UUID tenantId = TenantContext.get();
        request = withCreditLifeDefaults(request);
        // One case, one scheme -- as issuePolicy has always enforced for a single life. A scheme
        // used to record no case at all, so a decided group case could be issued twice and no
        // scheme could be traced back to the decision that put it on risk.
        if (underwritingCaseId != null) {
            policyRepository.findByTenantIdAndUnderwritingCaseId(tenantId, underwritingCaseId)
                .ifPresent(existing -> {
                    throw new PolicyAlreadyIssuedForCaseException(underwritingCaseId, existing.getPolicyNumber());
                });
            // The case must be THIS scheme's: a group case, proposed by this employer, on this
            // product version. Naming any real case would satisfy "there is a case" and prove
            // nothing about this contract.
            var underwritten = underwritingApi.getCase(underwritingCaseId);
            if (!underwritten.groupScheme()
                    || !request.policyholderPartyId().equals(underwritten.applicantPartyId())
                    || !request.productVersionId().equals(underwritten.productVersionId())) {
                throw new InvalidPolicyStateException("Underwriting case " + underwritingCaseId
                    + " is not a group proposal by this employer on this product version, so it cannot"
                    + " stand behind this scheme");
            }
        }
        partyApi.getParty(request.policyholderPartyId()); // the employer must exist
        ProductSnapshotView snapshot = productApi.getActiveSnapshot(request.productId(), LocalDate.now());
        // Without a category check a scheme could be hung off a term-life product, and
        // every reader downstream that branches on category -- reserving, reporting,
        // commission -- would treat 500 lives as one.
        //
        // The category and the basis must also AGREE, in both directions. They are two
        // statements about the same contract: the category is what the product was
        // priced and filed as, the basis is how each member is valued. A credit-life
        // product on a flat basis would insure every borrower for the same amount
        // regardless of what they borrowed; a loan basis on an employer product would be
        // loan cover nobody priced.
        ProductCategory category = snapshot.category();
        boolean loanBasis = request.benefitBasis() == BenefitBasis.AMORTISING_LOAN;

        if (category != ProductCategory.GROUP_LIFE && category != ProductCategory.CREDIT_LIFE) {
            throw new InvalidPolicyStateException(
                "A group scheme needs a GROUP_LIFE or CREDIT_LIFE product; this one is " + category);
        }
        if (category == ProductCategory.CREDIT_LIFE && !loanBasis) {
            throw new InvalidPolicyStateException(
                "A credit-life scheme must use the AMORTISING_LOAN basis; its members are loans, "
                    + "and " + request.benefitBasis() + " would value them from the scheme instead");
        }
        if (category == ProductCategory.GROUP_LIFE && loanBasis) {
            throw new InvalidPolicyStateException(
                "The AMORTISING_LOAN basis needs a CREDIT_LIFE product; loan cover on an "
                    + "employer product is cover nobody priced");
        }
        if (!loanBasis && (request.interestMethod() != null || request.repaymentFrequency() != null
                || request.premiumRatePercent() != null || request.premiumBasis() != null)) {
            throw new InvalidPolicyStateException(
                "An interest method, a repayment cadence and a premium rate belong only on a "
                    + "credit-life scheme");
        }
        // No rate is required any more (2026-11-01): a loan is priced only on the lender's yearly agreement, so a scheme
        // states none at set-up. One that does state a rate must still say what it means, because a rate alone does
        // not -- and a scheme set up before agreements is read with both.
        if (loanBasis && (request.premiumRatePercent() == null) != (request.premiumBasis() == null)) {
            throw new InvalidPolicyStateException(
                "A credit-life scheme's rate and how it is charged come together: give both or neither");
        }
        if (!loanBasis && request.premiumAmount() == null) {
            throw new InvalidPolicyStateException("A scheme's premium is required");
        }
        // Checked here and not only in the GroupScheme constructor because the consequence is
        // in a different module: billing reacts to PolicyIssued by generating a schedule and a
        // year of invoices from whatever frequency the policy carries. A credit-life scheme
        // issued ANNUALLY -- which every fixture used to pass -- billed the lender for a premium
        // nobody agreed, on top of the per-file premium they actually owe.
        if (loanBasis && !"SINGLE".equals(request.premiumFrequency())) {
            throw new InvalidPolicyStateException(
                "A credit-life scheme is paid by a single premium per accepted enrolment file, not "
                    + request.premiumFrequency() + "; a cycle here would bill the master policy for "
                    + "premium the contract never asked for");
        }

        LocalDate today = LocalDate.now();
        LocalDate commencement = request.commencementDate() != null ? request.commencementDate() : today;
        if (commencement.isAfter(today)) {
            throw new InvalidPolicyStateException(
                "A scheme cannot commence in the future yet: its sum assured is the total of its members' "
                    + "cover, and until commencement that total would be nil while the contract said otherwise");
        }

        List<MemberInput> schedule = request.openingSchedule() != null ? request.openingSchedule() : List.of();
        /*
         * AN EMPLOYER SCHEME CANNOT BE EMPTY; A LENDER'S BOOK CAN.
         *
         * The rule was global and it was written for the employer case, where it is right: the
         * schedule of employees IS the contract, agreed and signed as a whole, and a scheme
         * insuring nobody for nothing is not a policy.
         *
         * Credit life is the opposite shape. The contract is an agreement with a lender -- the
         * rate, the free cover limit, the interest method -- and it exists BEFORE any borrower
         * does; the book arrives monthly by file and never stops arriving. Forcing one borrower in
         * at set-up made somebody type a life they then met again on the member roll without
         * recognising them, which is how "the roll has three names and I uploaded two" happens.
         *
         * Nothing downstream needs the member. A sum assured of zero is permitted by
         * chk_policy_sum_assured_non_negative, totalCovered coalesces to zero for a scheme with no
         * members, and a credit-life scheme raises no invoice at issuance anyway -- billing returns
         * early on SINGLE, because the premium arrives file by file.
         */
        if (schedule.isEmpty() && request.benefitBasis() != BenefitBasis.AMORTISING_LOAN) {
            throw new InvalidPolicyStateException(
                "A scheme must be issued with at least one member: its sum assured is the total of its "
                    + "members' cover, and a scheme insuring nobody has none");
        }

        Map<String, BigDecimal> gradeTable = gradeTableFor(request.benefitBasis(), request.grades());

        // Value EVERYBODY before writing anything. A 400-row schedule with one bad row
        // must not leave 399 members and a scheme priced for them behind -- and the
        // valuation is where a bad row shows up, since it is the only step that reads
        // each member's own numbers.
        List<ValuedMember> valued = new ArrayList<>(schedule.size());
        Set<UUID> seen = new HashSet<>();
        for (MemberInput input : schedule) {
            requireValidDesignation(input);
            // Only PARTY rows can collide by party id. Two FREEFORM rows may legitimately
            // share a name -- a father and a son, or two dependants of one household --
            // and credit life keys its members on the loan account number instead.
            if (input.memberType() == MemberType.PARTY && !seen.add(input.memberPartyId())) {
                // ux_policy_member_active would catch this as a constraint violation. Here
                // it arrives as a sentence naming the duplicate, which is what somebody
                // fixing a spreadsheet needs.
                throw new InvalidPolicyStateException(
                    "Party " + input.memberPartyId() + " appears twice on the opening schedule");
            }
            valued.add(new ValuedMember(input,
                valueMember(request.benefitBasis(), request.flatBenefitAmount(), request.salaryMultiple(),
                    request.fclAmount(), gradeTable, input)));
        }

        BigDecimal total = valued.stream()
            .map(v -> v.valuation().coveredAmount())
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        // GRP- rather than POL-: a scheme is visibly a scheme to whoever reads the number
        // off a call. Same placeholder generation strategy as issuePolicy, and the same
        // flag applies -- no sequence generator is wired here yet.
        String policyNumber = "GRP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        // ON CREDIT LIFE THE AGENT IS WHO WAS CHOSEN, never whoever registered the lender.
        // agentOfRecordFor lets the policyholder's registering agent win over the caller -- right
        // for individual business, where the introducing agent earns the sale -- but a lender is
        // a corporate client somebody typed in once, and the commission belongs to the LENDER
        // (spec 2.8). That rule is how an individual agent came to sit on GRP-B6CE9639 and would
        // have taken every file's commission, had any plan existed.
        UUID agentOfRecordId = category == ProductCategory.CREDIT_LIFE
            ? requireLenderAsEarner(request.agentOfRecordId(), request.policyholderPartyId())
            : agentOfRecordFor(request.policyholderPartyId(), request.agentOfRecordId());

        Policy policy = new Policy(policyNumber, tenantId, request.policyholderPartyId(), request.productId(),
            request.productVersionId(), snapshot.category().name(),
            agentOfRecordId,
            total, request.currency(), request.premiumAmount(), request.premiumCurrency(),
            request.premiumFrequency(), underwritingCaseId, issuedBy);
        policy.applyTerm(commencement, request.policyTermMonths(), null);
        // Deliberately no recordLifeAssured: migration V8. An employer is not a life
        // assured, and the lives are the schedule below.
        policy.recordIssuedOn(today);
        recordIssuance(policy, request.issuanceBasis(), request.reasonForManualIssue(), underwritingCaseId, issuedByName);
        // IFRS 17 I2: a scheme is classified at sale like any contract; its members are inside it.
        policy.classifyAtSale(saleClassification(productApi.getSnapshotByVersionId(request.productVersionId()),
            underwritingCaseId, agentOfRecordId, today));
        // AN OFFER, not cover, unless the basis already carries cover. Identical to
        // issuePolicy: a scheme is a contract an employer accepts by paying for it, and the
        // first cleared premium is that acceptance.
        //
        // This REVERSES build5 §2.6, which said "group schemes stay outside
        // offer-and-acceptance ... so it goes on risk at issuance as it always has". That was
        // written when POST /group-schemes was the only way a scheme could exist: with no
        // underwriting pipeline behind it, waiting for a premium would have meant nobody was
        // ever covered. Group business is proposed, assessed and decided now, so the last step
        // is the same one individual business takes.
        //
        // activateOnFirstPremium needs NO change: it activates any PROPOSED policy, and
        // billing still raises the employer's schedule off PolicyIssued exactly as before.
        //
        // A CREDIT-LIFE SCHEME IS ALWAYS IN FORCE ON SET-UP (2026-11-02, the user). It has no first premium to wait
        // for -- each accepted file is invoiced -- and no borrower is covered until a file is accepted, behind the
        // yearly agreement and a second person. Asking an underwriter why it is in force only ever recorded a
        // "migration" for lenders nobody migrated, or left a scheme stuck as an offer nothing could accept.
        boolean startsCoverNow = request.benefitBasis() == BenefitBasis.AMORTISING_LOAN
            || (request.issuanceBasis() != null && request.issuanceBasis().startsCoverImmediately());
        if (startsCoverNow) {
            policy.activate();
        }
        policyRepository.save(policy);

        policyAccountRepository.save(new PolicyAccount(policyNumber, tenantId, BigDecimal.ZERO, request.currency()));
        // Deliberately NOT per-benefit. A scheme's claimable cover derives from its member
        // schedule -- claimableCover branches on the scheme before it looks at coverage at all --
        // so per-benefit rows here would be decorative.
        coverageRepository.save(new Coverage(tenantId, policyNumber, BenefitType.DEATH.name(), total, request.currency()));

        groupSchemeRepository.save(new GroupScheme(policyNumber, tenantId, request.benefitBasis(),
            request.flatBenefitAmount(), request.salaryMultiple(), request.fclAmount(),
            request.currency(), request.interestMethod(), request.repaymentFrequency(),
            request.premiumRatePercent(), request.premiumBasis(), issuedBy));
        if (request.benefitBasis() == BenefitBasis.GRADED) {
            request.grades().forEach(g -> groupSchemeGradeRepository.save(
                new GroupSchemeGrade(tenantId, policyNumber, g.gradeCode(), g.benefitAmount())));
        }

        for (ValuedMember v : valued) {
            // On a loan basis the cover start is the disbursement date and is NOT the
            // caller's to choose; on every other basis it defaults to commencement.
            LocalDate joinedOn = requireLoanMatchesBasis(
                request.benefitBasis(), v.input(), commencement, today);
            if (joinedOn.isAfter(today)) {
                throw new InvalidPolicyStateException(
                    "Member " + describe(v.input()) + " cannot join in the future");
            }
            // addMember has always refused this; the opening schedule never did. The gap
            // did not matter while joinedOn defaulted to commencement, and matters now:
            // a credit-life file carries real disbursement dates, and a loan paid out
            // before this scheme existed is risk the contract never priced.
            if (joinedOn.isBefore(commencement)) {
                throw new InvalidPolicyStateException("Member " + describe(v.input())
                    + " cannot join on " + joinedOn + ", before the scheme commenced on "
                    + commencement);
            }
            requireEligible(policyNumber, snapshot.eligibility(), v.input(), joinedOn);
            persistMember(tenantId, policyNumber, v.input(), v.valuation(), joinedOn, issuedBy);
        }

        // The same payload issuePolicy emits, because a scheme needs everything an
        // individual policy needs downstream: billing raises the employer's invoice
        // schedule from it, distribution accrues the broker's commission, and
        // regreporting writes the policy_dimension row the regulator's return reads. A
        // group policy that skipped this would be invisible to all three.
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("policyholderPartyId", request.policyholderPartyId());
        payload.put("productId", request.productId());
        payload.put("productVersionId", request.productVersionId());
        payload.put("sumAssured", Map.of("amount", total.toPlainString(), "currencyCode", request.currency()));
        payload.put("issueDate", policy.getIssueDate().toString());
        payload.put("premium", Map.of("amount", request.premiumAmount().toPlainString(), "currencyCode", request.premiumCurrency()));
        payload.put("premiumFrequency", request.premiumFrequency());
        // The RESOLVED agent, off the policy, not the raw request value -- see issuePolicy's
        // own note on why the two must not disagree.
        payload.put("agentOfRecordId", policy.getAgentOfRecordId());
        // PROPOSED for an ordinary scheme, ACTIVE for a basis that already carries cover --
        // no longer always the same value, which is why it was already reading the policy's
        // own status rather than the literal the comment here used to claim.
        //
        // Load-bearing downstream: communication's offerMade branches on exactly this key, so
        // an employer now receives the offer message and its deadline. That is the point.
        payload.put("status", policy.getStatus());
        // Load-bearing for billing, and NOT simply "is this a group scheme" -- that was the
        // first version of this flag and it was wrong. Only a loan-basis scheme is billed per
        // accepted enrolment file; `chk_group_scheme_rate_iff_loan_basis` is the proof, tying
        // AMORTISING_LOAN to the premium rate the file is charged at. An employer or family
        // scheme carries an AGREED premium on the policy, so it is billed from the policy like
        // any other contract -- and if that premium is SINGLE, it is one charge at inception.
        //
        // Keyed on "is it enrolment-billed" rather than the basis name for the reason billing
        // already documents: billing has no business knowing what credit life is.
        payload.put("premiumPerEnrolment", request.benefitBasis() == BenefitBasis.AMORTISING_LOAN);
        // See the individual issue path: null on a scheme with no term (credit-life masters, an
        // annually renewable group scheme), a date on a fixed-term one so billing stops at term end.
        putPremiumPayingUntil(payload, policy);
        putIssuanceRecord(payload, policy, issuedBy);
        putSaleClassification(payload, policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyIssued", tenantId, payload));
        // IFRS 17 I2: the case's channel and branch are the policy's now; the case may no longer change them.
        if (policy.getUnderwritingCaseId() != null) {
            underwritingApi.lockSale(policy.getUnderwritingCaseId());
        }

        // Both events together for an immediate-cover issuance, exactly as issuePolicy does.
        //
        // THIS WAS MISSING. issueGroupScheme called policy.activate() above and published only
        // PolicyIssued, so a scheme whose basis starts cover went ACTIVE in silence. Nothing
        // downstream that keys off activation ever heard about it -- and distribution keys its
        // whole existence off PolicyActivated, so NO GROUP SCHEME HAS EVER ACCRUED COMMISSION
        // for its agent of record. Employer schemes as much as credit-life ones: the projection
        // row was never written, so handlePolicyLapsed also logged "pre-M7 policy, nothing to
        // claw back" and meant it.
        //
        // It survived because no test asked what an agent earned on a group scheme. The
        // individual path has had this line since M7.
        if (startsCoverNow) {
            publishPolicyActivated(policyNumber, tenantId, policy, false);
        }

        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.GroupSchemeIssued", tenantId, Map.of(
            "policyNumber", policyNumber,
            "benefitBasis", request.benefitBasis().name(),
            "memberCount", valued.size(),
            "totalCovered", Map.of("amount", total.toPlainString(), "currencyCode", request.currency()))));

        // Read back through the derived path rather than returning the figure just
        // computed, so what issuance answers with is exactly what the scheme page will
        // show. If the two ever disagree, the caller sees it immediately instead of a
        // week later on a reconciliation.
        policyMemberBenefitRepository.flush();
        return getGroupScheme(policyNumber);
    }

    @Override
    @Transactional
    public GroupSchemeView issueGroupFuneralScheme(IssueGroupFuneralSchemeRequest request, String issuedBy,
                                                   UUID underwritingCaseId, String issuedByName) {
        UUID tenantId = TenantContext.get();
        if (underwritingCaseId != null) {
            policyRepository.findByTenantIdAndUnderwritingCaseId(tenantId, underwritingCaseId)
                .ifPresent(existing -> {
                    throw new PolicyAlreadyIssuedForCaseException(underwritingCaseId, existing.getPolicyNumber());
                });
            var underwritten = underwritingApi.getCase(underwritingCaseId);
            if (!underwritten.groupScheme()
                    || !request.policyholderPartyId().equals(underwritten.applicantPartyId())
                    || !request.productVersionId().equals(underwritten.productVersionId())) {
                throw new InvalidPolicyStateException("Underwriting case " + underwritingCaseId
                    + " is not a group proposal by this association on this product version, so it cannot"
                    + " stand behind this scheme");
            }
        }
        partyApi.getParty(request.policyholderPartyId()); // the association must exist
        ProductSnapshotView snapshot = productApi.getActiveSnapshot(request.productId(), LocalDate.now());
        if (snapshot.category() != ProductCategory.FUNERAL) {
            throw new InvalidPolicyStateException(
                "A group funeral scheme needs a FUNERAL product; this one is " + snapshot.category());
        }
        FuneralPlan plan = productApi.resolveFuneralPlan(request.productVersionId());
        if (!plan.soldAs().group()) {
            throw new InvalidPolicyStateException("This product is not sold to group schemes");
        }
        String planCode = request.planCode();
        BigDecimal rate = plan.groupMonthlyRate(planCode).orElseThrow(() -> new InvalidPolicyStateException(
            "Plan " + planCode + " has no group rate, so a scheme on it cannot be billed"));

        LocalDate today = LocalDate.now();
        LocalDate commencement = request.commencementDate() != null ? request.commencementDate() : today;
        if (commencement.isAfter(today)) {
            throw new InvalidPolicyStateException(
                "A scheme cannot commence in the future yet: its sum assured is the total of its families' cover");
        }
        List<GroupFuneralFamilies.Family> families =
            GroupFuneralFamilies.families(request.lives() != null ? request.lives() : List.of());
        if (families.isEmpty()) {
            // A scheme with nobody on it can never go on cover: its premium is the families times the rate, so the
            // association's first premium -- the acceptance -- would be nil.
            throw new InvalidPolicyStateException(
                "A group funeral scheme must be issued with at least one family: its premium is "
                    + rate.toPlainString() + " per member, and a scheme of nobody owes nothing");
        }
        // Every family checked before anything is written: one bad family refuses the whole schedule.
        groupFuneralFamilies.requireAdmissible(request.productVersionId(), planCode, commencement, families);

        BigDecimal total = families.stream().map(f -> GroupFuneralFamilies.familyCover(plan, planCode, f))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        // The bill (R3): the plan's group rate for every main member, per the plan's period -- monthly, or once a
        // year on a yearly plan (2026-10-08), whose member list is then fixed while the scheme is in force.
        BigDecimal premium = rate.multiply(BigDecimal.valueOf(families.size())).setScale(2, java.math.RoundingMode.HALF_UP);
        String frequency = plan.groupRatePeriod(planCode).premiumFrequency();

        String policyNumber = "GRP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        UUID agentOfRecordId = agentOfRecordFor(request.policyholderPartyId(), request.agentOfRecordId());
        Policy policy = new Policy(policyNumber, tenantId, request.policyholderPartyId(), request.productId(),
            request.productVersionId(), snapshot.category().name(), agentOfRecordId,
            total, request.currency(), premium, request.currency(), frequency, underwritingCaseId, issuedBy);
        policy.applyTerm(commencement, request.policyTermMonths(), null);
        policy.recordIssuedOn(today);
        recordIssuance(policy, null, request.reasonForManualIssue(), underwritingCaseId, issuedByName);
        policy.classifyAtSale(saleClassification(productApi.getSnapshotByVersionId(request.productVersionId()),
            underwritingCaseId, agentOfRecordId, today));
        // An offer until the association's first premium clears, as every scheme is.
        policyRepository.save(policy);

        policyAccountRepository.save(new PolicyAccount(policyNumber, tenantId, BigDecimal.ZERO, request.currency()));
        coverageRepository.save(new Coverage(tenantId, policyNumber, BenefitType.DEATH.name(), total, request.currency()));
        groupSchemeRepository.save(new GroupScheme(policyNumber, tenantId, BenefitBasis.FUNERAL_PLAN,
            null, null, null, request.currency(), issuedBy));
        groupFuneralFamilies.recordPlan(policyNumber, planCode);
        for (GroupFuneralFamilies.Family family : families) {
            groupFuneralFamilies.record(policy, plan, planCode, family, commencement, false, issuedBy);
        }

        // The payload every scheme emits: billing raises the association's monthly schedule from it, distribution
        // and regreporting record the contract. Billed from the policy's premium, never per enrolment.
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("policyholderPartyId", request.policyholderPartyId());
        payload.put("productId", request.productId());
        payload.put("productVersionId", request.productVersionId());
        payload.put("sumAssured", Map.of("amount", total.toPlainString(), "currencyCode", request.currency()));
        payload.put("issueDate", policy.getIssueDate().toString());
        payload.put("premium", Map.of("amount", premium.toPlainString(), "currencyCode", request.currency()));
        payload.put("premiumFrequency", frequency);
        payload.put("agentOfRecordId", policy.getAgentOfRecordId());
        payload.put("status", policy.getStatus());
        payload.put("premiumPerEnrolment", false);
        putPremiumPayingUntil(payload, policy);
        putIssuanceRecord(payload, policy, issuedBy);
        putSaleClassification(payload, policy);
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PolicyIssued", tenantId, payload));
        if (policy.getUnderwritingCaseId() != null) {
            underwritingApi.lockSale(policy.getUnderwritingCaseId());
        }
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.GroupSchemeIssued", tenantId, Map.of(
            "policyNumber", policyNumber,
            "benefitBasis", BenefitBasis.FUNERAL_PLAN.name(),
            "memberCount", families.size(),
            "totalCovered", Map.of("amount", total.toPlainString(), "currencyCode", request.currency()))));

        policyMemberBenefitRepository.flush();
        return getGroupScheme(policyNumber);
    }

    @Override
    public GroupSchemeView getGroupScheme(String policyNumber) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = findSchemeOrThrow(policyNumber, tenantId);

        long activeMembers = policyMemberRepository
            .countByTenantIdAndPolicyNumberAndStatus(tenantId, policyNumber, MemberStatus.ACTIVE.name());
        long awaitingEvidence = policyMemberRepository
            .countByTenantIdAndPolicyNumberAndStatusAndUnderwritingStatus(tenantId, policyNumber,
                MemberStatus.ACTIVE.name(), MemberUnderwritingStatus.EVIDENCE_REQUIRED);
        BigDecimal totalCovered = policyMemberBenefitRepository
            .totalCovered(tenantId, policyNumber, LocalDate.now());

        List<GroupSchemeGradeView> grades = groupSchemeGradeRepository
            .findByTenantIdAndPolicyNumberOrderByGradeCode(tenantId, policyNumber).stream()
            .map(g -> new GroupSchemeGradeView(g.getGradeCode(), g.getBenefitAmount()))
            .toList();

        return new GroupSchemeView(policyNumber, policy.getPolicyholderPartyId(),
            PolicyStatus.valueOf(policy.getStatus()), policy.getCommencementDate(),
            policy.getPolicyTermMonths(), scheme.getBenefitBasis(), scheme.getFlatBenefitAmount(),
            scheme.getSalaryMultiple(), scheme.getFclAmount(), scheme.getCurrency(),
            activeMembers, totalCovered, awaitingEvidence, grades);
    }

    @Override
    public Page<PolicyMemberView> listMembers(String policyNumber, MemberStatus status, String q,
                                               Pageable pageable) {
        UUID tenantId = TenantContext.get();
        findPolicyOrThrow(policyNumber, tenantId);
        findSchemeOrThrow(policyNumber, tenantId);

        String currency = findSchemeOrThrow(policyNumber, tenantId).getCurrency();

        /*
         * The name search, resolved across the module boundary: a member row carries a
         * party id and no name, so the party module answers "which parties are called
         * something like this" and the roll is filtered on the ids it returns.
         *
         * The empty result is handled HERE rather than in the query. An empty set means
         * "no party has that name", which for this roll means no member matches -- but an
         * empty collection in a SQL `IN` is a syntax error, and a null one would mean the
         * opposite ("no name filter") and return the entire schedule for a search that
         * matched nobody. Same hazard the benefit lookup below already guards.
         */
        // Lower-cased and %-wrapped HERE, not in the query: a null parameter inside a
        // lower() or concat() is untypeable by Postgres and fails every listing, not just
        // the searches. See PolicyMemberRepository.findMembers.
        String nameQuery = (q != null && !q.isBlank())
            ? "%" + q.trim().toLowerCase() + "%" : null;
        Set<UUID> nameMatches = null;
        if (nameQuery != null) {
            nameMatches = partyApi.partyIdsMatchingName(q.trim());
            if (nameMatches.isEmpty()) {
                // Deliberately NOT an early empty page any more. "No party has that name"
                // no longer means "no member matches": a freeform member holds its own
                // name and no party module knows it exists. Null instead, so the query's
                // party half is skipped and the freeform half still runs.
                nameMatches = null;
            }
        }

        Page<PolicyMember> members = policyMemberRepository.findMembers(
            tenantId, policyNumber, status != null ? status.name() : null, nameMatches,
            nameQuery, pageable);
        if (members.isEmpty()) {
            // Short-circuit rather than pass an empty list to an IN clause, which is a
            // Postgres syntax error rather than an empty result.
            return members.map(m -> toMemberView(m, null, currency, null));
        }

        // One query for the whole page. Resolving each member's benefit individually
        // would be 25 round trips to draw a page and 500 to draw the schedule.
        Map<UUID, PolicyMemberBenefitRepository.InForceBenefitRow> benefits =
            policyMemberBenefitRepository.findInForceForMembers(tenantId,
                    members.getContent().stream().map(PolicyMember::getPolicyMemberId).toList(),
                    LocalDate.now())
                .stream()
                .collect(Collectors.toMap(
                    PolicyMemberBenefitRepository.InForceBenefitRow::getPolicyMemberId, r -> r));

        /*
         * WHICH FILE EACH BORROWER ARRIVED ON, in one more query for the whole page.
         *
         * The question this answers came from somebody counting: "the roll has three names and I
         * uploaded two." It had three because one was typed at set-up, and nothing on the roll
         * told the two apart. It is also the operational version of the same question, which is
         * what a lender asks in a dispute -- on which file did you put this borrower on cover?
         */
        List<UUID> memberIds = members.getContent().stream()
            .map(PolicyMember::getPolicyMemberId).toList();
        Map<UUID, EnrolmentSubmissionRowRepository.MemberArrival> arrivals =
            enrolmentSubmissionRowRepository.findArrivalsForMembers(tenantId, memberIds).stream()
                .collect(Collectors.toMap(
                    EnrolmentSubmissionRowRepository.MemberArrival::getPolicyMemberId, a -> a,
                    // A member can appear on more than one submission row only if a file was
                    // withdrawn and re-sent; the accepted one is what put them on cover, and
                    // either row names the same file, so the first is as good as the last.
                    (first, second) -> first));

        return members.map(m -> toMemberView(m, benefits.get(m.getPolicyMemberId()), currency,
            arrivals.get(m.getPolicyMemberId())));
    }

    @Override
    @Transactional(readOnly = true)
    public PolicyMemberView getMember(String policyNumber, UUID policyMemberId) {
        UUID tenantId = TenantContext.get();
        String currency = findSchemeOrThrow(policyNumber, tenantId).getCurrency();
        PolicyMember member = memberOnSchemeOrThrow(policyNumber, policyMemberId);
        // The same two lookups listMembers makes for a page, for a page of one -- so a member read
        // here and the same member read on the roll cannot disagree.
        PolicyMemberBenefitRepository.InForceBenefitRow benefit = policyMemberBenefitRepository
            .findInForceForMembers(tenantId, List.of(policyMemberId), LocalDate.now())
            .stream().findFirst().orElse(null);
        EnrolmentSubmissionRowRepository.MemberArrival arrival = enrolmentSubmissionRowRepository
            .findArrivalsForMembers(tenantId, List.of(policyMemberId)).stream().findFirst().orElse(null);
        return toMemberView(member, benefit, currency, arrival);
    }

    @Override
    @Transactional
    public PolicyMemberView addMember(String policyNumber, MemberInput member, String addedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = findSchemeOrThrow(policyNumber, tenantId);
        if (scheme.getBenefitBasis() == BenefitBasis.FUNERAL_PLAN) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber
                + " is a group funeral scheme: a member joins with their family, on the family's plan benefits");
        }
        if (!policy.isInForce()) {
            throw new InvalidPolicyStateException("Scheme " + policyNumber
                + " must be in force to add a member (current: " + policy.getStatus() + ")");
        }
        requireValidDesignation(member);
        if (member.memberType() == MemberType.PARTY) {
            partyApi.getParty(member.memberPartyId());
            if (policyMemberRepository.existsByTenantIdAndPolicyNumberAndMemberPartyIdAndStatus(
                    tenantId, policyNumber, member.memberPartyId(), MemberStatus.ACTIVE.name())) {
                throw new InvalidPolicyStateException("That person is already an active member of scheme " + policyNumber);
            }
        }
        // A FREEFORM member on an EMPLOYER scheme gets no duplicate check, deliberately.
        // A name is not an identity: a scheme legitimately covers a father and a son who
        // share one, and a household of dependants may share a surname and a birth year.
        // Refusing the second would leave a real life uninsured to enforce a uniqueness
        // the data cannot support.
        //
        // A credit-life member is different, and has to be: the lender supplies no
        // identifier, so a resubmitted file would otherwise enrol everybody twice. The
        // loan itself is the identity -- who, born when, borrowed how much, on what day.
        // Two loans to one person on the same day for the same amount are indistinguishable
        // under it, which is possible but rare, and it fails in the safe direction: a
        // refusal the lender can query, never silent double cover.
        if (scheme.getBenefitBasis() == BenefitBasis.AMORTISING_LOAN
                && member.memberType() == MemberType.FREEFORM
                && member.loanTerms() != null
                && policyMemberRepository.existsMatchingLoan(tenantId, policyNumber,
                    member.memberName(), member.memberDateOfBirth(),
                    member.loanTerms().disbursementDate(),
                    member.loanTerms().principalAmount())) {
            throw new InvalidPolicyStateException(member.memberName()
                + " already has an active loan of "
                + member.loanTerms().principalAmount().toPlainString()
                + " disbursed on " + member.loanTerms().disbursementDate()
                + " on scheme " + policyNumber
                + ". If this is a genuinely separate loan, quote the existing member's"
                + " reference so the two can be told apart.");
        }

        LocalDate today = LocalDate.now();
        LocalDate joinedOn = requireLoanMatchesBasis(scheme.getBenefitBasis(), member, today, today);
        if (joinedOn.isAfter(today)) {
            // Backdating is normal -- a schedule reaches the insurer weeks after somebody
            // started. Forward-dating is not supported until the scheme total is date-aware.
            throw new InvalidPolicyStateException(
                "A member cannot be added with a future join date; record them on the day cover starts");
        }
        if (policy.getCommencementDate() != null && joinedOn.isBefore(policy.getCommencementDate())) {
            throw new InvalidPolicyStateException("A member cannot join before the scheme commenced on "
                + policy.getCommencementDate());
        }

        GroupBenefitCalculator.Valuation valuation = valueMember(scheme.getBenefitBasis(),
            scheme.getFlatBenefitAmount(), scheme.getSalaryMultiple(), scheme.getFclAmount(),
            gradeTableFor(tenantId, policyNumber, scheme.getBenefitBasis()), member);

        requireEligible(policyNumber, productApi.getSnapshotByVersionId(policy.getProductVersionId()).eligibility(),
            member, joinedOn);
        PolicyMember saved = persistMember(tenantId, policyNumber, member, valuation, joinedOn, addedBy);

        // Flush so the derived total below sees the row just written, then restate the
        // contract total from it -- inside this transaction, so the master policy and its
        // member schedule cannot disagree even for an instant.
        policyMemberBenefitRepository.flush();
        BigDecimal total = restateSchemeTotal(policy, tenantId, today);

        // LinkedHashMap, not Map.of: a FREEFORM member has no party id, and Map.of throws
        // on a null value. The key is carried as an explicit null rather than omitted, so
        // a consumer can tell "this life is not a party" from "this producer forgot".
        Map<String, Object> memberAdded = new LinkedHashMap<>();
        memberAdded.put("policyNumber", policyNumber);
        memberAdded.put("memberPartyId", member.memberPartyId());
        memberAdded.put("memberType", member.memberType().name());
        memberAdded.put("memberName", member.memberName());
        memberAdded.put("joinedOn", joinedOn.toString());
        memberAdded.put("coveredAmount", Map.of("amount", valuation.coveredAmount().toPlainString(),
            "currencyCode", scheme.getCurrency()));
        memberAdded.put("underwritingStatus", valuation.underwritingStatus().name());
        memberAdded.put("schemeTotalCovered", Map.of("amount", total.toPlainString(),
            "currencyCode", scheme.getCurrency()));
        memberAdded.put("livesCovered", livesCovered(policy, true));
        eventPublisher.publishEvent(
            DomainEventEnvelope.of("policy.GroupMemberAdded", tenantId, memberAdded));

        return toMemberView(saved, valuation, member.salaryAmount(), scheme.getCurrency(), joinedOn);
    }

    /**
     * A member names a party or a person, never both and never neither.
     *
     * <p>Checked here as well as by {@code chk_policy_member_exactly_one_designation}
     * because the constraint is the guarantee and this is the readable error. Mirrors the
     * beneficiary designation rule.
     */
    private void requireValidDesignation(MemberInput member) {
        MemberType type = member.memberType();
        if (type == null) {
            throw new InvalidPolicyStateException("A member must say whether it names a party or a person");
        }
        if (type == MemberType.PARTY) {
            if (member.memberPartyId() == null) {
                throw new InvalidPolicyStateException("A member must name a person");
            }
            // A PARTY member MAY carry a loan: a lender's schedule will sometimes name
            // somebody the insurer already holds a record for, and refusing that would
            // force a duplicate identity. It is also the shape promotion produces when a
            // borrower goes over the free cover limit.
            if (member.memberName() != null || member.memberDateOfBirth() != null) {
                throw new InvalidPolicyStateException(
                    "A member naming a registered party must not also carry a loose name or date of birth");
            }
        } else {
            if (member.memberPartyId() != null) {
                throw new InvalidPolicyStateException(
                    "A member named on the schedule must not also name a registered party");
            }
            if (member.memberName() == null || member.memberName().isBlank()) {
                throw new InvalidPolicyStateException("A member named on the schedule must have a name");
            }
        }
    }

    /**
     * Whether a category can have a member schedule under it.
     *
     * <p>One predicate, because the two callers that need it -- claimableCover and
     * dischargeForSettledClaim -- must never disagree about what a scheme is. When they
     * did, a credit-life claim was refused by one and surrendered the whole master
     * contract by the other.
     *
     * <p><b>This pre-filter cannot simply be dropped in favour of querying for the scheme
     * row.</b> The lookup would answer correctly, but ClaimsApiImpl calls claimableCover
     * on EVERY claim registration and thirty-odd test classes register claims without
     * ever applying policy/V9 -- for them policy.group_scheme does not exist, and an
     * unconditional query throws. In dischargeForSettledClaim that throw lands inside an
     * AFTER_COMMIT listener whose only response is POLICY_CLOSURE_FAILED, leaving a
     * settled claim's policy open with the money already paid. That failure has been
     * found here once already.
     */
    private static boolean isSchemeCategory(String productCategory) {
        return "GROUP_LIFE".equals(productCategory) || "CREDIT_LIFE".equals(productCategory);
    }

    /**
     * Every life the contract covers now (IFRS 17 expense allocation, 2026-10-07): a funeral policy's or scheme's covered
     * lives, another scheme's active members, one for any other policy.
     */
    private int livesCovered(Policy policy, boolean groupScheme) {
        if (coveredLives.isFuneral(policy)) {
            return coveredLives.activeLives(policy);
        }
        // Only a policy issued as a scheme (always GRP-): a GROUP_LIFE policy issued the individual way has no member
        // schedule, and in a database without policy V9 not even the table -- a failed query there would abort the
        // whole transaction, not merely this count.
        if (groupScheme && policy.getPolicyNumber().startsWith("GRP-")) {
            return (int) policyMemberRepository.countByTenantIdAndPolicyNumberAndStatus(TenantContext.get(),
                policy.getPolicyNumber(), MemberStatus.ACTIVE.name());
        }
        return 1;
    }

    /**
     * The reference a lender will quote back at us.
     *
     * <p>Scheme-qualified so a human reading it knows which contract it belongs to, and
     * numbered from a sequence so it cannot be raced. The numbers are not contiguous
     * within a scheme -- the sequence is global -- which is cosmetic: nobody counts them,
     * they quote them.
     */
    private String mintMemberReference(String policyNumber) {
        // GRP-4F8DF58B -> 4F8DF58B, so the reference reads CL-4F8DF58B-000417.
        String schemeSuffix = policyNumber.startsWith("GRP-")
            ? policyNumber.substring(4) : policyNumber;
        return "CL-" + schemeSuffix + "-"
            + String.format("%06d", policyMemberRepository.nextMemberReferenceNumber());
    }

    /**
     * How to name a member in an error, whichever designation they carry.
     *
     * <p>A party id is meaningless to whoever is fixing a lender's schedule, and a
     * freeform member has none at all -- an error reading "Member null" is how a real
     * row goes unfound.
     */
    private static String describe(MemberInput member) {
        if (member.loanAccountNumber() != null) return "loan " + member.loanAccountNumber();
        if (member.memberName() != null) return member.memberName();
        return String.valueOf(member.memberPartyId());
    }

    /**
     * Whether an integrity violation was caused by the named constraint.
     *
     * <p>Walks the cause chain because the constraint name is on the Postgres-level
     * cause, not on Spring's wrapper. Narrow on purpose: reporting every violation as
     * the one you expected is how a CHECK failure gets announced as a duplicate.
     */
    private static boolean violatesConstraint(DataIntegrityViolationException e, String constraintName) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && message.contains(constraintName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A credit-life member carries a loan; nobody else may.
     *
     * @return the date cover starts, which on a loan basis is NOT the caller's to choose.
     */
    private LocalDate requireLoanMatchesBasis(BenefitBasis basis, MemberInput member,
                                               LocalDate schemeDefault, LocalDate today) {
        if (basis != BenefitBasis.AMORTISING_LOAN) {
            if (member.loanTerms() != null || member.loanAccountNumber() != null) {
                throw new InvalidPolicyStateException(
                    "Loan terms belong only on a credit-life scheme");
            }
            return member.joinedOn() != null ? member.joinedOn() : schemeDefault;
        }

        // No loan account number is required. The lender has none to give -- one policy
        // number goes to the bank and sheets come back -- so the INSURER issues the
        // reference instead, and the account number is kept only when a lender does
        // happen to send one.
        if (member.loanTerms() == null) {
            throw new InvalidPolicyStateException(
                "A credit-life member must carry the terms of their loan");
        }

        // Cover starts when the money left the bank, not when the schedule reached the
        // insurer. It is the only choice with no uninsured gap between the loan and the
        // cover -- which is precisely the window a lender will argue about after a death.
        LocalDate disbursed = member.loanTerms().disbursementDate();
        if (disbursed.isAfter(today)) {
            throw new InvalidPolicyStateException(
                "A loan disbursed on " + disbursed + " is in the future; cover cannot commence "
                    + "before the loan exists");
        }
        // Refused rather than silently overridden. A caller who supplies a joinedOn
        // believes something about this contract, and quietly ignoring them is how a
        // lender ends up thinking cover started a month later than it did.
        if (member.joinedOn() != null && !member.joinedOn().equals(disbursed)) {
            throw new InvalidPolicyStateException(
                "A credit-life member's cover starts on the disbursement date " + disbursed
                    + ", not " + member.joinedOn());
        }
        return disbursed;
    }

    /** One opening-schedule row and what the scheme's basis makes of it. */
    private record ValuedMember(MemberInput input, GroupBenefitCalculator.Valuation valuation) {}

    /**
     * Check one member's inputs against the scheme's basis, then value them.
     *
     * <p>The rejections matter as much as the arithmetic: a grade code on a flat scheme,
     * or a salary on a graded one, is a caller who believes something about this contract
     * that is not true. Accepting and ignoring it would let a scheme administrator upload
     * a salaried schedule to a flat scheme and see plausible, wrong numbers.
     */
    private GroupBenefitCalculator.Valuation valueMember(BenefitBasis basis, BigDecimal flatBenefitAmount,
                                                          BigDecimal salaryMultiple, BigDecimal fclAmount,
                                                          Map<String, BigDecimal> gradeTable, MemberInput member) {
        BigDecimal gradeBenefit = null;
        switch (basis) {
            case FLAT -> {
                rejectPresent(member.gradeCode(), "This scheme pays a flat benefit, so a grade means nothing on it");
                rejectPresent(member.salaryAmount(), "This scheme pays a flat benefit, so a salary means nothing on it");
            }
            case SALARY_MULTIPLE -> {
                rejectPresent(member.gradeCode(), "This scheme values members by salary, so a grade means nothing on it");
                if (member.salaryAmount() == null) {
                    throw new InvalidPolicyStateException(
                        "This scheme values members at " + salaryMultiple + "x salary, so every member needs one");
                }
            }
            case GRADED -> {
                rejectPresent(member.salaryAmount(), "This scheme values members by grade, so a salary means nothing on it");
                if (member.gradeCode() == null) {
                    throw new InvalidPolicyStateException("This scheme values members by grade, so every member needs one");
                }
                gradeBenefit = gradeTable.get(member.gradeCode());
                if (gradeBenefit == null) {
                    throw new InvalidPolicyStateException("Grade " + member.gradeCode()
                        + " is not on this scheme's grade table (" + String.join(", ", gradeTable.keySet()) + ")");
                }
            }
        }
        try {
            // Loan principal is null until task 6 puts LoanTerms on MemberInput. An
            // AMORTISING_LOAN scheme therefore refuses every member for now, which is
            // correct: the columns exist but nothing can populate them yet, and valuing
            // a borrower at zero would be worse than refusing them.
            BigDecimal benefit = GroupBenefitCalculator.benefitFor(
                basis, flatBenefitAmount, salaryMultiple, member.salaryAmount(), gradeBenefit,
                member.loanTerms() != null ? member.loanTerms().principalAmount() : null);
            return GroupBenefitCalculator.evaluate(benefit, fclAmount);
        } catch (IllegalArgumentException e) {
            // The calculator speaks in domain terms already; re-wrapped so a bad request
            // reaches the caller as 409 rather than as a 500.
            throw new InvalidPolicyStateException(e.getMessage());
        }
    }

    private static void rejectPresent(Object value, String message) {
        if (value != null) throw new InvalidPolicyStateException(message);
    }

    /** The grade table as supplied on an issue request, validated. Empty unless GRADED. */
    private Map<String, BigDecimal> gradeTableFor(BenefitBasis basis, List<GradeInput> grades) {
        if (basis != BenefitBasis.GRADED) {
            if (grades != null && !grades.isEmpty()) {
                throw new InvalidPolicyStateException(
                    "Only a graded scheme has a grade table; this one is " + basis);
            }
            return Map.of();
        }
        if (grades == null || grades.isEmpty()) {
            throw new InvalidPolicyStateException("A graded scheme needs at least one grade to value anybody");
        }
        Map<String, BigDecimal> table = new LinkedHashMap<>();
        for (GradeInput g : grades) {
            if (g.gradeCode() == null || g.gradeCode().isBlank()) {
                throw new InvalidPolicyStateException("Every grade needs a code");
            }
            if (g.benefitAmount() == null || g.benefitAmount().signum() <= 0) {
                throw new InvalidPolicyStateException("Grade " + g.gradeCode() + " needs a positive benefit");
            }
            if (table.put(g.gradeCode(), g.benefitAmount()) != null) {
                throw new InvalidPolicyStateException("Grade " + g.gradeCode() + " is listed twice");
            }
        }
        return table;
    }

    /** The grade table as stored. Empty unless GRADED, where it is loaded from the scheme. */
    private Map<String, BigDecimal> gradeTableFor(UUID tenantId, String policyNumber, BenefitBasis basis) {
        if (basis != BenefitBasis.GRADED) return Map.of();
        Map<String, BigDecimal> table = new LinkedHashMap<>();
        groupSchemeGradeRepository.findByTenantIdAndPolicyNumberOrderByGradeCode(tenantId, policyNumber)
            .forEach(g -> table.put(g.getGradeCode(), g.getBenefitAmount()));
        return table;
    }

    /**
     * The product's HARD gates, on every life that joins a scheme: entry age and loan term.
     *
     * <p>Only the lender's monthly file used to apply them (EnrolmentApiImpl), so the opening
     * schedule and a member added one at a time were never checked -- a borrower too old for the
     * product, or a loan longer than it covers, went on risk by either route. Refused, never
     * truncated (credit-life design 2.7): a loan insured for part of its life is worse than one
     * openly refused. A limit the product does not set is no limit. An employer's member may
     * carry no date of birth at all, and is then not age-checked -- there is nothing to check.
     *
     * <p>A borrower's loan is judged by the lender's yearly agreement in force when it started, where there is one
     * (2026-11-02): the agreement's ages and terms replace the product's, exactly as the file was judged when it was
     * sent -- a four-month loan the agreement takes was refused here at acceptance by the product's twelve.
     */
    private void requireEligible(String policyNumber, EligibilityBounds productBounds, MemberInput input,
                                 LocalDate joinedOn) {
        EligibilityBounds bounds = productBounds;
        if (input.loanTerms() != null) {
            Optional<CreditLifeAgreement> agreed =
                creditLifeAgreements.entityInForce(policyNumber, input.loanTerms().disbursementDate());
            if (agreed.isPresent()) {
                CreditLifeAgreement a = agreed.get();
                bounds = new EligibilityBounds(a.getMinAge(), a.getMaxAge(), a.getMinTermMonths(),
                    a.getMaxTermMonths(), null, null);
            }
        }
        if (bounds == null) return;
        LocalDate born = input.memberDateOfBirth();
        if (born == null && input.memberPartyId() != null
                && (bounds.minEntryAge() != null || bounds.maxEntryAge() != null)) {
            born = partyApi.getPartyDetail(input.memberPartyId()).dateOfBirth();
        }
        if (born != null) {
            int entryAge = Period.between(born, joinedOn).getYears();
            if (bounds.minEntryAge() != null && entryAge < bounds.minEntryAge()) {
                throw new InvalidPolicyStateException("Member " + describe(input) + " is " + entryAge
                    + " on joining; this product accepts from " + bounds.minEntryAge());
            }
            if (bounds.maxEntryAge() != null && entryAge > bounds.maxEntryAge()) {
                throw new InvalidPolicyStateException("Member " + describe(input) + " is " + entryAge
                    + " on joining; this product accepts entry ages up to " + bounds.maxEntryAge());
            }
        }
        if (input.loanTerms() != null) {
            int term = input.loanTerms().termMonths();
            if (bounds.minTermMonths() != null && term < bounds.minTermMonths()) {
                throw new InvalidPolicyStateException("Member " + describe(input) + "'s loan of " + term
                    + " months is shorter than this product's minimum of " + bounds.minTermMonths());
            }
            if (bounds.maxTermMonths() != null && term > bounds.maxTermMonths()) {
                throw new InvalidPolicyStateException("Member " + describe(input) + "'s loan of " + term
                    + " months is longer than this product's maximum of " + bounds.maxTermMonths()
                    + "; cover is not truncated to fit");
            }
        }
    }

    private PolicyMember persistMember(UUID tenantId, String policyNumber, MemberInput input,
                                        GroupBenefitCalculator.Valuation valuation, LocalDate joinedOn,
                                        String createdBy) {
        PolicyMember toSave = input.memberType() == MemberType.FREEFORM
            ? PolicyMember.freeform(tenantId, policyNumber, input.memberName(),
                input.memberDateOfBirth(), input.gradeCode(), joinedOn,
                valuation.underwritingStatus(), createdBy)
            : new PolicyMember(tenantId, policyNumber, input.memberPartyId(),
                input.gradeCode(), joinedOn, valuation.underwritingStatus(), createdBy);
        if (input.loanTerms() != null) {
            // Minted here, and only here: a credit-life member without a reference is a
            // borrower the lender can never name again.
            toSave.withLoan(mintMemberReference(policyNumber), input.loanAccountNumber(),
                input.loanTerms());
        }
        // A member over the free cover limit is referred for evidence, which needs an
        // identity: underwriting_case.applicant_party_id is NOT NULL and ProposalDetails
        // carries a party id, not a name. So a freeform life is promoted HERE and only
        // here. That is not a hole in the freeform rule -- freeform exists to keep the
        // KYC queue clear of people nobody needs to identify, and somebody borrowing
        // over the limit is precisely somebody you do.
        //
        // Before this, PolicyMember.referForEvidence(UUID) had no caller anywhere: a
        // member's cover was capped and no case was ever opened, so the excess could not
        // be granted even when the evidence turned up.
        if (valuation.underwritingStatus() == MemberUnderwritingStatus.EVIDENCE_REQUIRED
                && toSave.getMemberType() == MemberType.FREEFORM) {
            if (toSave.getMemberDateOfBirth() == null) {
                throw new InvalidPolicyStateException("Member " + describe(input)
                    + " is over the free cover limit and must be underwritten, which needs "
                    + "a date of birth to register them against");
            }
            toSave.promoteToParty(partyApi.registerIndividual(
                toSave.getMemberName(), toSave.getMemberDateOfBirth(), null, null, createdBy)
                .partyId());
        }

        PolicyMember member;
        try {
            // saveAndFlush, not save: a plain save would queue the insert until after
            // this method returned, putting any violation somewhere nobody can attribute
            // it. ux_policy_member_reference is the guarantee that a reference is never
            // issued twice.
            member = policyMemberRepository.saveAndFlush(toSave);
        } catch (DataIntegrityViolationException e) {
            if (violatesConstraint(e, "ux_policy_member_reference")) {
                // The sequence cannot collide, so this means something minted a reference
                // by another route. Worth failing loudly rather than reporting it as a
                // duplicate borrower, which it is not.
                throw new IllegalStateException("Member reference "
                    + toSave.getMemberReference() + " is already in use; references come "
                    + "from policy.member_reference_seq and cannot collide", e);
            }
            throw e;
        }
        // The benefit is effective from the day cover starts for this member, not from
        // today: a schedule that arrives late still describes cover that began when the
        // person joined, and a claim in between is paid on this row.
        policyMemberBenefitRepository.save(new PolicyMemberBenefit(tenantId, member.getPolicyMemberId(),
            joinedOn, input.salaryAmount(), valuation.benefitAmount(), valuation.coveredAmount(), createdBy));

        // Opened AFTER the member row exists, so a case can never point at a member that
        // was never written. The case is opened for the EXCESS -- the benefit, not the
        // capped cover -- because that is the amount an underwriter is being asked to
        // grant. referForEvidence finally has the caller it was written for in build 5.
        if (valuation.underwritingStatus() == MemberUnderwritingStatus.EVIDENCE_REQUIRED
                && member.getUnderwritingCaseId() == null) {
            Policy schemePolicy = findPolicyOrThrow(policyNumber, tenantId);
            UnderwritingCaseView evidenceCase = underwritingApi.openMemberEvidenceCase(
                member.getMemberPartyId(), schemePolicy.getProductId(),
                schemePolicy.getProductVersionId(), valuation.benefitAmount(),
                schemePolicy.getSumAssuredCurrency(), schemePolicy.getAgentOfRecordId(),
                policyNumber, member.getPolicyMemberId(), createdBy);
            member.referForEvidence(evidenceCase.caseId());
        }
        return member;
    }

    /**
     * Restate the master policy's -- and its coverage row's -- sum assured from the member
     * schedule.
     *
     * <p>Both, because {@code getCoverageStatus} answers from the coverage row and the
     * policy list answers from the policy. Restating one and not the other would give the
     * platform two different answers to "how much is this scheme insured for" depending on
     * which screen you were standing in front of.
     */

    @Override
    @Transactional
    public GroupSchemeView amendFreeCoverLimit(String policyNumber, BigDecimal newLimit,
                                                String reason, String amendedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = findSchemeOrThrow(policyNumber, tenantId);
        LocalDate today = LocalDate.now();

        if (java.util.Objects.compare(scheme.getFclAmount(), newLimit,
                java.util.Comparator.nullsFirst(BigDecimal::compareTo)) == 0) {
            throw new InvalidPolicyStateException("The free cover limit on " + policyNumber
                + " is already " + (newLimit == null ? "absent" : newLimit.toPlainString())
                + "; there is nothing to amend.");
        }

        /*
         * EVERY ACTIVE MEMBER IS REVALUED AGAINST THE NEW LIMIT, and the revaluation is decided
         * BEFORE anything is written. A limit that would uninsure people has to be refused whole:
         * restating half a roll and then failing would leave a scheme whose members disagree with
         * its own terms, which is worse than the wrong limit.
         */
        List<PolicyMember> members = policyMemberRepository
            .findByTenantIdAndPolicyNumberAndStatus(tenantId, policyNumber, MemberStatus.ACTIVE.name(),
                Pageable.unpaged())
            .getContent();
        int wouldReduce = 0;
        List<Restatement> restatements = new ArrayList<>();
        for (PolicyMember member : members) {
            var inForce = policyMemberBenefitRepository
                .findInForce(member.getPolicyMemberId(), tenantId, today, PageRequest.of(0, 1))
                .stream().findFirst().orElse(null);
            if (inForce == null) {
                continue; // cover has not started yet; the row it will get is written against the
                          // limit in force on that day, which is this one.
            }
            var valuation = GroupBenefitCalculator.evaluate(inForce.getBenefitAmount(), newLimit);
            if (valuation.coveredAmount().compareTo(inForce.getCoveredAmount()) < 0) {
                wouldReduce++;
            } else if (valuation.coveredAmount().compareTo(inForce.getCoveredAmount()) != 0
                    || valuation.underwritingStatus() != member.getUnderwritingStatus()) {
                restatements.add(new Restatement(member, inForce.getSalaryAmount(),
                    inForce.getBenefitAmount(), valuation, inForce));
            }
        }

        if (wouldReduce > 0) {
            throw new InvalidPolicyStateException("That limit would reduce the cover of "
                + wouldReduce + " member" + (wouldReduce == 1 ? "" : "s") + " already on "
                + policyNumber + ". A borrower cannot be part-uninsured from a date nobody told"
                + " them about; lower it only to a figure that caps nobody already on the roll.");
        }

        BigDecimal oldLimit = scheme.getFclAmount();
        scheme.amendFreeCoverLimit(newLimit);
        groupSchemeRepository.save(scheme);

        for (Restatement r : restatements) {
            /*
             * A NEW effective-dated row rather than an edit: what the member was covered for
             * yesterday is what a claim dated yesterday must still pay.
             *
             * UNLESS their cover already starts today, which is the ordinary case on a scheme
             * whose limit is corrected the day it was set up -- and the case that broke this the
             * first time it was run against a real scheme, on
             * policy_member_benefit_policy_member_id_effective_from_key. Effective dating here has
             * day granularity, so a member enrolled this morning and revalued this afternoon has
             * ONE row for today holding the final state of the day. Dating the correction tomorrow
             * would leave the scheme's terms and its own members disagreeing for the rest of it.
             */
            PolicyMemberBenefit startingToday = r.inForce().getEffectiveFrom().equals(today)
                ? r.inForce() : null;
            if (startingToday != null) {
                startingToday.correctCoverOnItsOwnEffectiveDate(
                    r.benefitAmount(), r.valuation().coveredAmount());
                policyMemberBenefitRepository.save(startingToday);
            } else {
                policyMemberBenefitRepository.save(new PolicyMemberBenefit(tenantId,
                    r.member().getPolicyMemberId(), today, r.salaryAmount(), r.benefitAmount(),
                    r.valuation().coveredAmount(), amendedBy));
            }
            if (r.valuation().underwritingStatus() == MemberUnderwritingStatus.WITHIN_FCL) {
                // Their excess no longer needs granting. Any case already open is left alone --
                // closing somebody else's underwriting case is not this method's decision, and an
                // open case that nobody needs to decide is visible, which a silently closed one
                // would not be.
                r.member().clearEvidenceRequirement();
            }
        }

        BigDecimal total = restateSchemeTotal(policy, tenantId, today);

        endorsementRepository.save(new Endorsement(tenantId, policyNumber, "FREE_COVER_LIMIT_AMENDED",
            today, Map.of(
                "from", oldLimit == null ? "none" : oldLimit.toPlainString(),
                "to", newLimit == null ? "none" : newLimit.toPlainString(),
                "membersRestated", String.valueOf(restatements.size()),
                "reason", reason == null ? "" : reason),
            amendedBy));

        /*
         * regreporting keeps a running sum assured per product and learns of changes from member
         * movement. Raising a limit moves the total with no member joining or leaving, so without
         * this the TIRA return would quietly understate the book from here on -- the exact
         * staleness spec section 2.14 exists to close, arriving by a door it did not know about.
         */
        Map<String, Object> amended = new LinkedHashMap<>();
        amended.put("policyNumber", policyNumber);
        amended.put("joinedOn", today.toString());
        amended.put("schemeTotalCovered", Map.of("amount", total.toPlainString(),
            "currencyCode", scheme.getCurrency()));
        eventPublisher.publishEvent(
            DomainEventEnvelope.of("policy.GroupSchemeFreeCoverLimitAmended", tenantId, amended));

        return getGroupScheme(policyNumber);
    }

    @Override
    @Transactional
    public MemberEvidenceResult recordMemberEvidenceDecision(String policyNumber, UUID policyMemberId, UUID caseId,
                                                             boolean accepted, String decidedBy) {
        UUID tenantId = TenantContext.get();
        Policy policy = findPolicyOrThrow(policyNumber, tenantId);
        GroupScheme scheme = findSchemeOrThrow(policyNumber, tenantId);
        PolicyMember member = memberOnSchemeOrThrow(policyNumber, policyMemberId);
        LocalDate today = LocalDate.now();

        // Nothing is waiting on this case any more. Left alone rather than refused: the decision is
        // real and recorded on the case, it just has no cover left to change -- the member exited,
        // or a raised limit cleared the requirement and with it the link (amendFreeCoverLimit).
        if (!MemberStatus.ACTIVE.name().equals(member.getStatus())
                || member.getUnderwritingStatus() != MemberUnderwritingStatus.EVIDENCE_REQUIRED
                || !caseId.equals(member.getUnderwritingCaseId())) {
            return MemberEvidenceResult.NOT_NEEDED;
        }

        member.recordEvidenceDecision(accepted);
        policyMemberRepository.save(member);

        if (accepted) {
            PolicyMemberBenefit inForce = policyMemberBenefitRepository
                .findInForce(policyMemberId, tenantId, today, PageRequest.of(0, 1))
                .stream().findFirst()
                .orElseThrow(() -> new InvalidPolicyStateException("Member " + policyMemberId
                    + " has no benefit in force on " + today + " to extend"));
            BigDecimal benefit = inForce.getBenefitAmount();
            // Same day-granularity rule as amendFreeCoverLimit: a member whose cover started today
            // has one row for today, holding the final state of the day.
            if (inForce.getEffectiveFrom().equals(today)) {
                inForce.correctCoverOnItsOwnEffectiveDate(benefit, benefit);
                policyMemberBenefitRepository.save(inForce);
            } else {
                policyMemberBenefitRepository.save(new PolicyMemberBenefit(tenantId, policyMemberId, today,
                    inForce.getSalaryAmount(), benefit, benefit, decidedBy));
            }
            BigDecimal total = restateSchemeTotal(policy, tenantId, today);

            // The total moved with nobody joining or leaving -- regreporting's running sum
            // assured must hear about it, exactly as it does for a limit amendment.
            Map<String, Object> granted = new LinkedHashMap<>();
            granted.put("policyNumber", policyNumber);
            granted.put("policyMemberId", policyMemberId);
            granted.put("underwritingCaseId", caseId);
            granted.put("joinedOn", today.toString());
            granted.put("schemeTotalCovered", Map.of("amount", total.toPlainString(),
                "currencyCode", scheme.getCurrency()));
            eventPublisher.publishEvent(
                DomainEventEnvelope.of("policy.GroupMemberEvidenceGranted", tenantId, granted));
        }

        endorsementRepository.save(new Endorsement(tenantId, policyNumber, "MEMBER_EVIDENCE_DECIDED", today,
            Map.of("policyMemberId", policyMemberId.toString(),
                "underwritingCaseId", caseId.toString(),
                "outcome", accepted ? "EXCESS_GRANTED" : "EXCESS_REFUSED"),
            decidedBy));
        return accepted ? MemberEvidenceResult.GRANTED : MemberEvidenceResult.REFUSED;
    }

    @Override
    public java.util.Optional<MemberRef> findMemberAwaitingEvidence(UUID caseId) {
        UUID tenantId = TenantContext.get();
        return policyMemberRepository.findFirstByTenantIdAndUnderwritingCaseId(tenantId, caseId)
            .map(m -> new MemberRef(m.getPolicyNumber(), m.getPolicyMemberId()));
    }

    /** One member's revaluation, decided before anything is written. */
    private record Restatement(PolicyMember member, BigDecimal salaryAmount,
                                BigDecimal benefitAmount, GroupBenefitCalculator.Valuation valuation,
                                PolicyMemberBenefit inForce) {}

    private BigDecimal restateSchemeTotal(Policy policy, UUID tenantId, LocalDate asOf) {
        BigDecimal total = policyMemberBenefitRepository.totalCovered(tenantId, policy.getPolicyNumber(), asOf);
        // Only ever called for a scheme; on a FUNERAL policy that means a group funeral scheme.
        policy.restateSumAssured(total, coveredLives.isFuneral(policy));
        coverageRepository.findByPolicyNumberAndActiveTrue(policy.getPolicyNumber()).stream()
            .filter(c -> BenefitType.DEATH.name().equals(c.getBenefitType()))
            .forEach(c -> c.restateSumAssured(total));
        return total;
    }

    private GroupScheme findSchemeOrThrow(String policyNumber, UUID tenantId) {
        return groupSchemeRepository.findByPolicyNumberAndTenantId(policyNumber, tenantId)
            // Distinct from not-found on purpose: "this is an individual policy" and
            // "there is no such policy" send whoever asked to different places.
            .orElseThrow(() -> new InvalidPolicyStateException(
                "Policy " + policyNumber + " is not a group scheme"));
    }

    private PolicyMemberView toMemberView(PolicyMember m, GroupBenefitCalculator.Valuation valuation,
                                           BigDecimal salaryAmount, String currency, LocalDate effectiveFrom) {
        return new PolicyMemberView(m.getPolicyMemberId(), m.getMemberPartyId(),
            m.getMemberType(), m.getMemberName(), m.getMemberReference(), m.getLoanAccountNumber(), m.getGradeCode(),
            m.getJoinedOn(), m.getLeftOn(), MemberStatus.valueOf(m.getStatus()),
            m.getUnderwritingStatus(), m.getUnderwritingCaseId(), salaryAmount,
            valuation.benefitAmount(), valuation.coveredAmount(), currency, effectiveFrom,
            m.getExitReason(), m.getOutstandingBalanceAtExit(),
            // A member being written right now came from no file: this builder serves the opening
            // schedule and addMember. The enrolment pipeline's own members are read back through
            // listMembers, which resolves the file they arrived on.
            null, null, m.getOpenDeathClaimId());
    }

    private PolicyMemberView toMemberView(PolicyMember m, PolicyMemberBenefitRepository.InForceBenefitRow benefit,
                                           String currency,
                                           EnrolmentSubmissionRowRepository.MemberArrival arrival) {
        return new PolicyMemberView(m.getPolicyMemberId(), m.getMemberPartyId(),
            m.getMemberType(), m.getMemberName(), m.getMemberReference(), m.getLoanAccountNumber(), m.getGradeCode(),
            m.getJoinedOn(), m.getLeftOn(), MemberStatus.valueOf(m.getStatus()),
            m.getUnderwritingStatus(), m.getUnderwritingCaseId(),
            // Null across the money fields means a member whose cover has not started yet
            // as at today -- rendered as "not yet in force" rather than as a zero, which
            // would read as "insured for nothing".
            benefit != null ? benefit.getSalaryAmount() : null,
            benefit != null ? benefit.getBenefitAmount() : null,
            benefit != null ? benefit.getCoveredAmount() : null,
            currency,
            benefit != null ? benefit.getEffectiveFrom() : null,
            m.getExitReason(), m.getOutstandingBalanceAtExit(),
            // Null when this member did not arrive on a file at all -- the opening schedule, or
            // added one at a time on an employer scheme. A real answer, not missing data.
            arrival != null ? arrival.getSubmissionId() : null,
            arrival != null ? arrival.getFileName() : null,
            m.getOpenDeathClaimId());
    }

    private Policy findPolicyOrThrow(String policyNumber, UUID tenantId) {
        return policyRepository.findByPolicyNumberAndTenantId(policyNumber, tenantId)
            .orElseThrow(() -> new PolicyNotFoundException(policyNumber));
    }

    private PolicyView toView(Policy policy) {
        PolicyAccount account = policyAccountRepository.findById(policy.getPolicyNumber()).orElse(null);
        List<BeneficiaryView> beneficiaryViews = beneficiaryRepository.findByPolicyNumberAndActiveTrue(policy.getPolicyNumber()).stream()
            .map(b -> new BeneficiaryView(b.getBeneficiaryId(), BeneficiaryType.valueOf(b.getBeneficiaryType()), b.getPartyId(),
                b.getFreeformDesignee(), b.getSharePercent(), b.isRevocable()))
            .toList();
        return new PolicyView(policy.getPolicyNumber(), policy.getUnderwritingCaseId(), policy.getPolicyholderPartyId(), policy.getProductId(), policy.getProductVersionId(),
            policy.getAgentOfRecordId(), PolicyStatus.valueOf(policy.getStatus()), policy.getIssueDate(),
            policy.getSumAssuredAmount(), policy.getSumAssuredCurrency(),
            account != null ? account.getCashValueAmount() : BigDecimal.ZERO,
            account != null ? account.getCashValueCurrency() : policy.getSumAssuredCurrency(),
            policy.getPremiumAmount(), policy.getPremiumCurrency(), policy.getPremiumFrequency(),
            beneficiaryViews,
            policy.getCommencementDate(), policy.getPolicyTermMonths(),
            policy.getPremiumPayingTermMonths(), policy.getMaturityDate(),
            policy.getLifeAssuredPartyId(), policy.getProductCategory(),
            policy.getIssuanceBasis(), policy.getIssuanceReason(), policy.getIssuedByName(),
            policy.getPortfolioCode(), policy.getCohortYear(), policy.getProfitabilityBucket(),
            policy.getMeasurementModelOverride(), policy.getSalesChannel(), policy.getBranchCode());
    }
}
