package tz.co.nlolo.lifeplatform.reporting.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Where a run of monthly figures is heading, and how far the months sat from that (2026-11-09, the solvency forecast).
 * The spread is the standard deviation of the months around the forecast line: the forecast's range is the line plus
 * or minus it, so a steady history gives a narrow range and a jumpy one a wide range.
 *
 * <p>2026-12-19, the report review: a least-squares line through eight months -- six with no claims, then 17.8m and
 * 198m -- climbed 17.5m a month forever and forecast the company bust. So:
 * <ul>
 *   <li>under {@link #MIN_MONTHS_FOR_A_SLOPE} months there is no trend to read: the line is flat at the months'
 *   average (every month counts, the bad one too -- it is spread over the run, not projected forward);</li>
 *   <li>from a year, the slope is the median of every pair of months' slopes (Theil-Sen), and the line passes through
 *   the median of what is left: one extreme month moves neither.</li>
 * </ul>
 *
 * <p>Fewer than two months has no slope and no spread.
 */
record Trend(double intercept, double slope, double spread, int months) {

    static final int MIN_MONTHS_FOR_A_SLOPE = 12;

    static Trend fit(List<BigDecimal> values) {
        int n = values.size();
        if (n == 0) return new Trend(0, 0, 0, 0);
        double[] y = values.stream().mapToDouble(BigDecimal::doubleValue).toArray();
        if (n == 1) return new Trend(y[0], 0, 0, 1);

        double slope = 0;
        double intercept;
        if (n < MIN_MONTHS_FOR_A_SLOPE) {
            double mean = 0;
            for (double v : y) mean += v;
            intercept = mean / n;
        } else {
            List<Double> slopes = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) slopes.add((y[j] - y[i]) / (j - i));
            }
            slope = median(slopes.stream().mapToDouble(Double::doubleValue).toArray());
            double[] rest = new double[n];
            for (int i = 0; i < n; i++) rest[i] = y[i] - slope * i;
            intercept = median(rest);
        }

        double spread;
        if (n < MIN_MONTHS_FOR_A_SLOPE) {
            double squares = 0;
            for (int i = 0; i < n; i++) {
                double residual = y[i] - intercept;
                squares += residual * residual;
            }
            spread = Math.sqrt(squares / (n - 1));
        } else {
            // Robust like the line (the review, 2026-12-19): the median distance from it, scaled to a standard deviation
            // (1.4826 x MAD). A root-mean-square would let the one month the line ignores set the range all the same.
            double[] distance = new double[n];
            for (int i = 0; i < n; i++) distance[i] = Math.abs(y[i] - (intercept + slope * i));
            spread = 1.4826 * median(distance);
        }
        return new Trend(intercept, slope, spread, n);
    }

    /** Whether the line has a slope at all: only from a year of months. */
    boolean sloped() {
        return months >= MIN_MONTHS_FOR_A_SLOPE;
    }

    /** The line's value {@code ahead} months after the last month fitted (1 = the next month), to the cent. */
    BigDecimal ahead(int ahead) {
        return cents(intercept + slope * (months - 1 + ahead));
    }

    BigDecimal spreadCents() {
        return cents(spread);
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int mid = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
    }

    private static BigDecimal cents(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
