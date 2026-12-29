package dev.rentledger.domain;

import dev.rentledger.domain.ElectricityPricing.Bill;
import dev.rentledger.domain.ElectricityPricing.Line;
import dev.rentledger.domain.ElectricityPricing.Tariff;
import dev.rentledger.domain.ElectricityPricing.Tier;
import dev.rentledger.domain.ElectricityPricing.VatRate;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static dev.rentledger.domain.ElectricityQuota.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Expected amounts are worked out by hand from the published prices. */
class ElectricityPricingTest {

    private static final Tariff SIX = new Tariff(LocalDate.of(2025, 5, 10), "1279", List.of(
            new Tier(0, 1984), new Tier(50, 2050), new Tier(100, 2380), new Tier(200, 2998), new Tier(300, 3350), new Tier(400, 3460)));
    /** Not in order, as rows may come from the database. */
    private static final Tariff FIVE = new Tariff(LocalDate.of(2026, 11, 1), "2892", List.of(
            new Tier(700, 3844), new Tier(0, 1901), new Tier(100, 2289), new Tier(200, 2894), new Tier(400, 3456)));
    private static final List<VatRate> VAT = List.of(new VatRate(LocalDate.of(2027, 1, 1), 10), new VatRate(LocalDate.of(2023, 7, 1), 8));

    private static Bill bill(String first, String last, int kwh, ElectricityQuota quota, int people) {
        return ElectricityPricing.progressive(List.of(FIVE, SIX), VAT, LocalDate.parse(first), LocalDate.parse(last), kwh, quota, people);
    }

    private static void addsUp(Bill bill) {
        assertThat(bill.lines()).allSatisfy(l -> assertThat(l.subtotalVnd()).isEqualTo(l.kwhUsed() * l.unitPriceVnd()));
        assertThat(bill.lines().stream().mapToInt(Line::kwhUsed).sum()).isEqualTo(bill.kwh());
        assertThat(bill.lines().stream().mapToLong(Line::subtotalVnd).sum() + bill.vatVnd()).isEqualTo(bill.totalVnd());
    }

    @Test
    void takesThePricesAndTheVatOfTheMonth() {
        Bill december = bill("2026-12-01", "2026-12-31", 265, HOUSEHOLD, 2);
        assertThat(december.lines()).extracting(Line::rangeLabel).containsExactly("0 - 100 kWh", "101 - 200 kWh", "201 - 400 kWh");
        assertThat(december.lines()).extracting(Line::kwhUsed).containsExactly(100, 100, 65);
        assertThat(december.vatPercent()).isEqualTo(8);
        assertThat(december.vatVnd()).isEqualTo(48_569L); // 8% of 607,110
        assertThat(december.totalVnd()).isEqualTo(655_679L);

        Bill october = bill("2026-10-01", "2026-10-31", 430, HOUSEHOLD, 2);
        assertThat(october.lines()).extracting(Line::decision).containsOnly("1279").hasSize(6);
        assertThat(october.totalVnd()).isEqualTo(1_178_300L + 94_264L);

        assertThat(bill("2027-01-01", "2027-01-31", 265, HOUSEHOLD, 2).totalVnd()).isEqualTo(607_110L + 60_711L);
        assertThat(bill("2026-12-01", "2026-12-31", 800, HOUSEHOLD, 1).lines().getLast().rangeLabel()).isEqualTo("701+ kWh");
        List.of(december, october).forEach(ElectricityPricingTest::addsUp);
    }

    @Test
    void peopleWhoShareGetAQuarterOfTheQuotaEach() {
        assertThat(bill("2026-12-01", "2026-12-31", 200, PER_PERSON, 1).lines()).extracting(Line::kwhUsed).containsExactly(25, 25, 50, 75, 25);
        assertThat(bill("2026-12-01", "2026-12-31", 200, PER_PERSON, 3).lines()).extracting(Line::kwhUsed).containsExactly(75, 75, 50);
        assertThat(bill("2026-12-01", "2026-12-31", 200, PER_PERSON, 4)).isEqualTo(bill("2026-12-01", "2026-12-31", 200, HOUSEHOLD, 1));
        assertThat(bill("2026-12-01", "2026-12-31", 200, PER_PERSON, 6).lines()).extracting(Line::kwhUsed).containsExactly(150, 50);
    }

