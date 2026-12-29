package dev.rentledger.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure FinTech Billing Engine for Vietnamese rental apartments:
 * - Mid-month occupancy proration rounded to nearest 1,000 VND
 * - Overdue late-fee calculation (1%/day capped at 10%, min 50,000 VND)
 * - Per-head shared building service allocation
 */
public final class BillingEngine {

    public record InvoiceCalculation(
            long rentProratedVnd,
            ElectricityPricing.Bill electricity,
            int waterM3,
            long waterTotalVnd,
            long serviceFeeVnd,
            long totalVnd
    ) {}

    private BillingEngine() {}

    /**
     * Prorates monthly base rent by daysOccupied / daysInMonth, rounded cleanly to nearest 1,000 VND.
     */
    public static long prorateRent(long monthlyRentVnd, int daysOccupied, int daysInMonth) {
        if (daysInMonth <= 0 || daysOccupied <= 0) return 0L;
        if (daysOccupied >= daysInMonth) return monthlyRentVnd;

        BigDecimal exact = BigDecimal.valueOf(monthlyRentVnd)
                .multiply(BigDecimal.valueOf(daysOccupied))
                .divide(BigDecimal.valueOf(daysInMonth), 4, RoundingMode.HALF_UP);

        return exact.divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(1000))
                .longValueExact();
    }

    /** After this many days a late fee does not grow any more. */
    public static final int LATE_FEE_MAX_DAYS = 10;

    /**
     * Overdue late fee: 1% per overdue day capped at 10%, rounded to nearest 1,000 VND, min 50,000 VND,
     * and never more than the debt itself.
     */
    public static long computeLateFeeVnd(long amountDueVnd, int daysOverdue) {
        if (amountDueVnd <= 0 || daysOverdue <= 0) return 0L;
        int cappedDays = Math.min(LATE_FEE_MAX_DAYS, daysOverdue);
        BigDecimal pct = BigDecimal.valueOf(cappedDays).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
        long raw = BigDecimal.valueOf(amountDueVnd)
                .multiply(pct)
                .divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(1000))
                .longValueExact();
        return Math.min(amountDueVnd, Math.max(50_000L, raw));
    }

    public static InvoiceCalculation calculateMonthlyBill(
            long monthlyRentVnd,
            int daysOccupied,
            int daysInMonth,
            ElectricityPricing.Bill electricity,
            int waterM3,
            long waterUnitPriceVnd,
            int occupants,
            long serviceFeePerPersonVnd
    ) {
        long proratedRent = prorateRent(monthlyRentVnd, daysOccupied, daysInMonth);

        long waterTotal = Math.max(0, waterM3) * waterUnitPriceVnd;
        long serviceFee = Math.max(1, occupants) * serviceFeePerPersonVnd;
        long total = proratedRent + electricity.totalVnd() + waterTotal + serviceFee;

        return new InvoiceCalculation(
                proratedRent,
                electricity,
                Math.max(0, waterM3),
                waterTotal,
                serviceFee,
                total
        );
    }
}
