#!/usr/bin/env bash
# ELIMU COVER (test figures) -- the whole product, end to end, on the dev stack (education formula cover, Step 4).
#
# Authored 2026-12-17. Real REST API, real sign-in tokens, as seed-dev-data.sh works.
#
# WHAT IT PROVES. A parent buys an education plan: target 100,000,000, five years, monthly, with critical illness,
# the education money paid as four yearly instalments, a beneficiary named. The first premium is paid through the mock
# mobile-money rail and confirmed by a second finance person. The parent then dies: a death claim is registered,
# assessed and settled at 75% of the target. Then it checks what the plan promises:
#
#   - the policy is still ACTIVE (not closed), with its claim recorded;
#   - nothing is left owed: no premium invoice is due, overdue or in grace;
#   - the four education instalments are all still scheduled, each for the beneficiary.
#
# The SMS allowlist keeps every text here from leaving the dev box (the numbers are made up).
#
# Run it with the dev stack up (infra; product V36, underwriting V25, policy V46-V48 and benefitpayout V7 applied;
# the backend on 8080 with the local profile):
#   ./scripts/bumaco-education-claim-demo.sh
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
ADMIN=$(token_for staff.admin)
FINANCE=$(token_for staff.finance)
APPROVER=$(token_for staff.finance-approver)
SENIOR=$(token_for staff.senior)
UNDERWRITER=$(token_for staff.underwriter)
ASSESSOR=$(token_for staff.assessor)
MANAGER=$(token_for staff.manager)

SUFFIX=$(date +%H%M%S)
FAILED=0
check() {   # check <description> <condition-exit-code>
  if [ "$2" = 0 ]; then echo "  ok   $1"; else echo "  FAIL $1" >&2; FAILED=1; fi
}

echo "=== 1. The product ==="
PRODUCT_ID=$(jsonval "$(api "$ADMIN" POST "/products" \
  "{\"productCode\":\"ELIMUC-$SUFFIX\",\"productName\":\"Elimu Cover (test figures)\",\"category\":\"EDUCATION_SAVINGS\",\"portfolioCode\":\"END\",\"defaultCurrency\":\"TZS\"}")" productId)
api "$ADMIN" POST "/products/$PRODUCT_ID/versions" '{
    "ifrsMeasurementModel":"GMM","effectiveDate":"2026-01-01",
    "payoutTerms":{"freeLookDays":15},
    "tiraFiling":{"reference":"TIRA/DEMO/ELIMU-C/0001","approvalDate":"2026-01-01"},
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
  }' >/dev/null
VERSION_ID=$(jsonval "$(api "$FINANCE" GET "/products/$PRODUCT_ID/active-snapshot")" productVersionId)
echo "product $PRODUCT_ID, version $VERSION_ID"

