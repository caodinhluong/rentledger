package dev.rentledger.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What the electricity of a rented home costs at the retail prices of the state: progressive tiers before tax,
 * then VAT. The prices come from outside, because they change about once a year.
 */
public final class ElectricityPricing {

    /** The price of every kWh above {@code overKwh} in a month of a household, up to the next tier. */
    public record Tier(int overKwh, long priceVnd) {}

    public record Tariff(LocalDate from, String decision, List<Tier> tiers) {
        public Tariff {
            tiers = tiers.stream().sorted(Comparator.comparingInt(Tier::overKwh)).toList();
            if (tiers.isEmpty() || tiers.getFirst().overKwh() != 0) {
                throw new IllegalStateException("The electricity prices from " + from + " do not start at 0 kWh");
            }
        }
    }

    public record VatRate(LocalDate from, int percent) {}

    /** {@code decision} is null at a flat price. */
    public record Line(int tier, String rangeLabel, int kwhUsed, long unitPriceVnd, long subtotalVnd, String decision) {}

    /** The lines and the VAT add up to the total. {@code vatPercent} is null at a flat price, which has everything in it. */
    public record Bill(int kwh, List<Line> lines, Integer vatPercent, long vatVnd, long totalVnd) {}

    /** A person who shares gets a quarter of the quota of a household. */
    private static final int PEOPLE_PER_QUOTA = 4;
    private static final int UNDECLARED_PRICE_OF_KWH = 101;

    private ElectricityPricing() {}

    public static Bill flat(int kwh, long priceVnd) {
        long total = Math.multiplyExact(kwh, priceVnd);
        return new Bill(kwh, List.of(new Line(1, "Flat rate", kwh, priceVnd, total, null)), null, 0L, total);
    }

    /**
     * The days from {@code first} to {@code last} are in one month. The quota of each tier is for a full month of that
     * length and shrinks with the days. If the price changes in between, both the use and the quota are split by days,
     * as the power company does without a reading on that day. The VAT is the one of the last day, when the meter is read.
     */
    public static Bill progressive(List<Tariff> tariffs, List<VatRate> vatRates, LocalDate first, LocalDate last,
                                   int kwh, ElectricityQuota quota, int people) {
        List<Tariff> valid = tariffs.stream().filter(t -> !t.from().isAfter(last)).sorted(Comparator.comparing(Tariff::from)).toList();
        int days = days(first, last);
        List<Line> lines = new ArrayList<>();
        int daysBefore = 0;
        for (int i = 0; i < valid.size(); i++) {
            Tariff tariff = valid.get(i);
            LocalDate start = tariff.from().isAfter(first) ? tariff.from() : first;
            LocalDate end = i + 1 < valid.size() ? valid.get(i + 1).from().minusDays(1) : last;
            if (end.isBefore(start)) continue;
            if (daysBefore == 0 && start.isAfter(first)) break; // no price for the first days
            int until = daysBefore + days(start, end);
            int used = share(kwh, until, days) - share(kwh, daysBefore, days);
            lines.addAll(quota == ElectricityQuota.UNDECLARED
                    ? undeclared(tariff, used)
                    : tiers(tariff, used, days(start, end) * (quota == ElectricityQuota.PER_PERSON ? people : PEOPLE_PER_QUOTA),
                            PEOPLE_PER_QUOTA * first.lengthOfMonth()));
            daysBefore = until;
        }
        if (daysBefore != days) {
            throw new IllegalArgumentException("No electricity price is known for " + first);
        }
        int percent = vatRates.stream().filter(v -> !v.from().isAfter(last)).max(Comparator.comparing(VatRate::from))
                .orElseThrow(() -> new IllegalArgumentException("No VAT rate for electricity is known for " + last)).percent();
        long net = lines.stream().mapToLong(Line::subtotalVnd).sum();
        long vat = (net * percent + 50) / 100;
        return new Bill(kwh, lines, percent, vat, net + vat);
    }

    private static List<Line> tiers(Tariff tariff, int kwh, int part, int whole) {
        List<Line> lines = new ArrayList<>();
        List<Tier> tiers = tariff.tiers();
        for (int i = 0; i < tiers.size(); i++) {
            int over = share(tiers.get(i).overKwh(), part, whole);
            boolean last = i + 1 == tiers.size();
            int upTo = last ? Integer.MAX_VALUE : share(tiers.get(i + 1).overKwh(), part, whole);
            int used = Math.min(kwh, upTo) - over;
            if (used <= 0) continue;
            long price = tiers.get(i).priceVnd();
            int from = i == 0 ? 0 : over + 1;
            String label = last ? from + "+ kWh" : from == upTo ? from + " kWh" : from + " - " + upTo + " kWh";
            lines.add(new Line(i + 1, label, used, price, used * price, tariff.decision()));
        }
        return lines;
    }

    private static List<Line> undeclared(Tariff tariff, int kwh) {
        if (kwh == 0) return List.of();
        int i = tariff.tiers().size() - 1;
        while (tariff.tiers().get(i).overKwh() >= UNDECLARED_PRICE_OF_KWH) i--;
        long price = tariff.tiers().get(i).priceVnd();
        return List.of(new Line(i + 1, "People not registered", kwh, price, kwh * price, tariff.decision()));
    }

    private static int days(LocalDate first, LocalDate last) {
        return (int) ChronoUnit.DAYS.between(first, last) + 1;
    }

    /** Whole kWh, half up. */
    private static int share(int kwh, int part, int whole) {
        return Math.toIntExact((2L * kwh * part + whole) / (2L * whole));
    }
}
