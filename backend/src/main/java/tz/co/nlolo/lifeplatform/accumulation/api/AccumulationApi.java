package tz.co.nlolo.lifeplatform.accumulation.api;

import java.util.List;
import java.util.Optional;

/**
 * The accumulation engine's published face (product step 3). It OWNS an account's balance and every
 * transaction that changes it: other modules ask through here or by event, and nothing else writes
 * the balance. Tenant from {@code TenantContext} throughout. Tasks 3-8 add the acting methods.
 */
public interface AccumulationApi {

    /** Empty for a policy on a SCALE version -- every policy sold before this step. */
    Optional<AccountView> findAccount(String policyNumber);

    boolean isAccount(String policyNumber);

    /**
     * Closes the account of a plan that was never paid into -- nothing ever credited, nothing on its way -- and lapses
     * its policy with the reason NEVER_FUNDED (2026-12-19 savings review, the user: "lapse, but the policy also can be
     * closed"). Moves no money. Reinstating the policy reopens the account, as an exhausted one does.
     */
    AccountView closeNeverFunded(String policyNumber, String closedBy);

    /**
     * Credits the savings a migrated customer already had in the old administration system (2026-12-21, savings
     * review answer 2). Once per account, only on a policy issued as a MIGRATION and in force, with no fees: the
     * entry is an OPENING_BALANCE, booked against the migration suspense (9190), not as cash received.
     *
     * <p>A fixed-term deposit also takes the day it started in the old system and the rate agreed for its term: its
     * term runs from that day, so it matures on time and its interest so far counts from then. Any other account
     * takes the balance alone ({@code depositStart} and {@code depositRatePercent} null).
     *
     * <p>Publishes {@code accumulation.BalanceBroughtAcross}; billing waives a single-premium policy's unpaid opening
     * premium on it, since that premium was paid in the old system.
     */
    AccountView bringBalanceAcross(String policyNumber, java.math.BigDecimal amount, String oldReference,
                                   java.time.LocalDate depositStart, java.math.BigDecimal depositRatePercent,
                                   String broughtBy);

    /** Every entry, in sequence order. Immutable history: corrections appear as REVERSAL entries. */
    List<LedgerEntryView> entries(String policyNumber);

    /** ADMIN proposes; a DIFFERENT ADMIN or a FINANCE_OFFICER approves (spec §10.11). */
    RateDeclarationView proposeRate(java.util.UUID productId, java.math.BigDecimal ratePercent,
                                    java.time.LocalDate effectiveFrom, String proposedBy);

    /**
     * Refused when the proposer approves, and when the rate would take effect on or before interest
     * already credited on any account of the product -- checked again here, because the month-end
     * run may have passed the date since the proposal.
     */
    RateDeclarationView approveRate(java.util.UUID declarationId, String approvedBy);

    /** Only a PROPOSED rate: an approved one may already have earned interest. */
    RateDeclarationView withdrawRate(java.util.UUID declarationId, String withdrawnBy);

    /** Newest effective date first. */
    List<RateDeclarationView> listRates(java.util.UUID productId);

    /**
     * What a savings product would pay, before any policy exists -- see {@link SavingsQuoteView}.
     *
     * <p>Read-only and side-effect free: it opens no account, starts no deposit period and posts nothing. Answers
     * for a version whose accumulation plan keeps an account (a savings account, a fixed-term deposit); any other
     * version raises {@link AccumulationStateException}, since there is no account for it to describe.
     *
     * @param amount the deposit or opening balance to price; a deposit's band is read from it
     * @param termMonths a deposit's term. Null asks what terms are offered without pricing one. Ignored by an
     *     account, which runs until it is closed.
     * @param asOf the proposed commencement -- the day the rate is read on and the term counted from
     */
    SavingsQuoteView quoteProductSavings(java.util.UUID productId, java.util.UUID productVersionId,
                                         java.math.BigDecimal amount, Integer termMonths, java.time.LocalDate asOf);

    /**
     * The same, with what a term account (2026-10-21) is also quoted on: the rate the case would name, how often the
     * contribution is paid, and -- in place of {@code amount} -- the figure the customer wants at maturity, for which
     * the contribution is solved. Ignored by a deposit and an ordinary account.
     */
    SavingsQuoteView quoteProductSavings(java.util.UUID productId, java.util.UUID productVersionId,
                                         java.math.BigDecimal amount, Integer termMonths, java.time.LocalDate asOf,
                                         java.math.BigDecimal ratePercent, String frequency,
                                         java.math.BigDecimal targetAmount);

