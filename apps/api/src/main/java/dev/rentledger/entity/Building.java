package dev.rentledger.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "buildings")
public class Building {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Goes out with the building and comes back with a change, so that an old form does not undo a newer one. */
    @Version
    private long version;

    /** The landlord with their people. Never changes. */
    @JsonIgnore
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String address;

    @Column(name = "bank_bin", nullable = false)
    private String bankBin = "970422"; // MB Bank BIN

    @Column(name = "bank_name", nullable = false)
    private String bankName = "MB Bank";

    @Column(name = "bank_account_no", nullable = false)
    private String bankAccountNo;

    @Column(name = "bank_account_name", nullable = false)
    private String bankAccountName;

    @Column(name = "use_evn_progressive", nullable = false)
    private boolean useEvnProgressive = true;

    @Column(name = "flat_elec_price_vnd", nullable = false)
    private long flatElecPriceVnd = 3_800L;

    @Column(name = "water_price_vnd", nullable = false)
    private long waterPriceVnd = 25_000L;

    @Column(name = "service_fee_per_person_vnd", nullable = false)
    private long serviceFeePerPersonVnd = 150_000L;

    /** Days from issuing an invoice to its due date. */
    @Column(name = "payment_term_days", nullable = false)
    private int paymentTermDays = 5;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public UUID getId() { return id; }
    public long getVersion() { return version; }
    public UUID getOrganizationId() { return organizationId; }
    public void setOrganizationId(UUID organizationId) { this.organizationId = organizationId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public String getBankBin() { return bankBin; }
    public void setBankBin(String bankBin) { this.bankBin = bankBin; }
    public String getBankName() { return bankName; }
    public void setBankName(String bankName) { this.bankName = bankName; }
    public String getBankAccountNo() { return bankAccountNo; }
    public void setBankAccountNo(String bankAccountNo) { this.bankAccountNo = bankAccountNo; }
    public String getBankAccountName() { return bankAccountName; }
    public void setBankAccountName(String bankAccountName) { this.bankAccountName = bankAccountName; }
    public boolean isUseEvnProgressive() { return useEvnProgressive; }
    public void setUseEvnProgressive(boolean useEvnProgressive) { this.useEvnProgressive = useEvnProgressive; }
    public long getFlatElecPriceVnd() { return flatElecPriceVnd; }
    public void setFlatElecPriceVnd(long flatElecPriceVnd) { this.flatElecPriceVnd = flatElecPriceVnd; }
    public long getWaterPriceVnd() { return waterPriceVnd; }
    public void setWaterPriceVnd(long waterPriceVnd) { this.waterPriceVnd = waterPriceVnd; }
    public long getServiceFeePerPersonVnd() { return serviceFeePerPersonVnd; }
    public void setServiceFeePerPersonVnd(long serviceFeePerPersonVnd) { this.serviceFeePerPersonVnd = serviceFeePerPersonVnd; }
    public int getPaymentTermDays() { return paymentTermDays; }
    public void setPaymentTermDays(int paymentTermDays) { this.paymentTermDays = paymentTermDays; }
    public Instant getCreatedAt() { return createdAt; }
}
