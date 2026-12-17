package tz.co.nlolo.lifeplatform.product.api;

/** An education quote the version cannot price, in words a person can act on. 422. */
public class EducationQuoteRefusedException extends RuntimeException {
    public EducationQuoteRefusedException(String message) { super(message); }
}