    @Test
    void withoutRegisteredPeopleEveryKwhHasThePriceOf101To200() {
        Bill now = bill("2026-12-01", "2026-12-31", 500, UNDECLARED, 3);
        assertThat(now.lines()).singleElement().satisfies(l -> assertThat(List.of(l.tier(), l.unitPriceVnd())).isEqualTo(List.of(2, 2289L)));
        assertThat(now.totalVnd()).isEqualTo(1_144_500L + 91_560L);
        assertThat(bill("2026-10-01", "2026-10-31", 10, UNDECLARED, 3).lines()).extracting(Line::unitPriceVnd).containsExactly(2380L);
        assertThat(bill("2026-10-01", "2026-10-31", 0, UNDECLARED, 3).totalVnd()).isZero();
    }

    @Test
    void partOfAMonthGetsPartOfTheQuota() {
        // 18 of 31 days: tiers up to 58, 116 and 232 kWh
        Bill movedIn = bill("2026-12-14", "2026-12-31", 185, HOUSEHOLD, 1);
        assertThat(movedIn.lines()).extracting(Line::kwhUsed).containsExactly(58, 58, 69);
        assertThat(movedIn.lines()).extracting(Line::rangeLabel).containsExactly("0 - 58 kWh", "59 - 116 kWh", "117 - 232 kWh");
        Bill oneDay = bill("2026-12-31", "2026-12-31", 3, PER_PERSON, 1);
        assertThat(oneDay.lines()).extracting(Line::kwhUsed).containsExactly(1, 1, 1);
        assertThat(oneDay.lines()).extracting(Line::rangeLabel).containsExactly("0 - 1 kWh", "2 kWh", "3 kWh");
        List.of(movedIn, oneDay).forEach(ElectricityPricingTest::addsUp);
    }

    @Test
    void aPriceChangeInsideTheMonthSplitsUseAndQuotaByDays() {
        Tariff before = new Tariff(LocalDate.of(2024, 10, 11), "2699", List.of(new Tier(0, 1893), new Tier(50, 1956), new Tier(100, 2271)));
        Bill may = ElectricityPricing.progressive(List.of(SIX, before, FIVE), VAT, LocalDate.of(2025, 5, 1), LocalDate.of(2025, 5, 31), 155, HOUSEHOLD, 1);
        // 9 days: 45 kWh, the tiers end at 15 and 29. 22 days: 110 kWh, the tiers end at 35 and 71
        assertThat(may.lines()).extracting(Line::decision).containsExactly("2699", "2699", "2699", "1279", "1279", "1279");
        assertThat(may.lines()).extracting(Line::kwhUsed).containsExactly(15, 14, 16, 35, 36, 39);
        addsUp(may);

        assertThat(ElectricityPricing.progressive(List.of(SIX, before), VAT, LocalDate.of(2025, 5, 10), LocalDate.of(2025, 5, 31), 100, HOUSEHOLD, 1).lines())
                .extracting(Line::decision).containsOnly("1279");
        assertThat(ElectricityPricing.progressive(List.of(SIX, before), VAT, LocalDate.of(2025, 5, 1), LocalDate.of(2025, 5, 9), 100, HOUSEHOLD, 1).lines())
                .extracting(Line::decision).containsOnly("2699");
    }

    @Test
    void theVatIsTheOneOfTheLastDay() {
        List<VatRate> midMonth = List.of(new VatRate(LocalDate.of(2023, 7, 1), 8), new VatRate(LocalDate.of(2026, 12, 15), 10));
        for (int last : new int[]{14, 15, 31}) {
            assertThat(ElectricityPricing.progressive(List.of(FIVE), midMonth, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, last), 100, HOUSEHOLD, 1).vatPercent())
                    .isEqualTo(last < 15 ? 8 : 10);
        }
    }

    @Test
    void refusesToGuessAPrice() {
        assertThatThrownBy(() -> bill("2025-05-01", "2025-05-31", 10, HOUSEHOLD, 1)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("2025-05-01");
        assertThatThrownBy(() -> ElectricityPricing.progressive(List.of(SIX), List.of(), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), 10, HOUSEHOLD, 1))
                .hasMessageContaining("VAT");
        assertThatThrownBy(() -> new Tariff(LocalDate.of(2027, 1, 1), "x", List.of(new Tier(100, 2000)))).hasMessageContaining("0 kWh");
    }

    @Test
    void aFlatPriceHasEverythingInIt() {
        Bill flat = ElectricityPricing.flat(100, 3_500L);
        assertThat(flat.vatPercent()).isNull();
        assertThat(flat.totalVnd()).isEqualTo(350_000L);
        addsUp(flat);
    }
}
