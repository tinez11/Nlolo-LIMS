package tz.co.nlolo.lifeplatform.omnichannel.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tz.co.nlolo.lifeplatform.accumulation.api.AccumulationApi;
import tz.co.nlolo.lifeplatform.accumulation.api.EntryType;
import tz.co.nlolo.lifeplatform.accumulation.api.LedgerEntryView;
import tz.co.nlolo.lifeplatform.accumulation.api.StatementView;
import tz.co.nlolo.lifeplatform.billing.api.BillingApi;
import tz.co.nlolo.lifeplatform.billing.api.InvoiceStatus;
import tz.co.nlolo.lifeplatform.billing.api.InvoiceView;
import tz.co.nlolo.lifeplatform.billing.api.ReceiptView;
import tz.co.nlolo.lifeplatform.omnichannel.api.PaymentScheduleView;
import tz.co.nlolo.lifeplatform.omnichannel.api.SavingsStatementView;
import tz.co.nlolo.lifeplatform.omnichannel.domain.CustomerDocument;
import tz.co.nlolo.lifeplatform.omnichannel.domain.CustomerDocument.Column;
import tz.co.nlolo.lifeplatform.omnichannel.domain.CustomerDocument.Field;
import tz.co.nlolo.lifeplatform.omnichannel.domain.CustomerDocument.Kind;
import tz.co.nlolo.lifeplatform.omnichannel.domain.DocumentPdf;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyDetailView;
import tz.co.nlolo.lifeplatform.policy.api.PolicyApi;
import tz.co.nlolo.lifeplatform.policy.api.PolicyView;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The documents a customer can ask for (2026-10-07): a policy's payment schedule, and a savings plan's account
 * statement. Each is built once as a view (what the console shows) and once as a {@link CustomerDocument} (what
 * the PDF and Excel downloads render), from the same rows.
 */
@Service
public class PolicyDocuments {

    /** The issuer printed at the top of every document, until the company's letterhead is supplied. */
    static final String ISSUER = "Nlolo Life";
    static final ZoneId CIVIL_ZONE = ZoneId.of("Africa/Dar_es_Salaam");
    static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final PolicyApi policyApi;
    private final BillingApi billingApi;
    private final PartyApi partyApi;
    private final ProductApi productApi;
    private final AccumulationApi accumulationApi;
    /** Every amount received and its receipt number (receipts step 1). */
    private final tz.co.nlolo.lifeplatform.payment.api.PaymentApi paymentApi;

    public PolicyDocuments(PolicyApi policyApi, BillingApi billingApi, PartyApi partyApi, ProductApi productApi,
                           AccumulationApi accumulationApi, tz.co.nlolo.lifeplatform.payment.api.PaymentApi paymentApi) {
        this.policyApi = policyApi;
        this.billingApi = billingApi;
        this.partyApi = partyApi;
        this.productApi = productApi;
        this.accumulationApi = accumulationApi;
        this.paymentApi = paymentApi;
    }

    // ---- the payment schedule ----

    @Transactional(readOnly = true)
    public PaymentScheduleView paymentSchedule(String policyNumber) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        LocalDate today = LocalDate.now(CIVIL_ZONE);
        Map<UUID, List<ReceiptView>> receipts = billingApi.listReceipts(policyNumber).stream()
            .collect(Collectors.groupingBy(ReceiptView::invoiceId));
        List<InvoiceView> invoices = billingApi.listInvoices(policyNumber, null).stream()
            .sorted(Comparator.comparing(InvoiceView::dueDate)).toList();

