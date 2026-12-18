package tz.co.nlolo.lifeplatform.underwriting.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.distribution.api.DistributionApi;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EducationQuote;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteRefusedException;
import tz.co.nlolo.lifeplatform.product.api.PremiumFrequency;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.underwriting.api.DecisionOutcome;
import tz.co.nlolo.lifeplatform.underwriting.api.EducationChoice;
import tz.co.nlolo.lifeplatform.underwriting.api.UnderwritingValidationException;
import tz.co.nlolo.lifeplatform.underwriting.domain.EducationChoiceEntity;
import tz.co.nlolo.lifeplatform.underwriting.domain.UnderwritingCase;
import tz.co.nlolo.lifeplatform.underwriting.infrastructure.EducationChoiceRepository;

/**
 * An education-formula case's options (underwriting V25; education formula cover, Step 2). Its own component, as
 * UnitLinkedChoices is; reached only from inside UnderwritingApiImpl's and ProposalAmendments' transactions, and only
 * after the version says it is priced by the formula. Every figure comes from {@link ProductApi#quoteEducation} -- the
 * one computation -- and every refusal of the version's offers and limits is the pricer's own sentence.
 *
 * <p>Three things come from the case, never from the choice: the term (whole years), the premium frequency, and the
 * commission basis. The case's sum assured is the education target the choice prices, so medical underwriting assesses
 * the cover the policy will carry.
 */
@Component
class EducationChoices {

    private static final ZoneId CIVIL_ZONE = ZoneId.of("Africa/Dar_es_Salaam");

    private final EducationChoiceRepository choices;
    private final ProductApi productApi;
    private final PartyApi partyApi;
    private final DistributionApi distributionApi;

    EducationChoices(EducationChoiceRepository choices, ProductApi productApi, PartyApi partyApi,
                     DistributionApi distributionApi) {
        this.choices = choices;
        this.productApi = productApi;
        this.partyApi = partyApi;
        this.distributionApi = distributionApi;
    }

    /** Null-safe: a Mockito ProductApi in the unit tests answers null, and none of them is an education product. */
    boolean isEducation(UnderwritingCase underwritingCase) {
        EducationBasis basis = productApi.resolveEducationBasis(underwritingCase.getProductVersionId());
        return basis != null && basis.education();
    }

    /** Records (or replaces) the choice once the version prices it at the case's own target. */
    EducationChoice record(UnderwritingCase underwritingCase, EducationChoice choice, String recordedBy) {
        if (choice == null || choice.mode() == null || choice.payout() == null) {
            throw new UnderwritingValidationException(
                "Say what the customer wants (a target, or what they can pay) and how the education money is paid");
        }
        EducationChoice normalised = choice.normalised();
        requireTarget(underwritingCase, price(underwritingCase, normalised));
        EducationChoiceEntity entity = choices.findById(underwritingCase.getCaseId())
            .orElseGet(() -> new EducationChoiceEntity(TenantContext.get(), underwritingCase.getCaseId()));
        entity.choose(normalised, recordedBy);
        choices.saveAndFlush(entity);
        return entity.toChoice();
    }

    Optional<EducationChoice> read(UnderwritingCase underwritingCase) {
        return choices.findById(underwritingCase.getCaseId()).map(EducationChoiceEntity::toChoice);
    }

    /** The stored choice priced today; empty when none is recorded. */
    Optional<EducationQuote> quote(UnderwritingCase underwritingCase) {
        return read(underwritingCase).map(c -> price(underwritingCase, c));
    }

    /**
     * An acceptance, plain or loaded, needs a choice that still prices -- at the case's target. The agent link or the
     * parent's age may have moved since it was recorded, and issuance issues at the quote's target.
     */
    void checkDecision(UnderwritingCase underwritingCase, DecisionOutcome outcome) {
        if (outcome != DecisionOutcome.ACCEPT && outcome != DecisionOutcome.LOADED) {
            return;
        }
        EducationChoice choice = read(underwritingCase).orElseThrow(() -> new UnderwritingValidationException(
            "An education case must record its education choice before it is accepted"));
        requireTarget(underwritingCase, price(underwritingCase, choice));
    }

    /**
     * A proposal amended after its choice was recorded: the new term, frequency, start or sum assured must still fit
     * the choice. No choice yet, nothing to fit -- it is checked when recorded.
     */
    void checkAmendment(UnderwritingCase underwritingCase) {
        Optional<EducationChoice> choice = read(underwritingCase);
        if (choice.isEmpty()) {
            return;
        }
        try {
            requireTarget(underwritingCase, price(underwritingCase, choice.get()));
        } catch (UnderwritingValidationException e) {
            throw new UnderwritingValidationException("This change does not fit the education choice: " + e.getMessage());
        }
    }

