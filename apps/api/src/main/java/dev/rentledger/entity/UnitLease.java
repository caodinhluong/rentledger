package dev.rentledger.entity;

import dev.rentledger.domain.ElectricityQuota;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "unit_leases")
public class UnitLease {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Catches a change that forgot the locks of LeaseLocks, and a form that was opened before somebody else's change. */
    @Version
    private long version;

    @Column(name = "building_id", nullable = false)
    private UUID buildingId;

    @Column(name = "unit_code", nullable = false)
    private String unitCode; // e.g. P201, P302

    @Column(name = "tenant_name", nullable = false)
    private String tenantName;

    @Column(name = "tenant_phone")
    private String tenantPhone;

    @Column(nullable = false)
    private int occupants = 1;

    @Enumerated(EnumType.STRING)
    @Column(name = "electricity_quota", nullable = false)
    private ElectricityQuota electricityQuota = ElectricityQuota.HOUSEHOLD;

    @Column(name = "monthly_rent_vnd", nullable = false)
    private long monthlyRentVnd;

    @Column(name = "security_deposit_vnd", nullable = false)
    private long securityDepositVnd = 0L; // Tracked under Account 2200 Liability

    @Column(name = "last_elec_meter", nullable = false)
    private int lastElecMeter = 0;

    @Column(name = "last_water_meter", nullable = false)
    private int lastWaterMeter = 0;

    @Column(name = "credit_balance_vnd", nullable = false)
    private long creditBalanceVnd = 0L; // Tracked under Account 2100 Liability

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false)
    private String status = "ACTIVE"; // ACTIVE | SETTLED

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public UUID getId() { return id; }
    public long getVersion() { return version; }
    public UUID getBuildingId() { return buildingId; }
    public void setBuildingId(UUID buildingId) { this.buildingId = buildingId; }
    public String getUnitCode() { return unitCode; }
    public void setUnitCode(String unitCode) { this.unitCode = unitCode; }
    public String getTenantName() { return tenantName; }
    public void setTenantName(String tenantName) { this.tenantName = tenantName; }
    public String getTenantPhone() { return tenantPhone; }
    public void setTenantPhone(String tenantPhone) { this.tenantPhone = tenantPhone; }
    public int getOccupants() { return occupants; }
    public void setOccupants(int occupants) { this.occupants = occupants; }
    public ElectricityQuota getElectricityQuota() { return electricityQuota; }
    public void setElectricityQuota(ElectricityQuota electricityQuota) { this.electricityQuota = electricityQuota; }
    public long getMonthlyRentVnd() { return monthlyRentVnd; }
    public void setMonthlyRentVnd(long monthlyRentVnd) { this.monthlyRentVnd = monthlyRentVnd; }
    public long getSecurityDepositVnd() { return securityDepositVnd; }
    public void setSecurityDepositVnd(long securityDepositVnd) { this.securityDepositVnd = securityDepositVnd; }
    public int getLastElecMeter() { return lastElecMeter; }
    public void setLastElecMeter(int lastElecMeter) { this.lastElecMeter = lastElecMeter; }
    public int getLastWaterMeter() { return lastWaterMeter; }
    public void setLastWaterMeter(int lastWaterMeter) { this.lastWaterMeter = lastWaterMeter; }
    public long getCreditBalanceVnd() { return creditBalanceVnd; }
    public void setCreditBalanceVnd(long creditBalanceVnd) { this.creditBalanceVnd = creditBalanceVnd; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getSettledAt() { return settledAt; }
    public void setSettledAt(Instant settledAt) { this.settledAt = settledAt; }
    public Instant getCreatedAt() { return createdAt; }
}
