package dev.rentledger.service;

import dev.rentledger.entity.Building;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.security.AuthService;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BuildingService {

    public record CreateBuildingRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 250) String address,
            @NotNull @Pattern(regexp = "\\d{6}", message = "must be the 6 digits of the bank") String bankBin,
            @NotBlank @Size(max = 60) String bankName,
            @NotNull @Pattern(regexp = "[A-Za-z0-9]{4,19}", message = "must have 4 to 19 letters or digits") String bankAccountNo,
            @NotBlank @Size(max = 120) String bankAccountName,
            @NotNull @PositiveOrZero @Max(1_000_000) Long waterPriceVnd,
            @NotNull @PositiveOrZero @Max(100_000_000) Long serviceFeePerPersonVnd
    ) {}

    private final BuildingRepository buildingRepo;
    private final AuthService authService;

    public BuildingService(BuildingRepository buildingRepo, AuthService authService) {
        this.buildingRepo = buildingRepo;
        this.authService = authService;
    }

    @Transactional
    public Building create(CreateBuildingRequest req, String actorEmail) {
        Building b = new Building();
        b.setName(req.name().trim());
        b.setAddress(req.address().trim());
        b.setBankBin(req.bankBin());
        b.setBankName(req.bankName().trim());
        b.setBankAccountNo(req.bankAccountNo());
        b.setBankAccountName(req.bankAccountName().trim());
        b.setWaterPriceVnd(req.waterPriceVnd());
        b.setServiceFeePerPersonVnd(req.serviceFeePerPersonVnd());
        Building saved = buildingRepo.save(b);
        authService.recordAudit(actorEmail, "building.created", "building", saved.getName(),
                "Payments go to " + saved.getBankBin() + " " + saved.getBankAccountNo());
        return saved;
    }
}
