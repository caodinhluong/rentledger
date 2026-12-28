package dev.rentledger.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class BillingEngineTest {

    @Test
    void computesOfficialEvn6TierElectricityAcrossAllBrackets() {
        List<BillingEngine.TierBreakdown> tiers = BillingEngine.computeEvnProgressive(430);
        assertThat(tiers).hasSize(6);
        assertThat(tiers.get(5).kwhUsed()).isEqualTo(30);
        long exactSum = tiers.stream().mapToLong(BillingEngine.TierBreakdown::subtotalVnd).sum();
        assertThat(exactSum).isEqualTo(1_072_730L);
        assertThat(BillingEngine.computeEvnProgressive(0)).isEmpty();
    }

    @Test
    void proratesMidMonthMoveInRentRoundedToNearestThousandVnd() {
        assertThat(BillingEngine.prorateRent(3_800_000L, 18, 30)).isEqualTo(2_280_000L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 11, 31)).isEqualTo(1_419_000L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 0, 30)).isEqualTo(0L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 35, 30)).isEqualTo(4_000_000L);
    }

    @Test
    void computesFullMonthlyBillWithEvnAndFlatElectricityTariffs() {
        var evnBill = BillingEngine.calculateMonthlyBill(
                5_000_000L, 30, 30,
                430, true, 3800L,
                10, 25_000L,
                2, 150_000L
        );
        assertThat(evnBill.rentProratedVnd()).isEqualTo(5_000_000L);
        assertThat(evnBill.electricityTotalVnd()).isEqualTo(1_073_000L);
        assertThat(evnBill.waterTotalVnd()).isEqualTo(250_000L);
        assertThat(evnBill.serviceFeeVnd()).isEqualTo(300_000L);
        assertThat(evnBill.totalVnd()).isEqualTo(6_623_000L);

        var flatBill = BillingEngine.calculateMonthlyBill(
                4_000_000L, 30, 30,
                100, false, 3_500L,
                5, 25_000L,
                1, 150_000L
        );
        assertThat(flatBill.electricityTotalVnd()).isEqualTo(350_000L);
        assertThat(flatBill.totalVnd()).isEqualTo(4_625_000L);
    }

    @Test
    void computesOverdueLateFeesWithFloorAndCap() {
        assertThat(BillingEngine.computeLateFeeVnd(5_000_000L, 0)).isEqualTo(0L);
        assertThat(BillingEngine.computeLateFeeVnd(2_000_000L, 1)).isEqualTo(50_000L); // min 50k floor
        assertThat(BillingEngine.computeLateFeeVnd(5_000_000L, 5)).isEqualTo(250_000L); // 5%
        assertThat(BillingEngine.computeLateFeeVnd(5_000_000L, 25)).isEqualTo(500_000L); // capped at 10%
        assertThat(BillingEngine.computeLateFeeVnd(30_000L, 1)).isEqualTo(30_000L); // never above the debt
    }
}