    EducationQuote price(UnderwritingCase underwritingCase, EducationChoice choice) {
        Integer months = underwritingCase.getRequestedTermMonths();
        if (months == null || months % 12 != 0) {
            throw new UnderwritingValidationException("An education plan runs whole years: give the term as 12, 24 … 240"
                + " months, not " + (months == null ? "nothing" : months));
        }
        Integer paying = underwritingCase.getPremiumPayingTermMonths();
        if (paying != null && !paying.equals(months)) {
            throw new UnderwritingValidationException("An education plan is paid for its whole term: leave the"
                + " premium-paying term empty or make it " + months + " months, not " + paying);
        }
        PremiumFrequency frequency;
        try {
            frequency = underwritingCase.getPremiumFrequency() == null ? null
                : PremiumFrequency.valueOf(underwritingCase.getPremiumFrequency());
        } catch (IllegalArgumentException e) {
            frequency = null;
        }
        EducationQuoteInput input = new EducationQuoteInput(choice.mode(), choice.amount(), months / 12, frequency,
            channelOf(underwritingCase), choice.ptd(), choice.ci(), choice.inflationPercent(), choice.payout(),
            choice.instalmentYears(), choice.instalmentFrequency());
        try {
            return productApi.quoteEducation(underwritingCase.getProductVersionId(), input, ageAtEntry(underwritingCase));
        } catch (EducationQuoteRefusedException e) {
            throw new UnderwritingValidationException(e.getMessage());
        }
    }

    /**
     * Whether an agent will earn commission on the policy -- issuance's own resolution (PolicyApiImpl.agentOfRecordFor):
     * the client's registering agent first, then the case's agent of record. An agent's saved quotation opens its case
     * with no agent of record, filed DIRECT, while the policy still pays the registering agent; pricing on the case's
     * sales channel would charge a commissioned sale the direct premium.
     */
    EducationQuoteInput.Channel channelOf(UnderwritingCase underwritingCase) {
        UUID registeredBy = partyApi.getPartyDetail(underwritingCase.getApplicantPartyId()).registeredByPartyId();
        boolean agent = isAgent(registeredBy) || underwritingCase.getAgentOfRecordId() != null;
        return agent ? EducationQuoteInput.Channel.AGENT : EducationQuoteInput.Channel.DIRECT;
    }

    /** Whether this party is an agent -- a client registered by one is an agent's sale. Null is nobody. */
    boolean isAgent(UUID partyId) {
        return partyId != null && distributionApi.agentIdForParty(partyId).isPresent();
    }

    /** The parent's age in whole years when cover starts: the life assured, or the applicant insuring themselves. */
    private int ageAtEntry(UnderwritingCase underwritingCase) {
        UUID life = underwritingCase.getLifeAssuredPartyId() != null
            ? underwritingCase.getLifeAssuredPartyId() : underwritingCase.getApplicantPartyId();
        LocalDate dateOfBirth = partyApi.getPartyDetail(life).dateOfBirth();
        if (dateOfBirth == null) {
            throw new UnderwritingValidationException("The parent's date of birth is needed to price an education plan;"
                + " record it on the client first");
        }
        LocalDate starts = underwritingCase.getProposedCommencementDate() != null
            ? underwritingCase.getProposedCommencementDate() : LocalDate.now(CIVIL_ZONE);
        return Period.between(dateOfBirth, starts).getYears();
    }

    /** The case's sum assured is the education target the choice prices (the UnitLinkedChoices rule). */
    private static void requireTarget(UnderwritingCase underwritingCase, EducationQuote quote) {
        BigDecimal target = quote.originalSumAssured();
        BigDecimal onCase = underwritingCase.getSumAssuredAmount();
        if (onCase == null || onCase.compareTo(target) != 0) {
            String currency = underwritingCase.getSumAssuredCurrency();
            throw new UnderwritingValidationException("The education target on this case is "
                + (onCase == null ? "not set" : money(onCase) + " " + currency) + ", but the choice prices "
                + money(target) + " " + currency + "; open the case at the target the quote shows");
        }
    }

    private static String money(BigDecimal amount) {
        return String.format("%,.2f", amount);
    }
}
