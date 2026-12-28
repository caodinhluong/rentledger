package dev.rentledger.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "journal_entries")
public class JournalEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "building_id", nullable = false)
    private UUID buildingId;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "event_type", nullable = false)
    private String eventType; // INVOICE_ISSUED | PAYMENT_RECONCILED | OVERPAYMENT_CREDIT

    @Column(columnDefinition = "TEXT", nullable = false)
    private String description;

    @Column(name = "external_ref")
    private String externalRef;

    @Column(name = "posted_at", nullable = false)
    private Instant postedAt = Instant.now();

    @OneToMany(mappedBy = "entry", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    private List<JournalLine> lines = new ArrayList<>();

    public void addLine(String accountCode, String accountName, long debitVnd, long creditVnd) {
        JournalLine line = new JournalLine();
        line.setEntry(this);
        line.setAccountCode(accountCode);
        line.setAccountName(accountName);
        line.setDebitVnd(debitVnd);
        line.setCreditVnd(creditVnd);
        this.lines.add(line);
    }

    public UUID getId() { return id; }
    public UUID getBuildingId() { return buildingId; }
    public void setBuildingId(UUID buildingId) { this.buildingId = buildingId; }
    public UUID getInvoiceId() { return invoiceId; }
    public void setInvoiceId(UUID invoiceId) { this.invoiceId = invoiceId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getExternalRef() { return externalRef; }
    public void setExternalRef(String externalRef) { this.externalRef = externalRef; }
    public Instant getPostedAt() { return postedAt; }
    public List<JournalLine> getLines() { return lines; }
}
