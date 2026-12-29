package dev.rentledger.domain;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class BillingEngineTest {

    @Test
    void proratesMidMonthMoveInRentRoundedToNearestThousandVnd() {
        assertThat(BillingEngine.prorateRent(3_800_000L, 18, 30)).isEqualTo(2_280_000L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 11, 31)).isEqualTo(1_419_000L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 0, 30)).isEqualTo(0L);
        assertThat(BillingEngine.prorateRent(4_000_000L, 35, 30)).isEqualTo(4_000_000L);
    }

    @Test
    void addsRentElectricityWaterAndService() {
        var bill = BillingEngine.calculateMonthlyBill(4_000_000L, 30, 30, ElectricityPricing.flat(100, 3_500L), 5, 25_000L, 2, 150_000L);
        assertThat(bill.rentProratedVnd()).isEqualTo(4_000_000L);
        assertThat(bill.waterTotalVnd()).isEqualTo(125_000L);
        assertThat(bill.serviceFeeVnd()).isEqualTo(300_000L);
        assertThat(bill.totalVnd()).isEqualTo(4_775_000L);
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
