package dev.rentledger.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The texts are made up after the forms that banks are known to use. None of them is a real transfer. */
class TransferMemoTest {

    private static final String CODE = "RL202612P302A4F1";

    @ParameterizedTest
    @ValueSource(strings = {
            "RL202612P302A4F1",
            "rl202612p302a4f1",
            "RL202612P302A4F1 chuyen tien",
            "Thanh toan RL202612P302A4F1",
            "MBVCB.3278907687.123456.RL202612P302A4F1.CT tu 0123456789 NGUYEN VAN AN toi 1017588888 CTY A tai VCB",
            "MBVCB.3278907687.RL202612P302A4F1chuyen tien.CT tu 0123456789",
            "IBFT RL202612P302A4F1",
            "MB 0123456789 RL202612P302A4F1",
            "MB 0123456789RL202612P302A4F1",
            "QRRL202612P302A4F1",
            "QRL202612P302A4F1",
            "RL202612P302A4F1-CHUYEN TIEN-OQCH0001",
            "RL202612P302A4F1FT26356123456789",
            "RL202612P302A4F1 FT26356123456789",
            "RL202612P302A4F1 Ma giao dich Trace123456 Trace 123456",
            "CT DEN:635612345678 RL202612P302A4F1; tai iPay",
            "RL 202612 P302 A4F1",
            "RL202612 P302A4F1",
            "RL202612P302A 4F1 chuyen tien",
            "RL-202612-P302-A4F1",
            "RL.202612.P302.A4F1",
            "RL_202612_P302_A4F1",
            "RL202612P302\nA4F1",
            "RL202612P302\u00A0A4F1",
            "  RL202612P302A4F1  ",
            "Tiền nhà tháng 12 RL202612P302A4F1 cảm ơn",
            "Tiền nhà tháng 12RL202612P302A4F1",
            "NGUYEN VAN AN chuyen khoan RL202612P302A4F1",
            "TKPABC RL202612P302A4F1",
            "ND:RL202612P302A4F1",
            "RL202611P302BBBB RL202612P302A4F1",
            "SHIRL 202612 RL202612P302A4F1",
    })
    void findsTheCodeInWhatABankMakesOfIt(String memo) {
        assertThat(new TransferMemo(memo).codes()).contains(CODE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "tien nha thang 12", "RL202612P302A4F", "RL20261P302A4F1", "LR202612P302A4F1", "R L", "RL202612P302 thang 12 A4F1", "RL202612P3O2A4F1"})
    void doesNotInventACode(String memo) {
        assertThat(new TransferMemo(memo).codes()).doesNotContain(CODE);
    }

    @Test
    void takesTheLongestCodeFirstAndStopsSomewhere() {
        assertThat(new TransferMemo("RL202612P302A4F1").codes()).startsWith(CODE, "RL202612P302A4F").endsWith("RL202612P302");
        assertThat(new TransferMemo(null).codes()).isEmpty();
        assertThat(new TransferMemo("RL202612".repeat(100_000)).codes()).hasSizeLessThan(10_000);
    }

    @Test
    void knowsACodeWithAWrongOrMissingEnd() {
        assertThat(new TransferMemo("tien nha RL202612P302").partOf(CODE)).isEqualTo(12);
        assertThat(new TransferMemo("RL202612P302A4E1").partOf(CODE)).isEqualTo(14);
        assertThat(new TransferMemo("RL202612P30").partOf(CODE)).isZero();
        assertThat(new TransferMemo("RL202611P302A4F1").partOf(CODE)).isZero();
        assertThat(new TransferMemo("P302A4F1").partOf(CODE)).isZero();
    }

    private static boolean names(String memo, String name) {
        return new TransferMemo(memo).names(new TransferMemo.Payer(name, null, "X"));
    }

    @Test
    void readsNamesLikeABankWritesThem() {
        assertThat(names("NGUYEN VAN AN chuyen tien", "Nguyễn  Văn Ân")).isTrue();
        assertThat(names("DO DUC DUY ck", "Đỗ Đức Duy")).isTrue();
        assertThat(names("NGUYEN VAN ANH chuyen tien", "Nguyen Van An")).isFalse();
        assertThat(names("em Anh chuyen tien", "Anh")).isFalse();
        assertThat(names("chuyen tien", null)).isFalse();
    }

    private static boolean phone(String memo, String phone) {
        return new TransferMemo(memo).hasPhoneOf(new TransferMemo.Payer("x", phone, "X"));
    }

    @Test
    void readsPhoneNumbers() {
        assertThat(phone("0988000106 tien nha", "0988 000 106")).isTrue();
        assertThat(phone("84988000106 tien nha", "0988000106")).isTrue();
        assertThat(phone("0988000106 tien nha", "+84 988 000 106")).isTrue();
        assertThat(phone("10988000106", "0988000106")).isFalse();
        assertThat(phone("tien nha 302", "302")).isFalse();
        assertThat(phone("tien nha", "")).isFalse();
    }

    private static boolean unit(String memo, String unit) {
        return new TransferMemo(memo).namesUnitOf(new TransferMemo.Payer("x", null, unit));
    }

    @Test
    void readsRooms() {
        for (String memo : new String[]{"P302 thang 12", "phong 302", "Phòng 302 T12", "p.302", "PHONG302", "can ho 302", "tien nha p302"}) {
            assertThat(unit(memo, "P302")).as(memo).isTrue();
            assertThat(unit(memo, "302")).as(memo).isTrue();
        }
        assertThat(unit("A12 dong tien", "A12")).isTrue();
        assertThat(unit("tien phong thang 12", "12")).isFalse();
        assertThat(unit("tien phong 3/2027", "P3")).isFalse();
        assertThat(unit("tien phong 302 2027", "P302")).isTrue();
        assertThat(unit("P3 2027", "P3")).isTrue();
        assertThat(unit("P3021", "P302")).isFalse();
        assertThat(unit("P302", "P3")).isFalse();
    }
}
