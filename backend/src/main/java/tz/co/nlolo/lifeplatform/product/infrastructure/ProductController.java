package tz.co.nlolo.lifeplatform.product.infrastructure;

import tz.co.nlolo.lifeplatform.product.api.AccumulationPlan;
import tz.co.nlolo.lifeplatform.product.api.AnnuityPlan;
import tz.co.nlolo.lifeplatform.product.api.BonusPlan;
import tz.co.nlolo.lifeplatform.product.api.FuneralPlan;
import tz.co.nlolo.lifeplatform.product.api.FuneralQuote;
import tz.co.nlolo.lifeplatform.product.api.UnitLinkedPlan;
import tz.co.nlolo.lifeplatform.product.api.DepositPlan;
import tz.co.nlolo.lifeplatform.product.api.CashValuePlan;
import tz.co.nlolo.lifeplatform.product.api.PayoutPlan;
import tz.co.nlolo.lifeplatform.product.api.PayoutTerms;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.FrequencyLoading;
import tz.co.nlolo.lifeplatform.product.api.Ifrs17Terms;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.TiraFiling;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.ProductSnapshotView;
import tz.co.nlolo.lifeplatform.product.api.ProductSummaryView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
public class ProductController {

    private final ProductApi productApi;

    public ProductController(ProductApi productApi) {
        this.productApi = productApi;
    }

    @GetMapping("/products")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<List<ProductSummaryView>> listProducts(@RequestParam(required = false) ProductCategory category) {
        return ResponseEntity.ok(productApi.listActiveProducts(category));
    }

    /**
     * The products created but never published.
     *
     * <p>Authoring is two phases — create the definition, then publish a version — and only
     * the second makes a product ACTIVE and therefore visible through {@code GET /products}.
     * Abandoning it left a DRAFT that no endpoint on this platform would return, while
     * {@code ux_product_code} kept holding its code: the code was burned, and the product
     * could be neither seen, finished nor removed. This is the list that makes it reachable
     * again, so the publish form can be reopened against it.
     *
     * <p>ADMIN, matching {@link #createProduct} and {@link #publishVersion}. It is deliberately
     * a separate path rather than a {@code status} parameter on the catalogue endpoint above:
     * that one answers to {@code REALM_CUSTOMERS} and {@code REALM_AGENTS}, and an unlaunched
     * product is not something a policyholder or a tied agent gets to enumerate.
     */
    @GetMapping("/products/drafts")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<List<ProductSummaryView>> listDraftProducts() {
        return ResponseEntity.ok(productApi.listDraftProducts());
    }

