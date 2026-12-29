package dev.rentledger.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "bank_webhook_events")
public class BankWebhookEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "external_tx_id", nullable = false, unique = true)
    private String externalTxId;

    @Column(name = "bank_code", nullable = false)
    private String bankCode;

    @Column(name = "amount_vnd", nullable = false)
    private long amountVnd;

    @Column(name = "raw_memo", columnDefinition = "TEXT", nullable = false)
    private String rawMemo;

    /** Where the money arrived, if the bank said so. */
    @Column(name = "account_no")
    private String accountNo;

    @Column(name = "extracted_ref_code")
    private String extractedRefCode;

    @Column(name = "matched_invoice_id")
    private UUID matchedInvoiceId;

    /** Who may see it. Null: with several landlords here, nobody knows yet whose money it is. */
    @JsonIgnore
    @Column(name = "organization_id")
    private UUID organizationId;

    /** Whose ledger took it in on account 2190. Null: matched at once, or there was no building yet. */
    @Column(name = "building_id")
    private UUID buildingId;

    @Column(name = "outcome", nullable = false)
    private String outcome; // RECONCILED_FULL | RECONCILED_PARTIAL | RECONCILED_OVERPAID | MANUALLY_RECONCILED | UNMATCHED | RETURNED

    @Column(name = "overpayment_vnd", nullable = false)
    private long overpaymentVnd = 0L;

    @Column(name = "manually_matched_by")
    private String manuallyMatchedBy;

    @Column(name = "matched_at")
    private Instant matchedAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt = Instant.now();

    public UUID getId() { return id; }
    public String getExternalTxId() { return externalTxId; }
    public void setExternalTxId(String externalTxId) { this.externalTxId = externalTxId; }
    public String getBankCode() { return bankCode; }
    public void setBankCode(String bankCode) { this.bankCode = bankCode; }
    public long getAmountVnd() { return amountVnd; }
    public void setAmountVnd(long amountVnd) { this.amountVnd = amountVnd; }
    public String getRawMemo() { return rawMemo; }
    public void setRawMemo(String rawMemo) { this.rawMemo = rawMemo; }
    public String getAccountNo() { return accountNo; }
    public void setAccountNo(String accountNo) { this.accountNo = accountNo; }
    public String getExtractedRefCode() { return extractedRefCode; }
    public void setExtractedRefCode(String extractedRefCode) { this.extractedRefCode = extractedRefCode; }
    public UUID getMatchedInvoiceId() { return matchedInvoiceId; }
    public void setMatchedInvoiceId(UUID matchedInvoiceId) { this.matchedInvoiceId = matchedInvoiceId; }
    public UUID getOrganizationId() { return organizationId; }
    public void setOrganizationId(UUID organizationId) { this.organizationId = organizationId; }
    public UUID getBuildingId() { return buildingId; }
    public void setBuildingId(UUID buildingId) { this.buildingId = buildingId; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public long getOverpaymentVnd() { return overpaymentVnd; }
    public void setOverpaymentVnd(long overpaymentVnd) { this.overpaymentVnd = overpaymentVnd; }
    public String getManuallyMatchedBy() { return manuallyMatchedBy; }
    public void setManuallyMatchedBy(String manuallyMatchedBy) { this.manuallyMatchedBy = manuallyMatchedBy; }
    public Instant getMatchedAt() { return matchedAt; }
    public void setMatchedAt(Instant matchedAt) { this.matchedAt = matchedAt; }
    public Instant getReceivedAt() { return receivedAt; }
}
