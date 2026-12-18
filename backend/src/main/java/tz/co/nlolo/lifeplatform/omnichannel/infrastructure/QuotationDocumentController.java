package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tz.co.nlolo.lifeplatform.omnichannel.api.CustomerRequestRefusedException;
import tz.co.nlolo.lifeplatform.omnichannel.application.LenderQuotations;
import tz.co.nlolo.lifeplatform.omnichannel.application.QuotationDocuments;
import tz.co.nlolo.lifeplatform.omnichannel.domain.DocumentPdf;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyDetailView;
import tz.co.nlolo.lifeplatform.party.api.PartyNotFoundException;
import tz.co.nlolo.lifeplatform.product.api.Sex;
import tz.co.nlolo.lifeplatform.product.api.SmokerStatus;
import tz.co.nlolo.lifeplatform.product.api.FuneralLifeInput;
import tz.co.nlolo.lifeplatform.product.api.FuneralRole;
import tz.co.nlolo.lifeplatform.product.api.GroupFuneralQuote;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The quotation as a PDF, before any case exists -- beside the policy schedule and the other customer documents,
 * and drawn by the same {@link DocumentPdf} (2026-10-19).
 *
 * <p><b>An agent quotes only for its own clients.</b> The document prints the applicant's name, phone and address, so
 * an agents-realm caller naming a party it did not register gets the 404 the party-detail read gives it: "parties
 * the agent REGISTERED", as {@code GET /underwriting/cases} and {@code GET /parties} define it.
 */
@RestController
public class QuotationDocumentController {

    private final QuotationDocuments quotations;
    private final PartyApi partyApi;
    private final LenderQuotations lenderQuotations;
    private final tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation;

    public QuotationDocumentController(QuotationDocuments quotations, PartyApi partyApi,
                                       LenderQuotations lenderQuotations,
                                       tz.co.nlolo.lifeplatform.organisation.api.OrganisationApi organisation) {
        this.organisation = organisation;
        this.quotations = quotations;
        this.partyApi = partyApi;
        this.lenderQuotations = lenderQuotations;
    }

    /**
     * Inputs only. No premium, total or benefit is accepted: every figure is quoted again on the server.
     *
     * <p>Exactly one of {@code applicantPartyId} (a registered applicant, read from their record) and {@code prospect}
     * (somebody not registered yet, 2026-10-20) names who is quoted.
     */
    public record Body(@NotNull UUID productId, @NotNull UUID productVersionId, UUID applicantPartyId,
                       @Valid Prospect prospect,
                       @Positive BigDecimal sumAssured, String currency, String frequency, Integer policyTermMonths,
                       Integer premiumPayingTermMonths, LocalDate commencement, String funeralPlanCode,
                       List<Life> lives,
                       /* A term account's rate, % a year, inside its band (2026-10-21). Saved with an accepted
                          quotation, so the proposal opened from it names the rate the customer agreed to. */
                       BigDecimal ratePercent,
                       /* An education-formula plan's options (education formula cover, Step 2). Saved with an accepted
                          quotation, so the proposal opened from it records the options the customer agreed to. */
                       tz.co.nlolo.lifeplatform.underwriting.api.EducationChoice education) {

        /** One life on a funeral quotation. A blank date of birth is passed through so the quoter names the problem. */
        public record Life(@NotNull FuneralRole role, String name, LocalDate dateOfBirth, boolean student) {}

        /** A prospect's rating facts, as typed. Nothing is stored by sending them. */
        public record Prospect(@NotBlank @Size(max = 255) String fullName, @Size(max = 30) String phoneNumber,
                               LocalDate dateOfBirth, Sex sex, SmokerStatus smokerStatus,
                               @Size(max = 30) String occupationClass) {}

        QuotationDocuments.Request toRequest(QuotationDocuments.Preparer preparedBy) {
            return new QuotationDocuments.Request(productId, productVersionId, applicantPartyId, sumAssured, currency,
                frequency, policyTermMonths, premiumPayingTermMonths, commencement, funeralPlanCode,
                lives == null ? List.of() : lives.stream()
                    .map(l -> new FuneralLifeInput(l.role(), l.name(), l.dateOfBirth(), l.student())).toList(),
                prospect == null ? null : new QuotationDocuments.Prospect(prospect.fullName(), prospect.phoneNumber(),
                    prospect.dateOfBirth(), prospect.sex(), prospect.smokerStatus(), prospect.occupationClass()),
                prospect == null ? null : preparedBy, ratePercent, education);
        }
    }

