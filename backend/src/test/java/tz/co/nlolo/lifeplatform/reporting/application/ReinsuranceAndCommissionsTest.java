package tz.co.nlolo.lifeplatform.reporting.application;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tz.co.nlolo.lifeplatform.distribution.api.CommissionAccrualView;
import tz.co.nlolo.lifeplatform.distribution.api.CommissionStatementView;
import tz.co.nlolo.lifeplatform.distribution.api.DistributionApi;
import tz.co.nlolo.lifeplatform.distribution.api.StatementStatus;
import tz.co.nlolo.lifeplatform.distribution.api.TierType;
import tz.co.nlolo.lifeplatform.reporting.api.ReportFigure;
import tz.co.nlolo.lifeplatform.reporting.api.ReportFilter;
import tz.co.nlolo.lifeplatform.reporting.api.ReportSection;
import tz.co.nlolo.lifeplatform.reporting.infrastructure.ReportQueries;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/** The reinsurance and commission reports (2026-11-09, the reports redesign batch 5), on hand-made rows. */
class ReinsuranceAndCommissionsTest {

    private static final UUID AGENT = UUID.randomUUID();
    private static final UUID PRODUCT = UUID.randomUUID();

    private static CommissionAccrualView accrual(TierType tier, String amount, UUID reverses) {
        return new CommissionAccrualView(UUID.randomUUID(), AGENT, UUID.randomUUID(), "P-1", tier, new BigDecimal(amount),
            "TZS", "2026-10", "ref", reverses, null, null, PRODUCT, "Term", LocalDate.of(2026, 10, 5));
    }

    /**
     * 2026-12-19, the report review: two 10m commissions booked in error and reversed by "correct a commission" read as
     * 20m "clawed back (lapses and free-look cancellations)". A correction is its own line, net of the right amount it
     * restates (10m to 200,000 is -9.8m); booked is unchanged.
     */
    @Test
    void aStaffCorrectionIsNotAClawback() {
        DistributionApi distribution = Mockito.mock(DistributionApi.class);
        UUID wrong = UUID.randomUUID();
        Mockito.when(distribution.listAccrualsBetween("2026-10", "2026-10")).thenReturn(List.of(
            accrual(TierType.FIRST_YEAR, "10000000.00", null),
            new CommissionAccrualView(UUID.randomUUID(), AGENT, UUID.randomUUID(), "P-1", TierType.FIRST_YEAR,
                new BigDecimal("-10000000.00"), "TZS", "2026-10", "correction:" + wrong, wrong, null, null, PRODUCT,
                "Term", LocalDate.of(2026, 10, 6)),
            new CommissionAccrualView(UUID.randomUUID(), AGENT, UUID.randomUUID(), "P-1", TierType.FIRST_YEAR,
                new BigDecimal("200000.00"), "TZS", "2026-10", "restated:" + wrong, null, null, null, PRODUCT,
                "Term", LocalDate.of(2026, 10, 6)),
            accrual(TierType.FIRST_YEAR, "-500.00", UUID.randomUUID())));
        Mockito.when(distribution.listStatementsBetween("2026-10", "2026-10")).thenReturn(List.of());
        ReportQueries queries = Mockito.mock(ReportQueries.class);
        Mockito.when(queries.collectedByProduct(any(), any(), any(), any())).thenReturn(Map.of());
        ReportingClock clock = Mockito.mock(ReportingClock.class);
        Mockito.when(clock.clock()).thenReturn(Clock.fixed(Instant.parse("2026-11-09T09:00:00Z"), ZoneId.of("UTC")));

        ReportBody body = new CommissionsReport(distribution, queries, clock)
            .body(UUID.randomUUID(), ReportFilter.months(YearMonth.of(2026, 10), YearMonth.of(2026, 10)),
                Mockito.mock(Labels.class));

        Map<String, String> byLine = new java.util.HashMap<>();
        body.sections().get(0).rows().forEach(r -> byLine.put(r.get("line"), r.get("amount")));
        assertEquals("-500.00", byLine.get("Clawed back (lapses and free-look cancellations)"));
        assertEquals("10000000.00", byLine.get("First-year commission"), "the restated 200,000 is not new commission");
        assertEquals("-9800000.00", byLine.get("Corrected (wrong amounts reversed by staff)"));
        assertEquals("199500.00", byLine.get("Commission booked"));
        Map<String, String> agent = body.sections().get(1).rows().get(0);
        assertEquals("-500.00", agent.get("clawbacks"));
        assertEquals("-9800000.00", agent.get("corrections"));
        assertEquals("500.00", body.figures().stream().filter(f -> f.key().equals("clawbacks")).findFirst()
            .map(ReportFigure::value).orElseThrow());
    }

