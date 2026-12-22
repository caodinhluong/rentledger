package dev.rentledger.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class BillingEngineTest {

    @Test
    void computesOfficialEvn6TierElectricityAcrossAllBrackets() {
        // 430 kWh spans all 6 tiers:
        // T1: 50 * 1806 = 90,300
        // T2: 50 * 1866 = 93,300
        // T3: 100 * 2167 = 216,700
        // T4: 100 * 2729 = 272,900
        // T5: 100 * 3050 = 305,000
        // T6: 30 * 3151 = 94,530
        // Exact sum = 1,072,730 VND
        List<BillingEngine.TierBreakdown> tiers = BillingEngine.computeEvnProgressive(430);
        assertThat(tiers).hasSize(6);
        assertThat(tiers.get(5).kwhUsed()).isEqualTo(30);
        long exactSum = tiers.stream().mapToLong(BillingEngine.TierBreakdown::subtotalVnd).sum();
        assertThat(exactSum).isEqualTo(1_072_730L);
    }

    @Test
    void proratesMidMonthMoveInRentRoundedToNearestThousandVnd() {
        // 3,800,000 * 18 / 30 = 2,280,000 exact
        assertThat(BillingEngine.prorateRent(3_800_000L, 18, 30)).isEqualTo(2_280_000L);

        // 4,000,000 * 11 / 31 = 1,419,354.83 -> rounds to 1,419,000
        assertThat(BillingEngine.prorateRent(4_000_000L, 11, 31)).isEqualTo(1_419_000L);
    }

    @Test
    void computesFullMonthlyBillWithEvnWaterAndPerHeadService() {
        var bill = BillingEngine.calculateMonthlyBill(
                5_000_000L, 30, 30,
                430, true, 3800L,
                10, 25_000L,
                2, 150_000L
        );
        assertThat(bill.rentProratedVnd()).isEqualTo(5_000_000L);
        assertThat(bill.electricityTotalVnd()).isEqualTo(1_073_000L); // 1,072,730 rounded to 1,000
        assertThat(bill.waterTotalVnd()).isEqualTo(250_000L);
        assertThat(bill.serviceFeeVnd()).isEqualTo(300_000L);
        assertThat(bill.totalVnd()).isEqualTo(6_623_000L);
    }
}
