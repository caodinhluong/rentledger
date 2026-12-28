package dev.rentledger.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure FinTech Billing Engine for Vietnamese rental apartments:
 * - Official EVN 6-tier progressive electricity tariff (with BigDecimal precision)
 * - Optional flat boarding-house electricity tariff
 * - Mid-month occupancy proration rounded to nearest 1,000 VND
 * - Overdue late-fee calculation (1%/day capped at 10%, min 50,000 VND)
 * - Per-head shared building service allocation
 */
public final class BillingEngine {

    public record EvnTier(int tier, String rangeLabel, int maxUnits, long unitPriceVnd) {}

    public record TierBreakdown(int tier, String rangeLabel, int kwhUsed, long unitPriceVnd, long subtotalVnd) {}

    public record InvoiceCalculation(
            long rentProratedVnd,
            int electricityKwh,
            long electricityTotalVnd,
            List<TierBreakdown> electricityTiers,
            int waterM3,
            long waterTotalVnd,
            long serviceFeeVnd,
            long totalVnd
    ) {}

    // Vietnam EVN 6-tier residential progressive electricity schedule (VND/kWh)
    public static final List<EvnTier> EVN_6_TIERS = List.of(
            new EvnTier(1, "0 - 50 kWh", 50, 1_806L),
            new EvnTier(2, "51 - 100 kWh", 50, 1_866L),
            new EvnTier(3, "101 - 200 kWh", 100, 2_167L),
            new EvnTier(4, "201 - 300 kWh", 100, 2_729L),
            new EvnTier(5, "301 - 400 kWh", 100, 3_050L),
            new EvnTier(6, "401+ kWh", Integer.MAX_VALUE, 3_151L)
    );

    private BillingEngine() {}

    public static List<TierBreakdown> computeEvnProgressive(int kwhUsed) {
        int remaining = Math.max(0, kwhUsed);
        List<TierBreakdown> breakdown = new ArrayList<>();

        for (EvnTier t : EVN_6_TIERS) {
            if (remaining <= 0) break;
            int consumed = Math.min(remaining, t.maxUnits());
            long subtotal = consumed * t.unitPriceVnd();
            breakdown.add(new TierBreakdown(t.tier(), t.rangeLabel(), consumed, t.unitPriceVnd(), subtotal));
            remaining -= consumed;
        }
        return breakdown;
    }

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
            int electricityKwh,
            boolean useEvnProgressive,
            long flatElectricityPriceVnd,
            int waterM3,
            long waterUnitPriceVnd,
            int occupants,
            long serviceFeePerPersonVnd
    ) {
        long proratedRent = prorateRent(monthlyRentVnd, daysOccupied, daysInMonth);

        List<TierBreakdown> elecTiers;
        long elecTotal;
        if (useEvnProgressive) {
            elecTiers = computeEvnProgressive(electricityKwh);
            elecTotal = elecTiers.stream().mapToLong(TierBreakdown::subtotalVnd).sum();
            elecTotal = Math.round(elecTotal / 1000.0) * 1000L;
        } else {
            int safeKwh = Math.max(0, electricityKwh);
            elecTotal = safeKwh * flatElectricityPriceVnd;
            elecTiers = List.of(new TierBreakdown(1, "Flat rate", safeKwh, flatElectricityPriceVnd, elecTotal));
        }

        long waterTotal = Math.max(0, waterM3) * waterUnitPriceVnd;
        long serviceFee = Math.max(1, occupants) * serviceFeePerPersonVnd;
        long total = proratedRent + elecTotal + waterTotal + serviceFee;

        return new InvoiceCalculation(
                proratedRent,
                Math.max(0, electricityKwh),
                elecTotal,
                elecTiers,
                Math.max(0, waterM3),
                waterTotal,
                serviceFee,
                total
        );
    }
}
