package tz.co.nlolo.lifeplatform.accumulation.infrastructure;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies for money moving on an account. Money arrives as a decimal STRING with the
 * server's pattern, as every money body on this platform does -- never a JSON number.
 */
final class AccountRequestBodies {
    private AccountRequestBodies() {}

    static final String AMOUNT = "^\\d+(\\.\\d{1,2})?$";
    static final String SIGNED_AMOUNT = "^-?\\d+(\\.\\d{1,2})?$";
    static final String AMOUNT_MESSAGE = "must be an amount with at most two decimals";

    /** method blank = mobile money to payeeRef; EFT needs the bank fields; CHEQUE names the payee in payeeRef. */
    record Withdrawal(@NotBlank @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String amount,
                      @Size(max = 200) String payeeRef,
                      @Size(max = 20) String method,
                      @Size(max = 100) String payeeBank,
                      @Size(max = 100) String payeeBranch,
                      @Size(max = 200) String payeeAccountName,
                      @Size(max = 50) String payeeAccountNumber) {}

    /**
     * method blank or MOBILE_MONEY = a request to payerRef's phone. Any other method is money already received:
     * its reference and receivedOn are required, payerRef optional (2026-10-28).
     */
    record TopUp(@NotBlank @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String amount,
                 @Size(max = 200) String payerRef,
                 @Size(max = 20) String method,
                 @Size(max = 100) String reference,
                 java.time.LocalDate receivedOn,
                 /** The agent's cash this deposit brings in (2026-11-11); absent for an ordinary deposit. */
                 java.util.UUID fieldReceiptId) {}

    /** Why a request is refused. */
    record Rejection(@NotBlank @Size(max = 500) String reason) {}

    record TransferIn(@NotBlank @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String amount,
                      @NotBlank @Size(max = 200) String sourceScheme,
                      @Size(max = 200) String documentRef) {}

    /**
     * Savings brought across at migration (2026-12-21). {@code oldReference}: the old system's record, such as its
     * policy number. A fixed deposit also sends the day it started there and the rate agreed for its term; any other
     * account leaves both out.
     */
    record BringAcross(@NotBlank @Pattern(regexp = AMOUNT, message = AMOUNT_MESSAGE) String amount,
                       @NotBlank @Size(max = 100) String oldReference,
                       java.time.LocalDate depositStartDate,
                       @Pattern(regexp = "^\\d{1,2}(\\.\\d{1,4})?$", message = "must be a rate with at most four decimals")
                       String depositRatePercent) {}

    /** Signed: a correction may take money out as well as put it in. */
    record Adjustment(@NotBlank @Pattern(regexp = SIGNED_AMOUNT, message = AMOUNT_MESSAGE) String amount,
                      @NotBlank @Size(max = 500) String reason) {}
}
