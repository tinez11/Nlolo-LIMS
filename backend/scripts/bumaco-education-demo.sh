#!/usr/bin/env bash
# ELIMU COVER (test figures) -- the education plan priced by the actuary's formula, not a rate card.
#
# Authored 2026-12-17 (education formula, Step 1). Real REST API, real sign-in token, the way
# seed-dev-data.sh works.
#
# THE FIGURES are the provisional ones in the actuary's workbook
# (.scratch/education-annuity/reference/BUMACO_Education_Fixed_Premium - Copy.xlsx), for TESTING
# ONLY: the actuary confirms them before anything is sold.
#
# WHAT IT PROVES. It publishes an education-formula version with the workbook's assumptions, then
# asks for the workbook's own sample quote -- parent aged 30, five years, target 100,000,000, paid
# monthly, sold by an agent, no riders, paid out as four yearly instalments -- and checks the two
# figures the workbook shows:
#
#   Premium per month    1,496,276.53
#   Each instalment     27,591,412.77   (x 4 = 110,365,651.08 with the system's rounding; the sheet
#                                        shows .09 because it rounds each part separately)
#
# What it does NOT do yet: open a case or issue a policy. An education-formula product is refused
# at proposal until Step 2 (the calculator on the quote, the case and the policy) is built.
#
# Run it with the dev stack up (infra, V36 applied, and the backend on 8080 with the local profile):
#   ./scripts/bumaco-education-demo.sh
set -euo pipefail
cd "$(dirname "$0")/.."

API="${API_URL:-http://localhost:8080}"

uuid() {
  if [ -r /proc/sys/kernel/random/uuid ]; then cat /proc/sys/kernel/random/uuid
  elif command -v uuidgen >/dev/null 2>&1; then uuidgen | tr 'A-Z' 'a-z'
  else od -An -N16 -tx1 /dev/urandom | tr -d ' \n' | sed -E 's/(.{8})(.{4})(.{4})(.{4})(.{12})/\1-\2-\3-\4-\5/'
  fi
}

api() {
  local token="$1" method="$2" path="$3" body="${4:-}"
  if [ -n "$body" ]; then
    curl -sf -X "$method" "$API$path" -H "Authorization: Bearer $token" \
      -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuid)" -d "$body"
  else
    curl -sf -X "$method" "$API$path" -H "Authorization: Bearer $token"
  fi
}

jsonval() { grep -o "\"$2\" *: *\"[^\"]*\"" <<<"$1" | head -1 | sed -E 's/.*: *"([^"]*)"/\1/'; }

source scripts/seed-lib.sh   # token_for: a real token for a dev test user
STAFF_ADMIN_TOKEN=$(token_for staff.admin)
STAFF_FINANCE_TOKEN=$(token_for staff.finance)
[ -n "$STAFF_ADMIN_TOKEN" ] || { echo "Could not get a staff.admin token" >&2; exit 1; }

SUFFIX=$(date +%H%M%S)

echo "=== Step 1: Author the product ==="
PRODUCT_JSON=$(api "$STAFF_ADMIN_TOKEN" POST "/products" \
  "{\"productCode\":\"ELIMUF-$SUFFIX\",\"productName\":\"Elimu Cover (test figures)\",\"category\":\"EDUCATION_SAVINGS\",\"portfolioCode\":\"END\",\"defaultCurrency\":\"TZS\"}")
PRODUCT_ID=$(jsonval "$PRODUCT_JSON" productId)
echo "productId=$PRODUCT_ID"
[ -n "$PRODUCT_ID" ] || { echo "Product was not created: $PRODUCT_JSON" >&2; exit 1; }

echo "=== Step 2: Publish the education-formula version ==="
# No base rates, no rating rows: the formula prices from the assumptions alone, and the server
# refuses a version that carries both. The benefits are fixed by the assumptions -- death, and
# disability and critical illness because they are offered, each at 75% of the target -- and the
# one payout row is the education money at maturity.
VERSION_RESP=$(curl -sfi -X POST "$API/products/$PRODUCT_ID/versions" \
  -H "Authorization: Bearer $STAFF_ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuid)" -d '{
    "ifrsMeasurementModel":"GMM","effectiveDate":"2026-01-01",
    "payoutTerms":{"freeLookDays":15},
    "tiraFiling":{"reference":"TIRA/DEMO/ELIMU-F/0001","approvalDate":"2026-01-01"},
    "eligibility":{"minEntryAge":20,"maxEntryAge":55,"minTermMonths":60,"maxTermMonths":240},
    "ratingTable":[],
    "benefitSchedule":[
      {"benefitType":"DEATH","calculationMethod":"PERCENTAGE_OF_SUM_ASSURED","percent":75},
      {"benefitType":"DISABILITY","calculationMethod":"PERCENTAGE_OF_SUM_ASSURED","percent":75},
      {"benefitType":"CRITICAL_ILLNESS","calculationMethod":"PERCENTAGE_OF_SUM_ASSURED","percent":75}
    ],
    "payoutSchedule":[{"kind":"MATURITY","amountBasis":"PERCENT_OF_SA","amountValue":100}],
    "education":{
      "discountRatePercent":9,"profitMarginPercent":5,"initialExpense":25000,"monthlyAdminExpense":3000,
      "expenseInflationPercent":5,"collectionExpensePercent":1,"deathProbabilityPercent":0.89,
      "ptdProbabilityPercent":0.2,"ciProbabilityPercent":0.3,"immediateBenefitPercent":75,
      "savingsCommissionFirstYearPercent":2,"savingsCommissionRenewalPercent":0.5,
      "protectionCommissionFirstYearPercent":15,"protectionCommissionRenewalPercent":5,
      "capitalAllowancePercent":0.1,"annuityCreditingRatePercent":7,
      "offersPtd":true,"offersCi":true,"offersInflation":true,"offersInstalments":true}
  }')
echo "$VERSION_RESP" | head -1

SNAPSHOT_JSON=$(api "$STAFF_FINANCE_TOKEN" GET "/products/$PRODUCT_ID/active-snapshot")
VERSION_ID=$(jsonval "$SNAPSHOT_JSON" productVersionId)
echo "productVersionId=$VERSION_ID"
[ -n "$VERSION_ID" ] || { echo "No active snapshot: $SNAPSHOT_JSON" >&2; exit 1; }

echo "=== Step 3: Quote the workbook sample ==="
# asOf pins the age: born 1996-01-01, so 30 on 2026-12-17 whatever day the demo is run.
QUOTE_JSON=$(api "$STAFF_FINANCE_TOKEN" POST "/products/$PRODUCT_ID/versions/$VERSION_ID/education-quote" \
  '{"dateOfBirth":"1996-01-01","asOf":"2026-12-17","mode":"TARGET","amount":100000000,"termYears":5,
    "frequency":"MONTHLY","channel":"AGENT","ptd":false,"ci":false,
    "payout":"INSTALMENTS","instalmentYears":4,"instalmentFrequency":"ANNUAL"}')
echo "quote: $QUOTE_JSON" | head -c 800; echo

FAILED=0
for expected in 1496276.53 27591412.77; do
  if grep -q "$expected" <<<"$QUOTE_JSON"; then echo "  ok   $expected"
  else echo "  MISSING $expected" >&2; FAILED=1; fi
done

echo
echo "Elimu Cover (test figures) is published and quotes the workbook sample."
echo "  Product:  $PRODUCT_ID"
echo "  Version:  $VERSION_ID"
exit $FAILED
