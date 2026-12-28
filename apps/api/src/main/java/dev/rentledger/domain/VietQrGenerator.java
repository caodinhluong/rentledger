package dev.rentledger.domain;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EMVCo / NAPAS 247 VietQR dynamic payload generator with real CRC-16/CCITT-FALSE checksum,
 * reconciliation reference regex extraction, and constant-time HMAC-SHA256 verification.
 */
public final class VietQrGenerator {

    private static final String NAPAS_AID = "A000000727";
    private static final String SERVICE_ACCOUNT_TRANSFER = "QRIBFTTA";
    private static final Pattern REF_CODE_PATTERN = Pattern.compile("\\b(RL\\d{6}[A-Z0-9]{4,12})\\b");

    private VietQrGenerator() {}

    private static String tlv(String tag, String value) {
        int len = value.getBytes(StandardCharsets.UTF_8).length;
        return String.format("%s%02d%s", tag, len, value);
    }

    /**
     * Generates a spec-compliant EMVCo VietQR payload string for dynamic VND bank transfers.
     */
    public static String buildDynamicPayload(
            String bankBin,
            String accountNumber,
            long amountVnd,
            String referenceCode
    ) {
        String cleanBin = bankBin.trim();
        String cleanAcc = accountNumber.trim();
        String cleanRef = referenceCode.trim().toUpperCase();

        // Tag 38: Merchant Account Information (NAPAS VietQR)
        String beneficiaryInfo = tlv("00", cleanBin) + tlv("01", cleanAcc);
        String merchantAccount = tlv("00", NAPAS_AID)
                + tlv("01", beneficiaryInfo)
                + tlv("02", SERVICE_ACCOUNT_TRANSFER);

        StringBuilder payload = new StringBuilder();
        payload.append(tlv("00", "01"));           // Payload Format Indicator
        payload.append(tlv("01", "12"));           // Point of Initiation Method: 12 = Dynamic QR
        payload.append(tlv("38", merchantAccount));
        payload.append(tlv("53", "704"));          // Currency Code: 704 = VND
        if (amountVnd > 0) {
            payload.append(tlv("54", String.valueOf(amountVnd)));
        }
        payload.append(tlv("58", "VN"));           // Country Code
        if (!cleanRef.isEmpty()) {
            String additionalData = tlv("08", cleanRef); // Purpose of Transaction / Reference
            payload.append(tlv("62", additionalData));
        }

        // Tag 63: CRC-16/CCITT-FALSE over payload + "6304"
        String withoutCrc = payload + "6304";
        String crcHex = computeCrc16CcittFalse(withoutCrc);
        return withoutCrc + crcHex;
    }

    /**
     * Standard EMVCo CRC-16/CCITT-FALSE (polynomial 0x1021, initial value 0xFFFF, no reflection).
     */
    public static String computeCrc16CcittFalse(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        int crc = 0xFFFF;
        for (byte b : bytes) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return String.format("%04X", crc);
    }

    public static boolean verifyCrc(String qrPayload) {
        if (qrPayload == null || qrPayload.length() < 8) return false;
        String body = qrPayload.substring(0, qrPayload.length() - 4);
        String trailingCrc = qrPayload.substring(qrPayload.length() - 4);
        return computeCrc16CcittFalse(body).equalsIgnoreCase(trailingCrc);
    }

    /** The pattern above allows 12 characters after the month: up to 8 of the unit and 4 at random. */
    public static String newReferenceCode(String billingPeriod, String unitCode) {
        String unit = unitCode.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        String random = UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        return "RL" + billingPeriod.replace("-", "") + unit.substring(Math.max(0, unit.length() - 8)) + random;
    }

    /**
     * Extracts canonical RentLedger reconciliation code (e.g. RL202612P302A4F1) from messy bank memos.
     */
    public static Optional<String> extractReferenceCode(String rawMemo) {
        if (rawMemo == null || rawMemo.isBlank()) return Optional.empty();
        Matcher m = REF_CODE_PATTERN.matcher(rawMemo.toUpperCase());
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

    public static String computeHmacSha256(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return "sha256=" + HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC calculation failed", e);
        }
    }

    public static boolean verifyHmacSha256(String payload, String signatureHeader, String secret) {
        if (secret == null || secret.isBlank() || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        String expected = computeHmacSha256(payload, secret);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signatureHeader.trim().getBytes(StandardCharsets.UTF_8)
        );
    }
}
