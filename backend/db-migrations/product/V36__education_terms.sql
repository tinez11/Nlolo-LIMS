-- BUMACO education cover (2026-12-17): an education-formula version's assumptions -- the workbook's Assumptions tab --
-- one row per version, every rate a percent. Absent on every other version, and read only once the category says
-- EDUCATION_SAVINGS, so no test class that never publishes one needs this file.
CREATE TABLE product.education_terms (
    product_version_id                     UUID PRIMARY KEY REFERENCES product.product_version(product_version_id),
    tenant_id                              UUID NOT NULL,
    discount_rate_percent                  NUMERIC(9,6) NOT NULL CHECK (discount_rate_percent > 0 AND discount_rate_percent <= 50),
    profit_margin_percent                  NUMERIC(9,6) NOT NULL CHECK (profit_margin_percent >= 0 AND profit_margin_percent < 50),
    initial_expense                        NUMERIC(19,2) NOT NULL CHECK (initial_expense >= 0),
    monthly_admin_expense                  NUMERIC(19,2) NOT NULL CHECK (monthly_admin_expense >= 0),
    expense_inflation_percent              NUMERIC(9,6) NOT NULL CHECK (expense_inflation_percent BETWEEN 0 AND 100),
    collection_expense_percent             NUMERIC(9,6) NOT NULL CHECK (collection_expense_percent BETWEEN 0 AND 100),
    death_probability_percent              NUMERIC(9,6) NOT NULL CHECK (death_probability_percent > 0 AND death_probability_percent < 100),
    ptd_probability_percent                NUMERIC(9,6) NOT NULL CHECK (ptd_probability_percent >= 0 AND ptd_probability_percent < 100),
    ci_probability_percent                 NUMERIC(9,6) NOT NULL CHECK (ci_probability_percent >= 0 AND ci_probability_percent < 100),
    immediate_benefit_percent              NUMERIC(9,6) NOT NULL CHECK (immediate_benefit_percent > 0 AND immediate_benefit_percent <= 100),
    savings_commission_first_year_percent  NUMERIC(9,6) NOT NULL CHECK (savings_commission_first_year_percent BETWEEN 0 AND 100),
    savings_commission_renewal_percent     NUMERIC(9,6) NOT NULL CHECK (savings_commission_renewal_percent BETWEEN 0 AND 100),
    protection_commission_first_year_percent NUMERIC(9,6) NOT NULL CHECK (protection_commission_first_year_percent BETWEEN 0 AND 100),
    protection_commission_renewal_percent  NUMERIC(9,6) NOT NULL CHECK (protection_commission_renewal_percent BETWEEN 0 AND 100),
    capital_allowance_percent              NUMERIC(9,6) NOT NULL CHECK (capital_allowance_percent BETWEEN 0 AND 100),
    annuity_crediting_rate_percent         NUMERIC(9,6) NOT NULL CHECK (annuity_crediting_rate_percent BETWEEN 0 AND 50),
    offers_ptd                             BOOLEAN NOT NULL,
    offers_ci                              BOOLEAN NOT NULL,
    offers_inflation                       BOOLEAN NOT NULL,
    offers_instalments                     BOOLEAN NOT NULL
);

ALTER TABLE product.education_terms ENABLE ROW LEVEL SECURITY;
CREATE POLICY education_terms_tenant_isolation ON product.education_terms
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT SELECT, INSERT ON product.education_terms TO app_role;