    @PostMapping(value = "/quotations/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<byte[]> quotation(@Valid @RequestBody Body body, @AuthenticationPrincipal Jwt jwt,
                                            Authentication authentication) {
        if ((body.applicantPartyId() == null) == (body.prospect() == null)) {
            throw new CustomerRequestRefusedException("A quotation is for a registered applicant or for a prospect: name one");
        }
        boolean agent = authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .anyMatch("ROLE_REALM_AGENTS"::equals);
        if (agent && body.applicantPartyId() != null
                && !partyApi.partyIdsRegisteredBy(jwt.getSubject()).contains(body.applicantPartyId())) {
            throw new PartyNotFoundException(body.applicantPartyId());
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"quotation-" + body.productVersionId().toString().substring(0, 8) + ".pdf\"")
            .contentType(MediaType.APPLICATION_PDF)
            .body(branded(quotations.quotation(body.toRequest(preparer(jwt)), AgentParty.of(jwt))));
    }

    /**
     * Who the customer calls about a prospect's quotation: the caller's own person record, through the token's
     * {@code party_id} claim as {@code /agents/me/team} reads it. A staff token has none, so its name claim stands alone.
     */
    private QuotationDocuments.Preparer preparer(Jwt jwt) {
        String partyId = jwt.getClaimAsString("party_id");
        if (partyId != null) {
            try {
                PartyDetailView me = partyApi.getPartyDetail(UUID.fromString(partyId));
                if (me.displayName() != null) return new QuotationDocuments.Preparer(me.displayName(), me.phoneNumber());
            } catch (PartyNotFoundException | IllegalArgumentException ignored) {
                // A token naming no readable party prints the name claim instead -- never a refused quotation.
            }
        }
        String name = jwt.getClaimAsString("name");
        return name == null ? null : new QuotationDocuments.Preparer(name, null);
    }

    /** A group funeral scheme to quote. Inputs only: the bill and every family's cover are priced on the server. */
    public record SchemeBody(@NotNull UUID productId, @NotNull UUID productVersionId, @NotNull UUID associationPartyId,
                             String planCode, LocalDate commencement, List<Family> families) {

        public record Family(String memberReference, List<Body.Life> lives) {}

        QuotationDocuments.SchemeRequest toRequest() {
            return new QuotationDocuments.SchemeRequest(productId, productVersionId, associationPartyId, planCode,
                commencement, families == null ? List.of() : families.stream()
                    .map(f -> new GroupFuneralQuote.FamilyInput(f.memberReference(), f.lives() == null ? List.of()
                        : f.lives().stream()
                            .map(l -> new FuneralLifeInput(l.role(), l.name(), l.dateOfBirth(), l.student())).toList()))
                    .toList());
        }
    }

    /**
     * The quotation an association signs for a group funeral scheme (2026-10-19). Refused while any family is one the
     * plan will not take -- the proposal would refuse the whole scheme. An agent quotes only for an association it
     * registered, as for an individual.
     */
    @PostMapping(value = "/quotations/scheme/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<byte[]> schemeQuotation(@Valid @RequestBody SchemeBody body, @AuthenticationPrincipal Jwt jwt,
                                                  Authentication authentication) {
        boolean agent = authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .anyMatch("ROLE_REALM_AGENTS"::equals);
        if (agent && !partyApi.partyIdsRegisteredBy(jwt.getSubject()).contains(body.associationPartyId())) {
            throw new PartyNotFoundException(body.associationPartyId());
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"scheme-quotation-" + body.productVersionId().toString().substring(0, 8) + ".pdf\"")
            .contentType(MediaType.APPLICATION_PDF)
            .body(branded(quotations.schemeQuotation(body.toRequest())));
    }

    /**
     * The quotation a lender is sent for one monthly file (2026-11-02): each borrower's loan and premium, what the
     * lender pays and earns, and the signatures -- the file's own quotation, so it is what acceptance will invoice.
     */
    @GetMapping(value = "/credit-life-schemes/{policyNumber}/enrolments/{submissionId}/quotation.pdf",
        produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("@access.can('schemes.view')")
    public ResponseEntity<byte[]> lenderQuotation(@PathVariable String policyNumber, @PathVariable UUID submissionId) {
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"quotation-" + policyNumber + "-" + submissionId.toString().substring(0, 8) + ".pdf\"")
            .contentType(MediaType.APPLICATION_PDF)
            .body(branded(lenderQuotations.fileQuotation(policyNumber, submissionId)));
    }

    /** As {@code CustomerProductsController} answers it: a request this product cannot meet, in its own words. */
    @ExceptionHandler(CustomerRequestRefusedException.class)
    public ProblemDetail refused(CustomerRequestRefusedException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        problem.setTitle("Cannot do that");
        problem.setProperty("errorCode", "CUSTOMER_REQUEST_REFUSED");
        problem.setProperty("traceId", UUID.randomUUID().toString());
        return problem;
    }

    /** In the company's letterhead, signed by whoever signs quotations today (2026-11-09, organisation settings). */
    private byte[] branded(tz.co.nlolo.lifeplatform.omnichannel.domain.CustomerDocument document) {
        return DocumentPdf.render(document, organisation.letterhead(), organisation.signatory(
            tz.co.nlolo.lifeplatform.organisation.api.DocumentKind.QUOTATION,
            java.time.LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam"))).orElse(null));
    }
}