    /**
     * Authoring a product. ADMIN, and this is the endpoint that finally makes that role mean
     * something.
     *
     * <p>It was {@code hasRole('REALM_STAFF')}, so any staff member could create a product —
     * while PRODUCT.md described ADMIN as "everything a finance officer sees, PLUS product
     * authoring and configuration". That sentence was simply false: authoring was open to
     * everyone, and ADMIN carried no capability FINANCE_OFFICER lacked, on any endpoint. The
     * documented model is the correct one, so the code moves to it rather than the doc bending
     * to the code.
     *
     * <p>ADMIN alone rather than the {@code FINANCE_OFFICER or ADMIN} pair used everywhere else:
     * pricing a life product is rare actuarial set-up, not a finance officer's daily work, and
     * widening it to finance would leave ADMIN decorative again.
     *
     * <p>Every product READ stays exactly as it was. Issuing a policy needs the catalogue, the
     * active snapshot and a premium quote, so gating those would break underwriting for the
     * roles that must never be blocked from it.
     */
    @PostMapping("/products")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<ProductSummaryView> createProduct(@Valid @RequestBody CreateProductRequest request,
                                                              @AuthenticationPrincipal Jwt jwt) {
        ProductSummaryView view = productApi.createProduct(request.productCode(), request.productName(), request.category(),
            request.portfolioCode(), request.defaultCurrency(), jwt.getSubject());
        if (request.description() != null && !request.description().isBlank()) {
            view = productApi.describeProduct(view.productId(), request.description());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    /** Body of a description change. */
    public record DescriptionRequest(@jakarta.validation.constraints.Size(max = 2000) String description) {}

    /**
     * What the product is, for staff choosing it (V35, 2026-10-26). ADMIN, as all product authoring is; optional, and a
     * blank one clears it. It changes no price and no term, so a draft or an active product alike may be described.
     */
    @PutMapping("/products/{productId}/description")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<ProductSummaryView> describeProduct(@PathVariable UUID productId,
                                                              @Valid @RequestBody DescriptionRequest request) {
        return ResponseEntity.ok(productApi.describeProduct(productId, request.description()));
    }

    /** Publishing a version prices the product and puts it in force — same gate as authoring it. */
    @PostMapping("/products/{productId}/versions")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<Void> publishVersion(@PathVariable UUID productId, @Valid @RequestBody PublishVersionRequest request,
                                                @AuthenticationPrincipal Jwt jwt) {
        productApi.publishVersion(productId, request.ifrsMeasurementModel(), request.effectiveDate(), request.retirementDate(),
            request.ratingTable().stream().map(r -> new ProductApi.RatingFactorInput(r.factorType(), r.band(), r.multiplier(),
                r.ageFrom(), r.ageTo(), r.sumAssuredFrom(), r.sumAssuredTo())).collect(Collectors.toList()),
            request.benefitSchedule().stream().map(b -> new ProductApi.BenefitInput(b.benefitType(),
                b.calculationMethod(), b.percent(), b.flatAmount())).collect(Collectors.toList()),
            request.fundDefinitions() != null
                ? request.fundDefinitions().stream().map(f -> new ProductApi.FundInput(f.fundCode(), f.currentNav())).collect(Collectors.toList())
                : null,
            request.baseRates() != null
                ? request.baseRates().stream().map(b -> new ProductApi.BaseRateInput(b.ageFrom(), b.ageTo(), b.sex(), b.smokerStatus(), b.ratePerMille(), b.termFromMonths(), b.termToMonths())).collect(Collectors.toList())
                : List.of(),
            // Never null downstream: an omitted block means an unbounded version, which is
            // a real design rather than a missing answer.
            request.eligibility() != null ? request.eligibility().toBounds() : EligibilityBounds.none(),
            // Same rule: an omitted block means a version that charges every frequency the same,
            // which is a real pricing decision and what every version published before V11 does.
            request.frequencyLoading() != null
                ? new FrequencyLoading(request.frequencyLoading().monthlyPercent(),
                                        request.frequencyLoading().quarterlyPercent())
                : FrequencyLoading.none(),
            // Required, with no fallback: a version may not exist without the filing that
            // authorises it. @NotNull on the request rejects an absent block at the edge, so
            // this dereference is safe.
            new TiraFiling(request.tiraFiling().reference(), request.tiraFiling().approvalDate()),
            request.cashValue() != null ? request.cashValue().toPlan() : CashValuePlan.none(),
            // ALWAYS authored from here, even when both blocks are absent: that is what makes an
            // individual version with no free-look period a 422 at the edge rather than a product
            // nobody can cancel. The internal overloads pass none() and stay exempt.
            PayoutPlan.authored(
                request.payoutTerms() != null ? request.payoutTerms().toTerms() : PayoutTerms.none(),
                request.payoutSchedule() != null
                    ? request.payoutSchedule().stream().map(PayoutRowRequest::toInput).toList()
                    : List.of()),
            request.accumulation() != null ? request.accumulation().toPlan() : AccumulationPlan.none(),
            request.deposit() != null ? request.deposit().toPlan() : DepositPlan.none(),
            request.bonus() != null ? request.bonus().toPlan() : BonusPlan.none(),
            request.annuity() != null ? request.annuity().toPlan() : AnnuityPlan.none(),
            request.funeral() != null ? request.funeral().toPlan() : FuneralPlan.none(),
            request.unitLinked() != null ? request.unitLinked().toPlan() : UnitLinkedPlan.none(),
            // IFRS 17 I2: both optional -- remaining contracts, and the register's model.
            new Ifrs17Terms(request.expectedProfitabilityBucket(), request.measurementModelOverride(),
                request.survivalInvestmentComponentPercent()),
            request.education() != null ? request.education().toBasis()
                : tz.co.nlolo.lifeplatform.product.api.EducationBasis.none(),
            jwt.getSubject());
        // The description this version was published with: the product's from now on, and the version's own history.
        productApi.describeNewestVersion(productId, request.description());
        productApi.limitNewestVersionLoans(productId, request.maxLoanToValuePercent());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    /**
     * One product by id, so a screen holding an id can show a NAME.
     *
     * <p>Nothing could. {@code /products} is the catalogue and is keyed by nothing;
     * {@code /active-snapshot} below takes an id but its view carries no code and no name.
     * So the underwriting queue rendered a column of uuids, and the case detail rail printed
     * one with a note saying no lookup existed — on the screen where an underwriter decides
     * whether to accept the risk.
     *
     * <p>Same gate as the catalogue, NOT the ADMIN gate on {@code /products/drafts}: what
     * drafts protects is enumeration of unlaunched products, and resolving a single id the
     * caller already holds enumerates nothing. It is declared BEFORE the {@code {productId}}
     * paths that follow only for readability — Spring matches the literal {@code /drafts}
     * segment above ahead of this variable regardless of declaration order.
     */
    @GetMapping("/products/{productId}")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<ProductSummaryView> getProduct(@PathVariable UUID productId) {
        return ResponseEntity.ok(productApi.getProduct(productId));
    }

    /** Body of a portfolio correction. */
    public record PortfolioRequest(tz.co.nlolo.lifeplatform.product.api.PortfolioCode portfolioCode) {}

    /**
     * Correct a DRAFT product's IFRS 17 portfolio (2026-10-09). Without it, a savings product created in the defaulted END
     * portfolio could neither be published (the savings-portfolio rule) nor fixed. 400 once a version is published.
     */
    @PutMapping("/products/{productId}/portfolio")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<ProductSummaryView> changePortfolio(@PathVariable UUID productId,
                                                              @RequestBody PortfolioRequest request) {
        if (request.portfolioCode() == null) {
            throw new IllegalArgumentException("Name the portfolio");
        }
        return ResponseEntity.ok(productApi.changePortfolio(productId, request.portfolioCode()));
    }

    /** Body of the online listing: offered to customers or not, what it is for, its key benefits (V31). */
    public record OnlineListingRequest(boolean available, String summary, List<String> benefits) {}

    /** How the customer portal offers the product (2026-10-08, the customer portal design step 5). */
    @GetMapping("/products/{productId}/online-listing")
    @PreAuthorize("@access.can('products.view')")
    public ResponseEntity<tz.co.nlolo.lifeplatform.product.api.OnlineListingView> onlineListing(@PathVariable UUID productId) {
        return ResponseEntity.ok(productApi.onlineListing(productId));
    }

    /** ADMIN, like the rest of product authoring: what customers are offered is a product decision. */
    @PutMapping("/products/{productId}/online-listing")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<tz.co.nlolo.lifeplatform.product.api.OnlineListingView> describeOnline(@PathVariable UUID productId,
            @RequestBody OnlineListingRequest request) {
        return ResponseEntity.ok(productApi.describeOnline(productId, request.available(), request.summary(),
            request.benefits()));
    }

    /** Every published version, the most recently published first, the one priced today marked current (2026-10-08). */
    @GetMapping("/products/{productId}/versions")
    @PreAuthorize("@access.can('products.view')")
    public ResponseEntity<java.util.List<tz.co.nlolo.lifeplatform.product.api.ProductVersionSummaryView>> listVersions(
            @PathVariable UUID productId) {
        return ResponseEntity.ok(productApi.listVersions(productId));
    }

    @GetMapping("/products/{productId}/active-snapshot")
    @PreAuthorize("hasRole('REALM_CUSTOMERS') or hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<ProductSnapshotView> getActiveSnapshot(@PathVariable UUID productId, @RequestParam(required = false) LocalDate effectiveDate) {
        return ResponseEntity.ok(productApi.getActiveSnapshot(productId, effectiveDate));
    }

    /**
     * 200, not 201: nothing is created. Persists nothing, publishes nothing, and
     * takes NO `Idempotency-Key` -- it is a calculation, so replaying it is free and
     * there is no duplicate to prevent. The frontend interceptor that asserts the
     * header on the six endpoints that hard-require it must not gain a seventh entry
     * for this path, or a live-pricing form throws on every keystroke.
     *
     * POST rather than GET despite being a read, because the body carries
     * `dateOfBirth`, `sex` and `smokerStatus`. A GET would put those in a URL, and
     * therefore into access logs, proxy logs and browser history.
     */
    @PostMapping("/products/{productId}/premium-quote")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<ProductApi.PremiumQuoteView> quotePremium(@PathVariable UUID productId,
                                                                    @Valid @RequestBody PremiumQuoteRequest request) {
        return ResponseEntity.ok(productApi.quotePremium(new ProductApi.PremiumQuoteInput(
            productId, request.sumAssuredAmount(), request.sumAssuredCurrency(), request.dateOfBirth(),
            request.sex(), request.smokerStatus(), request.occupationClass(),
            request.frequency(), request.asOf(), request.policyTermMonths())));
    }

    /**
     * The rating basis for one version, for actuarial and product review.
     *
     * Kept OFF `ProductSnapshot`, which Underwriting and Billing consume on the
     * issuance and billing path: fattening it with rate tables would make every
     * consumer carry data exactly one screen needs, and it could not be role-scoped
     * because Billing must keep reading it. This can be, and is.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/rating")
    @PreAuthorize("@access.can('products.view')")
    public ResponseEntity<ProductApi.VersionRatingView> getVersionRating(@PathVariable UUID productId,
                                                                         @PathVariable UUID versionId) {
        return ResponseEntity.ok(productApi.getVersionRating(productId, versionId));
    }

    /**
     * An ANNUITY version's forms and frequencies, for the case form (product step 5). 404
     * NOT_AN_ANNUITY for any other version -- an answer the console reads as "no annuity fields".
     * Agents open cases too, so they may read it; the rate rows are not here (see the response).
     */
    /**
     * Whether a version carries a cash-value table, and from which policy year it pays (2026-10-19). The policy page
     * said "nothing until the first two or three full years" on every endowment, whole life and education plan --
     * including the ones whose version has no table and so will never have a value. 200 either way: no table is an
     * answer, not an error.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/cash-value")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public CashValueTermsResponse getCashValueTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        return productApi.getCashValueConfig(versionId)
            .map(c -> new CashValueTermsResponse(true, c.minYearsForValue(), c.basisReference()))
            .orElse(new CashValueTermsResponse(false, null, null));
    }

    /** {@code hasTable} false: the version has no cash-value table, so a policy on it has no surrender value. */
    public record CashValueTermsResponse(boolean hasTable, Integer minYearsForValue, String basisReference) {}

    /**
     * Whether a version is a term account, and the band a case's rate must fall in (2026-10-21) -- for the case form's
     * Rate field. 200 either way: not a term account is an answer, not an error.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/term-account")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public TermAccountTermsResponse getTermAccountTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        var plan = productApi.resolveAccumulationPlan(versionId);
        return plan.isTermAccount()
            ? new TermAccountTermsResponse(true, plan.minRatePercent(), plan.maxRatePercent())
            : new TermAccountTermsResponse(false, null, null);
    }

    public record TermAccountTermsResponse(boolean termAccount, java.math.BigDecimal minRatePercent,
                                           java.math.BigDecimal maxRatePercent) {}

    /**
     * What a version's policies build up and pay back (2026-10-29): with-profits bonus rules, the cash-value table, the
     * payout schedule, savings-account terms and a deposit's rate grid. Each was published with the version and then
     * shown nowhere -- an endowment's bonus method or surrender table could be read only in the database. Each part is
     * null (the grid empty) when the version has none, so a term life version answers with nothing at all.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/value-terms")
    @PreAuthorize("@access.can('products.view')")
    public ValueTermsResponse getValueTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        BonusPlan bonus = productApi.resolveBonusPlan(versionId);
        CashValuePlan cashValue = productApi.resolveCashValuePlan(versionId);
        PayoutPlan payouts = productApi.resolvePayoutPlan(versionId);
        AccumulationPlan account = productApi.resolveAccumulationPlan(versionId);
        return new ValueTermsResponse(
            bonus.participating()
                ? new BonusTerms(bonus.method(), bonus.paidUpParticipates(), bonus.surrenderBasis(), bonus.surrenderRows())
                : null,
            cashValue.isPresent()
                ? new CashValueTable(cashValue.basisReference(), cashValue.basisDate(), cashValue.paidUpBasis(),
                    cashValue.minYearsForValue(), cashValue.rows())
                : null,
            payouts.authored() ? new PayoutTermsResponse(payouts.terms(), payouts.rows()) : null,
            account.isAccount()
                ? new AccountTerms(account.guaranteedRatePercent(), account.minimumBalance(), account.minRatePercent(),
                    account.maxRatePercent(), account.accountChargeIds().isEmpty() ? account.charges() : List.of(),
                    !account.accountChargeIds().isEmpty())
                : null,
            productApi.resolveDepositPlan(versionId).rows());
    }

    public record ValueTermsResponse(BonusTerms bonus, CashValueTable cashValue, PayoutTermsResponse payouts,
                                     AccountTerms account,
                                     List<tz.co.nlolo.lifeplatform.product.api.DepositRateRow> depositRates) {}

    public record BonusTerms(tz.co.nlolo.lifeplatform.product.api.BonusMethod method, boolean paidUpParticipates,
                             tz.co.nlolo.lifeplatform.product.api.BonusSurrenderBasis surrenderBasis,
                             List<tz.co.nlolo.lifeplatform.product.api.BonusSurrenderRow> surrenderRows) {}

    public record CashValueTable(String basisReference, LocalDate basisDate, String paidUpBasis, Integer minYearsForValue,
                                 List<tz.co.nlolo.lifeplatform.product.api.CashValueRowInput> rows) {}

    public record PayoutTermsResponse(PayoutTerms terms, List<tz.co.nlolo.lifeplatform.product.api.PayoutRowInput> rows) {}

    /**
     * {@code charges} are the version's own charge rows; empty when {@code usesAccountCharges}, whose Account charges
     * the page already lists.
     */
    public record AccountTerms(java.math.BigDecimal guaranteedRatePercent, java.math.BigDecimal minimumBalance,
                               java.math.BigDecimal minRatePercent, java.math.BigDecimal maxRatePercent,
                               List<tz.co.nlolo.lifeplatform.product.api.AccumulationChargeRow> charges,
                               boolean usesAccountCharges) {}

    @GetMapping("/products/{productId}/versions/{versionId}/annuity")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<AnnuityTermsResponse> getAnnuityTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        AnnuityPlan plan = productApi.resolveAnnuityPlan(versionId);
        if (!plan.annuity()) {
            throw new NotAnAnnuityException(versionId);
        }
        return ResponseEntity.ok(AnnuityTermsResponse.from(plan));
    }

    /**
     * A FUNERAL version's plans, premium table, role rules and claim rules, for the product screen and the
     * case form. 404 NOT_A_FUNERAL_PRODUCT for any other version. Agents sell this product, so they may read it.
     */
    /**
     * A UNIT_LINKED version's terms -- funds, allocation, fee, mortality, death and lapse rules -- for the product
     * screen and the case form. 404 NOT_A_UNIT_LINKED_PRODUCT for any other version.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/unit-linked")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<UnitLinkedPlan> getUnitLinkedTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        UnitLinkedPlan plan = productApi.resolveUnitLinkedPlan(versionId);
        if (!plan.unitLinked()) {
            throw new NotAUnitLinkedProductException(versionId);
        }
        return ResponseEntity.ok(plan);
    }

    @GetMapping("/products/{productId}/versions/{versionId}/funeral")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<FuneralTermsResponse> getFuneralTerms(@PathVariable UUID productId, @PathVariable UUID versionId) {
        FuneralPlan plan = productApi.resolveFuneralPlan(versionId);
        if (!plan.funeral()) {
            throw new NotAFuneralProductException(versionId);
        }
        return ResponseEntity.ok(FuneralTermsResponse.from(plan));
    }

    /**
     * Price a family on one plan: a line per life, the total and the instalment. Read-only, so agents and
     * any staff member may quote. 422 FUNERAL_QUOTE_REFUSED says what the plan will not cover.
     */
    /**
     * Price a group funeral scheme and check every family against the plan, before it is proposed (2026-10-19).
     * Read-only, so agents and any staff member may quote, as the family quote. 422 FUNERAL_QUOTE_REFUSED for a version
     * not sold to groups, a plan it does not offer, or a plan with no group rate; a family the plan will not take is
     * NOT an error -- it comes back named in {@code problems}, so the form can say so while it is being typed.
     */
    @PostMapping("/products/{productId}/versions/{versionId}/group-funeral-quote")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<tz.co.nlolo.lifeplatform.product.api.GroupFuneralQuote> quoteGroupFuneral(
            @PathVariable UUID productId, @PathVariable UUID versionId,
            @Valid @RequestBody GroupFuneralQuoteRequest request) {
        if (!productApi.resolveFuneralPlan(versionId).funeral()) {
            throw new NotAFuneralProductException(versionId);
        }
        return ResponseEntity.ok(productApi.quoteGroupFuneral(versionId,
            request.toInput(java.time.LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")))));
    }

    /**
     * An education-formula version's assumptions (BUMACO education cover, 2026-12-17), for the publish review and the
     * quote calculator. 404 NOT_AN_EDUCATION_FORMULA_PRODUCT for any other version.
     */
    @GetMapping("/products/{productId}/versions/{versionId}/education")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<tz.co.nlolo.lifeplatform.product.api.EducationBasis> getEducationTerms(
            @PathVariable UUID productId, @PathVariable UUID versionId) {
        tz.co.nlolo.lifeplatform.product.api.EducationBasis basis = productApi.resolveEducationBasis(versionId);
        if (!basis.education()) {
            throw new NotAnEducationFormulaProductException(versionId);
        }
        return ResponseEntity.ok(basis);
    }

    /**
     * Price one customer's choices on an education-formula version. Read-only, so agents and any staff member may
     * quote, as the funeral quote. 422 EDUCATION_QUOTE_REFUSED says what the plan will not price.
     */
    @PostMapping("/products/{productId}/versions/{versionId}/education-quote")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<tz.co.nlolo.lifeplatform.product.api.EducationQuote> quoteEducation(
            @PathVariable UUID productId, @PathVariable UUID versionId,
            @Valid @RequestBody EducationQuoteRequest request) {
        if (!productApi.resolveEducationBasis(versionId).education()) {
            throw new NotAnEducationFormulaProductException(versionId);
        }
        return ResponseEntity.ok(productApi.quoteEducation(versionId, request.toInput(),
            request.ageAtEntry(java.time.LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")))));
    }

    @PostMapping("/products/{productId}/versions/{versionId}/funeral-quote")
    @PreAuthorize("hasRole('REALM_AGENTS') or @access.can('products.view')")
    public ResponseEntity<FuneralQuote> quoteFuneral(@PathVariable UUID productId, @PathVariable UUID versionId,
                                                     @Valid @RequestBody FuneralQuoteRequest request) {
        if (!productApi.resolveFuneralPlan(versionId).funeral()) {
            throw new NotAFuneralProductException(versionId);
        }
        return ResponseEntity.ok(productApi.quoteFuneral(versionId,
            request.toInput(java.time.LocalDate.now(java.time.ZoneId.of("Africa/Dar_es_Salaam")))));
    }

    /**
     * Set (or clear) a version's policy-term exclusion windows.
     *
     * <p>Without this the windows could only be set by writing SQL, which made the claims
     * exclusion gate inert in any real deployment: a product ships with both windows null,
     * {@code ExclusionWindows.openAt} then returns nothing, and every exclusion decline an
     * assessor tries to record is refused for citing a window that is not open. For credit life
     * that is not a minor gap — below the free cover limit nobody is underwritten, so these two
     * windows are the entire anti-selection control the product has.
     *
     * <p>PUT, not POST: setting them is idempotent and replaces both values together. Sending one
     * field alone clears the other, deliberately — these are the version's exclusions as a whole,
     * and a partial update would make "no suicide exclusion" indistinguishable from "I did not
     * mention it".
     *
     * <p>ADMIN, matching every other write on this controller. A version's exclusions are a
     * priced term of the product, and the same separation-of-duties argument that gates
     * publishVersion applies unchanged.
     *
     * <p>Read them back through {@code GET /products/{productId}/active-snapshot}, which returns
     * {@code ProductSnapshotView} and so already carries both fields.
     */
    @PutMapping("/products/{productId}/versions/{versionId}/exclusion-periods")
    @PreAuthorize("@access.can('products.manage')")
    public ResponseEntity<Void> setExclusionPeriods(@PathVariable UUID productId,
                                                     @PathVariable UUID versionId,
                                                     @Valid @RequestBody SetExclusionPeriodsRequest request,
                                                     @AuthenticationPrincipal Jwt jwt) {
        // productId is in the path for URL consistency with the sibling rating endpoint and is
        // deliberately not passed down: setExclusionPeriods resolves the version by id and scopes
        // it by tenant, so accepting productId as a second key would let a caller pass a pair that
        // disagrees and leave the two checks to argue about which one wins.
        productApi.setExclusionPeriods(versionId, request.suicideExclusionMonths(),
            request.preExistingExclusionMonths(), jwt.getSubject());
        return ResponseEntity.noContent().build();
    }
}
