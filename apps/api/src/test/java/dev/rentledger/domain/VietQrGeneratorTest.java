package dev.rentledger.domain;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class VietQrGeneratorTest {

    @Test
    void buildsSpecCompliantEmvCoVietQrPayloadWithValidCrc16() {
        String qr = VietQrGenerator.buildDynamicPayload(
                "970422", "0988123456789", 4_850_000L, "RL202612P302A4F1"
        );
        assertThat(qr).startsWith("000201010212");
        assertThat(qr).contains("A000000727");
        assertThat(qr).contains("970422");
        assertThat(qr).contains("5303704");
        assertThat(qr).contains("54074850000");
        assertThat(qr).contains("RL202612P302A4F1");
        assertThat(VietQrGenerator.verifyCrc(qr)).isTrue();

        // Corrupting a single character must fail CRC verification
        String tampered = qr.substring(0, qr.length() - 1) + (qr.endsWith("A") ? "B" : "A");
        assertThat(VietQrGenerator.verifyCrc(tampered)).isFalse();
    }

    @Test
    void extractsReferenceCodeFromMessyVietnameseBankTransferMemo() {
        var found = VietQrGenerator.extractReferenceCode(
                "MBVCB.99812.NGUYEN VAN AN chuyen tien phong thang 12 rl202612p302a4f1 FT26356"
        );
        assertThat(found).contains("RL202612P302A4F1");
        assertThat(VietQrGenerator.extractReferenceCode("Transfer without reference code")).isEmpty();
    }

    @Test
    void verifiesHmacSha256SignatureSecurely() {
        String body = "{\"externalTxId\":\"FT123\",\"amountVnd\":500000}";
        String secret = "rentledger-secret";
        String sig = VietQrGenerator.computeHmacSha256(body, secret);

        assertThat(VietQrGenerator.verifyHmacSha256(body, sig, secret)).isTrue();
        assertThat(VietQrGenerator.verifyHmacSha256(body, "sha256=deadbeef", secret)).isFalse();
        assertThat(VietQrGenerator.verifyHmacSha256(body, sig, "wrong-secret")).isFalse();
    }
}