echo "=== 2. The parent and the beneficiary ==="
PARENT_ID=$(jsonval "$(api "$SENIOR" POST "/parties/individuals" \
  "{\"fullName\":\"Mzazi Elimu $SUFFIX\",\"dateOfBirth\":\"1990-02-01\",\"contactInfo\":{\"phoneNumber\":\"+255718$SUFFIX\"}}")" partyId)
CHILD_ID=$(jsonval "$(api "$SENIOR" POST "/parties/individuals" \
  "{\"fullName\":\"Mtoto Elimu $SUFFIX\",\"dateOfBirth\":\"2015-06-01\",\"contactInfo\":{\"phoneNumber\":\"+255717$SUFFIX\"}}")" partyId)
echo "parent $PARENT_ID, beneficiary $CHILD_ID"

echo "=== 3. The case: target 100,000,000, critical illness, four yearly instalments, the beneficiary named ==="
CASE_ID=$(jsonval "$(api "$SENIOR" POST "/underwriting/cases" \
  "{\"applicantPartyId\":\"$PARENT_ID\",\"productId\":\"$PRODUCT_ID\",\"productVersionId\":\"$VERSION_ID\",
    \"sumAssured\":{\"amount\":\"100000000.00\",\"currencyCode\":\"TZS\"},
    \"requestedTermMonths\":60,\"premiumFrequency\":\"MONTHLY\",
    \"beneficiaries\":[{\"type\":\"PARTY\",\"partyId\":\"$CHILD_ID\",\"sharePercent\":100}],
    \"education\":{\"mode\":\"TARGET\",\"amount\":100000000,\"ptd\":false,\"ci\":true,
      \"payout\":\"INSTALMENTS\",\"instalmentYears\":4,\"instalmentFrequency\":\"ANNUAL\"}}")" caseId)
echo "case $CASE_ID"
api "$SENIOR" POST "/underwriting/cases/$CASE_ID/assessments" \
  '{"assessmentType":"MEDICAL","findings":"Standard risk, no adverse findings","riskScore":10}' >/dev/null
api "$UNDERWRITER" POST "/underwriting/cases/$CASE_ID/decision" '{"outcome":"ACCEPT","reason":"Elimu claim demo"}' >/dev/null
POLICY=""
for i in $(seq 1 30); do
  POLICY=$(jsonval "$(api "$FINANCE" GET "/policies?policyholderPartyId=$PARENT_ID&productId=$PRODUCT_ID")" policyNumber)
  [ -n "$POLICY" ] && break; sleep 1
done
[ -n "$POLICY" ] || { echo "No policy was issued for case $CASE_ID" >&2; exit 1; }
echo "policy $POLICY"

echo "=== 4. The first premium, through the mock mobile-money rail, confirmed by a second person ==="
INVOICE_ID=$(jsonval "$(api "$FINANCE" GET "/policies/$POLICY/invoices")" invoiceId)
api "$FINANCE" POST "/invoices/$INVOICE_ID/payment-request" '{"payerRef":"+255712345678"}' >/dev/null
RECEIPT=""
for i in $(seq 1 20); do
  RECEIPT=$(jsonval "$(api "$FINANCE" GET "/receipts?invoiceId=$INVOICE_ID")" receiptId)
  [ -n "$RECEIPT" ] && break; sleep 1
done
[ -n "$RECEIPT" ] || { echo "Nothing waiting to be confirmed on invoice $INVOICE_ID" >&2; exit 1; }
api "$APPROVER" POST "/receipts/$RECEIPT/approval" >/dev/null
STATUS=""
for i in $(seq 1 30); do
  STATUS=$(jsonval "$(api "$FINANCE" GET "/policies/$POLICY")" status)
  [ "$STATUS" = "ACTIVE" ] && break; sleep 1
done
echo "policy status after the first premium: $STATUS"

echo "=== 5. The parent dies: a death claim, assessed, settled at 75% of the target ==="
TODAY=$(date +%F)
CLAIM_ID=$(jsonval "$(api "$ASSESSOR" POST "/claims" "{
    \"policyNumber\":\"$POLICY\",\"claimantPartyId\":\"$CHILD_ID\",\"claimType\":\"DEATH\",\"dateOfEvent\":\"$TODAY\",
    \"details\":{\"claimType\":\"DEATH\",\"causeOfDeath\":\"Natural causes\",\"placeOfDeath\":\"Dar es Salaam\",
      \"dateOfDeath\":\"$TODAY\",\"attendingPhysician\":\"Dr. Juma\"}}")" claimId)
echo "claim $CLAIM_ID"
api "$ASSESSOR" POST "/claims/$CLAIM_ID/assessments" \
  '{"findings":"Death certificate in order","recommendedAmount":{"amount":"75000000.00","currencyCode":"TZS"},"fraudIndicator":false}' >/dev/null
api "$MANAGER" POST "/claims/$CLAIM_ID/settlement-decision" \
  "{\"approved\":true,\"approvedAmount\":{\"amount\":\"75000000.00\",\"currencyCode\":\"TZS\"},\"payeeRef\":\"+255717$SUFFIX\"}" >/dev/null
CLAIM_STATUS=""
for i in $(seq 1 40); do
  CLAIM_STATUS=$(jsonval "$(api "$MANAGER" GET "/claims/$CLAIM_ID")" status)
  [ "$CLAIM_STATUS" = "SETTLED" ] && break; sleep 1
done
echo "claim status: $CLAIM_STATUS"
sleep 2   # the policy and payout listeners run after the settlement commits

echo "=== 6. What the plan promises ==="
POLICY_JSON=$(api "$FINANCE" GET "/policies/$POLICY")
TERMS_JSON=$(api "$FINANCE" GET "/policies/$POLICY/education-terms")
INVOICES_JSON=$(api "$FINANCE" GET "/policies/$POLICY/invoices")
PAYOUTS_JSON=$(api "$FINANCE" GET "/policies/$POLICY/payouts")
echo "terms: $TERMS_JSON" | head -c 600; echo

check "the claim is SETTLED" "$([ "$CLAIM_STATUS" = SETTLED ]; echo $?)"
check "the policy is still ACTIVE" "$([ "$(jsonval "$POLICY_JSON" status)" = ACTIVE ]; echo $?)"
check "the claim is recorded on the education terms" "$(grep -q "\"eventDate\":\"$TODAY\"" <<<"$TERMS_JSON"; echo $?)"
OWED=$(grep -o '"status":"\(DUE\|OVERDUE\|IN_GRACE\|PARTIALLY_PAID\)"' <<<"$INVOICES_JSON" | wc -l || true)
check "nothing is left owed ($OWED unpaid invoices)" "$([ "$OWED" -eq 0 ]; echo $?)"
MATURITIES=$(grep -o '"kind":"MATURITY"' <<<"$PAYOUTS_JSON" | wc -l || true)
FOR_BENEFICIARY=$(grep -o '"paysBeneficiary":true' <<<"$PAYOUTS_JSON" | wc -l || true)
CANCELLED=$(grep -o '"status":"CANCELLED"' <<<"$PAYOUTS_JSON" | wc -l || true)
check "four education instalments are scheduled ($MATURITIES)" "$([ "$MATURITIES" -eq 4 ]; echo $?)"
check "all four are for the beneficiary ($FOR_BENEFICIARY)" "$([ "$FOR_BENEFICIARY" -eq 4 ]; echo $?)"
check "none is cancelled ($CANCELLED)" "$([ "$CANCELLED" -eq 0 ]; echo $?)"

echo
echo "Policy $POLICY: claim $CLAIM_ID paid; the education money still to come, for the beneficiary."
exit $FAILED