        List<PaymentScheduleView.Line> lines = new ArrayList<>();
        BigDecimal charged = BigDecimal.ZERO;
        BigDecimal outstanding = BigDecimal.ZERO;
        BigDecimal upcoming = BigDecimal.ZERO;
        LocalDate nextDue = null;
        BigDecimal nextAmount = null;
        int number = 1;
        for (InvoiceView i : invoices) {
            List<ReceiptView> paid = receipts.getOrDefault(i.invoiceId(), List.of());
            boolean waived = i.status() == InvoiceStatus.WAIVED;
            BigDecimal balance = waived ? BigDecimal.ZERO : nz(i.balanceDue());
            if (!waived) charged = charged.add(i.amount());
            if (balance.signum() > 0) {
                if (i.dueDate().isAfter(today)) upcoming = upcoming.add(balance); else outstanding = outstanding.add(balance);
                if (nextDue == null) { nextDue = i.dueDate(); nextAmount = balance; }
            }
            lines.add(new PaymentScheduleView.Line(number++, i.invoiceId(), i.dueDate(), i.amount(), nz(i.amountPaid()),
                paid.stream().map(r -> r.receivedAt().atZone(CIVIL_ZONE).toLocalDate()).max(Comparator.naturalOrder()).orElse(null),
                joined(paid.stream().map(ReceiptView::paymentReference).toList()),
                joined(paid.stream().map(ReceiptView::payerRef).toList()),
                status(i, today), balance, i.coversFrom(), i.coversTo()));
        }
        BigDecimal received = invoices.stream().map(i -> nz(i.amountPaid())).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new PaymentScheduleView(policyNumber, holderName(policy), productName(policy),
            policy.status() != null ? policy.status().name() : null, policy.premiumAmount(), policy.premiumFrequency(),
            policy.premiumCurrency(), policy.commencementDate() != null ? policy.commencementDate() : policy.issueDate(),
            lines, new PaymentScheduleView.Totals(charged, received, outstanding, upcoming, nextDue, nextAmount));
    }

    public CustomerDocument paymentScheduleDocument(String policyNumber) {
        PaymentScheduleView v = paymentSchedule(policyNumber);
        PolicyView policy = policyApi.getPolicy(policyNumber);
        String c = v.currency();
        // On a limited-pay policy (2026-10-13) the premiums fund the whole term, not a month each: six monthly
        // premiums on a 12-month term keep cover going to the end. Labelled "Cover", the last row's period read as
        // the day cover stopped.
        String limitedPay = limitedPayNote(policy.policyTermMonths(), policy.premiumPayingTermMonths(), policy.maturityDate());
        List<Column> columns = List.of(new Column("No.", Kind.TEXT, 0.5f), new Column("Due date", Kind.DATE, 1.1f),
            new Column(limitedPay != null ? "Premium period" : "Cover", Kind.TEXT, 1.9f),
            new Column("Amount due (" + c + ")", Kind.MONEY, 1.3f), new Column("Paid (" + c + ")", Kind.MONEY, 1.3f),
            new Column("Paid on", Kind.DATE, 1.1f), new Column("Receipt ref", Kind.TEXT, 1.6f),
            new Column("Paid by", Kind.TEXT, 1.4f), new Column("Status", Kind.TEXT, 1.0f),
            new Column("Balance (" + c + ")", Kind.MONEY, 1.3f));
        List<List<Object>> rows = v.lines().stream().map(l -> List.<Object>of(String.valueOf(l.number()), l.dueDate(),
            l.coversFrom() != null && l.coversTo() != null ? DMY.format(l.coversFrom()) + " - " + DMY.format(l.coversTo()) : "",
            l.amountDue(), l.amountPaid(), opt(l.paidOn()), opt(l.receipts()), opt(l.paidBy()), l.status(), l.balance())).toList();
        List<Field> totals = new ArrayList<>(List.of(
            new Field("Total charged", money(v.totals().charged(), c)),
            new Field("Total paid", money(v.totals().paid(), c)),
            new Field("Outstanding now", money(v.totals().outstanding(), c)),
            new Field("Still to come", money(v.totals().upcoming(), c))));
        if (v.totals().nextDueDate() != null) {
            totals.add(new Field("Next payment", money(v.totals().nextDueAmount(), c) + " due " + DMY.format(v.totals().nextDueDate())));
        }
        List<String> notes = new ArrayList<>();
        if (limitedPay != null) notes.add(limitedPay);
        notes.add("A premium is paid when its balance is nil. Receipt references are the payment rail's own.");
        notes.add("Waived premiums were cancelled and are not owed.");
        return new CustomerDocument(ISSUER, "Premium payment schedule", header(policy, v.productName(), List.of(
                new Field("Premium", money(v.premium(), c) + " " + frequency(v.premiumFrequency())),
                new Field("Cover from", v.coverStart() != null ? DMY.format(v.coverStart()) : "-"),
                new Field("Cover until", policy.maturityDate() != null ? DMY.format(policy.maturityDate()) : "No fixed end date"),
                new Field("Status", v.policyStatus()))),
            columns, rows, totals, notes, true);
    }

    /**
     * What a limited-pay policy's schedule must say, that its rows cannot: premiums stop before cover does. Null when
     * premiums are paid for the whole term, or the policy has no term.
     */
    static String limitedPayNote(Integer termMonths, Integer payingTermMonths, LocalDate coverUntil) {
        if (termMonths == null || payingTermMonths == null || coverUntil == null || payingTermMonths >= termMonths) {
            return null;
        }
        return "Premiums are paid for the first " + (payingTermMonths == 1 ? "month" : payingTermMonths + " months")
            + " of the " + termMonths + "-month term. Cover continues until " + DMY.format(coverUntil)
            + " with nothing more to pay.";
    }

    // ---- the savings statement ----

    @Transactional(readOnly = true)
    public SavingsStatementView savingsStatement(String policyNumber, LocalDate from, LocalDate to) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        StatementView s = accumulationApi.statement(policyNumber, from, to);
        List<LedgerEntryView> entries = s.groups().stream().flatMap(g -> g.entries().stream())
            .sorted(Comparator.comparingInt(LedgerEntryView::seq)).toList();
        List<SavingsStatementView.Line> lines = entries.stream().map(e -> new SavingsStatementView.Line(e.effectiveDate(),
            describe(e), e.amount().signum() >= 0 ? e.amount() : null, e.amount().signum() < 0 ? e.amount().negate() : null,
            e.balanceAfter())).toList();
        Map<EntryType, BigDecimal> byType = new EnumMap<>(EntryType.class);
        s.groups().forEach(g -> byType.merge(g.type(), g.total(), BigDecimal::add));
        List<SavingsStatementView.Total> totals = byType.entrySet().stream()
            .map(e -> new SavingsStatementView.Total(label(e.getKey()), e.getValue())).toList();
        return new SavingsStatementView(policyNumber, holderName(policy), productName(policy), s.currency(),
            s.periodFrom(), s.periodTo(), s.openingBalance(), s.closingBalance(), lines, totals);
    }

    public CustomerDocument savingsStatementDocument(String policyNumber, LocalDate from, LocalDate to) {
        SavingsStatementView v = savingsStatement(policyNumber, from, to);
        PolicyView policy = policyApi.getPolicy(policyNumber);
        String c = v.currency();
        List<Column> columns = List.of(new Column("Date", Kind.DATE, 1.0f), new Column("Description", Kind.TEXT, 3.2f),
            new Column("Money in (" + c + ")", Kind.MONEY, 1.3f), new Column("Money out (" + c + ")", Kind.MONEY, 1.3f),
            new Column("Balance (" + c + ")", Kind.MONEY, 1.4f));
        List<List<Object>> rows = new ArrayList<>();
        rows.add(java.util.Arrays.asList(v.periodFrom(), "Opening balance", null, null, v.openingBalance()));
        v.lines().forEach(l -> rows.add(java.util.Arrays.asList(l.date(), l.description(), l.moneyIn(), l.moneyOut(), l.balance())));
        rows.add(java.util.Arrays.asList(v.periodTo(), "Closing balance", null, null, v.closingBalance()));
        List<Field> totals = new ArrayList<>();
        v.totals().forEach(t -> totals.add(new Field(t.label(), money(t.amount(), c))));
        totals.add(new Field("Closing balance", money(v.closingBalance(), c)));
        return new CustomerDocument(ISSUER, "Savings account statement", header(policy, v.productName(), List.of(
                new Field("Period", DMY.format(v.periodFrom()) + " to " + DMY.format(v.periodTo())),
                new Field("Opening balance", money(v.openingBalance(), c)))),
            columns, rows, totals,
            List.of("Money in and money out are shown as entered on the account; the balance is after each entry.",
                "A correction made after this statement appears on the next one."),
            false);
    }

    // ---- the deposit schedule (2026-10-09) ----

    /**
     * A fixed-term deposit's schedule (2026-10-09, the user's request for a schedule "like others"): the running term,
     * what it pays at maturity, and what it would pay if closed early at each month -- interest to that day.
     *
     * @throws IllegalArgumentException for a policy that is not a deposit, or one with no term running
     */
    @Transactional(readOnly = true)
    public CustomerDocument depositScheduleDocument(String policyNumber) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        var schedule = accumulationApi.findDeposit(policyNumber)
            .orElseThrow(() -> new IllegalArgumentException("Policy " + policyNumber + " is not a fixed-term deposit"))
            .schedule();
        if (schedule == null) {
            throw new IllegalArgumentException("No term is running on deposit " + policyNumber
                + ": the schedule starts when the deposit is received");
        }
        String c = schedule.currency();
        List<Column> columns = List.of(new Column("If closed on", Kind.TEXT, 1.6f),
            new Column("Interest (" + c + ")", Kind.MONEY, 1.4f), new Column("Paid out (" + c + ")", Kind.MONEY, 1.6f));
        List<List<Object>> rows = new ArrayList<>();
        schedule.ifClosedEarly().forEach(r -> rows.add(List.of(
            DMY.format(r.closedOn()) + (r.closedOn().equals(schedule.maturityDate()) ? " (maturity)" : ""),
            r.interest(), r.paidOut())));
        String rate = schedule.ratePercent().stripTrailingZeros().toPlainString();
        List<Field> extra = List.of(
            new Field("Deposited", money(schedule.principal(), c) + " on " + DMY.format(schedule.startDate())),
            new Field("Plan", schedule.termMonths() + " months, " + rate + "% for the term"),
            new Field("Matures", DMY.format(schedule.maturityDate())));
        List<Field> totals = List.of(
            new Field("Interest at maturity", money(schedule.interestAtMaturity(), c)),
            new Field("Paid at maturity", money(schedule.amountAtMaturity(), c)));
        List<String> notes = List.of(
            "Interest is earned evenly day by day at the plan's rate; closing early pays the deposit and the interest"
                + " earned to that day.",
            "At maturity the deposit is paid out, or reinvested if you asked for that.",
            "This schedule is a guide. The policy terms and conditions govern what is paid.");
        return new CustomerDocument(ISSUER, "Deposit schedule", header(policy, productName(policy), extra), columns, rows,
            totals, notes, false);
    }

    // ---- the policy schedule (2026-10-08, the customer portal design step 3) ----

    /**
     * What the policy is, in one page: who holds it and who it insures, what it pays and to whom, what it costs and
     * from when. A funeral plan lists each covered life with what their death pays; any other policy its sum assured
     * against the life insured; a savings or unit-linked plan adds what it is worth today. A summary -- the notes say
     * the policy terms govern.
     */
    @Transactional(readOnly = true)
    public CustomerDocument policyScheduleDocument(String policyNumber) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        String c = policy.premiumCurrency() != null ? policy.premiumCurrency() : policy.sumAssuredCurrency();
        String lifeInsured = policy.lifeAssuredPartyId() == null ? "-" : partyName(policy.lifeAssuredPartyId());
        List<Column> columns = List.of(new Column("Cover", Kind.TEXT, 2.0f), new Column("Life insured", Kind.TEXT, 2.4f),
            new Column("Pays (" + c + ")", Kind.MONEY, 1.4f));
        List<List<Object>> rows = new ArrayList<>();
        if ("FUNERAL".equals(policy.productCategory())) {
            // Lives still covered; on a policy whose cover has ended, every life it covered, each marked ended.
            var lives = policyApi.coveredLives(policyNumber);
            boolean anyCovered = lives.stream().anyMatch(l -> "ACTIVE".equals(l.status()));
            lives.stream().filter(l -> !anyCovered || "ACTIVE".equals(l.status()))
                .forEach(l -> rows.add(List.of("Death of " + roleLabel(l.role().name())
                    + ("ACTIVE".equals(l.status()) ? "" : " (cover ended)"), l.fullName(), l.benefit())));
        } else if (policy.sumAssuredAmount() != null && policy.sumAssuredAmount().signum() > 0) {
            rows.add(List.of("Death benefit", lifeInsured, policy.sumAssuredAmount()));
        }
        accumulationApi.findAccount(policyNumber).ifPresent(a ->
            rows.add(List.of("Account value today", lifeInsured, a.balance())));

        List<Field> extra = new ArrayList<>(List.of(
            new Field("Life insured", lifeInsured),
            new Field("Status", policy.status() != null ? statusWords(policy.status().name()) : "-"),
            new Field("Cover from", policy.commencementDate() != null ? DMY.format(policy.commencementDate())
                : policy.issueDate() != null ? DMY.format(policy.issueDate()) : "-"),
            new Field("Ends", policy.maturityDate() != null ? DMY.format(policy.maturityDate()) : "No fixed end date")));
        if (policy.premiumAmount() != null) {
            extra.add(new Field("Premium", money(policy.premiumAmount(), c) + " " + frequency(policy.premiumFrequency())));
        }
        List<Field> totals = new ArrayList<>();
        if (policy.premiumAmount() != null) {
            totals.add(new Field("Premium", money(policy.premiumAmount(), c) + " " + frequency(policy.premiumFrequency())));
        }
        List<String> notes = new ArrayList<>();
        String paidTo = policy.beneficiaries() == null ? "" : policy.beneficiaries().stream()
            .map(b -> (b.partyId() != null ? partyName(b.partyId()) : b.freeformDesignee())
                + (b.sharePercent() != null ? " (" + b.sharePercent().stripTrailingZeros().toPlainString() + "%)" : ""))
            .collect(Collectors.joining(", "));
        notes.add(paidTo.isBlank() ? "Beneficiaries: none named." : "Beneficiaries: " + paidTo + ".");
        if ("FUNERAL".equals(policy.productCategory())) {
            notes.add("Each covered life has its own waiting period from the day its cover started; an accident is covered from day one where the plan says so.");
        }
        notes.add("This schedule summarises the policy. The policy terms and conditions govern what is paid.");
        return new CustomerDocument(ISSUER, "Policy schedule", header(policy, productName(policy), extra), columns, rows,
            totals, notes, false);
    }

    // ---- premium receipts (2026-10-08, the customer portal design step 3) ----

    /**
     * Every amount received for the policy, newest first, each under its receipt number (receipts step 1, 2026-11-05).
     * Until then this listed premiums PAID, so money received and not yet used -- a part payment, money paid ahead --
     * had no receipt at all; TIRA's Code B.5(b) asks for one for "all monies received". The cover period is that of
     * the premiums the money paid on arrival, where it paid any.
     */
    @Transactional(readOnly = true)
    public List<tz.co.nlolo.lifeplatform.omnichannel.api.ReceiptLine> receipts(String policyNumber) {
        PremiumsPaid paid = premiumsPaid(policyNumber);
        return paymentApi.receiptsForPolicy(policyNumber).stream()
            .map(r -> {
                List<PremiumPaid> premiums = paid.by(r.reference());
                return new tz.co.nlolo.lifeplatform.omnichannel.api.ReceiptLine(r.receiptId(), receivedOn(r), r.amount(),
                    r.currency(), r.reference(), r.payerRef(),
                    premiums.stream().map(PremiumPaid::from).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null),
                    premiums.stream().map(PremiumPaid::to).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null),
                    r.receiptNumber(), r.status());
            })
            .toList();
    }

    /**
     * One receipt, to keep or hand over: what came in, from whom and how, and what it was for -- each premium it paid
     * apart from what it was otherwise (Code B.5(b): "distinguish the premium from any other payment").
     */
    @Transactional(readOnly = true)
    public CustomerDocument receiptDocument(String policyNumber, UUID receiptId) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        tz.co.nlolo.lifeplatform.payment.api.ReceiptView r = paymentApi.findReceipt(receiptId)
            .filter(x -> policyNumber.equals(x.policyNumber()) && x.receiptNumber() != null)
            .orElseThrow(() -> new IllegalArgumentException("Policy " + policyNumber + " has no receipt " + receiptId));
        List<Column> columns = List.of(new Column("For", Kind.TEXT, 4.0f),
            new Column("Amount (" + r.currency() + ")", Kind.MONEY, 1.4f));
        List<List<Object>> rows = new ArrayList<>();
        BigDecimal left = r.amount();
        for (PremiumPaid p : premiumsPaid(policyNumber).by(r.reference())) {
            rows.add(List.of(p.from() != null ? "Premium, cover " + DMY.format(p.from()) + " to " + DMY.format(p.to())
                : "Premium", p.amount()));
            left = left.subtract(p.amount());
        }
        if (left.signum() > 0) {
            rows.add(List.of(otherwise(r.purpose()), left));
        }
        String how = methodWords(r.method()) + (r.reference() != null ? " " + r.reference() : "");
        List<String> notes = new ArrayList<>();
        if ("REVERSED".equals(r.status())) {
            notes.add("REVERSED: this money did not reach us, and what it paid has been taken back.");
        }
        notes.add("Received with thanks. Quote the receipt number in any question about this payment.");
        return new CustomerDocument(ISSUER, "Receipt " + r.receiptNumber(), header(policy, productName(policy), List.of(
                new Field("Receipt number", r.receiptNumber()),
                new Field("Received from", r.payerRef() != null ? r.payerRef() : "-"),
                new Field("Received on", DMY.format(receivedOn(r))),
                new Field("How", how))),
            columns, rows, List.of(new Field("Amount received", money(r.amount(), r.currency()))), notes, false,
            receivedOn(r));
    }

    // ---- payout advices (2026-11-09, receipts step 4: the user could not find a receipt for money paid out) ----

    /** Every payment made on the policy that reached its payee, newest first, each under its advice number. */
    @Transactional(readOnly = true)
    public List<tz.co.nlolo.lifeplatform.omnichannel.api.PayoutAdviceLine> payoutAdvices(String policyNumber) {
        return paymentApi.payoutsForPolicy(policyNumber).stream().map(PolicyDocuments::adviceLine).toList();
    }

    /**
     * One payout advice, to keep or hand over: what was paid, to whom, how, on which day, and the payment's own
     * reference -- what a customer quotes to their bank, and what a claim file keeps as proof of settlement.
     */
    @Transactional(readOnly = true)
    public CustomerDocument payoutAdviceDocument(String policyNumber, UUID disbursementId) {
        PolicyView policy = policyApi.getPolicy(policyNumber);
        tz.co.nlolo.lifeplatform.omnichannel.api.PayoutAdviceLine a = payoutAdvices(policyNumber).stream()
            .filter(x -> x.disbursementId().equals(disbursementId)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Policy " + policyNumber + " has no payout " + disbursementId));
        List<Column> columns = List.of(new Column("Paid for", Kind.TEXT, 4.0f),
            new Column("Amount (" + a.currency() + ")", Kind.MONEY, 1.4f));
        List<List<Object>> rows = List.of(List.of(a.what(), a.amount()));
        List<Field> facts = new ArrayList<>(List.of(
            new Field("Advice number", a.adviceNumber()),
            new Field("Paid to", a.paidTo() == null ? "-" : a.paidTo()),
            new Field("Paid on", DMY.format(a.paidOn())),
            new Field("How", a.method())));
        if (a.reference() != null) facts.add(new Field("Payment reference", a.reference()));
        return new CustomerDocument(ISSUER, "Payout advice " + a.adviceNumber(), header(policy, productName(policy), facts),
            columns, rows, List.of(new Field("Amount paid", money(a.amount(), a.currency()))),
            List.of("This advice confirms that the amount above was paid. Quote the advice number in any question about"
                + " this payment."), false, a.paidOn());
    }

    private static tz.co.nlolo.lifeplatform.omnichannel.api.PayoutAdviceLine adviceLine(
            tz.co.nlolo.lifeplatform.payment.api.DisbursementStatusView d) {
        java.time.Instant when = d.executedAt() != null ? d.executedAt() : d.createdAt();
        LocalDate paidOn = when.atZone(CIVIL_ZONE).toLocalDate();
        return new tz.co.nlolo.lifeplatform.omnichannel.api.PayoutAdviceLine(d.disbursementId(),
            adviceNumber(d.disbursementId(), paidOn), paidOn, d.amount(), d.currency(), payoutWords(d.purpose()),
            paidTo(d), payoutMethod(d.method()), d.gatewayReference());
    }

    /**
     * PA-2026-3F2A91BC: the year it was paid and the first eight characters of the payment's own id, so the same
     * payment always carries the same number and a support call can find it from either.
     */
    static String adviceNumber(UUID disbursementId, LocalDate paidOn) {
        return "PA-" + paidOn.getYear() + "-" + disbursementId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
    }

    /** What a payout was for, in a customer's words. */
    static String payoutWords(String purpose) {
        return switch (purpose == null ? "" : purpose) {
            case "CLAIM_SETTLEMENT" -> "Claim settlement";
            case "SURRENDER_PAYOUT" -> "Surrender value";
            case "WITHDRAWAL_PAYOUT", "BALANCE_WITHDRAWAL" -> "Withdrawal";
            case "ANNUITY_PAYOUT" -> "Annuity income";
            case "SURVIVAL_BENEFIT_PAYOUT" -> "Survival benefit";
            case "MATURITY_PAYOUT" -> "Maturity value";
            case "FREE_LOOK_REFUND" -> "Premium refunded in the free-look period";
            default -> {
                String words = purpose == null ? "Payment" : purpose.replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
                yield Character.toUpperCase(words.charAt(0)) + words.substring(1);
            }
        };
    }

    private static String paidTo(tz.co.nlolo.lifeplatform.payment.api.DisbursementStatusView d) {
        if (d.payeeAccountNumber() != null && !d.payeeAccountNumber().isBlank()) {
            return (d.payeeAccountName() == null ? "" : d.payeeAccountName() + ", ")
                + (d.payeeBank() == null ? "bank" : d.payeeBank()) + " account " + d.payeeAccountNumber();
        }
        return d.payeeRef();
    }

    private static String payoutMethod(String method) {
        return switch (method == null ? "" : method) {
            case "EFT" -> "Bank transfer";
            case "CHEQUE" -> "Cheque";
            default -> "Mobile money";
        };
    }

    /** What money not spent on a premium on arrival was for, in the words a customer reads. */
    private static String otherwise(String purpose) {
        return switch (purpose) {
            case "ACCOUNT_TOP_UP" -> "Savings deposit";
            case "UL_TOP_UP" -> "Unit-linked top-up";
            case "LOAN_REPAYMENT" -> "Loan repayment";
            default -> "Held on the policy's balance for the next premiums";
        };
    }

    private static String methodWords(String method) {
        return switch (method == null ? "" : method) {
            case "CASH" -> "Cash";
            case "BANK_DEPOSIT" -> "Bank deposit";
            case "CHEQUE" -> "Cheque";
            case "LIPA_NUMBER" -> "Lipa number";
            case "TANQR" -> "TANQR";
            default -> "Mobile money";
        };
    }

    /** The day the money was received: as recorded, else the day it was confirmed, else the day it was asked for. */
    private static LocalDate receivedOn(tz.co.nlolo.lifeplatform.payment.api.ReceiptView r) {
        if (r.receivedOn() != null) return r.receivedOn();
        return (r.decidedAt() != null ? r.decidedAt() : r.recordedAt()).atZone(CIVIL_ZONE).toLocalDate();
    }

    /** One premium a payment paid on arrival, with the cover it bought. */
    private record PremiumPaid(BigDecimal amount, LocalDate from, LocalDate to) {}

    /** A policy's premiums paid, by the reference of the money that paid them -- billing writes the deposit's own. */
    private record PremiumsPaid(Map<String, List<PremiumPaid>> byReference) {
        List<PremiumPaid> by(String reference) {
            return reference == null ? List.of() : byReference.getOrDefault(reference, List.of());
        }
    }

    private PremiumsPaid premiumsPaid(String policyNumber) {
        String frequency = policyApi.getPolicy(policyNumber).premiumFrequency();
        Map<UUID, InvoiceView> invoices = billingApi.listInvoices(policyNumber, null).stream()
            .collect(Collectors.toMap(InvoiceView::invoiceId, i -> i, (a, b) -> a));
        return new PremiumsPaid(billingApi.listReceipts(policyNumber).stream()
            .filter(p -> p.paymentReference() != null)
            .sorted(Comparator.comparing(ReceiptView::receivedAt))
            .collect(Collectors.groupingBy(ReceiptView::paymentReference, Collectors.mapping(p -> new PremiumPaid(
                p.amount(), coversFrom(invoices.get(p.invoiceId()), frequency), coversTo(invoices.get(p.invoiceId()), frequency)),
                Collectors.toList()))));
    }

    /**
     * The first day of cover an instalment buys. Billing dates it at the end of its period (premium in arrears), so the
     * period starts one frequency step before the due date. Null for a single premium or an unknown invoice.
     */
    private static LocalDate coversFrom(InvoiceView invoice, String frequency) {
        if (invoice == null) return null;
        if (invoice.coversFrom() != null) return invoice.coversFrom(); // recorded on the invoice since billing V11
        if (frequency == null) return null;
        return switch (frequency) {
            case "MONTHLY" -> invoice.dueDate().minusMonths(1);
            case "QUARTERLY" -> invoice.dueDate().minusMonths(3);
            case "ANNUALLY" -> invoice.dueDate().minusYears(1);
            default -> null;
        };
    }

    /** The last day of cover the instalment buys: recorded since billing V11, else the day before it fell due. */
    private static LocalDate coversTo(InvoiceView invoice, String frequency) {
        if (invoice == null) return null;
        if (invoice.coversTo() != null) return invoice.coversTo();
        return coversFrom(invoice, frequency) != null ? invoice.dueDate().minusDays(1) : null;
    }

    private String partyName(UUID partyId) {
        try {
            return partyApi.getParty(partyId).displayName();
        } catch (RuntimeException e) {
            return "-";
        }
    }

    /** "PAID_UP" as "Paid up". */
    private static String statusWords(String status) {
        String words = status.replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    static String roleLabel(String role) {
        return switch (role) {
            case "MAIN_MEMBER" -> "main member";
            case "SPOUSE" -> "spouse";
            case "CHILD" -> "child";
            case "PARENT" -> "parent";
            case "EXTENDED" -> "extended family member";
            default -> role.toLowerCase(java.util.Locale.ROOT);
        };
    }

    // ---- shared ----

    private List<Field> header(PolicyView policy, String productName, List<Field> extra) {
        PartyDetailView holder = holder(policy);
        List<Field> fields = new ArrayList<>();
        fields.add(new Field("Policyholder", holder != null ? holder.displayName() : "-"));
        fields.add(new Field("Phone", holder != null && holder.phoneNumber() != null ? holder.phoneNumber() : "-"));
        fields.add(new Field("Address", holder != null ? address(holder) : "-"));
        fields.add(new Field("Policy number", policy.policyNumber()));
        fields.add(new Field("Product", productName));
        fields.addAll(extra);
        fields.add(new Field("Printed on", DMY.format(LocalDate.now(CIVIL_ZONE))));
        return fields;
    }

    private PartyDetailView holder(PolicyView policy) {
        try {
            return policy.policyholderPartyId() != null ? partyApi.getPartyDetail(policy.policyholderPartyId()) : null;
        } catch (RuntimeException e) {
            return null; // a document still prints without the name rather than failing
        }
    }

    private String holderName(PolicyView policy) {
        PartyDetailView h = holder(policy);
        return h != null ? h.displayName() : null;
    }

    private String productName(PolicyView policy) {
        try {
            return productApi.getProduct(policy.productId()).productName();
        } catch (RuntimeException e) {
            return "-";
        }
    }

    static String address(PartyDetailView p) {
        if (p.address() == null) return "-";
        String a = java.util.stream.Stream.of(p.address().line(), p.address().ward(), p.address().district(),
                p.address().region()).filter(Objects::nonNull).filter(s -> !s.isBlank()).collect(Collectors.joining(", "));
        return a.isBlank() ? "-" : a;
    }

    private static String status(InvoiceView i, LocalDate today) {
        return switch (i.status()) {
            case PAID -> "Paid";
            case PARTIALLY_PAID -> "Partly paid";
            case WAIVED -> "Waived";
            case OVERDUE -> "Overdue";
            case IN_GRACE -> "In grace";
            case DUE -> i.dueDate().isAfter(today) ? "Upcoming" : "Due";
        };
    }

    static String frequency(String f) {
        if (f == null) return "";
        return switch (f) {
            case "MONTHLY" -> "a month";
            case "QUARTERLY" -> "a quarter";
            case "ANNUALLY" -> "a year";
            case "SINGLE" -> "once";
            default -> f.toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static String describe(LedgerEntryView e) {
        // The entry's own wording ("Top-up from +255...", "Allocation charge 5% (policy year 1)") already names it.
        String reason = e.reason();
        return reason != null && !reason.isBlank() ? reason : label(e.type());
    }

    static String label(EntryType t) {
        return switch (t) {
            case CONTRIBUTION -> "Premium";
            case TOP_UP -> "Top-up";
            case TRANSFER_IN -> "Transfer in";
            case OPENING_BALANCE -> "Balance brought across";
            case ALLOCATION_CHARGE -> "Allocation charge";
            case POLICY_FEE -> "Policy fee";
            case INTEREST -> "Interest";
            case WITHDRAWAL -> "Withdrawal";
            case SURRENDER -> "Surrender";
            case MATURITY -> "Maturity";
            case VESTING -> "Pension vested";
            case DEATH_CLAIM -> "Death claim";
            case FREE_LOOK_REFUND -> "Free-look cancellation";
            case ADJUSTMENT -> "Adjustment";
            case REVERSAL -> "Reversal";
        };
    }

    private static String joined(List<String> values) {
        String s = new LinkedHashSet<>(values.stream().filter(Objects::nonNull).filter(v -> !v.isBlank()).toList())
            .stream().collect(Collectors.joining(", "));
        return s.isEmpty() ? null : s;
    }

    private static Object opt(Object v) {
        return v == null ? "" : v;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    static String money(BigDecimal amount, String currency) {
        return amount == null ? "-" : currency + " " + DocumentPdf.money(amount);
    }
}