    private static CommissionStatementView statement(String period, String total, StatementStatus status) {
        return new CommissionStatementView(UUID.randomUUID(), AGENT, period, new BigDecimal(total), "TZS", status, null, null);
    }

    /**
     * 1,000 first-year + 200 renewal + 50 override, less a 300 clawback, is 950 booked; 600 of it paid on a statement
     * leaves 350 unpaid. Against 10,000 of premium, commission is 9.5% of it.
     */
    @Test
    void commissionRunsFromEarnedThroughClawbacksToPaid() {
        DistributionApi distribution = Mockito.mock(DistributionApi.class);
        Mockito.when(distribution.listAccrualsBetween("2026-10", "2026-10")).thenReturn(List.of(
            accrual(TierType.FIRST_YEAR, "1000.00", null), accrual(TierType.RENEWAL, "200.00", null),
            accrual(TierType.SUPERVISOR_OVERRIDE, "50.00", null),
            accrual(TierType.FIRST_YEAR, "-300.00", UUID.randomUUID())));
        Mockito.when(distribution.listStatementsBetween("2026-10", "2026-10")).thenReturn(List.of(
            statement("2026-10", "600.00", StatementStatus.PAID)));
        ReportQueries queries = Mockito.mock(ReportQueries.class);
        Mockito.when(queries.collectedByProduct(any(), any(), any(), any()))
            .thenReturn(Map.of(PRODUCT.toString(), new BigDecimal("10000.00")));
        ReportingClock clock = Mockito.mock(ReportingClock.class);
        Mockito.when(clock.clock()).thenReturn(Clock.fixed(Instant.parse("2026-11-09T09:00:00Z"), ZoneId.of("UTC")));

        ReportBody body = new CommissionsReport(distribution, queries, clock)
            .body(UUID.randomUUID(), ReportFilter.months(YearMonth.of(2026, 10), YearMonth.of(2026, 10)),
                Mockito.mock(Labels.class));

        ReportSection movement = body.sections().get(0);
        assertEquals(List.of("1000.00", "200.00", "50.00", "0.00", "-300.00", "0.00", "950.00", "-600.00", "350.00"),
            movement.rows().stream().map(r -> r.get("amount")).toList());
        assertEquals("950.00", body.sections().get(2).rows().get(0).get("commission"));
        assertEquals("9.50", body.sections().get(2).rows().get(0).get("ratio"));
        assertEquals("9.5", body.figures().stream().filter(f -> f.key().equals("ratio")).findFirst()
            .map(ReportFigure::value).orElseThrow());
    }

    @Test
    void anUnpaidStatementIsAgedFromItsMonth() {
        ReportSection s = CommissionsReport.unpaid(List.of(statement("2026-10", "100.00", StatementStatus.CLOSED),
            statement("2026-07", "40.00", StatementStatus.AWAITING_PAYOUT_APPROVAL),
            statement("2026-01", "10.00", StatementStatus.PAYOUT_FAILED),
            statement("2026-09", "999.00", StatementStatus.PAID)), LocalDate.of(2026, 11, 9));
        assertEquals(List.of("100.00", "0.00", "40.00", "10.00"), s.rows().stream().map(r -> r.get("amount")).toList());
        assertEquals("150.00", s.totals().get("amount"), "a paid statement is not unpaid");
    }

    @Test
    void aStatementCountsWhenItsQuarterTouchesTheMonths() {
        assertTrue(ReinsuranceReport.overlaps("2026-Q3", YearMonth.of(2026, 9), YearMonth.of(2026, 10)));
        assertTrue(ReinsuranceReport.overlaps("2026-Q4", YearMonth.of(2026, 9), YearMonth.of(2026, 10)));
        assertFalse(ReinsuranceReport.overlaps("2026-Q2", YearMonth.of(2026, 9), YearMonth.of(2026, 10)));
        assertFalse(ReinsuranceReport.overlaps("garbage", YearMonth.of(2026, 1), YearMonth.of(2026, 12)));
        assertEquals("Pending approval", ReinsuranceReport.readable("PENDING_APPROVAL"));
    }
}
