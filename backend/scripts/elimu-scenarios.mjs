#!/usr/bin/env node
// ELIMU COVER -- what happens to Martin Fredy's education plan, scenario by scenario, on the dev stack.
//
// Authored 2026-12-18 for the owner, who asked to SEE the plan work: at maturity, on the parent's death, and in the
// other cases. Real REST API, real sign-in tokens, the real mock mobile-money rail, and the platform's own background
// jobs paying the education money. One database write, for the backdated test copies only: see billFromStart.
//
// THE PRODUCT is the one Martin's own case used: "Elimu Cover (test figures)", ELIMUF-122432. Every plan here is the
// same as his: an education target of TZS 5,000,000 over five years, paid ANNUALLY (so a five-year plan has five
// invoices to pay, not sixty), the education money paid as four yearly instalments, a child named as beneficiary.
//
// TWO PEOPLE.
//   - The real Martin Fredy (born 1 November 2003) for what happens DURING the term. The plan's minimum entry age is
//     20 on the start date, so his plans cannot start before November 2023 and cannot have matured yet.
//   - "Martin Fredy (test)" (born 1990), the same plan started years ago, for what happens AT and AFTER maturity:
//     only a plan whose maturity date has passed can show the education money actually paid.
//
// THE SCENARIOS (run all, or name some: node scripts/elimu-scenarios.mjs death-in-term matures):
//   death-in-term      real Martin dies in year one: 75% paid now, premiums stop, the four instalments are kept for
//                      the child, and a second claim is refused.
//   illness-in-term    real Martin has a critical illness: 75% paid now, premiums stop, the instalments stay his.
//   matures            test Martin pays every premium and lives: the plan matures and all four instalments are paid
//                      to him.
//   death-then-matures test Martin dies in year two: 75% paid then, premiums stop, and at maturity all four
//                      instalments are paid to the child.
//   death-in-payout    test Martin dies after maturity, with instalments still to come: the ones already paid stay
//                      paid, and every one left goes to the child.
//
// NOT HERE: a lapse. Billing escalates arrears on real days (30 from the day an arrears case opens), so a lapse
// cannot be shown in minutes without editing the database.
//
// RUN IT with the dev stack up and the backend started with fast background jobs, so payouts fall due and invoices
// roll forward in seconds rather than hourly (the defaults are an hour):
//   ./mvnw -o spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.arguments="\
//     --benefitpayout.due-drain-interval-ms=15000 --billing.roll-forward-interval-ms=15000 \
//     --benefitpayout.run-drain-interval-ms=15000"
//   node scripts/elimu-scenarios.mjs
// Each scenario prints what it did and a line per promise: "ok" or "FAIL". The exit code is 1 if any promise failed.

import { randomUUID } from "node:crypto";
import { execFileSync } from "node:child_process";

const API = process.env.API_URL ?? "http://localhost:8080";
const PRODUCT_ID = process.env.ELIMU_PRODUCT_ID ?? "3a4b4724-f865-43a8-82bb-7f451cbca19c"; // ELIMUF-122432
const MARTIN = process.env.MARTIN_PARTY_ID ?? "941f0c53-2c5c-4c3b-8d23-fe3cd1031222"; // Martin Fredy, born 2003-11-01
const TARGET = 5_000_000;
const IMMEDIATE = TARGET * 0.75; // the 75% paid at once on a claim

// ---- plumbing ------------------------------------------------------------------------------------------------------

async function token(username) {
  const res = await fetch(`${API}/login/dev-token`, {
    method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ username, password: process.env.DEV_PASSWORD ?? "devpassword" }),
  });
  if (!res.ok) throw new Error(`No dev token for ${username} (${res.status}). Is the backend up with the local profile?`);
  return (await res.json()).access_token;
}

