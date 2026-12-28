package dev.rentledger.web;

import dev.rentledger.security.AuthInterceptor;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.RequireRole;
import dev.rentledger.service.ReconciliationService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Books money that no bank has sent. Exists in demo mode only. */
@RestController
@ConditionalOnProperty(name = "rentledger.demo", havingValue = "true")
public class DemoController {

    private final ReconciliationService reconciliationService;
    private final AuthService authService;

    public DemoController(ReconciliationService reconciliationService, AuthService authService) {
        this.reconciliationService = reconciliationService;
        this.authService = authService;
    }

    @PostMapping("/v1/webhooks/simulate")
    @RequireRole("ACCOUNTANT")
    public ReconciliationService.ReconciliationResult simulate(
            @Valid @RequestBody ReconciliationService.BankWebhookPayload payload,
            @RequestAttribute(AuthInterceptor.ATTR_PRINCIPAL) AuthPrincipal user
    ) {
        ReconciliationService.ReconciliationResult result = reconciliationService.reconcileBankTransfer(payload);
        authService.recordAudit(user.email(), "webhook.simulated", "webhook", result.externalTxId(),
                payload.amountVnd() + " VND, " + result.outcome());
        return result;
    }
}
