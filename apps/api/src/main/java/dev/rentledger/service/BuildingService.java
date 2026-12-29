package dev.rentledger.service;

import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.OrganizationGuard;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class BuildingService {

    public record BuildingRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 250) String address,
            @NotNull @Pattern(regexp = "\\d{6}", message = "must be the 6 digits of the bank") String bankBin,
            @NotBlank @Size(max = 60) String bankName,
            @NotNull @Pattern(regexp = "[A-Za-z0-9]{4,19}", message = "must have 4 to 19 letters or digits") String bankAccountNo,
            @NotBlank @Size(max = 120) String bankAccountName,
            @NotNull @PositiveOrZero @Max(1_000_000) Long waterPriceVnd,
            @NotNull @PositiveOrZero @Max(100_000_000) Long serviceFeePerPersonVnd,
            @Min(0) @Max(60) Integer paymentTermDays,
            Long version
    ) {}

    private final BuildingRepository buildingRepo;
    private final InvoiceRepository invoiceRepo;
    private final LeaseLocks locks;
    private final BankAccounts accounts;
    private final AuthService authService;
    private final OrganizationGuard guard;

    public BuildingService(BuildingRepository buildingRepo, InvoiceRepository invoiceRepo, LeaseLocks locks, AuthService authService, BankAccounts accounts, OrganizationGuard guard) {
        this.accounts = accounts;
        this.buildingRepo = buildingRepo;
        this.invoiceRepo = invoiceRepo;
        this.locks = locks;
        this.authService = authService;
        this.guard = guard;
    }

    @Transactional
    public Building create(BuildingRequest req, AuthPrincipal actor) {
        accounts.claim(req.bankAccountNo(), actor.organizationId());
        Building b = fill(new Building(), req);
        b.setOrganizationId(actor.organizationId());
        Building saved = buildingRepo.save(b);
        authService.recordAudit(actor, "building.created", "building", saved.getName(), "Payments go to " + account(saved));
        return saved;
    }

    /** New prices and terms count from the next invoice on. A new account also changes the code on every open invoice. */
    @Transactional
    public Building update(UUID id, BuildingRequest req, AuthPrincipal actor) {
        guard.building(actor, id);
        accounts.claim(req.bankAccountNo(), actor.organizationId());
        Building b = locks.building(id);
        if (req.version() != null && req.version() != b.getVersion()) {
            throw new IllegalStateException("Somebody changed this building in the meantime. Please reload and check");
        }
        String before = account(b);
        Building saved = buildingRepo.saveAndFlush(fill(b, req));
        for (Invoice open : invoiceRepo.findOpenOfBuildingForUpdate(id)) {
            open.refreshQr(saved);
        }
        String after = account(saved);
        authService.recordAudit(actor, "building.updated", "building", saved.getName(),
                "Payments go to " + after + (after.equals(before) ? "" : ", before to " + before)
                        + "; water=" + saved.getWaterPriceVnd() + ", service=" + saved.getServiceFeePerPersonVnd()
                        + ", days to pay=" + saved.getPaymentTermDays());
        return saved;
    }

    private static String account(Building b) {
        return b.getBankBin() + " " + b.getBankAccountNo() + " (" + b.getBankAccountName() + ")";
    }

    private static Building fill(Building b, BuildingRequest req) {
        b.setName(req.name().trim());
        b.setAddress(req.address().trim());
        b.setBankBin(req.bankBin());
        b.setBankName(req.bankName().trim());
        b.setBankAccountNo(req.bankAccountNo());
        b.setBankAccountName(req.bankAccountName().trim());
        b.setWaterPriceVnd(req.waterPriceVnd());
        b.setServiceFeePerPersonVnd(req.serviceFeePerPersonVnd());
        if (req.paymentTermDays() != null) b.setPaymentTermDays(req.paymentTermDays());
        return b;
    }
}
