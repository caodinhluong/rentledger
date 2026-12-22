package dev.rentledger.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "journal_lines")
public class JournalLine {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "entry_id", nullable = false)
    private JournalEntry entry;

    @Column(name = "account_code", nullable = false)
    private String accountCode; // 1100 Cash, 1200 AR, 2100 Tenant Credit, 4100 Rent Rev, 4200 Utility Rev

    @Column(name = "account_name", nullable = false)
    private String accountName;

    @Column(name = "debit_vnd", nullable = false)
    private long debitVnd;

    @Column(name = "credit_vnd", nullable = false)
    private long creditVnd;

    public UUID getId() { return id; }
    public JournalEntry getEntry() { return entry; }
    public void setEntry(JournalEntry entry) { this.entry = entry; }
    public String getAccountCode() { return accountCode; }
    public void setAccountCode(String accountCode) { this.accountCode = accountCode; }
    public String getAccountName() { return accountName; }
    public void setAccountName(String accountName) { this.accountName = accountName; }
    public long getDebitVnd() { return debitVnd; }
    public void setDebitVnd(long debitVnd) { this.debitVnd = debitVnd; }
    public long getCreditVnd() { return creditVnd; }
    public void setCreditVnd(long creditVnd) { this.creditVnd = creditVnd; }
}