    // ---- Money in and out (task 6) ------------------------------------------------------------

    /**
     * Valued now and again at approval. Refused when it would leave less than the version's minimum
     * balance, net of any loan lien.
     */
    WithdrawalView requestWithdrawal(String policyNumber, java.math.BigDecimal amount, String payeeRef, String requestedBy);

    /** The same, paid by the route the person chose: mobile money, bank transfer or cheque (2026-10-28). */
    WithdrawalView requestWithdrawal(String policyNumber, java.math.BigDecimal amount,
                                     tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy);

    /** A second person. Posts the WITHDRAWAL entry and requests the payment; a failed payment is reversed. */
    WithdrawalView approveWithdrawal(java.util.UUID withdrawalId, String approvedBy);

    /** Refused, with a reason, by someone other than the requester. Nothing is posted: the money never left. */
    WithdrawalView rejectWithdrawal(java.util.UUID withdrawalId, String rejectedBy, String reason);

    List<WithdrawalView> listWithdrawals(String policyNumber);

    /** Requests the collection from payment; credited, at the contribution rate, when payment confirms it. */
    TopUpView requestTopUp(String policyNumber, java.math.BigDecimal amount, String payerRef, String requestedBy);

    List<TopUpView> listTopUps(String policyNumber);

    /** Money already received from another scheme, recorded with its source; credited at the transfer rate. */
    TransferInView recordTransferIn(String policyNumber, java.math.BigDecimal amount, String sourceScheme,
                                    String documentRef, String recordedBy);

    List<TransferInView> listTransfersIn(String policyNumber);

    /** A person's correction: a signed amount and a reason, posted only once a second person approves. */
    AdjustmentView proposeAdjustment(String policyNumber, java.math.BigDecimal amount, String reason, String proposedBy);

    AdjustmentView approveAdjustment(java.util.UUID adjustmentId, String approvedBy);

    AdjustmentView rejectAdjustment(java.util.UUID adjustmentId, String rejectedBy);

    List<AdjustmentView> listAdjustments(String policyNumber);

    // ---- The same five, once per Idempotency-Key -----------------------------------------------
    //
    // What the REST layer calls. A repeat of the key answers with what the first request created and
    // creates nothing, so a client retrying after a timeout cannot collect, credit or propose twice.
    // A key reused for a different request is refused. The unkeyed forms above remain for in-process
    // callers, which carry their own source references; it is over HTTP that retries happen.

    WithdrawalView requestWithdrawal(String policyNumber, java.math.BigDecimal amount, String payeeRef, String requestedBy,
                                     String idempotencyKey);

    WithdrawalView requestWithdrawal(String policyNumber, java.math.BigDecimal amount,
                                     tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy, String idempotencyKey);

    TopUpView requestTopUp(String policyNumber, java.math.BigDecimal amount, String payerRef, String requestedBy,
                           String idempotencyKey);

    /**
     * Money already received for the account (2026-10-28, user decision: one person, no second signature): cash, a
     * bank deposit, a cheque, a Lipa number or TANQR, with the method's own reference and the day it came. Credited
     * as soon as payment has receipted it.
     */
    TopUpView recordTopUp(String policyNumber, java.math.BigDecimal amount, String method, String reference,
                          java.time.LocalDate receivedOn, String payerRef, String recordedBy, String idempotencyKey);

    /**
     * As above, for cash an agent collected (2026-11-11): {@code fieldReceiptId} names the agent's cash this deposit
     * brings in, so confirming it closes that cash. Null is an ordinary deposit.
     */
    TopUpView recordTopUp(String policyNumber, java.math.BigDecimal amount, String method, String reference,
                          java.time.LocalDate receivedOn, String payerRef, String recordedBy, String idempotencyKey,
                          java.util.UUID fieldReceiptId);

    TransferInView recordTransferIn(String policyNumber, java.math.BigDecimal amount, String sourceScheme,
                                    String documentRef, String recordedBy, String idempotencyKey);

    AdjustmentView proposeAdjustment(String policyNumber, java.math.BigDecimal amount, String reason, String proposedBy,
                                     String idempotencyKey);

