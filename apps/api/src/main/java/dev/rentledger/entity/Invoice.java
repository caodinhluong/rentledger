package dev.rentledger.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.rentledger.domain.BillingEngine;
import dev.rentledger.domain.VietQrGenerator;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "invoices")
public class Invoice {
    public static final ZoneId HOUSE_TIME = ZoneId.of("Asia/Ho_Chi_Minh");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Catches a change that forgot the locks of LeaseLocks. */
    @JsonIgnore
    @Version
    private long version;

    @Column(nullable = false)
    private String kind = "MONTHLY"; // MONTHLY | SETTLEMENT (damage that the deposit did not cover)

    @Column(name = "building_id", nullable = false)
    private UUID buildingId;

    @Column(name = "lease_id", nullable = false)
    private UUID leaseId;

    @Column(name = "unit_code", nullable = false)
    private String unitCode;

    @Column(name = "tenant_name", nullable = false)
    private String tenantName;

    @Column(name = "billing_period", nullable = false)
    private String billingPeriod; // YYYY-MM

    @Column(name = "reference_code", nullable = false, unique = true)
    private String referenceCode; // e.g. RL202612P302A4F1

    @Column(name = "days_occupied", nullable = false)
    private int daysOccupied = 30;

    @Column(name = "days_in_month", nullable = false)
    private int daysInMonth = 30;

    @Column(name = "rent_amount_vnd", nullable = false)
    private long rentAmountVnd;

    @Column(name = "prev_elec_meter", nullable = false)
    private int prevElecMeter = 0;

    @Column(name = "prev_water_meter", nullable = false)
    private int prevWaterMeter = 0;

    @Column(name = "elec_kwh", nullable = false)
    private int elecKwh;

    @Column(name = "elec_amount_vnd", nullable = false)
    private long elecAmountVnd;

    /** Part of {@link #elecAmountVnd}. No percent: a flat price, or a bill from before VAT was charged. */
    @Column(name = "elec_vat_vnd", nullable = false)
    private long elecVatVnd = 0L;

    @Column(name = "elec_vat_percent")
    private Integer elecVatPercent;

    @Column(name = "elec_breakdown_json", columnDefinition = "TEXT", nullable = false)
    private String elecBreakdownJson = "[]";

    @Column(name = "water_m3", nullable = false)
    private int waterM3;

    @Column(name = "water_amount_vnd", nullable = false)
    private long waterAmountVnd;

    @Column(name = "service_fee_vnd", nullable = false)
    private long serviceFeeVnd;

    @Column(name = "late_fee_vnd", nullable = false)
    private long lateFeeVnd = 0L; // Account 4300: late fees, on a SETTLEMENT the damage

    @Column(name = "credit_applied_vnd", nullable = false)
    private long creditAppliedVnd = 0L;

    @Column(name = "total_amount_vnd", nullable = false)
    private long totalAmountVnd;

    @Column(name = "paid_amount_vnd", nullable = false)
    private long paidAmountVnd = 0L;

    @Column(nullable = false)
    private String status = "UNPAID"; // UNPAID | PARTIALLY_PAID | PAID | VOIDED

    @Column(name = "vietqr_payload", columnDefinition = "TEXT", nullable = false)
    private String vietqrPayload;

    @Column(name = "issued_at", nullable = false)
    private Instant issuedAt = Instant.now();

    /** The last day to pay without a late fee. */
    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Column(name = "void_reason", columnDefinition = "TEXT")
    private String voidReason;

    public long getAmountDueVnd() {
        if ("VOIDED".equals(status)) return 0L;
        return Math.max(0L, totalAmountVnd - paidAmountVnd);
    }

    @JsonIgnore
    public boolean isOpen() {
        return "UNPAID".equals(status) || "PARTIALLY_PAID".equals(status);
    }

    public int getDaysOverdue() {
        return isOpen() ? (int) Math.max(0L, ChronoUnit.DAYS.between(dueDate, LocalDate.now(HOUSE_TIME))) : 0;
    }

    /** What the rule adds today to the late fees so far. */
    public long getLateFeeChargeableVnd() {
        return lateFeeUpTo(getDaysOverdue());
    }

    /**
     * There is no fee on a fee: payments count towards the bill first, and only the rest of it counts here.
     * On a SETTLEMENT that rest is zero, because damage is booked like a fee.
     */
    public long lateFeeUpTo(int daysOverdue) {
        long billStillDue = Math.max(0L, totalAmountVnd - lateFeeVnd - paidAmountVnd);
        return Math.max(0L, BillingEngine.computeLateFeeVnd(billStillDue, daysOverdue) - lateFeeVnd);
    }

    /** A payment that was not for this invoice. The caller books it and holds the locks. */
    public void takeBackPayment(long amountVnd) {
        if (amountVnd <= 0 || amountVnd > paidAmountVnd) {
            throw new IllegalStateException(referenceCode + " has payments of " + paidAmountVnd + " VND, not " + amountVnd);
        }
        paidAmountVnd -= amountVnd;
        status = paidAmountVnd == 0L ? "UNPAID" : "PARTIALLY_PAID";
        paidAt = null;
    }