async function call(tok, method, path, body) {
  const res = await fetch(`${API}${path}`, {
    method,
    headers: { Authorization: `Bearer ${tok}`, "Content-Type": "application/json", "Idempotency-Key": randomUUID() },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  return { ok: res.ok, status: res.status, body: text ? safeJson(text) : null, text };
}
function safeJson(t) { try { return JSON.parse(t); } catch { return t; } }
async function api(tok, method, path, body) {
  const r = await call(tok, method, path, body);
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${r.text.slice(0, 400)}`);
  return r.body;
}
/** The list in a response, whether it is a bare array or a page ({items} / {content}). */
const list = (b) => (Array.isArray(b) ? b : b?.items ?? b?.content ?? []);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function until(what, fn, seconds = 90) {
  for (let i = 0; i < seconds; i++) {
    const v = await fn();
    if (v) return v;
    await sleep(1000);
  }
  throw new Error(`Gave up after ${seconds}s waiting for ${what}`);
}
const iso = (d) => d.toISOString().slice(0, 10);
const yearsAgo = (n, plusDays = 0) => { const d = new Date(); d.setUTCFullYear(d.getUTCFullYear() - n); d.setUTCDate(d.getUTCDate() + plusDays); return iso(d); };
const monthsAgo = (n) => { const d = new Date(); d.setUTCMonth(d.getUTCMonth() - n); return iso(d); };
const tzs = (n) => `TZS ${Number(n).toLocaleString("en-US", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
const amountOf = (m) => Number(m?.amount ?? 0);

let failed = 0;
function check(what, pass, detail = "") {
  console.log(`  ${pass ? "ok  " : "FAIL"} ${what}${detail ? ` (${detail})` : ""}`);
  if (!pass) failed = 1;
}

// ---- the people who do the work (each act by its proper role, two people where the platform demands two) -----------

const T = {};
async function signIn() {
  for (const [k, u] of Object.entries({
    admin: "staff.admin", senior: "staff.senior", underwriter: "staff.underwriter", finance: "staff.finance",
    approver: "staff.finance-approver", assessor: "staff.assessor", manager: "staff.manager",
  })) T[k] = await token(u);
}

// ---- the steps every scenario shares --------------------------------------------------------------------------------

let versionId;
async function product() {
  versionId ??= (await api(T.finance, "GET", `/products/${PRODUCT_ID}/active-snapshot`)).productVersionId;
  return versionId;
}

async function person(fullName, dateOfBirth, phone) {
  return (await api(T.senior, "POST", "/parties/individuals", { fullName, dateOfBirth, contactInfo: { phoneNumber: phone } })).partyId;
}
const phone = () => `+25571${String(Math.floor(1e6 + Math.random() * 9e6))}`;

/** A plan for the parent, the child named, started on `startsOn`, accepted by a second underwriter, and issued. */
async function plan(parentId, childId, startsOn, { ci = false } = {}) {
  const version = await product();
  const mine = async () => list(await api(T.finance, "GET", `/policies?policyholderPartyId=${parentId}&productId=${PRODUCT_ID}`))
    .map((p) => p.policyNumber);
  const before = new Set(await mine());
  const opened = await api(T.senior, "POST", "/underwriting/cases", {
    applicantPartyId: parentId, productId: PRODUCT_ID, productVersionId: version,
    sumAssured: { amount: `${TARGET}.00`, currencyCode: "TZS" },
    requestedTermMonths: 60, premiumFrequency: "ANNUALLY", proposedCommencementDate: startsOn, salesChannel: "DIRECT",
    beneficiaries: [{ type: "PARTY", partyId: childId, sharePercent: 100 }],
    education: { mode: "TARGET", amount: TARGET, ptd: false, ci, payout: "INSTALMENTS", instalmentYears: 4, instalmentFrequency: "ANNUAL" },
  });
  await api(T.senior, "POST", `/underwriting/cases/${opened.caseId}/assessments`,
    { assessmentType: "MEDICAL", findings: "Standard risk, no adverse findings (scenario script)", riskScore: 10 });
  await api(T.underwriter, "POST", `/underwriting/cases/${opened.caseId}/decision`, { outcome: "ACCEPT", reason: "Elimu scenario script" });
  const policyNumber = await until("the policy to be issued", async () => (await mine()).find((p) => !before.has(p)), 60);
  if (startsOn < yearsAgo(1)) await billFromStart(policyNumber, startsOn);
  const terms = await api(T.finance, "GET", `/policies/${policyNumber}/education-terms`);
  console.log(`  policy ${policyNumber}, started ${startsOn}; premium ${tzs(terms.formulaPremium)} a year`);
  return policyNumber;
}

/**
 * THE ONE DATABASE WRITE, for the backdated test copies only. Billing starts a plan's premiums on the day it is ISSUED,
 * not on its start date, so a plan started eight years ago and issued today has a paying term already over and is
 * billed nothing. This moves that one plan's billing schedule back to its start date; billing's own roll-forward job
 * then raises the yearly premiums from there, and everything after (paying them, maturity, payouts) is the system's.
 */
async function billFromStart(policyNumber, startsOn) {
  if (!/^POL-[0-9A-F]{8}$/.test(policyNumber) || !/^\d{4}-\d{2}-\d{2}$/.test(startsOn)) throw new Error("bad policy/date");
  const sql = `UPDATE billing.billing_schedule SET next_due_date = '${startsOn}', anchor_date = '${startsOn}'
    WHERE policy_number = '${policyNumber}'
      AND NOT EXISTS (SELECT 1 FROM billing.premium_invoice i WHERE i.policy_number = '${policyNumber}')`;
  // The payout side keeps its own count of which premiums were due, also counted from the issue date: moved with it,
  // so a maturity instalment is held until every premium before it is paid, as on a plan that really started then.
  const tally = `UPDATE benefitpayout.premium_tally SET issue_date = '${startsOn}'
    WHERE policy_number = '${policyNumber}' AND premiums_collected = 0`;
  const psql = (q) => execFileSync("docker", ["exec", process.env.PG_CONTAINER ?? "infra-postgres-1", "psql", "-U",
    "postgres", "-d", "lifeplatform", "-At", "-c", q], { encoding: "utf8" }).trim();
  console.log(`  (test copy: billing and the premium count moved to start on ${startsOn}, not the issue date -- `
    + `${psql(sql)}, ${psql(tally)})`);
  // The plan matures the moment it is in force, which stops billing: so every yearly premium is billed first.
  await until("billing to raise all five yearly premiums", async () =>
    list(await api(T.finance, "GET", `/policies/${policyNumber}/invoices`)).length >= 5, 150);
}

/** Pays one invoice through the mock mobile-money rail, confirmed by a second finance person. */
async function pay(invoice, payer) {
  await api(T.finance, "POST", `/invoices/${invoice.invoiceId}/payment-request`, { payerRef: payer });
  const receiptId = await until(`the receipt for invoice ${invoice.dueDate}`, async () =>
    list(await api(T.finance, "GET", `/receipts?invoiceId=${invoice.invoiceId}`))[0]?.receiptId, 30);
  await api(T.approver, "POST", `/receipts/${receiptId}/approval`);
  await until(`invoice ${invoice.dueDate} to be paid`, async () =>
    list(await api(T.finance, "GET", `/policies/${invoice.policyNumber}/invoices`))
      .find((i) => i.invoiceId === invoice.invoiceId)?.status === "PAID", 60);
}

/** Pays the premiums due on or before `upTo`, oldest first, waiting for billing to raise each later year. */
async function payPremiums(policyNumber, payer, { count, upTo = iso(new Date()) }) {
  for (let n = 0; n < count; n++) {
    const next = await until(`premium ${n + 1} of ${count} to be billed`, async () =>
      list(await api(T.finance, "GET", `/policies/${policyNumber}/invoices`))
        .filter((i) => i.status !== "PAID" && i.status !== "CANCELLED" && i.status !== "WAIVED" && i.dueDate <= upTo)
        .sort((a, b) => a.dueDate.localeCompare(b.dueDate))[0], 120);
    await pay(next, payer);
    console.log(`  premium for ${next.dueDate} paid: ${tzs(amountOf(next.amount))}`);
  }
  await until("the policy to be in force", async () => (await api(T.finance, "GET", `/policies/${policyNumber}`)).status !== "PROPOSED", 60);
}

/** A claim registered, assessed, and settled at 75% of the target by a manager, paid to `payee`. */
async function claim(policyNumber, claimantId, claimType, onDate, payee) {
  const details = claimType === "DEATH"
    ? { claimType, causeOfDeath: "Natural causes", placeOfDeath: "Dar es Salaam", dateOfDeath: onDate, attendingPhysician: "Dr. Juma" }
    : { claimType, diagnosis: "Stroke", diagnosisDate: onDate, icdCode: "I63" };
  const registered = await call(T.assessor, "POST", "/claims",
    { policyNumber, claimantPartyId: claimantId, claimType, dateOfEvent: onDate, details });
  if (!registered.ok) return { refused: registered.body?.detail ?? registered.text };
  const claimId = registered.body.claimId;
  await api(T.assessor, "POST", `/claims/${claimId}/assessments`, {
    findings: "Documents in order (scenario script)", recommendedAmount: { amount: `${IMMEDIATE}.00`, currencyCode: "TZS" }, fraudIndicator: false });
  const decided = await call(T.manager, "POST", `/claims/${claimId}/settlement-decision`,
    { approved: true, approvedAmount: { amount: `${IMMEDIATE}.00`, currencyCode: "TZS" }, payeeRef: payee });
  if (!decided.ok) return { claimId, refused: decided.body?.detail ?? decided.text };
  const status = await until("the claim to settle", async () => {
    const s = (await api(T.manager, "GET", `/claims/${claimId}`)).status;
    return s === "SETTLED" ? s : null;
  }, 90).catch(async () => (await api(T.manager, "GET", `/claims/${claimId}`)).status);
  await sleep(3000); // the policy and payout listeners run after the settlement commits
  return { claimId, status };
}

const payouts = async (policyNumber) =>
  list(await api(T.finance, "GET", `/policies/${policyNumber}/payouts`))
    .filter((p) => p.kind === "MATURITY").sort((a, b) => a.dueDate.localeCompare(b.dueDate));

/** Waits for the payout job to bring every instalment dated today or earlier to DUE (it runs every 15s when fast). */
async function waitForDue(policyNumber, howMany) {
  return until(`${howMany} education instalment(s) to fall due (is the backend running with fast jobs?)`, async () => {
    const rows = await payouts(policyNumber);
    return rows.filter((p) => p.status !== "SCHEDULED").length >= howMany ? rows : null;
  }, 120);
}

/** One instalment paid: reviewed by finance with the number it goes to, approved by a second person, paid by the rail. */
async function payOut(instalment, payee) {
  await api(T.finance, "POST", `/payouts/${instalment.instalmentId}/review`, { payeeRef: payee });
  await api(T.approver, "POST", `/payouts/${instalment.instalmentId}/approve`);
  return until(`instalment ${instalment.dueDate} to be paid`, async () => {
    const p = await api(T.finance, "GET", `/payouts/${instalment.instalmentId}`);
    return p.status === "PAID" ? p : null;
  }, 90);
}

const owed = async (policyNumber) =>
  list(await api(T.finance, "GET", `/policies/${policyNumber}/invoices`))
    .filter((i) => ["DUE", "IN_GRACE", "OVERDUE", "PARTIALLY_PAID"].includes(i.status));
const statusOf = async (policyNumber) => (await api(T.finance, "GET", `/policies/${policyNumber}`)).status;

// ---- the scenarios --------------------------------------------------------------------------------------------------

const SCENARIOS = {
  async "death-in-term"() {
    console.log("Martin Fredy buys the plan six months ago, pays his first premium, and dies four months later.");
    const child = await person(`Mtoto wa Martin Fredy ${Date.now() % 100000}`, "2020-03-01", phone());
    const policy = await plan(MARTIN, child, monthsAgo(6));
    await payPremiums(policy, "+255755418369", { count: 1 });
    const died = monthsAgo(2);
    const c = await claim(policy, child, "DEATH", died, phone());
    check("the death claim is settled", c.status === "SETTLED", c.refused ?? c.status);
    check(`75% of the target (${tzs(IMMEDIATE)}) is what was approved`, !c.refused);
    check("the policy stays in force for the education money", (await statusOf(policy)) === "ACTIVE");
    const left = await owed(policy);
    check("no premium is owed any more", left.length === 0, `${left.length} unpaid`);
    const rows = await payouts(policy);
    check("four education instalments are still scheduled", rows.filter((r) => r.status === "SCHEDULED").length === 4, `${rows.length} rows`);
    check("every one is for the child", rows.length === 4 && rows.every((r) => r.paysBeneficiary));
    check(`each is ${tzs(amountOf(rows[0]?.currentAmount))}, from ${rows[0]?.dueDate}`, rows.length === 4);
    const again = await claim(policy, child, "DEATH", died, phone());
    check("a second death claim is refused", !!again.refused, again.refused?.slice(0, 120));
  },

  async "illness-in-term"() {
    console.log("Martin Fredy buys the plan with critical illness cover, pays his first premium, and has a stroke.");
    const child = await person(`Mtoto wa Martin Fredy ${Date.now() % 100000}`, "2020-03-01", phone());
    const policy = await plan(MARTIN, child, monthsAgo(6), { ci: true });
    await payPremiums(policy, "+255755418369", { count: 1 });
    const c = await claim(policy, MARTIN, "CRITICAL_ILLNESS", monthsAgo(1), "+255755418369");
    check("the critical illness claim is settled", c.status === "SETTLED", c.refused ?? c.status);
    check("the policy stays in force", (await statusOf(policy)) === "ACTIVE");
    const left = await owed(policy);
    check("no premium is owed any more", left.length === 0, `${left.length} unpaid`);
    const rows = await payouts(policy);
    check("four education instalments are still scheduled", rows.filter((r) => r.status === "SCHEDULED").length === 4, `${rows.length} rows`);
    check("they stay Martin's: he is alive", rows.length === 4 && rows.every((r) => !r.paysBeneficiary));
    // Only the first event pays: if Martin later dies, this plan has nothing more to pay at death.
    const later = await claim(policy, child, "DEATH", iso(new Date()), phone());
    check("a later death claim on this plan is refused: one claim per plan",
      /already paid its one claim/.test(later.refused ?? ""), later.refused?.slice(0, 140) ?? later.status);
  },

  async matures() {
    console.log("Martin Fredy (test) started the plan eight years ago, paid all five premiums, and is alive.");
    const martin = await person(`Martin Fredy (test) ${Date.now() % 100000}`, "1990-11-01", phone());
    const child = await person(`Mtoto wa Martin Fredy (test) ${Date.now() % 100000}`, "2012-03-01", phone());
    const payee = phone();
    const policy = await plan(martin, child, yearsAgo(8, -1));
    await payPremiums(policy, payee, { count: 5 });
    const rows = await waitForDue(policy, 4);
    check("the plan has matured", (await statusOf(policy)) === "MATURED");
    check("four instalments, all due now (one a year from maturity)", rows.length === 4, rows.map((r) => r.dueDate).join(", "));
    check("none is for the child: Martin is alive", rows.every((r) => !r.paysBeneficiary));
    let total = 0;
    for (const r of rows) {
      const paid = await payOut(r, payee);
      total += amountOf(paid.netAmount ?? paid.currentAmount);
      console.log(`  instalment ${r.dueDate} paid to Martin: ${tzs(amountOf(paid.netAmount ?? paid.currentAmount))}`);
    }
    check("all four are paid", (await payouts(policy)).every((r) => r.status === "PAID"), tzs(total));
  },

  async "death-then-matures"() {
    console.log("Martin Fredy (test) started eight years ago, paid two premiums, and died in year two.");
    const martin = await person(`Martin Fredy (test) ${Date.now() % 100000}`, "1990-11-01", phone());
    const child = await person(`Mtoto wa Martin Fredy (test) ${Date.now() % 100000}`, "2012-03-01", phone());
    const childPhone = phone();
    const start = yearsAgo(8, -1);
    const policy = await plan(martin, child, start);
    await payPremiums(policy, phone(), { count: 2 });
    const c = await claim(policy, child, "DEATH", yearsAgo(6, 30), childPhone);
    check("the death claim is settled", c.status === "SETTLED", c.refused ?? c.status);
    check("no premium is owed after the death", (await owed(policy)).length === 0);
    const rows = await waitForDue(policy, 4);
    check("the plan has matured", (await statusOf(policy)) === "MATURED");
    check("four instalments, all for the child", rows.length === 4 && rows.every((r) => r.paysBeneficiary));
    for (const r of rows) {
      const paid = await payOut(r, childPhone);
      console.log(`  instalment ${r.dueDate} paid to the child: ${tzs(amountOf(paid.netAmount ?? paid.currentAmount))}`);
    }
    check("all four are paid to the child", (await payouts(policy)).every((r) => r.status === "PAID" && r.payeeRef?.endsWith(childPhone.slice(-9))));
  },

  async "death-in-payout"() {
    console.log("Martin Fredy (test) started seven years ago, paid every premium, got his first instalment, then died.");
    const martin = await person(`Martin Fredy (test) ${Date.now() % 100000}`, "1990-11-01", phone());
    const child = await person(`Mtoto wa Martin Fredy (test) ${Date.now() % 100000}`, "2012-03-01", phone());
    const martinPhone = phone();
    const childPhone = phone();
    const policy = await plan(martin, child, yearsAgo(7, -1));
    await payPremiums(policy, martinPhone, { count: 5 });
    const rows = await waitForDue(policy, 3); // the fourth falls a year from now
    const first = await payOut(rows[0], martinPhone);
    console.log(`  instalment ${rows[0].dueDate} paid to Martin: ${tzs(amountOf(first.netAmount ?? first.currentAmount))}`);
    await api(T.admin, "POST", `/policies/${policy}/education-parent-death`, { dateOfDeath: monthsAgo(6) });
    await sleep(3000);
    const after = await payouts(policy);
    check("the instalment already paid stays Martin's", after[0].status === "PAID" && !after[0].paysBeneficiary);
    check("every instalment left goes to the child", after.slice(1).every((r) => r.paysBeneficiary), `${after.length - 1} left`);
    const due = after.filter((r) => r.status === "DUE");
    for (const r of due) {
      const paid = await payOut(r, childPhone);
      console.log(`  instalment ${r.dueDate} paid to the child: ${tzs(amountOf(paid.netAmount ?? paid.currentAmount))}`);
    }
    const last = (await payouts(policy)).at(-1);
    check(`the last one, due ${last.dueDate}, waits for its date, for the child`, last.status === "SCHEDULED" && last.paysBeneficiary);
  },
};

// ---- run ------------------------------------------------------------------------------------------------------------

const wanted = process.argv.slice(2).length ? process.argv.slice(2) : Object.keys(SCENARIOS);
await signIn();
for (const name of wanted) {
  if (!SCENARIOS[name]) { console.error(`No scenario "${name}". Choose from: ${Object.keys(SCENARIOS).join(", ")}`); process.exit(2); }
  console.log(`\n=== ${name} ===`);
  try { await SCENARIOS[name](); } catch (e) { check(`${name} ran to the end`, false, e.message); }
}
console.log(failed ? "\nSome promises FAILED: see above." : "\nEvery promise held.");
process.exit(failed);
