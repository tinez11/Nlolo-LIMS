package tz.co.nlolo.lifeplatform.underwriting;

import tz.co.nlolo.lifeplatform.product.api.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static tz.co.nlolo.lifeplatform.ProductFilingFixture.ANY_FILING;

/**
 * An education-formula product (education formula cover), published the way the wizard publishes one: death at 75% of
 * the target, disability and critical illness at 75% only where the basis offers them, and the education fund at
 * maturity. Callers set the tenant; the classes using it list product V36 and underwriting V25 in their migrations.
 */
public final class EducationTestFixtures {

    private EducationTestFixtures() {}

    /** @return {productId, versionId} */
    public static UUID[] publish(ProductApi productApi, EducationBasis basis) {
        ProductSummaryView product = productApi.createProduct("EDU-" + UUID.randomUUID().toString().substring(0, 8),
            "Elimu Cover", ProductCategory.EDUCATION_SAVINGS, "TZS", "actuary");
        BigDecimal p75 = new BigDecimal("75");
        List<ProductApi.BenefitInput> benefits = new ArrayList<>(List.of(
            new ProductApi.BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, p75, null)));
        if (basis.offersPtd()) benefits.add(
            new ProductApi.BenefitInput(BenefitType.DISABILITY, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, p75, null));
        if (basis.offersCi()) benefits.add(
            new ProductApi.BenefitInput(BenefitType.CRITICAL_ILLNESS, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, p75, null));
        productApi.publishVersion(product.productId(), IfrsMeasurementModel.GMM, LocalDate.now(), null, List.of(),
            benefits, null, List.of(), new EligibilityBounds(20, 55, 60, 240, null, null), FrequencyLoading.none(),
            ANY_FILING, CashValuePlan.none(),
            PayoutPlan.authored(new PayoutTerms(15, null, null, null), List.of(new PayoutRowInput(PayoutKind.MATURITY,
                null, null, PayoutAmountBasis.PERCENT_OF_SA, new BigDecimal("100"), null))),
            AccumulationPlan.none(), DepositPlan.none(), BonusPlan.none(), AnnuityPlan.none(), FuneralPlan.none(),
            UnitLinkedPlan.none(), Ifrs17Terms.DEFAULT, basis, "actuary");
        return new UUID[] {product.productId(),
            productApi.getActiveSnapshot(product.productId(), LocalDate.now()).productVersionId()};
    }
}