    /** Money, credit or deposit. The caller books it and holds the locks. */
    public void addPayment(long amountVnd) {
        if (amountVnd <= 0 || amountVnd > getAmountDueVnd()) {
            throw new IllegalArgumentException("Payment of " + amountVnd + " VND does not fit " + referenceCode);
        }
        paidAmountVnd += amountVnd;
        if (getAmountDueVnd() == 0L) {
            status = "PAID";
            paidAt = Instant.now();
        } else {
            status = "PARTIALLY_PAID";
        }
    }

    /** Asks for what is still due. A paid invoice keeps its last code. */
    public void refreshQr(Building building) {
        if (getAmountDueVnd() > 0L) {
            vietqrPayload = VietQrGenerator.buildDynamicPayload(
                    building.getBankBin(), building.getBankAccountNo(), getAmountDueVnd(), referenceCode);
        }
    }

    public UUID getId() { return id; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public UUID getBuildingId() { return buildingId; }
    public void setBuildingId(UUID buildingId) { this.buildingId = buildingId; }
    public UUID getLeaseId() { return leaseId; }
    public void setLeaseId(UUID leaseId) { this.leaseId = leaseId; }
    public String getUnitCode() { return unitCode; }
    public void setUnitCode(String unitCode) { this.unitCode = unitCode; }
    public String getTenantName() { return tenantName; }
    public void setTenantName(String tenantName) { this.tenantName = tenantName; }
    public String getBillingPeriod() { return billingPeriod; }
    public void setBillingPeriod(String billingPeriod) { this.billingPeriod = billingPeriod; }
    public String getReferenceCode() { return referenceCode; }
    public void setReferenceCode(String referenceCode) { this.referenceCode = referenceCode; }
    public int getDaysOccupied() { return daysOccupied; }
    public void setDaysOccupied(int daysOccupied) { this.daysOccupied = daysOccupied; }
    public int getDaysInMonth() { return daysInMonth; }
    public void setDaysInMonth(int daysInMonth) { this.daysInMonth = daysInMonth; }
    public long getRentAmountVnd() { return rentAmountVnd; }
    public void setRentAmountVnd(long rentAmountVnd) { this.rentAmountVnd = rentAmountVnd; }
    public int getPrevElecMeter() { return prevElecMeter; }
    public void setPrevElecMeter(int prevElecMeter) { this.prevElecMeter = prevElecMeter; }
    public int getPrevWaterMeter() { return prevWaterMeter; }
    public void setPrevWaterMeter(int prevWaterMeter) { this.prevWaterMeter = prevWaterMeter; }
    public int getElecKwh() { return elecKwh; }
    public void setElecKwh(int elecKwh) { this.elecKwh = elecKwh; }
    public long getElecVatVnd() { return elecVatVnd; }
    public void setElecVatVnd(long elecVatVnd) { this.elecVatVnd = elecVatVnd; }
    public Integer getElecVatPercent() { return elecVatPercent; }
    public void setElecVatPercent(Integer elecVatPercent) { this.elecVatPercent = elecVatPercent; }
    public long getElecAmountVnd() { return elecAmountVnd; }
    public void setElecAmountVnd(long elecAmountVnd) { this.elecAmountVnd = elecAmountVnd; }
    public String getElecBreakdownJson() { return elecBreakdownJson; }
    public void setElecBreakdownJson(String elecBreakdownJson) { this.elecBreakdownJson = elecBreakdownJson; }
    public int getWaterM3() { return waterM3; }
    public void setWaterM3(int waterM3) { this.waterM3 = waterM3; }
    public long getWaterAmountVnd() { return waterAmountVnd; }
    public void setWaterAmountVnd(long waterAmountVnd) { this.waterAmountVnd = waterAmountVnd; }
    public long getServiceFeeVnd() { return serviceFeeVnd; }
    public void setServiceFeeVnd(long serviceFeeVnd) { this.serviceFeeVnd = serviceFeeVnd; }
    public long getLateFeeVnd() { return lateFeeVnd; }
    public void setLateFeeVnd(long lateFeeVnd) { this.lateFeeVnd = lateFeeVnd; }
    public long getCreditAppliedVnd() { return creditAppliedVnd; }
    public void setCreditAppliedVnd(long creditAppliedVnd) { this.creditAppliedVnd = creditAppliedVnd; }
    public long getTotalAmountVnd() { return totalAmountVnd; }
    public void setTotalAmountVnd(long totalAmountVnd) { this.totalAmountVnd = totalAmountVnd; }
    public long getPaidAmountVnd() { return paidAmountVnd; }
    public void setPaidAmountVnd(long paidAmountVnd) { this.paidAmountVnd = paidAmountVnd; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getVietqrPayload() { return vietqrPayload; }
    public void setVietqrPayload(String vietqrPayload) { this.vietqrPayload = vietqrPayload; }
    public Instant getIssuedAt() { return issuedAt; }
    public void setIssuedAt(Instant issuedAt) { this.issuedAt = issuedAt; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }
    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
    public Instant getVoidedAt() { return voidedAt; }
    public void setVoidedAt(Instant voidedAt) { this.voidedAt = voidedAt; }
    public String getVoidReason() { return voidReason; }
    public void setVoidReason(String voidReason) { this.voidReason = voidReason; }
}