    RateDeclarationView proposeRate(java.util.UUID productId, java.math.BigDecimal ratePercent,
                                    java.time.LocalDate effectiveFrom, String proposedBy, String idempotencyKey);

    // ---- Closing (task 7) ----------------------------------------------------------------------

    /** What a closing on {@code asOf} would move. The surrender approval screen shows it. */
    ClosingQuote quoteClosing(String policyNumber, java.time.LocalDate asOf);

    /** Read-only. What the account held at the death, before anything dated after it. */
    DeathValuation valueAtDeath(String policyNumber, java.time.LocalDate dateOfDeath);

    /**
     * Closes the account on the maturity date and returns what the MATURITY entry moved. Idempotent
     * on the instalment: asked again, it returns the same figure and posts nothing.
     */
    java.math.BigDecimal closeForMaturity(String policyNumber, java.util.UUID instalmentId, java.time.LocalDate dueDate);

    /**
     * Closes the account on the vesting date with interest to that day and returns what the VESTING
     * entry moved (product step 5 D2). Idempotent on the policy: asked again, it returns the same
     * figure and posts nothing. An account already closed returns zero.
     */
    java.math.BigDecimal closeForVesting(String policyNumber, java.time.LocalDate vestingDate);

    // ---- Statements (task 8) ---------------------------------------------------------------------

    /** Computed and reconciled, not filed. The console's Statement tab. */
    StatementView statement(String policyNumber, java.time.LocalDate from, java.time.LocalDate to);

    /**
     * Built, reconciled, rendered as a PDF and filed -- or the existing record when nothing new has
     * been posted since, so regenerating is provably the same statement.
     */
    StatementRecordView generateStatement(String policyNumber, java.time.LocalDate from, java.time.LocalDate to,
                                          String generatedBy);

    List<StatementRecordView> listStatements(String policyNumber);

    byte[] statementPdf(java.util.UUID statementId);

    // ---- Fixed-term deposits (2026-10-02) ------------------------------------------------------

    /** True when the policy's account is on a deposit version. */
    boolean isDeposit(String policyNumber);

    /** Empty for any policy that is not a fixed-term deposit. */
    Optional<DepositView> findDeposit(String policyNumber);

    /**
     * The client's choice for the end of the running term, superseding any earlier one (D7). A
     * reinvestment names a term the version active for new business offers. Once per key.
     */
    MaturityInstructionView recordMaturityInstruction(String policyNumber, MaturityAction action, Integer termMonths,
                                                      String payeeRef, String recordedBy, String idempotencyKey);

    /** The same, a pay-out naming how it is paid (2026-10-28); route null pays the number the deposit came from. */
    MaturityInstructionView recordMaturityInstruction(String policyNumber, MaturityAction action, Integer termMonths,
                                                      tz.co.nlolo.lifeplatform.PayoutRoute route, String recordedBy, String idempotencyKey);

    /** Finance pays a matured deposit that had no number to go to. Once per key. */
    DepositPeriodView payOutMaturedDeposit(String policyNumber, String payeeRef, String requestedBy, String idempotencyKey);

    /** The same, by the route finance chose: mobile money, a bank transfer or a cheque (2026-10-28). */
    DepositPeriodView payOutMaturedDeposit(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy, String idempotencyKey);

    /** Matured deposits whose money waits for a payee, longest-waiting first. */
    List<AwaitingPayeeView> listAwaitingPayee();

    // ---- Term accounts (2026-10-21) -------------------------------------------------------------

    /** Empty for any policy that is not a term account. */
    Optional<TermAccountView> findTermAccount(String policyNumber);

    /** Finance pays a matured term account that had no number to go to, or whose payment failed. Once per key. */
    TermAccountView payOutMaturedTermAccount(String policyNumber, String payeeRef, String requestedBy, String idempotencyKey);

    /** The same, by the route finance chose: mobile money, a bank transfer or a cheque (2026-10-28). */
    TermAccountView payOutMaturedTermAccount(String policyNumber, tz.co.nlolo.lifeplatform.PayoutRoute route, String requestedBy, String idempotencyKey);

    /** Matured term accounts whose money waits for a payee, longest-waiting first. */
    List<AwaitingPayeeView> listTermAccountsAwaitingPayee();
}
